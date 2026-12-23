import json
import os
import socket
import threading
import time
import wave

import numpy as np
import pytest

from stt_button import asr, dictate
from stt_button.cleaner import trim_message_end

SR = asr.SAMPLE_RATE


def speech_like(seconds, silences=()):
    t = np.arange(int(seconds * SR)) / SR
    samples = 0.3 * np.sin(2 * np.pi * 220 * t).astype(np.float32)
    for start, end in silences:
        samples[int(start * SR):int(end * SR)] = 0
    return samples


def write_wav(path, seconds):
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(b"\0\0" * int(seconds * SR))


def test_given_audio_fed_in_half_second_pieces_when_sliced_then_cuts_match_whole_audio():
    audio = speech_like(95, [(27.0, 27.2), (58.0, 58.3), (81.0, 81.1)])
    slicer = asr.Slicer(30, 5)
    streamed = [cut for piece in np.array_split(audio, 190) for cut in slicer.feed(piece)] + slicer.finish()

    assert streamed == asr.slice_bounds(audio, 30, 5)


def test_given_eleven_minutes_of_takes_when_retained_then_oldest_deleted_down_to_ten(tmp_path):
    names = ["a", "b", "c", "d"]
    for age, name in enumerate(names):
        write_wav(tmp_path / f"{name}.wav", 200 if name != "d" else 60)
        os.utime(tmp_path / f"{name}.wav", (1000 + age, 1000 + age))

    deleted = dictate.retain(tmp_path, keep_s=600)

    # Newest first: d (60) + c (200) + b (200) = 460 s kept; adding a (200) would pass 600.
    assert [p.name for p in deleted] == ["a.wav"]
    assert sorted(p.name for p in tmp_path.glob("*.wav")) == ["b.wav", "c.wav", "d.wav"]


def test_given_an_unreadable_wav_when_retained_then_it_is_passed_over_and_the_rest_are_counted(tmp_path):
    (tmp_path / "broken.wav").write_bytes(b"")
    write_wav(tmp_path / "whole.wav", 5)

    assert dictate.retain(tmp_path, 600) == []
    assert (tmp_path / "whole.wav").exists()


def test_given_pcm_bytes_when_wrapped_then_wav_duration_matches(tmp_path):
    pcm = tmp_path / "t.pcm"
    pcm.write_bytes(b"\0\0" * SR * 3)

    assert dictate.write_wav(pcm.read_bytes(), tmp_path / "t.wav") == 3.0
    with wave.open(str(tmp_path / "t.wav")) as w:
        assert (w.getframerate(), w.getnchannels(), w.getnframes()) == (SR, 1, SR * 3)


class ScriptedRecognizer:
    def __init__(self, *texts):
        self.texts = list(texts)

    def recognize(self, samples):
        return self.texts.pop(0)

    def recognize_after(self, audio, junction_s):
        return ".", self.texts.pop(0)


class UppercaseCleaner:
    backend = "stub"

    def __init__(self):
        self.calls = []
        self.completed = []

    def count_tokens(self, text):
        return len(text.split())

    def clean_chunk(self, chunk, cancelled=None):
        self.calls.append(chunk)
        for _ in range(5 if cancelled else 0):
            time.sleep(0.03)
            if cancelled():
                return None
        self.completed.append(chunk)
        return chunk.upper(), 1


def labelled(prefix, count):
    return " ".join(" ".join([f"{prefix}{i}"] * 9) + "." for i in range(1, count + 1))


def live_cfg():
    from stt_button import config

    return {**config.load(), "chunk_min_tokens": 15, "skip_max_words": 5}


def test_given_a_three_slice_take_when_fed_then_chunks_are_cleaned_before_the_stop_and_joined_by_blank_lines():
    from stt_button.live import LiveTake

    cleaner = UppercaseCleaner()
    slices = [labelled("a", 3), labelled("b", 3), labelled("c", 1)]
    take = LiveTake(ScriptedRecognizer(*slices), lambda _block: cleaner, live_cfg())

    take.feed(speech_like(65))
    assert len(cleaner.calls) == 2
    take.mark_stop()
    result = take.finish()

    assert len(cleaner.calls) == 4
    assert result.chunks == 4 and result.clean_mode == "chunks"
    assert result.cleaned == trim_message_end("\n\n".join(c.upper() for c in cleaner.calls))
    assert result.raw == " ".join(slices)


def test_given_a_five_word_take_when_finished_then_it_is_raw_and_the_cleaner_is_never_asked_for():
    from stt_button.live import LiveTake

    def forbidden(_block):
        raise AssertionError("the cleaner must not be touched")

    take = LiveTake(ScriptedRecognizer("Meet at noon, okay."), forbidden, live_cfg())
    take.feed(speech_like(3))
    result = take.finish()

    assert (result.cleaned, result.chunks, result.clean_mode) == ("Meet at noon okay", 0, "raw")


