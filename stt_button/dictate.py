"""WSL half of hotkey dictation. The Windows helper records the take; this cleans it up.

    python -m stt_button.dictate serve         # one take on the socket at fd 0; systemd starts it
    python -m stt_button.dictate replay <wav>  # dictate a 16 kHz mono wav through the running socket

systemd listens on 127.0.0.1:PORT and starts one worker per connection, so nothing runs between
takes. A frame is one type byte, a 4-byte big-endian payload length, and the payload.

    to the worker    H {"id": ..., "keep": bool}   first; keep false logs and stores no take
                     A PCM16 mono audio
                     S stop
                     C cancel; closing the connection before S also cancels
    from the worker  B {"settled": ..., "preview": ...}   the bubble
                     R {"status": "text", "text": ...} or {"status": "error", "error": ...}

numpy and the models load after the hello, so a stray connection costs next to nothing.
"""

import json
import re
import secrets
import socket
import struct
import sys
import threading
import time
import wave
from collections.abc import Callable
from contextlib import suppress
from datetime import datetime, timezone
from pathlib import Path

from stt_button import config

DICTATION = config.REPO / "data" / "dictation"
PORT = 47815
SAMPLE_RATE = 16000
KEEP_AUDIO_S = 600
# The helper enforces the take cap; this only stops a take whose helper never sends the stop.
ORPHAN_GRACE_S = 30
HELLO_TIMEOUT_S = 10
# How long a finished worker waits for the helper to hang up: closing first can reset the
# connection while the result is still unread.
HANGUP_WAIT_S = 5
HEADER = struct.Struct(">cI")
MAX_FRAME = 1 << 20
TAKE_ID = re.compile(r"\d{8}T\d{6}-[0-9a-f]{6}")
REPLAY_FRAME_BYTES = 1600
REPLAY_TIMEOUT_S = 600


def frame(kind: bytes, payload: bytes = b"") -> bytes:
    return HEADER.pack(kind, len(payload)) + payload


def read_frame(stream) -> tuple[bytes, bytes] | None:
    """The next (type, payload), or None once the other side has closed."""
    header = stream.read(HEADER.size)
    if len(header) < HEADER.size:
        return None
    kind, length = HEADER.unpack(header)
    if length > MAX_FRAME:
        raise ValueError(f"frame of {length} bytes")
    payload = stream.read(length)
    return (kind, payload) if len(payload) == length else None


def read_hello(stream) -> tuple[str, bool]:
    """(take id, keep). The id names files, so anything but the helper's own format is refused."""
    first = read_frame(stream)
    if first is None or first[0] != b"H":
        raise ValueError("no hello")
    hello = json.loads(first[1])
    take_id = hello.get("id") if isinstance(hello, dict) else None
    if not isinstance(take_id, str) or not TAKE_ID.fullmatch(take_id):
        raise ValueError("bad take id")
    return take_id, hello.get("keep", True) is not False


class Channel:
    """The worker's writes. The take and the preview thread both send."""

    def __init__(self, sock: socket.socket):
        self.sock = sock
        self._lock = threading.Lock()

    def send(self, kind: bytes, message: dict) -> None:
        """A helper that has gone is not an error here: its hang-up cancels the take."""
        data = frame(kind, json.dumps(message, ensure_ascii=False).encode())
        with self._lock:
            try:
                self.sock.sendall(data)
            except OSError:
                pass

    def bubble(self, settled: str, preview: str) -> None:
        self.send(b"B", {"settled": settled, "preview": preview})


