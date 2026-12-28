# Lispr

[![CI](https://github.com/ethanez713/lispr/actions/workflows/ci.yml/badge.svg)](https://github.com/ethanez713/lispr/actions/workflows/ci.yml)

**Dictation for Android that never leaves the phone.** A button sits beside Gboard's
microphone. Tap it, talk, tap again, and clean text lands in whatever field you are
typing in, with the fillers dropped and the self-corrections resolved.

Speech recognition and the cleanup model both run on the device. The app has no
`INTERNET` permission, so nothing you say can be sent anywhere.

<table>
  <tr>
    <td width="50%" valign="top"><img src="docs/screenshots/dictating.png" alt="Dictating a sentence, with the take bar above the keyboard"></td>
    <td width="50%" valign="top"><img src="docs/screenshots/writing.png" alt="The Writing tab, with a style for each kind of field"></td>
  </tr>
  <tr>
    <td valign="top"><b>Any text field.</b> The button sits on the keyboard's microphone. While it records, a bar shows the level, the time and Done.</td>
    <td valign="top"><b>A style for each field.</b> Chat reads casually and email in full sentences, and any app or field can be given its own.</td>
  </tr>
</table>

<p><img src="docs/screenshots/button-states.png" width="70%" alt="The button resting, recording, writing and failed"></p>

**The button** in its four states. The sentence in the first picture is what the phone's
pipeline produced from a synthesized sample. A ten-second take is recognised in under a
second and cleaned in about one more on a Galaxy S25 Ultra.

## What it does

- **Types where you are.** An accessibility service inserts into the focused field of any
  app. With the keyboard in another language the button steps aside, so Gboard's own
  voice typing still works there.
- **Cleans up speech.** "Thursday. No wait, Friday at three" becomes "Friday at three".
  A small language model does the editing, and its output is treated as untrusted: a
  cleaned chunk that holds a link nobody spoke, or turns a name or number into a near
  spelling of it, is thrown away and the words as heard are used.
- **Stays local.** Parakeet for recognition, S1-mini for cleanup, both from pinned,
  hash-checked weights copied on over adb. The app cannot download anything.
- **The same pipeline on a desktop.** A Python library runs the identical stages on a
  wav file or behind a Windows hotkey, and one set of test vectors keeps the Python and
  Kotlin implementations in step.

The long version is [`docs/design.md`](docs/design.md).

## Pipeline

```mermaid
flowchart TD
  mic[Microphone] --> rec[Recorder and slicer]
  rec --> asr[Parakeet ASR via sherpa-onnx]
  asr --> s1[S1-mini cleanup via llama.cpp JNI]
  s1 --> gate[Model output treated as untrusted]
  gate --> field[Text inserted into the focused field]
  hotkey[Windows hotkey] --> host[Host Python library]
  host --> mirror[Same slicer, Parakeet, and S1-mini]
```

<img src="docs/screenshots/host-pipeline.png" width="80%" alt="Host pipeline run">

The host library on a synthesized sample: the raw transcript, then the cleaned text, with
both timings.

A take is 16 kHz mono PCM, at most five minutes (`take_cap_s` in `config/pipeline.json`). The recognizer is Parakeet Unified EN 0.6B, int8, through sherpa-onnx. The cleaner is S1-mini Q4_K_M through llama.cpp; on the phone that call is JNI (`android/app/src/main/cpp/cleaner_jni.cpp`). A streaming FastConformer hears the words that show in the field while a sentence is being spoken; the recognizer's text replaces them.

The host library in `stt_button/` runs the same slicer, recognizer, and cleaner on a wav, so a model choice can be heard on this machine before anything is installed. Its cleaner is llama.cpp in-process (`Cleaner` in `stt_button/cleaner.py`). On Windows, `desktop/SttHotkey.cs` owns the hotkey (Ctrl+Alt+Space to take, again to paste, Ctrl+Alt+Shift+Space to cancel), the microphone, and the paste. It streams each take over a loopback socket to a `stt_button.dictate` worker that systemd starts for that take alone. The worker runs the same slicer and chunking, and cleans with the same GGUF on the local Ollama server, or with the in-process backend when Ollama does not answer or is still loading at the stop.

## Design decisions

**One pipeline file, hashes for the weights.** `config/pipeline.json` holds the system prompt, the control line, the take cap, the slice length, the pause rule, the cleaner's chunk sizes, and the skip rule. The Python library reads it, and the Android build packages `config/` as an asset. `config/models.json` pins every download URL and sha256. The two runtimes then share one policy, and a weight change is a hash you can diff. The trade-off is that a clone has no weights: run `scripts/fetch_models.py` first (§ Build and run). A missing file is an error. The app cannot download one.

**One vector file for Python and Kotlin.** `tests/make_vectors.py` writes `tests/fixtures/pipeline_vectors.json` from the Python implementation, using a Lehmer generator so both languages build the same samples. `tests/test_vectors.py` checks the file still matches the generator. The Android unit tests load that JSON as a resource (`android/app/build.gradle.kts` points the test source set at `tests/fixtures`). Slicing, chunk joins, spoken punctuation, and the untrusted-output rules have one specification. A behavior change updates the generator, and both suites follow it.

**Model text is untrusted.** Both models are downloaded weights. `strip_hidden` drops characters a reader cannot see. `untrusted_clean` in `stt_button/cleaner.py` rejects a cleaned chunk that still contains those characters, chat-template text (`<|`, `|>`, `<think>`), a link whose letters and digits were not spoken, or a name or number that drifted to a near spelling. On a live take the phone (`TakeEngine`) and the desktop worker (`LiveTake._keep`) replace that chunk with the text as heard. The prompt is tokenized so a transcript that spells a special token stays in the user turn. The trade-off is a lost cleanup on that chunk, which is the point: dictation is often handed to an assistant or a messenger that previews links.

**Batch on a file, live chunks on a take.** `run` slices a wav with `Slicer.from_config` (at most `slice_max_s`, 30 seconds, earlier on a pause), recognizes each slice on its own, then `Cleaner.clean` chunks the transcript with `live_chunks`. A phone take and a desktop take under `dictate` do the work while the take is open. Each slice is recognized as it closes. A slice after a pause is decoded with `context_s` (4 seconds) of the speech before it, so the recognizer hears the sentence break, and each closed chunk is cleaned as it lands. A phone take that is writing into a field it can read whole uses `Slicer.fromConfigForField` instead, whose hard cut is `field_slice_max_s` (8 seconds). Chunks are whole sentences and close at `chunk_min_tokens` (128); the last sentence waits for the next slice. Parakeet is not run as a stream. sherpa-onnx's streaming Unified recomputes a long left context per chunk and runs slower than real time, so the preview model is a separate, less accurate streaming recognizer. Cleaning during the take means the stop does not wait on the whole transcript. A chunk cannot see the sentences after it, so a self-correction cue is pulled into its own chunk with the sentence before it. A take of `skip_max_words` (40) or fewer skips the cleaner unless it contains one of those cues.

**One worker, and the cleaner does not outrun its cores.** Slices and chunk cleans run one at a time, in order. On the phone, decoding both models at once made the cleaner several times slower, and giving llama.cpp more threads than the cores the process is allowed makes its workers spin at a barrier. `fit_threads_to_cores` in `cleaner_jni.cpp` sizes a persistent pool to `min(wanted, sched_getaffinity)` at the start of each generation. The trade-off is that a slice waits behind a clean. Prompt-lookup decoding is phone-only; it speeds a cleaner that mostly copies the transcript, and a near-tie can come out different from the host's plain decode.

## Build and run

### Host library

Python 3.12. From the repo root:

```sh
python -m venv .venv
. .venv/bin/activate
pip install --require-hashes -r requirements.txt
python -m pytest -q -m "not slow"          # needs no models

export STT_MODEL_DIR=~/models/stt_button   # outside the repo
python scripts/fetch_models.py unified fc-stream480 s1-mini
python -m stt_button path/to.wav
```

The three models take about 1.3 GB on disk. Without names, `fetch_models.py` also downloads the models the comparisons in `experiments/` use. `python -m stt_button` prints one JSON object with the raw text, the cleaned text, both timings, and the model names. `python -m stt_button.record --mode ramble` records a take from the microphone into `data/recordings/`; it reads WSLg's PulseAudio server, so it runs under WSL2 only.

### Android app

It needs JDK 17, an Android SDK with NDK 26.2.11394342 and CMake 3.22.1, and an arm64 phone on Android 13 or later whose CPU has the ARMv8.7 `i8mm` and `dotprod` instructions: the cleaner is compiled for them and crashes on an older core. Gboard is the keyboard it works with. In this order:

```sh
git submodule update --init                # llama.cpp
android/fetch_native.sh                    # sherpa-onnx's prebuilt arm64 libraries
cd android
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
./push_models.sh                           # copies the three models into the installed app
```

Then open the app, allow the microphone, and turn on its accessibility service. Android hides that switch for a sideloaded app until "Allow restricted settings" is chosen on the app's system page. The scripts in `android/` use the one phone attached; with several, set `ANDROID_SERIAL`, or `test.device.model` in `android/local.properties` to the model name `adb devices -l` shows.

### Desktop dictation

For Windows 11 with WSL2 and systemd. `desktop/install.sh`, run inside WSL, compiles `desktop/SttHotkey.cs` with the `csc.exe` that ships with Windows, starts it at login, and installs the socket units. The worker cleans on the CPU unless Ollama has the model under the name `config/pipeline.json` gives it:

```sh
printf 'FROM %s\nTEMPLATE {{ .Prompt }}\n' "$STT_MODEL_DIR/s1-mini/s1-mini-q4_k_m.gguf" > /tmp/Modelfile
ollama create s1-mini-stt -f /tmp/Modelfile
```

`python -m stt_button.dictate replay path/to/16khz-mono.wav` sends a wav through the installed socket and stores nothing.

## Tests

`python -m pytest -q -m "not slow"` is the default run. It does not need model files. It covers slicing, spoken punctuation, chunking, the untrusted-output rules, the shared vectors, the dictation socket protocol, and the bubble. Tests marked `slow` call the models and skip when `STT_MODEL_DIR` is unset (`pyproject.toml`).

`cd android && ./gradlew testDebugUnitTest` runs the JVM unit tests, including the same `pipeline_vectors.json` the Python suite checks. They do not load the recognizer or the cleaner.

## License

The project's own code is MIT, Copyright (c) 2026 Ethan Zhou. See `LICENSE`.

The vendored sherpa-onnx Kotlin stays Apache-2.0, and the llama.cpp submodule stays MIT. Model licenses, including the S1-mini naming clause, are in `THIRD_PARTY.md`.
