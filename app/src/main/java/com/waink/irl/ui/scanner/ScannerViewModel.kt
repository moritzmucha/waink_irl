package com.waink.irl.ui.scanner

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.waink.irl.WainkApplication
import com.waink.irl.data.local.SightingRepository
import com.waink.irl.data.location.GeoTag
import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.data.preferences.CameraFlashMode
import com.waink.irl.data.preferences.CaptureMode
import com.waink.irl.data.preferences.SettingsRepository
import com.waink.irl.data.recognition.CapturedFrame
import com.waink.irl.data.recognition.FrameQualityScorer
import com.waink.irl.data.recognition.ImageCaptureExifMetadata
import com.waink.irl.data.recognition.ImagePreprocessor
import com.waink.irl.data.recognition.LiveVehicleTracker
import com.waink.irl.data.recognition.LocalVehicleDetector
import com.waink.irl.data.recognition.LocalVehicleEmbedder
import com.waink.irl.data.recognition.RecognitionOutcome
import com.waink.irl.data.recognition.TapSelectResult
import com.waink.irl.data.recognition.VehicleRecognitionCoordinator
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.ui.components.computeImageProjection
import com.waink.irl.ui.components.rotateNormalizedBox
import com.waink.irl.ui.components.rotateNormalizedPoint
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed interface ScannerPhase {
    data object CameraReady : ScannerPhase

    data class Analyzing(
        val photoPath: String?
    ) : ScannerPhase

    data class ResultReady(
        val photoPath: String,
        val capturedAtEpochMs: Long,
        val recognition: VehicleRecognitionResult,
        val loggedSightingId: Long?,
        val binnedSightingId: Long? = null,
        val isRevaluating: Boolean = false
    ) : ScannerPhase

    data class Error(
        val photoPath: String?,
        val message: String
    ) : ScannerPhase
}

/**
 * Live HUD overlay state rendered on top of the camera preview in [CaptureMode.LIVE].
 */
data class LiveTrackingUiState(
    val previewVersion: Long = 0L,
    val trackId: Long? = null,
    val previewBox: NormalizedBoundingBox? = null,
    val previewFrameAspectRatio: Float? = null,
    val isAcquiring: Boolean = false,
    val isScanningPass1: Boolean = false,
    val isRefiningPass2: Boolean = false,
    val recognition: VehicleRecognitionResult? = null,
    val loggedSightingId: Long? = null
) {
    val hasOverlay: Boolean
        get() = previewBox != null && (isAcquiring || isScanningPass1 || recognition != null)
}

