package com.waink.irl.ui.scanner

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Choreographer
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MeteringPointFactory
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.waink.irl.LocalHardwareCameraKeyHost
import com.waink.irl.data.location.GeoTag
import com.waink.irl.data.location.LocationSnapshotProvider
import com.waink.irl.data.preferences.CameraFlashMode
import com.waink.irl.data.preferences.CaptureMode
import com.waink.irl.data.recognition.ImageCaptureExifMetadata
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.ui.components.LiveReticleOverlay
import com.waink.irl.ui.components.ScanningRadarOverlay
import com.waink.irl.ui.components.TargetReticleOverlay
import com.waink.irl.ui.components.VehicleHudCard
import com.waink.irl.ui.components.HudTopOverlayActions
import com.waink.irl.ui.components.MarketLocaleBottomSheet
import com.waink.irl.ui.components.MoveToBinConfirmDialog
import com.waink.irl.ui.components.PhotoFileInfoBottomSheet
import com.waink.irl.ui.components.ReappraiseConfirmDialog
import com.waink.irl.ui.components.SwipeableHudCardContainer
import com.waink.irl.ui.components.VehiclePhotoBackdrop
import com.waink.irl.ui.components.deviceOrientationDegreesToSurfaceRotation
import com.waink.irl.ui.components.formatLiveBannerTitle
import com.waink.irl.ui.components.relativePhysicalRotationDegrees
import com.waink.irl.ui.components.rememberPhotoAspectRatio
import com.waink.irl.ui.theme.AntonDisplayFont
import com.waink.irl.ui.theme.HudColors
import com.waink.irl.ui.theme.rarityAccentColor
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ScannerScreen(
    viewModel: ScannerViewModel,
    onOpenGarage: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sightingCount by viewModel.sightingCount.collectAsStateWithLifecycle()
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val liveTracking by viewModel.liveTracking.collectAsStateWithLifecycle()

    val locationProvider = remember { LocationSnapshotProvider() }
    var hasLocationPermission by remember {
        mutableStateOf(LocationSnapshotProvider.hasLocationPermission(context))
    }
    var hasPromptedLocationThisSession by remember { mutableStateOf(false) }

    // Always clear in-memory live session when leaving Scanner (Garage, Settings, backgrounding)
    // so stale cached frames/banners can never resurface after deleting a sighting.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                viewModel.resetLiveTracking()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.resetLiveTracking()
        }
    }

    // Opt-in geotagging: keep a fresh cached GPS fix only while Scanner is resumed and setting is ON.
    DisposableEffect(lifecycleOwner, settings.geotagPhotos) {
        if (settings.geotagPhotos && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            locationProvider.startTracking(context)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    hasLocationPermission = LocationSnapshotProvider.hasLocationPermission(context)
                    if (settings.geotagPhotos) locationProvider.startTracking(context)
                }
                Lifecycle.Event.ON_PAUSE -> locationProvider.stopTracking()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            locationProvider.stopTracking()
        }
    }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        hasLocationPermission = granted
        if (granted && settings.geotagPhotos) {
            locationProvider.startTracking(context)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.onGalleryImageSelected(uri)
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // If user previously enabled Save Location but permission was revoked or "Only this time" expired,
    // automatically prompt once per session (after camera permission is settled) without touching their setting.
    LaunchedEffect(hasCameraPermission, settings.geotagPhotos, hasLocationPermission) {
        val currentPerm = LocationSnapshotProvider.hasLocationPermission(context)
        hasLocationPermission = currentPerm
        if (hasCameraPermission && settings.geotagPhotos && !currentPerm && !hasPromptedLocationThisSession) {
            hasPromptedLocationThisSession = true
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    val flashMode = settings.cameraFlashMode
    var boundPreview by remember { mutableStateOf<BoundPreview?>(null) }
    var tapFocusFeedback by remember { mutableStateOf<TapFocusFeedback?>(null) }
    var zoomHud by remember(viewModel) { mutableStateOf<ZoomHud?>(null) }
    var previewVersion by remember { mutableLongStateOf(0L) }
    val zoom = remember(viewModel) {
        val choreographer = Choreographer.getInstance()
        ScannerZoomController(
            postFrame = { apply -> choreographer.postFrameCallback { apply(SystemClock.uptimeMillis()) } },
            onHudChanged = { zoomHud = it },
            onPreviewChanged = { version, significant ->
                previewVersion = version
                tapFocusFeedback = null
                if (significant) viewModel.onLensOrZoomChanged()
            },
            minSubmitIntervalMs = 24L
        )
    }
    // Only invalidate the overlay when its coordinates become stale or fresh.
    val trackingIsCurrent by remember {
        derivedStateOf { liveTracking.previewVersion == previewVersion }
    }
    var showLocaleSheet by remember { mutableStateOf(false) }
    var showFileInfoSheet by remember { mutableStateOf(false) }
    var showReappraiseConfirm by remember { mutableStateOf(false) }
    var showMoveToBinConfirm by remember { mutableStateOf(false) }
    var isResultCardCollapsed by remember { mutableStateOf(false) }

    LaunchedEffect(phase) {
        if (phase !is ScannerPhase.ResultReady) {
            isResultCardCollapsed = false
            showFileInfoSheet = false
            showMoveToBinConfirm = false
        }
    }

    LaunchedEffect(settings.captureMode) {
        if (settings.captureMode != CaptureMode.LIVE) {
            viewModel.resetLiveTracking()
        }
    }

    BackHandler(enabled = phase is ScannerPhase.ResultReady || phase is ScannerPhase.Error) {
        viewModel.returnToCamera()
    }

    LaunchedEffect(boundPreview, flashMode) {
        boundPreview?.capture?.flashMode = flashMode.toCameraXFlashMode()
    }

    fun currentPreview() = boundPreview?.takeIf { zoom.hasMatchingCamera }

    val latestPhase by rememberUpdatedState(phase)
    val latestCaptureMode by rememberUpdatedState(settings.captureMode)
    val latestGeotagPhotos by rememberUpdatedState(settings.geotagPhotos)
    val latestHasCameraPermission by rememberUpdatedState(hasCameraPermission)

    fun triggerShutterCapture() {
        if (!latestHasCameraPermission || latestPhase !is ScannerPhase.CameraReady) return
        if (latestCaptureMode == CaptureMode.LIVE && viewModel.captureOrOpenActiveLiveTrack()) {
            return
        }
        val capture = currentPreview()?.capture ?: return
        val tempFile = File(context.cacheDir, "capture_${System.currentTimeMillis()}.jpg")
        val captureLocation = if (latestGeotagPhotos) locationProvider.currentLocation(context) else null
        val captureGeoTag = if (latestGeotagPhotos) locationProvider.currentGeoTag(context) else null
        val metadata = ImageCapture.Metadata().apply {
            location = captureLocation
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile)
            .setMetadata(metadata)
            .build()
        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    viewModel.onPhotoFileCaptured(tempFile, captureGeoTag)
                }

                override fun onError(exception: ImageCaptureException) {
                    runCatching { tempFile.delete() }
                    viewModel.onCaptureFailed(
                        exception.message ?: "Camera failed to capture photo."
                    )
                }
            }
        )
    }

    fun triggerCenterAutofocus(): Boolean {
        if (!latestHasCameraPermission || latestPhase !is ScannerPhase.CameraReady) return false
        val camera = currentPreview()?.camera ?: return false
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.50f, 0.47f)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        camera.cameraControl.startFocusAndMetering(action)
        return true
    }

    fun triggerTapFocus(offset: Offset, containerWidth: Float, containerHeight: Float) {
        if (!latestHasCameraPermission || latestPhase !is ScannerPhase.CameraReady) return
        val preview = currentPreview() ?: return
        if (containerWidth > 0f && containerHeight > 0f) {
            val point = preview.meteringFactory.createPoint(offset.x, offset.y)
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            )
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            preview.camera.cameraControl.startFocusAndMetering(action)
        }
        val switchedToVehicle = if (latestCaptureMode == CaptureMode.LIVE && trackingIsCurrent) {
            viewModel.onTapLivePreview(
                tapX = offset.x,
                tapY = offset.y,
                containerWidth = containerWidth,
                containerHeight = containerHeight
            )
        } else {
            false
        }
        tapFocusFeedback = TapFocusFeedback(
            position = offset,
            isSmartVehicleLock = switchedToVehicle,
            timestampMs = System.currentTimeMillis()
        )
    }

    LaunchedEffect(tapFocusFeedback?.timestampMs) {
        if (tapFocusFeedback != null) {
            delay(950L)
            tapFocusFeedback = null
        }
    }

    val hardwareKeyHost = LocalHardwareCameraKeyHost.current
    DisposableEffect(hardwareKeyHost) {
        hardwareKeyHost?.registerHandlers(
            onFocus = { triggerCenterAutofocus() },
            onShutter = {
                triggerShutterCapture()
                true
            }
        )
        onDispose {
            hardwareKeyHost?.clearHandlers()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HudColors.Obsidian)
    ) {
        // 1. Background layer: Live CameraX Viewfinder OR Captured Photo
        when (val currentPhase = phase) {
            is ScannerPhase.CameraReady -> {
                if (hasCameraPermission) {
                    CameraPreviewLayer(
                        flashMode = flashMode.toCameraXFlashMode(),
                        cameraIdToBind = zoomHud?.cameraOverride,
                        zoom = zoom,
                        liveAnalysisEnabled = settings.captureMode == CaptureMode.LIVE,
                        liveTargetHeightPx = settings.latencyProfile.liveStreamTargetHeightPx,
                        resolveGeoTag = {
                            if (latestGeotagPhotos) locationProvider.currentGeoTag(context) else null
                        },
                        onLiveFrame = { bitmap, aspectRatio, rotation, version, exifMetadata ->
                            viewModel.processLiveAnalysisFrame(
                                uprightBitmap = bitmap,
                                previewFrameAspectRatio = aspectRatio,
                                rotationToPreviewDegrees = rotation,
                                previewVersion = version,
                                isCurrent = { zoom.analysisVersion(SystemClock.uptimeMillis()) == version },
                                exifMetadata = exifMetadata
                            )
                        },
                        onCameraBound = { boundPreview = it },
                        onCameraError = { viewModel.onCaptureFailed(it) },
                        modifier = Modifier.fillMaxSize()
                    )
                    // Unified zero-slop pinch-to-zoom & tap-to-focus / smart tap-to-switch layer
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(zoom) {
                                awaitEachGesture {
                                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                                    val downPos = firstDown.position
                                    val tapSlopPx = viewConfiguration.touchSlop
                                    var wasMultiTouch = false
                                    var movedBeyondTapSlop = false
                                    var anyConsumed = firstDown.isConsumed
                                    var lastUpPos = downPos
                                    var lastTimeMs = firstDown.uptimeMillis
                                    try {
                                        do {
                                            val event = awaitPointerEvent()
                                            val changes = event.changes
                                            if (changes.any { it.isConsumed }) anyConsumed = true
                                            val pressed = changes.count { it.pressed }
                                            if (pressed >= 2) {
                                                wasMultiTouch = true
                                                if (zoom.pinch(event.calculateZoom(), changes.first().uptimeMillis)) {
                                                    changes.forEach { it.consume() }
                                                }
                                            } else if (wasMultiTouch) {
                                                zoom.endPinch()
                                            } else {
                                                val pointer = changes.first()
                                                lastUpPos = pointer.position
                                                lastTimeMs = pointer.uptimeMillis
                                                if ((lastUpPos - downPos).getDistance() > tapSlopPx) {
                                                    movedBeyondTapSlop = true
                                                }
                                            }
                                        } while (pressed > 0)
                                    } finally {
                                        if (wasMultiTouch) zoom.endPinch()
                                    }

                                    if (!wasMultiTouch && !movedBeyondTapSlop && !anyConsumed &&
                                        lastTimeMs - firstDown.uptimeMillis <= 350L
                                    ) {
                                        triggerTapFocus(
                                            offset = lastUpPos,
                                            containerWidth = size.width.toFloat(),
                                            containerHeight = size.height.toFloat()
                                        )
                                    }
                                }
                            }
                    )
                    tapFocusFeedback?.let { feedback ->
                        TapFocusReticle(feedback = feedback)
                    }
                    val showTracking = settings.captureMode == CaptureMode.LIVE &&
                        trackingIsCurrent && liveTracking.hasOverlay
                    TacticalViewfinderCrosshair(showOuterBrackets = !showTracking)
                    if (showTracking) {
                        val lockedRecognition = liveTracking.recognition
                        val accent = lockedRecognition?.let { rarityAccentColor(it.rarityTier) }
                            ?: HudColors.ElectricCyan
                        LiveReticleOverlay(
                            previewBox = liveTracking.previewBox!!,
                            previewFrameAspectRatio = liveTracking.previewFrameAspectRatio,
                            accentColor = accent,
                            bannerTitle = lockedRecognition?.let { formatLiveBannerTitle(it) },
                            isAcquiring = liveTracking.isAcquiring,
                            isScanningPass1 = liveTracking.isScanningPass1,
                            isRefiningPass2 = liveTracking.isRefiningPass2,
                            onBannerClick = if (lockedRecognition != null) {
                                { viewModel.captureOrOpenActiveLiveTrack() }
                            } else {
                                null
                            }
                        )
                    }
                } else {
                    CameraPermissionPrompt(
                        onGrantClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        onPickPhotoClick = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    )
                }
            }

            is ScannerPhase.Analyzing -> {
                CapturedPhotoBackdrop(photoPath = currentPhase.photoPath)
                ScanningRadarOverlay(
                    statusLabel = if (settings.effectiveProvider == RecognitionProvider.DEMO) {
                        "DEMO SCAN // APPRAISING IN ${settings.valuationLocale.marketRegion.code} (${settings.valuationLocale.currency.code})..."
                    } else {
                        "SCANNING // ${settings.valuationLocale.marketRegion.code} MARKET (${settings.valuationLocale.currency.code})..."
                    },
                    onCancelClick = { viewModel.cancelActiveScan() }
                )
            }

            is ScannerPhase.ResultReady -> {
                CapturedPhotoBackdrop(photoPath = currentPhase.photoPath)

                if (currentPhase.isRevaluating) {
                    ScanningRadarOverlay(
                        statusLabel = "RE-APPRAISING // ${settings.valuationLocale.marketRegion.code} • ${settings.valuationLocale.currency.code}...",
                        onCancelClick = { viewModel.cancelActiveScan() }
                    )
                } else if (!isResultCardCollapsed &&
                    currentPhase.recognition.isVehicleDetected &&
                    currentPhase.recognition.boundingBox != null
                ) {
                    val photoAspectRatio = rememberPhotoAspectRatio(currentPhase.photoPath)
                    TargetReticleOverlay(
                        boundingBox = currentPhase.recognition.boundingBox,
                        accentColor = rarityAccentColor(currentPhase.recognition.rarityTier),
                        imageAspectRatio = photoAspectRatio
                    )
                }

                // Bottom gradient scrim for legible HUD contrast (hidden when card is swiped down)
                if (!isResultCardCollapsed) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, HudColors.Obsidian.copy(alpha = 0.92f))
                                )
                            )
                    )
                }
            }

            is ScannerPhase.Error -> {
                CapturedPhotoBackdrop(photoPath = currentPhase.photoPath)
            }
        }

        // 2. Top Layer: Map (if geotagged) + File info ("i") + Close ("X") on ResultReady OR Top HUD Bar
        val currentResultPhase = phase as? ScannerPhase.ResultReady
        if (currentResultPhase != null) {
            val pinLabel = currentResultPhase.recognition.takeIf { it.isVehicleDetected }
                ?.let { "${it.make} ${it.fullModelTitle}".trim() }
            HudTopOverlayActions(
                onInfoClick = { showFileInfoSheet = true },
                onCloseClick = { viewModel.returnToCamera() },
                photoPath = currentResultPhase.photoPath,
                mapPinLabel = pinLabel,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(16.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(128.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(HudColors.Obsidian.copy(alpha = 0.85f), Color.Transparent)
                        )
                    )
            )

            ScannerTopHudBar(
                provider = settings.effectiveProvider,
                captureMode = settings.captureMode,
                localeLabel = settings.valuationLocale.hudBadgeLabel(),
                sightingCount = sightingCount,
                onLocalePillClick = { showLocaleSheet = true },
                onGarageClick = {
                    viewModel.resetLiveTracking()
                    onOpenGarage()
                },
                onSettingsClick = {
                    viewModel.resetLiveTracking()
                    onOpenSettings()
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }

        // 3. Bottom Layer: Shutter Controls OR HUD Overlay Result Card OR Error Card
        when (val currentPhase = phase) {
            is ScannerPhase.CameraReady -> {
                CameraBottomControlBar(
                    captureMode = settings.captureMode,
                    liveTracking = liveTracking,
                    flashMode = flashMode,
                    zoomHud = zoomHud.takeIf { hasCameraPermission },
                    canCapture = hasCameraPermission && currentPreview() != null,
                    onSelectLens = zoom::selectLens,
                    onCancelLiveLock = { viewModel.cancelLiveLock() },
                    onGalleryClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onCaptureClick = ::triggerShutterCapture,
                    onToggleFlash = {
                        viewModel.cycleFlashMode()
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 22.dp)
                )
            }

            is ScannerPhase.Analyzing -> Unit

            is ScannerPhase.ResultReady -> {
                val accent = if (currentPhase.recognition.isVehicleDetected) {
                    rarityAccentColor(currentPhase.recognition.rarityTier)
                } else {
                    HudColors.AmberGold
                }
                val pillLabel = if (currentPhase.recognition.isVehicleDetected) {
                    "${currentPhase.recognition.make} ${currentPhase.recognition.fullModelTitle}"
                } else {
                    "SHOW INFO"
                }

                SwipeableHudCardContainer(
                    isCollapsed = isResultCardCollapsed,
                    onCollapsedChange = { isResultCardCollapsed = it },
                    collapsedPillLabel = pillLabel,
                    accentColor = accent,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    VehicleHudCard(
                        result = currentPhase.recognition,
                        isLogged = currentPhase.loggedSightingId != null,
                        isRevaluating = currentPhase.isRevaluating,
                        onReappraiseClick = { showReappraiseConfirm = true },
                        onChangeMarketClick = { showLocaleSheet = true },
                        onLogManuallyClick = { viewModel.logCurrentSightingManually() },
                        onDeleteLogClick = {
                            if (settings.confirmBeforeDelete) {
                                showMoveToBinConfirm = true
                            } else {
                                viewModel.moveCurrentLoggedSightingToBin()
                            }
                        },
                        onScanNextClick = { viewModel.returnToCamera() }
                    )
                }
            }

            is ScannerPhase.Error -> {
                ScannerErrorCard(
                    message = currentPhase.message,
                    canRetry = currentPhase.photoPath != null,
                    onRetry = { viewModel.revaluateCurrentPhoto() },
                    onRetake = { viewModel.returnToCamera() },
                    onOpenSettings = onOpenSettings,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 20.dp)
                )
            }
        }
    }

    if (showLocaleSheet) {
        MarketLocaleBottomSheet(
            locale = settings.valuationLocale,
            onRegionSelected = viewModel::setMarketRegion,
            onCurrencySelected = viewModel::setMarketCurrency,
            onCoupledChanged = viewModel::setCoupledRegionCurrency,
            onDismiss = { showLocaleSheet = false },
            showRevaluateAction = phase is ScannerPhase.ResultReady,
            onRevaluateClick = { showReappraiseConfirm = true }
        )
    }

    if (showReappraiseConfirm && phase is ScannerPhase.ResultReady) {
        ReappraiseConfirmDialog(
            settings = settings,
            onConfirm = {
                showReappraiseConfirm = false
                viewModel.revaluateCurrentPhoto()
            },
            onDismiss = { showReappraiseConfirm = false }
        )
    }

    val resultPhaseForInfo = phase as? ScannerPhase.ResultReady
    if (showFileInfoSheet && resultPhaseForInfo != null) {
        val pinLabel = resultPhaseForInfo.recognition.takeIf { it.isVehicleDetected }
            ?.let { "${it.make} ${it.fullModelTitle}".trim() }
        PhotoFileInfoBottomSheet(
            photoPath = resultPhaseForInfo.photoPath,
            mapPinLabel = pinLabel,
            capturedAtEpochMs = resultPhaseForInfo.capturedAtEpochMs,
            onDismiss = { showFileInfoSheet = false }
        )
    }

    if (showMoveToBinConfirm && phase is ScannerPhase.ResultReady) {
        MoveToBinConfirmDialog(
            onConfirm = { dontShowAgain ->
                showMoveToBinConfirm = false
                viewModel.moveCurrentLoggedSightingToBin(disableConfirmation = dontShowAgain)
            },
            onDismiss = { showMoveToBinConfirm = false }
        )
    }
}

