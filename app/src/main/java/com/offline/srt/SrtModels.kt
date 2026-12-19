package com.offline.srt

import java.util.Locale

data class SrtSegment(
    val id: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

data class WhisperModelInfo(
    val id: String,
    val displayName: String,
    val fileName: String,
    val sizeLabel: String,
    val description: String,
    val downloadUrl: String
)

object SrtFormatter {
    fun formatSrtTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000
        val minutes = (safe % 3_600_000) / 60_000
        val seconds = (safe % 60_000) / 1000
        val millis = safe % 1000
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    fun formatVttTime(ms: Long): String = formatSrtTime(ms).replace(',', '.')

    fun parseSrtTime(input: String): Long? {
        return try {
            val clean = input.trim().replace('.', ',')
            val parts = clean.split(":", ",")
            if (parts.size != 4) return null
            val h = parts[0].toLong()
            val m = parts[1].toLong()
            val s = parts[2].toLong()
            val ms = parts[3].toLong()
            h * 3_600_000 + m * 60_000 + s * 1000 + ms
        } catch (_: Exception) {
            null
        }
    }

    fun toSrt(segments: List<SrtSegment>): String = buildString {
        segments.forEachIndexed { index, seg ->
            append(index + 1).append('\n')
            append(formatSrtTime(seg.startMs))
            append(" --> ")
            append(formatSrtTime(seg.endMs)).append('\n')
            append(seg.text.trim()).append("\n\n")
        }
    }

    fun toVtt(segments: List<SrtSegment>): String = buildString {
        append("WEBVTT\n\n")
        segments.forEach { seg ->
            append(formatVttTime(seg.startMs))
            append(" --> ")
            append(formatVttTime(seg.endMs)).append('\n')
            append(seg.text.trim()).append("\n\n")
        }
    }

    fun toTxt(segments: List<SrtSegment>): String =
        segments.joinToString("\n") { it.text.trim() }
}
