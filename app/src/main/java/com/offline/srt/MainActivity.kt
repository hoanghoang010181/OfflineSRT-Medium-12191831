package com.offline.srt

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                OfflineSrtApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineSrtApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val serviceState by TranscribeService.state.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var audioUri by remember { mutableStateOf<Uri?>(null) }
    var audioName by remember { mutableStateOf("Chưa chọn file âm thanh") }

    var installedModels by remember { mutableStateOf(ModelManager.getInstalledModels(context)) }
    var selectedModelPath by remember { mutableStateOf("ASSET:ggml-medium.bin") }

    var selectedLang by remember { mutableStateOf("vi") }
    var translateToEn by remember { mutableStateOf(false) }
    var cpuThreads by remember { mutableIntStateOf(4) }
    var maxChars by remember { mutableIntStateOf(42) }

    var editingIndex by remember { mutableIntStateOf(-1) }
    var pendingExportFormat by remember { mutableStateOf("srt") }

    val mediaPlayer = remember { MediaPlayer() }
    var isPlaying by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            try { mediaPlayer.release() } catch (_: Exception) {}
        }
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(serviceState.segments, serviceState.isRunning) {
        if (!serviceState.isRunning && serviceState.segments.isNotEmpty() && serviceState.completedMillis > 0) {
            selectedTab = 1
        }
    }

    val audioPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {}
            audioUri = uri
            audioName = queryFileName(context, uri)
            try {
                mediaPlayer.reset()
                mediaPlayer.setDataSource(context, uri)
                mediaPlayer.prepare()
                isPlaying = false
            } catch (_: Exception) {}
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) {
            val content = when (pendingExportFormat) {
                "vtt" -> SrtFormatter.toVtt(serviceState.segments)
                "txt" -> SrtFormatter.toTxt(serviceState.segments)
                else -> SrtFormatter.toSrt(serviceState.segments)
            }
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(content.toByteArray(Charsets.UTF_8))
            }
            Toast.makeText(context, "Đã lưu file .$pendingExportFormat thành công!", Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Offline SRT Studio", fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.GraphicEq, null) },
                    label = { Text("Chép lời") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Subtitles, null) },
                    label = { Text("Sửa & Xuất (${serviceState.segments.size})") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = {
                        installedModels = ModelManager.getInstalledModels(context)
                        selectedTab = 2
                    },
                    icon = { Icon(Icons.Default.Storage, null) },
                    label = { Text("Mô hình AI") }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (selectedTab) {
                0 -> TranscribeScreen(
                    audioUri = audioUri,
                    audioName = audioName,
                    onPickAudio = { audioPicker.launch(arrayOf("audio/*", "video/*")) },
                    isPlaying = isPlaying,
                    onTogglePlay = {
                        if (audioUri != null) {
                            if (mediaPlayer.isPlaying) {
                                mediaPlayer.pause()
                                isPlaying = false
                            } else {
                                mediaPlayer.start()
                                isPlaying = true
                            }
                        }
                    },
                    installedModels = installedModels,
                    selectedModelPath = selectedModelPath,
                    onSelectModelPath = { selectedModelPath = it },
                    selectedLang = selectedLang,
                    onSelectLang = { selectedLang = it },
                    translateToEn = translateToEn,
                    onTranslateChange = { translateToEn = it },
                    cpuThreads = cpuThreads,
                    onThreadsChange = { cpuThreads = it },
                    maxChars = maxChars,
                    onMaxCharsChange = { maxChars = it },
                    state = serviceState,
                    onStart = {
                        val u = audioUri
                        if (u == null) {
                            Toast.makeText(context, "Vui lòng chọn file MP3/âm thanh!", Toast.LENGTH_SHORT).show()
                        } else {
                            TranscribeService.startTask(
                                context, u, selectedModelPath, selectedLang, translateToEn, cpuThreads, maxChars
                            )
                        }
                    },
                    onCancel = { TranscribeService.cancelTask(context) }
                )

                1 -> SrtEditorScreen(
                    segments = serviceState.segments,
                    hasAudio = audioUri != null,
                    onPlaySegment = { startMs ->
                        if (audioUri != null) {
                            mediaPlayer.seekTo(startMs.toInt())
                            mediaPlayer.start()
                            isPlaying = true
                        }
                    },
                    onPauseAudio = {
                        if (mediaPlayer.isPlaying) {
                            mediaPlayer.pause()
                            isPlaying = false
                        }
                    },
                    onEditClick = { editingIndex = it },
                    onCopySrt = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("SRT", SrtFormatter.toSrt(serviceState.segments)))
                        Toast.makeText(context, "Đã sao chép toàn bộ SRT!", Toast.LENGTH_SHORT).show()
                    },
                    onExport = { fmt ->
                        pendingExportFormat = fmt
                        val baseName = audioName.substringBeforeLast('.')
                        exportLauncher.launch("$baseName.$fmt")
                    },
                    onShare = {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, SrtFormatter.toSrt(serviceState.segments))
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Chia sẻ phụ đề SRT"))
                    }
                )

                2 -> ModelManagerScreen(
                    installedModels = installedModels,
                    onRefresh = {
                        installedModels = ModelManager.getInstalledModels(context)
                    },
                    onSelectAndBack = { file ->
                        selectedModelPath = file.absolutePath
                        selectedTab = 0
                    },
                    scope = scope
                )
            }

            if (editingIndex in serviceState.segments.indices) {
                EditSegmentDialog(
                    segment = serviceState.segments[editingIndex],
                    onDismiss = { editingIndex = -1 },
                    onSave = { updated ->
                        val mutable = serviceState.segments.toMutableList()
                        mutable[editingIndex] = updated
                        TranscribeService.updateSegments(mutable)
                        editingIndex = -1
                    }
                )
            }

            serviceState.error?.let { err ->
                AlertDialog(
                    onDismissRequest = { TranscribeService.clearError() },
                    title = { Text("Thông báo lỗi") },
                    text = { Text(err) },
                    confirmButton = {
                        TextButton(onClick = { TranscribeService.clearError() }) { Text("Đóng") }
                    }
                )
            }
        }
    }
}

