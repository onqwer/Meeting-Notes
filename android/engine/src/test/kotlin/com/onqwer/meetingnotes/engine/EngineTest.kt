package com.onqwer.meetingnotes.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EngineTest {
    @Test
    fun segmentsMergeAndSplit() {
        val t = listOf(Turn(0f, 3f, 1), Turn(3.5f, 6f, 1), Turn(6.2f, 8f, 0), Turn(10f, 70f, 1), Turn(71f, 71.2f, 0))
        val p = Segments.prepare(t)
        assertEquals(Turn(0f, 6f, 1), p[0])
        assertEquals(0, p[1].speaker)
        assertTrue(p.drop(2).all { it.end - it.start <= 25f + 1e-3 })
        assertTrue(p.none { it.end - it.start < 0.4f })
        assertEquals(listOf(0, 1, 0), Segments.renumber(listOf(Turn(0f, 1f, 5), Turn(1f, 2f, 2), Turn(2f, 3f, 5))).map { it.speaker })
    }

    @Test
    fun mergeMinorSpeakersReassignsToNeighbours() {
        // 두 사람(0,1) + 짧게 끼어든 가짜 화자 7, 9
        val t = listOf(
            Turn(0f, 30f, 0), Turn(30f, 31f, 7), Turn(31f, 60f, 1), Turn(60f, 62f, 9), Turn(62f, 100f, 0), Turn(100f, 130f, 1),
        )
        val m = Segments.mergeMinorSpeakers(t)
        assertEquals(setOf(0, 1), m.map { it.speaker }.toSet())
        assertEquals(0, m[1].speaker) // 30~31초는 바로 앞 화자 0 구간에 가장 가까움
        assertTrue(m[3].speaker in setOf(0, 1)) // 60~62초는 앞(1)·뒤(0) 구간과 같은 거리
        // 70명으로 쪼개져도 8명 이하로 줄인다
        val many = (0 until 70).map { Turn(it * 10f, it * 10f + 9f, it) } + listOf(Turn(700f, 1300f, 0), Turn(1300f, 1800f, 1))
        assertTrue(Segments.mergeMinorSpeakers(many).map { it.speaker }.toSet().size <= 8)
    }

    @Test
    fun sameNameMergesSpeakersInMinutes() {
        val utts = listOf(Utterance(0f, 5f, 0, "안녕하세요."), Utterance(5f, 9f, 2, "네 반갑습니다."), Utterance(9f, 12f, 3, "이어서 말하겠습니다."))
        val md = Minutes.markdown(Minutes.Info("t", 0L, 12f, "nano", mapOf(2 to "박팀장", 3 to "박팀장")), utts)
        assertTrue(md.contains("참석(화자): 화자 1 (00:05), 박팀장 (00:07)"), md)
        assertEquals(1, md.lines().count { it.startsWith("**박팀장**") }) // 이어지는 같은 사람 발화는 한 문단
    }

    @Test
    fun minutesExtraction() {
        val utts = listOf(
            Utterance(0f, 5f, 0, "안녕하세요. 오늘은 배포 일정을 논의하겠습니다."),
            Utterance(5f, 10f, 1, "다음 주 금요일까지 김대리가 터널 주소 고정 방법을 확인하기로 했습니다."),
            Utterance(10f, 14f, 0, "디자인 시안은 누가 공유해 주실 수 있나요?"),
            Utterance(14f, 18f, 1, "제가 내일까지 공유하겠습니다."),
        )
        val md = Minutes.markdown(Minutes.Info("테스트 회의", 0L, 18f, "nano", mapOf(1 to "김대리")), utts)
        println(md)
        assertTrue(md.contains("## 결정 사항"))
        assertTrue(md.lines().any { it.startsWith("- [00:05] **김대리**") && it.contains("확인하기로") })
        assertTrue(md.lines().any { it.contains("공유하겠습니다") })
        assertTrue(md.lines().any { it.contains("공유해 주실 수 있나요") })
    }

    @Test
    fun wavRoundTripAndResample() {
        val f = File.createTempFile("wavtest", ".wav")
        val x = FloatArray(16000) { (Math.sin(it * 2 * Math.PI * 440 / 16000) * 0.5).toFloat() }
        Wav.write16k(f, x)
        val y = Wav.read16k(f)
        assertEquals(x.size, y.size)
        assertTrue(kotlin.math.abs(x[100] - y[100]) < 1e-3)
        assertEquals(16000, Wav.resample(FloatArray(44100), 44100, 16000).size)
        f.delete()
    }

    /** -Pnano=<모델 폴더> -Pwav=<16k 이상 WAV> 를 주면 실제 Nano로 전사한다 (파이썬 참조 구현과 같은 결과여야 함). */
    @Test
    fun nanoTranscribe() {
        val dir = System.getProperty("nano").orEmpty()
        val wav = System.getProperty("wav").orEmpty()
        if (dir.isEmpty() || wav.isEmpty()) { println("nano/wav 미지정 → 건너뜀"); return }
        CohereNano(File(dir)).use { nano ->
            val audio = Wav.read16k(File(wav))
            val t0 = System.nanoTime()
            val parts = Segments.fixed(audio.size / 16000f).map { nano.transcribe(Segments.slice(audio, it.start, it.end, 0f)) }
            val dt = (System.nanoTime() - t0) / 1e9
            println("NANO [%.1fs audio, %.2fs] %s".format(audio.size / 16000f, dt, parts.joinToString(" ")))
            assertTrue(parts.joinToString(" ").contains("안녕하세요"))
        }
    }
}
