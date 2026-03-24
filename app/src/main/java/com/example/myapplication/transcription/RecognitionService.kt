package com.example.myapplication.transcription

interface RecognitionService {
    val engineType: RecognitionEngineType

    fun isAvailable(): Boolean
    fun prewarm(hasMicrophonePermission: Boolean)
    fun startListening(config: RecognitionConfig, callbacks: RecognitionCallbacks)
    fun stopListening()
    fun cancel()
    fun release()
}
