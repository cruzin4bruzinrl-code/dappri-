package se.rob.dappri

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/** Shizuku: kör skal-kommandon med adb-rättigheter, utan dator. */
object Sz {
    fun running(): Boolean = try { Shizuku.pingBinder() } catch (e: Throwable) { false }
    fun granted(): Boolean = try {
        running() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }

    fun exec(cmd: String): String {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        p.waitFor()
        return (out + err).trim()
    }

    /** Rätten som bankpausen behöver för att kunna slå på dappri igen. */
    fun grant(pkg: String): String = exec("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS")
}