def spoken_then_silent(speech_s, silence_s):
    from tests import make_vectors

    return make_vectors.to_float(make_vectors.pcm_signal(
        [["silence", 0.3], ["noise", speech_s, 8000], ["silence", silence_s]]))


def idle_take(cleaner, *texts):
    from stt_button.live import LiveTake

    take = LiveTake(ScriptedRecognizer(*texts), lambda _block: cleaner, live_cfg())
    take.feed(spoken_then_silent(3, 3))
    return take


def test_given_a_pause_when_idle_then_the_stop_finds_the_remainder_already_cleaned():
    cleaner = UppercaseCleaner()
    take = idle_take(cleaner, labelled("a", 3), "", "")
    assert cleaner.calls == [" ".join(labelled("a", 3).split(" ")[:18])]

    assert take.idle_step(lambda: np.zeros(0, dtype=np.float32))
    take.mark_stop()
    result = take.finish()

    assert len(cleaner.calls) == 2
    assert (result.chunks, result.idle_cleans, result.idle_hits) == (2, 1, 1)
    assert result.cleaned == trim_message_end("\n\n".join(c.upper() for c in cleaner.calls))


def test_given_speech_during_an_idle_clean_when_polled_then_it_is_cancelled_and_the_text_is_unchanged():
    cleaner = UppercaseCleaner()
    take = idle_take(cleaner, labelled("a", 3), labelled("b", 1))
    speech = spoken_then_silent(1, 0)

    take.idle_step(lambda: speech)
    assert cleaner.completed == cleaner.calls[:1]
    assert len(cleaner.calls) == 2
    take.mark_stop()
    result = take.finish()

    assert result.raw == labelled("a", 3) + " " + labelled("b", 1)
    assert result.cleaned.count("\n\n") == result.chunks - 1
    assert result.idle_hits == 0
    assert len(cleaner.completed) == len(set(cleaner.completed))


def test_given_everything_cleaned_when_idle_again_then_the_cleaner_is_not_called():
    cleaner = UppercaseCleaner()
    take = idle_take(cleaner, labelled("a", 3), "")
    take.idle_step(lambda: np.zeros(0, dtype=np.float32))
    calls = len(cleaner.calls)

    assert not take.idle_step(lambda: np.zeros(0, dtype=np.float32))
    assert len(cleaner.calls) == calls


def test_given_a_short_take_when_idle_then_nothing_is_cleaned():
    cleaner = UppercaseCleaner()
    take = idle_take(cleaner, "Meet at noon, okay.", "")
    assert not take.idle_step(lambda: np.zeros(0, dtype=np.float32))
    assert cleaner.calls == []


def test_a_cleaner_that_dies_mid_take_leaves_the_words_as_heard(capsys):
    from stt_button.live import LiveTake

    class DeadServer(UppercaseCleaner):
        def clean_chunk(self, chunk, cancelled=None):
            raise ConnectionRefusedError("ollama is gone")

    take = LiveTake(ScriptedRecognizer("Put it on the S20 Ultra please now"), lambda _block: DeadServer(), live_cfg())
    take.feed(speech_like(3))
    result = take.finish()

    assert result.cleaned == "Put it on the S20 Ultra please now"
    assert "keeping the words as heard" in capsys.readouterr().err


class SwappingCleaner(UppercaseCleaner):
    def clean_chunk(self, chunk, cancelled=None):
        return chunk.replace("S20", "S25").replace("it ", "it, ", 1), 1


def test_given_a_clean_that_swaps_a_model_name_when_finished_then_the_chunk_is_inserted_as_heard():
    from stt_button.live import LiveTake

    take = LiveTake(ScriptedRecognizer("Put it on the S20 Ultra please now"), lambda _block: SwappingCleaner(), live_cfg())
    take.feed(speech_like(3))
    result = take.finish()

    assert result.cleaned == "Put it on the S20 Ultra please now"
    assert result.drifts == 1


def test_given_a_clean_that_keeps_the_names_when_finished_then_it_is_kept_and_no_drift_is_counted():
    from stt_button.live import LiveTake

    take = LiveTake(ScriptedRecognizer("Put it on the Ultra please now"), lambda _block: SwappingCleaner(), live_cfg())
    take.feed(speech_like(3))
    result = take.finish()

    assert result.cleaned == "Put it, on the Ultra please now"
    assert result.drifts == 0


class WarmingCleaner(UppercaseCleaner):
    """An ollama cleaner whose GPU load lasts until `loaded` is set."""

    backend = "ollama"

    def __init__(self, refusal=None):
        super().__init__()
        self.loaded = threading.Event()
        self.refusal = refusal
        self.released = False

    def warm(self):
        assert self.loaded.wait(10)
        if self.refusal:
            raise self.refusal

    def release(self):
        self.released = True


