package com.offline.srt

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TranscribeUiState(
    val isRunning: Boolean = false,
    val phaseText: String = "",
    val progress: Int = 0,
    val segments: List<SrtSegment> = emptyList(),
    val error: String? = null,
    val completedMillis: Long = 0L
)

class TranscribeService : Service() {
    companion object {
        const val CHANNEL_ID = "offline_srt_channel"
        const val NOTIF_ID = 1001

        private val _state = MutableStateFlow(TranscribeUiState())
        val state: StateFlow<TranscribeUiState> = _state.asStateFlow()

        fun updateSegments(newSegments: List<SrtSegment>) {
            _state.value = _state.value.copy(segments = newSegments)
        }

        fun clearError() {
            _state.value = _state.value.copy(error = null)
        }

        fun startTask(
            context: Context,
            audioUri: Uri,
            modelPath: String,
            language: String,
            translate: Boolean,
            threads: Int,
            maxChars: Int
        ) {
            val intent = Intent(context, TranscribeService::class.java).apply {
                action = "START"
                putExtra("audioUri", audioUri.toString())
                putExtra("modelPath", modelPath)
                putExtra("language", language)
                putExtra("translate", translate)
                putExtra("threads", threads)
                putExtra("maxChars", maxChars)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancelTask(context: Context) {
            val intent = Intent(context, TranscribeService::class.java).apply {
                action = "CANCEL"
            }
            context.startService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var currentJob: Job? = null
    @Volatile
    private var cancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "CANCEL" -> {
                cancelled = true
                WhisperBridge.nativeAbort()
                currentJob?.cancel()
                _state.value = _state.value.copy(
                    isRunning = false,
                    phaseText = "Đã hủy tác vụ.",
                    progress = 0
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }

            "START" -> {
                val uriStr = intent.getStringExtra("audioUri") ?: return START_NOT_STICKY
                val modelPath = intent.getStringExtra("modelPath") ?: return START_NOT_STICKY
                val language = intent.getStringExtra("language") ?: "vi"
                val translate = intent.getBooleanExtra("translate", false)
                val threads = intent.getIntExtra("threads", 4)
                val maxChars = intent.getIntExtra("maxChars", 42)

                cancelled = false
                startForeground(NOTIF_ID, buildNotif("Đang chuẩn bị giải mã âm thanh..."))
                runTranscription(Uri.parse(uriStr), modelPath, language, translate, threads, maxChars)
            }
        }
        return START_NOT_STICKY
    }

    private fun runTranscription(
        audioUri: Uri,
        modelPath: String,
        language: String,
        translate: Boolean,
        threads: Int,
        maxChars: Int
    ) {
        currentJob?.cancel()
        currentJob = scope.launch {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OfflineSRT::WakeLock")
            wakeLock.acquire(60 * 60 * 1000L)

            val startTs = System.currentTimeMillis()
            var ctxPtr = 0L
            try {
                _state.value = TranscribeUiState(
                    isRunning = true,
                    phaseText = "Bước 1/3: Đang giải mã âm thanh sang 16kHz...",
                    progress = 0
                )

                val pcm = AudioDecoder.decodeTo16kMonoFloat(
                    context = applicationContext,
                    uri = audioUri,
                    isCancelled = { cancelled }
                ) { pct ->
                    _state.value = _state.value.copy(progress = pct)
                    updateNotif("Đang giải mã âm thanh: $pct%")
                }

                if (cancelled) return@launch

                _state.value = _state.value.copy(
                    phaseText = "Bước 2/3: Đang nạp mô hình AI Offline (Medium ~1.53 GB)...",
                    progress = 0
                )
                updateNotif("Đang nạp mô hình AI...")

                ctxPtr = if (modelPath.startsWith("ASSET:")) {
                    val assetName = modelPath.removePrefix("ASSET:")
                    WhisperBridge.nativeInitFromAsset(applicationContext.assets, assetName)
                } else {
                    WhisperBridge.nativeInit(modelPath)
                }

                if (ctxPtr == 0L) {
                    throw RuntimeException("Không thể nạp mô hình AI (có thể thiếu RAM hoặc file bị hỏng).")
                }

                _state.value = _state.value.copy(
                    phaseText = "Bước 3/3: AI đang chép lời & căn mốc thời gian...",
                    progress = 0
                )

                val collected = mutableListOf<SrtSegment>()
                var idx = 1

                val code = WhisperBridge.nativeTranscribe(
                    ctxPtr = ctxPtr,
                    audioData = pcm,
                    language = language,
                    translate = translate,
                    threads = threads,
                    maxCharsPerLine = maxChars,
                    callback = object : TranscribeCallback {
                        override fun onProgress(progress: Int) {
                            _state.value = _state.value.copy(progress = progress)
                            updateNotif("AI đang chép lời: $progress%")
                        }

                        override fun onSegment(startMs: Long, endMs: Long, text: String) {
                            val clean = text.trim()
                            if (clean.isNotEmpty()) {
                                collected.add(SrtSegment(idx++, startMs, endMs, clean))
                            }
                        }
                    }
                )

                if (cancelled || code == -2) return@launch
                if (code != 0) throw RuntimeException("Lỗi xử lý Whisper (mã $code)")

                val elapsed = System.currentTimeMillis() - startTs
                _state.value = TranscribeUiState(
                    isRunning = false,
                    phaseText = "Hoàn tất ${collected.size} đoạn phụ đề!",
                    progress = 100,
                    segments = collected,
                    completedMillis = elapsed
                )
            } catch (e: Exception) {
                if (!cancelled) {
                    _state.value = _state.value.copy(
                        isRunning = false,
                        error = e.message ?: "Đã xảy ra lỗi không xác định."
                    )
                }
            } finally {
                if (ctxPtr != 0L) WhisperBridge.nativeFree(ctxPtr)
                if (wakeLock.isHeld) wakeLock.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Xử lý phụ đề Offline",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotif(text: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle("Offline SRT Studio")
        .setContentText(text)
        .setSmallIcon(R.drawable.ic_launcher)
        .setOngoing(true)
        .build()

    private fun updateNotif(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(text))
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