private data class BoundPreview(
    val camera: Camera,
    val capture: ImageCapture,
    val meteringFactory: MeteringPointFactory
)

@Composable
private fun CameraPreviewLayer(
    flashMode: Int,
    cameraIdToBind: String?,
    zoom: ScannerZoomController,
    liveAnalysisEnabled: Boolean,
    liveTargetHeightPx: Int,
    resolveGeoTag: () -> GeoTag?,
    onLiveFrame: (Bitmap, Float, Int, Long, ImageCaptureExifMetadata) -> Unit,
    onCameraBound: (BoundPreview?) -> Unit,
    onCameraError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestFlashMode by rememberUpdatedState(flashMode)
    val latestResolveGeoTag by rememberUpdatedState(resolveGeoTag)
    val latestOnLiveFrame by rememberUpdatedState(onLiveFrame)
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            analysisExecutor.shutdown()
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
    }
    val targetRotationRef = remember {
        AtomicInteger(previewView.display?.rotation ?: Surface.ROTATION_0)
    }
    val boundCaptureRef = remember { AtomicReference<ImageCapture?>(null) }

    // Track physical device orientation via sensor so landscape photos & live frames get upright
    // orientation even when system Auto-Rotate is turned off.
    DisposableEffect(context) {
        val orientationListener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                val rotation = deviceOrientationDegreesToSurfaceRotation(orientation) ?: return
                targetRotationRef.set(rotation)
                boundCaptureRef.get()?.targetRotation = rotation
            }
        }
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
        onDispose {
            orientationListener.disable()
        }
    }

    var enableVirtualZoom by remember(cameraIdToBind) { mutableStateOf(true) }
    DisposableEffect(
        lifecycleOwner, cameraIdToBind, zoom, liveAnalysisEnabled, liveTargetHeightPx, enableVirtualZoom
    ) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val executor = ContextCompat.getMainExecutor(context)
        var boundProvider: ProcessCameraProvider? = null
        var boundAnalysis: ImageAnalysis? = null
        var virtualZoom: VirtualZoomPreview? = null

        val disposed = AtomicBoolean(false)
        fun fallbackToDirectPreview(error: Throwable) {
            executor.execute {
                if (!disposed.get()) {
                    Log.w("ScannerScreen", "Virtual zoom unavailable, using direct preview", error)
                    enableVirtualZoom = false
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) zoom.reapply()
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        val listener = Runnable {
            if (disposed.get()) return@Runnable
            runCatching {
                val cameraProvider = cameraProviderFuture.get()
                boundProvider = cameraProvider
                val discovered = zoom.system ?: CameraLensDiscovery
                    .discoverBackZoomSystem(context, cameraProvider)
                    .also(zoom::discover)
                val cameraId = cameraIdToBind ?: discovered.defaultLens.cameraId
                val selector = CameraLensDiscovery.selectorForCameraId(cameraId)

                val previewBuilder = Preview.Builder()
                val group = UseCaseGroup.Builder()
                val opticalMetadata = LiveOpticalMetadata()
                val cameraInfo = cameraProvider.getCameraInfo(selector)
                if (enableVirtualZoom && cameraId != null && discovered.minVirtualZoom < discovered.maxVirtualZoom) {
                    val processor = VirtualZoomPreview(::fallbackToDirectPreview)
                    virtualZoom = processor
                    processor.configure(previewBuilder, cameraInfo, opticalMetadata)
                    group.addEffect(processor.effect)
                } else {
                    LiveOpticalMetadata.attachMetadataCallback(previewBuilder, cameraInfo, opticalMetadata)
                }
                val preview = previewBuilder.build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(95)
                    .setFlashMode(latestFlashMode)
                    .setTargetRotation(targetRotationRef.get())
                    .build()
                boundCaptureRef.set(capture)

                cameraProvider.unbindAll()
                group.addUseCase(preview).addUseCase(capture)
                if (liveAnalysisEnabled) {
                    val preferredSize = Size((liveTargetHeightPx * 16) / 9, liveTargetHeightPx)
                    val resolutionSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                preferredSize,
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()

                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setResolutionSelector(resolutionSelector)
                        .build()

                    analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        val version = zoom.analysisVersion(SystemClock.uptimeMillis())
                        if (disposed.get() || version == null) {
                            imageProxy.close()
                            return@setAnalyzer
                        }
                        val rawBitmap = try {
                            imageProxy.toBitmap()
                        } catch (_: Exception) {
                            imageProxy.close()
                            return@setAnalyzer
                        }
                        val sensorToDisplayDeg = imageProxy.imageInfo.rotationDegrees
                        val rawW = imageProxy.width
                        val rawH = imageProxy.height
                        imageProxy.close()

                        val displayRotation = previewView.display?.rotation ?: Surface.ROTATION_0
                        val physicalRotation = targetRotationRef.get()
                        val displayToPhysicalDeg = relativePhysicalRotationDegrees(
                            displayRotation = displayRotation,
                            physicalTargetRotation = physicalRotation
                        )
                        val totalRotationDeg = (sensorToDisplayDeg + displayToPhysicalDeg) % 360
                        val rotationToPreviewDeg = (360 - displayToPhysicalDeg) % 360

                        val previewAspectRatio = if (sensorToDisplayDeg == 90 || sensorToDisplayDeg == 270) {
                            rawH.toFloat() / rawW.coerceAtLeast(1).toFloat()
                        } else {
                            rawW.toFloat() / rawH.coerceAtLeast(1).toFloat()
                        }

                        val uprightBitmap = if (totalRotationDeg != 0) {
                            val matrix = Matrix().apply { postRotate(totalRotationDeg.toFloat()) }
                            try {
                                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
                            } finally {
                                rawBitmap.recycle()
                            }
                        } else {
                            rawBitmap
                        }

                        if (disposed.get() || zoom.analysisVersion(SystemClock.uptimeMillis()) != version) {
                            uprightBitmap.recycle()
                        } else {
                            val exifMetadata = opticalMetadata.snapshot(
                                capturedAtEpochMs = System.currentTimeMillis(),
                                activeLens = zoom.activeLens,
                                geoTag = latestResolveGeoTag()
                            )
                            latestOnLiveFrame(
                                uprightBitmap,
                                previewAspectRatio,
                                rotationToPreviewDeg,
                                version,
                                exifMetadata
                            )
                        }
                    }
                    boundAnalysis = analysis

                    group.addUseCase(analysis)
                }

                val camera = cameraProvider.bindToLifecycle(lifecycleOwner, selector, group.build())
                val range = camera.cameraInfo.zoomState.value?.let { it.minZoomRatio..it.maxZoomRatio }
                zoom.bind(cameraId, range, preview = { virtualZoom?.setTarget(it) }) { ratio ->
                    camera.cameraControl.setZoomRatio(ratio)
                }
                onCameraBound(BoundPreview(camera, capture, previewView.meteringPointFactory))
            }.onFailure { error ->
                if (virtualZoom != null) {
                    fallbackToDirectPreview(error)
                } else if (cameraIdToBind != null) {
                    Log.e("ScannerScreen", "Failed to bind camera $cameraIdToBind", error)
                    zoom.selectDefaultLens()
                } else {
                    Log.e("ScannerScreen", "Failed to bind default camera", error)
                    onCameraError("Unable to start the camera. Please try again.")
                }
            }
        }

        cameraProviderFuture.addListener(listener, executor)

        onDispose {
            disposed.set(true)
            lifecycleOwner.lifecycle.removeObserver(observer)
            zoom.unbind()
            onCameraBound(null)
            boundAnalysis?.clearAnalyzer()
            boundCaptureRef.set(null)
            boundProvider?.unbindAll()
            virtualZoom?.close()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier
    )
}

