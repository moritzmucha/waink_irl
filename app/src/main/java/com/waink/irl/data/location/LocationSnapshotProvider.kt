package com.waink.irl.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Pure-Kotlin snapshot of a geographic fix suitable for embedding into EXIF GPS tags.
 */
data class GeoTag(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double? = null,
    val accuracyMeters: Float = Float.MAX_VALUE,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun isValid(): Boolean =
        latitude.isFinite() &&
            longitude.isFinite() &&
            latitude in -90.0..90.0 &&
            longitude in -180.0..180.0 &&
            !(latitude == 0.0 && longitude == 0.0)
}

/**
 * Lightweight, zero-Play-Services location helper backed by Android's [LocationManager].
 *
 * Designed strictly for opt-in photo geotagging:
 * - Never requests or accesses location unless runtime permission is granted.
 * - Keeps a fresh cached fix while the Scanner is active so shutter captures incur 0 ms latency.
 * - Immediately releases listeners when the Scanner pauses or geotagging is disabled.
 */
class LocationSnapshotProvider {

    @Volatile
    private var latestLocation: Location? = null
    private var activeManager: LocationManager? = null
    private var activeCancellation: CancellationSignal? = null

    private val listener = LocationListener { location ->
        updateIfBetter(location)
    }

    @SuppressLint("MissingPermission")
    fun startTracking(context: Context) {
        if (!hasLocationPermission(context)) {
            latestLocation = null
            return
        }
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        stopTracking()
        activeManager = manager

        val locationEnabled = isSystemLocationEnabled(manager)
        if (!locationEnabled) {
            latestLocation = null
        } else {
            // Seed immediately with best recent last-known fix
            readBestLastKnown(manager)?.let(::updateIfBetter)
        }

        // Register on all hardware-supported providers (wrapped in runCatching) so toggling
        // Quick Settings Location back ON while the scanner is open starts delivering fixes right away.
        for (provider in supportedProviders(manager)) {
            runCatching {
                manager.requestLocationUpdates(
                    provider,
                    MIN_UPDATE_INTERVAL_MS,
                    MIN_UPDATE_DISTANCE_M,
                    listener,
                    Looper.getMainLooper()
                )
            }
        }

        // Request a single fresh fix on API 30+ if system location is enabled and cached fix is stale
        val nowMs = System.currentTimeMillis()
        val existing = latestLocation
        val isStale = existing == null || (nowMs - existing.time) > FRESH_FIX_WINDOW_MS
        if (locationEnabled && isStale && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val preferred = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    runCatching { manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false) ->
                    LocationManager.FUSED_PROVIDER
                runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false) ->
                    LocationManager.GPS_PROVIDER
                runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ->
                    LocationManager.NETWORK_PROVIDER
                else -> null
            }
            if (preferred != null) {
                val signal = CancellationSignal()
                activeCancellation = signal
                runCatching {
                    manager.getCurrentLocation(
                        preferred,
                        signal,
                        ContextCompat.getMainExecutor(context)
                    ) { loc ->
                        if (loc != null && isSystemLocationEnabled(manager)) updateIfBetter(loc)
                    }
                }
            }
        }
    }

    fun stopTracking() {
        runCatching { activeCancellation?.cancel() }
        activeCancellation = null
        runCatching { activeManager?.removeUpdates(listener) }
        activeManager = null
    }

    /**
     * Returns the freshest recent [Location] (within [MAX_FIX_AGE_MS]) without blocking,
     * or `null` if permission is missing, system Location is disabled, or no recent fix exists.
     */
    @SuppressLint("MissingPermission")
    fun currentLocation(context: Context): Location? {
        if (!hasLocationPermission(context)) {
            latestLocation = null
            return null
        }
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        if (!isSystemLocationEnabled(manager)) {
            latestLocation = null
            return null
        }
        val nowMs = System.currentTimeMillis()
        val cached = latestLocation?.takeIf { isRecent(it.time, nowMs) }
        if (cached != null) return cached

        val fresh = readBestLastKnown(manager)?.takeIf { isRecent(it.time, nowMs) }
        if (fresh != null) updateIfBetter(fresh)
        return fresh
    }

    fun currentGeoTag(context: Context): GeoTag? = currentLocation(context)?.toGeoTag()

    private fun updateIfBetter(candidate: Location) {
        val candidateTag = candidate.toGeoTag() ?: return
        val existing = latestLocation
        val existingTag = existing?.toGeoTag()
        if (selectBetterFix(existingTag, candidateTag) === candidateTag) {
            latestLocation = candidate
        }
    }

    @SuppressLint("MissingPermission")
    private fun readBestLastKnown(manager: LocationManager): Location? {
        val nowMs = System.currentTimeMillis()
        var bestLoc: Location? = null
        var bestTag: GeoTag? = null
        val providers = buildList {
            addAll(candidateProviders(manager))
            add(LocationManager.PASSIVE_PROVIDER)
        }.distinct()
        for (provider in providers) {
            val loc = runCatching { manager.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (!isRecent(loc.time, nowMs)) continue
            val tag = loc.toGeoTag() ?: continue
            if (selectBetterFix(bestTag, tag) === tag) {
                bestLoc = loc
                bestTag = tag
            }
        }
        return bestLoc
    }

    private fun supportedProviders(manager: LocationManager): List<String> {
        val all = runCatching { manager.allProviders }.getOrDefault(emptyList()).toSet()
        return buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocationManager.FUSED_PROVIDER in all) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (LocationManager.GPS_PROVIDER in all) add(LocationManager.GPS_PROVIDER)
            if (LocationManager.NETWORK_PROVIDER in all) add(LocationManager.NETWORK_PROVIDER)
        }
    }

    private fun candidateProviders(manager: LocationManager): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (runCatching { manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)) {
                add(LocationManager.FUSED_PROVIDER)
            }
        }
        if (runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
            add(LocationManager.GPS_PROVIDER)
        }
        if (runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
            add(LocationManager.NETWORK_PROVIDER)
        }
    }

    companion object {
        internal const val MAX_FIX_AGE_MS = 10L * 60L * 1000L // 10 minutes
        internal const val FRESH_FIX_WINDOW_MS = 60L * 1000L // 60 seconds
        private const val MIN_UPDATE_INTERVAL_MS = 15_000L
        private const val MIN_UPDATE_DISTANCE_M = 10f

        fun hasLocationPermission(context: Context): Boolean {
            val fine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            return fine || coarse
        }

        fun isSystemLocationEnabled(context: Context): Boolean {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
            return isSystemLocationEnabled(manager)
        }

        internal fun isSystemLocationEnabled(manager: LocationManager): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { manager.isLocationEnabled }.getOrDefault(false)
            } else {
                runCatching {
                    manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                        manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                }.getOrDefault(false)
            }
        }

        internal fun isRecent(fixTimeMs: Long, nowMs: Long): Boolean =
            fixTimeMs > 0L && (nowMs - fixTimeMs) <= MAX_FIX_AGE_MS

        /**
         * Chooses between two candidate fixes:
         * - Significantly newer fix (> 60 s newer) wins.
         * - Within a 60 s window, higher accuracy (lower error radius) wins.
         */
        internal fun selectBetterFix(current: GeoTag?, candidate: GeoTag?): GeoTag? {
            if (candidate == null || !candidate.isValid()) return current
            if (current == null || !current.isValid()) return candidate

            val timeDelta = candidate.timestampMs - current.timestampMs
            return when {
                timeDelta > FRESH_FIX_WINDOW_MS -> candidate
                timeDelta < -FRESH_FIX_WINDOW_MS -> current
                candidate.accuracyMeters < current.accuracyMeters -> candidate
                candidate.accuracyMeters == current.accuracyMeters && timeDelta > 0L -> candidate
                else -> current
            }
        }

        private fun Location.toGeoTag(): GeoTag? {
            val tag = GeoTag(
                latitude = latitude,
                longitude = longitude,
                altitudeMeters = if (hasAltitude()) altitude else null,
                accuracyMeters = if (hasAccuracy()) accuracy else Float.MAX_VALUE,
                timestampMs = time
            )
            return tag.takeIf { it.isValid() }
        }
    }
}
