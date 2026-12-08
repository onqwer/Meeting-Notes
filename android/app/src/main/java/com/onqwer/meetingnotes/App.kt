package com.onqwer.meetingnotes

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        Store.init(this)
        Models.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_RECORD, "녹음", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_WORK, "회의록 만들기·모델 받기", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "완료 알림", NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val CH_RECORD = "record"
        const val CH_WORK = "work"
        const val CH_DONE = "done"
    }
}
