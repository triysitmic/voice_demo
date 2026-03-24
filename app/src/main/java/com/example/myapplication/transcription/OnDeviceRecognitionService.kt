package com.example.myapplication.transcription

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.Locale

class OnDeviceRecognitionService(
    context: Context,
) : RecognitionService {

    override val engineType: RecognitionEngineType = RecognitionEngineType.OFFLINE

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var callbacks: RecognitionCallbacks? = null
    private var prewarmed = false

    override fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(appContext)

    override fun prewarm(hasMicrophonePermission: Boolean) {
        if (prewarmed || !isAvailable()) return
        Log.d(TAG, "offline prewarm hasMicPermission=$hasMicrophonePermission")
        runOnMain {
            runCatching {
                SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                    destroy()
                }
            }
        }
        prewarmed = true
    }

    override fun startListening(config: RecognitionConfig, callbacks: RecognitionCallbacks) {
        if (!isAvailable()) {
            callbacks.onError("当前设备不支持离线识别。")
            return
        }
        Log.d(TAG, "offline startListening language=${Locale.getDefault().toLanguageTag()} autoPunctuation=${config.autoPunctuation}")

        runOnMain {
            cancelInternal()
            this.callbacks = callbacks
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext).apply {
                setRecognitionListener(createRecognitionListener(config))
                startListening(createIntent())
            }
        }
    }

    override fun stopListening() {
        runOnMain {
            Log.d(TAG, "offline stopListening")
            callbacks?.onAudioCaptureEnded()
            speechRecognizer?.stopListening()
        }
    }

    override fun cancel() {
        runOnMain {
            Log.d(TAG, "offline cancel")
            cancelInternal()
        }
    }

    override fun release() {
        cancel()
    }

    private fun cancelInternal() {
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
        callbacks = null
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun createIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10_000L)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, AudioManager.STREAM_MUSIC)
        }
    }

    private fun createRecognitionListener(config: RecognitionConfig): RecognitionListener {
        return object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                Log.d(TAG, "offline readyForSpeech")
                callbacks?.onReady()
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                Log.d(TAG, "offline endOfSpeech")
                callbacks?.onAudioCaptureEnded()
            }

            override fun onError(error: Int) {
                Log.e(TAG, "offline error code=$error")
                if (error == SpeechRecognizer.ERROR_CLIENT) {
                    cancel()
                    return
                }
                val message = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_AUDIO -> "OFFLINE_RETRY"
                    else -> "离线识别暂时不可用，请重试。"
                }
                callbacks?.onError(message)
                cancel()
            }

            override fun onResults(results: Bundle?) {
                val text = TranscriptTextFormatter.normalizeFinal(
                    text = results.bestResult(),
                    autoPunctuation = config.autoPunctuation,
                )
                Log.d(TAG, "offline final transcript=${text.take(200)}")
                if (text.isBlank()) {
                    callbacks?.onError("OFFLINE_RETRY")
                } else {
                    callbacks?.onFinalTranscript(text)
                }
                cancel()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                partialResults.bestResult()
                    ?.let(TranscriptTextFormatter::normalizePartial)
                    ?.takeIf(String::isNotBlank)
                    ?.let {
                        Log.d(TAG, "offline partial transcript=${it.take(120)}")
                        callbacks?.onPartialTranscript(it)
                    }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }
    }

    private fun Bundle?.bestResult(): String {
        return this
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            .orEmpty()
            .trim()
    }

    private companion object {
        const val TAG = "VoiceTranscriber"
    }
}
