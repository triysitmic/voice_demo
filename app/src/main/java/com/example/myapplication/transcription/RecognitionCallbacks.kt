package com.example.myapplication.transcription

interface RecognitionCallbacks {
    fun onReady()
    fun onAudioCaptureEnded()
    fun onPartialTranscript(text: String)
    fun onFinalTranscript(text: String)
    fun onError(message: String)
}
