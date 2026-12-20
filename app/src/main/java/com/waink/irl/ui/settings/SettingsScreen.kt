package com.waink.irl.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.waink.irl.data.location.LocationSnapshotProvider
import com.waink.irl.data.preferences.AiProvider
import com.waink.irl.data.preferences.CaptureMode
import com.waink.irl.data.preferences.LatencyProfile
import com.waink.irl.data.preferences.VisionModelRanking
import com.waink.irl.domain.model.RecognitionProvider
import com.waink.irl.ui.components.MarketLocaleBottomSheet
import com.waink.irl.ui.components.MarketLocaleTab
import com.waink.irl.ui.theme.HudColors

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sightingCount by viewModel.sightingCount.collectAsStateWithLifecycle()
    val isLoadingModels by viewModel.isLoadingModels.collectAsStateWithLifecycle()
    val modelsStatusMessage by viewModel.modelsStatusMessage.collectAsStateWithLifecycle()
    val pendingCurrencyConversion by viewModel.pendingCurrencyConversion.collectAsStateWithLifecycle()
    val conversionStatusMessage by viewModel.conversionStatusMessage.collectAsStateWithLifecycle()

    var hasLocationPermission by remember {
        mutableStateOf(LocationSnapshotProvider.hasLocationPermission(context))
    }
    var isSystemLocationEnabled by remember {
        mutableStateOf(LocationSnapshotProvider.isSystemLocationEnabled(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocationPermission = LocationSnapshotProvider.hasLocationPermission(context)
                isSystemLocationEnabled = LocationSnapshotProvider.isSystemLocationEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasLocationPermission = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        isSystemLocationEnabled = LocationSnapshotProvider.isSystemLocationEnabled(context)
    }

    var apiKeyDraft by remember { mutableStateOf(settings.activeApiKey) }
    var customBaseUrlDraft by remember { mutableStateOf(settings.customBaseUrl) }
    var customModelDraft by remember { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var showAllModels by remember { mutableStateOf(false) }
    var savedToastVisible by remember { mutableStateOf(false) }
    var confirmClearDialog by remember { mutableStateOf(false) }
    var localePickerTab by remember { mutableStateOf<MarketLocaleTab?>(null) }

    LaunchedEffect(settings.selectedProvider, settings.activeApiKey, settings.customBaseUrl) {
        apiKeyDraft = settings.activeApiKey
        customBaseUrlDraft = settings.customBaseUrl
        showAllModels = false
        savedToastVisible = false
    }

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
                        contentDescription = "Back",
                        tint = HudColors.TextPrimary
                    )
                }
                Column {
                    Text(
                        text = "SYSTEM CONFIG",
                        style = MaterialTheme.typography.headlineSmall,
                        color = HudColors.TextPrimary
                    )
                    Text(
                        text = "WAiNK_irl // MARKET • GEMINI AI • HUD",
                        style = MaterialTheme.typography.labelSmall,
                        color = HudColors.CashEmerald
                    )
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // SECTION 1: MARKET REGION & CURRENCY
            item {
                SectionCard(title = "MARKET REGION & CURRENCY") {
                    val locale = settings.valuationLocale

                    LocaleSelectorCard(
                        label = "MARKET REGION",
                        value = "${locale.marketRegion.flagEmoji} ${locale.marketRegion.displayName}",
                        subtitle = "${locale.marketRegion.code} • Tap to search all countries & regions",
                        accent = HudColors.CashEmerald,
                        onClick = { localePickerTab = MarketLocaleTab.REGION }
                    )

                    LocaleSelectorCard(
                        label = "DISPLAY CURRENCY",
                        value = "${locale.currency.code} (${locale.currency.symbol.trim()})",
                        subtitle = if (locale.isCoupled) {
                            "${locale.currency.displayName} • Coupled to region (tap to decouple)"
                        } else {
                            "${locale.currency.displayName} • Independent display currency"
                        },
                        accent = HudColors.ElectricCyan,
                        onClick = { localePickerTab = MarketLocaleTab.CURRENCY }
                    )

                    conversionStatusMessage?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelSmall,
                            color = HudColors.CashEmerald
                        )
                    }
                }
            }

            // SECTION 2: SCANNER MODE (LIVE HUD vs PHOTO)
            item {
                SectionCard(title = "SCANNER MODE") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        CaptureMode.entries.forEach { mode ->
                            val selected = settings.captureMode == mode
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.setCaptureMode(mode) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) HudColors.SurfaceElevated else HudColors.Obsidian.copy(alpha = 0.45f),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) HudColors.CashEmerald else HudColors.HairlineBorder
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = { viewModel.setCaptureMode(mode) },
                                        colors = RadioButtonDefaults.colors(
                                            selectedColor = HudColors.CashEmerald,
                                            unselectedColor = HudColors.TextMuted
                                        )
                                    )
                                    Column {
                                        Text(
                                            text = mode.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = HudColors.TextPrimary
                                        )
                                        Text(
                                            text = mode.description,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = HudColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // SECTION 3: RECOGNITION ENGINE (MULTI-PROVIDER AI + DEMO MODE)
            item {
                val activeProvider = settings.selectedProvider
                SectionCard(title = "RECOGNITION ENGINE") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Offline demo mode",
                                style = MaterialTheme.typography.titleMedium,
                                color = HudColors.TextPrimary
                            )
                            Text(
                                text = if (settings.effectiveProvider == RecognitionProvider.DEMO) {
                                    "Active — returns realistic simulated vehicles in your chosen region/currency."
                                } else {
                                    "Disabled — sending photos to ${activeProvider.displayName}."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = HudColors.TextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = settings.demoModeEnabled,
                            onCheckedChange = viewModel::setDemoModeEnabled,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = HudColors.Obsidian,
                                checkedTrackColor = HudColors.AmberGold
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "AI PROVIDER",
                        style = MaterialTheme.typography.labelLarge,
                        color = HudColors.CashEmerald
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(AiProvider.entries) { provider ->
                            val selected = activeProvider == provider
                            Surface(
                                modifier = Modifier.clickable { viewModel.setSelectedProvider(provider) },
                                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
                                color = if (selected) HudColors.CashEmerald.copy(alpha = 0.2f) else HudColors.Obsidian.copy(alpha = 0.55f),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) HudColors.CashEmerald else HudColors.HairlineBorder
                                )
                            ) {
                                Text(
                                    text = provider.shortLabel.uppercase(),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) HudColors.CashEmerald else HudColors.TextSecondary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    if (activeProvider == AiProvider.CUSTOM) {
                        OutlinedTextField(
                            value = customBaseUrlDraft,
                            onValueChange = {
                                customBaseUrlDraft = it
                                savedToastVisible = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("OpenAI-compatible base URL") },
                            placeholder = { Text(AiProvider.CUSTOM.defaultBaseUrl) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Public,
                                    contentDescription = null,
                                    tint = HudColors.TextSecondary
                                )
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = HudColors.CashEmerald,
                                unfocusedBorderColor = HudColors.HairlineBorder,
                                focusedTextColor = HudColors.TextPrimary,
                                unfocusedTextColor = HudColors.TextPrimary,
                                focusedLabelColor = HudColors.CashEmerald,
                                unfocusedLabelColor = HudColors.TextSecondary
                            )
                        )
                    }

                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = {
                            apiKeyDraft = it
                            savedToastVisible = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(activeProvider.apiKeyLabel) },
                        placeholder = { Text(activeProvider.apiKeyPlaceholder) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Key,
                                contentDescription = null,
                                tint = HudColors.TextSecondary
                            )
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "Toggle key visibility",
                                    tint = HudColors.TextSecondary
                                )
                            }
                        },
                        visualTransformation = if (showApiKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = HudColors.CashEmerald,
                            unfocusedBorderColor = HudColors.HairlineBorder,
                            focusedTextColor = HudColors.TextPrimary,
                            unfocusedTextColor = HudColors.TextPrimary,
                            focusedLabelColor = HudColors.CashEmerald,
                            unfocusedLabelColor = HudColors.TextSecondary
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                viewModel.saveProviderCredentials(
                                    provider = activeProvider,
                                    apiKey = apiKeyDraft,
                                    customBaseUrl = if (activeProvider == AiProvider.CUSTOM) customBaseUrlDraft else null
                                )
                                savedToastVisible = true
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HudColors.CashEmerald,
                                contentColor = HudColors.Obsidian
                            ),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (activeProvider == AiProvider.CUSTOM) "SAVE ENDPOINT" else "SAVE KEY",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }

                        if (savedToastVisible) {
                            val isCleared = activeProvider.requiresApiKey && apiKeyDraft.isBlank()
                            Text(
                                text = if (isCleared) "KEY CLEARED" else "SAVED • ${activeProvider.shortLabel.uppercase()} ACTIVE",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.CashEmerald
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    val canRefreshModels = !isLoadingModels && (
                        if (activeProvider.requiresApiKey) {
                            apiKeyDraft.trim().isNotEmpty()
                        } else {
                            customBaseUrlDraft.trim().startsWith("http://") ||
                                customBaseUrlDraft.trim().startsWith("https://")
                        }
                        )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${activeProvider.shortLabel.uppercase()} VISION MODEL",
                            style = MaterialTheme.typography.labelLarge,
                            color = HudColors.CashEmerald
                        )
                        TextButton(
                            onClick = {
                                viewModel.refreshAvailableModels(
                                    apiKeyOverride = apiKeyDraft,
                                    customBaseUrlOverride = if (activeProvider == AiProvider.CUSTOM) customBaseUrlDraft else null
                                )
                            },
                            enabled = canRefreshModels
                        ) {
                            if (isLoadingModels) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = HudColors.ElectricCyan
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh available models",
                                    tint = HudColors.ElectricCyan,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = if (isLoadingModels) "LOADING..." else "REFRESH MODELS",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.ElectricCyan
                            )
                        }
                    }

                    modelsStatusMessage?.let { status ->
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (status.startsWith("Loaded")) HudColors.CashEmerald else HudColors.AmberGold
                        )
                    }

                    val rankedModels = remember(settings.availableModels, settings.activeModel) {
                        if (settings.availableModels.any { it.modelId == settings.activeModel.modelId }) {
                            settings.availableModels
                        } else {
                            listOf(settings.activeModel) + settings.availableModels
                        }
                    }
                    val hasMoreModels = rankedModels.size > VisionModelRanking.DEFAULT_VISIBLE_COUNT
                    val visibleModels = remember(rankedModels, settings.activeModel, showAllModels) {
                        if (showAllModels || !hasMoreModels) {
                            rankedModels
                        } else {
                            val top = rankedModels.take(VisionModelRanking.DEFAULT_VISIBLE_COUNT)
                            if (top.any { it.modelId == settings.activeModel.modelId }) {
                                top
                            } else {
                                listOf(settings.activeModel) +
                                    rankedModels
                                        .filterNot { it.modelId == settings.activeModel.modelId }
                                        .take(VisionModelRanking.DEFAULT_VISIBLE_COUNT - 1)
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        visibleModels.forEach { option ->
                            val selected = settings.activeModel.modelId == option.modelId
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.setActiveModel(option) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) HudColors.SurfaceElevated else HudColors.Obsidian.copy(alpha = 0.45f),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) HudColors.CashEmerald else HudColors.HairlineBorder
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = { viewModel.setActiveModel(option) },
                                        colors = RadioButtonDefaults.colors(
                                            selectedColor = HudColors.CashEmerald,
                                            unselectedColor = HudColors.TextMuted
                                        )
                                    )
                                    Column {
                                        Text(
                                            text = option.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = HudColors.TextPrimary
                                        )
                                        Text(
                                            text = option.modelId,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = HudColors.ElectricCyan
                                        )
                                        Text(
                                            text = option.description,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = HudColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }

                        if (hasMoreModels) {
                            val extraCount = rankedModels.size - VisionModelRanking.DEFAULT_VISIBLE_COUNT
                            OutlinedButton(
                                onClick = { showAllModels = !showAllModels },
                                modifier = Modifier.fillMaxWidth(),
                                border = BorderStroke(1.dp, HudColors.HairlineBorder),
                                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                            ) {
                                Icon(
                                    imageVector = if (showAllModels) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = HudColors.ElectricCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (showAllModels) {
                                        "SHOW TOP ${VisionModelRanking.DEFAULT_VISIBLE_COUNT} ONLY"
                                    } else {
                                        "SHOW $extraCount MORE ${if (extraCount == 1) "MODEL" else "MODELS"}"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = HudColors.ElectricCyan
                                )
                            }
                        }

                        if (activeProvider != AiProvider.GEMINI) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = customModelDraft,
                                    onValueChange = { customModelDraft = it },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    label = { Text("Custom model ID") },
                                    placeholder = { Text(activeProvider.defaultBaseUrl.let { settings.activeModel.modelId }) },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HudColors.ElectricCyan,
                                        unfocusedBorderColor = HudColors.HairlineBorder,
                                        focusedTextColor = HudColors.TextPrimary,
                                        unfocusedTextColor = HudColors.TextPrimary,
                                        focusedLabelColor = HudColors.ElectricCyan,
                                        unfocusedLabelColor = HudColors.TextSecondary
                                    )
                                )
                                OutlinedButton(
                                    onClick = {
                                        viewModel.setCustomModelId(customModelDraft)
                                        customModelDraft = ""
                                    },
                                    enabled = customModelDraft.trim().isNotEmpty(),
                                    border = BorderStroke(1.dp, HudColors.ElectricCyan.copy(alpha = 0.65f)),
                                    shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                                ) {
                                    Text(
                                        text = "USE",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = HudColors.ElectricCyan
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "INFERENCE PROFILE",
                        style = MaterialTheme.typography.labelLarge,
                        color = HudColors.CashEmerald
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LatencyProfile.entries.forEach { profile ->
                            val selected = settings.latencyProfile == profile
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.setLatencyProfile(profile) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) HudColors.SurfaceElevated else HudColors.Obsidian.copy(alpha = 0.45f),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) HudColors.ElectricCyan else HudColors.HairlineBorder
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = { viewModel.setLatencyProfile(profile) },
                                        colors = RadioButtonDefaults.colors(
                                            selectedColor = HudColors.ElectricCyan,
                                            unselectedColor = HudColors.TextMuted
                                        )
                                    )
                                    Column {
                                        Text(
                                            text = profile.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = HudColors.TextPrimary
                                        )
                                        Text(
                                            text = profile.description,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = HudColors.TextSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // SECTION 3: LOGGING
            item {
                SectionCard(title = "LOGGING") {
                    ToggleRow(
                        title = "Auto-log spotted vehicles",
                        subtitle = "Automatically save every recognized vehicle to your Garage log.",
                        checked = settings.autoLogSightings,
                        onCheckedChange = viewModel::setAutoLogSightings
                    )

                    ToggleRow(
                        title = "Save location",
                        subtitle = when {
                            settings.geotagPhotos && !hasLocationPermission ->
                                "Enabled, but location permission is currently missing."
                            settings.geotagPhotos && !isSystemLocationEnabled ->
                                "Enabled — paused while phone Location is turned off."
                            else ->
                                "Embed GPS coordinates into saved photo EXIF metadata (off by default)."
                        },
                        checked = settings.geotagPhotos,
                        onCheckedChange = { enable ->
                            viewModel.setGeotagPhotos(enable)
                            if (enable && !LocationSnapshotProvider.hasLocationPermission(context)) {
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            }
                        }
                    )

                    if (settings.geotagPhotos && !hasLocationPermission) {
                        OutlinedButton(
                            onClick = {
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            border = BorderStroke(1.dp, HudColors.ElectricCyan.copy(alpha = 0.65f)),
                            shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                        ) {
                            Text(
                                text = "GRANT LOCATION PERMISSION",
                                style = MaterialTheme.typography.labelLarge,
                                color = HudColors.ElectricCyan
                            )
                        }
                    }

                    ToggleRow(
                        title = "Confirm before deleting",
                        subtitle = "Ask before moving sightings to the Bin (auto-deletes after 30 days).",
                        checked = settings.confirmBeforeDelete,
                        onCheckedChange = viewModel::setConfirmBeforeDelete
                    )

                    OutlinedButton(
                        onClick = { confirmClearDialog = true },
                        enabled = sightingCount > 0,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, HudColors.AlertCrimson.copy(alpha = 0.6f)),
                        shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteForever,
                            contentDescription = null,
                            tint = HudColors.AlertCrimson,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "CLEAR GARAGE LOG ($sightingCount)",
                            style = MaterialTheme.typography.labelLarge,
                            color = HudColors.AlertCrimson
                        )
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (confirmClearDialog) {
        AlertDialog(
            onDismissRequest = { confirmClearDialog = false },
            containerColor = HudColors.SurfaceDark,
            titleContentColor = HudColors.TextPrimary,
            textContentColor = HudColors.TextSecondary,
            title = { Text("Clear all sightings?") },
            text = { Text("This will permanently remove all $sightingCount logged vehicles and their saved photos.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllSightings()
                        confirmClearDialog = false
                    }
                ) {
                    Text("CLEAR ALL", color = HudColors.AlertCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearDialog = false }) {
                    Text("CANCEL", color = HudColors.TextPrimary)
                }
            }
        )
    }

    localePickerTab?.let { tab ->
        MarketLocaleBottomSheet(
            locale = settings.valuationLocale,
            onRegionSelected = viewModel::setMarketRegion,
            onCurrencySelected = viewModel::setMarketCurrency,
            onCoupledChanged = viewModel::setCoupledRegionCurrency,
            onDismiss = { localePickerTab = null },
            initialTab = tab
        )
    }

    pendingCurrencyConversion?.let { targetCurrency ->
        AlertDialog(
            onDismissRequest = viewModel::dismissCurrencyConversionPrompt,
            containerColor = HudColors.SurfaceDark,
            titleContentColor = HudColors.TextPrimary,
            textContentColor = HudColors.TextSecondary,
            title = { Text("Convert existing results?") },
            text = {
                Text(
                    "Convert all existing logged vehicles in your Garage to ${targetCurrency.displayName} (${targetCurrency.code})?"
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        localePickerTab = null
                        viewModel.confirmConvertGarageCurrency()
                    }
                ) {
                    Text("CONVERT ALL", color = HudColors.CashEmerald)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissCurrencyConversionPrompt) {
                    Text("KEEP AS IS", color = HudColors.TextPrimary)
                }
            }
        )
    }
}

@Composable
private fun LocaleSelectorCard(
    label: String,
    value: String,
    subtitle: String,
    accent: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp),
        color = HudColors.SurfaceElevated,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleMedium,
                    color = HudColors.TextPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = HudColors.TextSecondary
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = "Choose $label",
                tint = accent
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = CutCornerShape(topStart = 14.dp, bottomEnd = 14.dp),
        color = HudColors.SurfaceDark,
        border = BorderStroke(1.dp, HudColors.HairlineBorder)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = HudColors.CashEmerald
            )
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = HudColors.TextPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = HudColors.TextSecondary
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = HudColors.Obsidian,
                checkedTrackColor = HudColors.CashEmerald
            )
        )
    }
}
