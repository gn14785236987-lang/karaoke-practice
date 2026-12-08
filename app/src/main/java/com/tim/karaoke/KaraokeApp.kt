package com.tim.karaoke

import android.app.Application
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 把未捕捉的例外寫到 files/crash.txt，方便下次用 adb 拉出來看 */
class KaraokeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val f = File(filesDir, "crash.txt")
                val ts = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())
                f.appendText("=== $ts [${t.name}]\n${android.util.Log.getStackTraceString(e)}\n")
            } catch (_: Throwable) { }
            prev?.uncaughtException(t, e)
        }
    }
}
