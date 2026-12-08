package com.onqwer.meetingnotes.engine

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16비트 PCM WAV 읽기·쓰기. 녹음은 16kHz 모노로 저장한다. */
object Wav {
    const val HEADER = 44

    fun header(sampleRate: Int, channels: Int, dataBytes: Long): ByteArray {
        val b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt((36 + dataBytes).toInt()).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
        b.putInt(sampleRate).putInt(sampleRate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
        b.put("data".toByteArray()).putInt(dataBytes.toInt())
        return b.array()
    }

    /** 녹음 도중 크기 필드를 갱신한다 (앱이 죽어도 그때까지의 녹음은 열린다). */
    fun fixHeader(file: File, sampleRate: Int = 16000, channels: Int = 1) {
        RandomAccessFile(file, "rw").use { raf ->
            val data = (raf.length() - HEADER).coerceAtLeast(0)
            raf.seek(0)
            raf.write(header(sampleRate, channels, data))
        }
    }

    /** WAV를 16kHz 모노 float로 읽는다 (다른 샘플레이트·스테레오면 변환). */
    fun read16k(file: File): FloatArray {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(12)
            raf.readFully(head)
            require(String(head, 0, 4) == "RIFF" && String(head, 8, 4) == "WAVE") { "WAV 파일이 아닙니다." }
            var sr = 16000
            var ch = 1
            var bits = 16
            while (raf.filePointer < raf.length()) {
                val id = ByteArray(4).also { raf.readFully(it) }
                val size = Integer.reverseBytes(raf.readInt()).toLong() and 0xffffffffL
                when (String(id)) {
                    "fmt " -> {
                        val f = ByteArray(size.toInt()).also { raf.readFully(it) }
                        val bb = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                        bb.short; ch = bb.short.toInt(); sr = bb.int; bb.int; bb.short; bits = bb.short.toInt()
                    }
                    "data" -> {
                        require(bits == 16) { "16비트 WAV만 지원합니다." }
                        // 녹음 중 꺼져 크기가 갱신되지 않았으면 파일 끝까지 읽는다
                        val avail = raf.length() - raf.filePointer
                        val n = if (size == 0L || size > avail) avail else size
                        val bytes = ByteArray(n.toInt()).also { raf.readFully(it) }
                        val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frames = sb.remaining() / ch
                        val mono = FloatArray(frames)
                        for (i in 0 until frames) {
                            var s = 0f
                            for (c in 0 until ch) s += sb.get(i * ch + c)
                            mono[i] = s / ch / 32768f
                        }
                        return if (sr == 16000) mono else resample(mono, sr, 16000)
                    }
                    else -> raf.seek(raf.filePointer + size + (size and 1))
                }
            }
        }
        error("WAV에 소리 데이터가 없습니다.")
    }

    fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to || x.isEmpty()) return x
        val n = (x.size.toLong() * to / from).toInt()
        val out = FloatArray(n)
        val ratio = from.toDouble() / to
        // 내릴 때는 간단한 저역 통과(이동 평균)로 접힘 잡음을 줄인다
        val src = if (from > to) boxFilter(x, Math.round(ratio).toInt().coerceAtLeast(1)) else x
        for (i in 0 until n) {
            val p = i * ratio
            val j = p.toInt()
            val f = (p - j).toFloat()
            val a = src[j.coerceAtMost(src.size - 1)]
            val b = src[(j + 1).coerceAtMost(src.size - 1)]
            out[i] = a + (b - a) * f
        }
        return out
    }

    private fun boxFilter(x: FloatArray, w: Int): FloatArray {
        if (w <= 1) return x
        val out = FloatArray(x.size)
        var acc = 0f
        for (i in x.indices) {
            acc += x[i]
            if (i >= w) acc -= x[i - w]
            out[i] = acc / minOf(i + 1, w)
        }
        return out
    }

    fun write16k(file: File, samples: FloatArray) {
        file.outputStream().buffered().use { o ->
            o.write(header(16000, 1, samples.size * 2L))
            val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) bb.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            o.write(bb.array())
        }
    }
}
