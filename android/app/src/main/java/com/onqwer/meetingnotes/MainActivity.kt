package com.onqwer.meetingnotes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.onqwer.meetingnotes.ui.AppTheme
import com.onqwer.meetingnotes.ui.HomeScreen
import com.onqwer.meetingnotes.ui.MeetingScreen
import com.onqwer.meetingnotes.ui.ModelsScreen
import com.onqwer.meetingnotes.ui.RecordScreen

sealed class Screen {
    data object Home : Screen()
    data object Models : Screen()
    data class Record(val id: String) : Screen()
    data class Meeting(val id: String) : Screen()
}

class MainActivity : ComponentActivity() {
    private var pendingShare by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleShare(intent)
        setContent { AppTheme { Root() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        @Suppress("DEPRECATION")
        val uri = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)
        pendingShare = uri
    }

    fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "가져온 녹음"

    fun importAudio(uri: Uri) {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        WorkService.enqueue(this, Job.Import(uri, displayName(uri)))
    }

    @Composable
    private fun Root() {
        var screen by remember { mutableStateOf<Screen>(Screen.Home) }
        // 녹음 중에 앱을 다시 열면 녹음 화면으로
        val rec = RecorderService.state.value
        LaunchedEffect(Unit) { if (rec != null) screen = Screen.Record(rec.meetingId) }
        LaunchedEffect(pendingShare) { pendingShare?.let { importAudio(it); pendingShare = null; screen = Screen.Home } }

        val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
            if (res[Manifest.permission.RECORD_AUDIO] == true) startRecording { screen = Screen.Record(it) }
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importAudio(it) } }

        BackHandler(enabled = screen !is Screen.Home && screen !is Screen.Record) { screen = Screen.Home }

        when (val s = screen) {
            Screen.Home -> HomeScreen(
                onRecord = {
                    val need = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
                    if (need.isEmpty()) startRecording { screen = Screen.Record(it) } else perms.launch(need.toTypedArray())
                },
                onImport = { picker.launch(arrayOf("audio/*")) },
                onOpen = { screen = Screen.Meeting(it) },
                onModels = { screen = Screen.Models },
            )
            Screen.Models -> ModelsScreen(onBack = { screen = Screen.Home })
            is Screen.Record -> RecordScreen(s.id, onDone = { screen = Screen.Meeting(s.id) })
            is Screen.Meeting -> MeetingScreen(s.id, onBack = { screen = Screen.Home })
        }
    }

    private fun startRecording(go: (String) -> Unit) {
        val m = Store.create()
        RecorderService.send(this, RecorderService.ACTION_START, m.id)
        go(m.id)
    }
}
