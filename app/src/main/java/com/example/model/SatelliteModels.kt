package com.example.model

import androidx.compose.ui.graphics.Color
import com.example.ui.theme.AgencyChinaAmber
import com.example.ui.theme.AgencyEsaViolet
import com.example.ui.theme.AgencyRussiaCrimson
import com.example.ui.theme.AgencyUsaCyan

enum class SpaceAgency(
    val displayName: String,
    val shortLabel: String,
    val color: Color,
    val argbInt: Int,
) {
    USA(
        displayName = "NASA / EE. UU.",
        shortLabel = "NASA / EE. UU.",
        color = AgencyUsaCyan,
        argbInt = 0xFF00E5FF.toInt(),
    ),
    RUSSIA(
        displayName = "Rusia / Roscosmos",
        shortLabel = "Roscosmos",
        color = AgencyRussiaCrimson,
        argbInt = 0xFFFF4D4D.toInt(),
    ),
    CHINA(
        displayName = "China / CNSA",
        shortLabel = "CNSA",
        color = AgencyChinaAmber,
        argbInt = 0xFFFFB800.toInt(),
    ),
    EUROPE(
        displayName = "Europa / ESA",
        shortLabel = "ESA / EUMETSAT",
        color = AgencyEsaViolet,
        argbInt = 0xFF9D4EDD.toInt(),
    ),
}

enum class OrbitRegime(val labelEs: String, val code: String) {
    LEO("LEO — Órbita Terrestre Baja", "LEO"),
    MEO("MEO — Órbita Terrestre Media", "MEO"),
    GEO("GEO — Órbita Geoestacionaria", "GEO"),
    HEO("HEO — Órbita Muy Elíptica", "HEO"),
}

enum class OperationalStatus(val labelEs: String) {
    OPERATIONAL("Operativo"),
    PARTIAL("Parcialmente Operativo"),
    EXTENDED("Misión Extendida"),
    BACKUP("Reserva"),
}

data class SatelliteRecord(
    val noradId: Int,
    val objectName: String,
    val objectId: String,
    val agency: SpaceAgency,
    val ownerCode: String,
    val epochString: String,
    val epochJulianDay: Double,
    val meanMotion: Double,
    val eccentricity: Double,
    val inclinationDeg: Double,
    val raanDeg: Double,
    val argPerigeeDeg: Double,
    val meanAnomalyDeg: Double,
    val bstar: Double,
    val meanMotionDot: Double,
    val meanMotionDdot: Double,
    val revAtEpoch: Int,
    val launchDate: String?,
    val launchSiteCode: String?,
    val launchSiteEs: String,
    val opsStatus: OperationalStatus,
    val apogeeKm: Double,
    val perigeeKm: Double,
    val periodMin: Double,
    val rcs: Double?,
    val orbitRegime: OrbitRegime,
    val isInstitutional: Boolean,
    val categoryEs: String,
) {
    /**
     * Extracts the exact GP/TLE parameters required to initialize SGP4/SDP4 orbital propagation.
     */
    fun toSgp4Elements(): Sgp4OrbitalElements = Sgp4OrbitalElements(
        noradId = noradId,
        epochJulianDay = epochJulianDay,
        meanMotionRevPerDay = meanMotion,
        eccentricity = eccentricity,
        inclinationDeg = inclinationDeg,
        raanDeg = raanDeg,
        argPerigeeDeg = argPerigeeDeg,
        meanAnomalyDeg = meanAnomalyDeg,
        bstarDrag = bstar,
        meanMotionDot = meanMotionDot,
        meanMotionDdot = meanMotionDdot,
    )
}

/**
 * Normalized orbital elements fed into the SGP4/SDP4 real-time propagator.
 */
data class Sgp4OrbitalElements(
    val noradId: Int,
    val epochJulianDay: Double,
    val meanMotionRevPerDay: Double,
    val eccentricity: Double,
    val inclinationDeg: Double,
    val raanDeg: Double,
    val argPerigeeDeg: Double,
    val meanAnomalyDeg: Double,
    val bstarDrag: Double,
    val meanMotionDot: Double,
    val meanMotionDdot: Double,
)

/**
 * Real-time propagated frame consumed by the 3D Globe visualization engine.
 */
data class Sgp4FeedSnapshot(
    val timestampUtcMillis: Long,
    val subsolarLatDeg: Double,
    val subsolarLonDeg: Double,
    val satellites: List<LiveSatelliteState>,
)

data class LiveSatelliteState(
    val record: SatelliteRecord,
    val latDeg: Double,
    val lonDeg: Double,
    val altKm: Double,
    val velocityKmS: Double,
    val ecefNormX: Float,
    val ecefNormY: Float,
    val ecefNormZ: Float,
)

data class OrbitTrack(
    val noradId: Int,
    val pastPoints: FloatArray,   // packed x,y,z in GL coords
    val futurePoints: FloatArray, // packed x,y,z in GL coords
    val footprintPoints: FloatArray, // packed x,y,z nadir coverage ring
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OrbitTrack) return false
        return noradId == other.noradId &&
            pastPoints.contentEquals(other.pastPoints) &&
            futurePoints.contentEquals(other.futurePoints) &&
            footprintPoints.contentEquals(other.footprintPoints)
    }

    override fun hashCode(): Int {
        var result = noradId
        result = 31 * result + pastPoints.contentHashCode()
        result = 31 * result + futurePoints.contentHashCode()
        result = 31 * result + footprintPoints.contentHashCode()
        return result
    }
}

data class WikidataMissionInfo(
    val noradId: Int,
    val title: String? = null,
    val descriptionEs: String? = null,
    val operatorName: String? = null,
    val launchVehicle: String? = null,
    val manufacturer: String? = null,
    val massKg: String? = null,
    val imageUrl: String? = null,
    val wikipediaUrl: String? = null,
    val wikidataUrl: String? = null,
)
