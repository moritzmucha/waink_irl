package com.waink.irl.ui.scanner

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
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
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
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
import com.waink.irl.data.preferences.CameraFlashMode
import com.waink.irl.data.preferences.CaptureMode
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.ui.components.LiveReticleOverlay
import com.waink.irl.ui.components.ScanningRadarOverlay
import com.waink.irl.ui.components.TargetReticleOverlay
import com.waink.irl.ui.components.VehicleHudCard
import com.waink.irl.ui.components.HudCloseButton
import com.waink.irl.ui.components.MarketLocaleBottomSheet
import com.waink.irl.ui.components.MoveToBinConfirmDialog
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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

    val flashMode = settings.cameraFlashMode
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var previewMeteringFactory by remember { mutableStateOf<MeteringPointFactory?>(null) }
    var tapFocusFeedback by remember { mutableStateOf<TapFocusFeedback?>(null) }
    var zoomSystem by remember { mutableStateOf(CameraZoomSystem.FALLBACK_SINGLE_LENS) }
    var activeLens by remember { mutableStateOf(CameraZoomSystem.FALLBACK_SINGLE_LENS.defaultLens) }
    var boundCameraId by remember { mutableStateOf<String?>(null) }
    var virtualZoom by remember { mutableFloatStateOf(1.0f) }
    var targetNativeZoom by remember { mutableFloatStateOf(1.0f) }
    var lastNotifiedLiveZoom by remember { mutableFloatStateOf(1.0f) }
    var showLocaleSheet by remember { mutableStateOf(false) }
    var showReappraiseConfirm by remember { mutableStateOf(false) }
    var showMoveToBinConfirm by remember { mutableStateOf(false) }
    var isResultCardCollapsed by remember { mutableStateOf(false) }

    LaunchedEffect(phase) {
        if (phase !is ScannerPhase.ResultReady) {
            isResultCardCollapsed = false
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

    var hasDiscoveredLenses by remember { mutableStateOf(false) }

    // Keep ImageCapture flash mode synced with persisted preference
    LaunchedEffect(imageCapture, flashMode) {
        imageCapture?.flashMode = flashMode.toCameraXFlashMode()
    }

    // Apply zoom ratio whenever the bound camera or desired native zoom changes
    LaunchedEffect(boundCamera, targetNativeZoom) {
        val cam = boundCamera ?: return@LaunchedEffect
        val range = cam.cameraInfo.zoomState.value
        val clamped = if (range != null) {
            targetNativeZoom.coerceIn(range.minZoomRatio, range.maxZoomRatio)
        } else {
            targetNativeZoom
        }
        cam.cameraControl.setZoomRatio(clamped)
    }

    fun applyCameraBindingIfNeeded(targetCameraId: String?) {
        val effectiveCurrentId = boundCameraId ?: zoomSystem.primaryCameraId
        if (targetCameraId != effectiveCurrentId) {
            boundCameraId = targetCameraId
        }
    }

    fun selectLens(lens: CameraLensOption) {
        val changed = lens.id != activeLens.id || abs(virtualZoom - lens.virtualZoomFactor) >= 0.15f
        activeLens = lens
        virtualZoom = lens.virtualZoomFactor
        targetNativeZoom = lens.targetNativeZoomRatio
        lastNotifiedLiveZoom = lens.virtualZoomFactor
        applyCameraBindingIfNeeded(lens.cameraId)
        if (changed) {
            viewModel.onLensOrZoomChanged()
        }
    }

    val latestZoomSystem by rememberUpdatedState(zoomSystem)
    val latestActiveLens by rememberUpdatedState(activeLens)
    val latestVirtualZoom by rememberUpdatedState(virtualZoom)
    val latestNotifiedLiveZoom by rememberUpdatedState(lastNotifiedLiveZoom)
    val latestBoundCameraId by rememberUpdatedState(boundCameraId)
    val latestPhase by rememberUpdatedState(phase)
    val latestCaptureMode by rememberUpdatedState(settings.captureMode)
    val latestImageCapture by rememberUpdatedState(imageCapture)
    val latestBoundCamera by rememberUpdatedState(boundCamera)
    val latestMeteringFactory by rememberUpdatedState(previewMeteringFactory)
    val latestHasCameraPermission by rememberUpdatedState(hasCameraPermission)

    fun triggerShutterCapture() {
        if (!latestHasCameraPermission || latestPhase !is ScannerPhase.CameraReady) return
        if (latestCaptureMode == CaptureMode.LIVE && viewModel.captureOrOpenActiveLiveTrack()) {
            return
        }
        val capture = latestImageCapture ?: return
        val tempFile = File(context.cacheDir, "capture_${System.currentTimeMillis()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    viewModel.onPhotoFileCaptured(tempFile)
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
        val camera = latestBoundCamera ?: return false
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.50f, 0.47f)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        camera.cameraControl.startFocusAndMetering(action)
        return true
    }

    fun triggerTapFocus(offset: Offset, containerWidth: Float, containerHeight: Float) {
        if (!latestHasCameraPermission || latestPhase !is ScannerPhase.CameraReady) return
        val camera = latestBoundCamera
        if (camera != null && containerWidth > 0f && containerHeight > 0f) {
            val point = latestMeteringFactory?.createPoint(offset.x, offset.y)
                ?: SurfaceOrientedMeteringPointFactory(containerWidth, containerHeight)
                    .createPoint(offset.x, offset.y)
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            )
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            camera.cameraControl.startFocusAndMetering(action)
        }
        val switchedToVehicle = if (latestCaptureMode == CaptureMode.LIVE) {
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
                        cameraIdToBind = boundCameraId,
                        initialNativeZoomRatio = targetNativeZoom,
                        liveAnalysisEnabled = settings.captureMode == CaptureMode.LIVE,
                        liveTargetHeightPx = settings.latencyProfile.liveStreamTargetHeightPx,
                        onLiveFrame = { uprightBitmap, previewAspectRatio, rotationToPreviewDeg ->
                            viewModel.processLiveAnalysisFrame(
                                uprightBitmap = uprightBitmap,
                                previewFrameAspectRatio = previewAspectRatio,
                                rotationToPreviewDegrees = rotationToPreviewDeg
                            )
                        },
                        onZoomSystemDiscovered = { discovered ->
                            if (!hasDiscoveredLenses) {
                                hasDiscoveredLenses = true
                                zoomSystem = discovered
                                val def = discovered.defaultLens
                                activeLens = def
                                virtualZoom = def.virtualZoomFactor
                                targetNativeZoom = def.targetNativeZoomRatio
                                lastNotifiedLiveZoom = def.virtualZoomFactor
                            }
                        },
                        onCameraBound = { camera, capture, meteringFactory ->
                            boundCamera = camera
                            imageCapture = capture
                            previewMeteringFactory = meteringFactory
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    // Pinch-to-zoom & tap-to-focus / smart tap-to-switch layer above PreviewView
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTransformGestures { _, _, zoomChange, _ ->
                                    if (zoomChange == 1f) return@detectTransformGestures
                                    val system = latestZoomSystem
                                    val desired = latestVirtualZoom * zoomChange
                                    val resolved = CameraLensResolver.resolveZoom(
                                        system = system,
                                        currentLens = latestActiveLens,
                                        desiredVirtualZoom = desired
                                    )
                                    virtualZoom = resolved.displayVirtualZoom
                                    activeLens = resolved.activeLens
                                    targetNativeZoom = resolved.nativeZoomRatio

                                    val effectiveCurrentId = latestBoundCameraId ?: system.primaryCameraId
                                    val cameraSwitched = resolved.cameraIdToBind != effectiveCurrentId
                                    if (cameraSwitched) {
                                        boundCameraId = resolved.cameraIdToBind
                                    } else {
                                        boundCamera?.cameraControl?.setZoomRatio(resolved.nativeZoomRatio)
                                    }

                                    val prevNotified = latestNotifiedLiveZoom.coerceAtLeast(0.1f)
                                    val zoomShiftRatio = max(resolved.displayVirtualZoom, prevNotified) /
                                        min(resolved.displayVirtualZoom, prevNotified).coerceAtLeast(0.1f)
                                    if (cameraSwitched || zoomShiftRatio >= 1.30f) {
                                        lastNotifiedLiveZoom = resolved.displayVirtualZoom
                                        viewModel.onLensOrZoomChanged()
                                    }
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures { offset ->
                                    triggerTapFocus(
                                        offset = offset,
                                        containerWidth = size.width.toFloat(),
                                        containerHeight = size.height.toFloat()
                                    )
                                }
                            }
                    )
                    tapFocusFeedback?.let { feedback ->
                        TapFocusReticle(feedback = feedback)
                    }
                    TacticalViewfinderCrosshair(
                        showOuterBrackets = !(settings.captureMode == CaptureMode.LIVE && liveTracking.hasOverlay)
                    )
                    if (settings.captureMode == CaptureMode.LIVE && liveTracking.hasOverlay) {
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

        // 2. Top Layer: Close ("X") button on ResultReady (matching Garage viewer) OR Top HUD Bar
        if (phase is ScannerPhase.ResultReady) {
            HudCloseButton(
                onClick = { viewModel.returnToCamera() },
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
                    zoomSystem = zoomSystem,
                    activeLens = activeLens,
                    currentVirtualZoom = virtualZoom,
                    canCapture = hasCameraPermission && imageCapture != null,
                    onSelectLens = ::selectLens,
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

@Composable
private fun CameraPreviewLayer(
    flashMode: Int,
    cameraIdToBind: String?,
    initialNativeZoomRatio: Float,
    liveAnalysisEnabled: Boolean,
    liveTargetHeightPx: Int,
    onLiveFrame: (uprightBitmap: Bitmap, previewAspectRatio: Float, rotationToPreviewDegrees: Int) -> Unit,
    onZoomSystemDiscovered: (CameraZoomSystem) -> Unit,
    onCameraBound: (Camera, ImageCapture, MeteringPointFactory) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestFlashMode by rememberUpdatedState(flashMode)
    val latestInitialZoom by rememberUpdatedState(initialNativeZoomRatio)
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
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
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

    DisposableEffect(lifecycleOwner, cameraIdToBind, liveAnalysisEnabled, liveTargetHeightPx) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val executor = ContextCompat.getMainExecutor(context)
        var boundProvider: ProcessCameraProvider? = null
        var boundAnalysis: ImageAnalysis? = null

        val listener = Runnable {
            runCatching {
                val cameraProvider = cameraProviderFuture.get()
                boundProvider = cameraProvider

                val discovered = CameraLensDiscovery.discoverBackZoomSystem(context, cameraProvider)
                onZoomSystemDiscovered(discovered)

                val selector = CameraLensDiscovery.selectorForCameraId(
                    cameraIdToBind ?: discovered.defaultLens.cameraId
                )

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(latestFlashMode)
                    .setTargetRotation(targetRotationRef.get())
                    .build()
                boundCaptureRef.set(capture)

                cameraProvider.unbindAll()
                val camera = if (liveAnalysisEnabled) {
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

                        latestOnLiveFrame(uprightBitmap, previewAspectRatio, rotationToPreviewDeg)
                    }
                    boundAnalysis = analysis

                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        selector,
                        preview,
                        capture,
                        analysis
                    )
                } else {
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        selector,
                        preview,
                        capture
                    )
                }

                val range = camera.cameraInfo.zoomState.value
                val clamped = if (range != null) {
                    latestInitialZoom.coerceIn(range.minZoomRatio, range.maxZoomRatio)
                } else {
                    latestInitialZoom
                }
                camera.cameraControl.setZoomRatio(clamped)
                onCameraBound(camera, capture, previewView.meteringPointFactory)
            }
        }

        cameraProviderFuture.addListener(listener, executor)

        onDispose {
            boundAnalysis?.clearAnalyzer()
            boundCaptureRef.set(null)
            boundProvider?.unbindAll()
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
    zoomSystem: CameraZoomSystem,
    activeLens: CameraLensOption,
    currentVirtualZoom: Float,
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
        if (canCapture && zoomSystem.lenses.isNotEmpty()) {
            CameraLensSwitcherBar(
                lenses = zoomSystem.lenses,
                activeLens = activeLens,
                currentVirtualZoom = currentVirtualZoom,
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
    lenses: List<CameraLensOption>,
    activeLens: CameraLensOption,
    currentVirtualZoom: Float,
    showCancelLockSlot: Boolean,
    canCancelLiveLock: Boolean,
    onSelectLens: (CameraLensOption) -> Unit,
    onCancelLiveLock: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
            color = HudColors.GlassBackdrop,
            border = BorderStroke(1.dp, HudColors.HairlineBorder)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                lenses.forEach { lens ->
                    val isSelected = lens.id == activeLens.id
                    val displayLabel = if (isSelected && abs(currentVirtualZoom - lens.virtualZoomFactor) >= 0.08f) {
                        CameraLensResolver.formatZoomLabel(currentVirtualZoom)
                    } else {
                        lens.label
                    }
                    Surface(
                        modifier = Modifier.clickable { onSelectLens(lens) },
                        shape = RoundedCornerShape(6.dp),
                        color = if (isSelected) HudColors.CashEmerald.copy(alpha = 0.22f) else Color.Transparent,
                        border = if (isSelected) BorderStroke(1.dp, HudColors.CashEmerald) else null
                    ) {
                        Text(
                            text = displayLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) HudColors.CashEmerald else HudColors.TextSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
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
