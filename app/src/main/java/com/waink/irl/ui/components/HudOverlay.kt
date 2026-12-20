package com.waink.irl.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Commute
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsBoat
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.exifinterface.media.ExifInterface
import coil.compose.AsyncImage
import java.io.File
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.domain.model.VehicleRecognitionResult
import com.waink.irl.domain.model.VehicleType
import com.waink.irl.ui.theme.AntonDisplayFont
import com.waink.irl.ui.theme.HudColors
import com.waink.irl.ui.theme.rarityAccentColor
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

fun vehicleTypeIcon(type: VehicleType): androidx.compose.ui.graphics.vector.ImageVector = when (type) {
    VehicleType.CAR -> Icons.Default.DirectionsCar
    VehicleType.MOTORCYCLE -> Icons.Default.TwoWheeler
    VehicleType.TRUCK -> Icons.Default.LocalShipping
    VehicleType.WATERCRAFT -> Icons.Default.DirectionsBoat
    VehicleType.AIRCRAFT -> Icons.Default.Flight
    VehicleType.OTHER -> Icons.Default.Commute
    VehicleType.UNKNOWN -> Icons.Default.WarningAmber
}

/**
 * Shared HUD-styled top-right close ("X") button used on both scan result & garage photo overlays.
 */
@Composable
fun HudCloseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = CutCornerShape(8.dp),
        color = HudColors.GlassBackdrop,
        border = BorderStroke(1.dp, HudColors.HairlineBorder)
    ) {
        IconButton(onClick = onClick) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Close",
                tint = HudColors.TextPrimary
            )
        }
    }
}

/**
 * Shared HUD-styled top-right action cluster ("([ Map ]) [ i ] [ X ]") for photo/result screens,
 * showing the Map shortcut dynamically when the photo contains EXIF GPS coordinates.
 */
@Composable
fun HudTopOverlayActions(
    onInfoClick: () -> Unit,
    onCloseClick: () -> Unit,
    modifier: Modifier = Modifier,
    photoPath: String? = null,
    mapPinLabel: String? = null
) {
    val context = LocalContext.current
    val gpsCoords by produceState<Pair<Double, Double>?>(initialValue = null, key1 = photoPath) {
        value = photoPath?.let { readPhotoGpsCoordinates(it) }
    }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        gpsCoords?.let { (lat, lon) ->
            Surface(
                shape = CutCornerShape(8.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.HairlineBorder)
            ) {
                IconButton(
                    onClick = {
                        openLocationInMaps(
                            context = context,
                            latitude = lat,
                            longitude = lon,
                            label = mapPinLabel
                        )
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Map,
                        contentDescription = "Show on map",
                        tint = HudColors.TextPrimary
                    )
                }
            }
        }
        Surface(
            shape = CutCornerShape(8.dp),
            color = HudColors.GlassBackdrop,
            border = BorderStroke(1.dp, HudColors.HairlineBorder)
        ) {
            IconButton(onClick = onInfoClick) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "File and EXIF info",
                    tint = HudColors.TextPrimary
                )
            }
        }
        HudCloseButton(onClick = onCloseClick)
    }
}

/**
 * Wraps the vehicle HUD card so users can swipe it down to view the unobstructed photo,
 * and tap or swipe up on the collapsed pill to bring the info card back.
 */
