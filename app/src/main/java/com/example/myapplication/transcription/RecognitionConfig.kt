package com.example.myapplication.transcription

data class RecognitionConfig(
    val autoPunctuation: Boolean = true,
    val hotwords: List<String> = emptyList(),
)
