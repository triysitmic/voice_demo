# Voice Transcriber

一个基于 Android + Jetpack Compose 的低延迟语音转写示例项目。

## 项目简介

本项目提供一个单页面听写界面，支持麦克风实时录音转写，并在停止后对文本进行自动整理。项目当前集成了在线识别、文本校准、本地历史记录和多格式导出能力，适合作为语音输入、会议速记或听写类应用的基础工程。

## 主要功能

- 实时语音转写
- 在线识别引擎接入（Deepgram）
- 录音结束后的文本校准（OpenAI）
- 文本复制与系统分享
- 导出为 `TXT`、`Markdown`、`SRT`
- 本地历史听写记录查看与删除
- 麦克风权限请求与网络状态感知

## 技术栈

- Kotlin
- Jetpack Compose
- Android ViewModel
- OkHttp
- Deepgram Speech-to-Text
- OpenAI API
- Gradle Kotlin DSL

## 环境要求

- Android Studio 最新稳定版
- JDK 11
- Android SDK
- 最低 Android 版本：`minSdk 24`
- 编译目标：`compileSdk 36`

## 本地配置

在项目根目录的 `local.properties` 中添加以下配置：

```properties
deepgram.apiKey=YOUR_DEEPGRAM_KEY
openai.apiKey=YOUR_OPENAI_KEY
```

说明：

- `deepgram.apiKey` 用于在线实时识别
- `openai.apiKey` 用于停止录音后的文本校准
- 如果未配置对应密钥，相关在线能力将不可用或退化

## 运行方式

1. 使用 Android Studio 打开项目。
2. 同步 Gradle 依赖。
3. 连接真机或启动模拟器。
4. 运行 `app` 模块。
5. 首次启动后授予麦克风权限。

## 构建命令

```bash
./gradlew assembleDebug
```

## 项目结构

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

## 数据与导出

- 草稿文件保存在应用私有目录 `files/drafts/`
- 历史记录保存在应用私有目录 `files/records/`
- 导出文件保存到应用外部文档目录下的 `exports/`

## 权限说明

项目当前使用以下权限：

- `RECORD_AUDIO`：录音转写
- `INTERNET`：访问在线识别与校准服务
- `ACCESS_NETWORK_STATE`：检测网络状态

## 说明

- 当前项目为示例工程，包名仍为 `com.example.myapplication`
- 如需发布，请先替换包名、应用名、图标和签名配置
