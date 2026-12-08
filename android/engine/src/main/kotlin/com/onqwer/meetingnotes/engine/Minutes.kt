package com.onqwer.meetingnotes.engine

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * LLM 없이 규칙으로 회의록 Markdown을 만든다.
 * 결정 사항·할 일은 문장 표현으로 뽑은 "후보"라서 사람이 확인해야 한다.
 */
object Minutes {
    private val DECISION = Regex("(하기로|기로 (했|하였|합|결정)|결정(했|하였|됐|되었|합니다|입니다)|확정|합의|으로 가겠|로 가겠|진행하겠습니다|정했)")
    private val TODO = Regex("(까지|담당|맡아|맡겠|해 주세요|해주세요|부탁(드립|합)|하겠습니다|할게요|할께요|하도록|챙겨|확인해|공유해|보내 주|보내주|준비해|예정입니다)")
    private val QUESTION = Regex("(\\?|나요[.?]?$|까요[.?]?$|습니까[.?]?$|인가요|있나요|없나요)")
    private val SENTENCE = Regex("(?<=[.!?。])\\s+|(?<=다\\.)\\s*|(?<=요\\.)\\s*")

    data class Info(
        val title: String,
        val startedAt: Long,
        val durationSec: Float,
        val engine: String,
        val speakerNames: Map<Int, String> = emptyMap(),
    )

    fun name(info: Info, speaker: Int) = info.speakerNames[speaker]?.takeIf { it.isNotBlank() } ?: "화자 ${speaker + 1}"

    fun ts(sec: Float): String {
        val s = sec.toInt()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
    }

    fun sentences(text: String): List<String> =
        text.split(SENTENCE).map { it.trim() }.filter { it.length >= 4 }

    data class Item(val speaker: Int, val at: Float, val text: String)

    fun extract(utts: List<Utterance>, re: Regex, limit: Int = 30): List<Item> {
        val seen = HashSet<String>()
        val out = ArrayList<Item>()
        for (u in utts) for (s in sentences(u.text)) {
            if (re.containsMatchIn(s) && seen.add(s)) out.add(Item(u.speaker, u.start, s))
            if (out.size >= limit) return out
        }
        return out
    }

    /** 같은 이름을 붙인 화자들은 한 사람으로 본다 (자동 화자 나누기가 한 사람을 여럿으로 나눴을 때 고치는 방법). */
    fun mergeByName(info: Info, utts: List<Utterance>): List<Utterance> {
        val canon = HashMap<String, Int>()
        val map = HashMap<Int, Int>()
        for (s in utts.map { it.speaker }.distinct().sorted()) {
            val n = info.speakerNames[s]?.trim().orEmpty()
            map[s] = if (n.isEmpty()) s else canon.getOrPut(n) { s }
        }
        return utts.map { it.copy(speaker = map[it.speaker] ?: it.speaker) }
    }

    fun markdown(info: Info, rawUtts: List<Utterance>): String {
        val utts = mergeByName(info, rawUtts)
        val paras = Segments.paragraphs(utts)
        val speakers = paras.map { it.speaker }.distinct().sorted()
        val talk = HashMap<Int, Float>()
        for (u in utts) talk[u.speaker] = (talk[u.speaker] ?: 0f) + (u.end - u.start)
        val date = SimpleDateFormat("yyyy-MM-dd (E) HH:mm", Locale.KOREAN).format(Date(info.startedAt))
        val sb = StringBuilder()
        sb.appendLine("# ${info.title}").appendLine()
        sb.appendLine("- 일시: $date")
        sb.appendLine("- 길이: ${ts(info.durationSec)}")
        sb.appendLine("- 참석(화자): " + speakers.joinToString(", ") { "${name(info, it)} (${ts(talk[it] ?: 0f)})" })
        sb.appendLine("- 음성인식: ${info.engine}")
        sb.appendLine()

        val decisions = extract(utts, DECISION)
        val todos = extract(utts, TODO).filter { t -> decisions.none { it.text == t.text } }
        val questions = extract(utts, QUESTION, 15)
        fun section(title: String, items: List<Item>, empty: String) {
            sb.appendLine("## $title").appendLine()
            if (items.isEmpty()) sb.appendLine("- $empty")
            for (i in items) sb.appendLine("- [${ts(i.at)}] **${name(info, i.speaker)}**: ${i.text}")
            sb.appendLine()
        }
        sb.appendLine("> 결정 사항·할 일·질문은 문장 표현으로 자동으로 뽑은 후보입니다. 확인 후 고쳐 쓰세요.").appendLine()
        section("결정 사항 (후보)", decisions, "찾은 문장 없음")
        section("할 일 (후보)", todos, "찾은 문장 없음")
        section("질문·확인 필요 (후보)", questions, "찾은 문장 없음")

        sb.appendLine("## 대화록").appendLine()
        for (p in paras) sb.appendLine("**${name(info, p.speaker)}** [${ts(p.start)}]  ").appendLine(p.text).appendLine()
        return sb.toString()
    }
}