@Composable
private fun CapturedPhotoBackdrop(photoPath: String?) {
    VehiclePhotoBackdrop(
        photoPath = photoPath,
        contentDescription = "Captured vehicle photo"
    )
}

@Composable
private fun TacticalViewfinderCrosshair(showOuterBrackets: Boolean = true) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h * 0.47f
        val frameW = w * 0.78f
        val frameH = h * 0.36f
        val left = cx - frameW / 2f
        val right = cx + frameW / 2f
        val top = cy - frameH / 2f
        val bottom = cy + frameH / 2f
        val len = 34f
        val color = Color.White.copy(alpha = 0.55f)
        val accent = HudColors.CashEmerald.copy(alpha = 0.75f)

        if (showOuterBrackets) {
            // Corner brackets
            drawLine(color, Offset(left, top), Offset(left + len, top), 3f, StrokeCap.Square)
            drawLine(color, Offset(left, top), Offset(left, top + len), 3f, StrokeCap.Square)

            drawLine(color, Offset(right, top), Offset(right - len, top), 3f, StrokeCap.Square)
            drawLine(color, Offset(right, top), Offset(right, top + len), 3f, StrokeCap.Square)

            drawLine(color, Offset(left, bottom), Offset(left + len, bottom), 3f, StrokeCap.Square)
            drawLine(color, Offset(left, bottom), Offset(left, bottom - len), 3f, StrokeCap.Square)

            drawLine(color, Offset(right, bottom), Offset(right - len, bottom), 3f, StrokeCap.Square)
            drawLine(color, Offset(right, bottom), Offset(right, bottom - len), 3f, StrokeCap.Square)
        }

        // Center micro-reticle
        drawLine(accent, Offset(cx - 12f, cy), Offset(cx - 4f, cy), 2.5f)
        drawLine(accent, Offset(cx + 4f, cy), Offset(cx + 12f, cy), 2.5f)
        drawLine(accent, Offset(cx, cy - 12f), Offset(cx, cy - 4f), 2.5f)
        drawLine(accent, Offset(cx, cy + 4f), Offset(cx, cy + 12f), 2.5f)
    }
}

