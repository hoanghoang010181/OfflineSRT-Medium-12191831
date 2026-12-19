package com.offline.srt

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import java.nio.ByteOrder

object AudioDecoder {
    private class PrimitiveFloatList(initialCapacity: Int = 16384) {
        private var data = FloatArray(initialCapacity)
        var size = 0
            private set

        fun add(value: Float) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        fun toFloatArray(): FloatArray = data.copyOf(size)
    }

    fun decodeTo16kMonoFloat(
        context: Context,
        uri: Uri,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit
    ): FloatArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var audioTrackIndex = -1
        var inputFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                inputFormat = fmt
                break
            }
        }
        require(audioTrackIndex >= 0 && inputFormat != null) {
            "Khong tim thay track am thanh trong file da chon."
        }

        extractor.selectTrack(audioTrackIndex)
        val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
            inputFormat.getLong(MediaFormat.KEY_DURATION)
        } else 0L

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(inputFormat, null, null, 0)
        codec.start()

        val output = PrimitiveFloatList(16000 * 30)
        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

        val targetRate = 16000.0
        var step = sampleRate.toDouble() / targetRate
        var phase = 0.0
        var prevSample = 0f
        var hasPrev = false

        try {
            while (!outputDone) {
                if (isCancelled()) throw InterruptedException("Da huy giai ma am thanh")

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(
                                inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            if (durationUs > 0) {
                                val pct = ((pts.toDouble() / durationUs) * 100).toInt().coerceIn(0, 99)
                                onProgress(pct)
                            }
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            step = sampleRate.toDouble() / targetRate
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        ) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }

                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            val frameSamples = when (pcmEncoding) {
                                AudioFormat.ENCODING_PCM_FLOAT -> {
                                    val fb = outBuf.asFloatBuffer()
                                    val arr = FloatArray(fb.remaining())
                                    fb.get(arr)
                                    arr
                                }
                                AudioFormat.ENCODING_PCM_8BIT -> {
                                    val count = bufferInfo.size
                                    FloatArray(count) {
                                        ((outBuf.get().toInt() and 0xFF) - 128) / 128f
                                    }
                                }
                                else -> {
                                    val sb = outBuf.asShortBuffer()
                                    val count = sb.remaining()
                                    FloatArray(count) { sb.get() / 32768f }
                                }
                            }

                            val totalFrames = frameSamples.size / channelCount
                            for (f in 0 until totalFrames) {
                                var mono = 0f
                                val base = f * channelCount
                                for (c in 0 until channelCount) {
                                    mono += frameSamples[base + c]
                                }
                                mono /= channelCount

                                if (!hasPrev) {
                                    prevSample = mono
                                    hasPrev = true
                                }

                                if (sampleRate == 16000) {
                                    output.add(mono)
                                } else {
                                    while (phase < 1.0) {
                                        val interp = prevSample + ((mono - prevSample) * phase.toFloat())
                                        output.add(interp)
                                        phase += step
                                    }
                                    phase -= 1.0
                                    prevSample = mono
                                }
                            }
                        }

                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
            onProgress(100)
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }

        return output.toFloatArray()
    }
}
