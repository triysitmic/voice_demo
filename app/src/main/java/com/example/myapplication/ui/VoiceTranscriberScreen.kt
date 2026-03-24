package com.example.myapplication.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.myapplication.transcription.RecognitionEngineType
import com.example.myapplication.ui.theme.VoiceTranscriberTheme

@Composable
fun VoiceTranscriberRoute(
    viewModel: VoiceTranscriberViewModel = viewModel(),
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var selectedHistory by remember { mutableStateOf<HistoryFileItem?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<HistoryFileItem?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        viewModel.onMicrophonePermissionChanged(granted)
    }

    LaunchedEffect(hasMicPermission) {
        viewModel.onMicrophonePermissionChanged(hasMicPermission)
    }

    LaunchedEffect(uiState.exportMessage) {
        uiState.exportMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
        }
    }

    VoiceTranscriberScreen(
        uiState = uiState,
        hasMicPermission = hasMicPermission,
        onRequestPermission = {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        },
        onToggleListening = {
            hasMicPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMicPermission) {
                viewModel.toggleListening()
            } else {
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onCopy = {
            copyTranscript(context, uiState.fullTranscript)
            Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
        },
        onShare = {
            Toast.makeText(context, "正在打开分享面板", Toast.LENGTH_SHORT).show()
            shareTranscript(context, uiState.fullTranscript)
        },
        onExport = viewModel::exportDocuments,
        onStartNew = viewModel::startNewSession,
        onShowHistory = {
            viewModel.refreshHistory()
            showHistory = true
        },
    )

    if (showHistory) {
        HistoryDialog(
            historyFiles = uiState.historyFiles,
            onDismiss = { showHistory = false },
            onSelect = { selectedHistory = it },
            onLongPress = { deleteCandidate = it },
        )
    }

    if (selectedHistory != null) {
        HistoryContentDialog(
            item = selectedHistory!!,
            onDismiss = { selectedHistory = null },
        )
    }

    if (deleteCandidate != null) {
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text("删除历史听写") },
            text = { Text("确定删除 ${deleteCandidate!!.name} 吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteHistoryItem(deleteCandidate!!)
                        deleteCandidate = null
                    },
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun VoiceTranscriberScreen(
    uiState: VoiceTranscriberUiState,
    hasMicPermission: Boolean,
    onRequestPermission: () -> Unit,
    onToggleListening: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onStartNew: () -> Unit,
    onShowHistory: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFF3E9D8), Color(0xFFFBF8F1), Color(0xFFE4F1ED)),
                ),
            )
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "即刻听写",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF143122),
        )
        StatusBar(uiState = uiState)
        SubtitlePanel(uiState = uiState)
        MainRecordButton(
            isRecording = uiState.isRecording,
            isEnabled = hasMicPermission,
            onClick = onToggleListening,
        )
        if (!hasMicPermission) {
            PermissionHint(onRequestPermission = onRequestPermission)
        }
        QuickActions(
            hasSessionContent = uiState.hasSessionContent,
            onCopy = onCopy,
            onShare = onShare,
            onExport = onExport,
            onStartNew = onStartNew,
            onShowHistory = onShowHistory,
        )
    }
}

