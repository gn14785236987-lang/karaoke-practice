package com.tim.karaoke

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.roundToInt

/** 把音檔解碼成單聲道、降取樣（約 11 kHz）的 FloatArray，給自動產生音準線用 */
object AudioDecoder {
    class Pcm(val data: FloatArray, val sampleRate: Int)

    private class FloatBuilder {
        var arr = FloatArray(1 shl 20)
        var size = 0
        fun add(v: Float) {
            if (size == arr.size) arr = arr.copyOf(arr.size * 2)
            arr[size++] = v
        }
        fun build(): FloatArray = arr.copyOf(size)
    }

    fun decodeMono(file: File, targetRate: Int = 11025, progress: (Float) -> Unit = {}): Pcm {
        val ex = MediaExtractor()
        ex.setDataSource(file.absolutePath)
        var track = -1
        for (i in 0 until ex.trackCount) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                track = i; break
            }
        }
        if (track < 0) { ex.release(); throw IllegalArgumentException("檔案裡沒有音軌") }
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L

        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var floatPcm = false
        var factor = max(1, (sr.toDouble() / targetRate).roundToInt())

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()

        val out = FloatBuilder()
        var acc = 0f
        var accN = 0
        val info = MediaCodec.BufferInfo()
        var inDone = false
        var outDone = false
        try {
            while (!outDone) {
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    factor = max(1, (sr.toDouble() / targetRate).roundToInt())
                } else if (oi >= 0) {
                    val b = codec.getOutputBuffer(oi)!!
                    b.position(info.offset)
                    b.limit(info.offset + info.size)
                    b.order(ByteOrder.nativeOrder())
                    if (floatPcm) {
                        val fb = b.asFloatBuffer()
                        while (fb.remaining() >= ch) {
                            var s = 0f
                            for (c in 0 until ch) s += fb.get()
                            acc += s / ch; accN++
                            if (accN == factor) { out.add(acc / factor); acc = 0f; accN = 0 }
                        }
                    } else {
                        val sb = b.asShortBuffer()
                        while (sb.remaining() >= ch) {
                            var s = 0f
                            for (c in 0 until ch) s += sb.get() / 32768f
                            acc += s / ch; accN++
                            if (accN == factor) { out.add(acc / factor); acc = 0f; accN = 0 }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    if (durUs > 0) progress((info.presentationTimeUs.toFloat() / durUs).coerceIn(0f, 1f))
                }
            }
        } finally {
            codec.stop()
            codec.release()
            ex.release()
        }
        return Pcm(out.build(), (sr.toDouble() / factor).roundToInt())
    }
}
