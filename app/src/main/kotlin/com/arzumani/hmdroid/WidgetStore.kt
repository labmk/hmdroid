package com.arzumani.hmdroid

import android.content.Context
import android.graphics.Bitmap
import androidx.work.*
import com.arzumani.hmdroid.sdk.*
import kotlinx.serialization.json.*
import java.time.*
import java.util.concurrent.TimeUnit

/** A photo or news widget's own source: a card of the feed, or an album HMC offers as wallpaper. */
internal data class WidgetSource(val app: String, val id: String, val title: String, val album: Boolean) {
    val key get() = (if (album) "album" else "card") + "|$app|$id|$title"
    companion object {
        fun from(value: String?): WidgetSource? = value?.split('|', limit = 4)?.takeIf { it.size == 4 }?.let { (kind, app, id, title) -> WidgetSource(app, id, title, kind == "album") }
    }
}

/** The last reading of the feed for the signed-in account, and what each widget was set to show. Never backed up. */
@android.annotation.SuppressLint("ApplySharedPref", "UseKtx") // A worker or the next activity reads the choice at once.
internal class WidgetStore(private val context: Context) {
    private val settings = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)
    private val folder = context.noBackupFilesDir.resolve("widgets")
    class Reading(val owner: String, val feed: WidgetFeed, val readAt: Instant)

    fun reading(): Reading? = runCatching {
        val saved = Json.parseToJsonElement(folder.resolve("feed.json").readText()).jsonObject
        Reading(saved.word("owner")!!, WidgetFeed(saved["feed"]!!.jsonObject), Instant.parse(saved.word("readAt")!!))
    }.getOrNull()
    fun keep(owner: String, feed: WidgetFeed, readAt: Instant) = write("feed.json", buildJsonObject {
        put("owner", owner); put("readAt", readAt.toString()); put("feed", feed.document)
    }.toString().toByteArray())
    private fun write(name: String, bytes: ByteArray) {
        folder.mkdirs(); val part = java.io.File.createTempFile("part", null, folder); part.writeBytes(bytes)
        check(part.renameTo(folder.resolve(name))) { "Widget storage unavailable" }
    }
    fun picture(widget: Int): Bitmap? = folder.resolve("photo-$widget").takeIf { it.isFile }?.let { runCatching { decodeNativePicture(it.readBytes(), 720) }.getOrNull() }
    fun keepPicture(widget: Int, bytes: ByteArray?) { if (bytes == null) folder.resolve("photo-$widget").delete() else write("photo-$widget", bytes) }
    fun source(widget: Int): WidgetSource? = WidgetSource.from(settings.getString("source-$widget", null))
    fun choose(widget: Int, source: WidgetSource) { settings.edit().putString("source-$widget", source.key).commit(); keepPicture(widget, null) }
    fun forget(widget: Int) { settings.edit().remove("source-$widget").commit(); keepPicture(widget, null) }
    var wallpaper: WidgetSource?
        get() = WidgetSource.from(settings.getString("wallpaper", null))
        set(value) { settings.edit().putString("wallpaper", value?.key).commit() }
    /** Another account must not see what the last one read or chose. */
    fun adopt(owner: String) { if (settings.getString("owner", null) != owner) { clear(); settings.edit().putString("owner", owner).commit() } }
    /** Signed out by the server: nothing private stays on the home screen, the choices wait for the same person. */
    fun lock() { folder.deleteRecursively() }
    fun clear() { lock(); settings.edit().clear().commit() }
}

/** Reads the feed when a card on screen has run out, and only draws again when a time on it has passed. */
class WidgetWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try {
        val next = (applicationContext as HmcApplication).session.refreshWidgetsBlocking { isStopped }
        HmcWidgets.draw(applicationContext)
        if (next != null) schedule(applicationContext, next)
        Result.success()
    } catch (stopped: kotlinx.coroutines.CancellationException) { throw stopped }
    catch (_: Exception) { HmcWidgets.draw(applicationContext); schedule(applicationContext, Duration.ofMinutes(15)); Result.success() }

    companion object {
        /** Without a wait: a widget was placed or changed. */
        fun schedule(context: Context, wait: Duration = Duration.ZERO) {
            WorkManager.getInstance(context).enqueueUniqueWork("widgets", if (wait.isZero) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<WidgetWorker>().setInitialDelay(wait.toMillis(), TimeUnit.MILLISECONDS).build())
        }
    }
}

/** Once a day another picture from the chosen source. */
class WallpaperWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    override fun doWork(): Result = try {
        (applicationContext as HmcApplication).session.rotateWallpaperBlocking { isStopped }; Result.success()
    } catch (_: Exception) { if (runAttemptCount < 5) Result.retry() else Result.success() }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        fun schedule(context: Context) {
            // The first run of a daily job is due at once, so choosing a source changes the wallpaper now.
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("wallpaper", ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                PeriodicWorkRequestBuilder<WallpaperWorker>(24, TimeUnit.HOURS).setConstraints(online).build())
        }
        fun cancel(context: Context) { WorkManager.getInstance(context).cancelUniqueWork("wallpaper") }
    }
}
