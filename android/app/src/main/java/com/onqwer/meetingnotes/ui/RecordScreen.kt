package com.onqwer.meetingnotes.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.onqwer.meetingnotes.RecorderService
import com.onqwer.meetingnotes.Store
import kotlin.math.log10

@Composable
fun RecordScreen(id: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val st by RecorderService.state.collectAsState()
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(st) {
        if (st != null) seen = true
        else if (seen) onDone() // 녹음이 끝나면 회의 화면으로
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(6000)
        if (!seen && RecorderService.state.value == null) onDone() // 마이크를 못 열었으면 회의 화면에서 오류를 보여 준다
    }
    val title = Store.get(id)?.title ?: ""

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopBar(title)
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(if (st?.paused == true) "일시정지" else if (st == null) "녹음 준비 중" else "녹음 중",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(fmtDuration(st?.seconds ?: 0f), fontSize = 64.sp, fontWeight = FontWeight.Light)
            // 입력 크기 막대 (dB 눈금)
            val lv = st?.level ?: 0f
            val db = if (lv > 0f) (20 * log10(lv)).coerceIn(-60f, 0f) else -60f
            Box(Modifier.padding(vertical = 24.dp).width(280.dp).height(8.dp).clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)) {
                Box(Modifier.fillMaxHeight().fillMaxWidth((db + 60f) / 60f).background(MaterialTheme.colorScheme.primary))
            }
            Text("화면을 꺼도 계속 녹음됩니다. 폰을 참석자들 가운데에 두세요.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            Row(Modifier.padding(top = 32.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedButton(onClick = { RecorderService.send(ctx, RecorderService.ACTION_PAUSE) }, enabled = st != null,
                    modifier = Modifier.height(56.dp).width(140.dp)) { Text(if (st?.paused == true) "이어서" else "일시정지") }
                Button(onClick = { RecorderService.send(ctx, RecorderService.ACTION_STOP) }, enabled = st != null,
                    modifier = Modifier.height(56.dp).width(140.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("녹음 끝") }
            }
        }
    }
}