@Composable
fun SwipeableHudCardContainer(
    isCollapsed: Boolean,
    onCollapsedChange: (Boolean) -> Unit,
    collapsedPillLabel: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 80.dp.toPx() }
    val expandThresholdPx = with(density) { 28.dp.toPx() }

    AnimatedContent(
        targetState = isCollapsed,
        transitionSpec = {
            (slideInVertically { it / 2 } + fadeIn(tween(180))) togetherWith
                (slideOutVertically { it / 2 } + fadeOut(tween(150)))
        },
        modifier = modifier,
        label = "hudCardCollapse"
    ) { collapsed ->
        if (collapsed) {
            var upDragAccum by remember { mutableFloatStateOf(0f) }
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier
                        .pointerInput(Unit) {
                            detectVerticalDragGestures(
                                onDragEnd = { upDragAccum = 0f },
                                onDragCancel = { upDragAccum = 0f },
                                onVerticalDrag = { _, dragAmount ->
                                    upDragAccum += dragAmount
                                    if (upDragAccum <= -expandThresholdPx) {
                                        upDragAccum = 0f
                                        onCollapsedChange(false)
                                    }
                                }
                            )
                        }
                        .clickable { onCollapsedChange(false) },
                    shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
                    color = HudColors.GlassBackdrop,
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.7f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = "Show vehicle info",
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = collapsedPillLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = HudColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        } else {
            var rawDragY by remember { mutableFloatStateOf(0f) }
            val animatedOffsetY by animateFloatAsState(
                targetValue = rawDragY,
                animationSpec = tween(durationMillis = if (rawDragY == 0f) 180 else 0),
                label = "hudDragOffset"
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, animatedOffsetY.roundToInt()) }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (rawDragY >= dismissThresholdPx) {
                                    rawDragY = 0f
                                    onCollapsedChange(true)
                                } else {
                                    rawDragY = 0f
                                }
                            },
                            onDragCancel = { rawDragY = 0f },
                            onVerticalDrag = { _, dragAmount ->
                                rawDragY = (rawDragY + dragAmount).coerceAtLeast(0f)
                            }
                        )
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(HudColors.TextPrimary.copy(alpha = 0.45f))
                )
                content()
            }
        }
    }
}

/**
 * Animated tactical scanning overlay displayed while a captured photo is analyzed.
 * Reveals a Cancel button if analysis takes [cancelDelayMs] (default 5 seconds) or longer.
 */
@Composable
fun ScanningRadarOverlay(
    modifier: Modifier = Modifier,
    statusLabel: String = "IDENTIFYING VEHICLE & MARKET VALUE...",
    onCancelClick: (() -> Unit)? = null,
    cancelDelayMs: Long = 5_000L
) {
    val infinite = rememberInfiniteTransition(label = "radar")
    val scanProgress by infinite.animateFloat(
        initialValue = 0.12f,
        targetValue = 0.88f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scanLine"
    )

    var showCancelButton by remember { mutableStateOf(false) }
    LaunchedEffect(onCancelClick, cancelDelayMs) {
        showCancelButton = false
        if (onCancelClick != null) {
            delay(cancelDelayMs)
            showCancelButton = true
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val y = size.height * scanProgress
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        HudColors.ElectricCyan.copy(alpha = 0.85f),
                        HudColors.CashEmerald,
                        HudColors.ElectricCyan.copy(alpha = 0.85f),
                        Color.Transparent
                    )
                ),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 4f
            )
            // Subtle corner targeting frame
            val padX = size.width * 0.10f
            val padY = size.height * 0.18f
            val len = 46f
            val stroke = 4f
            val color = HudColors.ElectricCyan.copy(alpha = 0.8f)

            // Top-left
            drawLine(color, Offset(padX, padY), Offset(padX + len, padY), stroke, StrokeCap.Square)
            drawLine(color, Offset(padX, padY), Offset(padX, padY + len), stroke, StrokeCap.Square)
            // Top-right
            drawLine(color, Offset(size.width - padX, padY), Offset(size.width - padX - len, padY), stroke, StrokeCap.Square)
            drawLine(color, Offset(size.width - padX, padY), Offset(size.width - padX, padY + len), stroke, StrokeCap.Square)
            // Bottom-left
            drawLine(color, Offset(padX, size.height - padY), Offset(padX + len, size.height - padY), stroke, StrokeCap.Square)
            drawLine(color, Offset(padX, size.height - padY), Offset(padX, size.height - padY - len), stroke, StrokeCap.Square)
            // Bottom-right
            drawLine(color, Offset(size.width - padX, size.height - padY), Offset(size.width - padX - len, size.height - padY), stroke, StrokeCap.Square)
            drawLine(color, Offset(size.width - padX, size.height - padY), Offset(size.width - padX, size.height - padY - len), stroke, StrokeCap.Square)
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.ElectricCyan.copy(alpha = 0.7f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(HudColors.CashEmerald, RoundedCornerShape(2.dp))
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = HudColors.TextPrimary
                    )
                }
            }

            AnimatedVisibility(
                visible = showCancelButton && onCancelClick != null,
                enter = fadeIn(tween(250)),
                exit = fadeOut(tween(150))
            ) {
                OutlinedButton(
                    onClick = { onCancelClick?.invoke() },
                    border = BorderStroke(1.2.dp, HudColors.AlertCrimson.copy(alpha = 0.85f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = HudColors.GlassBackdrop,
                        contentColor = HudColors.AlertCrimson
                    ),
                    shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = HudColors.AlertCrimson,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "CANCEL",
                        style = MaterialTheme.typography.labelLarge,
                        color = HudColors.AlertCrimson
                    )
                }
            }
        }
    }
}

