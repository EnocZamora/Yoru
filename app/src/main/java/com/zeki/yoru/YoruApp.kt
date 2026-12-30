package com.zeki.yoru

import android.app.Application
import com.zeki.yoru.core.CrashLog

class YoruApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
