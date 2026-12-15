package se.rob.dappri

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.util.Size
import java.io.ByteArrayOutputStream

/**
 * Märker nya skärmbilder och sparade skärminspelningar och visar dem som korta besked
 * med en liten bild. Tryck öppnar filen, Dela delar den.
 */
class Shots(private val ctx: Context, private val handler: Handler) {
    private val seen = HashSet<Long>()
    private var lastShotAt = 0L
    private val started = System.currentTimeMillis() / 1000

    private val obs = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            // filen kan vara halvskriven: vänta en stund och kolla sedan
            handler.removeCallbacks(check); handler.postDelayed(check, 700)
        }
    }
    private val check = Runnable { try { scan() } catch (e: Throwable) { Hub.err("skärmbild", e) } }

    private fun allowed(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun start() {
        try {
            ctx.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, obs)
            ctx.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, obs)
        } catch (e: Throwable) { Hub.err("skärmbild", e) }
    }

    fun stop() { try { ctx.contentResolver.unregisterContentObserver(obs) } catch (e: Throwable) { } }

    /** Utan bildåtkomst: Samsungs skärmbildsverktyg syntes, visa ett enkelt besked. */
    fun fallback() {
        if (!Hub.cfg.shot || allowed(android.Manifest.permission.READ_MEDIA_IMAGES)) return
        if (SystemClock.uptimeMillis() - lastShotAt < 4000) return
        lastShotAt = SystemClock.uptimeMillis()
        Hub.toast("Skärmbild tagen", "Sparad i Galleriet", "shot")
    }

    private fun scan() {
        if (!Hub.cfg.shot) return
        if (allowed(android.Manifest.permission.READ_MEDIA_IMAGES)) newest(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false)
        if (allowed(android.Manifest.permission.READ_MEDIA_VIDEO)) newest(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
    }

    private fun newest(base: Uri, video: Boolean) {
        val cols = if (video) arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATE_ADDED, MediaStore.Video.Media.DURATION, MediaStore.MediaColumns.IS_PENDING)
        else arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.IS_PENDING)
        val since = maxOf(started, System.currentTimeMillis() / 1000 - 20)
        val q = Bundle().apply {
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DATE_ADDED} >= ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(since.toString()))
            putStringArray(android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.MediaColumns.DATE_ADDED))
            putInt(android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION, android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 3)
        }
        ctx.contentResolver.query(base, cols, q, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val path = (c.getString(1) ?: "").lowercase()
                if (c.getInt(cols.size - 1) == 1) { handler.postDelayed(check, 1000); continue } // inte färdig än
                if (id in seen) continue
                val isShot = !video && ("screenshot" in path || "skärmbild" in path)
                val isRec = video && ("screen record" in path || "screenrecord" in path || "skärminspel" in path)
                if (!isShot && !isRec) continue
                seen += id
                val uri = ContentUris.withAppendedId(base, id)
                val img = thumb(uri)
                if (isShot) {
                    lastShotAt = SystemClock.uptimeMillis()
                    Hub.toast("Skärmbild sparad", "Tryck för att visa", "shot", img, uri, "image/*", 4500)
                } else {
                    val ms = c.getLong(3)
                    val len = if (ms > 0) " · ${ms / 60000}:${"%02d".format(ms / 1000 % 60)}" else ""
                    Hub.toast("Skärminspelning sparad", "Tryck för att spela$len", "rec", img, uri, "video/*", 5000)
                }
                return
            }
        }
    }

    private fun thumb(uri: Uri): String = try {
        val b: Bitmap = ctx.contentResolver.loadThumbnail(uri, Size(160, 320), null)
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 80, out)
        "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } catch (e: Throwable) { "" }
}
