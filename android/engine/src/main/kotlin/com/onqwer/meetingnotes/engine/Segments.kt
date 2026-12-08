package com.onqwer.meetingnotes.engine

/** 화자분리 결과 한 구간 (초 단위). */
data class Turn(val start: Float, val end: Float, val speaker: Int)

/** 전사까지 끝난 발화. */
data class Utterance(val start: Float, val end: Float, val speaker: Int, val text: String)

object Segments {
    /**
     * 화자분리 구간을 전사하기 좋은 덩어리로 정리한다.
     * - 같은 화자가 짧은 틈(maxGap)을 두고 이어 말하면 합친다 (단 maxLen을 넘지 않게)
     * - maxLen보다 긴 구간은 나눈다 (Nano는 35초 이하만 받는다)
     * - 너무 짧은 구간(minLen 미만)은 버린다 (기침·잡음)
     */
    fun prepare(turns: List<Turn>, maxGap: Float = 1.0f, maxLen: Float = 25f, minLen: Float = 0.4f): List<Turn> {
        val sorted = turns.filter { it.end > it.start }.sortedBy { it.start }
        val merged = ArrayList<Turn>()
        for (t in sorted) {
            val last = merged.lastOrNull()
            if (last != null && last.speaker == t.speaker && t.start - last.end <= maxGap && t.end - last.start <= maxLen) {
                merged[merged.size - 1] = last.copy(end = maxOf(last.end, t.end))
            } else merged.add(t)
        }
        val out = ArrayList<Turn>()
        for (t in merged) {
            val len = t.end - t.start
            if (len < minLen) continue
            if (len <= maxLen) { out.add(t); continue }
            val pieces = Math.ceil((len / maxLen).toDouble()).toInt()
            val step = len / pieces
            for (i in 0 until pieces) out.add(Turn(t.start + i * step, minOf(t.end, t.start + (i + 1) * step), t.speaker))
        }
        return out
    }

    /** 화자분리를 쓰지 않을 때: 일정 길이로 자른다. */
    fun fixed(totalSeconds: Float, len: Float = 25f): List<Turn> {
        val out = ArrayList<Turn>()
        var s = 0f
        while (s < totalSeconds) {
            out.add(Turn(s, minOf(totalSeconds, s + len), 0))
            s += len
        }
        return out
    }

    /** 화자 번호를 처음 말한 순서대로 0,1,2…로 다시 매긴다. */
    fun renumber(turns: List<Turn>): List<Turn> {
        val map = LinkedHashMap<Int, Int>()
        return turns.sortedBy { it.start }.map { t -> t.copy(speaker = map.getOrPut(t.speaker) { map.size }) }
    }

    fun slice(audio: FloatArray, start: Float, end: Float, pad: Float = 0.15f, sr: Int = 16000): FloatArray {
        val a = ((start - pad) * sr).toInt().coerceIn(0, audio.size)
        val b = ((end + pad) * sr).toInt().coerceIn(a, audio.size)
        return audio.copyOfRange(a, b)
    }

    /** 이어지는 같은 화자 발화를 문단으로 묶는다 (회의록 대화록용). */
    fun paragraphs(utts: List<Utterance>, maxGap: Float = 3f): List<Utterance> {
        val out = ArrayList<Utterance>()
        for (u in utts.filter { it.text.isNotBlank() }.sortedBy { it.start }) {
            val last = out.lastOrNull()
            if (last != null && last.speaker == u.speaker && u.start - last.end <= maxGap) {
                out[out.size - 1] = last.copy(end = u.end, text = "${last.text} ${u.text}")
            } else out.add(u)
        }
        return out
    }
}
