# Ashling

An Android chat app that runs a language model on the phone itself. Once the
model file is downloaded there is no internet involved. Nothing is sent to a
server, and it works in aeroplane mode.

"Ashling" is the Irish word for light.

<img src="docs/screenshot.png" width="320" alt="Ashling running on a Pixel 9 Pro emulator">

There is an iPhone version too:
[Harshal-Abdulla/ashling-ios](https://github.com/Harshal-Abdulla/ashling-ios). It
has no download link, because iOS will not install an app from a website. You
build it in Xcode and run it on your own device.

## Download

Grab the APK from the [Releases page](https://github.com/Harshal-Abdulla/ashling-android/releases).

Android will warn you about installing outside the Play Store. That is expected
for a sideloaded app, so you have to allow "install unknown apps" for whatever
browser or file manager you used.

Needs Android 8.0 or newer, on a 64-bit phone. That is anything made since
about 2015. The APK only carries arm64 libraries, because shipping the 32-bit
and x86 ones as well took it from 32MB to 110MB for architectures almost nobody
runs.

## Getting a model

The app does not ship with a model, because they are too big to put in an APK.
You pick one on the Models screen and it downloads there. That screen checks how
much memory your phone has, tells you which models will run on it, and marks the
best one for it. On most phones that is Qwen 2.5 1.5B.

Six of them need no account at all.

| Model | Download | Storage | Phone memory |
|---|---|---|---|
| Qwen 2.5 1.5B (recommended) | 1.6 GB | 3.2 GB | 4 GB |
| Qwen 2.5 0.5B | 546 MB | 1.1 GB | 2 GB |
| DeepSeek R1 1.5B, slower but better at maths | 1.9 GB | 3.7 GB | 4 GB |
| Phi-4 Mini 3.8B | 3.9 GB | 7.9 GB | 8 GB, recent flagship |
| TinyLlama 1.1B | 1.1 GB | 2.3 GB | 3 GB |
| SmolLM 135M, rough answers | 166 MB | 0.3 GB | any phone |

Storage is double the download because the engine writes its own copy of the
model, arranged for your phone's processor, the first time it loads. Deleting a
model in the app removes both.

Four Gemma models are also there, but Google puts those behind Kaggle, so they
need a free Kaggle account and an API token. The app asks for them when you pick
one, and has buttons for the two pages you need:

1. Accept the [Gemma terms](https://ai.google.dev/gemma/terms) on the model page
2. In Kaggle's settings, under API, create a token. It downloads a small file
   with your username and key in it
3. Enter those in the app

## What it does

- Answers appear as they are written, and you can stop one halfway.
- Chats are saved. Open the side panel to switch between them, start a new one
  or delete one. Everything is stored in the app's own folder on the phone and
  never leaves it, not even in Android's cloud backup.
- Remembers the conversation, so follow-up questions work.
- Bold text, lists, headings and code are shown properly. Press and hold a
  message to copy or share it.
- Downloads carry on in the background, and pick up where they stopped if the
  connection drops. Each file from Hugging Face is checked against its published
  fingerprint before it is used.
- Follows the phone's light or dark mode.
- Warns you on first launch that a small model gets things wrong.

## Building it yourself

```
git clone https://github.com/Harshal-Abdulla/ashling-android.git
cd ashling-android
./gradlew assembleDebug
```

The APK ends up in `app/build/outputs/apk/debug/`.

Do not keep the project in Desktop or Documents if iCloud Drive is syncing
them. iCloud makes "file 2.xml" copies inside `app/build`, and the dex step
fails on the duplicates. Somewhere like `~/Projects` avoids it.

You need JDK 21. JDK 25 does not work with this version of the Android Gradle
plugin, and neither does Gradle 9. The wrapper pins Gradle 8.13, so that part
is handled for you.

For a release build you need a `keystore.properties` in the project root
pointing at your own signing key. It is gitignored, so without it the release
build is just unsigned rather than broken.

## Built with

| | |
|---|---|
| Kotlin | the app |
| MediaPipe Tasks GenAI 0.10.35 | running the model on-device |
| View binding, RecyclerView, Material 3 | the UI |

## How the code is laid out

Everything is in `app/src/main/java/com/example/localllm/`.

| File | Job |
|---|---|
| `MainActivity`, `ModelLibraryActivity` | the two screens, drawing only |
| `ChatViewModel` | the chats and the current reply. Survives turning the phone |
| `LlmEngine` | the only file that talks to MediaPipe |
| `PromptFormat` | turns a chat into the exact text each model was trained on |
| `ReplyFormatter`, `Markdown` | turn what comes back into something readable |
| `ModelInfo` | the list of models, and which ones fit this phone |
| `Downloads`, `ModelDownloader` | background downloads |
| `ChatStore` | saving chats to a file |

`./gradlew testDebugUnitTest` runs the tests. They need no phone or emulator,
and GitHub runs them on every push.

## Known problems

- These models have a short memory: 1280 tokens, or roughly 900 words, shared
  between the conversation and the reply. In a long chat the oldest messages are
  left out first.
- Phi-4 Mini is as large as this can go. The bigger models on Hugging Face ship
  as `.litertlm` files, which this runtime does not read, so going further would
  mean moving to LiteRT-LM.
- Generation is slow on older phones. A 2B model is a lot to ask of a mid-range
  device, and the first reply after opening the app is the slowest.
- The Kaggle key is stored in the app's private settings without extra
  encryption. Other apps cannot read it, but a rooted phone could.

## Why I built it

I wanted to learn Kotlin properly, and running a model on-device seemed a more
interesting way to do that than another to-do list. The privacy side is a real
benefit too, since nothing typed into it leaves the phone.
