package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.SatelliteAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.model.LiveSatelliteState
import com.example.model.WikidataMissionInfo
import com.example.ui.theme.AgencyUsaCyan
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.HudBorderGlow
import com.example.ui.theme.HudGlassStrong
import com.example.ui.theme.SpaceDeep
import com.example.ui.theme.SpaceSurfaceElevated
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.abs

@Composable
fun SatelliteDetailPanel(
    live: LiveSatelliteState,
    wikidataInfo: WikidataMissionInfo?,
    isWikidataLoading: Boolean,
    isFollowing: Boolean,
    onToggleFollow: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rec = live.record
    val agencyColor = rec.agency.color

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 16.dp, bottomEnd = 16.dp))
            .background(HudGlassStrong)
            .border(1.dp, agencyColor.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("satellite_detail_panel"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header: Identification + Close
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(agencyColor.copy(alpha = 0.18f))
                            .border(1.dp, agencyColor.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = rec.agency.displayName,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = agencyColor,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(SpaceSurfaceElevated)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = rec.orbitRegime.code,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextPrimary,
                        )
                    }
                }

                Text(
                    text = rec.objectName,
                    style = MaterialTheme.typography.displaySmall,
                    color = TextPrimary,
                )

                Text(
                    text = "NORAD ${rec.noradId}  ·  COSPAR ${rec.objectId.ifBlank { "N/D" }}  ·  ${rec.categoryEs}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                )
            }

            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("close_detail_button"),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cerrar panel",
                    tint = TextSecondary,
                )
            }
        }

        // Camera Follow / Global Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onToggleFollow,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isFollowing) SpaceSurfaceElevated else agencyColor,
                    contentColor = if (isFollowing) TextPrimary else SpaceDeep,
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("detail_follow_button"),
            ) {
                Icon(
                    imageVector = if (isFollowing) Icons.Default.Public else Icons.Default.GpsFixed,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isFollowing) {
                        stringResource(R.string.action_global_view)
                    } else {
                        stringResource(R.string.action_follow_satellite)
                    },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                )
            }
        }

        // Optional Official Satellite Image from Wikidata
        val missionImageUrl = wikidataInfo?.imageUrl
        if (!missionImageUrl.isNullOrBlank()) {
            AsyncImage(
                model = missionImageUrl,
                contentDescription = rec.objectName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, HudBorderGlow, RoundedCornerShape(12.dp)),
            )
        }

        // Section 1: Live 1 Hz Orbital Telemetry
        SectionHeader(title = stringResource(R.string.section_live_telemetry), accent = EmeraldLive)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SpaceSurfaceElevated)
                .border(1.dp, HudBorderGlow, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TelemetryMetric(
                    label = "LATITUD",
                    value = formatLat(live.latDeg),
                    accent = agencyColor,
                    modifier = Modifier.weight(1f),
                )
                TelemetryMetric(
                    label = "LONGITUD",
                    value = formatLon(live.lonDeg),
                    accent = agencyColor,
                    modifier = Modifier.weight(1f),
                )
            }
            HorizontalDivider(color = HudBorderGlow, thickness = 0.5.dp)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TelemetryMetric(
                    label = "ALTITUD ACTUAL",
                    value = "${"%,.1f".format(live.altKm)} km",
                    accent = AgencyUsaCyan,
                    modifier = Modifier.weight(1f),
                )
                TelemetryMetric(
                    label = "VELOCIDAD ORBITAL",
                    value = "${"%.2f".format(live.velocityKmS)} km/s",
                    accent = EmeraldLive,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Section 2: Orbital Elements
        SectionHeader(title = stringResource(R.string.section_orbital_elements), accent = agencyColor)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SpaceSurfaceElevated.copy(alpha = 0.7f))
                .border(1.dp, HudBorderGlow, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeyValueRow("Apogeo", "${"%,.1f".format(rec.apogeeKm)} km")
            KeyValueRow("Perigeo", "${"%,.1f".format(rec.perigeeKm)} km")
            KeyValueRow("Inclinación", "${"%.2f".format(rec.inclinationDeg)}°")
            KeyValueRow("Período orbital", "${"%.1f".format(rec.periodMin)} min")
            KeyValueRow("Excentricidad", "${"%.6f".format(rec.eccentricity)}")
            KeyValueRow("Época TLE", rec.epochString.take(19).replace("T", " ") + " UTC")
        }

        // Section 3: Launch & History
        SectionHeader(title = stringResource(R.string.section_launch_history), accent = agencyColor)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SpaceSurfaceElevated.copy(alpha = 0.7f))
                .border(1.dp, HudBorderGlow, RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            KeyValueRow("Estado operativo", rec.opsStatus.labelEs)
            KeyValueRow("Régimen orbital", rec.orbitRegime.labelEs)
            KeyValueRow("Fecha de lanzamiento", rec.launchDate ?: "No disponible en SATCAT")
            KeyValueRow("Sitio / Cosmódromo", rec.launchSiteEs)
            wikidataInfo?.launchVehicle?.takeIf { it.isNotBlank() }?.let {
                KeyValueRow("Vehículo lanzador", it)
            }
            wikidataInfo?.operatorName?.takeIf { it.isNotBlank() }?.let {
                KeyValueRow("Agencia / Operador", it)
            }
            wikidataInfo?.manufacturer?.takeIf { it.isNotBlank() }?.let {
                KeyValueRow("Contratista", it)
            }
            wikidataInfo?.massKg?.takeIf { it.isNotBlank() }?.let {
                KeyValueRow("Masa", it)
            }
        }

        // Section 4: Mission Brief (Wikidata / Wikipedia ES)
        SectionHeader(title = stringResource(R.string.section_mission_brief), accent = agencyColor)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(SpaceSurfaceElevated.copy(alpha = 0.6f))
                .border(1.dp, HudBorderGlow, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            val description = wikidataInfo?.descriptionEs?.takeIf { it.isNotBlank() }
            when {
                isWikidataLoading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = agencyColor,
                        )
                        Text(
                            text = stringResource(R.string.wikidata_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                        )
                    }
                }
                description != null -> {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                    )
                }
                else -> {
                    Text(
                        text = stringResource(R.string.wikidata_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, accent: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = TextSecondary,
        )
    }
}

@Composable
private fun TelemetryMetric(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = MaterialTheme.typography.labelMedium.fontFamily,
                fontWeight = FontWeight.Bold,
            ),
            color = accent,
        )
    }
}

@Composable
private fun KeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            modifier = Modifier.weight(0.45f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = TextPrimary,
            modifier = Modifier.weight(0.55f),
        )
    }
}

private fun formatLat(lat: Double): String {
    val dir = if (lat >= 0.0) "N" else "S"
    return "${"%.3f".format(abs(lat))}° $dir"
}

private fun formatLon(lon: Double): String {
    val dir = if (lon >= 0.0) "E" else "O"
    return "${"%.3f".format(abs(lon))}° $dir"
}
