package com.offline.srt

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object ModelManager {
    val availableModels = listOf(
        WhisperModelInfo(
            id = "tiny",
            displayName = "Whisper Tiny (Da ngon ngu)",
            fileName = "ggml-tiny.bin",
            sizeLabel = "~75 MB",
            description = "Sieu nhe, chay nhanh. Hop thoai ro, it tap am.",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin"
        ),
        WhisperModelInfo(
            id = "base",
            displayName = "Whisper Base (Da ngon ngu)",
            fileName = "ggml-base.bin",
            sizeLabel = "~142 MB",
            description = "Can bang giua toc do va do chuan cho tieng Viet & Anh.",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin"
        ),
        WhisperModelInfo(
            id = "small-q5_1",
            displayName = "Whisper Small Q5_1",
            fileName = "ggml-small-q5_1.bin",
            sizeLabel = "~181 MB",
            description = "Nhe RAM hon Medium, nhan dien tieng Viet tot.",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin"
        )
    )

    fun getModelsDir(context: Context): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getInstalledModels(context: Context): List<File> {
        return getModelsDir(context)
            .listFiles { f -> f.isFile && f.name.endsWith(".bin") && f.length() > 1_000_000 }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    suspend fun downloadModel(
        context: Context,
        model: WhisperModelInfo,
        onProgress: (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val destFile = File(getModelsDir(context), model.fileName)
        val tempFile = File(getModelsDir(context), "${model.fileName}.part")

        var urlStr = model.downloadUrl
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 5) {
                val next = conn.getHeaderField("Location") ?: break
                urlStr = if (next.startsWith("http")) next else URL(URL(urlStr), next).toString()
                conn.disconnect()
                redirects++
            } else break
        }

        if (conn.responseCode !in 200..299) {
            throw RuntimeException("Loi tai model: HTTP ${conn.responseCode}")
        }

        val totalBytes = conn.contentLengthLong
        conn.inputStream.use { input ->
            FileOutputStream(tempFile).use { out ->
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    out.write(buf, 0, read)
                    downloaded += read
                    if (totalBytes > 0) {
                        onProgress(((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100))
                    }
                }
            }
        }
        if (destFile.exists()) destFile.delete()
        tempFile.renameTo(destFile)
        onProgress(100)
        destFile
    }

    suspend fun importLocalModel(
        context: Context,
        uri: Uri,
        fileName: String
    ): File = withContext(Dispatchers.IO) {
        val safeName = if (fileName.endsWith(".bin")) fileName else "$fileName.bin"
        val destFile = File(getModelsDir(context), safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { out ->
                input.copyTo(out)
            }
        } ?: throw RuntimeException("Khong the doc file mo hinh.")
        destFile
    }
}
