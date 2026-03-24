# Voice Transcriber

An Android + Jetpack Compose demo project for low-latency voice transcription.

## Overview

This project provides a single-screen dictation experience with live microphone transcription and post-processing after recording stops. It currently includes online recognition, text calibration, local history management, and multi-format export, making it a solid starter for note-taking, dictation, or meeting transcription apps.

## Features

- Real-time voice transcription
- Online recognition via Deepgram
- Post-recording text calibration via OpenAI
- Copy to clipboard and system share support
- Export to `TXT`, `Markdown`, and `SRT`
- Local history viewing and deletion
- Microphone permission handling and network awareness

## Tech Stack

- Kotlin
- Jetpack Compose
- Android ViewModel
- OkHttp
- Deepgram Speech-to-Text
- OpenAI API
- Gradle Kotlin DSL

## Requirements

- Latest stable Android Studio
- JDK 11
- Android SDK
- Minimum Android version: `minSdk 24`
- Compile target: `compileSdk 36`

## Local Configuration

Add the following entries to `local.properties` in the project root:

```properties
deepgram.apiKey=YOUR_DEEPGRAM_KEY
openai.apiKey=YOUR_OPENAI_KEY
```

Notes:

- `deepgram.apiKey` is used for online real-time recognition
- `openai.apiKey` is used for transcript calibration after recording stops
- If a key is missing, the related online capability will be unavailable or degraded

## Run

1. Open the project in Android Studio.
2. Sync Gradle dependencies.
3. Connect a device or start an emulator.
4. Run the `app` module.
5. Grant microphone permission on first launch.

## Build

```bash
./gradlew assembleDebug
```

## Project Structure

```text
app/src/main/java/com/example/myapplication/
├── MainActivity.kt
├── ui/
│   ├── VoiceTranscriberScreen.kt
│   └── VoiceTranscriberViewModel.kt
└── transcription/
    ├── DeepgramRecognitionService.kt
    ├── OnDeviceRecognitionService.kt
    ├── OpenAiCalibrationService.kt
    └── ...
```

## Storage and Export

- Draft files are stored under the app-private `files/drafts/` directory
- History records are stored under the app-private `files/records/` directory
- Exported files are written to the app external documents `exports/` directory

## Permissions

The app currently requests:

- `RECORD_AUDIO` for speech capture
- `INTERNET` for online recognition and calibration
- `ACCESS_NETWORK_STATE` for network quality checks

## Notes

- This is still a sample project and currently uses the package name `com.example.myapplication`
- Before shipping, update the package name, app name, icons, and signing configuration
