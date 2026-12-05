package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.globe.GlobeGlView
import com.example.model.LiveSatelliteState
import com.example.model.SatelliteRecord
import com.example.model.SpaceAgency
import com.example.ui.theme.AgencyUsaCyan
import com.example.ui.theme.AlertRed
import com.example.ui.theme.HudBorderGlow
import com.example.ui.theme.HudGlassBackground
import com.example.ui.theme.HudGlassStrong
import com.example.ui.theme.SpaceDeep
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary

/**
 * Main Jetpack Compose screen integrating the 3D Earth visualization engine (Globe.gl +
 * Three.js / native OpenGL ES fallback) fed in real time by the SGP4 propagator pipeline.
 */
@Composable
fun OrbitalMainScreen(
    uiState: OrbitalUiState,
    onToggleAgency: (SpaceAgency) -> Unit,
    onToggleInstitutional: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectSearchResult: (SatelliteRecord) -> Unit,
    onSatelliteTapped: (LiveSatelliteState) -> Unit,
    onToggleFollowOrGlobal: () -> Unit,
    onRefreshCatalog: () -> Unit,
    onCloseDetail: () -> Unit,
    onReopenDetail: () -> Unit,
    onRetryLoad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var zoomInNonce by remember { mutableIntStateOf(0) }
    var zoomOutNonce by remember { mutableIntStateOf(0) }

    val satellites = uiState.sgp4FeedSnapshot?.satellites ?: uiState.visibleSatellites

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(SpaceDeep),
    ) {
        val isWideScreen = maxWidth >= 720.dp

        // Central 3D Earth Globe visualization (Globe.gl + Three.js + SGP4)
        GlobeGlView(
            liveSatellites = satellites,
            selectedSatellite = uiState.selectedSatellite,
            orbitTrack = uiState.selectedOrbitTrack,
            followSatellite = uiState.followSatellite,
            flyToNonce = uiState.flyToNonce,
            resetViewNonce = uiState.resetViewNonce,
            zoomInNonce = zoomInNonce,
            zoomOutNonce = zoomOutNonce,
            onSatelliteTapped = onSatelliteTapped,
            modifier = Modifier.fillMaxSize(),
        )

        // Top Floating Aerospace HUD
        TopHudBar(
            uiState = uiState,
            onToggleAgency = onToggleAgency,
            onToggleInstitutional = onToggleInstitutional,
            onSearchQueryChange = onSearchQueryChange,
            onSelectSearchResult = onSelectSearchResult,
            onToggleFollowOrGlobal = onToggleFollowOrGlobal,
            onRefreshCatalog = onRefreshCatalog,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = if (isWideScreen) 640.dp else 600.dp)
                .windowInsetsPadding(WindowInsets.statusBars),
        )

        // Floating Zoom Controls (+ / -)
        if (!(isWideScreen && uiState.isDetailOpen)) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(HudGlassBackground)
                    .border(1.dp, HudBorderGlow, RoundedCornerShape(14.dp)),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IconButton(
                    onClick = { zoomInNonce++ },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("zoom_in_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Acercar zoom",
                        tint = TextPrimary,
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.width(28.dp),
                    color = HudBorderGlow,
                    thickness = 0.5.dp,
                )
                IconButton(
                    onClick = { zoomOutNonce++ },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("zoom_out_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Remove,
                        contentDescription = "Alejar zoom",
                        tint = TextPrimary,
                    )
                }
            }
        }

        // Initial Loading / Error Banner
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(HudGlassStrong)
                    .border(1.dp, HudBorderGlow, RoundedCornerShape(16.dp))
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                        color = AgencyUsaCyan,
                    )
                    Text(
                        text = stringResource(R.string.loading_catalog),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                    )
                }
            }
        } else if (uiState.errorMessage != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .widthIn(max = 360.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(HudGlassStrong)
                    .border(1.dp, AlertRed.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = AlertRed,
                    modifier = Modifier.size(28.dp),
                )
                Text(
                    text = stringResource(R.string.error_catalog),
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                )
                Text(
                    text = uiState.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Button(
                    onClick = onRetryLoad,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AgencyUsaCyan,
                        contentColor = SpaceDeep,
                    ),
                    modifier = Modifier.testTag("retry_catalog_button"),
                ) {
                    Text(stringResource(R.string.retry), fontWeight = FontWeight.Bold)
                }
            }
        }

        // Bottom Hint Pill or Selected Satellite Mini-Bar when detail sheet is collapsed
        if (!uiState.isLoading && uiState.errorMessage == null && !uiState.isDetailOpen) {
            val selected = uiState.selectedSatellite
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(HudGlassBackground)
                    .border(
                        1.dp,
                        selected?.record?.agency?.color?.copy(alpha = 0.6f) ?: HudBorderGlow,
                        RoundedCornerShape(14.dp),
                    )
                    .clickable(enabled = selected != null) { onReopenDetail() }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("bottom_status_pill"),
            ) {
                if (selected != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.SatelliteAlt,
                            contentDescription = null,
                            tint = selected.record.agency.color,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "${selected.record.objectName} · ${"%.0f".format(selected.altKm)} km · Ver ficha",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextPrimary,
                        )
                    }
                } else {
                    Text(
                        text = "Toca un satélite en el globo o busca por nombre / NORAD ID · CelesTrak SGP4",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
            }
        }

        // Adaptive Detail Panel: Side Panel on Wide Screens, Bottom Sheet on Compact Screens
        val selectedLive = uiState.selectedSatellite
        if (isWideScreen) {
            AnimatedVisibility(
                visible = uiState.isDetailOpen && selectedLive != null,
                enter = slideInHorizontally { it } + fadeIn(),
                exit = slideOutHorizontally { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(top = 156.dp, end = 14.dp, bottom = 14.dp),
            ) {
                if (selectedLive != null) {
                    SatelliteDetailPanel(
                        live = selectedLive,
                        wikidataInfo = uiState.wikidataInfo,
                        isWikidataLoading = uiState.isWikidataLoading,
                        isFollowing = uiState.followSatellite,
                        onToggleFollow = onToggleFollowOrGlobal,
                        onClose = onCloseDetail,
                        modifier = Modifier
                            .widthIn(max = 400.dp)
                            .fillMaxHeight(),
                    )
                }
            }
        } else {
            AnimatedVisibility(
                visible = uiState.isDetailOpen && selectedLive != null,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                if (selectedLive != null) {
                    SatelliteDetailPanel(
                        live = selectedLive,
                        wikidataInfo = uiState.wikidataInfo,
                        isWikidataLoading = uiState.isWikidataLoading,
                        isFollowing = uiState.followSatellite,
                        onToggleFollow = onToggleFollowOrGlobal,
                        onClose = onCloseDetail,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 410.dp),
                    )
                }
            }
        }
    }
}
