package com.onqwer.meetingnotes

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.onqwer.meetingnotes.engine.Wav
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder

/**
 * 다른 앱의 녹음 파일(m4a·mp3·wav 등)을 16kHz 모노 WAV로 바꾼다 (안드로이드 내장 디코더 사용).
 * 긴 파일도 메모리에 다 올리지 않고 조각마다 바꿔서 바로 쓴다.
 */
object AudioImport {
    fun toWav16k(ctx: Context, uri: Uri, out: File, cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?: error("오디오 트랙이 없습니다.")
        ex.selectTrack(track)
        val fmt = ex.getTrackFormat(track)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(fmt, null, null, 0)
        codec.start()

        val tmp = File(out.path + ".part")
        var dataBytes = 0L
        // 리샘플 상태 (조각 경계에서도 이어지게)
        var srcPos = 0.0
        var prev = 0f
        var carry = FloatArray(0)
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(Wav.header(16000, 1, 0))
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                while (!outputDone) {
                    if (cancelled()) error("취소됨")
                    if (!inputDone) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = codec.getInputBuffer(ii)!!
                            val n = ex.readSampleData(buf, 0)
                            if (n < 0) {
                                codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                                if (durUs > 0) progress((ex.sampleTime.toFloat() / durUs).coerceIn(0f, 1f))
                                ex.advance()
                            }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val of = codec.outputFormat
                        sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    } else if (oi >= 0) {
                        if (info.size > 0) {
                            val ob = codec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                            ob.position(info.offset); ob.limit(info.offset + info.size)
                            val sb = ob.asShortBuffer()
                            val frames = sb.remaining() / ch
                            val mono = FloatArray(frames)
                            for (i in 0 until frames) {
                                var s = 0f
                                for (c in 0 until ch) s += sb.get(i * ch + c)
                                mono[i] = s / ch / 32768f
                            }
                            // 선형 보간 리샘플 (sr → 16000), 조각 사이 연속
                            val x = if (carry.isEmpty()) mono else carry + mono
                            val step = sr / 16000.0
                            val outBuf = java.io.ByteArrayOutputStream()
                            while (srcPos + 1 < x.size) {
                                val j = srcPos.toInt()
                                val f = (srcPos - j).toFloat()
                                val v = x[j] + (x[j + 1] - x[j]) * f
                                val s = (v.coerceIn(-1f, 1f) * 32767f).toInt()
                                outBuf.write(s and 0xff); outBuf.write(s shr 8 and 0xff)
                                srcPos += step
                            }
                            val keepFrom = srcPos.toInt().coerceAtMost(x.size)
                            carry = x.copyOfRange(keepFrom, x.size)
                            srcPos -= keepFrom
                            prev = x.lastOrNull() ?: prev
                            val bytes = outBuf.toByteArray()
                            fos.write(bytes)
                            dataBytes += bytes.size
                        }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            Wav.fixHeader(tmp)
            out.delete()
            check(tmp.renameTo(out)) { "저장 실패" }
            progress(1f)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            ex.release()
            tmp.delete()
        }
    }
}
