# Luzen · Offline Dictation

**English** · [中文](README.md)

A **fully offline** Android speech-to-text app. It borrows the product thinking of Hex (local dictation, speak and the text appears, swappable models) and Tencent Chatterfly (live transcription, automatic sentence breaking, filler-word filtering, dark glass UI), but does exactly one thing: **turn speech into editable text**. No AI rewriting, no cloud API, no account.

- Package name: `com.luzen`
- Stack: Kotlin + Android Views, minSdk 26, targetSdk 34
- ASR engine: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (C++ / ONNX Runtime, on-device CPU inference)
- Version: `6.13` (versionCode 64)

## Features

| Capability | Implementation |
| --- | --- |
| Live dictation | Streaming Zipformer (Chinese, INT8) emits text as you speak |
| Post-stop refine | Offline Paraformer / SenseVoice, re-runs sentence by sentence after silence splitting |
| Long sessions | Foreground service recording, silence-based segmentation, consecutive sentences accumulate into one note |
| Scene presets | Quick / Discussion / Meeting — tune pause threshold, max segment length and strategy |
| Punctuation | Live: endpoint detection + punctuation; Refine: full-width punctuation inserted at pauses |
| Filler removal | Rule-based removal of 嗯/呃/诶/哎/唔/额 at pause boundaries |
| Terms & homophones | 98 built-in dev hotwords, 74 homophone corrections, both user-editable |
| Text editing | Editable result; copy, share, save |
| History | Local JSON; editable titles, tags, keyword search, filter by tag/engine, sort by time/duration/title |
| Lyric-style review | Detail page aligns each audio segment with its text; highlight follows playback, with a progress bar you can tap or drag to seek |
| Export | Copy/share a single note, export all as txt |
| Model manager | One-time in-app download, local `.tar.bz2` import, size accounting, delete |
| Strict offline | Hides every download entry point; only local model import remains |
| Bilingual UI | Chinese / English switchable instantly across the whole app, no restart |

## Privacy

- Audio segments are written to the app's private directory (`filesDir/segments`) only for local playback and refinement; nothing is uploaded and recognition never touches the network.
- Permissions exist only for recording and model download: `RECORD_AUDIO`, `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`. The network is used solely for model download, and that entry point is hidden in strict-offline mode.
- No account, no analytics SDK, no ads, no crash reporting.

## UI

Dark glass aesthetic with a single teal accent. Home = brand + engine status + last note + three scene chips + 70dp pill record button. History = card list + bottom filter sheet. Detail = full-page reader (editable title / body / tags / progress bar / four actions / full-width "Copy all"). Settings = engine, models, scenes, hotwords, corrections, privacy, about.

## Project layout

```
app/src/main/java/com/luzen/
├── App.kt              Entry point, initializes Prefs / models
├── Prefs.kt            Local preferences (including UI language)
├── I18n.kt             Chinese/English dictionary + layout string replacement (L.s / L.t / L.applyActivity)
├── MainActivity.kt     Home: recording, live text, refine on stop, copy/share, language self-check
├── RecordingService.kt Foreground service recording (survives lock screen and background)
├── Recorder.kt         16 kHz mono PCM capture
├── AsrEngine.kt        sherpa-onnx wrapper (streaming / offline)
├── AudioSplit.kt       Split audio at silences
├── SegmentStore.kt     Segment audio and segment text (wav + JSON)
├── SegmentPlayer.kt    Sequential multi-segment playback, seek, tick callback
├── Lyrics.kt           Text-to-timeline alignment (using real per-segment durations)
├── TextPost.kt         Fillers, sentence splitting, punctuation, English initials, term normalization
├── Hotwords.kt         Built-in dev hotwords
├── Corrections.kt      Built-in homophone corrections
├── Models.kt           Model catalog + download + unpack + local import
├── HistoryStore.kt     Local history storage
├── TagStore.kt         Tag storage
├── HistoryActivity.kt  History list, filter sheet, detail page, lyric-style playback
├── SettingsActivity.kt Settings, model repo, hotword/correction editors, language switch
├── WaveformView.kt     Waveform view
└── SimpleSwitch.kt     Custom-drawn switch
```

## Models

On first run, install at least one **streaming engine** from Settings → Offline models. Refine engines are optional but improve accuracy.

| Model | Size | Notes |
| --- | --- | --- |
| `sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30` | ~127 MB | Live dictation, required |
| `sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17` | ~155 MB | Refine, Chinese-enhanced, punctuation and number normalization included |
| `sherpa-onnx-paraformer-zh-int8-2025-10-07` | ~217 MB | Refine, Chinese standard (no punctuation, inserted at pauses) |

All downloads come from the official k2-fsa/sherpa-onnx releases:

```
https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/<name>.tar.bz2
```

Model files are not shipped with this repo. To avoid downloading, copy the `.tar.bz2` to the phone and use "Import model from local file" (works in strict-offline mode too).

## Build

Requirements: JDK 17, Android SDK (platform 34 / build-tools 34.0.0).

```bash
echo "sdk.dir=/path/to/Android/sdk" > local.properties
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk
```

To build only for your own phone, drop the extra ABIs (APK shrinks from ~150 MB to ~36 MB):

```bash
./gradlew assembleDebug -Pabi=arm64-v8a
```

The ASR runtime comes from Maven Central: `com.bihe0832.android:lib-sherpa-onnx:6.25.21` (official Android packaging of sherpa-onnx with arm64-v8a / armeabi-v7a / x86 / x86_64 JNI libs). If you prefer to compile the engine yourself, swap in your own `sherpa-onnx.aar`; the Kotlin-side `com.k2fsa.sherpa.onnx.*` API stays the same.

## Tests

```bash
./gradlew testDebugUnitTest
```

21 JVM unit tests (Robolectric in offline mode): `TextPostTest` (splitting/punctuation/fillers/terms), `CorrectionsTest` (homophone corrections), `LayoutInflateTest` (layouts inflate), `UiSmokeTest` (key views and labels exist).

## Internationalization

- `L.s(zh)` looks up English by the Chinese original as the key; templates containing `${}` use inline bilingual `L.t(zh, en)`.
- `L.applyActivity()` walks TextViews after `setContentView` and replaces hard-coded Chinese in layouts.
- Each screen remembers the language it was rendered with; `onResume` compares it with the current language and calls `recreate()` on mismatch, so switching takes effect **immediately** when you navigate back.
- Recognition data (hotword and correction tables) is user content and is left untranslated.

## Known limitations

- Refinement keeps only the first 6 minutes of audio and transcribes sentence by sentence (≤20 s each) to avoid sustained CPU load and heat.
- Punctuation is a **rule + pause** approach, not a punctuation model; results are editable, so give long text a read-through.
- Chinese recognition only (English words can be mixed in); no multilingual support.
- Lyric alignment accuracy depends on segment boundaries; characters crossing a boundary may be off by one step.
- No system IME integration or global dictation overlay yet (an `AccessibilityService` or IME shell could be added later).
- Speaker diarization (A/B labels) is not implemented.

## License

Code is MIT (see [LICENSE](LICENSE)). Models and the sherpa-onnx runtime are Apache-2.0, credited to their respective authors.
