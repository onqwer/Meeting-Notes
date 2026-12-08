package com.onqwer.meetingnotes.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.onqwer.meetingnotes.Job
import com.onqwer.meetingnotes.Meeting
import com.onqwer.meetingnotes.Models
import com.onqwer.meetingnotes.Status
import com.onqwer.meetingnotes.Store
import com.onqwer.meetingnotes.WorkService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(onRecord: () -> Unit, onImport: () -> Unit, onOpen: (String) -> Unit, onModels: () -> Unit) {
    val ctx = LocalContext.current
    val meetings by Store.meetings.collectAsState()
    val installed by Models.installed.collectAsState()
    val work by WorkService.state.collectAsState()
    val ready = Models.NANO.id in installed || Models.ZIPFORMER.id in installed

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopBar("회의록") {
            IconButton(onClick = onModels) { Icon(Icons.Default.Tune, "모델 관리") }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!ready || Models.DIARIZATION.id !in installed) item {
                Panel {
                    Text("처음 한 번 모델 받기", fontWeight = FontWeight.SemiBold)
                    Text(
                        "음성인식(Cohere Transcribe 2 Nano)과 화자분리 모델을 폰에 받습니다. 약 760MB, 와이파이에서 받으세요. " +
                            "받은 뒤에는 인터넷 없이 폰 안에서만 처리합니다.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp,
                    )
                    Button(onClick = {
                        if (Models.NANO.id !in installed) WorkService.enqueue(ctx, Job.Download(Models.NANO))
                        if (Models.DIARIZATION.id !in installed) WorkService.enqueue(ctx, Job.Download(Models.DIARIZATION))
                    }, enabled = work == null) { Text("받기") }
                }
            }
            work?.let { w -> item { WorkCard(w) } }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = onRecord, modifier = Modifier.weight(1f).height(64.dp), shape = RoundedCornerShape(14.dp),
                    ) { Icon(Icons.Default.Mic, null); Spacer(Modifier.size(8.dp)); Text("새 회의 녹음", fontSize = 17.sp) }
                    OutlinedButton(
                        onClick = onImport, modifier = Modifier.weight(1f).height(64.dp), shape = RoundedCornerShape(14.dp),
                    ) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.size(8.dp)); Text("녹음 파일 가져오기", fontSize = 15.sp) }
                }
            }
            if (meetings.isEmpty()) item {
                Text("아직 회의가 없습니다. 녹음하거나, 삼성 녹음 앱 등의 파일을 가져오세요 (녹음 앱에서 '공유 → 회의록 폴드'도 됩니다).",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
            } else item {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surface,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
                    Column {
                        meetings.forEachIndexed { i, m ->
                            if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                            MeetingRow(m) { onOpen(m.id) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MeetingRow(m: Meeting, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(m.title, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(
                SimpleDateFormat("yyyy.M.d (E) HH:mm", Locale.KOREAN).format(Date(m.createdAt)) + " · " + fmtDuration(m.durationSec) + " · " + m.source,
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp,
            )
        }
        StatusChip(m.status)
    }
}

@Composable
fun StatusChip(s: Status) {
    val (bg, fg) = when (s) {
        Status.DONE -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        Status.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f) to MaterialTheme.colorScheme.error
        Status.RECORDING, Status.PROCESSING, Status.QUEUED -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(color = bg, shape = RoundedCornerShape(50)) {
        Text(s.label, color = fg, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}
