package com.onqwer.meetingnotes

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import androidx.annotation.RequiresPermission
import com.onqwer.meetingnotes.engine.Wav
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.FileOutputStream
import kotlin.math.sqrt

data class RecState(val meetingId: String, val seconds: Float, val level: Float, val paused: Boolean)

/**
 * 화면을 꺼도 계속 녹음하는 포그라운드 서비스. 16kHz 모노 16비트 WAV로 바로 저장하고,
 * 몇 초마다 WAV 머리말을 고쳐 써서 앱이 죽어도 그때까지의 녹음은 남는다.
 */
class RecorderService : Service() {
    @Volatile private var running = false
    @Volatile private var paused = false
    private var thread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getStringExtra(EXTRA_ID) ?: return START_NOT_STICKY
                startForeground(NOTI_ID, notification("녹음 중"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                start(id)
            }
            ACTION_PAUSE -> { paused = !paused; _state.value = _state.value?.copy(paused = paused) }
            ACTION_STOP -> { running = false }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, App.CH_RECORD)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("회의 녹음")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun start(id: String) {
        if (running) return
        running = true
        paused = false
        val file = Store.audio(id)
        thread = Thread({
            val sr = 16000
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            // VOICE_RECOGNITION: 자동 음량·소음 처리를 줄인 원음에 가까운 입력 (음성인식에 유리)
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr))
            val buf = ShortArray(sr / 10)
            val bytes = ByteArray(buf.size * 2)
            var written = 0L
            try {
                FileOutputStream(file).use { out ->
                    out.write(Wav.header(sr, 1, 0))
                    rec.startRecording()
                    var lastFix = System.currentTimeMillis()
                    while (running) {
                        val n = rec.read(buf, 0, buf.size)
                        if (n <= 0) continue
                        var sum = 0.0
                        for (i in 0 until n) {
                            val s = buf[i].toInt()
                            sum += s * s
                            bytes[2 * i] = (s and 0xff).toByte()
                            bytes[2 * i + 1] = (s shr 8 and 0xff).toByte()
                        }
                        val level = (sqrt(sum / n) / 32768.0).toFloat()
                        if (!paused) {
                            out.write(bytes, 0, n * 2)
                            written += n * 2
                        }
                        _state.value = RecState(id, written / 2f / sr, level, paused)
                        val now = System.currentTimeMillis()
                        if (now - lastFix > 5000) { out.flush(); Wav.fixHeader(file); lastFix = now }
                    }
                    rec.stop()
                }
            } catch (e: Exception) {
                Store.update(id) { it.copy(error = "녹음 오류: ${e.message}") }
            } finally {
                rec.release()
                Wav.fixHeader(file)
                Store.update(id) { it.copy(status = Status.RECORDED, durationSec = Store.audioSeconds(id)) }
                _state.value = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }, "recorder").apply { start() }
        Store.update(id) { it.copy(status = Status.RECORDING) }
    }

    companion object {
        private const val NOTI_ID = 1
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_STOP = "stop"
        const val EXTRA_ID = "id"
        private val _state = MutableStateFlow<RecState?>(null)
        val state: StateFlow<RecState?> = _state

        fun send(ctx: Context, action: String, id: String? = null) {
            val i = Intent(ctx, RecorderService::class.java).setAction(action).putExtra(EXTRA_ID, id)
            if (action == ACTION_START) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
