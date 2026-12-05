package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.SatelliteRecord
import com.example.model.SpaceAgency
import com.example.ui.theme.AgencyUsaCyan
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.HudBorderBright
import com.example.ui.theme.HudBorderGlow
import com.example.ui.theme.HudGlassBackground
import com.example.ui.theme.HudGlassStrong
import com.example.ui.theme.SkyAccent
import com.example.ui.theme.SpaceSurfaceElevated
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

@Composable
fun TopHudBar(
    uiState: OrbitalUiState,
    onToggleAgency: (SpaceAgency) -> Unit,
    onToggleInstitutional: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectSearchResult: (SatelliteRecord) -> Unit,
    onToggleFollowOrGlobal: () -> Unit,
    onRefreshCatalog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var searchExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Main Top HUD Glass Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(HudGlassBackground)
                .border(1.dp, HudBorderGlow, RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(EmeraldLive),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.hud_brand_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = uiState.utcClockText,
                        style = MaterialTheme.typography.labelMedium,
                        color = AgencyUsaCyan,
                        modifier = Modifier.testTag("utc_clock_text"),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { searchExpanded = !searchExpanded },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("search_toggle_button"),
                    ) {
                        Icon(
                            imageVector = if (searchExpanded) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = stringResource(R.string.search_placeholder),
                            tint = if (searchExpanded) AgencyUsaCyan else TextPrimary,
                        )
                    }

                    IconButton(
                        onClick = onToggleFollowOrGlobal,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("follow_global_button"),
                    ) {
                        Icon(
                            imageVector = if (uiState.followSatellite) Icons.Default.Public else Icons.Default.GpsFixed,
                            contentDescription = if (uiState.followSatellite) {
                                stringResource(R.string.action_global_view)
                            } else {
                                stringResource(R.string.action_follow_satellite)
                            },
                            tint = if (uiState.followSatellite) AgencyUsaCyan else TextPrimary,
                        )
                    }

                    IconButton(
                        onClick = onRefreshCatalog,
                        enabled = !uiState.isRefreshing,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("refresh_catalog_button"),
                    ) {
                        if (uiState.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = AgencyUsaCyan,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.action_refresh),
                                tint = TextPrimary,
                            )
                        }
                    }
                }
            }

            // Expandable Instant Search Input
            AnimatedVisibility(visible = searchExpanded) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SpaceSurfaceElevated)
                        .border(1.dp, HudBorderBright, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = SkyAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (uiState.searchQuery.isEmpty()) {
                            Text(
                                text = stringResource(R.string.search_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextMuted,
                            )
                        }
                        BasicTextField(
                            value = uiState.searchQuery,
                            onValueChange = onSearchQueryChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = TextPrimary),
                            cursorBrush = SolidColor(AgencyUsaCyan),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("search_input_field"),
                        )
                    }
                    if (uiState.searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Limpiar búsqueda",
                            tint = TextSecondary,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { onSearchQueryChange("") },
                        )
                    }
                }
            }

            // Agency Filter Pills with Live Satellite Counters
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SpaceAgency.entries.forEach { agency ->
                    val isActive = agency in uiState.activeAgencies
                    val count = uiState.agencyCounts[agency] ?: 0
                    AgencyFilterChip(
                        agency = agency,
                        count = count,
                        selected = isActive,
                        onClick = { onToggleAgency(agency) },
                    )
                }
            }

            // Institutional vs All Toggle + Follow/Global Label
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (uiState.institutionalOnly) SkyAccent.copy(alpha = 0.14f)
                            else SpaceSurfaceElevated
                        )
                        .border(
                            width = 1.dp,
                            color = if (uiState.institutionalOnly) SkyAccent.copy(alpha = 0.55f) else HudBorderGlow,
                            shape = RoundedCornerShape(10.dp),
                        )
                        .clickable { onToggleInstitutional(!uiState.institutionalOnly) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("institutional_toggle_button"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (uiState.institutionalOnly) Icons.Default.Science else Icons.Default.Visibility,
                        contentDescription = null,
                        tint = if (uiState.institutionalOnly) SkyAccent else TextSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (uiState.institutionalOnly) {
                            stringResource(R.string.mode_institutional)
                        } else {
                            stringResource(R.string.mode_all)
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = if (uiState.institutionalOnly) TextPrimary else TextSecondary,
                    )
                }

                Text(
                    text = "${uiState.visibleSatellites.size} en órbita",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
            }
        }

        // Search Results Dropdown Overlay
        AnimatedVisibility(
            visible = searchExpanded && uiState.searchResults.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(HudGlassStrong)
                    .border(1.dp, HudBorderBright, RoundedCornerShape(14.dp)),
            ) {
                items(uiState.searchResults, key = { it.noradId }) { sat ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                searchExpanded = false
                                onSelectSearchResult(sat)
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(sat.agency.color),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sat.objectName,
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${sat.agency.displayName} · ${sat.categoryEs}",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                            )
                        }
                        Text(
                            text = "NORAD ${sat.noradId}",
                            style = MaterialTheme.typography.labelSmall,
                            color = sat.agency.color,
                        )
                    }
                    HorizontalDivider(color = HudBorderGlow, thickness = 0.5.dp)
                }
            }
        }
    }
}

@Composable
private fun AgencyFilterChip(
    agency: SpaceAgency,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (selected) agency.color.copy(alpha = 0.16f) else SpaceSurfaceElevated.copy(alpha = 0.65f)
    val borderCol = if (selected) agency.color.copy(alpha = 0.85f) else HudBorderGlow

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, borderCol, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("agency_chip_${agency.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (selected) agency.color else TextMuted),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = agency.shortLabel,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (selected) TextPrimary else TextMuted,
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) agency.color else TextMuted,
        )
    }
}
