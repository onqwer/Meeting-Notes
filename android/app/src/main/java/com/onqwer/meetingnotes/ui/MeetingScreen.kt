package com.onqwer.meetingnotes.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.onqwer.meetingnotes.Engine
import com.onqwer.meetingnotes.Job
import com.onqwer.meetingnotes.Models
import com.onqwer.meetingnotes.Status
import com.onqwer.meetingnotes.Store
import com.onqwer.meetingnotes.WorkService
import com.onqwer.meetingnotes.engine.Minutes
import java.io.File

@Composable
fun MeetingScreen(id: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val meetings by Store.meetings.collectAsState()
    val m = meetings.firstOrNull { it.id == id }
    if (m == null) {
        androidx.compose.runtime.LaunchedEffect(Unit) { onBack() }
        return
    }
    val installed by Models.installed.collectAsState()
    val work by WorkService.state.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }
    var minutes by remember(m.status, m.speakerNames, m.title) {
        mutableStateOf(Store.minutesFile(id).takeIf { it.exists() }?.readText() ?: "")
    }

    fun share(file: File, mime: String) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "공유"))
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopBar(m.title, onBack = onBack) {
            if (m.status == Status.DONE) IconButton(onClick = {
                val out = File(ctx.cacheDir, "share").apply { mkdirs() }.resolve(m.title.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".md")
                out.writeText(minutes); share(out, "text/markdown")
            }) { Icon(Icons.Default.Share, "회의록 공유") }
            IconButton(onClick = { confirmDelete = true }, enabled = m.status != Status.RECORDING && m.status != Status.PROCESSING) {
                Icon(Icons.Default.Delete, "삭제")
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 900.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusChip(m.status)
                Text("  ${fmtDuration(m.durationSec)} · ${m.source}" + if (m.engine.isNotEmpty()) " · ${m.engine}" else "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            if (m.error.isNotEmpty()) Text(m.error, color = MaterialTheme.colorScheme.error)
            work?.takeIf { it.meetingId == id }?.let { WorkCard(it) }

            if (m.status in setOf(Status.RECORDED, Status.FAILED, Status.DONE)) ProcessPanel(id, m.numSpeakers, installed, rerun = m.status == Status.DONE)

            if (m.status == Status.DONE && minutes.isNotEmpty()) {
                var tab by remember { mutableIntStateOf(0) }
                TabRow(selectedTabIndex = tab) {
                    Tab(tab == 0, { tab = 0 }, text = { Text("회의록") })
                    Tab(tab == 1, { tab = 1 }, text = { Text("화자 이름·제목") })
                }
                if (tab == 0) Panel { MarkdownText(minutes) }
                else SpeakerEditor(id) { minutes = Store.rebuildMinutes(id) }
            }
            if (Store.audio(id).exists() && m.status != Status.RECORDING)
                TextButton(onClick = { share(Store.audio(id), "audio/wav") }) { Text("녹음 파일(WAV) 내보내기") }
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("회의 삭제") },
        text = { Text("녹음과 회의록을 이 폰에서 지웁니다. 되돌릴 수 없습니다.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; Store.delete(id); onBack() }) { Text("삭제", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("취소") } },
    )
}

@Composable
private fun ProcessPanel(id: String, numSpeakers: Int, installed: Set<String>, rerun: Boolean) {
    val ctx = LocalContext.current
    val engines = Engine.entries.filter { it.pack.id in installed }
    var engine by remember { mutableStateOf(engines.firstOrNull()) }
    val canDiarize = Models.DIARIZATION.id in installed
    var diarize by remember { mutableStateOf(canDiarize) }
    val prefs = remember { ctx.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    // 참석 인원: 이 회의에 정한 값 → 지난번에 고른 값 → 2명
    var speakers by remember { mutableIntStateOf(if (numSpeakers > 0) numSpeakers else prefs.getInt("lastSpeakers", 2)) }
    Panel {
        Text(if (rerun) "다시 만들기" else "회의록 만들기", fontWeight = FontWeight.SemiBold)
        if (engines.isEmpty()) {
            Text("음성인식 모델이 없습니다. 오른쪽 위 모델 관리에서 받아 주세요.", color = MaterialTheme.colorScheme.error)
            return@Panel
        }
        Text("음성인식", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            engines.forEach { e -> FilterChip(selected = engine == e, onClick = { engine = e }, label = { Text(e.label) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("화자 나누기", modifier = Modifier.weight(1f))
            Switch(checked = diarize && canDiarize, onCheckedChange = { diarize = it }, enabled = canDiarize)
        }
        if (diarize && canDiarize) {
            Text("말한 사람 수", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ((2..6) + listOf(0)).forEach { n ->
                    FilterChip(selected = speakers == n, onClick = { speakers = n }, label = { Text(if (n == 0) "모름" else "${n}명") })
                }
            }
            Text(
                if (speakers == 0) "모름(자동)은 한 사람이 여러 명으로 나뉠 수 있습니다. 결과에서 같은 이름을 붙이면 합쳐집니다."
                else "정한 인원수에 맞춰 나눕니다. 가장 정확한 방법입니다.",
                color = if (speakers == 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp,
            )
        }
        Button(onClick = {
            if (speakers > 0) prefs.edit().putInt("lastSpeakers", speakers).apply()
            Store.update(id) { it.copy(numSpeakers = speakers) }
            WorkService.enqueue(ctx, Job.Process(id, engine ?: Engine.NANO, diarize && canDiarize))
        }, modifier = Modifier.fillMaxWidth()) { Text(if (rerun) "다시 만들기" else "회의록 만들기") }
        Text("녹음 1시간 기준 수 분~수십 분 걸릴 수 있습니다 (폰 안에서 처리). 화면을 꺼도 계속됩니다.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
}

@Composable
private fun SpeakerEditor(id: String, onSaved: () -> Unit) {
    val m = Store.get(id) ?: return
    val talk = remember(id) { Store.utterances(id).groupBy { it.speaker }.mapValues { (_, v) -> v.sumOf { (it.end - it.start).toDouble() }.toFloat() } }
    val speakers = remember(id) { talk.entries.sortedByDescending { it.value }.map { it.key } }
    val names = remember(id) { mutableStateMapOf<Int, String>().apply { putAll(m.speakerNames) } }
    var title by remember(id) { mutableStateOf(m.title) }
    val samples = remember(id) { Store.utterances(id).groupBy { it.speaker }.mapValues { (_, v) -> v.maxByOrNull { it.text.length }?.text ?: "" } }
    Panel {
        OutlinedTextField(title, { title = it }, label = { Text("회의 제목") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        Text("같은 사람이 여러 화자로 나뉘었으면 같은 이름을 넣으세요. 회의록에서 한 사람으로 합쳐집니다.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        speakers.forEach { s ->
            Column {
                OutlinedTextField(names[s] ?: "", { names[s] = it }, label = { Text("화자 ${s + 1} · ${fmtDuration(talk[s] ?: 0f)} 말함") },
                    placeholder = { Text("이름") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                Text("예: “${samples[s].orEmpty().take(60)}”", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp,
                    modifier = Modifier.padding(start = 4.dp, top = 2.dp))
            }
        }
        Button(onClick = {
            Store.update(id) { it.copy(title = title.ifBlank { it.title }, speakerNames = names.filterValues { v -> v.isNotBlank() }) }
            onSaved()
        }) { Text("저장하고 회의록에 반영") }
    }
}