@Composable
fun rememberPhotoAspectRatio(photoPath: String): Float? {
    return remember(photoPath) {
        runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(photoPath, opts)
            val exifOrientation = runCatching {
                ExifInterface(photoPath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            exifAdjustedAspectRatio(opts.outWidth, opts.outHeight, exifOrientation)
        }.getOrNull()
    }
}

/**
 * Displays a captured or logged vehicle photo respecting EXIF orientation and adapting
 * `ContentScale` to the current display orientation:
 * - Matching orientation (e.g. portrait photo on portrait screen) -> full-bleed [ContentScale.Crop].
 * - Mismatched orientation (e.g. landscape photo on portrait-locked screen) -> [ContentScale.Fit]
 *   on a dark backdrop so the entire upright vehicle remains visible.
 */
@Composable
fun VehiclePhotoBackdrop(
    photoPath: String?,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    if (photoPath == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(HudColors.Obsidian)
        )
        return
    }

    val imageAspectRatio = rememberPhotoAspectRatio(photoPath)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(HudColors.Obsidian)
    ) {
        val useFit = shouldFitPhotoToViewport(
            imageAspectRatio = imageAspectRatio,
            containerWidth = constraints.maxWidth.toFloat(),
            containerHeight = constraints.maxHeight.toFloat()
        )
        AsyncImage(
            model = File(photoPath),
            contentDescription = contentDescription,
            contentScale = if (useFit) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * Draws a lock-on target reticle around the detected vehicle's normalized bounding box.
 *
 * When [imageAspectRatio] (width / height) is supplied, coordinates are projected through the exact
 * [VehiclePhotoBackdrop] Fit/Crop transform so the reticle aligns tightly on any screen ratio.
 */
@Composable
fun TargetReticleOverlay(
    boundingBox: NormalizedBoundingBox,
    accentColor: Color,
    imageAspectRatio: Float? = null,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "reticlePulse")
    val alpha by infinite.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        val useFit = shouldFitPhotoToViewport(imageAspectRatio, size.width, size.height)
        val projection = computeImageProjection(
            imageAspectRatio = imageAspectRatio,
            containerWidth = size.width,
            containerHeight = size.height,
            useFit = useFit
        )
        val renderedW = projection.renderedWidth
        val renderedH = projection.renderedHeight
        val offsetX = projection.offsetX
        val offsetY = projection.offsetY

        val left = (offsetX + (boundingBox.xmin / 1000f) * renderedW).coerceIn(12f, size.width - 12f)
        val top = (offsetY + (boundingBox.ymin / 1000f) * renderedH).coerceIn(12f, size.height - 12f)
        val right = (offsetX + (boundingBox.xmax / 1000f) * renderedW).coerceIn(left + 32f, size.width - 12f)
        val bottom = (offsetY + (boundingBox.ymax / 1000f) * renderedH).coerceIn(top + 32f, size.height - 12f)

        val boxW = (right - left).coerceAtLeast(48f)
        val boxH = (bottom - top).coerceAtLeast(48f)
        val cornerLen = minOf(boxW, boxH) * 0.22f
        val stroke = 5f
        val color = accentColor.copy(alpha = alpha)

        // Subtle dark outer glow for visibility over bright paint
        val shadow = Color.Black.copy(alpha = 0.55f)
        fun drawCorner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(shadow, Offset(x, y), Offset(x + dx, y), stroke + 3f, StrokeCap.Square)
            drawLine(shadow, Offset(x, y), Offset(x, y + dy), stroke + 3f, StrokeCap.Square)
            drawLine(color, Offset(x, y), Offset(x + dx, y), stroke, StrokeCap.Square)
            drawLine(color, Offset(x, y), Offset(x, y + dy), stroke, StrokeCap.Square)
        }

        drawCorner(left, top, cornerLen, cornerLen)
        drawCorner(right, top, -cornerLen, cornerLen)
        drawCorner(left, bottom, cornerLen, -cornerLen)
        drawCorner(right, bottom, -cornerLen, -cornerLen)
    }
}