def loader_for(gpu, wait_s=0.2):
    cpu = UppercaseCleaner()
    cpu.backend = "llama"
    cpu.release = lambda: None
    return dictate.CleanerLoader({"ollama": gpu, "llama": cpu}.__getitem__, wait_s), cpu


def test_given_a_gpu_load_still_running_when_the_stop_wait_passes_then_the_cpu_cleans():
    from stt_button.live import LiveTake

    gpu = WarmingCleaner()
    loader, cpu = loader_for(gpu)
    take = LiveTake(ScriptedRecognizer(labelled("a", 3)), loader, live_cfg())
    take.feed(speech_like(3))
    loader.stopped(time.monotonic())
    began = time.monotonic()
    result = take.finish()
    waited = time.monotonic() - began
    gpu.loaded.set()
    loader.release()

    assert waited < 2
    assert gpu.calls == [] and cpu.calls
    assert result.cleaned == trim_message_end("\n\n".join(c.upper() for c in cpu.calls))
    assert loader.backend == "llama-fallback" and gpu.released


def test_given_a_gpu_load_still_running_during_the_take_then_nothing_waits_or_cleans():
    from stt_button.live import LiveTake

    gpu = WarmingCleaner()
    loader, cpu = loader_for(gpu, wait_s=60)
    take = LiveTake(ScriptedRecognizer(labelled("a", 3), "", ""), loader, live_cfg())
    began = time.monotonic()
    take.feed(spoken_then_silent(3, 3))
    started = take.idle_step(lambda: np.zeros(0, dtype=np.float32))
    waited = time.monotonic() - began
    gpu.loaded.set()

    assert waited < 2 and not started
    assert gpu.calls == [] and cpu.calls == []
    loader.release()


def test_given_a_gpu_load_that_lands_before_the_stop_wait_ends_then_the_gpu_cleans():
    gpu = WarmingCleaner()
    loader, cpu = loader_for(gpu, wait_s=5)
    loader.stopped(time.monotonic())
    threading.Timer(0.05, gpu.loaded.set).start()

    assert loader(True) is gpu
    assert loader.backend == "ollama" and loader.warm_ms is not None


def test_given_ollama_refuses_the_load_when_asked_then_the_cpu_cleans():
    gpu = WarmingCleaner(refusal=OSError("refused"))
    gpu.loaded.set()
    loader, cpu = loader_for(gpu, wait_s=5)

    assert loader(True) is cpu
    assert loader.backend == "llama" and loader.warm_ms is None


def test_given_a_stop_long_past_when_the_cleaner_is_asked_for_then_it_does_not_wait_again():
    gpu = WarmingCleaner()
    loader, cpu = loader_for(gpu, wait_s=30)
    loader.stopped(time.monotonic() - 31)
    began = time.monotonic()

    assert loader(True) is cpu
    assert time.monotonic() - began < 2
    gpu.loaded.set()
    loader.release()


TAKE_ID = "20261130T225721-f5d882"


def pcm16(samples):
    return (samples * 32767).astype("<i2").tobytes()


class SocketTake:
    """A worker serving one end of a socket pair, with the helper's end held here."""

    def __init__(self, directory, *texts, recognizer=None, preview_words=None):
        self.helper, worker = socket.socketpair()
        self.helper.settimeout(10)
        self.stream = self.helper.makefile("rb")
        self.recognizers_loaded = 0
        self.errors = []
        cleaner = UppercaseCleaner()
        cleaner.backend, cleaner.warm, cleaner.release = "ollama", lambda: None, lambda: None

        def load_recognizer():
            self.recognizers_loaded += 1
            return recognizer or ScriptedRecognizer(*texts)

        def start_preview(bubble, reader):
            if preview_words:
                bubble.preview(preview_words)

        def run():
            with worker:
                try:
                    dictate.serve(worker, live_cfg(), directory, load_recognizer, lambda backend: cleaner,
                                  start_preview)
                except Exception as err:
                    self.errors.append(err)

        self.thread = threading.Thread(target=run, daemon=True)
        self.thread.start()

    def send(self, kind, payload=b""):
        self.helper.sendall(dictate.frame(kind, payload))

    def hello(self, take_id=TAKE_ID, **extra):
        self.send(b"H", json.dumps({"id": take_id, **extra}).encode())

    def speak(self, seconds):
        data = pcm16(speech_like(seconds))
        for at in range(0, len(data), 1600):
            self.send(b"A", data[at:at + 1600])

    def frames_until_result(self):
        frames = []
        while (message := dictate.read_frame(self.stream)) is not None:
            frames.append((message[0], json.loads(message[1])))
            if message[0] == b"R":
                break
        return frames

    def hang_up(self):
        self.stream.close()
        self.helper.close()
        self.thread.join(10)
        assert not self.thread.is_alive()


