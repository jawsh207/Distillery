<img src="fastlane/metadata/android/en-US/images/icon.png" alt="" width="96" align="right">

# Distillery

On-device speech to text and text to speech for Android, powered by
[Moonshine](https://github.com/moonshine-ai/moonshine) and [Kokoro](https://huggingface.co/hexgrad/Kokoro-82M).

Distillery is a system **speech recognition service** (`android.speech.RecognitionService`). Any app
that uses Android's `SpeechRecognizer` can use it: keyboards and apps get live dictation in the
background with no popup or app switch, and apps can hand it an audio recording to transcribe.

It is also a system **text-to-speech engine** (`android.speech.tts.TextToSpeechService`) with
English Kokoro voices, for any app that reads text aloud; see [Text to speech](#text-to-speech).

- Fully on device: no network during recognition, no Google services, no account.
- Live dictation with partial results while you speak, and automatic stop after a pause.
- Recording transcription: AMR, AAC/M4A/3GP, MP3, Ogg Opus/Vorbis, FLAC, WAV or raw PCM.
- Moonshine English streaming models: **Tiny**, **Small** (default) or **Medium**.
- Text to speech with 28 English Kokoro voices, read aloud on the phone, for any app.
- **Transcribe** audio and video files: share one to Distillery or pick it in the app; label who's
  speaking (Speaker 1, Speaker 2…); copy, share, or save as text or SRT subtitles, with optional
  timestamps.
- **Read aloud** from anywhere: choose Read aloud when you select text in any app, share text to
  Distillery, or paste it in. Pause, skip and jump between sentences, change voice and speed, keep
  listening with the screen off, and save the speech as M4A or WAV.
- Material 3 Expressive UI with the system's dynamic colors.
- Android 16+ (minSdk 36), Kotlin, Jetpack Compose. Package `app.distillery.stt`.
- Apache-2.0. Every dependency and model is OSI-licensed; all licenses are shown in the app.

## Screenshots

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="200" alt="Speech to text, with a model ready"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="200" alt="Speech models"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="200" alt="Voices">

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="200" alt="Text to speech"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="200" alt="Read aloud, following along sentence by sentence"> <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6.png" width="200" alt="Transcribe a recording">

<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/7.png" width="200" alt="Downloads in dark theme">

Taken on an emulator by the Screenshots workflow (`.github/workflows/screenshots.yml`).

## Using Distillery from another app

### Live dictation

Standard `SpeechRecognizer` code works once Distillery is the default voice input:

```kotlin
val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
recognizer.setRecognitionListener(listener)
recognizer.startListening(
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true),
)
```

To use Distillery whatever the default is, name it:

```kotlin
SpeechRecognizer.createSpeechRecognizer(
    context,
    ComponentName("app.distillery.stt", "app.distillery.stt.service.DistilleryRecognitionService"),
)
```

Apps targeting Android 11+ need this in their manifest to see recognition services:

```xml
<queries>
    <intent><action android:name="android.speech.RecognitionService" /></intent>
</queries>
```

### Voice screen

Apps can also open Distillery's own voice input window with
`startActivityForResult(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), …)`. Distillery records there
as itself, so the calling app needs no microphone permission and nothing depends on that app being in
the foreground. The text comes back in `RecognizerIntent.EXTRA_RESULTS` when you pause or tap Done;
only the final text is returned. `EXTRA_PROMPT`, `EXTRA_LANGUAGE_MODEL`, the silence-length extras and
`EXTRA_MASK_OFFENSIVE_WORDS` are honoured.

### Transcribing a recording

Pass the file as `EXTRA_AUDIO_SOURCE`. Leave out the encoding extras for an encoded file; Distillery
recognizes the format and decodes it with the phone's own decoders.

```kotlin
val file = ParcelFileDescriptor.open(audioFile, ParcelFileDescriptor.MODE_READ_ONLY)
recognizer.setRecognitionListener(object : RecognitionListener {
    override fun onResults(results: Bundle) {
        val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        file.close()
        // use the transcript
    }
    override fun onError(error: Int) { file.close() /* retry later on ERROR_RECOGNIZER_BUSY */ }
    // ...
})
recognizer.startListening(
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, file),
)
```

How recordings are handled:

- The whole recording is transcribed. Pauses and leading silence don't end it (unless the caller sets
  `EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS`), and there's no no-speech timeout. A recording
  with no speech ends with `ERROR_NO_MATCH`.
- It's read as fast as the phone can recognize it, not in real time.
- 8 kHz telephone audio is fine; Moonshine resamples internally. Stereo is downmixed.
- Encoded audio may also arrive over a pipe; Distillery copies it to a private temporary file for the
  decoder and deletes it when done.
- For raw PCM, set `EXTRA_AUDIO_SOURCE_ENCODING` (8-bit, 16-bit or float),
  `EXTRA_AUDIO_SOURCE_SAMPLING_RATE` and `EXTRA_AUDIO_SOURCE_CHANNEL_COUNT`, as the platform documents.
- `EXTRA_SEGMENTED_SESSION` with `EXTRA_AUDIO_SOURCE` returns one `onSegmentResults` per phrase, then
  `onEndOfSegmentedSession`, if you want the text broken up.
- No microphone is opened. Distillery creates the caller's attribution context for these requests, which
  should let callers without `RECORD_AUDIO` use it; verify this on a device if your app lacks the
  permission.
- One session runs at a time. If dictation is in progress, the request fails with
  `ERROR_RECOGNIZER_BUSY`; retry later.

### What Distillery sends back

| Callback | When |
| --- | --- |
| `onReadyForSpeech` | Audio source is open. Microphone audio is buffered from here even while the model loads. |
| `onRmsChanged` | Every ~50 ms, roughly −2 to 10 dB. |
| `onBeginningOfSpeech` | Moonshine opened the first phrase. |
| `onPartialResults` | Each time the running text changes (only with `EXTRA_PARTIAL_RESULTS`). Holds the whole text so far, not a delta. |
| `onEndOfSpeech` | Pause detected, `stopListening()` called, or the recording ended. |
| `onResults` | Final text, one candidate in `RESULTS_RECOGNITION`. |
| `onSegmentResults` / `onEndOfSegmentedSession` | Instead of `onResults` when `EXTRA_SEGMENTED_SESSION` is set. |
| `onError` | See below. Exactly one of `onResults`/`onError`/`onEndOfSegmentedSession` ends each session, and nothing is sent after `cancel()`. |

| Error | Meaning |
| --- | --- |
| `ERROR_SPEECH_TIMEOUT` | Live dictation: nobody spoke within 6 s. |
| `ERROR_NO_MATCH` | Finished, but no words were recognized. |
| `ERROR_LANGUAGE_NOT_SUPPORTED` | `EXTRA_LANGUAGE` isn't English. |
| `ERROR_LANGUAGE_UNAVAILABLE` | No model downloaded yet (Distillery also posts a notification). |
| `ERROR_INSUFFICIENT_PERMISSIONS` | Live dictation: the caller or Distillery lacks microphone permission. |
| `ERROR_AUDIO` | The microphone failed, or the recording couldn't be read or decoded. |
| `ERROR_RECOGNIZER_BUSY` | Another session is running. |
| `ERROR_SERVER` | The engine failed unexpectedly. |

Distillery also answers `checkRecognitionSupport` and `triggerModelDownload`.

## Making Distillery the default voice input

The app walks through this. Open the system speech settings and pick
**Distillery (Moonshine, on-device)**:

Settings › System › **Languages** (called **Language & region** on newer Android 16 releases and on
GrapheneOS) › **Speech** › **Voice input**.

This is not the *Default digital assistant* setting, which lists only full assistant apps. Android
has no shortcut that opens Voice input directly, so the app's button opens the Languages page.

If the phone's digital assistant keeps resetting it, set the assistant to None, or use ADB:

```sh
adb shell settings put secure voice_recognition_service app.distillery.stt/.service.DistilleryRecognitionService
```

### About `createOnDeviceSpeechRecognizer()`

Android routes `SpeechRecognizer.createOnDeviceSpeechRecognizer()` to the single service named by the
phone maker in `config_defaultOnDeviceSpeechRecognitionService`; apps and users can't change it (the
platform only allows a 60-second override for testing, behind a system permission). Distillery is a
complete on-device recognizer and works if a ROM points that setting at it, but on a stock phone apps
should use `createSpeechRecognizer()`, by default or by component as above.