/**
 * Real-time lock-on reticle & compact floating banner rendered over the live camera
 * preview in Live HUD mode.
 *
 * Displays only the animated corner brackets around the tracked vehicle and a compact floating
 * pill above the box (`SCANNING...` during Pass 1, or single build year + make/model once locked,
 * with a subtle pulsing indicator during Pass 2 refinement). Tapping the banner opens the full
 * detail card.
 */
@Composable
fun LiveReticleOverlay(
    previewBox: NormalizedBoundingBox,
    previewFrameAspectRatio: Float?,
    accentColor: Color,
    bannerTitle: String?,
    isAcquiring: Boolean,
    isScanningPass1: Boolean,
    isRefiningPass2: Boolean,
    onBannerClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val infinite = rememberInfiniteTransition(label = "liveReticlePulse")
    val pulseAlpha by infinite.animateFloat(
        initialValue = if (isScanningPass1) 0.45f else 0.72f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isScanningPass1) 550 else 950),
            repeatMode = RepeatMode.Reverse
        ),
        label = "liveReticleAlpha"
    )
    val refineDotAlpha by infinite.animateFloat(
        initialValue = 0.25f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520),
            repeatMode = RepeatMode.Reverse
        ),
        label = "refineDotAlpha"
    )

    // Smoothly interpolate box corners at 60fps between live detector updates
    val animYmin by animateFloatAsState(
        targetValue = previewBox.ymin.toFloat(),
        animationSpec = tween(durationMillis = 55),
        label = "liveYmin"
    )
    val animXmin by animateFloatAsState(
        targetValue = previewBox.xmin.toFloat(),
        animationSpec = tween(durationMillis = 55),
        label = "liveXmin"
    )
    val animYmax by animateFloatAsState(
        targetValue = previewBox.ymax.toFloat(),
        animationSpec = tween(durationMillis = 55),
        label = "liveYmax"
    )
    val animXmax by animateFloatAsState(
        targetValue = previewBox.xmax.toFloat(),
        animationSpec = tween(durationMillis = 55),
        label = "liveXmax"
    )

    val density = LocalDensity.current
    val marginPx = with(density) { 14.dp.toPx().roundToInt() }
    val gapPx = with(density) { 10.dp.toPx() }
    val topSafePx = with(density) { 106.dp.toPx().roundToInt() }
    val bottomSafePx = with(density) { 176.dp.toPx().roundToInt() }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val containerW = constraints.maxWidth.toFloat()
        val containerH = constraints.maxHeight.toFloat()
        val projection = computeImageProjection(
            imageAspectRatio = previewFrameAspectRatio,
            containerWidth = containerW,
            containerHeight = containerH,
            useFit = false
        )

        val left = (projection.offsetX + (animXmin / 1000f) * projection.renderedWidth)
            .coerceIn(12f, (containerW - 12f).coerceAtLeast(12f))
        val top = (projection.offsetY + (animYmin / 1000f) * projection.renderedHeight)
            .coerceIn(12f, (containerH - 12f).coerceAtLeast(12f))
        val right = (projection.offsetX + (animXmax / 1000f) * projection.renderedWidth)
            .coerceIn((left + 36f).coerceAtMost(containerW - 12f), (containerW - 12f).coerceAtLeast(12f))
        val bottom = (projection.offsetY + (animYmax / 1000f) * projection.renderedHeight)
            .coerceIn((top + 36f).coerceAtMost(containerH - 12f), (containerH - 12f).coerceAtLeast(12f))

        val boxW = (right - left).coerceAtLeast(48f)
        val boxH = (bottom - top).coerceAtLeast(48f)
        val cornerLen = minOf(boxW, boxH) * 0.22f
        val bracketColor = when {
            isAcquiring -> Color.White.copy(alpha = 0.55f)
            isScanningPass1 -> HudColors.ElectricCyan.copy(alpha = pulseAlpha)
            else -> accentColor.copy(alpha = pulseAlpha)
        }

        Canvas(modifier = Modifier.fillMaxSize()) {
            val shadow = Color.Black.copy(alpha = 0.55f)
            val stroke = if (isAcquiring) 3.5f else 5f
            fun drawCorner(x: Float, y: Float, dx: Float, dy: Float) {
                drawLine(shadow, Offset(x, y), Offset(x + dx, y), stroke + 3f, StrokeCap.Square)
                drawLine(shadow, Offset(x, y), Offset(x, y + dy), stroke + 3f, StrokeCap.Square)
                drawLine(bracketColor, Offset(x, y), Offset(x + dx, y), stroke, StrokeCap.Square)
                drawLine(bracketColor, Offset(x, y), Offset(x, y + dy), stroke, StrokeCap.Square)
            }

            drawCorner(left, top, cornerLen, cornerLen)
            drawCorner(right, top, -cornerLen, cornerLen)
            drawCorner(left, bottom, cornerLen, -cornerLen)
            drawCorner(right, bottom, -cornerLen, -cornerLen)
        }

        val displayTag = when {
            bannerTitle != null -> bannerTitle
            isScanningPass1 -> "SCANNING..."
            else -> null
        }

        if (displayTag != null) {
            val boxCenterX = (left + right) / 2f
            val isLockedBanner = bannerTitle != null
            val borderColor = if (isLockedBanner) {
                accentColor.copy(alpha = 0.88f)
            } else {
                HudColors.ElectricCyan.copy(alpha = 0.80f)
            }

            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    Surface(
                        modifier = if (isLockedBanner && onBannerClick != null) {
                            Modifier.clickable(onClick = onBannerClick)
                        } else {
                            Modifier
                        },
                        shape = CutCornerShape(topStart = 9.dp, bottomEnd = 9.dp),
                        color = HudColors.GlassBackdrop,
                        border = BorderStroke(1.2.dp, borderColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            if (isScanningPass1 && !isLockedBanner) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(HudColors.ElectricCyan.copy(alpha = pulseAlpha))
                                )
                            }
                            AnimatedContent(
                                targetState = displayTag,
                                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                                label = "liveBannerText"
                            ) { label ->
                                Text(
                                    text = label,
                                    style = if (isLockedBanner) {
                                        MaterialTheme.typography.titleMedium.copy(
                                            fontFamily = AntonDisplayFont,
                                            fontWeight = FontWeight.Normal,
                                            fontSize = 16.sp,
                                            lineHeight = 20.sp,
                                            letterSpacing = 0.8.sp
                                        )
                                    } else {
                                        MaterialTheme.typography.labelLarge.copy(
                                            fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = 0.6.sp
                                        )
                                    },
                                    color = if (isLockedBanner) HudColors.TextPrimary else HudColors.ElectricCyan,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isLockedBanner && isRefiningPass2) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(HudColors.ElectricCyan.copy(alpha = refineDotAlpha))
                                )
                            }
                        }
                    }
                }
            ) { measurables, layoutConstraints ->
                val maxBannerW = (layoutConstraints.maxWidth - marginPx * 2).coerceAtLeast(1)
                val placeable = measurables.first().measure(
                    layoutConstraints.copy(minWidth = 0, minHeight = 0, maxWidth = maxBannerW)
                )
                val x = (boxCenterX - placeable.width / 2f)
                    .roundToInt()
                    .coerceIn(marginPx, (layoutConstraints.maxWidth - marginPx - placeable.width).coerceAtLeast(marginPx))
                val preferredY = (top - placeable.height - gapPx).roundToInt()
                val y = if (preferredY >= topSafePx) {
                    preferredY
                } else {
                    (bottom + gapPx).roundToInt()
                }.coerceIn(
                    topSafePx,
                    (layoutConstraints.maxHeight - bottomSafePx - placeable.height).coerceAtLeast(topSafePx)
                )

                layout(layoutConstraints.maxWidth, layoutConstraints.maxHeight) {
                    placeable.placeRelative(x, y)
                }
            }
        }
    }
}

