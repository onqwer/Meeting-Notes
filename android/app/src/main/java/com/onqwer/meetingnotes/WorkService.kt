package com.onqwer.meetingnotes

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed class Job {
    data class Download(val pack: ModelPack) : Job()
    data class Process(val meetingId: String, val engine: Engine, val diarize: Boolean) : Job()
    data class Import(val uri: Uri, val name: String) : Job()
}

data class WorkState(val title: String, val detail: String, val progress: Float, val meetingId: String? = null, val packId: String? = null)

/**
 * 모델 받기·녹음 가져오기·회의록 만들기를 차례로 처리하는 포그라운드 서비스.
 * 화면을 꺼도 계속되도록 CPU 깨어 있음(wake lock)을 잡는다.
 */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var wake: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "meetingnotes:work")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTI_ID, notification("준비 중", "", 0f), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (looping.compareAndSet(false, true)) scope.launch { loop() }
        return START_NOT_STICKY
    }

    private fun loop() {
        wake.acquire(6 * 60 * 60 * 1000L)
        try {
            while (true) {
                val job = queue.tryReceive().getOrNull() ?: break
                cancelRequested = false
                runCatching { run(job) }.onFailure { e -> onFailed(job, e) }
            }
        } finally {
            _state.value = null
            if (wake.isHeld) wake.release()
            looping.set(false)
            // 끝나는 사이에 새 작업이 들어왔으면 이어서 처리
            if (!queue.isEmpty && looping.compareAndSet(false, true)) scope.launch { loop() }
            else { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
        }
    }

    private fun publish(s: WorkState) {
        _state.value = s
        getSystemService(NotificationManager::class.java).notify(NOTI_ID, notification(s.title, s.detail, s.progress))
    }

    private fun run(job: Job) {
        when (job) {
            is Job.Download -> {
                publish(WorkState("${job.pack.title} 받는 중", "", 0f, packId = job.pack.id))
                Models.download(job.pack, { cancelRequested }) { done, total ->
                    publish(WorkState("${job.pack.title} 받는 중", "%.0f / %.0f MB".format(done / 1e6, total / 1e6), done.toFloat() / total, packId = job.pack.id))
                }
            }
            is Job.Import -> {
                val m = Store.create(source = "가져옴", title = job.name.substringBeforeLast('.'))
                Store.update(m.id) { it.copy(status = Status.PROCESSING) }
                publish(WorkState("녹음 파일 가져오는 중", job.name, 0f, meetingId = m.id))
                try {
                    AudioImport.toWav16k(this, job.uri, Store.audio(m.id), { cancelRequested }) { p ->
                        publish(WorkState("녹음 파일 가져오는 중", job.name, p, meetingId = m.id))
                    }
                    Store.update(m.id) { it.copy(status = Status.RECORDED, durationSec = Store.audioSeconds(m.id)) }
                } catch (e: Throwable) {
                    Store.update(m.id) { it.copy(status = Status.FAILED, error = "가져오기 실패: ${e.message}") }
                    throw e
                }
            }
            is Job.Process -> {
                Store.update(job.meetingId) { it.copy(status = Status.PROCESSING, error = "") }
                val title = Store.get(job.meetingId)?.title ?: ""
                Pipeline.process(job.meetingId, job.engine, job.diarize, { cancelRequested }) { detail, p ->
                    publish(WorkState("회의록 만드는 중 · $title", detail, p, meetingId = job.meetingId))
                }
                Store.update(job.meetingId) { it.copy(status = Status.DONE) }
                notifyDone("회의록 완료", title)
            }
        }
    }

    private fun onFailed(job: Job, e: Throwable) {
        val msg = e.message ?: e.javaClass.simpleName
        if (job is Job.Process) Store.update(job.meetingId) { it.copy(status = if (msg == "취소됨") Status.RECORDED else Status.FAILED, error = if (msg == "취소됨") "" else msg) }
        if (msg != "취소됨") notifyDone("작업 실패", msg)
        lastError.value = msg
    }

    private fun notifyDone(title: String, text: String) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        getSystemService(NotificationManager::class.java).notify(
            (System.currentTimeMillis() % 100000).toInt() + 10,
            Notification.Builder(this, App.CH_DONE).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    private fun notification(title: String, text: String, p: Float): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, App.CH_WORK)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(text)
            .setProgress(1000, (p * 1000).toInt(), p <= 0f)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTI_ID = 2
        private val queue = Channel<Job>(Channel.UNLIMITED)
        private val looping = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile private var cancelRequested = false
        private val _state = MutableStateFlow<WorkState?>(null)
        val state: StateFlow<WorkState?> = _state
        val lastError = MutableStateFlow<String?>(null)

        fun enqueue(ctx: Context, job: Job) {
            if (job is Job.Process) Store.update(job.meetingId) { it.copy(status = Status.QUEUED, error = "") }
            queue.trySend(job)
            ctx.startForegroundService(Intent(ctx, WorkService::class.java))
        }

        fun cancelCurrent() { cancelRequested = true }
    }
}
