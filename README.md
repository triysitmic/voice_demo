# Voice Transcriber Demo

Android Compose demo for low-latency voice transcription.

## Features

- Real-time online transcription with Deepgram
- Single-screen dictation UI
- Local history saving and viewing
- Export to TXT / Markdown / SRT
- Post-processing text calibration with OpenAI after stop

## Stack

- Kotlin
- Jetpack Compose
- OkHttp
- Deepgram STT
- OpenAI Responses API

## Local Setup

Add these keys to `local.properties`:

```properties
deepgram.apiKey=YOUR_DEEPGRAM_KEY
openai.apiKey=YOUR_OPENAI_KEY
```

## Build

```bash
./gradlew assembleDebug
```

## GitHub

This project is prepared for GitHub management with:

- repository-level `.gitignore`
- `.gitattributes`
- `main` branch initialization