/**
 * Shared confirmation prompt guarding sighting deletion (moving to the 30-day Bin) across
 * Scanner and Garage screens, with a persistent "Don't show again" option.
 */
@Composable
fun MoveToBinConfirmDialog(
    onConfirm: (dontShowAgain: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var dontShowAgain by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HudColors.SurfaceDark,
        titleContentColor = HudColors.TextPrimary,
        textContentColor = HudColors.TextSecondary,
        title = { Text("Move to Bin?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "This sighting will be moved to the Bin and automatically deleted after 30 days. " +
                        "You can restore it anytime from the Bin in your Garage."
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { dontShowAgain = !dontShowAgain }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Checkbox(
                        checked = dontShowAgain,
                        onCheckedChange = { dontShowAgain = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = HudColors.CashEmerald,
                            uncheckedColor = HudColors.TextSecondary,
                            checkmarkColor = HudColors.Obsidian
                        )
                    )
                    Text(
                        text = "Don't show again",
                        style = MaterialTheme.typography.bodyMedium,
                        color = HudColors.TextPrimary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(dontShowAgain) }) {
                Text("MOVE TO BIN", color = HudColors.AlertCrimson)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = HudColors.TextPrimary)
            }
        }
    )
}

/**
 * Shared confirmation prompt guarding re-appraisal on both Scanner and Garage result screens.
 */
