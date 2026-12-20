package com.waink.irl.ui.garage

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.waink.irl.data.export.GalleryExporter
import com.waink.irl.data.local.SightingRepository
import com.waink.irl.data.preferences.AppSettings
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.VehicleSighting
import com.waink.irl.ui.components.HudTopOverlayActions
import com.waink.irl.ui.components.MarketLocaleBottomSheet
import com.waink.irl.ui.components.MoveToBinConfirmDialog
import com.waink.irl.ui.components.PhotoFileInfoBottomSheet
import com.waink.irl.ui.components.PhotoFileInfoFormatter
import com.waink.irl.ui.components.ReappraiseConfirmDialog
import com.waink.irl.ui.components.ScanningRadarOverlay
import com.waink.irl.ui.components.SwipeableHudCardContainer
import com.waink.irl.ui.components.TargetReticleOverlay
import com.waink.irl.ui.components.VehicleHudCard
import com.waink.irl.ui.components.VehiclePhotoBackdrop
import com.waink.irl.ui.components.rememberPhotoAspectRatio
import com.waink.irl.ui.components.vehicleTypeIcon
import com.waink.irl.ui.theme.HudColors
import com.waink.irl.ui.theme.rarityAccentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GarageScreen(
    viewModel: GarageViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val binnedSightings by viewModel.binnedSightings.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()

    var openedSightingId by remember { mutableStateOf<Long?>(null) }
    var isViewingBin by remember { mutableStateOf(false) }
    var openedBinnedSighting by remember { mutableStateOf<VehicleSighting?>(null) }
    var pendingMoveToBin by remember { mutableStateOf<VehicleSighting?>(null) }
    var pendingPermanentDelete by remember { mutableStateOf<VehicleSighting?>(null) }
    var showEmptyBinConfirm by remember { mutableStateOf(false) }
    var showExportAllConfirm by remember { mutableStateOf(false) }
    var exportPermissionDenied by remember { mutableStateOf(false) }

    val legacyWritePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            exportPermissionDenied = false
            viewModel.exportAllToGallery()
        } else {
            exportPermissionDenied = true
        }
    }

    val binnedPaths = remember(binnedSightings) { binnedSightings.map { it.photoPath }.distinct() }
    val binFileSizesByPath by produceState<Map<String, Long>>(initialValue = emptyMap(), key1 = binnedPaths) {
        value = withContext(Dispatchers.IO) {
            binnedPaths.associateWith { path ->
                runCatching { File(path).takeIf { it.exists() }?.length() ?: 0L }.getOrDefault(0L)
            }
        }
    }
    val binTotalBytes = remember(binFileSizesByPath) { binFileSizesByPath.values.sum() }

    BackHandler(enabled = isViewingBin && openedBinnedSighting == null) {
        isViewingBin = false
    }

    fun requestMoveToBin(sighting: VehicleSighting) {
        if (settings.confirmBeforeDelete) {
            pendingMoveToBin = sighting
        } else {
            viewModel.moveToBin(sighting)
            if (openedSightingId != null && uiState.sightings.size <= 1) {
                openedSightingId = null
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (isViewingBin) {
            GarageBinView(
                binnedSightings = binnedSightings,
                totalBytesToDelete = binTotalBytes,
                fileSizesByPath = binFileSizesByPath,
                onBackToGarage = { isViewingBin = false },
                onInspect = { openedBinnedSighting = it },
                onRestore = { viewModel.restoreFromBin(it) },
                onRequestPermanentDelete = { pendingPermanentDelete = it },
                onRequestEmptyBin = { showEmptyBinConfirm = true }
            )
        } else {
            Scaffold(
                containerColor = HudColors.Obsidian,
                topBar = {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to scanner",
                                tint = HudColors.TextPrimary
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "GARAGE",
                                style = MaterialTheme.typography.headlineSmall,
                                color = HudColors.TextPrimary
                            )
                            Text(
                                text = "WAiNK_irl // LOGGED SIGHTINGS",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.CashEmerald
                            )
                        }

                        // Export all Garage photos to Pictures/WAiNK_irl
                        val isExporting = exportState is GarageExportState.Exporting
                        if (uiState.totalCount > 0) {
                            Surface(
                                modifier = Modifier.clickable(enabled = !isExporting) {
                                    exportPermissionDenied = false
                                    showExportAllConfirm = true
                                },
                                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                                color = HudColors.SurfaceDark,
                                border = BorderStroke(
                                    1.dp,
                                    if (isExporting) HudColors.CashEmerald else HudColors.HairlineBorder
                                )
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isExporting) {
                                        CircularProgressIndicator(
                                            color = HudColors.CashEmerald,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.SaveAlt,
                                            contentDescription = "Export all to Gallery",
                                            tint = HudColors.CashEmerald,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Bin quick-access button with live count badge
                        val hasBinned = binnedSightings.isNotEmpty()
                        Surface(
                            modifier = Modifier.clickable { isViewingBin = true },
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                            color = HudColors.SurfaceDark,
                            border = BorderStroke(
                                1.dp,
                                if (hasBinned) HudColors.AlertCrimson.copy(alpha = 0.65f) else HudColors.HairlineBorder
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Open Bin",
                                    tint = if (hasBinned) HudColors.AlertCrimson else HudColors.TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (hasBinned) "BIN (${binnedSightings.size})" else "BIN",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (hasBinned) HudColors.TextPrimary else HudColors.TextSecondary
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Fleet Telemetry Summary Strip
                    Surface(
                        shape = CutCornerShape(topStart = 14.dp, bottomEnd = 14.dp),
                        color = HudColors.SurfaceDark,
                        border = BorderStroke(1.dp, HudColors.HairlineBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatBlock(label = "SPOTTED", value = uiState.totalCount.toString(), color = HudColors.TextPrimary)
                            StatBlock(label = "CARS", value = uiState.carCount.toString(), color = HudColors.ElectricCyan)
                            StatBlock(label = "BIKES", value = uiState.motorcycleCount.toString(), color = HudColors.AmberGold)
                            StatBlock(label = "OTHER", value = uiState.otherVehicleCount.toString(), color = HudColors.NeonMagenta)
                            StatBlock(label = "EST. FLEET", value = uiState.fleetValueSummary, color = HudColors.CashEmerald)
                        }
                    }

                    // Export progress / status banner
                    when (val exp = exportState) {
                        is GarageExportState.Exporting -> {
                            Surface(
                                shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
                                color = HudColors.SurfaceDark,
                                border = BorderStroke(1.dp, HudColors.CashEmerald.copy(alpha = 0.6f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    CircularProgressIndicator(
                                        color = HudColors.CashEmerald,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Exporting ${exp.completed} / ${exp.total} to Pictures/${GalleryExporter.ALBUM_FOLDER}...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = HudColors.TextPrimary
                                    )
                                }
                            }
                        }

                        is GarageExportState.Completed -> {
                            val accent = if (exp.isError) HudColors.AlertCrimson else HudColors.CashEmerald
                            Surface(
                                modifier = Modifier.clickable { viewModel.dismissExportStatus() },
                                shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
                                color = HudColors.SurfaceDark,
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.65f))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = exp.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = accent,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Dismiss",
                                        tint = HudColors.TextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        GarageExportState.Idle -> Unit
                    }

                    if (exportPermissionDenied) {
                        Surface(
                            modifier = Modifier.clickable { exportPermissionDenied = false },
                            shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
                            color = HudColors.SurfaceDark,
                            border = BorderStroke(1.dp, HudColors.AlertCrimson.copy(alpha = 0.65f))
                        ) {
                            Text(
                                text = "Storage permission is required to export photos to Gallery on this Android version.",
                                style = MaterialTheme.typography.bodySmall,
                                color = HudColors.AlertCrimson,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp)
                            )
                        }
                    }

                    // Search input
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = viewModel::setSearchQuery,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = {
                            Text(
                                text = "Search make, model, year, region...",
                                color = HudColors.TextMuted
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = HudColors.TextSecondary
                            )
                        },
                        trailingIcon = {
                            if (uiState.searchQuery.isNotEmpty()) {
                                IconButton(onClick = { viewModel.setSearchQuery("") }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        tint = HudColors.TextSecondary
                                    )
                                }
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = HudColors.CashEmerald,
                            unfocusedBorderColor = HudColors.HairlineBorder,
                            focusedTextColor = HudColors.TextPrimary,
                            unfocusedTextColor = HudColors.TextPrimary,
                            focusedContainerColor = HudColors.SurfaceDark,
                            unfocusedContainerColor = HudColors.SurfaceDark
                        ),
                        shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp)
                    )

                    // Filter Chips (scrollable across all vehicle categories)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(GarageFilter.entries) { filter ->
                            val active = uiState.filter == filter
                            Surface(
                                modifier = Modifier.clickable { viewModel.setFilter(filter) },
                                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                                color = if (active) HudColors.CashEmerald.copy(alpha = 0.2f) else HudColors.SurfaceDark,
                                border = BorderStroke(
                                    1.dp,
                                    if (active) HudColors.CashEmerald else HudColors.HairlineBorder
                                )
                            ) {
                                Text(
                                    text = filter.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (active) HudColors.CashEmerald else HudColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    // Sighting List
                    if (uiState.sightings.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = if (uiState.totalCount == 0) "GARAGE EMPTY" else "NO MATCHING SIGHTINGS",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = HudColors.TextSecondary
                                )
                                Text(
                                    text = if (uiState.totalCount == 0) {
                                        "Snap a photo of any vehicle (car, motorcycle, truck, boat, aircraft, etc.) and it will appear here automatically."
                                    } else {
                                        "Try clearing your filter or search query."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = HudColors.TextMuted,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(bottom = 24.dp)
                        ) {
                            items(uiState.sightings, key = { it.id }) { sighting ->
                                SightingLogRow(
                                    sighting = sighting,
                                    onClick = { openedSightingId = sighting.id },
                                    onDelete = { requestMoveToBin(sighting) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Full-Screen HUD Overlay Pager (swipe left/right between photos, swipe card down to view photo)
        openedSightingId?.let { initialId ->
            if (uiState.sightings.isEmpty()) {
                LaunchedEffect(Unit) { openedSightingId = null }
            } else {
                val initialIndex = remember(initialId) {
                    uiState.sightings.indexOfFirst { it.id == initialId }.coerceAtLeast(0)
                }
                SightingDetailPagerOverlay(
                    sightings = uiState.sightings,
                    initialIndex = initialIndex,
                    settings = settings,
                    reappraisingSightingId = uiState.reappraisingSightingId,
                    reappraiseError = uiState.reappraiseError,
                    onRegionSelected = viewModel::setMarketRegion,
                    onCurrencySelected = viewModel::setMarketCurrency,
                    onCoupledChanged = viewModel::setCoupledRegionCurrency,
                    onReappraise = viewModel::reappraiseSighting,
                    onCancelReappraise = viewModel::cancelReappraise,
                    onDismissError = viewModel::dismissReappraiseError,
                    onDismiss = {
                        viewModel.cancelReappraise()
                        viewModel.dismissReappraiseError()
                        openedSightingId = null
                    },
                    onDelete = { sighting -> requestMoveToBin(sighting) }
                )
            }
        }

        // Full-Screen Preview for a Binned Sighting (inspect before Restore or Permanent Delete)
        openedBinnedSighting?.let { sighting ->
            BinnedSightingPreviewOverlay(
                sighting = sighting,
                onRestore = {
                    viewModel.restoreFromBin(sighting)
                    openedBinnedSighting = null
                },
                onPermanentDelete = {
                    pendingPermanentDelete = sighting
                },
                onDismiss = { openedBinnedSighting = null }
            )
        }
    }

    pendingMoveToBin?.let { sighting ->
        MoveToBinConfirmDialog(
            onConfirm = { dontShowAgain ->
                pendingMoveToBin = null
                viewModel.moveToBin(sighting, disableConfirmation = dontShowAgain)
                if (openedSightingId != null && uiState.sightings.size <= 1) {
                    openedSightingId = null
                }
            },
            onDismiss = { pendingMoveToBin = null }
        )
    }

    pendingPermanentDelete?.let { sighting ->
        val sizeSuffix = binFileSizesByPath[sighting.photoPath]
            ?.takeIf { it > 0L }
            ?.let { " (${PhotoFileInfoFormatter.formatByteSize(it)})" }
            .orEmpty()
        AlertDialog(
            onDismissRequest = { pendingPermanentDelete = null },
            containerColor = HudColors.SurfaceDark,
            titleContentColor = HudColors.TextPrimary,
            textContentColor = HudColors.TextSecondary,
            title = { Text("Delete permanently?") },
            text = {
                Text(
                    "Permanently delete ${sighting.recognition.make} ${sighting.recognition.fullModelTitle} and its saved photo$sizeSuffix? This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingPermanentDelete = null
                        if (openedBinnedSighting?.id == sighting.id) {
                            openedBinnedSighting = null
                        }
                        viewModel.permanentlyDeleteFromBin(sighting)
                    }
                ) {
                    Text("DELETE FOREVER", color = HudColors.AlertCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPermanentDelete = null }) {
                    Text("CANCEL", color = HudColors.TextPrimary)
                }
            }
        )
    }

    if (showExportAllConfirm) {
        AlertDialog(
            onDismissRequest = { showExportAllConfirm = false },
            containerColor = HudColors.SurfaceDark,
            titleContentColor = HudColors.TextPrimary,
            textContentColor = HudColors.TextSecondary,
            title = { Text("Export to Gallery?") },
            text = {
                Text(
                    "Save all ${uiState.totalCount} Garage ${if (uiState.totalCount == 1) "photo" else "photos"} in full quality (with EXIF and location) to Pictures/${GalleryExporter.ALBUM_FOLDER}? Photos already saved there will be skipped."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExportAllConfirm = false
                        if (GalleryExporter.hasExportPermission(context)) {
                            viewModel.exportAllToGallery()
                        } else {
                            legacyWritePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        }
                    }
                ) {
                    Text("EXPORT", color = HudColors.CashEmerald)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportAllConfirm = false }) {
                    Text("CANCEL", color = HudColors.TextPrimary)
                }
            }
        )
    }

    if (showEmptyBinConfirm) {
        val totalSizeLabel = PhotoFileInfoFormatter.formatByteSize(binTotalBytes)
        AlertDialog(
            onDismissRequest = { showEmptyBinConfirm = false },
            containerColor = HudColors.SurfaceDark,
            titleContentColor = HudColors.TextPrimary,
            textContentColor = HudColors.TextSecondary,
            title = { Text("Empty Bin?") },
            text = {
                Text(
                    "Permanently delete all ${binnedSightings.size} binned sightings ($totalSizeLabel) and their saved photos? This cannot be undone."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showEmptyBinConfirm = false
                        openedBinnedSighting = null
                        viewModel.emptyBin()
                    }
                ) {
                    Text("EMPTY BIN", color = HudColors.AlertCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEmptyBinConfirm = false }) {
                    Text("CANCEL", color = HudColors.TextPrimary)
                }
            }
        )
    }
}

@Composable
private fun GarageBinView(
    binnedSightings: List<VehicleSighting>,
    totalBytesToDelete: Long,
    fileSizesByPath: Map<String, Long>,
    onBackToGarage: () -> Unit,
    onInspect: (VehicleSighting) -> Unit,
    onRestore: (VehicleSighting) -> Unit,
    onRequestPermanentDelete: (VehicleSighting) -> Unit,
    onRequestEmptyBin: () -> Unit
) {
    val nowMs = remember(binnedSightings) { System.currentTimeMillis() }

    Scaffold(
        containerColor = HudColors.Obsidian,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = onBackToGarage) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to Garage",
                        tint = HudColors.TextPrimary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "BIN",
                        style = MaterialTheme.typography.headlineSmall,
                        color = HudColors.TextPrimary
                    )
                    Text(
                        text = "AUTO-DELETES AFTER 30 DAYS",
                        style = MaterialTheme.typography.labelSmall,
                        color = HudColors.AlertCrimson
                    )
                }
                if (binnedSightings.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.clickable(onClick = onRequestEmptyBin),
                        shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                        color = HudColors.AlertCrimson.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, HudColors.AlertCrimson.copy(alpha = 0.75f))
                    ) {
                        Text(
                            text = "EMPTY",
                            style = MaterialTheme.typography.labelMedium,
                            color = HudColors.AlertCrimson,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (binnedSightings.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = null,
                            tint = HudColors.TextMuted,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "BIN EMPTY",
                            style = MaterialTheme.typography.headlineSmall,
                            color = HudColors.TextSecondary
                        )
                        Text(
                            text = "Deleted sightings stay here for 30 days so you can restore them before permanent removal.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = HudColors.TextMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                Surface(
                    shape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp),
                    color = HudColors.SurfaceDark,
                    border = BorderStroke(1.dp, HudColors.HairlineBorder)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatBlock(
                                label = "BINNED",
                                value = binnedSightings.size.toString(),
                                color = HudColors.TextPrimary
                            )
                            StatBlock(
                                label = "TO BE DELETED",
                                value = PhotoFileInfoFormatter.formatByteSize(totalBytesToDelete),
                                color = HudColors.AlertCrimson
                            )
                        }
                        Text(
                            text = "Sightings in the Bin are automatically and permanently deleted 30 days after removal.",
                            style = MaterialTheme.typography.bodySmall,
                            color = HudColors.TextSecondary
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(binnedSightings, key = { it.id }) { sighting ->
                        val daysLeft = sighting.deletedAtEpochMs?.let {
                            SightingRepository.daysRemainingInBin(it, nowMs)
                        } ?: SightingRepository.BIN_RETENTION_DAYS
                        BinnedSightingRow(
                            sighting = sighting,
                            daysRemaining = daysLeft,
                            fileSizeBytes = fileSizesByPath[sighting.photoPath] ?: 0L,
                            onClick = { onInspect(sighting) },
                            onRestore = { onRestore(sighting) },
                            onPermanentDelete = { onRequestPermanentDelete(sighting) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BinnedSightingRow(
    sighting: VehicleSighting,
    daysRemaining: Int,
    fileSizeBytes: Long,
    onClick: () -> Unit,
    onRestore: () -> Unit,
    onPermanentDelete: () -> Unit
) {
    val result = sighting.recognition
    val expiryColor = when {
        daysRemaining <= 3 -> HudColors.AlertCrimson
        daysRemaining <= 7 -> HudColors.AmberGold
        else -> HudColors.TextMuted
    }
    val expiryLabel = if (daysRemaining <= 0) "EXPIRING SOON" else "${daysRemaining}D LEFT"
    val metaLabel = if (fileSizeBytes > 0L) {
        "${PhotoFileInfoFormatter.formatByteSize(fileSizeBytes)} • $expiryLabel"
    } else {
        expiryLabel
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp),
        color = HudColors.SurfaceDark,
        border = BorderStroke(1.dp, HudColors.HairlineBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(HudColors.AlertCrimson.copy(alpha = 0.65f))
            )

            AsyncImage(
                model = File(sighting.photoPath),
                contentDescription = "${result.make} ${result.model}",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(84.dp)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(HudColors.SurfaceElevated)
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 10.dp, horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "${result.modelYearDisplay} • ${result.make.uppercase(Locale.US)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = HudColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = result.fullModelTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = HudColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = result.headlineFormattedValue,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = HudColors.TextSecondary
                    )
                    Text(
                        text = metaLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = expiryColor
                    )
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onRestore) {
                    Icon(
                        imageVector = Icons.Default.RestoreFromTrash,
                        contentDescription = "Restore to Garage",
                        tint = HudColors.CashEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onPermanentDelete) {
                    Icon(
                        imageVector = Icons.Default.DeleteForever,
                        contentDescription = "Delete permanently",
                        tint = HudColors.AlertCrimson,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun BinnedSightingPreviewOverlay(
    sighting: VehicleSighting,
    onRestore: () -> Unit,
    onPermanentDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    val result = sighting.recognition
    val daysRemaining = remember(sighting.deletedAtEpochMs) {
        sighting.deletedAtEpochMs?.let {
            SightingRepository.daysRemainingInBin(it, System.currentTimeMillis())
        } ?: SightingRepository.BIN_RETENTION_DAYS
    }
    var showFileInfoSheet by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HudColors.Obsidian)
    ) {
        VehiclePhotoBackdrop(
            photoPath = sighting.photoPath,
            contentDescription = "Binned vehicle photo"
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, HudColors.Obsidian.copy(alpha = 0.94f))
                    )
                )
        )

        HudTopOverlayActions(
            onInfoClick = { showFileInfoSheet = true },
            onCloseClick = onDismiss,
            photoPath = sighting.photoPath,
            mapPinLabel = "${result.make} ${result.fullModelTitle}".trim(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(16.dp)
        )

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            shape = CutCornerShape(topStart = 14.dp, bottomEnd = 14.dp),
            color = HudColors.GlassBackdrop,
            border = BorderStroke(1.dp, HudColors.AlertCrimson.copy(alpha = 0.65f))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${result.modelYearDisplay} • ${result.make.uppercase(Locale.US)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = HudColors.TextSecondary
                        )
                        Text(
                            text = result.fullModelTitle,
                            style = MaterialTheme.typography.titleLarge,
                            color = HudColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (daysRemaining <= 0) "EXPIRING SOON" else "${daysRemaining}D LEFT",
                        style = MaterialTheme.typography.labelMedium,
                        color = HudColors.AlertCrimson
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onPermanentDelete,
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, HudColors.AlertCrimson.copy(alpha = 0.75f)),
                        shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteForever,
                            contentDescription = null,
                            tint = HudColors.AlertCrimson,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "DELETE",
                            style = MaterialTheme.typography.labelLarge,
                            color = HudColors.AlertCrimson
                        )
                    }

                    Button(
                        onClick = onRestore,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HudColors.CashEmerald,
                            contentColor = HudColors.Obsidian
                        ),
                        shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.RestoreFromTrash,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "RESTORE",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }

    if (showFileInfoSheet) {
        PhotoFileInfoBottomSheet(
            photoPath = sighting.photoPath,
            mapPinLabel = "${result.make} ${result.fullModelTitle}".trim(),
            capturedAtEpochMs = sighting.capturedAtEpochMs,
            onDismiss = { showFileInfoSheet = false }
        )
    }
}

@Composable
private fun StatBlock(label: String, value: String, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = HudColors.TextMuted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Black
            ),
            color = color
        )
    }
}

@Composable
private fun SightingLogRow(
    sighting: VehicleSighting,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val result = sighting.recognition
    val accent = rarityAccentColor(result.rarityTier)
    val timestampLabel = remember(sighting.capturedAtEpochMs) {
        SimpleDateFormat("MMM d • HH:mm", Locale.US).format(Date(sighting.capturedAtEpochMs))
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp),
        color = HudColors.SurfaceDark,
        border = BorderStroke(1.dp, HudColors.HairlineBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(accent)
            )

            AsyncImage(
                model = File(sighting.photoPath),
                contentDescription = "${result.make} ${result.model}",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(92.dp)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(HudColors.SurfaceElevated)
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 10.dp, horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = vehicleTypeIcon(result.vehicleType),
                        contentDescription = result.vehicleType.label,
                        tint = accent,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "${result.modelYearDisplay} • ${result.make.uppercase(Locale.US)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = HudColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Text(
                    text = result.fullModelTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = HudColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = result.headlineFormattedValue,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Black
                        ),
                        color = HudColors.CashEmerald
                    )
                    Text(
                        text = "${result.marketRegion.flagEmoji} ${result.marketRegion.code} • ${result.currency.code}",
                        style = MaterialTheme.typography.labelSmall,
                        color = HudColors.TextMuted
                    )
                }

                Text(
                    text = "$timestampLabel • ${result.rarityTier.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = HudColors.TextMuted
                )
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier.align(Alignment.CenterVertically)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Move sighting to Bin",
                    tint = HudColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun SightingDetailPagerOverlay(
    sightings: List<VehicleSighting>,
    initialIndex: Int,
    settings: AppSettings,
    reappraisingSightingId: Long?,
    reappraiseError: String?,
    onRegionSelected: (MarketRegion) -> Unit,
    onCurrencySelected: (MarketCurrency) -> Unit,
    onCoupledChanged: (Boolean) -> Unit,
    onReappraise: (VehicleSighting) -> Unit,
    onCancelReappraise: () -> Unit,
    onDismissError: () -> Unit,
    onDismiss: () -> Unit,
    onDelete: (VehicleSighting) -> Unit
) {
    BackHandler(onBack = onDismiss)

    val safeInitial = initialIndex.coerceIn(0, (sightings.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(
        initialPage = safeInitial,
        pageCount = { sightings.size }
    )
    var isCardCollapsed by remember { mutableStateOf(false) }
    var pendingReappraiseSighting by remember { mutableStateOf<VehicleSighting?>(null) }
    var localeSheetSighting by remember { mutableStateOf<VehicleSighting?>(null) }
    var fileInfoSighting by remember { mutableStateOf<VehicleSighting?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(HudColors.Obsidian)
    ) {
        HorizontalPager(
            state = pagerState,
            key = { index -> sightings[index].id },
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val sighting = sightings[page]
            val isReappraisingThis = reappraisingSightingId == sighting.id
            val accent = rarityAccentColor(sighting.recognition.rarityTier)
            Box(modifier = Modifier.fillMaxSize()) {
                VehiclePhotoBackdrop(
                    photoPath = sighting.photoPath,
                    contentDescription = "Logged vehicle photo"
                )

                if (isReappraisingThis) {
                    ScanningRadarOverlay(
                        statusLabel = "RE-APPRAISING // ${settings.valuationLocale.marketRegion.code} • ${settings.valuationLocale.currency.code}...",
                        onCancelClick = onCancelReappraise
                    )
                } else if (!isCardCollapsed) {
                    sighting.recognition.boundingBox?.let { box ->
                        val photoAspectRatio = rememberPhotoAspectRatio(sighting.photoPath)
                        TargetReticleOverlay(
                            boundingBox = box,
                            accentColor = accent,
                            imageAspectRatio = photoAspectRatio
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(340.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, HudColors.Obsidian.copy(alpha = 0.94f))
                                )
                            )
                    )
                }

                SwipeableHudCardContainer(
                    isCollapsed = isCardCollapsed,
                    onCollapsedChange = { isCardCollapsed = it },
                    collapsedPillLabel = "${sighting.recognition.make} ${sighting.recognition.fullModelTitle}",
                    accentColor = accent,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    VehicleHudCard(
                        result = sighting.recognition,
                        isLogged = true,
                        isRevaluating = isReappraisingThis,
                        onReappraiseClick = { pendingReappraiseSighting = sighting },
                        onChangeMarketClick = { localeSheetSighting = sighting },
                        onDeleteLogClick = { onDelete(sighting) },
                        onScanNextClick = onDismiss,
                        primaryActionLabel = "CLOSE"
                    )
                }
            }
        }

        // Top-left photo index pill when browsing multiple garage photos
        if (sightings.size > 1) {
            val currentDisplayIndex = (pagerState.currentPage + 1).coerceIn(1, sightings.size)
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .statusBarsPadding()
                    .padding(16.dp),
                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.HairlineBorder)
            ) {
                Text(
                    text = "$currentDisplayIndex / ${sightings.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = HudColors.TextPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }

        reappraiseError?.let { errorMsg ->
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 68.dp, start = 16.dp, end = 16.dp)
                    .clickable(onClick = onDismissError),
                shape = CutCornerShape(8.dp),
                color = HudColors.GlassBackdrop,
                border = BorderStroke(1.dp, HudColors.AlertCrimson.copy(alpha = 0.8f))
            ) {
                Text(
                    text = errorMsg,
                    style = MaterialTheme.typography.bodyMedium,
                    color = HudColors.AlertCrimson,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }

        val activeSighting = sightings.getOrNull(pagerState.currentPage.coerceIn(0, sightings.lastIndex))
        HudTopOverlayActions(
            onInfoClick = {
                if (activeSighting != null) {
                    fileInfoSighting = activeSighting
                }
            },
            onCloseClick = onDismiss,
            photoPath = activeSighting?.photoPath,
            mapPinLabel = activeSighting?.let { "${it.recognition.make} ${it.recognition.fullModelTitle}".trim() },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(16.dp)
        )
    }

    fileInfoSighting?.let { sighting ->
        PhotoFileInfoBottomSheet(
            photoPath = sighting.photoPath,
            mapPinLabel = "${sighting.recognition.make} ${sighting.recognition.fullModelTitle}".trim(),
            capturedAtEpochMs = sighting.capturedAtEpochMs,
            onDismiss = { fileInfoSighting = null }
        )
    }

    localeSheetSighting?.let { sighting ->
        MarketLocaleBottomSheet(
            locale = settings.valuationLocale,
            onRegionSelected = onRegionSelected,
            onCurrencySelected = onCurrencySelected,
            onCoupledChanged = onCoupledChanged,
            onDismiss = { localeSheetSighting = null },
            showRevaluateAction = true,
            onRevaluateClick = { pendingReappraiseSighting = sighting }
        )
    }

    pendingReappraiseSighting?.let { sighting ->
        ReappraiseConfirmDialog(
            settings = settings,
            onConfirm = {
                pendingReappraiseSighting = null
                onReappraise(sighting)
            },
            onDismiss = { pendingReappraiseSighting = null }
        )
    }
}
