package com.waink.irl.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.waink.irl.domain.model.MarketCatalog
import com.waink.irl.domain.model.MarketCurrency
import com.waink.irl.domain.model.MarketRegion
import com.waink.irl.domain.model.ValuationLocalePreference
import com.waink.irl.ui.theme.HudColors

enum class MarketLocaleTab {
    REGION,
    CURRENCY
}

/**
 * Searchable, alphabetically sorted picker for Market Region (ISO 3166-1 countries plus
 * European Union & Global Average) and Display Currency (ISO 4217 currencies), with
 * coupled/independent switching.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarketLocaleBottomSheet(
    locale: ValuationLocalePreference,
    onRegionSelected: (MarketRegion) -> Unit,
    onCurrencySelected: (MarketCurrency) -> Unit,
    onCoupledChanged: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    initialTab: MarketLocaleTab = MarketLocaleTab.REGION,
    showRevaluateAction: Boolean = false,
    onRevaluateClick: (() -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    var searchQuery by remember { mutableStateOf("") }

    val deviceLocalRegion = remember { MarketCatalog.deviceDefaultRegion() }
    val filteredRegions = remember(searchQuery) { MarketCatalog.searchRegions(searchQuery) }
    val filteredCurrencies = remember(searchQuery) { MarketCatalog.searchCurrencies(searchQuery) }

    val pinnedRegions = remember(locale.marketRegion, deviceLocalRegion) {
        listOf(locale.marketRegion, deviceLocalRegion, MarketRegion.GLOBAL).distinctBy { it.code }
    }
    val pinnedCurrencies = remember(locale.currency, locale.marketRegion) {
        listOf(locale.currency, locale.marketRegion.defaultCurrency, MarketCurrency.USD, MarketCurrency.EUR)
            .distinctBy { it.code }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = HudColors.SurfaceDark,
        contentColor = HudColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "MARKET & CURRENCY",
                    style = MaterialTheme.typography.headlineSmall,
                    color = HudColors.TextPrimary
                )
                Text(
                    text = locale.marketCaption(),
                    style = MaterialTheme.typography.labelSmall,
                    color = HudColors.CashEmerald
                )
            }

            // Couple / Independent Toggle
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = HudColors.SurfaceElevated,
                border = BorderStroke(
                    1.dp,
                    if (locale.isCoupled) HudColors.CashEmerald.copy(alpha = 0.45f)
                    else HudColors.ElectricCyan.copy(alpha = 0.55f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (locale.isCoupled) Icons.Default.Link else Icons.Default.LinkOff,
                            contentDescription = null,
                            tint = if (locale.isCoupled) HudColors.CashEmerald else HudColors.ElectricCyan,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = if (locale.isCoupled) "Coupled mode" else "Independent mode",
                                style = MaterialTheme.typography.titleMedium,
                                color = HudColors.TextPrimary
                            )
                            Text(
                                text = if (locale.isCoupled) {
                                    "Region automatically sets its local currency."
                                } else {
                                    "Pick market region & display currency separately."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = HudColors.TextSecondary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = locale.isCoupled,
                        onCheckedChange = onCoupledChanged,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = HudColors.Obsidian,
                            checkedTrackColor = HudColors.CashEmerald,
                            uncheckedThumbColor = HudColors.Obsidian,
                            uncheckedTrackColor = HudColors.ElectricCyan
                        )
                    )
                }
            }

            // Segmented Tabs: Region vs Currency
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TabChip(
                    label = "REGION (${locale.marketRegion.flagEmoji} ${locale.marketRegion.code})",
                    selected = activeTab == MarketLocaleTab.REGION,
                    accent = HudColors.CashEmerald,
                    onClick = {
                        activeTab = MarketLocaleTab.REGION
                        searchQuery = ""
                    },
                    modifier = Modifier.weight(1f)
                )
                TabChip(
                    label = "CURRENCY (${locale.currency.code})",
                    selected = activeTab == MarketLocaleTab.CURRENCY,
                    accent = HudColors.ElectricCyan,
                    onClick = {
                        activeTab = MarketLocaleTab.CURRENCY
                        searchQuery = ""
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            // Instant Search Field
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        text = if (activeTab == MarketLocaleTab.REGION) {
                            "Search country or region..."
                        } else {
                            "Search currency code or name..."
                        },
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
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear search",
                                tint = HudColors.TextSecondary
                            )
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = if (activeTab == MarketLocaleTab.REGION) HudColors.CashEmerald else HudColors.ElectricCyan,
                    unfocusedBorderColor = HudColors.HairlineBorder,
                    focusedTextColor = HudColors.TextPrimary,
                    unfocusedTextColor = HudColors.TextPrimary,
                    focusedContainerColor = HudColors.Obsidian.copy(alpha = 0.6f),
                    unfocusedContainerColor = HudColors.Obsidian.copy(alpha = 0.6f)
                ),
                shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp)
            )

            // Alphabetical Scrollable List
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 340.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                if (activeTab == MarketLocaleTab.REGION) {
                    if (searchQuery.isBlank()) {
                        item(key = "header_pinned_regions") {
                            ListSectionHeader("PINNED")
                        }
                        items(pinnedRegions, key = { "pinned_${it.code}" }) { region ->
                            RegionListRow(
                                region = region,
                                selected = region.code == locale.marketRegion.code,
                                badge = if (region.code == deviceLocalRegion.code) "LOCAL" else null,
                                onClick = { onRegionSelected(region) }
                            )
                        }
                        item(key = "header_all_regions") {
                            ListSectionHeader("ALL COUNTRIES & REGIONS (A–Z)")
                        }
                    }

                    if (filteredRegions.isEmpty()) {
                        item {
                            Text(
                                text = "No matching country or region.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = HudColors.TextMuted,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        }
                    } else {
                        items(filteredRegions, key = { "all_${it.code}" }) { region ->
                            RegionListRow(
                                region = region,
                                selected = region.code == locale.marketRegion.code,
                                badge = if (region.code == deviceLocalRegion.code) "LOCAL" else null,
                                onClick = { onRegionSelected(region) }
                            )
                        }
                    }
                } else {
                    if (searchQuery.isBlank()) {
                        item(key = "header_pinned_currencies") {
                            ListSectionHeader(
                                if (locale.isCoupled) "QUICK PICKS (TAP ANY TO DECOUPLE)" else "QUICK PICKS"
                            )
                        }
                        items(pinnedCurrencies, key = { "pinned_cur_${it.code}" }) { currency ->
                            CurrencyListRow(
                                currency = currency,
                                selected = currency.code == locale.currency.code,
                                isRegionDefault = currency.code == locale.marketRegion.defaultCurrency.code,
                                onClick = { onCurrencySelected(currency) }
                            )
                        }
                        item(key = "header_all_currencies") {
                            ListSectionHeader("ALL CURRENCIES (A–Z)")
                        }
                    }

                    if (filteredCurrencies.isEmpty()) {
                        item {
                            Text(
                                text = "No matching currency.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = HudColors.TextMuted,
                                modifier = Modifier.padding(vertical = 16.dp)
                            )
                        }
                    } else {
                        items(filteredCurrencies, key = { "all_cur_${it.code}" }) { currency ->
                            CurrencyListRow(
                                currency = currency,
                                selected = currency.code == locale.currency.code,
                                isRegionDefault = currency.code == locale.marketRegion.defaultCurrency.code,
                                onClick = { onCurrencySelected(currency) }
                            )
                        }
                    }
                }
            }

            if (showRevaluateAction && onRevaluateClick != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Button(
                    onClick = {
                        onDismiss()
                        onRevaluateClick()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HudColors.CashEmerald,
                        contentColor = HudColors.Obsidian
                    ),
                    shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "RE-APPRAISE IN ${locale.marketRegion.displayName.uppercase()} (${locale.currency.code})",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TabChip(
    label: String,
    selected: Boolean,
    accent: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable(onClick = onClick),
        shape = CutCornerShape(topStart = 8.dp, bottomEnd = 8.dp),
        color = if (selected) accent.copy(alpha = 0.20f) else HudColors.SurfaceElevated,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) accent else HudColors.HairlineBorder
        )
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) accent else HudColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun ListSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        color = HudColors.TextMuted,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
    )
}

@Composable
private fun RegionListRow(
    region: MarketRegion,
    selected: Boolean,
    badge: String?,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) HudColors.CashEmerald.copy(alpha = 0.16f) else HudColors.SurfaceElevated.copy(alpha = 0.65f),
        border = BorderStroke(
            width = if (selected) 1.2.dp else 0.75.dp,
            color = if (selected) HudColors.CashEmerald else HudColors.HairlineBorder
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(text = region.flagEmoji, style = MaterialTheme.typography.titleMedium)
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = region.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (selected) HudColors.CashEmerald else HudColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (badge != null) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.ElectricCyan
                            )
                        }
                    }
                    Text(
                        text = "${region.code} • Default ${region.defaultCurrency.code} (${region.defaultCurrency.symbol.trim()})",
                        style = MaterialTheme.typography.labelSmall,
                        color = HudColors.TextSecondary
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = HudColors.CashEmerald,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun CurrencyListRow(
    currency: MarketCurrency,
    selected: Boolean,
    isRegionDefault: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        color = if (selected) HudColors.ElectricCyan.copy(alpha = 0.16f) else HudColors.SurfaceElevated.copy(alpha = 0.65f),
        border = BorderStroke(
            width = if (selected) 1.2.dp else 0.75.dp,
            color = if (selected) HudColors.ElectricCyan else HudColors.HairlineBorder
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = currency.code,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) HudColors.ElectricCyan else HudColors.TextPrimary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = currency.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = HudColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (isRegionDefault) {
                            Text(
                                text = "REGION",
                                style = MaterialTheme.typography.labelSmall,
                                color = HudColors.CashEmerald
                            )
                        }
                    }
                    Text(
                        text = "Symbol: ${currency.symbol.trim()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = HudColors.TextSecondary
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = HudColors.ElectricCyan,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
