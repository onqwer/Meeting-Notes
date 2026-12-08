package com.onqwer.meetingnotes

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 진단 기록: 처리 단계마다 한 줄씩 파일에 남기고, 앱이 강제 종료되면 다음 실행 때
 * 안드로이드가 남긴 종료 사유(ApplicationExitInfo, 네이티브 충돌이면 tombstone의 읽을 수 있는 부분)를 붙인다.
 */
object Diag {
    private lateinit var file: File
    private lateinit var seenFile: File
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "diag.log")
        seenFile = File(ctx.filesDir, "diag.seen")
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { log("자바 예외로 종료 (${t.name}): ${e.stackTraceToString().take(3000)}") }
            prev?.uncaughtException(t, e)
        }
        log("앱 시작 · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.SUPPORTED_ABIS.joinToString()}")
        lastExit(ctx)?.let { log("직전 종료 사유: $it") }
    }

    @Synchronized
    fun log(msg: String) {
        if (!::file.isInitialized) return
        runCatching {
            file.appendText("${fmt.format(Date())} $msg\n")
            if (file.length() > 256 * 1024) file.writeText(file.readLines().takeLast(400).joinToString("\n") + "\n")
        }
    }

    fun text(): String = if (::file.isInitialized && file.exists()) file.readText() else ""

    /** 마지막으로 본 이후의 비정상 종료 1건을 사람이 읽을 수 있게. */
    private fun lastExit(ctx: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val am = ctx.getSystemService(ActivityManager::class.java)
        val info = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5).firstOrNull() ?: return null
        val seen = runCatching { seenFile.readText().toLong() }.getOrDefault(0L)
        if (info.timestamp <= seen) return null
        seenFile.writeText(info.timestamp.toString())
        val reason = when (info.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "네이티브 충돌"
            ApplicationExitInfo.REASON_CRASH -> "자바 예외"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "메모리 부족으로 시스템이 종료"
            ApplicationExitInfo.REASON_ANR -> "응답 없음(ANR)"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "자원 과다 사용"
            ApplicationExitInfo.REASON_SIGNALED -> "시그널 ${info.status}"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "사용자가 종료"
            ApplicationExitInfo.REASON_EXIT_SELF -> "앱이 스스로 종료"
            else -> "사유 코드 ${info.reason}"
        }
        if (info.reason == ApplicationExitInfo.REASON_USER_REQUESTED || info.reason == ApplicationExitInfo.REASON_EXIT_SELF) return null
        val sb = StringBuilder("$reason · ${info.description ?: ""} · pss ${info.pss / 1024}MB rss ${info.rss / 1024}MB · ${fmt.format(Date(info.timestamp))}")
        // 네이티브 충돌은 tombstone(protobuf), ANR은 텍스트. 둘 다 읽을 수 있는 문자열만 뽑는다.
        runCatching {
            info.traceInputStream?.use { s ->
                val bytes = s.readBytes()
                val strings = Regex("[\\x20-\\x7E]{6,}").findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value }
                    .filter { it.contains(".so") || it.contains("Abort") || it.contains("abort") || it.contains("signal") || it.contains("SIG") ||
                        it.contains("onnx") || it.contains("sherpa") || it.contains("Exception") || it.contains("at ") || it.contains("cause") }
                    .distinct().take(40).toList()
                if (strings.isNotEmpty()) sb.append("\n  ").append(strings.joinToString("\n  "))
            }
        }
        return sb.toString()
    }
}
