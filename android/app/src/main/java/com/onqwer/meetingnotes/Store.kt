package com.onqwer.meetingnotes

import android.content.Context
import com.onqwer.meetingnotes.engine.Minutes
import com.onqwer.meetingnotes.engine.Utterance
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Status(val label: String) {
    RECORDING("녹음 중"), RECORDED("녹음됨"), QUEUED("대기 중"), PROCESSING("처리 중"), DONE("완료"), FAILED("실패")
}

data class Meeting(
    val id: String,
    val title: String,
    val createdAt: Long,
    val durationSec: Float = 0f,
    val status: Status = Status.RECORDED,
    val engine: String = "",
    val numSpeakers: Int = 0, // 0 = 자동
    val speakerNames: Map<Int, String> = emptyMap(),
    val error: String = "",
    val source: String = "녹음",
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("title", title); put("createdAt", createdAt); put("durationSec", durationSec.toDouble())
        put("status", status.name); put("engine", engine); put("numSpeakers", numSpeakers); put("error", error); put("source", source)
        put("speakerNames", JSONObject().apply { speakerNames.forEach { (k, v) -> put(k.toString(), v) } })
    }

    companion object {
        fun fromJson(o: JSONObject) = Meeting(
            id = o.getString("id"), title = o.optString("title"), createdAt = o.optLong("createdAt"),
            durationSec = o.optDouble("durationSec", 0.0).toFloat(),
            status = runCatching { Status.valueOf(o.optString("status")) }.getOrDefault(Status.RECORDED),
            engine = o.optString("engine"), numSpeakers = o.optInt("numSpeakers"), error = o.optString("error"),
            source = o.optString("source", "녹음"),
            speakerNames = o.optJSONObject("speakerNames")?.let { n -> n.keys().asSequence().associate { it.toInt() to n.getString(it) } } ?: emptyMap(),
        )
    }
}

/** 회의는 앱 폴더 meetings/<id>/ 에 저장한다: meta.json, audio.wav, utterances.json, minutes.md */
object Store {
    private lateinit var root: File
    private val _meetings = MutableStateFlow<List<Meeting>>(emptyList())
    val meetings: StateFlow<List<Meeting>> = _meetings

    fun init(ctx: Context) {
        root = File(ctx.filesDir, "meetings").apply { mkdirs() }
        // 앱이 녹음·처리 도중 꺼졌다면 상태를 되돌린다
        reload()
        for (m in _meetings.value) {
            if (m.status == Status.RECORDING) save(m.copy(status = Status.RECORDED, durationSec = audioSeconds(m.id)))
            if (m.status == Status.PROCESSING || m.status == Status.QUEUED) {
                val last = Diag.text().lines().filter { it.contains("[") || it.contains("종료 사유") }.takeLast(4).joinToString("\n")
                save(m.copy(status = Status.FAILED, error = "앱이 중간에 종료되었습니다. 모델 관리 → 진단 기록을 보내 주세요.\n$last"))
            }
        }
    }

    fun dir(id: String) = File(root, id).apply { mkdirs() }
    fun audio(id: String) = File(dir(id), "audio.wav")
    fun minutesFile(id: String) = File(dir(id), "minutes.md")

    fun reload() {
        _meetings.value = root.listFiles().orEmpty().mapNotNull { d ->
            runCatching { Meeting.fromJson(JSONObject(File(d, "meta.json").readText())) }.getOrNull()
        }.sortedByDescending { it.createdAt }
    }

    fun get(id: String) = _meetings.value.firstOrNull { it.id == id }

    @Synchronized
    fun save(m: Meeting) {
        val f = File(dir(m.id), "meta.json")
        val tmp = File(f.path + ".tmp")
        tmp.writeText(m.toJson().toString())
        tmp.renameTo(f) || run { f.delete(); tmp.renameTo(f) }
        _meetings.value = (_meetings.value.filter { it.id != m.id } + m).sortedByDescending { it.createdAt }
    }

    fun update(id: String, f: (Meeting) -> Meeting) { get(id)?.let { save(f(it)) } }

    fun create(source: String = "녹음", title: String? = null): Meeting {
        val now = System.currentTimeMillis()
        val id = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val m = Meeting(id = id, title = title ?: (SimpleDateFormat("M월 d일 HH:mm 회의", Locale.KOREAN).format(Date(now))), createdAt = now, source = source)
        save(m)
        return m
    }

    fun delete(id: String) {
        File(root, id).deleteRecursively()
        _meetings.value = _meetings.value.filter { it.id != id }
    }

    fun audioSeconds(id: String): Float = ((audio(id).length() - 44).coerceAtLeast(0) / 2f / 16000f)

    fun saveUtterances(id: String, utts: List<Utterance>) {
        val arr = JSONArray()
        utts.forEach { arr.put(JSONObject().put("s", it.start.toDouble()).put("e", it.end.toDouble()).put("k", it.speaker).put("t", it.text)) }
        File(dir(id), "utterances.json").writeText(arr.toString())
    }

    fun utterances(id: String): List<Utterance> {
        val f = File(dir(id), "utterances.json")
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            Utterance(it.getDouble("s").toFloat(), it.getDouble("e").toFloat(), it.getInt("k"), it.getString("t"))
        }
    }

    /** 화자 이름·제목이 바뀌면 회의록을 다시 쓴다. */
    fun rebuildMinutes(id: String): String {
        val m = get(id) ?: return ""
        val md = Minutes.markdown(Minutes.Info(m.title, m.createdAt, m.durationSec, m.engine, m.speakerNames), utterances(id))
        minutesFile(id).writeText(md)
        return md
    }
}
