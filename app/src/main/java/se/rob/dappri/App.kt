package se.rob.dappri

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        try { org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("") } catch (e: Throwable) { }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val st = e.stackTrace.take(6).joinToString("\n") { "  ${it.className.substringAfterLast('.')}.${it.methodName}(${it.fileName}:${it.lineNumber})" }
                getSharedPreferences("dappri", MODE_PRIVATE).edit()
                    .putString("crash", "${e.javaClass.simpleName}: ${e.message}\n$st").commit()
            } catch (x: Throwable) { }
            prev?.uncaughtException(t, e)
        }
    }
}