def test_given_audio_then_a_stop_when_served_then_the_text_comes_back_and_the_take_is_kept(tmp_path):
    take = SocketTake(tmp_path, "Meet at noon, okay.")
    take.hello()
    take.speak(3)
    take.send(b"S")
    frames = take.frames_until_result()
    take.hang_up()

    assert frames[-1] == (b"R", {"status": "text", "text": "Meet at noon okay"})
    with wave.open(str(tmp_path / f"{TAKE_ID}.wav")) as w:
        assert w.getnframes() == 3 * SR
    logged = json.loads((tmp_path / "log.jsonl").read_text())
    assert (logged["id"], logged["cleaned"], logged["cleaner_backend"]) == (TAKE_ID, "Meet at noon okay", "ollama")
    assert take.errors == []


def test_given_a_take_that_is_not_to_be_kept_when_served_then_nothing_is_written(tmp_path):
    take = SocketTake(tmp_path, "Meet at noon, okay.")
    take.hello(keep=False)
    take.speak(3)
    take.send(b"S")
    frames = take.frames_until_result()
    take.hang_up()

    assert frames[-1][1]["status"] == "text"
    assert list(tmp_path.iterdir()) == []


def test_given_the_preview_and_a_landed_slice_when_served_then_bubble_frames_arrive_before_the_result(tmp_path):
    take = SocketTake(tmp_path, "Meet at noon, okay.", preview_words=[("meet", 0.4)])
    take.hello()
    take.speak(3)
    take.send(b"S")
    frames = take.frames_until_result()
    take.hang_up()

    bubbles = [message for kind, message in frames if kind == b"B"]
    assert bubbles[0] == {"settled": "", "preview": "meet"}
    assert bubbles[-1]["settled"] == "Meet at noon, okay."


def test_given_a_cancel_when_served_then_no_result_comes_and_nothing_is_kept(tmp_path):
    take = SocketTake(tmp_path, "Meet at noon, okay.")
    take.hello()
    take.speak(3)
    take.send(b"C")

    assert take.frames_until_result() == []
    take.hang_up()
    assert list(tmp_path.iterdir()) == [] and take.errors == []


def test_given_a_hang_up_before_the_stop_when_served_then_the_take_is_cancelled(tmp_path):
    take = SocketTake(tmp_path, "Meet at noon, okay.")
    take.hello()
    take.speak(3)
    take.hang_up()

    assert list(tmp_path.iterdir()) == [] and take.errors == []


def test_given_a_recognizer_that_fails_when_served_then_the_error_is_the_result(tmp_path):
    class Broken:
        def recognize(self, samples):
            raise RuntimeError("no model")

    take = SocketTake(tmp_path, recognizer=Broken())
    take.hello()
    take.speak(3)
    take.send(b"S")
    frames = take.frames_until_result()
    take.hang_up()

    assert frames[-1] == (b"R", {"status": "error", "error": "RuntimeError: no model"})


@pytest.mark.parametrize("first", [
    dictate.frame(b"H", json.dumps({"id": "../../etc/passwd"}).encode()),
    dictate.frame(b"H", b"[]"),
    dictate.frame(b"A", b"\0\0"),
    b"HEAD / HTTP/1.1\r\n\r\n",
])
def test_given_anything_but_a_valid_hello_when_served_then_it_is_refused_before_a_model_loads(tmp_path, first):
    take = SocketTake(tmp_path)
    take.helper.sendall(first)
    frames = take.frames_until_result()
    take.hang_up()

    assert frames[0][1]["status"] == "error"
    assert take.recognizers_loaded == 0 and list(tmp_path.iterdir()) == []


def test_given_a_write_that_ends_mid_sample_when_read_then_the_half_sample_waits_for_the_rest():
    feed = dictate.AudioFeed()
    samples = np.array([1000, -2000, 3000], dtype="<i2").tobytes()
    reader = feed.reader()

    feed.append(samples[:3])
    first = reader.read()
    feed.append(samples[3:])
    second = reader.read()

    assert (np.concatenate([first, second]) * 32768).round().astype(int).tolist() == [1000, -2000, 3000]


def test_given_a_waiting_reader_when_the_take_halts_then_it_wakes():
    feed = dictate.AudioFeed()
    threading.Timer(0.05, feed.stop).start()
    began = time.monotonic()

    feed.reader().wait(10)

    assert time.monotonic() - began < 2


def test_given_two_readers_when_audio_arrives_then_each_reads_all_of_it():
    feed = dictate.AudioFeed()
    take, preview = feed.reader(), feed.reader()
    feed.append(b"\1\0" * 10)

    assert (take.read().size, preview.read().size, take.read().size) == (10, 10, 0)