class AudioFeed:
    """The take's PCM16 as it arrives, and whether it has been stopped or cancelled."""

    def __init__(self):
        self.changed = threading.Condition()
        self.audio = bytearray()
        self.stopped_at: float | None = None
        self.cancelled = False

    @property
    def halted(self) -> bool:
        return self.cancelled or self.stopped_at is not None

    def append(self, data: bytes) -> None:
        with self.changed:
            if not self.halted:
                self.audio += data
                self.changed.notify_all()

    def stop(self) -> None:
        with self.changed:
            if not self.halted:
                self.stopped_at = time.monotonic()
                self.changed.notify_all()

    def cancel(self) -> None:
        with self.changed:
            self.cancelled = True
            self.changed.notify_all()

    def pcm(self) -> bytes:
        with self.changed:
            return bytes(self.audio[:len(self.audio) // 2 * 2])

    def reader(self) -> "FeedReader":
        return FeedReader(self)


class FeedReader:
    """One consumer's position in an AudioFeed."""

    def __init__(self, feed: AudioFeed):
        self.feed = feed
        self.offset = 0

    @property
    def halted(self) -> bool:
        return self.feed.halted

    def read(self):
        """The whole samples that arrived since the last read."""
        import numpy as np

        with self.feed.changed:
            end = len(self.feed.audio) // 2 * 2
            data = bytes(self.feed.audio[self.offset:end])
        self.offset += len(data)
        return np.frombuffer(data, dtype="<i2").astype(np.float32) / 32768

    def wait(self, timeout: float | None = None) -> None:
        """Returns once there is a sample to read or the take has halted."""
        with self.feed.changed:
            self.feed.changed.wait_for(lambda: self.halted or len(self.feed.audio) - self.offset >= 2, timeout)


def receive(stream, feed: AudioFeed) -> None:
    """Runs until the helper hangs up. A cancel is honoured even after the stop."""
    try:
        while (message := read_frame(stream)) is not None:
            kind, payload = message
            if kind == b"A":
                feed.append(payload)
            elif kind == b"S":
                feed.stop()
            elif kind == b"C":
                feed.cancel()
    except (OSError, ValueError) as err:
        print(f"connection: {type(err).__name__}: {err}", file=sys.stderr)
    finally:
        if feed.stopped_at is None:
            feed.cancel()


def retain(directory: Path, keep_s: float) -> list[Path]:
    """Delete the oldest wavs beyond keep_s seconds of total audio; return what was deleted."""
    wavs = sorted(directory.glob("*.wav"), key=lambda p: p.stat().st_mtime, reverse=True)
    total, deleted = 0.0, []
    for wav in wavs:
        try:
            with wave.open(str(wav)) as w:
                total += w.getnframes() / w.getframerate()
        except (wave.Error, EOFError):
            continue  # left by a crash or a full disk; it must not stop the takes after it from being kept
        if total > keep_s:
            wav.unlink()
            deleted.append(wav)
    return deleted


def write_wav(data: bytes, wav: Path) -> float:
    data = data[:len(data) // 2 * 2]
    partial = wav.with_suffix(".part")
    with wave.open(str(partial), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SAMPLE_RATE)
        w.writeframes(data)
    partial.rename(wav)
    return len(data) / 2 / SAMPLE_RATE


class CleanerLoader:
    """LiveTake's get_cleaner. The GPU cleaner loads on a thread; Ollama refusing it falls back to
    the CPU there. A cold Ollama load can take over a minute, so a stop waits for it only until
    wait_s past the stop and then cleans on the CPU.

    make(backend) -> a cleaner for "ollama" or "llama"."""

    def __init__(self, make: Callable[[str], object], wait_s: float):
        self.make = make
        self.wait_s = wait_s
        self.warm_ms: int | None = None
        self.backend: str | None = None
        self._deadline: float | None = None
        self._loaded = self._fallback = self._error = None
        self._settled = threading.Event()
        self._thread = threading.Thread(target=self._load, daemon=True)
        self._thread.start()

    def _load(self) -> None:
        started = time.monotonic()
        try:
            try:
                model = self.make("ollama")
                model.warm()
                self.warm_ms = int((time.monotonic() - started) * 1000)
            except OSError as err:
                if self._fallback is not None:
                    return
                print(f"Ollama unavailable ({err}); cleaning on the CPU", file=sys.stderr)
                model = self.make("llama")
            self._loaded = model
        except Exception as err:
            self._error = err
        finally:
            self._settled.set()

    def stopped(self, at: float) -> None:
        self._deadline = at + self.wait_s

    def __call__(self, block: bool):
        if self._fallback is not None:
            return self._fallback
        remaining = 0.0
        if block:
            deadline = self._deadline if self._deadline is not None else time.monotonic() + self.wait_s
            remaining = max(0.0, deadline - time.monotonic())
        if not self._settled.wait(remaining):
            if not block:
                return None
            print(f"cleaner not loaded {self.wait_s} s after the stop; cleaning on the CPU", file=sys.stderr)
            self._fallback = self.make("llama")
            self.backend = "llama-fallback"
            return self._fallback
        if self._error is not None:
            raise self._error
        self.backend = self._loaded.backend
        return self._loaded

    def release(self) -> None:
        """Waits out a load still running, so that it does not leave the model on the GPU."""
        self._thread.join()
        model, self._loaded = self._loaded, None
        if model is None:
            return
        self.backend = self.backend or model.backend
        try:
            model.release()
        except OSError as err:
            # The take is kept either way; Ollama unloads the model itself after its keep-alive.
            print(f"cleaner unload failed: {err}", file=sys.stderr)


def load_recognizer():
    from stt_button.asr import Recognizer

    return Recognizer()


def make_cleaner(backend: str):
    from stt_button.cleaner import Cleaner

    return Cleaner(backend=backend)


def start_preview(bubble, reader: FeedReader) -> None:
    from stt_button.preview import Preview

    Preview(bubble, reader).start()


def work(take_id: str, keep: bool, feed: AudioFeed, channel: Channel, cfg: dict, directory: Path,
         load_recognizer: Callable[[], object], make_cleaner: Callable[[str], object],
         start_preview: Callable[[object, FeedReader], None]) -> None:
    from stt_button.bubble import SharedBubble
    from stt_button.live import LiveTake

    cleaner = CleanerLoader(make_cleaner, cfg["stop_gpu_wait_s"])
    published = False
    try:
        bubble = SharedBubble(channel.bubble)
        start_preview(bubble, feed.reader())
        load_started = time.monotonic()
        recognizer = load_recognizer()
        recognizer_load_ms = int((time.monotonic() - load_started) * 1000)
        live = LiveTake(recognizer, cleaner, cfg, bubble)
        reader = feed.reader()
        deadline = time.monotonic() + cfg["take_cap_s"] + ORPHAN_GRACE_S
        while not feed.halted and time.monotonic() < deadline:
            live.feed(reader.read())
            if not live.idle_step(reader.read, lambda: feed.halted):
                reader.wait(max(0.0, deadline - time.monotonic()))
        feed.stop()
        if feed.cancelled:
            return
        cleaner.stopped(feed.stopped_at)
        live.mark_stop()
        live.feed(reader.read())
        result = live.finish()
        if feed.cancelled:
            return
        bubble.flush()
        channel.send(b"R", {"status": "text", "text": result.cleaned})
        published = True
        stop_to_result_ms = int((time.monotonic() - feed.stopped_at) * 1000)
        # After the result: unloading joins a load this take may not have used, and the paste
        # must not wait on it. The unload can hit the next take's model.
        cleaner.release()

        data = feed.pcm()
        if keep:
            audio_s = write_wav(data, directory / f"{take_id}.wav")
        else:
            audio_s = len(data) / 2 / SAMPLE_RATE
        record = {
            "id": take_id, "ts": datetime.now(timezone.utc).isoformat(timespec="seconds"),
            "audio_s": round(audio_s, 2), "asr_ms_after_stop": result.asr_ms_after_stop,
            "clean_ms": live.clean_ms, "clean_ms_after_stop": result.clean_ms_after_stop,
            "stop_to_result_ms": stop_to_result_ms, "clean_mode": result.clean_mode, "chunks": result.chunks,
            "idle_cleans": result.idle_cleans, "idle_hits": result.idle_hits, "cue": result.cue,
            "context_decodes": result.context_decodes, "context_fallbacks": result.context_fallbacks,
            "drifts": result.drifts, "rejects": result.rejects, "corrections": result.corrections,
            "corrections_kept": result.corrections_kept,
            "cleaner_backend": cleaner.backend, "cleaner_warm_ms": cleaner.warm_ms,
            "recognizer_load_ms": recognizer_load_ms,
        }
        if keep:
            with (directory / "log.jsonl").open("a") as log:
                log.write(json.dumps({**record, "raw": result.raw, "cleaned": result.cleaned},
                                     ensure_ascii=False) + "\n")
            retain(directory, KEEP_AUDIO_S)
        else:
            print(json.dumps(record), file=sys.stderr)
    except Exception as err:
        if not published:
            channel.send(b"R", {"status": "error", "error": f"{type(err).__name__}: {err}"})
        raise
    finally:
        cleaner.release()


def serve(sock: socket.socket, cfg: dict | None = None, directory: Path = DICTATION,
          load_recognizer: Callable[[], object] = load_recognizer,
          make_cleaner: Callable[[str], object] = make_cleaner,
          start_preview: Callable[[object, FeedReader], None] = start_preview) -> None:
    """One take on a connected socket."""
    channel = Channel(sock)
    stream = sock.makefile("rb")
    sock.settimeout(HELLO_TIMEOUT_S)
    try:
        take_id, keep = read_hello(stream)
    except (OSError, ValueError) as err:
        channel.send(b"R", {"status": "error", "error": f"refused: {err}"})
        return
    sock.settimeout(None)
    feed = AudioFeed()
    receiver = threading.Thread(target=receive, args=(stream, feed), daemon=True)
    receiver.start()
    try:
        work(take_id, keep, feed, channel, cfg or config.load(), directory,
             load_recognizer, make_cleaner, start_preview)
    finally:
        with suppress(OSError):
            sock.shutdown(socket.SHUT_WR)
        receiver.join(HANGUP_WAIT_S)


def replay(wav: Path, address: tuple[str, int] = ("127.0.0.1", PORT), pace: bool = True) -> dict:
    """Dictates a wav as the helper would, at the speed it was spoken. The take is not kept."""
    with wave.open(str(wav)) as w:
        if (w.getframerate(), w.getnchannels(), w.getsampwidth()) != (SAMPLE_RATE, 1, 2):
            raise ValueError(f"{wav} is not 16 kHz mono PCM16")
        data = w.readframes(w.getnframes())
    take_id = f"{datetime.now():%Y%m%dT%H%M%S}-{secrets.token_hex(3)}"
    results: list[dict] = []
    with socket.create_connection(address) as sock, sock.makefile("rb") as stream:
        def listen() -> None:
            while (message := read_frame(stream)) is not None:
                if message[0] == b"R":
                    results.append(json.loads(message[1]))
                    return

        listener = threading.Thread(target=listen, daemon=True)
        listener.start()
        sock.sendall(frame(b"H", json.dumps({"id": take_id, "keep": False}).encode()))
        for at in range(0, len(data), REPLAY_FRAME_BYTES):
            sock.sendall(frame(b"A", data[at:at + REPLAY_FRAME_BYTES]))
            if pace:
                time.sleep(REPLAY_FRAME_BYTES / 2 / SAMPLE_RATE)
        stopped = time.monotonic()
        sock.sendall(frame(b"S"))
        listener.join(REPLAY_TIMEOUT_S)
    if not results:
        return {"status": "error", "error": "no result; see data/dictation/worker.err"}
    return {**results[0], "stop_to_result_ms": int((time.monotonic() - stopped) * 1000)}


def main(argv: list[str]) -> int:
    if argv == ["serve"]:
        DICTATION.mkdir(parents=True, exist_ok=True)
        with socket.socket(fileno=0) as sock:
            serve(sock)
        return 0
    if argv[:1] == ["replay"] and len(argv) == 2:
        print(json.dumps(replay(Path(argv[1])), ensure_ascii=False))
        return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
