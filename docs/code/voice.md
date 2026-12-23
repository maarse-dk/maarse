# voice: voice messages, the Android native library and picture preparation

<!-- relies:
maarse-voice/src/lib.rs::mode@6d2af434c455,
maarse-voice/src/lib.rs::encode@a96e2d490e36,
maarse-voice/src/lib.rs::decode@98bc94e74ab4,
maarse-voice/src/lib.rs::wasm::voice_alloc@9dac491aa01a,
maarse-voice/src/lib.rs::wasm::voice_free@e0f2cbbd9049,
maarse-voice/src/lib.rs::wasm::voice_encode@6cf4a84c12da,
maarse-voice/src/lib.rs::wasm::voice_decode@a7ce29a0e6e1,
maarse-voice/src/lib.rs::wasm::voice_result_ptr@b5a81c9a7f25,
maarse-android/src/lib.rs::Java_dk_maarse_app_Voice_encode@7f31eee91406,
maarse-android/src/lib.rs::Java_dk_maarse_app_Voice_decode@47dc73f33b5b,
maarse-android/src/lib.rs::Java_dk_maarse_app_HostService_runHost@5461d568da7d,
maarse-android/src/lib.rs::Java_dk_maarse_app_Games_nativeCall@d236184e36f5,
maarse-android/src/lib.rs::Java_dk_maarse_app_Games_nativeWordList@28d43797eca2,
maarse-android/src/lib.rs::Java_dk_maarse_app_Games_nativeWordListGz@a1797bea2b9d,
android/app/src/main/java/dk/maarse/app/Media.kt::Voice::seconds@13f596db1c86,
android/app/src/main/java/dk/maarse/app/Media.kt::VoiceRecorder::start@5f9714f8d4fa,
android/app/src/main/java/dk/maarse/app/Media.kt::VoiceRecorder::stop@63c41dd94979,
android/app/src/main/java/dk/maarse/app/Media.kt::VoiceRecorder::cancel@386a58059274,
android/app/src/main/java/dk/maarse/app/Media.kt::VoicePlayer::play@80c07b4d9fa3,
android/app/src/main/java/dk/maarse/app/Media.kt::Images::clean@173c0264b8dc,
android/app/src/main/java/dk/maarse/app/Media.kt::Images::shrink@4ed898d4f7ba,
android/app/src/main/java/dk/maarse/app/Media.kt::Images::grey@301bf3237779,
android/app/src/main/java/dk/maarse/app/Media.kt::Images::dots@8cdcf95fc20d,
android/app/src/main/java/dk/maarse/app/Media.kt::Images::loraSecs@c8576f9b4ee5,
android/app/src/main/java/dk/maarse/app/Media.kt::Images::thumb@1131ba1c96dd,
maarse-client/index.html::voiceModule@419e83d12d46,
maarse-client/index.html::voiceCall@a93bf5c6412b,
maarse-client/index.html::voiceStart@bb65af2099d6,
maarse-client/index.html::voiceStop@d32c2d0f4673,
maarse-client/index.html::voiceReceived@d8081e954bba,
maarse-client/index.html::wavBlob@e00ac55b8558
-->

## Purpose

Voice messages are short Codec2 recordings, small enough for LoRa. They travel as
ordinary files with MIME `audio/x-codec2`, so the host and the radio firmware do
not need to know the format. One Rust codec serves both clients: WebAssembly in
the web client, a JNI library on Android.

The component also holds things that are not voice: the whole Android JNI bridge
(`maarse-android/`, which starts the host and the games) and the picture
functions in `Media.kt`.

## Files

| File | Content |
|---|---|
| `maarse-voice/src/lib.rs` | Codec2 format, WebAssembly interface, tests |
| `maarse-android/src/lib.rs` | JNI functions of the library `maarse_android` |
| `android/app/src/main/java/dk/maarse/app/Media.kt` | `Voice`, `VoiceRecorder`, `VoicePlayer`, `Images` |
| `tools/build_voice.py` | Builds the WebAssembly and embeds it in the web client |

