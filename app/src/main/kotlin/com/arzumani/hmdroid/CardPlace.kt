package com.arzumani.hmdroid

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.edit
import androidx.exifinterface.media.ExifInterface
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Where a card was photographed, as HMCards' `place` takes it. A scan never waits longer than two seconds for it. */
internal object CardPlace {
    val PERMISSIONS = arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
    private const val WAIT_MS = 2_000L
    private const val FRESH_NS = 120_000_000_000L

    fun text(lat: Double, lon: Double): String? =
        if (lat in -90.0..90.0 && lon in -180.0..180.0) String.format(Locale.ROOT, "%.5f,%.5f", lat, lon) else null

    /** The place in a photo's own data. The system's photo picker blanks it, which reads as 0,0: then there is none. */
    fun of(resolver: ContentResolver, photo: Uri): String? = runCatching {
        resolver.openInputStream(photo)?.use { stream -> ExifInterface(stream).latLong }
    }.getOrNull()?.let { inPhoto(it[0], it[1]) }

    fun inPhoto(lat: Double, lon: Double): String? = if (lat == 0.0 && lon == 0.0) null else text(lat, lon)

    fun allowed(context: Context) = PERMISSIONS.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun asked(context: Context) = context.getSharedPreferences("cards", Context.MODE_PRIVATE)
    /** Asked once, at the first scan. A refusal stands until the person changes it in the phone's settings. */
    fun mustAsk(context: Context) = !allowed(context) && !asked(context).getBoolean("placeAsked", false)
    fun markAsked(context: Context) = asked(context).edit { putBoolean("placeAsked", true) }

    // Made only by begin(), which checks the permission and catches one withdrawn meanwhile.
    @SuppressLint("MissingPermission")
    private class Search(manager: LocationManager, providers: List<String>) {
        val answer = CompletableFuture<Location?>(); private val signal = CancellationSignal()
        init {
            val open = AtomicInteger(providers.size)
            if (providers.isEmpty()) answer.complete(null)
            providers.forEach { provider ->
                // The first provider that knows wins; null only when every one has given up.
                manager.getCurrentLocation(provider, signal, Runnable::run) { fix -> if (open.decrementAndGet() == 0 || fix != null) answer.complete(fix) }
            }
        }
        fun stop() = signal.cancel()
    }
    private val search = AtomicReference<Search?>()

    private fun begin(context: Context): Search? = if (!allowed(context)) null else runCatching {
        val manager = context.getSystemService(LocationManager::class.java)
        Search(manager, listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { manager.isProviderEnabled(it) })
    }.getOrNull()

    /** Called when the camera opens, so the phone has the time the photo takes to find itself. */
    fun look(context: Context) { search.getAndSet(begin(context))?.stop() }
    /** The camera gave no photo. */
    fun stop() { search.getAndSet(null)?.stop() }

    /** Where the phone is now; null without permission, without a fix in time, or with location off. Not for the UI thread. */
    @SuppressLint("MissingPermission") // Checked first; one withdrawn meanwhile is caught below.
    fun here(context: Context): String? {
        val begun = search.getAndSet(null)
        if (!allowed(context)) { begun?.stop(); return null }
        fun recent(fix: Location?) = fix?.takeIf { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < FRESH_NS }
        fun Search.wait(): Location? = try { recent(answer.get(WAIT_MS, TimeUnit.MILLISECONDS)) } catch (_: TimeoutException) { null } finally { stop() }
        return runCatching {
            val manager = context.getSystemService(LocationManager::class.java)
            val known = manager.getProviders(true).mapNotNull { recent(manager.getLastKnownLocation(it)) }.maxByOrNull { it.elapsedRealtimeNanos }
            // A search that already ended without a place, or was lost with the process, is begun again.
            val fix = if (known != null) known.also { begun?.stop() }
                else if (begun != null && !(begun.answer.isDone && recent(begun.answer.get()) == null)) begun.wait()
                else begin(context)?.wait()
            fix?.let { text(it.latitude, it.longitude) }
        }.getOrNull()
    }
}
