package se.rob.dappri

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Bankpaus: stänger av tillgänglighetstjänsten helt, så att bankappar inte ser den, och slår på den igen.
 * Att slå på kräver WRITE_SECURE_SETTINGS, som ges en gång via Shizuku.
 */
object Pause {
    private fun cn(c: Context) = ComponentName(c, DropService::class.java)
    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun list(c: Context): List<String> =
        (Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").split(':').filter { it.isNotBlank() }
    fun on(c: Context) = list(c).any { ComponentName.unflattenFromString(it) == cn(c) }

    /** Returnerar false om det inte gick. Andra appars tjänster i listan rörs aldrig. */
    fun set(c: Context, on: Boolean): Boolean {
        if (!allowed(c)) {
            if (on) return false
            val s = DropService.instance ?: return false
            s.disableSelf(); return true
        }
        return try {
            val rest = list(c).filter { ComponentName.unflattenFromString(it) != cn(c) }
            val next = if (on) rest + cn(c).flattenToString() else rest
            Settings.Secure.putString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next.joinToString(":"))
            if (on) Settings.Secure.putInt(c.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            else if (next.isEmpty()) Settings.Secure.putInt(c.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            true
        } catch (e: Throwable) { Hub.err("bankpaus", e); false }
    }
}

class BankTile : TileService() {
    override fun onStartListening() { show(Pause.on(this)) }

    private fun show(on: Boolean) {
        val t = qsTile ?: return
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "dappri"; t.subtitle = if (on) "På" else "Bankpaus"
        t.updateTile()
    }

    override fun onClick() {
        val want = !Pause.on(this)
        if (Pause.set(this, want)) { show(want); return }
        // saknar rätten att slå på: visa inställningarna i stället
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 21, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(i)
    }
}