The web client's voice functions are in `maarse-client/index.html` (component
`web`) but are listed in this component's register.

## Format

`"C2"`, mode byte, frame count (u16, little endian), then the frames. Modes 0 to 5
are 3200, 2400, 1600, 1400, 1300 and 1200 bit/s (`mode`). Audio is 8 kHz mono,
16 bit. Both clients record with mode 5: a frame is 40 ms and 6 bytes, so 10 s
take 1505 bytes and the 20 s maximum 3005 bytes.

- `encode` fills a last incomplete frame with silence. It returns `None` for an
  unknown mode or more than 65535 frames.
- `decode` returns `None` for a short or unknown header or when frames are
  missing. Extra bytes after the last frame are ignored.

## Flow: record and send

| Step | Web | Android |
|---|---|---|
| Start | `voiceStart`, direct chats only | `VoiceRecorder.start`, asked from `ui/Chats.kt` after the microphone permission |
| Limit | stops at 20 s | stops at 20 s; `Chats.kt` then sends |
| Too short | under 0.3 s | under 0.25 s |
| Level | normalised, gain at most 8 | not changed |
| Discard | no cancel button | `VoiceRecorder.cancel` |
| Encode | `voiceEncode` after resampling to 8 kHz | `VoiceRecorder.stop` calls `Voice.encode` |
| Send | `sendFile` | `Node.sendFile`, file name `voice.c2` |

The web client sends to the
conversation that is open when recording stops, not the one it started in.

## Flow: receive and play

- Web: a received file with the voice MIME goes to `voiceReceived`, which decodes
  it with `voiceDecode` and wraps the samples with `wavBlob` for the browser's
  player.
- Android: the chat bubble calls `VoicePlayer.play`, which stops any other
  message, calls `Voice.decode` and plays through a static `AudioTrack`. `done`
  runs only when the end is reached. `Voice.seconds` reads the length from the
  header for the label (`Node.kt`).

## WebAssembly interface

`voiceModule` unpacks the module from the page's `voice-wasm` block on first use.
`voiceCall` allocates with `voice_alloc`, copies the input, calls `voice_encode`
or `voice_decode`, frees with `voice_free` and copies the result from
`voice_result_ptr`. The result length is 0 on error, and the result is valid only
until the next call. The export names are passed as strings, so the two links are
listed in `docs/code/links.tsv`.

After changing `maarse-voice`, run `python tools/build_voice.py`, then copy
`maarse-client/index.html` to `docs/denmark/client.html` (the copy must be
identical).

## The JNI bridge

`android/app/build.gradle.kts` builds `maarse-android` with `cargo ndk` before the
app. Kotlin loads it as `maarse_android`.

| Kotlin | Native function does |
|---|---|
| `HostService.runHost` | passes the arguments to `maarse_host::run` and never returns; sets server or phone mode and the phone model as the device name; sends stdout and stderr to logcat |
| `Voice.encode`, `Voice.decode` | call `maarse_voice`; return null on failure |
| `Games.nativeCall` | one games request; the reply, plus the new store on a second line if it changed |
| `Games.nativeWordList`, `nativeWordListGz` | load a word list; word count or -1 |

The host runs in its own process (`:host` in the manifest), so a fatal exit in it
does not end the user interface.

## Pictures (`Images`)

Callers are `Node.sendFile` and `ui/Chats.kt`.

- `clean` removes hidden data before a picture is sent and turns a JPEG that has
  an orientation tag. A GIF is copied unchanged, including hidden data. The
  orientation of PNG and WebP files is not read. The stripping itself is
  `ImageMeta`, outside this component.
- `shrink` lowers size and quality until the picture fits a byte limit.
- `grey` and `dots` make the small choices for LoRa. `grey` aims at 1500 bytes
  but returns the smallest attempt even if it is larger.
- `loraSecs` estimates air time, `thumb` decodes a small version for the chat.

The web client has its own picture code (`cleanPicture` in `index.html`).

## Limits and known gaps

Open items are in `docs/maybe/code-review/findings.md`, among them a crash in
`VoicePlayer.play` for a message with zero frames.