## How it works

```
calling app ──SpeechRecognizer──▶ system_server ──binds──▶ DistilleryRecognitionService
                                                            │
                          RecognitionSession (one per startListening)
          ┌─────────────────────────────┴───────────────────────────────┐
 audio reader (IO thread)                                  recognizer (Moonshine thread)
 microphone via the caller's attribution context,          Transcriber.addAudio → phrase events
 or a recording decoded with MediaExtractor/MediaCodec     → onBeginningOfSpeech / onPartialResults
 → frames queue, onRmsChanged                              Endpointer → stop → onResults
```

- `service/DistilleryRecognitionService.kt`: the Android-facing service (request parsing, permission and
  model checks, support and download queries).
- `service/RecognitionSession.kt` runs one session; `Endpointer.kt` decides when speech is over;
  `TranscriptBuffer.kt` assembles Moonshine's phrases into text.
- `service/AudioInput.kt` reads the microphone or raw PCM; `RecordingInput.kt` detects and decodes
  recordings.
- `engine/SpeechEngine.kt` keeps the loaded model in memory between sessions (released after 3 idle
  minutes) and confines every Moonshine call to one thread.
- `engine/ModelLicensePolicy.kt` allows only the MIT-licensed English streaming models and checks each
  download manifest before fetching anything.

## Models and licensing

| Model | Parameters | WER (Open ASR avg.) | License |
| --- | --- | --- | --- |
| Tiny Streaming (English) | 34 M | 12.00% | MIT |
| Small Streaming (English) | 123 M | 7.84% | MIT |
| Medium Streaming (English) | 245 M | 6.65% | MIT |

