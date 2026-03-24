package com.example.myapplication.ui

import android.app.Application
import android.os.Environment
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.myapplication.BuildConfig
import com.example.myapplication.transcription.DeepgramRecognitionService
import com.example.myapplication.transcription.NetworkQuality
import com.example.myapplication.transcription.NetworkQualityMonitor
import com.example.myapplication.transcription.OnDeviceRecognitionService
import com.example.myapplication.transcription.OpenAiCalibrationService
import com.example.myapplication.transcription.RecognitionCallbacks
import com.example.myapplication.transcription.RecognitionConfig
import com.example.myapplication.transcription.RecognitionEngineType
import com.example.myapplication.transcription.RecognitionService
import com.example.myapplication.transcription.TranscriptTextFormatter
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class HistoryFileItem(
    val name: String,
    val path: String,
    val modifiedAt: String,
    val content: String,
)

data class TranscriptSegment(
    val id: Long,
    val text: String,
    val engine: RecognitionEngineType,
)

data class VoiceTranscriberUiState(
    val isRecording: Boolean = false,
    val isProcessing: Boolean = false,
    val status: String = "已暂停",
    val activeEngine: RecognitionEngineType? = null,
    val confirmedSegments: List<TranscriptSegment> = emptyList(),
    val partialTranscript: String = "",
    val onlineAvailable: Boolean = true,
    val offlineAvailable: Boolean = true,
    val microphoneGranted: Boolean = false,
    val exportMessage: String? = null,
    val debugInfo: String? = null,
    val sessionActive: Boolean = false,
    val hasSessionContent: Boolean = false,
    val historyFiles: List<HistoryFileItem> = emptyList(),
) {
    val confirmedTranscript: String
        get() = TranscriptTextFormatter.joinSegments(confirmedSegments.map { it.text })

    val fullTranscript: String
        get() {
            val confirmed = confirmedTranscript.trim()
            val partial = partialTranscript.trim()
            if (partial.isBlank()) return confirmed
            if (confirmed.isBlank()) return partial

            return when {
                partial == confirmed -> partial
                partial.startsWith(confirmed) -> partial
                confirmed.startsWith(partial) -> confirmed
                partial.contains(confirmed) -> partial
                confirmed.contains(partial) -> confirmed
                else -> mergeAvoidingDuplicate(confirmed, partial)
            }
        }

    private fun mergeAvoidingDuplicate(confirmed: String, partial: String): String {
        val maxOverlap = minOf(confirmed.length, partial.length)
        for (size in maxOverlap downTo 1) {
            if (confirmed.takeLast(size) == partial.take(size)) {
                return confirmed + partial.drop(size)
            }
        }
        return TranscriptTextFormatter.joinSegments(listOf(confirmed, partial))
    }
}