@Composable
fun TranscribeScreen(
    audioUri: Uri?,
    audioName: String,
    onPickAudio: () -> Unit,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    installedModels: List<File>,
    selectedModelPath: String,
    onSelectModelPath: (String) -> Unit,
    selectedLang: String,
    onSelectLang: (String) -> Unit,
    translateToEn: Boolean,
    onTranslateChange: (Boolean) -> Unit,
    cpuThreads: Int,
    onThreadsChange: (Int) -> Unit,
    maxChars: Int,
    onMaxCharsChange: (Int) -> Unit,
    state: TranscribeUiState,
    onStart: () -> Unit,
    onCancel: () -> Unit
) {
    val langs = listOf(
        "vi" to "Tiếng Việt",
        "auto" to "Tự nhận diện",
        "en" to "Tiếng Anh",
        "zh" to "Tiếng Trung",
        "ja" to "Tiếng Nhật",
        "ko" to "Tiếng Hàn"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Chọn file âm thanh / video", fontWeight = FontWeight.Bold)
                Text(audioName, style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPickAudio, enabled = !state.isRunning) {
                        Icon(Icons.Default.AudioFile, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Chọn MP3 / Audio")
                    }
                    if (audioUri != null) {
                        OutlinedButton(onClick = onTogglePlay) {
                            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                            Spacer(Modifier.width(4.dp))
                            Text(if (isPlaying) "Tạm dừng" else "Nghe thử")
                        }
                    }
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. Mô hình AI Offline", fontWeight = FontWeight.Bold)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    RadioButton(
                        selected = selectedModelPath == "ASSET:ggml-medium.bin",
                        onClick = { onSelectModelPath("ASSET:ggml-medium.bin") },
                        enabled = !state.isRunning
                    )
                    Text("Whisper Medium Gốc (Tích hợp sẵn - 1.53 GB)", fontWeight = FontWeight.Medium)
                }
                installedModels.forEach { file ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RadioButton(
                            selected = selectedModelPath == file.absolutePath,
                            onClick = { onSelectModelPath(file.absolutePath) },
                            enabled = !state.isRunning
                        )
                        Text("${file.name} (${file.length() / (1024 * 1024)} MB)")
                    }
                }
            }
        }

        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("3. Tùy chỉnh phụ đề", fontWeight = FontWeight.Bold)
                Text("Ngôn ngữ nói trong file:")
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    langs.take(3).forEach { (code, label) ->
                        FilterChip(
                            selected = selectedLang == code,
                            onClick = { onSelectLang(code) },
                            label = { Text(label) }
                        )
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    langs.drop(3).forEach { (code, label) ->
                        FilterChip(
                            selected = selectedLang == code,
                            onClick = { onSelectLang(code) },
                            label = { Text(label) }
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = translateToEn, onCheckedChange = onTranslateChange)
                    Text("Dịch trực tiếp sang Tiếng Anh")
                }

                Text("Số ký tự tối đa mỗi dòng phụ đề: ${if (maxChars == 0) "Tự nhiên" else maxChars}")
                Slider(
                    value = maxChars.toFloat(),
                    onValueChange = { onMaxCharsChange(it.toInt()) },
                    valueRange = 0f..80f
                )

                Text("Số luồng CPU xử lý: $cpuThreads")
                Slider(
                    value = cpuThreads.toFloat(),
                    onValueChange = { onThreadsChange(it.toInt().coerceAtLeast(1)) },
                    valueRange = 1f..8f,
                    steps = 6
                )
            }
        }

        if (state.isRunning) {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.phaseText, fontWeight = FontWeight.Medium)
                    LinearProgressIndicator(
                        progress = { state.progress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("${state.progress}%", modifier = Modifier.align(Alignment.End))
                    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                        Text("Hủy tiến trình")
                    }
                }
            }
        } else {
            Button(
                onClick = onStart,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Icon(Icons.Default.AutoAwesome, null)
                Spacer(Modifier.width(8.dp))
                Text("Bắt đầu chép lời ra SRT", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun SrtEditorScreen(
    segments: List<SrtSegment>,
    hasAudio: Boolean,
    onPlaySegment: (Long) -> Unit,
    onPauseAudio: () -> Unit,
    onEditClick: (Int) -> Unit,
    onCopySrt: () -> Unit,
    onExport: (String) -> Unit,
    onShare: () -> Unit
) {
    if (segments.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Chưa có phụ đề nào. Hãy chép lời ở tab đầu tiên.")
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = { onExport("srt") }, modifier = Modifier.weight(1f)) {
                Text("Lưu .SRT")
            }
            OutlinedButton(onClick = { onExport("vtt") }) { Text(".VTT") }
            OutlinedButton(onClick = { onExport("txt") }) { Text(".TXT") }
            IconButton(onClick = onCopySrt) { Icon(Icons.Default.ContentCopy, "Copy") }
            IconButton(onClick = onShare) { Icon(Icons.Default.Share, "Share") }
            if (hasAudio) {
                IconButton(onClick = onPauseAudio) { Icon(Icons.Default.Stop, "Dừng nghe") }
            }
        }

        Spacer(Modifier.height(8.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(segments) { index, seg ->
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "#${index + 1}  ${SrtFormatter.formatSrtTime(seg.startMs)} --> ${SrtFormatter.formatSrtTime(seg.endMs)}",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row {
                                if (hasAudio) {
                                    IconButton(
                                        onClick = { onPlaySegment(seg.startMs) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, "Nghe đoạn này")
                                    }
                                }
                                IconButton(
                                    onClick = { onEditClick(index) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.Default.Edit, "Sửa")
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(seg.text, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
fun EditSegmentDialog(
    segment: SrtSegment,
    onDismiss: () -> Unit,
    onSave: (SrtSegment) -> Unit
) {
    var text by remember { mutableStateOf(segment.text) }
    var startStr by remember { mutableStateOf(SrtFormatter.formatSrtTime(segment.startMs)) }
    var endStr by remember { mutableStateOf(SrtFormatter.formatSrtTime(segment.endMs)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chỉnh sửa đoạn #${segment.id}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = startStr,
                    onValueChange = { startStr = it },
                    label = { Text("Bắt đầu (HH:MM:SS,mmm)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = endStr,
                    onValueChange = { endStr = it },
                    label = { Text("Kết thúc (HH:MM:SS,mmm)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Nội dung phụ đề") },
                    minLines = 3
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val s = SrtFormatter.parseSrtTime(startStr) ?: segment.startMs
                val e = SrtFormatter.parseSrtTime(endStr) ?: segment.endMs
                onSave(segment.copy(startMs = s, endMs = e, text = text.trim()))
            }) { Text("Lưu") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Hủy") }
        }
    )
}

@Composable
fun ModelManagerScreen(
    installedModels: List<File>,
    onRefresh: () -> Unit,
    onSelectAndBack: (File) -> Unit,
    scope: kotlinx.coroutines.CoroutineScope
) {
    val context = LocalContext.current
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }

    val binPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val name = queryFileName(context, uri)
                    ModelManager.importLocalModel(context, uri, name)
                    onRefresh()
                    Toast.makeText(context, "Đã nạp model $name thành công!", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "Lỗi nạp file: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Mô hình tích hợp sẵn trong APK:", fontWeight = FontWeight.Bold)
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("ggml-medium.bin (Tích hợp sẵn - 1.53 GB)", fontWeight = FontWeight.Bold)
                Text("Đã đóng gói sẵn trong app, luôn hoạt động Offline 100%.")
            }
        }

        HorizontalDivider()
        Text("Mô hình bổ sung đã lưu thêm trên máy:", fontWeight = FontWeight.Bold)
        if (installedModels.isEmpty()) {
            Text("Chưa tải thêm mô hình phụ nào.")
        } else {
            installedModels.forEach { file ->
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(file.name, fontWeight = FontWeight.Bold)
                            Text("${file.length() / (1024 * 1024)} MB")
                        }
                        Row {
                            TextButton(onClick = { onSelectAndBack(file) }) { Text("Dùng") }
                            IconButton(onClick = {
                                file.delete()
                                onRefresh()
                            }) { Icon(Icons.Default.Delete, "Xóa") }
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = { binPicker.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.FolderOpen, null)
            Spacer(Modifier.width(8.dp))
            Text("Nạp thêm file .bin từ bộ nhớ máy")
        }

        HorizontalDivider()
        Text("Tải thêm mô hình nhẹ dự phòng (nếu máy yếu RAM):", fontWeight = FontWeight.Bold)

        ModelManager.availableModels.forEach { model ->
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${model.displayName} (${model.sizeLabel})", fontWeight = FontWeight.Bold)
                    Text(model.description, style = MaterialTheme.typography.bodySmall)
                    if (downloadingId == model.id) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Đang tải: $progress%")
                    } else {
                        Button(
                            onClick = {
                                downloadingId = model.id
                                progress = 0
                                scope.launch {
                                    try {
                                        ModelManager.downloadModel(context, model) { progress = it }
                                        onRefresh()
                                        Toast.makeText(context, "Tải xong ${model.fileName}!", Toast.LENGTH_SHORT).show()
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Lỗi tải: ${e.message}", Toast.LENGTH_LONG).show()
                                    } finally {
                                        downloadingId = null
                                    }
                                }
                            },
                            enabled = downloadingId == null
                        ) {
                            Icon(Icons.Default.Download, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Tải về máy")
                        }
                    }
                }
            }
        }
    }
}

fun queryFileName(context: Context, uri: Uri): String {
    var name = "audio.mp3"
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) {
            name = cursor.getString(idx)
        }
    }
    return name
}