Figures and licenses are from Moonshine v0.1.5 (`docs/models/available-models.md` and `LICENSE`).
Moonshine's LICENSE states that every streaming speech model and every English model is MIT; the only
non-MIT speech models are legacy *non-streaming* models for other languages, under the non-commercial
Moonshine AI Community License. Distillery never offers, downloads or loads those: the catalog is an
explicit allowlist, and `ModelLicensePolicy` rejects any download manifest that isn't HTTPS from
`download.moonshine.ai` in the requested English streaming model's own folder.

Models aren't bundled. The app downloads the one you pick (Wi-Fi only by default) into
`noBackupFilesDir`, using Moonshine's resumable downloader. Network access exists only for this.

Speaker labels in Transcribe use pyannote's community-1 segmentation and speaker-embedding models
(CC BY 4.0, 8.6 MB), an optional download from `download.moonshine.ai/model/diarization-community1/`.
The download is refused unless it is exactly those two files from that folder (`SpeakerModel`).

## Text to speech

Distillery is also an English text-to-speech engine, built on Moonshine's
synthesizer with the Kokoro-82M voices (Apache-2.0), 28 American and British
voices downloaded on request. Pick a voice
under Voices, then choose Distillery as the preferred engine in
Settings › Accessibility › Text-to-speech output (or System › Languages ›
Text-to-speech output, depending on the phone).

Words are pronounced from misaki's English lexicons (Apache-2.0), the
dictionaries Kokoro was trained with, regenerated by `tools/build-tts-lexicon.py`.
Words not in them are guessed by Distillery's own letter-to-sound model, trained on
those lexicons by `tools/train-word-guesser.py`. Words with several readings ("read",
"record", "present") are told apart by a small part-of-speech tagger trained
by `tools/train-pos-tagger.py` on the Universal Dependencies English Web
Treebank; the model is CC BY-SA 4.0. The lexicons, guessers and tagger
aren't in the APK: they live in `tts-data/`, are published as a release, and
download with the first voice of each accent, checked against the SHA-256 sums
in `app/src/main/assets/tts/data.properties` (`tools/tts-data.py`). Built-in
fixes live in `app/src/main/assets/tts/pronunciations.tsv`, and users can add their own under
Text to speech › Pronunciations.

None of Moonshine's English pronunciation data is used: Moonshine hasn't
stated its license. Moonshine's engine needs files at those paths to start, so
Distillery puts small stand-ins there (`tools/make-g2p-standin.py`) and never
downloads the originals. Everything text to speech uses is open source.

Voice cloning isn't offered: the cloning model was trained on non-commercial
data, and `TtsLicensePolicy` refuses its files. Kokoro needs operators that
Moonshine's cut-down ONNX Runtime lacks, so Distillery builds its own from
source: the same version, with only the operators its models use (see
[docs/BUILDING.md](docs/BUILDING.md#onnx-runtime)).

## Building

See [docs/BUILDING.md](docs/BUILDING.md), including the from-source build for F-Droid.

```sh
./gradlew assembleDebug
./gradlew testDebugUnitTest
```

## How it works

[docs/HOW-IT-WORKS.md](docs/HOW-IT-WORKS.md) explains what Distillery does and where, in plain
language. To change the code, see [CONTRIBUTING.md](CONTRIBUTING.md).

## Zapstore

Distillery is set up for [Zapstore](https://zapstore.dev), the Nostr app store. `zapstore.yaml` is
the listing: where releases come from (each GitHub release's signed `Distillery-X.Y.Z.apk` and its notes)
and the text the store shows.

Releases reach Zapstore through **Actions › Zapstore publish**, run from a phone after each
release. It needs a signer app that holds your Nostr key, such as Amber or nsec.app:

1. In the signer, make a bunker connection and copy its `bunker://` link.
2. Here, under **Settings › Secrets and variables › Actions**, add it as a secret named
   `SIGN_WITH`. The same link works for every app and every run.
3. Open **Actions › Zapstore publish › Run workflow**, give your `npub` and run it. Keep the
   signer open: it asks you to approve the connection, within three minutes, then each
   signature.

The first run also claims the app for your key, signing Zapstore's claim with the release key
from this repository's secrets; the key never leaves the run. A claim lasts about two years.
The run builds Zapstore's own publishing tool, zsp, with one added file
(`.github/zapstore/ci_proof_signer.go`) that does that signing. A small patch beside it
(`zsp-signer.patch`) keeps a relay that is down from blocking the request to your signer. The listing shows on zapstore.dev a few minutes
after a run. **Dry run** checks everything (listing, APK, claim) without a signer and sends
nothing.

**Zapstore claim** does the claim alone, for the **Claim this app** button on zapstore.dev:
paste the message it asks you to sign into **Actions › Zapstore claim › Run workflow**, then
copy the `signature:` and `cert:` lines from the run's summary back into the claim dialog.

## License

Distillery is licensed under the [Apache License, Version 2.0](LICENSE); see also [NOTICE](NOTICE).
Versions up to and including 0.2.2 were released under the GNU General Public License, version 3 or
later, and remain available under it.

Third-party licenses are listed in the app (Licenses screen) and their texts are in
`app/src/main/assets/licenses/`.
