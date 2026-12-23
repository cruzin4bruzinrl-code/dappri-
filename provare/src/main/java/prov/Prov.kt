package prov

import android.app.*
import android.content.*
import android.graphics.drawable.Icon
import android.os.SystemClock
import android.widget.RemoteViews

class Prov : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val nm = c.getSystemService(NotificationManager::class.java); val now = System.currentTimeMillis()
        val pi = PendingIntent.getBroadcast(c, 1, Intent(c, Prov::class.java).putExtra("s", "tryck"), PendingIntent.FLAG_IMMUTABLE)
        fun post(id: Int, ch: String, title: String, text: String, vararg acts: String, f: Notification.Builder.() -> Unit) {
            nm.createNotificationChannel(NotificationChannel(ch, ch, NotificationManager.IMPORTANCE_LOW))
            nm.notify(id, Notification.Builder(c, ch).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(text).setContentIntent(pi)
                .apply { acts.forEach { addAction(Notification.Action.Builder(null as Icon?, it, pi).build()) }; f() }.build())
        }
        fun view(base: Long, down: Boolean) = RemoteViews(c.packageName, R.layout.klocka).apply { setChronometer(R.id.c, base, null, true); setChronometerCountDown(R.id.c, down) }
        val rec = "CHANNEL_ID_RECORDING_SCREEN"
        when (i.getStringExtra("s")) {
            "tryck" -> android.util.Log.i("prov", "TRYCK ${c.packageName}")
            "skarmbild" -> post(5, "capture", "Skärmbild sparad", "Tryck för att visa") { }
            "spela" -> post(1332, rec, "Skärminspelning", "Tryck här för att stoppa inspelningen") { setOngoing(true) }
            "rubrik" -> post(0, rec, "Samling", "") { setOngoing(true).setGroup("g").setGroupSummary(true) }
            "byt" -> { nm.cancel(1332); Thread.sleep(150); post(1333, rec, "Skärminspelning", "Tryck här för att stoppa inspelningen") { setOngoing(true) } }
            "stopp" -> nm.cancelAll()
            "sparad" -> post(7, "capture", "Skärminspelning sparad", "Tryck för att visa") { }
            "timer" -> post(9, "timer", "Timer", "Pasta", "Pausa", "Avbryt") { setOngoing(true).setCategory(Notification.CATEGORY_STOPWATCH); extras.putInt("android.ongoingActivityNoti.style", 1); extras.putParcelable("android.ongoingActivityNoti.chronometerRemoteView", view(SystemClock.elapsedRealtime() + 90_000, true)) }
            "vanlig" -> post(9, "timer", "Timer", "Pasta", "Pausa", "Avbryt") { setOngoing(false).setCategory(Notification.CATEGORY_STOPWATCH).setWhen(now + 60_000).setUsesChronometer(true).setChronometerCountDown(true) }
            "paus" -> post(9, "timer", "Timer", "Pasta", "Fortsätt", "Avbryt") { setOngoing(false).setCategory(Notification.CATEGORY_STOPWATCH).setWhen(now + 60_000).setUsesChronometer(true).setChronometerCountDown(true) }
            "missat" -> post(12, "alarm", "Missat alarm", "07:00") { }
            "lasskarm" -> post(13, "x", "Bara låsskärm", "") { setOngoing(true); extras.putInt("android.ongoingActivityNoti.style", 2) }
        }
    }
}