@OptIn(FlowPreview::class)
class VoiceTranscriberViewModel(
    application: Application,
) : AndroidViewModel(application) {

    private val onlineService = DeepgramRecognitionService(application)
    private val offlineService = OnDeviceRecognitionService(application)
    private val calibrationService = OpenAiCalibrationService(application)
    private val networkMonitor = NetworkQualityMonitor(application)
    private val segmentIds = AtomicLong(1L)
    private val partialUpdates = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private var onlineTemporarilyDisabled = false
    private var currentService: RecognitionService? = null
    private var pendingOfflineFallback = false
    private var stopRequested = false
    private var onlineRetryAttempts = 0
    private val defaultHotwords = buildDefaultHotwords()

    private val _uiState = MutableStateFlow(
        VoiceTranscriberUiState(
            onlineAvailable = onlineService.isAvailable(),
            offlineAvailable = offlineService.isAvailable(),
            status = "已暂停",
        ),
    )
    val uiState: StateFlow<VoiceTranscriberUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            partialUpdates.sample(50).collect { partial ->
                _uiState.update { state ->
                    state.copy(partialTranscript = partial)
                }
            }
        }
        refreshHistory()
    }

    private val callbacks = object : RecognitionCallbacks {
        override fun onReady() {
            Log.d(TAG, "recognition ready engine=${_uiState.value.activeEngine}")
            onlineRetryAttempts = 0
            updateState {
                it.copy(
                    isRecording = true,
                    isProcessing = false,
                    status = "正在聆听",
                    sessionActive = true,
                )
            }
        }

        override fun onAudioCaptureEnded() {
            Log.d(TAG, "audio capture ended engine=${_uiState.value.activeEngine}")
            updateState {
                it.copy(
                    isRecording = false,
                    isProcessing = stopRequested,
                    status = if (stopRequested) "正在整理标点" else "正在聆听",
                )
            }
        }

        override fun onPartialTranscript(text: String) {
            val normalized = TranscriptTextFormatter.normalizePartial(text)
            Log.d(TAG, "partial transcript=${normalized.take(120)}")
            partialUpdates.tryEmit(normalized)
        }

        override fun onFinalTranscript(text: String) {
            val cleaned = TranscriptTextFormatter.normalizeFinal(
                text = text,
                autoPunctuation = true,
            )
            Log.d(TAG, "final transcript=${cleaned.take(200)}")
            if (cleaned.isBlank()) {
                onError("EMPTY")
                return
            }
            val previousSegments = _uiState.value.confirmedSegments
            val newSegments = previousSegments + TranscriptSegment(
                id = segmentIds.getAndIncrement(),
                text = cleaned,
                engine = _uiState.value.activeEngine ?: RecognitionEngineType.OFFLINE,
            )
            val finalTranscriptForSession = TranscriptTextFormatter.joinSegments(newSegments.map { it.text })
            updateState { state ->
                state.copy(
                    isRecording = state.sessionActive && !stopRequested,
                    isProcessing = false,
                    partialTranscript = "",
                    confirmedSegments = newSegments,
                    status = if (stopRequested) "已保存" else "正在聆听",
                    exportMessage = null,
                    debugInfo = state.debugInfo.appendDebug("final=${cleaned.take(60)}"),
                    sessionActive = state.sessionActive && !stopRequested,
                    hasSessionContent = true,
                )
            }
            autoSaveTranscript()
            if (stopRequested) {
                currentService = null
                stopRequested = false
                calibrateAndPersistTranscript(finalTranscriptForSession)
            }
        }

        override fun onError(message: String) {
            Log.w(TAG, "recognition error=$message engine=${_uiState.value.activeEngine}")
            val unauthorized = message == "ONLINE_AUTH_UNAUTHORIZED"
            val networkWeak = message == "NETWORK_WEAK"
            val connectTimeout = message == "ONLINE_CONNECT_TIMEOUT"
            if (unauthorized) {
                onlineTemporarilyDisabled = true
            }

            if ((networkWeak || connectTimeout) && !stopRequested && onlineRetryAttempts < MAX_ONLINE_RETRIES) {
                onlineRetryAttempts += 1
                updateState {
                    it.copy(
                        isRecording = true,
                        isProcessing = false,
                        partialTranscript = "",
                        sessionActive = true,
                        status = "正在聆听",
                        debugInfo = it.debugInfo.appendDebug("retryOnline=$onlineRetryAttempts"),
                    )
                }
                viewModelScope.launch {
                    kotlinx.coroutines.delay(ONLINE_RETRY_DELAY_MS)
                    startListening(forceOffline = false)
                }
                return
            }

            pendingOfflineFallback = false
            currentService = null
            updateState {
                it.copy(
                    isRecording = false,
                    isProcessing = false,
                    partialTranscript = "",
                    exportMessage = null,
                    sessionActive = false,
                    activeEngine = it.activeEngine,
                    status = when {
                        unauthorized -> "在线识别不可用"
                        connectTimeout -> "在线连接超时"
                        networkWeak -> "网络连接异常"
                        else -> "已暂停"
                    },
                    debugInfo = it.debugInfo.appendDebug("error=$message"),
                )
            }
            stopRequested = false
        }
    }

    fun onMicrophonePermissionChanged(granted: Boolean) {
        Log.d(TAG, "microphone permission granted=$granted")
        updateState {
            it.copy(
                microphoneGranted = granted,
                debugInfo = it.debugInfo.appendDebug("micPermission=$granted"),
            )
        }
        onlineService.prewarm(granted)
        offlineService.prewarm(granted)
    }

    fun toggleListening() {
        Log.d(TAG, "toggle listening sessionActive=${_uiState.value.sessionActive} isRecording=${_uiState.value.isRecording} isProcessing=${_uiState.value.isProcessing}")
        when {
            _uiState.value.sessionActive -> {
                stopListening()
            }
            _uiState.value.isProcessing -> {
                Log.d(TAG, "toggle listening while processing: cancel pending result and restart")
                cancelPendingSession()
                startListening(forceOffline = false)
            }
            else -> {
                startListening(forceOffline = false)
            }
        }
    }

    fun exportDocuments() {
        val state = _uiState.value
        val fullTranscript = state.fullTranscript
        if (fullTranscript.isBlank()) return

        val exportDir = File(
            getApplication<Application>().getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS),
            "exports",
        ).apply { mkdirs() }

        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        File(exportDir, "dictation_$timestamp.txt").writeText(fullTranscript)
        File(exportDir, "dictation_$timestamp.md").writeText(buildMarkdown(state))
        File(exportDir, "dictation_$timestamp.srt").writeText(buildSrt(state.confirmedSegments))
        refreshHistory()

        updateState {
            it.copy(
                status = "已保存",
                exportMessage = "已导出到 ${exportDir.absolutePath}",
                debugInfo = it.debugInfo.appendDebug("export=$timestamp"),
            )
        }
    }

    fun startNewSession() {
        Log.d(TAG, "startNewSession")
        val currentTranscript = _uiState.value.fullTranscript
        if (currentTranscript.isNotBlank()) {
            saveSessionRecord(cleanedText = currentTranscript)
            refreshHistory()
        }
        cancelPendingSession()
        val historyFiles = _uiState.value.historyFiles
        updateState {
            it.copy(
                isRecording = false,
                isProcessing = false,
                status = "已暂停",
                activeEngine = null,
                confirmedSegments = emptyList(),
                partialTranscript = "",
                exportMessage = null,
                sessionActive = false,
                hasSessionContent = false,
                historyFiles = historyFiles,
                debugInfo = it.debugInfo.appendDebug("newSession"),
            )
        }
    }

    fun refreshHistory() {
        val exportsDir = File(
            getApplication<Application>().filesDir,
            "records",
        )
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val files = exportsDir
            .takeIf(File::exists)
            ?.listFiles()
            ?.filter { it.isFile && it.extension == "txt" }
            ?.sortedByDescending(File::lastModified)
            ?.map { file ->
                HistoryFileItem(
                    name = file.name,
                    path = file.absolutePath,
                    modifiedAt = Instant.ofEpochMilli(file.lastModified())
                        .atZone(ZoneId.systemDefault())
                        .format(formatter),
                    content = file.readText(),
                )
            }
            .orEmpty()
        updateState { it.copy(historyFiles = files) }
    }

    fun deleteHistoryItem(item: HistoryFileItem) {
        runCatching {
            File(item.path).delete()
        }
        refreshHistory()
        updateState {
            it.copy(
                exportMessage = "已删除历史听写",
                debugInfo = it.debugInfo.appendDebug("deleteHistory=${item.name}"),
            )
        }
    }

    override fun onCleared() {
        onlineService.release()
        offlineService.release()
        super.onCleared()
    }

    private fun startListening(forceOffline: Boolean) {
        val state = _uiState.value
        if (!state.microphoneGranted) {
            Log.w(TAG, "startListening blocked: microphone permission missing")
            updateState { it.copy(status = "已暂停") }
            return
        }

        val selectedService = chooseService(forceOffline = false)
        if (selectedService == null) {
            Log.w(TAG, "startListening blocked: no available recognition service")
            updateState { it.copy(status = "已暂停") }
            return
        }

        val networkQuality = networkMonitor.currentQuality()
        Log.d(
            TAG,
            "startListening engine=${selectedService.engineType} forceOffline=$forceOffline onlineAvailable=${onlineService.isAvailable()} offlineAvailable=${offlineService.isAvailable()} network=$networkQuality",
        )

        pendingOfflineFallback = false
        stopRequested = false
        onlineRetryAttempts = 0
        currentService = selectedService
        partialUpdates.tryEmit("")
        updateState {
            it.copy(
                isRecording = true,
                isProcessing = false,
                partialTranscript = "",
                activeEngine = selectedService.engineType,
                onlineAvailable = onlineService.isAvailable() && !onlineTemporarilyDisabled,
                offlineAvailable = offlineService.isAvailable(),
                exportMessage = null,
                status = "正在聆听",
                debugInfo = if (BuildConfig.DEBUG) {
                    "engine=${selectedService.engineType.title} network=$networkQuality online=${onlineService.isAvailable()} offline=${offlineService.isAvailable()} modelAuto"
                } else {
                    null
                },
                sessionActive = true,
                hasSessionContent = it.confirmedSegments.isNotEmpty(),
            )
        }

        selectedService.startListening(
            config = buildRecognitionConfig(),
            callbacks = callbacks,
        )
    }

    private fun stopListening() {
        Log.d(TAG, "stopListening engine=${currentService?.engineType}")
        stopRequested = true
        updateState {
            it.copy(
                isRecording = false,
                isProcessing = true,
                status = "正在整理标点",
                sessionActive = false,
            )
        }
        currentService?.stopListening()
    }

    private fun cancelPendingSession() {
        stopRequested = false
        pendingOfflineFallback = false
        currentService?.cancel()
        currentService = null
        updateState {
            it.copy(
                isRecording = false,
                isProcessing = false,
                partialTranscript = "",
                status = "已暂停",
                sessionActive = false,
                exportMessage = null,
                debugInfo = it.debugInfo.appendDebug("cancelPendingSession"),
            )
        }
    }

    private fun restartOfflineSession() {
        val state = _uiState.value
        if (!state.sessionActive || stopRequested) return
        if (currentService?.engineType != RecognitionEngineType.OFFLINE) return
        Log.d(TAG, "restart offline continuous session")
        currentService?.startListening(
            config = buildRecognitionConfig(),
            callbacks = callbacks,
        )
    }

    private fun chooseService(forceOffline: Boolean): RecognitionService? {
        if (forceOffline) {
            return if (offlineService.isAvailable()) offlineService else null
        }
        return if (onlineService.isAvailable() && !onlineTemporarilyDisabled) {
            onlineService
        } else {
            null
        }
    }

    private fun autoSaveTranscript() {
        val state = _uiState.value
        val fullTranscript = state.fullTranscript
        if (fullTranscript.isBlank()) return

        val draftDir = File(getApplication<Application>().filesDir, "drafts").apply { mkdirs() }
        File(draftDir, "latest.txt").writeText(fullTranscript)
        File(draftDir, "latest.md").writeText(buildMarkdown(state))
    }

    private fun saveSessionRecord(cleanedText: String) {
        if (cleanedText.isBlank()) return
        val recordDir = File(getApplication<Application>().filesDir, "records").apply { mkdirs() }
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        File(recordDir, "record_$timestamp.txt").writeText(
            TranscriptTextFormatter.normalizeFinal(cleanedText, autoPunctuation = true),
        )
    }

    private fun calibrateAndPersistTranscript(text: String) {
        viewModelScope.launch {
            updateState {
                it.copy(
                    isRecording = false,
                    isProcessing = calibrationService.isAvailable(),
                    status = if (calibrationService.isAvailable()) "正在校准文本" else "已保存",
                    debugInfo = it.debugInfo.appendDebug("calibrateStart"),
                )
            }

            val calibrated = if (calibrationService.isAvailable()) {
                calibrationService.calibrateTranscript(text)
            } else {
                null
            }
            val finalText = calibrated?.takeIf(String::isNotBlank) ?: text

            updateState { state ->
                state.copy(
                    isRecording = false,
                    isProcessing = false,
                    status = "已保存",
                    confirmedSegments = listOf(
                        TranscriptSegment(
                            id = segmentIds.getAndIncrement(),
                            text = finalText,
                            engine = state.activeEngine ?: RecognitionEngineType.ONLINE,
                        ),
                    ),
                    partialTranscript = "",
                    hasSessionContent = finalText.isNotBlank(),
                    exportMessage = if (calibrated != null) "已完成文本校准" else state.exportMessage,
                    debugInfo = state.debugInfo.appendDebug(
                        if (calibrated != null) "calibrated" else "calibrationSkipped",
                    ),
                )
            }

            autoSaveTranscript()
            saveSessionRecord(cleanedText = finalText)
            refreshHistory()
        }
    }

    private fun buildRecognitionConfig(): RecognitionConfig {
        return RecognitionConfig(
            autoPunctuation = true,
            hotwords = defaultHotwords,
        )
    }

    private fun buildDefaultHotwords(): List<String> {
        val localeTag = Locale.getDefault().toLanguageTag()
        val genericWords = listOf(
            "Deepgram",
            "Android",
            "Kotlin",
            "Compose",
            "API Key",
            "Markdown",
            "SRT",
        )
        val chineseWords = listOf(
            "听写",
            "语音转文字",
            "语音识别",
            "实时字幕",
            "标点符号",
            "历史听写",
            "新建听写",
            "导出",
            "分享",
            "复制",
        )
        return if (localeTag.startsWith("zh", ignoreCase = true)) {
            chineseWords + genericWords
        } else {
            genericWords
        }
    }

    private fun buildMarkdown(state: VoiceTranscriberUiState): String {
        val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        val engine = state.activeEngine?.title ?: "自动"
        return buildString {
            appendLine("# 听写结果")
            appendLine()
            appendLine("- 时间: $time")
            appendLine("- 引擎: $engine")
            appendLine()
            state.confirmedSegments.forEach { segment ->
                appendLine("- ${segment.text}")
            }
            if (state.partialTranscript.isNotBlank()) {
                appendLine()
                appendLine("> ${state.partialTranscript}")
            }
        }
    }

    private fun buildSrt(segments: List<TranscriptSegment>): String {
        if (segments.isEmpty()) return ""
        return buildString {
            segments.forEachIndexed { index, segment ->
                val startSeconds = index * 5
                val endSeconds = startSeconds + 4
                appendLine(index + 1)
                appendLine("${startSeconds.toSrtTime()} --> ${endSeconds.toSrtTime()}")
                appendLine(segment.text)
                appendLine()
            }
        }
    }

    private fun Int.toSrtTime(): String {
        val hours = this / 3600
        val minutes = (this % 3600) / 60
        val seconds = this % 60
        return String.format(Locale.US, "%02d:%02d:%02d,000", hours, minutes, seconds)
    }

    private fun updateState(transform: (VoiceTranscriberUiState) -> VoiceTranscriberUiState) {
        _uiState.update(transform)
    }

    private fun String?.appendDebug(line: String): String? {
        if (!BuildConfig.DEBUG) return null
        return listOfNotNull(this, line).takeLast(4).joinToString(" | ")
    }

    private companion object {
        const val TAG = "VoiceTranscriber"
        const val MAX_ONLINE_RETRIES = 2
        const val ONLINE_RETRY_DELAY_MS = 400L
    }
}
