package com.onqwer.meetingnotes.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.onqwer.meetingnotes.Models
import com.onqwer.meetingnotes.WorkService

@Composable
fun ModelsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val installed by Models.installed.collectAsState()
    val work by WorkService.state.collectAsState()
    val err by WorkService.lastError.collectAsState()
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopBar("모델 관리", onBack = onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            work?.let { WorkCard(it) }
            err?.let { Text("최근 오류: $it", color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
            Models.ALL.forEach { p ->
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.title, fontWeight = FontWeight.SemiBold)
                            Text(p.desc, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                            Text("%.0f MB · %s".format(p.totalBytes / 1e6, if (p.id in installed) "받음" else "없음"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                        if (p.id in installed) TextButton(onClick = { Models.delete(p) }, enabled = work == null) { Text("지우기") }
                        else Button(onClick = { WorkService.enqueue(ctx, Job.Download(p)) }, enabled = work?.packId != p.id) { Text("받기") }
                    }
                }
            }
            Text("모든 모델은 무료 오픈소스이며, 받은 뒤에는 녹음이 폰 밖으로 나가지 않습니다.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
    }
}