@Composable
private fun StatusBar(uiState: VoiceTranscriberUiState) {
    Surface(
        color = Color(0xFF183B2A),
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (uiState.isRecording) {
                        PulseDots()
                    }
                    Text(
                        text = uiState.status,
                        color = Color(0xFFF8F4EB),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    text = when (uiState.activeEngine) {
                        RecognitionEngineType.ONLINE -> "在线"
                        RecognitionEngineType.OFFLINE -> "离线"
                        null -> if (uiState.onlineAvailable) "自动" else "离线"
                    },
                    color = Color(0xFFB9D9C9),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (uiState.exportMessage != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = uiState.exportMessage,
                    color = Color(0xFFF4C78D),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (uiState.debugInfo != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = uiState.debugInfo,
                    color = Color(0xFFA8C8B8),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PulseDots() {
    val transition = rememberInfiniteTransition(label = "pulse")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(3) { index ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(
                        durationMillis = 600,
                        delayMillis = index * 140,
                        easing = FastOutSlowInEasing,
                    ),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "dot$index",
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFFF8E50).copy(alpha = alpha)),
            )
        }
    }
}

@Composable
private fun SubtitlePanel(
    uiState: VoiceTranscriberUiState,
) {
    val listState = rememberLazyListState()
    val mergedTranscript = uiState.fullTranscript
    LaunchedEffect(mergedTranscript.length) {
        if (mergedTranscript.isNotBlank()) {
            listState.animateScrollToItem(0)
        }
    }
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFCF5)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "实时字幕",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF173222),
            )
            if (mergedTranscript.isBlank()) {
                Text(
                    text = "点击下方按钮开始听写，文字会持续追加在这里。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color(0xFF6E6A60),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(196.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "merged") {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = Color(0xFFF2EEE3),
                        ) {
                            Text(
                                text = mergedTranscript,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                                color = Color(0xFF1B1E1A),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainRecordButton(
    isRecording: Boolean,
    isEnabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .size(220.dp)
                .clickable(enabled = isEnabled, onClick = onClick),
            shape = CircleShape,
            color = if (isRecording) Color(0xFFD46032) else Color(0xFF173C2B),
            tonalElevation = 8.dp,
            shadowElevation = 12.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(54.dp),
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = if (isRecording) "点击停止" else "开始听写",
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun PermissionHint(
    onRequestPermission: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFFFFF2E5),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "需要麦克风权限后才能开始听写。",
                color = Color(0xFF6B4E34),
                style = MaterialTheme.typography.bodyLarge,
            )
            TextButton(onClick = onRequestPermission) {
                Text("授权")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickActions(
    hasSessionContent: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onStartNew: () -> Unit,
    onShowHistory: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "快捷操作",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF173222),
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            maxItemsInEachRow = 3,
        ) {
            QuickActionChip(
                icon = Icons.Rounded.NoteAdd,
                label = "新建听写",
                onClick = onStartNew,
            )
            QuickActionChip(
                icon = Icons.Rounded.History,
                label = "历史听写",
                onClick = onShowHistory,
            )
            QuickActionChip(
                icon = Icons.Rounded.ContentCopy,
                label = "复制",
                onClick = onCopy,
                enabled = hasSessionContent,
            )
            QuickActionChip(
                icon = Icons.Rounded.Share,
                label = "分享",
                onClick = onShare,
                enabled = hasSessionContent,
            )
            QuickActionChip(
                icon = Icons.Rounded.FileUpload,
                label = "导出",
                onClick = onExport,
                enabled = hasSessionContent,
            )
        }
    }
}

@Composable
private fun QuickActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    FilterChip(
        modifier = Modifier.widthIn(min = 88.dp, max = 124.dp),
        selected = false,
        onClick = onClick,
        enabled = enabled,
        label = {
            Text(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Color(0xFFDA6A2A),
            selectedLabelColor = Color.White,
            selectedLeadingIconColor = Color.White,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled,
            selected = false,
            borderColor = Color(0xFFD8D1C3),
            disabledBorderColor = Color(0xFFE7E1D7),
        ),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryDialog(
    historyFiles: List<HistoryFileItem>,
    onDismiss: () -> Unit,
    onSelect: (HistoryFileItem) -> Unit,
    onLongPress: (HistoryFileItem) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("历史听写") },
        text = {
            if (historyFiles.isEmpty()) {
                Text("还没有本地听写记录。")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(280.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(historyFiles, key = { it.path }) { item ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onSelect(item) },
                                    onLongClick = { onLongPress(item) },
                                ),
                            shape = RoundedCornerShape(16.dp),
                            color = Color(0xFFF2EEE3),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = item.modifiedAt,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF6E6A60),
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = item.path,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF6E6A60),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "点击查看，长按删除",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFD7672C),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}

@Composable
private fun HistoryContentDialog(
    item: HistoryFileItem,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.name) },
        text = {
            Column {
                Text(
                    text = item.path,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF6E6A60),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFFF7F2E8),
                ) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().height(320.dp).padding(12.dp),
                    ) {
                        item {
                            Text(
                                text = item.content.ifBlank { "(空文件)" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF1B1E1A),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("关闭")
            }
        },
    )
}

private fun copyTranscript(context: Context, transcript: String) {
    if (transcript.isBlank()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("transcript", transcript))
}

private fun shareTranscript(context: Context, transcript: String) {
    if (transcript.isBlank()) return
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, transcript)
    }
    context.startActivity(Intent.createChooser(intent, "分享听写结果"))
}

@Preview(showBackground = true)
@Composable
private fun VoiceTranscriberPreview() {
    VoiceTranscriberTheme {
        VoiceTranscriberScreen(
            uiState = VoiceTranscriberUiState(
                isRecording = true,
                status = "正在聆听",
                activeEngine = RecognitionEngineType.ONLINE,
                confirmedSegments = listOf(
                    TranscriptSegment(1, "今天下午三点跟设计团队同步首页方案。", RecognitionEngineType.ONLINE),
                    TranscriptSegment(2, "顺便确认导出格式和分享体验。", RecognitionEngineType.OFFLINE),
                ),
                partialTranscript = "这句还在实时识别中",
                exportMessage = "已导出到本地文件",
                debugInfo = "engine=在线 network=GOOD online=true offline=true",
            ),
            hasMicPermission = true,
            onRequestPermission = {},
            onToggleListening = {},
            onCopy = {},
            onShare = {},
            onExport = {},
            onStartNew = {},
            onShowHistory = {},
        )
    }
}