class ScannerViewModel(
    application: Application,
    private val settingsRepository: SettingsRepository,
    private val sightingRepository: SightingRepository,
    private val localDetector: LocalVehicleDetector,
    private val localEmbedder: LocalVehicleEmbedder,
    private val coordinator: VehicleRecognitionCoordinator
) : AndroidViewModel(application) {

    val settings: StateFlow<AppSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings()
    )

    val sightingCount: StateFlow<Int> = sightingRepository.sightingCountFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = 0
    )

    private val _phase = MutableStateFlow<ScannerPhase>(ScannerPhase.CameraReady)
    val phase: StateFlow<ScannerPhase> = _phase.asStateFlow()

    private val _liveTracking = MutableStateFlow(LiveTrackingUiState())
    val liveTracking: StateFlow<LiveTrackingUiState> = _liveTracking.asStateFlow()

    private var activeScanJob: Job? = null
    private var pendingUnloggedPhotoPath: String? = null

    // Live tracking state (shared safely between CameraX analysis thread and viewModelScope)
    private val liveStateLock = Any()
    private val liveTracker = LiveVehicleTracker()
    private var activeLiveSession: LiveTrackSession? = null
    private var livePass1Job: Job? = null
    private var livePass2Job: Job? = null
    private var livePhotoUpgradeJob: Job? = null
    private var lastProcessedFrameMs: Long = 0L
    private var isFreezingLiveTrack: Boolean = false
    private var liveSessionGeneration: Long = 0L
    private var lastPreviewFrameAspectRatio: Float? = null
    private var lastRotationToPreviewDegrees: Int = 0

    private data class PendingBitmapSave(
        val bitmap: Bitmap,
        val score: Float,
        val exifMetadata: ImageCaptureExifMetadata
    )

    private data class LiveTrackSession(
        val trackId: Long,
        val startedAtEpochMs: Long = System.currentTimeMillis(),
        var anchorEmbedding: FloatArray? = null,
        var bestBitmap: Bitmap? = null,
        var bestExifMetadata: ImageCaptureExifMetadata? = null,
        var bestScore: Float = -1f,
        var bestNormalizedBox: NormalizedBoundingBox? = null,
        var savedPhotoPath: String? = null,
        var savedPhotoScore: Float = -1f,
        var loggedSightingId: Long? = null,
        val angleCrops: MutableList<CapturedFrame> = mutableListOf(),
        var pass1InFlight: Boolean = false,
        var pass1Completed: Boolean = false,
        var pass2InFlight: Boolean = false,
        var pass2Triggered: Boolean = false,
        var freezeToDetailOnPass1: Boolean = false,
        var recognition: VehicleRecognitionResult? = null
    )

    init {
        // Warm on-device TFLite detector, embedder & DNS/TLS/HTTP2 pool as soon as the scanner starts
        viewModelScope.launch { localDetector.warmUp() }
        viewModelScope.launch { localEmbedder.warmUp() }
        viewModelScope.launch {
            val currentSettings = settingsRepository.settingsFlow.first()
            coordinator.warmUpIfNeeded(currentSettings)
        }
    }

    /**
     * Processes a single live camera frame from CameraX `ImageAnalysis` on the background
     * analysis executor. Takes ownership of [uprightBitmap] and guarantees recycling.
     */
    fun processLiveAnalysisFrame(
        uprightBitmap: Bitmap,
        previewFrameAspectRatio: Float,
        rotationToPreviewDegrees: Int,
        previewVersion: Long,
        isCurrent: () -> Boolean,
        nowMs: Long = System.currentTimeMillis(),
        exifMetadata: ImageCaptureExifMetadata = ImageCaptureExifMetadata(capturedAtEpochMs = nowMs)
    ) {
        var ownershipTransferred = false
        try {
            val currentSettings = settings.value
            if (_phase.value !is ScannerPhase.CameraReady || currentSettings.captureMode != CaptureMode.LIVE) {
                return
            }
            if (nowMs - lastProcessedFrameMs < LIVE_ANALYSIS_INTERVAL_MS) {
                return
            }
            lastProcessedFrameMs = nowMs

            val detections = localDetector.detectAllVehicles(uprightBitmap)

            val capturedGeneration: Long
            val step: com.waink.irl.data.recognition.TrackerStepResult
            var anchorToVerify: FloatArray? = null
            var verifyThreshold = LocalVehicleEmbedder.POST_OCCLUSION_SIMILARITY_THRESHOLD
            var shouldComputeAnchor = false

            synchronized(liveStateLock) {
                if (!isCurrent() || _phase.value !is ScannerPhase.CameraReady || isFreezingLiveTrack) {
                    return
                }
                lastPreviewFrameAspectRatio = previewFrameAspectRatio
                lastRotationToPreviewDegrees = rotationToPreviewDegrees
                capturedGeneration = liveSessionGeneration
                val isScanInFlight = activeLiveSession?.pass1InFlight == true
                step = liveTracker.update(detections, nowMs, isScanInFlight = isScanInFlight)

                if (step.unlockedPreviousTrackId != null) {
                    teardownActiveSessionLocked()
                }

                if (step.isLocked && step.activeTrackId != null && step.matchedDetection != null) {
                    val existing = activeLiveSession?.takeIf { it.trackId == step.activeTrackId }
                    if (step.triggerPass1 || existing?.anchorEmbedding == null) {
                        shouldComputeAnchor = step.triggerPass1 || existing == null
                    } else if (step.requiresAppearanceVerification || step.captureNewAngleSample) {
                        anchorToVerify = existing.anchorEmbedding
                        verifyThreshold = if (step.requiresAppearanceVerification) {
                            LocalVehicleEmbedder.POST_OCCLUSION_SIMILARITY_THRESHOLD
                        } else {
                            LocalVehicleEmbedder.ANGLE_REFINEMENT_SIMILARITY_THRESHOLD
                        }
                    }
                }
            }

            // On-demand MobileNetV3 visual embedding (only at Pass 1 anchor, post-occlusion/jump, or Pass 2 angle)
            var computedEmbedding: FloatArray? = null
            var appearanceMismatch = false
            val matchedForEmbed = step.matchedDetection
            if (matchedForEmbed != null && (shouldComputeAnchor || anchorToVerify != null)) {
                computedEmbedding = localEmbedder.computeCropEmbedding(uprightBitmap, matchedForEmbed.cropRect)
                val anchor = anchorToVerify
                if (anchor != null && computedEmbedding != null) {
                    appearanceMismatch = !LocalVehicleEmbedder.isSameVehicle(
                        anchor = anchor,
                        candidate = computedEmbedding,
                        threshold = verifyThreshold
                    )
                }
            }

            var pass1ToLaunch: Pair<Long, CapturedFrame>? = null
            var pass2ToLaunch: Pair<Long, List<CapturedFrame>>? = null
            var photoUpgradeToLaunch: Pair<Long, PendingBitmapSave>? = null
            var nextUiState: LiveTrackingUiState

            synchronized(liveStateLock) {
                if (_phase.value !is ScannerPhase.CameraReady ||
                    isFreezingLiveTrack ||
                    liveSessionGeneration != capturedGeneration
                ) {
                    return
                }

                if (appearanceMismatch && matchedForEmbed != null) {
                    liveTracker.rejectActiveTrackAsDifferentVehicle(
                        replacementBox = matchedForEmbed.normalizedVehicleBox,
                        nowMs = nowMs
                    )
                    teardownActiveSessionLocked()
                    val previewBox = rotateNormalizedBox(
                        matchedForEmbed.normalizedVehicleBox,
                        rotationToPreviewDegrees
                    )
                    nextUiState = LiveTrackingUiState(
                        trackId = null,
                        previewBox = previewBox,
                        previewFrameAspectRatio = previewFrameAspectRatio,
                        isAcquiring = true
                    )
                } else {
                    val previewBox = step.smoothedBox?.let {
                        rotateNormalizedBox(it, rotationToPreviewDegrees)
                    }

                    if (step.isLocked && step.activeTrackId != null) {
                        val trackId = step.activeTrackId
                        val session = activeLiveSession?.takeIf { it.trackId == trackId }
                            ?: LiveTrackSession(trackId = trackId).also { activeLiveSession = it }
                        if (session.anchorEmbedding == null && computedEmbedding != null) {
                            session.anchorEmbedding = computedEmbedding
                        }

                        val matched = step.matchedDetection
                        if (matched != null && !step.isLensSettling) {
                            val quality = FrameQualityScorer.scoreFrame(
                                bitmap = uprightBitmap,
                                selection = matched,
                                frameMotionDelta = step.frameMotionDelta
                            )
                            if (session.bestBitmap == null || quality > session.bestScore * BEST_FRAME_IMPROVEMENT_FACTOR) {
                                session.bestBitmap?.recycle()
                                session.bestBitmap = uprightBitmap
                                session.bestExifMetadata = exifMetadata
                                session.bestScore = quality
                                session.bestNormalizedBox = matched.normalizedVehicleBox
                                ownershipTransferred = true

                                // Quietly upgrade saved Garage photo in-place if already auto-logged and sharper
                                if (session.loggedSightingId != null &&
                                    quality > session.savedPhotoScore * LOGGED_PHOTO_UPGRADE_FACTOR
                                ) {
                                    val copy = runCatching {
                                        uprightBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                    }.getOrNull()
                                    if (copy != null) {
                                        photoUpgradeToLaunch = trackId to PendingBitmapSave(copy, quality, exifMetadata)
                                    }
                                }
                            }

                            if (step.triggerPass1 && !session.pass1InFlight && !session.pass1Completed) {
                                val pass1Crop = ImagePreprocessor.encodeCropFromBitmap(
                                    uprightBitmap = uprightBitmap,
                                    selection = matched,
                                    latencyProfile = currentSettings.latencyProfile
                                )
                                session.angleCrops.add(pass1Crop)
                                session.pass1InFlight = true
                                pass1ToLaunch = trackId to pass1Crop
                            } else if (step.captureNewAngleSample &&
                                session.angleCrops.size < LiveVehicleTracker.MAX_ANGLE_SAMPLES
                            ) {
                                val angleCrop = ImagePreprocessor.encodeCropFromBitmap(
                                    uprightBitmap = uprightBitmap,
                                    selection = matched,
                                    latencyProfile = currentSettings.latencyProfile
                                )
                                session.angleCrops.add(angleCrop)
                                if (session.pass1Completed && !session.pass2Triggered && session.angleCrops.size >= 2) {
                                    session.pass2Triggered = true
                                    session.pass2InFlight = true
                                    pass2ToLaunch = trackId to session.angleCrops.toList()
                                }
                            }
                        }

                        nextUiState = LiveTrackingUiState(
                            trackId = trackId,
                            previewBox = previewBox,
                            previewFrameAspectRatio = previewFrameAspectRatio,
                            isAcquiring = false,
                            isScanningPass1 = (session.pass1InFlight || !session.pass1Completed) &&
                                session.recognition == null,
                            isRefiningPass2 = session.pass2InFlight,
                            recognition = session.recognition,
                            loggedSightingId = session.loggedSightingId
                        )
                    } else if (step.isAcquiring && previewBox != null) {
                        nextUiState = LiveTrackingUiState(
                            trackId = null,
                            previewBox = previewBox,
                            previewFrameAspectRatio = previewFrameAspectRatio,
                            isAcquiring = true
                        )
                    } else {
                        nextUiState = LiveTrackingUiState()
                    }
                }
            }

            // The tracker can retain the previous box while optics settle or a lock is
            // occluded. Only a new observation can validate coordinates after a zoom.
            val coordinatesVersion = if (step.isLensSettling || step.isOccluded) {
                _liveTracking.value.previewVersion
            } else {
                previewVersion
            }
            _liveTracking.value = nextUiState.copy(previewVersion = coordinatesVersion)

            pass1ToLaunch?.let { (trackId, frame) -> launchLivePass1(trackId, frame) }
            pass2ToLaunch?.let { (trackId, frames) -> launchLivePass2(trackId, frames) }
            photoUpgradeToLaunch?.let { (trackId, pending) ->
                launchLoggedPhotoUpgrade(trackId, pending)
            }
        } finally {
            if (!ownershipTransferred && !uprightBitmap.isRecycled) {
                uprightBitmap.recycle()
            }
        }
    }

    /**
     * Opens the full HUD detail card for the currently tracked live vehicle using its best
     * captured frame (triggered by tapping the floating banner or the Shutter button in Live mode).
     *
     * Returns `true` if handled from the active live track, or `false` if no vehicle is currently
     * tracked (telling the caller to fall back to manual `ImageCapture`).
     */
    fun captureOrOpenActiveLiveTrack(): Boolean {
        val snapshot: Triple<LiveTrackSession, Bitmap?, Boolean>? = synchronized(liveStateLock) {
            val session = activeLiveSession ?: return false
            val existingRecognition = session.recognition
            if (existingRecognition != null) {
                val bitmapCopy = session.bestBitmap?.takeIf { !it.isRecycled }?.let {
                    runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                }
                val savedExists = session.savedPhotoPath?.let { File(it).exists() } == true
                val needsPhotoSave = !savedExists ||
                    (bitmapCopy != null && session.bestScore > session.savedPhotoScore * 1.02f)
                val detached = session.copy(bestBitmap = null)
                // Tear down live tracking cleanly before transitioning to ResultReady
                liveSessionGeneration += 1L
                isFreezingLiveTrack = true
                livePass2Job?.cancel()
                livePass2Job = null
                livePhotoUpgradeJob?.cancel()
                livePhotoUpgradeJob = null
                session.bestBitmap?.recycle()
                session.bestBitmap = null
                activeLiveSession = null
                liveTracker.reset()
                Triple(detached, bitmapCopy, needsPhotoSave)
            } else if (session.pass1InFlight) {
                // Pass 1 is still in-flight: freeze immediately onto the best recent frame
                val bitmapCopy = session.bestBitmap?.takeIf { !it.isRecycled }?.let {
                    runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                }
                isFreezingLiveTrack = true
                session.freezeToDetailOnPass1 = true
                Triple(session.copy(bestBitmap = null), bitmapCopy, true)
            } else {
                return false
            }
        }

        if (snapshot == null) return false
        val (sessionCopy, bitmapCopy, needsPhotoSave) = snapshot
        val recognition = sessionCopy.recognition

        _liveTracking.value = LiveTrackingUiState()

        val bestExif = sessionCopy.bestExifMetadata
            ?: ImageCaptureExifMetadata(capturedAtEpochMs = sessionCopy.startedAtEpochMs)

        if (recognition != null) {
            activeScanJob?.cancel()
            activeScanJob = viewModelScope.launch {
                try {
                    val photoPath = when {
                        needsPhotoSave && bitmapCopy != null -> {
                            ImagePreprocessor.saveDisplayBitmap(getApplication(), bitmapCopy, bestExif)
                        }
                        sessionCopy.savedPhotoPath != null -> sessionCopy.savedPhotoPath!!
                        bitmapCopy != null -> {
                            ImagePreprocessor.saveDisplayBitmap(getApplication(), bitmapCopy, bestExif)
                        }
                        else -> {
                            _phase.value = ScannerPhase.CameraReady
                            return@launch
                        }
                    }

                    val updatedResult = sessionCopy.bestNormalizedBox?.let { box ->
                        recognition.copy(boundingBox = box)
                    } ?: recognition

                    // If already auto-logged and we saved a sharper frame, update DB row in-place
                    var loggedId = sessionCopy.loggedSightingId
                    if (loggedId != null && photoPath != sessionCopy.savedPhotoPath) {
                        sightingRepository.updateSightingValuation(
                            existingId = loggedId,
                            photoPath = photoPath,
                            capturedAtEpochMs = sessionCopy.startedAtEpochMs,
                            updatedResult = updatedResult
                        )
                    } else if (loggedId == null && settingsRepository.settingsFlow.first().autoLogSightings) {
                        loggedId = sightingRepository.logSighting(
                            photoPath = photoPath,
                            result = updatedResult,
                            capturedAtEpochMs = sessionCopy.startedAtEpochMs
                        ).id
                    }

                    _phase.value = ScannerPhase.ResultReady(
                        photoPath = photoPath,
                        capturedAtEpochMs = sessionCopy.startedAtEpochMs,
                        recognition = updatedResult,
                        loggedSightingId = loggedId,
                        isRevaluating = false
                    )
                } finally {
                    synchronized(liveStateLock) { isFreezingLiveTrack = false }
                    if (bitmapCopy != null && !bitmapCopy.isRecycled) {
                        bitmapCopy.recycle()
                    }
                }
            }
            return true
        }

        // Pass 1 in-flight freeze: save best recent frame so Analyzing screen shows it while waiting
        viewModelScope.launch {
            try {
                val savedPath = bitmapCopy?.let {
                    ImagePreprocessor.saveDisplayBitmap(getApplication(), it, bestExif)
                }
                synchronized(liveStateLock) {
                    activeLiveSession?.takeIf { it.trackId == sessionCopy.trackId }?.let { live ->
                        if (savedPath != null) {
                            live.savedPhotoPath = savedPath
                            live.savedPhotoScore = live.bestScore
                        }
                    }
                }
                pendingUnloggedPhotoPath = savedPath
                _phase.value = ScannerPhase.Analyzing(photoPath = savedPath)
            } finally {
                synchronized(liveStateLock) { isFreezingLiveTrack = false }
                if (bitmapCopy != null && !bitmapCopy.isRecycled) {
                    bitmapCopy.recycle()
                }
            }
        }
        return true
    }

    fun cancelLiveLock() {
        synchronized(liveStateLock) {
            liveSessionGeneration += 1L
            isFreezingLiveTrack = false
            teardownActiveSessionLocked()
            liveTracker.cancelActiveLock(System.currentTimeMillis())
        }
        _liveTracking.value = LiveTrackingUiState()
    }

    /**
     * Handles a physical lens switch or significant (`>= 30%`) pinch-zoom shift in Live mode:
     * - Cancels an unfinished premature 1× Pass 1 (if no recognition result exists yet) so a clean
     *   Pass 1 runs at the newly selected lens after a ~300 ms optics/AF settle pause.
     * - Never discards an already-completed 1× recognition or `bestBitmap`: if the new lens fails
     *   to focus, the crisp 1× result & photo stay intact; if it focuses sharply, the higher-detail
     *   frame naturally outscores 1× and upgrades the Garage photo in-place.
     */
    fun onLensOrZoomChanged() {
        if (settings.value.captureMode != CaptureMode.LIVE) return
        val nowMs = System.currentTimeMillis()
        synchronized(liveStateLock) {
            if (_phase.value !is ScannerPhase.CameraReady || isFreezingLiveTrack) return
            val session = activeLiveSession
            val cancelPrematurePass1 = session != null &&
                session.pass1InFlight &&
                session.recognition == null &&
                !session.freezeToDetailOnPass1

            if (cancelPrematurePass1) {
                livePass1Job?.cancel()
                livePass1Job = null
                session!!.pass1InFlight = false
                session.pass1Completed = false
                session.angleCrops.clear()
                session.anchorEmbedding = null
            }

            liveTracker.notifyLensOrZoomChanged(
                nowMs = nowMs,
                resetUnfinishedPass1 = cancelPrematurePass1
            )
        }
    }

    /**
     * Handles a live-viewfinder tap at `(tapX, tapY)` in container pixel coordinates:
     * - If the tap hits a different silently tracked vehicle, immediately switches lock onto it
     *   and returns `true` ("smart" tap-to-focus + lock switch).
     * - If the tap hits empty space or the already-locked vehicle, leaves tracking intact and
     *   returns `false` (naive focus / refocus in place).
     */
    fun onTapLivePreview(
        tapX: Float,
        tapY: Float,
        containerWidth: Float,
        containerHeight: Float
    ): Boolean {
        if (containerWidth <= 0f || containerHeight <= 0f) return false
        if (settings.value.captureMode != CaptureMode.LIVE) return false

        val nextUiState: LiveTrackingUiState? = synchronized(liveStateLock) {
            if (_phase.value !is ScannerPhase.CameraReady || isFreezingLiveTrack) {
                return false
            }
            val projection = computeImageProjection(
                imageAspectRatio = lastPreviewFrameAspectRatio,
                containerWidth = containerWidth,
                containerHeight = containerHeight,
                useFit = false
            )
            if (projection.renderedWidth <= 0f || projection.renderedHeight <= 0f) return false

            val previewNormX = (((tapX - projection.offsetX) / projection.renderedWidth) * 1000f)
                .roundToInt()
                .coerceIn(0, 1000)
            val previewNormY = (((tapY - projection.offsetY) / projection.renderedHeight) * 1000f)
                .roundToInt()
                .coerceIn(0, 1000)
            val inverseRotation = (360 - lastRotationToPreviewDegrees) % 360
            val (trackerX, trackerY) = rotateNormalizedPoint(previewNormX, previewNormY, inverseRotation)

            when (val selected = liveTracker.selectTrackAtPoint(trackerX, trackerY, System.currentTimeMillis())) {
                is TapSelectResult.SwitchedTrack -> {
                    liveSessionGeneration += 1L
                    teardownActiveSessionLocked()
                    activeLiveSession = LiveTrackSession(trackId = selected.newTrackId)
                    val previewBox = rotateNormalizedBox(selected.smoothedBox, lastRotationToPreviewDegrees)
                    LiveTrackingUiState(
                        previewVersion = _liveTracking.value.previewVersion,
                        trackId = selected.newTrackId,
                        previewBox = previewBox,
                        previewFrameAspectRatio = lastPreviewFrameAspectRatio,
                        isAcquiring = false,
                        isScanningPass1 = true
                    )
                }

                is TapSelectResult.AlreadyActive,
                TapSelectResult.NoVehicleAtPoint -> null
            }
        }

        if (nextUiState != null) {
            _liveTracking.value = nextUiState
            return true
        }
        return false
    }

    fun resetLiveTracking() {
        synchronized(liveStateLock) {
            liveSessionGeneration += 1L
            isFreezingLiveTrack = false
            teardownActiveSessionLocked()
            liveTracker.reset()
        }
        _liveTracking.value = LiveTrackingUiState()
    }

    private fun teardownActiveSessionLocked() {
        livePass1Job?.cancel()
        livePass1Job = null
        livePass2Job?.cancel()
        livePass2Job = null
        livePhotoUpgradeJob?.cancel()
        livePhotoUpgradeJob = null
        activeLiveSession?.let { old ->
            old.bestBitmap?.takeIf { !it.isRecycled }?.recycle()
            old.bestBitmap = null
            if (old.loggedSightingId == null && old.savedPhotoPath != null) {
                runCatching { File(old.savedPhotoPath!!).takeIf { it.exists() }?.delete() }
            }
        }
        activeLiveSession = null
    }

    private fun launchLivePass1(trackId: Long, frame: CapturedFrame) {
        livePass1Job?.cancel()
        livePass1Job = viewModelScope.launch {
            try {
                val currentSettings = settingsRepository.settingsFlow.first()
                val outcome = coordinator.analyzeFrame(frame, currentSettings)

                var freezeSnapshot: Triple<VehicleRecognitionResult, String?, Long>? = null
                var bitmapToSave: PendingBitmapSave? = null
                var shouldAutoLog = false
                var pass2FramesToLaunch: List<CapturedFrame>? = null
                var freezeFailureMessage: String? = null

                synchronized(liveStateLock) {
                    val session = activeLiveSession?.takeIf { it.trackId == trackId } ?: return@launch
                    session.pass1InFlight = false
                    session.pass1Completed = true
                    val sessionExif = session.bestExifMetadata
                        ?: ImageCaptureExifMetadata(capturedAtEpochMs = session.startedAtEpochMs)

                    when (outcome) {
                        is RecognitionOutcome.Success -> {
                            if (outcome.result.isVehicleDetected) {
                                val enriched = session.bestNormalizedBox?.let { box ->
                                    outcome.result.copy(boundingBox = box)
                                } ?: outcome.result
                                session.recognition = enriched

                                if (session.freezeToDetailOnPass1) {
                                    if (session.savedPhotoPath == null) {
                                        val copy = session.bestBitmap?.takeIf { !it.isRecycled }?.let {
                                            runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                                        }
                                        if (copy != null) {
                                            bitmapToSave = PendingBitmapSave(copy, session.bestScore, sessionExif)
                                        }
                                    }
                                    shouldAutoLog = currentSettings.autoLogSightings
                                    freezeSnapshot = Triple(enriched, session.savedPhotoPath, session.startedAtEpochMs)
                                    session.bestBitmap?.recycle()
                                    session.bestBitmap = null
                                    activeLiveSession = null
                                    liveTracker.reset()
                                } else {
                                    if (currentSettings.autoLogSightings) {
                                        val copy = session.bestBitmap?.takeIf { !it.isRecycled }?.let {
                                            runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                                        }
                                        if (copy != null) {
                                            bitmapToSave = PendingBitmapSave(copy, session.bestScore, sessionExif)
                                        }
                                        shouldAutoLog = true
                                    }
                                    if (!session.pass2Triggered && session.angleCrops.size >= 2) {
                                        session.pass2Triggered = true
                                        session.pass2InFlight = true
                                        pass2FramesToLaunch = session.angleCrops.toList()
                                    }
                                }
                            } else if (session.freezeToDetailOnPass1) {
                                freezeSnapshot = Triple(outcome.result, session.savedPhotoPath, session.startedAtEpochMs)
                                session.bestBitmap?.recycle()
                                session.bestBitmap = null
                                activeLiveSession = null
                                liveTracker.reset()
                            }
                        }

                        is RecognitionOutcome.Failure -> {
                            if (session.freezeToDetailOnPass1) {
                                freezeFailureMessage = outcome.message
                                session.bestBitmap?.recycle()
                                session.bestBitmap = null
                                activeLiveSession = null
                                liveTracker.reset()
                            }
                        }
                    }
                }

                // Handle frozen shutter transition to ResultReady / Error
                freezeFailureMessage?.let { msg ->
                    _liveTracking.value = LiveTrackingUiState()
                    _phase.value = ScannerPhase.Error(photoPath = pendingUnloggedPhotoPath, message = msg)
                    return@launch
                }

                freezeSnapshot?.let { (result, existingPath, capturedAt) ->
                    val savedPath = try {
                        existingPath ?: bitmapToSave?.let { pending ->
                            ImagePreprocessor.saveDisplayBitmap(
                                context = getApplication(),
                                uprightBitmap = pending.bitmap,
                                exifMetadata = pending.exifMetadata
                            )
                        }
                    } finally {
                        bitmapToSave?.bitmap?.takeIf { !it.isRecycled }?.recycle()
                    }
                    if (savedPath == null) {
                        _phase.value = ScannerPhase.CameraReady
                        return@launch
                    }
                    val loggedId = if (result.isVehicleDetected && shouldAutoLog) {
                        sightingRepository.logSighting(
                            photoPath = savedPath,
                            result = result,
                            capturedAtEpochMs = capturedAt
                        ).id
                    } else {
                        null
                    }
                    pendingUnloggedPhotoPath = null
                    _liveTracking.value = LiveTrackingUiState()
                    _phase.value = ScannerPhase.ResultReady(
                        photoPath = savedPath,
                        capturedAtEpochMs = capturedAt,
                        recognition = result,
                        loggedSightingId = loggedId,
                        isRevaluating = false
                    )
                    return@launch
                }

                // Auto-log live track in background if enabled
                val toSave = bitmapToSave
                if (shouldAutoLog && toSave != null) {
                    val savedPath = try {
                        ImagePreprocessor.saveDisplayBitmap(
                            context = getApplication(),
                            uprightBitmap = toSave.bitmap,
                            exifMetadata = toSave.exifMetadata
                        )
                    } finally {
                        if (!toSave.bitmap.isRecycled) toSave.bitmap.recycle()
                    }
                    val resultForLog = synchronized(liveStateLock) {
                        activeLiveSession?.takeIf { it.trackId == trackId }?.recognition
                    }
                    if (resultForLog != null) {
                        val startedAt = synchronized(liveStateLock) {
                            activeLiveSession?.takeIf { it.trackId == trackId }?.startedAtEpochMs
                                ?: System.currentTimeMillis()
                        }
                        val logged = sightingRepository.logSighting(
                            photoPath = savedPath,
                            result = resultForLog,
                            capturedAtEpochMs = startedAt
                        )
                        synchronized(liveStateLock) {
                            activeLiveSession?.takeIf { it.trackId == trackId }?.let { live ->
                                live.savedPhotoPath = savedPath
                                live.savedPhotoScore = toSave.score
                                live.loggedSightingId = logged.id
                            }
                        }
                    } else {
                        runCatching { File(savedPath).takeIf { it.exists() }?.delete() }
                    }
                } else {
                    toSave?.bitmap?.takeIf { !it.isRecycled }?.recycle()
                }

                publishLiveUiFromSession(trackId)

                pass2FramesToLaunch?.let { frames ->
                    launchLivePass2(trackId, frames)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                synchronized(liveStateLock) {
                    activeLiveSession?.takeIf { it.trackId == trackId }?.let {
                        it.pass1InFlight = false
                        it.pass1Completed = true
                    }
                }
                publishLiveUiFromSession(trackId)
            }
        }
    }

    private fun launchLivePass2(trackId: Long, angleFrames: List<CapturedFrame>) {
        if (angleFrames.size < 2) return
        livePass2Job?.cancel()
        livePass2Job = viewModelScope.launch {
            try {
                val currentSettings = settingsRepository.settingsFlow.first()
                val outcome = coordinator.analyzeFrame(
                    frame = angleFrames.first(),
                    settings = currentSettings,
                    additionalFrames = angleFrames.drop(1)
                )

                var updateLogParams: Triple<Long, Long, VehicleRecognitionResult>? = null
                var existingPathForUpdate: String? = null
                var sharperBitmapCopy: PendingBitmapSave? = null

                synchronized(liveStateLock) {
                    val session = activeLiveSession?.takeIf { it.trackId == trackId } ?: return@launch
                    session.pass2InFlight = false

                    if (outcome is RecognitionOutcome.Success && outcome.result.isVehicleDetected) {
                        val refined = session.bestNormalizedBox?.let { box ->
                            outcome.result.copy(boundingBox = box)
                        } ?: outcome.result
                        session.recognition = refined

                        val loggedId = session.loggedSightingId
                        if (loggedId != null) {
                            updateLogParams = Triple(loggedId, session.startedAtEpochMs, refined)
                            existingPathForUpdate = session.savedPhotoPath
                            if (session.bestScore > session.savedPhotoScore * 1.05f) {
                                val copy = session.bestBitmap?.takeIf { !it.isRecycled }?.let {
                                    runCatching { it.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                                }
                                if (copy != null) {
                                    val sessionExif = session.bestExifMetadata
                                        ?: ImageCaptureExifMetadata(capturedAtEpochMs = session.startedAtEpochMs)
                                    sharperBitmapCopy = PendingBitmapSave(copy, session.bestScore, sessionExif)
                                }
                            }
                        }
                    }
                }

                updateLogParams?.let { (loggedId, startedAt, refinedResult) ->
                    val upgradedPath = try {
                        sharperBitmapCopy?.let { pending ->
                            ImagePreprocessor.saveDisplayBitmap(
                                context = getApplication(),
                                uprightBitmap = pending.bitmap,
                                exifMetadata = pending.exifMetadata
                            )
                        } ?: existingPathForUpdate
                    } finally {
                        sharperBitmapCopy?.bitmap?.takeIf { !it.isRecycled }?.recycle()
                    }
                    if (upgradedPath != null) {
                        sightingRepository.updateSightingValuation(
                            existingId = loggedId,
                            photoPath = upgradedPath,
                            capturedAtEpochMs = startedAt,
                            updatedResult = refinedResult
                        )
                        synchronized(liveStateLock) {
                            activeLiveSession?.takeIf { it.trackId == trackId }?.let { live ->
                                live.savedPhotoPath = upgradedPath
                                sharperBitmapCopy?.score?.let { live.savedPhotoScore = it }
                            }
                        }
                    }
                } ?: sharperBitmapCopy?.bitmap?.takeIf { !it.isRecycled }?.recycle()

                publishLiveUiFromSession(trackId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                synchronized(liveStateLock) {
                    activeLiveSession?.takeIf { it.trackId == trackId }?.pass2InFlight = false
                }
                publishLiveUiFromSession(trackId)
            }
        }
    }

    private fun launchLoggedPhotoUpgrade(trackId: Long, pending: PendingBitmapSave) {
        livePhotoUpgradeJob?.cancel()
        livePhotoUpgradeJob = viewModelScope.launch {
            try {
                val savedPath = ImagePreprocessor.saveDisplayBitmap(
                    context = getApplication(),
                    uprightBitmap = pending.bitmap,
                    exifMetadata = pending.exifMetadata
                )
                val logInfo = synchronized(liveStateLock) {
                    val session = activeLiveSession?.takeIf { it.trackId == trackId }
                    val id = session?.loggedSightingId
                    val rec = session?.recognition
                    if (session != null && id != null && rec != null) {
                        val updatedRec = session.bestNormalizedBox?.let { rec.copy(boundingBox = it) } ?: rec
                        Triple(id, session.startedAtEpochMs, updatedRec)
                    } else {
                        null
                    }
                }
                if (logInfo != null) {
                    sightingRepository.updateSightingValuation(
                        existingId = logInfo.first,
                        photoPath = savedPath,
                        capturedAtEpochMs = logInfo.second,
                        updatedResult = logInfo.third
                    )
                    synchronized(liveStateLock) {
                        activeLiveSession?.takeIf { it.trackId == trackId }?.let { live ->
                            live.savedPhotoPath = savedPath
                            live.savedPhotoScore = pending.score
                        }
                    }
                } else {
                    runCatching { File(savedPath).takeIf { it.exists() }?.delete() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Non-critical photo upgrade failure; keep existing saved frame
            } finally {
                if (!pending.bitmap.isRecycled) pending.bitmap.recycle()
            }
        }
    }

    private fun publishLiveUiFromSession(trackId: Long) {
        val currentUi = _liveTracking.value
        val updated = synchronized(liveStateLock) {
            val session = activeLiveSession?.takeIf { it.trackId == trackId } ?: return
            currentUi.copy(
                trackId = trackId,
                isScanningPass1 = session.pass1InFlight && session.recognition == null,
                isRefiningPass2 = session.pass2InFlight,
                recognition = session.recognition,
                loggedSightingId = session.loggedSightingId
            )
        }
        _liveTracking.value = updated
    }

    fun onPhotoFileCaptured(tempFile: File, geoTag: GeoTag? = null) {
        resetLiveTracking()
        activeScanJob?.cancel()
        activeScanJob = viewModelScope.launch {
            _phase.value = ScannerPhase.Analyzing(photoPath = tempFile.absolutePath)
            try {
                val capturedAtEpochMs = System.currentTimeMillis()
                val profile = settingsRepository.settingsFlow.first().latencyProfile
                val prepared = ImagePreprocessor.prepareFromFile(
                    context = getApplication(),
                    sourceFile = tempFile,
                    latencyProfile = profile,
                    localDetector = localDetector,
                    capturedAtEpochMs = capturedAtEpochMs,
                    geoTag = geoTag
                )
                pendingUnloggedPhotoPath = prepared.savedPhotoPath
                _phase.value = ScannerPhase.Analyzing(photoPath = prepared.savedPhotoPath)
                runCatching { tempFile.delete() }
                runRecognition(
                    frame = prepared.frame,
                    savedPhotoPath = prepared.savedPhotoPath,
                    existingSightingId = null,
                    capturedAtEpochMs = capturedAtEpochMs
                )
            } catch (e: CancellationException) {
                runCatching { tempFile.delete() }
                throw e
            } catch (e: Exception) {
                runCatching { tempFile.delete() }
                _phase.value = ScannerPhase.Error(
                    photoPath = null,
                    message = "Failed to process captured photo: ${e.message ?: "unknown error"}"
                )
            }
        }
    }

    fun onGalleryImageSelected(uri: Uri) {
        resetLiveTracking()
        activeScanJob?.cancel()
        activeScanJob = viewModelScope.launch {
            _phase.value = ScannerPhase.Analyzing(photoPath = null)
            try {
                val capturedAtEpochMs = System.currentTimeMillis()
                val profile = settingsRepository.settingsFlow.first().latencyProfile
                val prepared = ImagePreprocessor.prepareFromUri(
                    context = getApplication(),
                    uri = uri,
                    latencyProfile = profile,
                    localDetector = localDetector,
                    capturedAtEpochMs = capturedAtEpochMs
                )
                pendingUnloggedPhotoPath = prepared.savedPhotoPath
                _phase.value = ScannerPhase.Analyzing(photoPath = prepared.savedPhotoPath)
                runRecognition(
                    frame = prepared.frame,
                    savedPhotoPath = prepared.savedPhotoPath,
                    existingSightingId = null,
                    capturedAtEpochMs = capturedAtEpochMs
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _phase.value = ScannerPhase.Error(
                    photoPath = null,
                    message = "Failed to load image: ${e.message ?: "unknown error"}"
                )
            }
        }
    }

    fun cancelActiveScan() {
        activeScanJob?.cancel()
        activeScanJob = null
        resetLiveTracking()
        val current = _phase.value
        if (current is ScannerPhase.ResultReady && current.isRevaluating) {
            _phase.value = current.copy(isRevaluating = false)
            return
        }
        pendingUnloggedPhotoPath?.let { path ->
            runCatching { File(path).takeIf { it.exists() }?.delete() }
        }
        pendingUnloggedPhotoPath = null
        _phase.value = ScannerPhase.CameraReady
    }

    fun onCaptureFailed(message: String) {
        _phase.value = ScannerPhase.Error(photoPath = null, message = message)
    }

    fun revaluateCurrentPhoto() {
        val current = _phase.value
        val photoPath = when (current) {
            is ScannerPhase.ResultReady -> current.photoPath
            is ScannerPhase.Error -> current.photoPath
            else -> null
        } ?: return

        val existingId = (current as? ScannerPhase.ResultReady)?.loggedSightingId
        val capturedAt = (current as? ScannerPhase.ResultReady)?.capturedAtEpochMs
            ?: System.currentTimeMillis()

        activeScanJob?.cancel()
        activeScanJob = viewModelScope.launch {
            if (current is ScannerPhase.ResultReady) {
                _phase.value = current.copy(isRevaluating = true)
            } else {
                _phase.value = ScannerPhase.Analyzing(photoPath = photoPath)
            }
            try {
                val profile = settingsRepository.settingsFlow.first().latencyProfile
                val frame = ImagePreprocessor.loadFrameFromSavedPath(
                    savedPhotoPath = photoPath,
                    latencyProfile = profile,
                    localDetector = localDetector
                )
                runRecognition(
                    frame = frame,
                    savedPhotoPath = photoPath,
                    existingSightingId = existingId,
                    capturedAtEpochMs = capturedAt
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _phase.value = ScannerPhase.Error(
                    photoPath = photoPath,
                    message = "Could not re-analyze saved photo: ${e.message ?: "unknown error"}"
                )
            }
        }
    }

    fun logCurrentSightingManually() {
        val current = _phase.value as? ScannerPhase.ResultReady ?: return
        if (current.loggedSightingId != null || !current.recognition.isVehicleDetected) return
        viewModelScope.launch {
            val existingBinnedId = current.binnedSightingId
            if (existingBinnedId != null) {
                sightingRepository.restoreFromBin(existingBinnedId)
                _phase.value = current.copy(
                    loggedSightingId = existingBinnedId,
                    binnedSightingId = null
                )
            } else {
                val saved = sightingRepository.logSighting(
                    photoPath = current.photoPath,
                    result = current.recognition,
                    capturedAtEpochMs = current.capturedAtEpochMs
                )
                _phase.value = current.copy(loggedSightingId = saved.id)
            }
        }
    }

    fun moveCurrentLoggedSightingToBin(disableConfirmation: Boolean = false) {
        val current = _phase.value as? ScannerPhase.ResultReady ?: return
        val id = current.loggedSightingId ?: return
        viewModelScope.launch {
            if (disableConfirmation) {
                settingsRepository.setConfirmBeforeDelete(false)
            }
            sightingRepository.moveToBin(id)
            _phase.value = current.copy(
                loggedSightingId = null,
                binnedSightingId = id
            )
        }
    }

    fun returnToCamera() {
        val current = _phase.value
        // Clean up unlogged temp photo only if it isn't saved in Garage or Bin
        if (current is ScannerPhase.ResultReady &&
            current.loggedSightingId == null &&
            current.binnedSightingId == null
        ) {
            runCatching { File(current.photoPath).takeIf { it.exists() }?.delete() }
        }
        resetLiveTracking()
        _phase.value = ScannerPhase.CameraReady
    }

    fun setMarketRegion(region: MarketRegion) {
        viewModelScope.launch { settingsRepository.setMarketRegion(region) }
    }

    fun setMarketCurrency(currency: MarketCurrency) {
        viewModelScope.launch { settingsRepository.setMarketCurrency(currency) }
    }

    fun setCoupledRegionCurrency(coupled: Boolean) {
        viewModelScope.launch { settingsRepository.setCoupledRegionCurrency(coupled) }
    }

    fun cycleFlashMode() {
        viewModelScope.launch {
            val current = settingsRepository.settingsFlow.first().cameraFlashMode
            settingsRepository.setCameraFlashMode(current.next())
        }
    }

    fun setCameraFlashMode(mode: CameraFlashMode) {
        viewModelScope.launch { settingsRepository.setCameraFlashMode(mode) }
    }

    override fun onCleared() {
        resetLiveTracking()
        super.onCleared()
    }

    private suspend fun runRecognition(
        frame: CapturedFrame,
        savedPhotoPath: String,
        existingSightingId: Long?,
        capturedAtEpochMs: Long
    ) {
        val currentSettings = settingsRepository.settingsFlow.first()
        when (val outcome = coordinator.analyzeFrame(frame, currentSettings)) {
            is RecognitionOutcome.Success -> {
                val result = outcome.result
                val loggedId = when {
                    !result.isVehicleDetected -> existingSightingId
                    existingSightingId != null -> {
                        sightingRepository.updateSightingValuation(
                            existingId = existingSightingId,
                            photoPath = savedPhotoPath,
                            capturedAtEpochMs = capturedAtEpochMs,
                            updatedResult = result
                        ).id
                    }
                    currentSettings.autoLogSightings -> {
                        sightingRepository.logSighting(
                            photoPath = savedPhotoPath,
                            result = result,
                            capturedAtEpochMs = capturedAtEpochMs
                        ).id
                    }
                    else -> null
                }

                pendingUnloggedPhotoPath = null
                _phase.value = ScannerPhase.ResultReady(
                    photoPath = savedPhotoPath,
                    capturedAtEpochMs = capturedAtEpochMs,
                    recognition = result,
                    loggedSightingId = loggedId,
                    isRevaluating = false
                )
            }

            is RecognitionOutcome.Failure -> {
                _phase.value = ScannerPhase.Error(
                    photoPath = savedPhotoPath,
                    message = outcome.message
                )
            }
        }
    }

    companion object {
        private const val LIVE_ANALYSIS_INTERVAL_MS = 33L
        private const val BEST_FRAME_IMPROVEMENT_FACTOR = 1.02f
        private const val LOGGED_PHOTO_UPGRADE_FACTOR = 1.06f

        fun factory(application: WainkApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val container = application.container
                    return ScannerViewModel(
                        application = application,
                        settingsRepository = container.settingsRepository,
                        sightingRepository = container.sightingRepository,
                        localDetector = container.localVehicleDetector,
                        localEmbedder = container.localVehicleEmbedder,
                        coordinator = container.recognitionCoordinator
                    ) as T
                }
            }
    }
}
