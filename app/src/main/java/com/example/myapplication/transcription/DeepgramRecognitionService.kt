package com.example.myapplication.transcription

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.example.myapplication.BuildConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class DeepgramRecognitionService(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RecognitionService {

    override val engineType: RecognitionEngineType = RecognitionEngineType.ONLINE

    private val appContext = context.applicationContext
    private val apiKey = BuildConfig.DEEPGRAM_API_KEY
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val serviceScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private var callbacks: RecognitionCallbacks? = null
    private var audioRecord: AudioRecord? = null
    private var prewarmedAudioRecord: AudioRecord? = null
    private var streamSocket: WebSocket? = null
    private var captureJob: Job? = null
    private var transportJob: Job? = null
    private var collectorJob: Job? = null
    private var connectTimeoutJob: Job? = null
    private var audioChannel: Channel<ByteArray>? = null
    private var activeConfig: RecognitionConfig = RecognitionConfig()
    private val isCapturing = AtomicBoolean(false)
    private val isFinalizing = AtomicBoolean(false)
    private val finalDelivered = AtomicBoolean(false)
    private val socketOpened = AtomicBoolean(false)
    private val finalSegments = mutableListOf<String>()
    private val sessionIds = AtomicLong(0L)
    private var activeSessionId: Long = 0L
    private var prewarmed = false
    private val normalizedLanguage = resolveLanguage(Locale.getDefault())
    private val preferredModel = resolveModel(normalizedLanguage)

    override fun isAvailable(): Boolean = apiKey.isNotBlank()

    override fun prewarm(hasMicrophonePermission: Boolean) {
        Log.d(TAG, "deepgram prewarm hasMicPermission=$hasMicrophonePermission")
        if (hasMicrophonePermission) {
            warmAudioChain()
        }
        prewarmed = true
    }

    override fun startListening(config: RecognitionConfig, callbacks: RecognitionCallbacks) {
        if (!isAvailable()) {
            callbacks.onError("在线识别未配置。")
            return
        }
        Log.d(TAG, "deepgram startListening model=$preferredModel language=$normalizedLanguage autoPunctuation=${config.autoPunctuation} hotwords=${config.hotwords}")

        cancel()
        this.callbacks = callbacks
        this.activeConfig = config
        activeSessionId = sessionIds.incrementAndGet()
        finalSegments.clear()
        isCapturing.set(false)
        isFinalizing.set(false)
        finalDelivered.set(false)
        socketOpened.set(false)
        val channel = Channel<ByteArray>(capacity = PREBUFFERED_CHUNKS)
        audioChannel = channel
        startBufferedCaptureBeforeSocket()
        scheduleConnectTimeout(activeSessionId)
        streamSocket = openStreamingSocket(
            config = config,
            sessionId = activeSessionId,
        )
    }

    override fun stopListening() {
        if (!isCapturing.compareAndSet(true, false)) return
        Log.d(TAG, "deepgram stopListening")
        callbacks?.onAudioCaptureEnded()
        audioRecord?.stopSafely()
        isFinalizing.set(true)
    }

    override fun cancel() {
        Log.d(TAG, "deepgram cancel")
        releaseSession(clearCallbacks = true)
    }

    override fun release() {
        cancel()
        serviceScope.cancel()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun startBufferedCaptureBeforeSocket() {
        val channel = audioChannel
        startAudioCapture(
            onChunk = { chunk ->
                if (channel?.trySend(chunk)?.isSuccess != true) {
                    Log.v(TAG, "deepgram prebuffer full; dropping chunk size=${chunk.size}")
                }
            },
            onCompleted = {
                channel?.close()
            },
        )
    }

    private fun startTransportPipeline(webSocket: WebSocket) {
        if (audioChannel == null) {
            audioChannel = Channel(capacity = PREBUFFERED_CHUNKS)
            return
        }

        transportJob = serviceScope.launch {
            audioChannel?.consumeEach { chunk ->
                Log.v(TAG, "deepgram send chunk size=${chunk.size}")
                webSocket.send(chunk.toByteString(0, chunk.size))
            }
            Log.d(TAG, "deepgram finalize stream")
            webSocket.send("""{"type":"Finalize"}""")
        }
    }

    private fun startAudioCapture(
        onChunk: (ByteArray) -> Unit,
        onCompleted: () -> Unit,
    ) {
        val recorder = obtainRecorder()
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "deepgram recorder unavailable")
            callbacks?.onError("无法开始录音。")
            releaseSession(clearCallbacks = true)
            return
        }

        audioRecord = recorder
        isCapturing.set(true)

        captureJob = serviceScope.launch {
            val buffer = ByteArray(CHUNK_SIZE_BYTES)
            try {
                recorder.startRecording()
                Log.d(TAG, "deepgram audio capture started chunkSize=$CHUNK_SIZE_BYTES")
                while (isCapturing.get()) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        onChunk(buffer.copyOf(read))
                    }
                }
            } catch (_: Throwable) {
                Log.e(TAG, "deepgram audio capture failed")
                callbacks?.onError("听写已暂停")
            } finally {
                Log.d(TAG, "deepgram audio capture finished")
                recorder.stopSafely()
                recorder.release()
                if (audioRecord === recorder) {
                    audioRecord = null
                }
                if (prewarmed) {
                    warmAudioChain()
                }
                onCompleted()
            }
        }
    }

    private fun openStreamingSocket(
        config: RecognitionConfig,
        sessionId: Long,
    ): WebSocket {
        val request = Request.Builder()
            .url(buildStreamingUrl(config))
            .addHeader("Authorization", "Token $apiKey")
            .build()

        return client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!isCurrentSession(webSocket, sessionId)) {
                        webSocket.close(1000, "stale-session")
                        return
                    }
                    connectTimeoutJob?.cancel()
                    connectTimeoutJob = null
                    socketOpened.set(true)
                    Log.d(TAG, "deepgram websocket open")
                    callbacks?.onReady()
                    startTransportPipeline(webSocket)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!isCurrentSession(webSocket, sessionId)) return
                    Log.v(TAG, "deepgram websocket message=${text.take(240)}")
                    handleStreamingMessage(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!isCurrentSession(webSocket, sessionId)) return
                    val cancelled = t.message?.contains("canceled", ignoreCase = true) == true ||
                        t.message?.contains("closed", ignoreCase = true) == true
                    if (cancelled) {
                        Log.d(TAG, "deepgram websocket cancelled message=${t.message}")
                        return
                    }
                    connectTimeoutJob?.cancel()
                    connectTimeoutJob = null
                    val responseSummary = "code=${response?.code} message=${response?.message} headers=${response?.headers}"
                    val throwableSummary = "type=${t.javaClass.simpleName} message=${t.message}"
                    Log.e(TAG, "deepgram websocket failure $responseSummary $throwableSummary", t)
                    callbacks?.onError(
                        if (response?.code == 401) {
                            "ONLINE_AUTH_UNAUTHORIZED"
                        } else {
                            "NETWORK_WEAK"
                        },
                    )
                    releaseSession(clearCallbacks = true)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!isCurrentSession(webSocket, sessionId)) return
                    connectTimeoutJob?.cancel()
                    connectTimeoutJob = null
                    Log.d(TAG, "deepgram websocket closed code=$code reason=$reason")
                    releaseSession(clearCallbacks = true)
                }
            },
        )
    }

    private fun isCurrentSession(webSocket: WebSocket, sessionId: Long): Boolean {
        return sessionId == activeSessionId && webSocket === streamSocket
    }

    private fun scheduleConnectTimeout(sessionId: Long) {
        connectTimeoutJob?.cancel()
        connectTimeoutJob = serviceScope.launch {
            delay(CONNECT_TIMEOUT_MS)
            if (sessionId == activeSessionId && !socketOpened.get()) {
                Log.e(TAG, "deepgram websocket open timeout after ${CONNECT_TIMEOUT_MS}ms")
                callbacks?.onError("ONLINE_CONNECT_TIMEOUT")
                releaseSession(clearCallbacks = true)
            }
        }
    }

    private fun warmAudioChain() {
        if (prewarmedAudioRecord != null) return
        val recorder = createRecorder() ?: return
        prewarmedAudioRecord = recorder
        serviceScope.launch {
            runCatching {
                val buffer = ByteArray(CHUNK_SIZE_BYTES)
                recorder.startRecording()
                recorder.read(buffer, 0, buffer.size)
                recorder.stopSafely()
                Log.d(TAG, "deepgram audio chain prewarmed")
            }.onFailure {
                Log.d(TAG, "deepgram audio chain prewarm failed: ${it.message}")
                recorder.release()
                if (prewarmedAudioRecord === recorder) {
                    prewarmedAudioRecord = null
                }
            }
        }
    }

    private fun obtainRecorder(): AudioRecord? {
        val warmRecorder = prewarmedAudioRecord
        if (warmRecorder != null && warmRecorder.state == AudioRecord.STATE_INITIALIZED) {
            prewarmedAudioRecord = null
            Log.d(TAG, "deepgram reuse prewarmed recorder")
            return warmRecorder
        }
        prewarmedAudioRecord = null
        return createRecorder()
    }

    private fun createRecorder(): AudioRecord? {
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) {
            Log.e(TAG, "deepgram invalid minBufferSize=$minBufferSize")
            return null
        }
        return AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBufferSize, CHUNK_SIZE_BYTES * 4),
        ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }?.also {
            Log.d(TAG, "deepgram recorder created buffer=${maxOf(minBufferSize, CHUNK_SIZE_BYTES * 4)}")
        }
    }

    fun transcribeBufferedAudio(
        pcmAudio: ByteArray,
        config: RecognitionConfig,
        callbacks: RecognitionCallbacks,
    ) {
        if (!isAvailable()) {
            callbacks.onError("在线识别未配置。")
            return
        }
        Log.d(TAG, "deepgram prerecorded request model=$preferredModel language=$normalizedLanguage bytes=${pcmAudio.size}")
        serviceScope.launch {
            try {
                val request = Request.Builder()
                    .url(buildPrerecordedUrl(config))
                    .addHeader("Authorization", "Token $apiKey")
                    .post(
                        pcmAudio.toWaveFile(
                            sampleRate = SAMPLE_RATE,
                            channels = 1,
                            bitsPerSample = 16,
                        ).toRequestBody("audio/wav".toMediaType()),
                    )
                    .build()

                client.newCall(request).execute().use { response ->
                    Log.d(TAG, "deepgram prerecorded response code=${response.code}")
                    if (!response.isSuccessful) {
                        callbacks.onError(
                            if (response.code == 401) {
                                "ONLINE_AUTH_UNAUTHORIZED"
                            } else {
                                "NETWORK_WEAK"
                            },
                        )
                        return@use
                    }
                    val transcript = response.body
                        ?.string()
                        ?.extractTranscript()
                        .orEmpty()
                    Log.d(TAG, "deepgram prerecorded transcript=${transcript.take(200)}")
                    if (transcript.isBlank()) {
                        callbacks.onError("没有识别到清晰语音。")
                    } else {
                        callbacks.onFinalTranscript(transcript)
                    }
                }
            } catch (_: Throwable) {
                callbacks.onError("NETWORK_WEAK")
            }
        }
    }

    private fun handleStreamingMessage(message: String) {
        val payload = runCatching { JSONObject(message) }.getOrNull() ?: return
        if (payload.optString("type") != "Results") return

        val rawTranscript = payload
            .optJSONObject("channel")
            ?.optJSONArray("alternatives")
            ?.optJSONObject(0)
            ?.optString("transcript")
            .orEmpty()
            .trim()

        val isFinal = payload.optBoolean("is_final")
        val fromFinalize = payload.optBoolean("from_finalize")
        val speechFinal = payload.optBoolean("speech_final")
        val transcript = if (isFinal) {
            TranscriptTextFormatter.normalizeFinal(
                text = rawTranscript,
                autoPunctuation = activeConfig.autoPunctuation,
            )
        } else {
            TranscriptTextFormatter.normalizePartial(rawTranscript)
        }
        if (transcript.isBlank()) return
        Log.d(TAG, "deepgram transcript final=$isFinal speechFinal=$speechFinal fromFinalize=$fromFinalize text=${transcript.take(160)}")

        if (isFinal) {
            finalSegments += transcript
            val merged = TranscriptTextFormatter.joinSegments(finalSegments)
            callbacks?.onPartialTranscript(merged)
            callbacks?.onFinalTranscript(transcript)
            if (isFinalizing.get() || fromFinalize) {
                finalDelivered.set(true)
                streamSocket?.close(1000, "done")
            }
        } else {
            callbacks?.onPartialTranscript(TranscriptTextFormatter.joinSegments(finalSegments + transcript))
        }
    }

    private fun buildStreamingUrl(config: RecognitionConfig): String {
        val query = mutableListOf(
            "model=$preferredModel",
            "language=${urlEncode(normalizedLanguage)}",
            "smart_format=true",
            "interim_results=true",
            "encoding=linear16",
            "sample_rate=$SAMPLE_RATE",
            "channels=1",
            "endpointing=400",
        )
        if (config.autoPunctuation) {
            query += "punctuate=true"
            query += "dictation=true"
        }
        query += buildVocabularyParams(config.hotwords)

        return "wss://api.deepgram.com/v1/listen?${query.joinToString("&")}"
    }

    private fun buildPrerecordedUrl(config: RecognitionConfig): String {
        val query = mutableListOf(
            "model=$preferredModel",
            "language=${urlEncode(normalizedLanguage)}",
            "smart_format=true",
        )
        if (config.autoPunctuation) {
            query += "punctuate=true"
            query += "dictation=true"
        }
        query += buildVocabularyParams(config.hotwords)

        return "https://api.deepgram.com/v1/listen?${query.joinToString("&")}"
    }

    private fun buildVocabularyParams(hotwords: List<String>): List<String> {
        return hotwords
            .filter(String::isNotBlank)
            .map { it.trim() }
            .map { hotword ->
                if (preferredModel.startsWith("nova-3", ignoreCase = true) || preferredModel.equals("flux", ignoreCase = true)) {
                    "keyterm=${urlEncode(hotword)}"
                } else {
                    "keywords=${urlEncode("$hotword:2")}"
                }
            }
    }

    private fun String.extractTranscript(): String {
        val root = JSONObject(this)
        val transcript = root
            .optJSONObject("results")
            ?.optJSONArray("channels")
            ?.optJSONObject(0)
            ?.optJSONArray("alternatives")
            ?.optJSONObject(0)
            ?.optString("transcript")
            .orEmpty()
            .trim()
        return TranscriptTextFormatter.normalizeFinal(
            text = transcript,
            autoPunctuation = activeConfig.autoPunctuation,
        )
    }

    private fun ByteArray.toWaveFile(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(size + 36)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * bitsPerSample / 8).toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray())
            putInt(size)
        }.array()
        return header + this
    }

    private fun urlEncode(value: String): String {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    }

    private fun resolveLanguage(locale: Locale): String {
        val tag = locale.toLanguageTag()
        return when {
            tag.startsWith("zh-Hant", ignoreCase = true) -> "zh-TW"
            tag.startsWith("zh-HK", ignoreCase = true) -> "zh-HK"
            tag.startsWith("zh", ignoreCase = true) -> "zh-CN"
            else -> "zh-CN"
        }
    }

    private fun resolveModel(language: String): String {
        return when {
            language.startsWith("zh", ignoreCase = true) -> "nova-2-general"
            else -> "nova-3"
        }
    }

    private fun releaseSession(clearCallbacks: Boolean) {
        activeSessionId = sessionIds.incrementAndGet()
        isCapturing.set(false)
        captureJob?.cancel()
        captureJob = null
        transportJob?.cancel()
        transportJob = null
        collectorJob?.cancel()
        collectorJob = null
        connectTimeoutJob?.cancel()
        connectTimeoutJob = null
        audioChannel?.close()
        audioChannel = null
        audioRecord?.stopSafely()
        audioRecord?.release()
        audioRecord = null
        val socket = streamSocket
        streamSocket = null
        socket?.cancel()
        isFinalizing.set(false)
        finalDelivered.set(false)
        socketOpened.set(false)
        finalSegments.clear()
        if (clearCallbacks) {
            callbacks = null
        }
    }

    private fun AudioRecord.stopSafely() {
        runCatching {
            if (recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                stop()
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val CHUNK_SIZE_BYTES = 320
        private const val PREBUFFERED_CHUNKS = 256
        private const val CONNECT_TIMEOUT_MS = 4_000L
        private const val TAG = "VoiceTranscriber"
    }
}