@Composable
private fun ScannerTopHudBar(
    provider: RecognitionProvider,
    captureMode: CaptureMode,
    localeLabel: String,
    sightingCount: Int,
    onLocalePillClick: () -> Unit,
    onGarageClick: () -> Unit,
    onSettingsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val livePulse = rememberInfiniteTransition(label = "liveIndicatorPulse")
    val liveDotAlpha by livePulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "liveDotAlpha"
    )

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left: Brand + Provider Mode Badge
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            if (provider.isLiveCloud) HudColors.CashEmerald else HudColors.AmberGold,
                            RoundedCornerShape(2.dp)
                        )
                )
                Text(
                    text = "WAiNK_irl",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = AntonDisplayFont,
                        fontWeight = FontWeight.Normal,
                        fontSize = 18.sp,
                        letterSpacing = 0.6.sp
                    ),
                    color = HudColors.TextPrimary
                )
            }
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(
                    0.8.dp,
                    if (provider.isLiveCloud) HudColors.CashEmerald.copy(alpha = 0.55f)
                    else HudColors.AmberGold.copy(alpha = 0.65f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (captureMode == CaptureMode.LIVE) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    (if (provider.isLiveCloud) HudColors.CashEmerald else HudColors.AmberGold)
                                        .copy(alpha = liveDotAlpha)
                                )
                        )
                    }
                    Text(
                        text = if (captureMode == CaptureMode.LIVE) "LIVE • ${provider.badgeLabel}" else provider.badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (provider.isLiveCloud) HudColors.CashEmerald else HudColors.AmberGold
                    )
                }
            }
        }

        // Right: Market/Currency quick pill + Garage + Settings
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                modifier = Modifier.clickable(onClick = onLocalePillClick),
                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.CashEmerald.copy(alpha = 0.6f))
            ) {
                Text(
                    text = localeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = HudColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }

            // Garage Log Button with sighting count badge
            Surface(
                modifier = Modifier.clickable(onClick = onGarageClick),
                shape = RoundedCornerShape(8.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.HairlineBorder)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Garage,
                        contentDescription = "Sighting Log",
                        tint = HudColors.TextPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = sightingCount.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        color = HudColors.CashEmerald
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.HairlineBorder)
            ) {
                IconButton(
                    onClick = onSettingsClick,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Settings",
                        tint = HudColors.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraBottomControlBar(
    captureMode: CaptureMode,
    liveTracking: LiveTrackingUiState,
    flashMode: CameraFlashMode,
    zoomHud: ZoomHud?,
    canCapture: Boolean,
    onSelectLens: (CameraLensOption) -> Unit,
    onCancelLiveLock: () -> Unit,
    onGalleryClick: () -> Unit,
    onCaptureClick: () -> Unit,
    onToggleFlash: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLiveMode = captureMode == CaptureMode.LIVE
    val lockedRecognition = if (isLiveMode) liveTracking.recognition else null
    val isLiveScanning = isLiveMode && liveTracking.isScanningPass1 && lockedRecognition == null

    val targetRingColor = when {
        !canCapture -> HudColors.TextMuted
        !isLiveMode -> HudColors.CashEmerald
        lockedRecognition != null -> rarityAccentColor(lockedRecognition.rarityTier)
        isLiveScanning -> HudColors.ElectricCyan
        else -> HudColors.HairlineBorder
    }
    val targetInnerColor = when {
        !canCapture -> HudColors.TextMuted
        !isLiveMode -> HudColors.TextPrimary
        lockedRecognition != null -> rarityAccentColor(lockedRecognition.rarityTier).copy(alpha = 0.22f)
        isLiveScanning -> HudColors.ElectricCyan.copy(alpha = 0.14f)
        else -> HudColors.SurfaceDark.copy(alpha = 0.78f)
    }
    val targetIconTint = when {
        !canCapture -> HudColors.Obsidian
        !isLiveMode -> HudColors.Obsidian
        lockedRecognition != null -> rarityAccentColor(lockedRecognition.rarityTier)
        isLiveScanning -> HudColors.ElectricCyan
        else -> HudColors.TextSecondary
    }

    val ringColor by animateColorAsState(targetValue = targetRingColor, animationSpec = tween(220), label = "shutterRing")
    val innerColor by animateColorAsState(targetValue = targetInnerColor, animationSpec = tween(220), label = "shutterInner")
    val iconTint by animateColorAsState(targetValue = targetIconTint, animationSpec = tween(220), label = "shutterIcon")

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (zoomHud != null) {
            CameraLensSwitcherBar(
                zoomHud = zoomHud,
                showCancelLockSlot = isLiveMode,
                canCancelLiveLock = isLiveMode && liveTracking.hasOverlay,
                onSelectLens = onSelectLens,
                onCancelLiveLock = onCancelLiveLock
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            // Gallery Import (handy for testing existing vehicle photos)
            Surface(
                modifier = Modifier
                    .size(52.dp)
                    .clickable(onClick = onGalleryClick),
                shape = CutCornerShape(10.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.HairlineBorder)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = "Pick photo from gallery",
                        tint = HudColors.TextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            // Tactical Shutter Button:
            // - Photo mode: solid high-emphasis primary shutter.
            // - Live mode (idle/scanning): recessed translucent glass button (optional manual snap).
            // - Live mode (locked): lights up with the vehicle's rarity ring to capture best frame & inspect.
            Box(
                modifier = Modifier
                    .size(if (isLiveMode) 74.dp else 80.dp)
                    .clip(CircleShape)
                    .background(HudColors.GlassBackdrop)
                    .border(
                        width = if (!isLiveMode || lockedRecognition != null) 3.dp else 2.dp,
                        color = ringColor,
                        shape = CircleShape
                    )
                    .clickable(enabled = canCapture, onClick = onCaptureClick),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(if (isLiveMode) 56.dp else 62.dp)
                        .clip(CircleShape)
                        .background(innerColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CameraAlt,
                        contentDescription = when {
                            !isLiveMode -> "Capture vehicle photo"
                            lockedRecognition != null -> "Capture best frame & inspect"
                            else -> "Manual photo snap"
                        },
                        tint = iconTint,
                        modifier = Modifier.size(if (isLiveMode) 24.dp else 28.dp)
                    )
                }
            }

            // Flash Toggle (persisted in SettingsRepository)
            Surface(
                modifier = Modifier
                    .size(52.dp)
                    .clickable(onClick = onToggleFlash),
                shape = CutCornerShape(10.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(
                    1.dp,
                    if (flashMode == CameraFlashMode.ON) HudColors.AmberGold.copy(alpha = 0.7f)
                    else HudColors.HairlineBorder
                )
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when (flashMode) {
                            CameraFlashMode.ON -> Icons.Default.FlashOn
                            CameraFlashMode.OFF -> Icons.Default.FlashOff
                            CameraFlashMode.AUTO -> Icons.Default.FlashAuto
                        },
                        contentDescription = "Toggle flash (${flashMode.wireValue})",
                        tint = if (flashMode == CameraFlashMode.ON) HudColors.AmberGold else HudColors.TextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraLensSwitcherBar(
    zoomHud: ZoomHud,
    showCancelLockSlot: Boolean,
    canCancelLiveLock: Boolean,
    onSelectLens: (CameraLensOption) -> Unit,
    onCancelLiveLock: () -> Unit
) {
    val lenses = zoomHud.system.lenses
    val currentZoom = zoomHud.tenths / 10f
    val currentLabel = CameraLensResolver.formatZoomLabel(currentZoom)
    val isStandardLensZoom = lenses.any { (it.virtualZoomFactor * 10f).roundToInt() == zoomHud.tenths }
    var lastNonStandardLabel by remember { mutableStateOf(currentLabel) }
    if (!isStandardLensZoom) {
        lastNonStandardLabel = currentLabel
    }
    val displayedLabel = if (isStandardLensZoom) lastNonStandardLabel else currentLabel
    val density = LocalDensity.current
    val rowPaddingPx = with(density) { 6.dp.toPx() }
    val singleLensTravelPx = with(density) { 48.dp.toPx() }
    val indicatorGapPx = with(density) { 4.dp.roundToPx() }

    val measuredCenters = remember(lenses) {
        mutableStateListOf<Float>().apply { repeat(lenses.size) { add(-1f) } }
    }
    var barWidthPx by remember { mutableFloatStateOf(0f) }
    val allMeasured = measuredCenters.size == lenses.size && measuredCenters.all { it >= 0f }

    val targetCenterPx = if (barWidthPx > 0f && allMeasured) {
        CameraLensResolver.computeZoomIndicatorCenterPx(
            currentZoom = currentZoom,
            system = zoomHud.system,
            pillCentersPx = measuredCenters,
            barWidthPx = barWidthPx,
            singleLensTravelPx = singleLensTravelPx
        )
    } else {
        0f
    }

    val indicatorCenter = remember { Animatable(0f) }
    var hasInitializedIndicator by remember(lenses) { mutableStateOf(false) }
    val showReadout = hasInitializedIndicator && !isStandardLensZoom
    val readoutAlpha by animateFloatAsState(
        targetValue = if (showReadout) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (showReadout) 100 else 250,
            easing = if (showReadout) EaseOut else EaseIn
        ),
        label = "zoomReadoutAlpha"
    )
    LaunchedEffect(targetCenterPx, barWidthPx, allMeasured, isStandardLensZoom, readoutAlpha == 0f) {
        if (barWidthPx <= 0f || !allMeasured) return@LaunchedEffect
        if (!hasInitializedIndicator) {
            indicatorCenter.snapTo(targetCenterPx)
            hasInitializedIndicator = true
        } else if (isStandardLensZoom) {
            // Fade the previous non-standard readout out in place; once invisible, park at the
            // active lens stop so the next pinch slides smoothly out from that pill.
            if (readoutAlpha == 0f) {
                indicatorCenter.snapTo(targetCenterPx)
            }
        } else {
            indicatorCenter.animateTo(
                targetValue = targetCenterPx,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = 1200f
                )
            )
        }
    }

    Row(
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Layout(
            content = {
                // Sliding current zoom readout directly above the lens pills (shown only off standard stops)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.alpha(readoutAlpha)
                ) {
                    Surface(
                        shape = RoundedCornerShape(5.dp),
                        color = HudColors.GlassBackdrop,
                        border = BorderStroke(1.dp, HudColors.CashEmerald.copy(alpha = 0.72f))
                    ) {
                        Text(
                            text = displayedLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = HudColors.CashEmerald,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                    Canvas(modifier = Modifier.size(width = 8.dp, height = 4.dp)) {
                        val pointer = Path().apply {
                            moveTo(0f, 0f)
                            lineTo(size.width, 0f)
                            lineTo(size.width / 2f, size.height)
                            close()
                        }
                        drawPath(pointer, color = HudColors.CashEmerald.copy(alpha = 0.85f))
                    }
                }

                // Fixed optical lens selection pills (labels stay intact while zooming)
                Surface(
                    modifier = Modifier.onSizeChanged { barWidthPx = it.width.toFloat() },
                    shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
                    color = HudColors.GlassBackdrop,
                    border = BorderStroke(1.dp, HudColors.HairlineBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        lenses.forEachIndexed { index, lens ->
                            val isSelected = lens.id == zoomHud.lens.id
                            Surface(
                                modifier = Modifier
                                    .onPlaced { coords ->
                                        val center = rowPaddingPx + coords.positionInParent().x + coords.size.width / 2f
                                        if (index < measuredCenters.size && abs(measuredCenters[index] - center) > 0.5f) {
                                            measuredCenters[index] = center
                                        }
                                    }
                                    .clickable { onSelectLens(lens) },
                                shape = RoundedCornerShape(6.dp),
                                color = if (isSelected) HudColors.CashEmerald.copy(alpha = 0.22f) else Color.Transparent,
                                border = if (isSelected) BorderStroke(1.dp, HudColors.CashEmerald) else null
                            ) {
                                Text(
                                    text = lens.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isSelected) HudColors.CashEmerald else HudColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }
        ) { measurables, constraints ->
            val pillsPlaceable = measurables[1].measure(constraints)
            val readoutPlaceable = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
            val totalHeight = readoutPlaceable.height + indicatorGapPx + pillsPlaceable.height
            layout(pillsPlaceable.width, totalHeight) {
                val centerX = if (hasInitializedIndicator) indicatorCenter.value else pillsPlaceable.width / 2f
                readoutPlaceable.placeRelative(
                    x = (centerX - readoutPlaceable.width / 2f).roundToInt(),
                    y = 0
                )
                pillsPlaceable.placeRelative(
                    x = 0,
                    y = readoutPlaceable.height + indicatorGapPx
                )
            }
        }

        if (showCancelLockSlot) {
            val borderColor by animateColorAsState(
                targetValue = if (canCancelLiveLock) {
                    HudColors.AlertCrimson.copy(alpha = 0.85f)
                } else {
                    HudColors.HairlineBorder.copy(alpha = 0.55f)
                },
                animationSpec = tween(180),
                label = "cancelLockBorder"
            )
            val iconTint by animateColorAsState(
                targetValue = if (canCancelLiveLock) {
                    HudColors.AlertCrimson
                } else {
                    HudColors.TextMuted.copy(alpha = 0.40f)
                },
                animationSpec = tween(180),
                label = "cancelLockTint"
            )
            Surface(
                modifier = Modifier
                    .size(36.dp)
                    .clickable(enabled = canCancelLiveLock, onClick = onCancelLiveLock),
                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                color = if (canCancelLiveLock) {
                    HudColors.AlertCrimson.copy(alpha = 0.14f)
                } else {
                    HudColors.GlassBackdrop
                },
                border = BorderStroke(1.dp, borderColor)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Cancel vehicle lock-on",
                        tint = iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

private data class TapFocusFeedback(
    val position: Offset,
    val isSmartVehicleLock: Boolean,
    val timestampMs: Long
)

/**
 * Brief tactical corner-bracket focus pulse rendered at the tapped viewfinder location.
 */
@Composable
private fun TapFocusReticle(feedback: TapFocusFeedback) {
    val scale = remember(feedback.timestampMs) { Animatable(1.38f) }
    val alpha = remember(feedback.timestampMs) { Animatable(1f) }

    LaunchedEffect(feedback.timestampMs) {
        scale.animateTo(1.0f, animationSpec = tween(durationMillis = 170))
        delay(520L)
        alpha.animateTo(0f, animationSpec = tween(durationMillis = 240))
    }

    val color = (if (feedback.isSmartVehicleLock) HudColors.ElectricCyan else HudColors.CashEmerald)
        .copy(alpha = alpha.value)
    val shadow = Color.Black.copy(alpha = 0.45f * alpha.value)

    Canvas(modifier = Modifier.fillMaxSize()) {
        val half = 26.dp.toPx() * scale.value
        val len = half * 0.45f
        val stroke = 2.5.dp.toPx()
        val cx = feedback.position.x
        val cy = feedback.position.y
        val left = cx - half
        val right = cx + half
        val top = cy - half
        val bottom = cy + half

        fun drawCorner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(shadow, Offset(x, y), Offset(x + dx, y), stroke + 2f, StrokeCap.Square)
            drawLine(shadow, Offset(x, y), Offset(x, y + dy), stroke + 2f, StrokeCap.Square)
            drawLine(color, Offset(x, y), Offset(x + dx, y), stroke, StrokeCap.Square)
            drawLine(color, Offset(x, y), Offset(x, y + dy), stroke, StrokeCap.Square)
        }

        drawCorner(left, top, len, len)
        drawCorner(right, top, -len, len)
        drawCorner(left, bottom, len, -len)
        drawCorner(right, bottom, -len, -len)
    }
}

@Composable
private fun CameraPermissionPrompt(
    onGrantClick: () -> Unit,
    onPickPhotoClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HudColors.Obsidian)
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = CutCornerShape(topStart = 16.dp, bottomEnd = 16.dp),
            color = HudColors.SurfaceDark,
            border = BorderStroke(1.dp, HudColors.CashEmerald.copy(alpha = 0.55f))
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CameraAlt,
                    contentDescription = null,
                    tint = HudColors.CashEmerald,
                    modifier = Modifier.size(38.dp)
                )
                Text(
                    text = "CAMERA ACCESS REQUIRED",
                    style = MaterialTheme.typography.headlineSmall,
                    color = HudColors.TextPrimary,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Grant camera permission to scan any vehicle in WAiNK_irl, or import an existing photo from your gallery.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = HudColors.TextSecondary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onGrantClick,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HudColors.CashEmerald,
                        contentColor = HudColors.Obsidian
                    ),
                    shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                ) {
                    Text("ENABLE CAMERA", style = MaterialTheme.typography.labelLarge)
                }
                OutlinedButton(
                    onClick = onPickPhotoClick,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, HudColors.ElectricCyan.copy(alpha = 0.6f)),
                    shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = null,
                        tint = HudColors.ElectricCyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "TEST WITH GALLERY PHOTO",
                        style = MaterialTheme.typography.labelLarge,
                        color = HudColors.ElectricCyan
                    )
                }
            }
        }
    }
}

@Composable
private fun ScannerErrorCard(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onRetake: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = CutCornerShape(topStart = 16.dp, bottomEnd = 16.dp),
        color = HudColors.GlassBackdrop,
        border = BorderStroke(1.2.dp, HudColors.AlertCrimson.copy(alpha = 0.75f))
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = HudColors.AlertCrimson,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "SCAN INTERRUPTED",
                    style = MaterialTheme.typography.labelLarge,
                    color = HudColors.AlertCrimson
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = HudColors.TextPrimary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenSettings,
                    border = BorderStroke(1.dp, HudColors.HairlineBorder),
                    shape = CutCornerShape(6.dp)
                ) {
                    Text("SETTINGS", style = MaterialTheme.typography.labelLarge, color = HudColors.TextPrimary)
                }
                if (canRetry) {
                    OutlinedButton(
                        onClick = onRetry,
                        border = BorderStroke(1.dp, HudColors.ElectricCyan.copy(alpha = 0.65f)),
                        shape = CutCornerShape(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = HudColors.ElectricCyan,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("RETRY", style = MaterialTheme.typography.labelLarge, color = HudColors.ElectricCyan)
                    }
                }
                Button(
                    onClick = onRetake,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HudColors.CashEmerald,
                        contentColor = HudColors.Obsidian
                    ),
                    shape = CutCornerShape(6.dp)
                ) {
                    Text("RETAKE", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