@Composable
fun ReappraiseConfirmDialog(
    settings: AppSettings,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val locale = settings.valuationLocale
    val engineSummary = if (settings.effectiveProvider == RecognitionProvider.DEMO) {
        "Demo Mode"
    } else {
        "${settings.selectedProvider.shortLabel}: ${settings.activeModel.displayName} • ${settings.latencyProfile.displayName}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HudColors.SurfaceDark,
        titleContentColor = HudColors.TextPrimary,
        textContentColor = HudColors.TextSecondary,
        title = { Text("Re-appraise vehicle?") },
        text = {
            Text(
                "Re-analyze this photo using your current settings:\n\n" +
                    "• Market: ${locale.marketRegion.flagEmoji} ${locale.marketRegion.displayName} • ${locale.currency.code}\n" +
                    "• Engine: $engineSummary\n\n" +
                    "This will overwrite the previous result."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("RE-APPRAISE", color = HudColors.CashEmerald)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("CANCEL", color = HudColors.TextPrimary)
            }
        }
    )
}

/**
 * High-contrast Vehicle Identification & Market Valuation HUD Card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VehicleHudCard(
    result: VehicleRecognitionResult,
    isLogged: Boolean,
    isRevaluating: Boolean = false,
    onReappraiseClick: (() -> Unit)? = null,
    onChangeMarketClick: (() -> Unit)? = null,
    onLogManuallyClick: (() -> Unit)? = null,
    onDeleteLogClick: (() -> Unit)? = null,
    onScanNextClick: (() -> Unit)? = null,
    primaryActionLabel: String = "SCAN NEXT",
    modifier: Modifier = Modifier
) {
    val accent = if (result.isVehicleDetected) {
        rarityAccentColor(result.rarityTier)
    } else {
        HudColors.AmberGold
    }
    val cardShape = CutCornerShape(topStart = 18.dp, bottomEnd = 18.dp)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = cardShape,
        color = HudColors.GlassBackdrop,
        border = BorderStroke(1.2.dp, accent.copy(alpha = 0.72f))
    ) {
        // Draw left rarity accent stripe directly via drawBehind instead of wrapping in
        // Row(Modifier.height(IntrinsicSize.Min)), which underestimates wrapped FlowRow heights
        // and squashes the bottom action buttons when spec chips wrap onto a second line.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(accent, accent.copy(alpha = 0.35f))
                        ),
                        size = Size(6.dp.toPx(), size.height)
                    )
                }
                .padding(start = 22.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
                // Header Telemetry Strip: Vehicle Type + Year + Rarity Stars + Confidence/Latency
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = vehicleTypeIcon(result.vehicleType),
                            contentDescription = result.vehicleType.label,
                            tint = accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = result.vehicleType.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = accent
                        )
                        if (result.isVehicleDetected) {
                            Text(
                                text = "//",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.TextMuted
                            )
                            Text(
                                text = result.modelYearDisplay,
                                style = MaterialTheme.typography.labelLarge,
                                color = HudColors.TextPrimary
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (result.isVehicleDetected) {
                            repeat(result.rarityTier.stars) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text(
                            text = "${(result.confidence * 100).roundToInt()}% • ${result.latencyMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = HudColors.TextSecondary
                        )
                    }
                }

                if (!result.isVehicleDetected) {
                    Text(
                        text = "NO VEHICLE DETECTED",
                        style = MaterialTheme.typography.headlineSmall,
                        color = HudColors.TextPrimary
                    )
                    Text(
                        text = "Point the camera clearly at a motorized vehicle (car, bike, truck, aircraft, boat, etc.) and try again.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = HudColors.TextSecondary
                    )
                } else {
                    // Make & Model Headline
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = result.make.uppercase(Locale.US),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                letterSpacing = 2.2.sp
                            ),
                            color = HudColors.TextSecondary
                        )
                        Text(
                            text = result.fullModelTitle,
                            style = MaterialTheme.typography.headlineMedium,
                            color = HudColors.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Market Valuation Block
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF071510).copy(alpha = 0.85f))
                            .border(
                                width = 1.dp,
                                color = HudColors.CashEmerald.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(10.dp)
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isRevaluating) "RECALCULATING VALUE..." else "EST. MARKET VALUE",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.CashEmerald.copy(alpha = 0.85f)
                            )
                            Text(
                                text = "${result.marketRegion.flagEmoji} ${result.marketRegion.code} • ${result.currency.code}",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.TextSecondary
                            )
                        }

                        Text(
                            text = result.headlineFormattedValue,
                            style = MaterialTheme.typography.displaySmall,
                            color = HudColors.CashEmerald
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "RANGE ${result.formattedValueRange}",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.TextSecondary
                            )
                            Text(
                                text = result.rarityTier.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = accent
                            )
                        }
                    }

                    // Tactical Spec Pills
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HudSpecChip(label = result.bodyStyle.uppercase(Locale.US))
                        result.estimatedHorsepower?.let { hp ->
                            HudSpecChip(label = hp.uppercase(Locale.US))
                        }
                        result.zeroToSixty?.let { perf ->
                            val perfLabel = if (
                                (result.vehicleType == VehicleType.CAR || result.vehicleType == VehicleType.MOTORCYCLE) &&
                                perf.trim().endsWith("s", ignoreCase = true)
                            ) {
                                "0-60 ${perf.uppercase(Locale.US)}"
                            } else {
                                perf.uppercase(Locale.US)
                            }
                            HudSpecChip(label = perfLabel, icon = Icons.Default.Speed)
                        }
                        HudSpecChip(
                            label = result.provider.badgeLabel,
                            tint = if (result.provider == RecognitionProvider.DEMO) {
                                HudColors.AmberGold
                            } else {
                                HudColors.ElectricCyan
                            }
                        )
                    }
                }

                // Auto-log status & action bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (result.isVehicleDetected) {
                            if (isLogged) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = HudColors.CashEmerald,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "LOGGED TO GARAGE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = HudColors.CashEmerald,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else if (onLogManuallyClick != null) {
                                OutlinedButton(
                                    onClick = onLogManuallyClick,
                                    modifier = Modifier.height(34.dp),
                                    border = BorderStroke(1.dp, HudColors.CashEmerald.copy(alpha = 0.6f)),
                                    shape = CutCornerShape(6.dp),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                        horizontal = 10.dp,
                                        vertical = 0.dp
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Save,
                                        contentDescription = null,
                                        tint = HudColors.CashEmerald,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "LOG",
                                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp),
                                        color = HudColors.CashEmerald
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onDeleteLogClick != null && isLogged) {
                            Surface(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clickable(enabled = !isRevaluating, onClick = onDeleteLogClick),
                                shape = CutCornerShape(6.dp),
                                color = Color.Transparent,
                                border = BorderStroke(1.dp, HudColors.AlertCrimson.copy(alpha = 0.55f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Remove from log",
                                        tint = HudColors.AlertCrimson,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                        if (onReappraiseClick != null) {
                            Surface(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clickable(enabled = !isRevaluating, onClick = onReappraiseClick),
                                shape = CutCornerShape(6.dp),
                                color = Color.Transparent,
                                border = BorderStroke(1.dp, HudColors.AmberGold.copy(alpha = 0.65f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = "Re-appraise with current settings",
                                        tint = HudColors.AmberGold,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                        if (onChangeMarketClick != null && result.isVehicleDetected) {
                            Surface(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clickable(enabled = !isRevaluating, onClick = onChangeMarketClick),
                                shape = CutCornerShape(6.dp),
                                color = Color.Transparent,
                                border = BorderStroke(1.dp, HudColors.ElectricCyan.copy(alpha = 0.55f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Public,
                                        contentDescription = "Change market or currency",
                                        tint = HudColors.ElectricCyan,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                        if (onScanNextClick != null) {
                            Button(
                                onClick = onScanNextClick,
                                modifier = Modifier.height(32.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = accent,
                                    contentColor = HudColors.Obsidian
                                ),
                                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 10.dp,
                                    vertical = 0.dp
                                )
                            ) {
                                Icon(
                                    imageVector = if (primaryActionLabel.equals("CLOSE", ignoreCase = true)) {
                                        Icons.Default.Close
                                    } else {
                                        Icons.Default.CameraAlt
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = primaryActionLabel,
                                    style = MaterialTheme.typography.labelLarge.copy(fontSize = 11.sp)
                                )
                            }
                        }
                    }
                }
        }
    }
}

@Composable
private fun HudSpecChip(
    label: String,
    tint: Color = HudColors.TextPrimary,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(HudColors.SurfaceElevated.copy(alpha = 0.85f))
            .border(0.75.dp, HudColors.HairlineBorder, RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(11.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint
        )
    }
}
