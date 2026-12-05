package com.example

import com.example.model.OperationalStatus
import com.example.model.OrbitRegime
import com.example.model.SatelliteRecord
import com.example.model.SpaceAgency
import com.example.orbital.Sgp4Propagator
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class OrbitalTrackerUnitTest {

    @Test
    fun `propagates ISS with SGP4 and produces realistic altitude speed and orbit track`() {
        val epochStr = "2026-12-05T12:00:00.000000"
        val iss = SatelliteRecord(
            noradId = 25544,
            objectName = "ISS (ZARYA)",
            objectId = "1998-067A",
            agency = SpaceAgency.USA,
            ownerCode = "US",
            epochString = epochStr,
            epochJulianDay = Sgp4Propagator.parseIsoEpochToJulianDay(epochStr),
            meanMotion = 15.4956,
            eccentricity = 0.00065,
            inclinationDeg = 51.6416,
            raanDeg = 120.5,
            argPerigeeDeg = 45.2,
            meanAnomalyDeg = 180.0,
            bstar = 0.00012,
            meanMotionDot = 0.00015,
            meanMotionDdot = 0.0,
            revAtEpoch = 48500,
            launchDate = "1998-11-20",
            launchSiteCode = "TTMTR",
            launchSiteEs = "Cosmódromo de Baikonur (Kazajistán)",
            opsStatus = OperationalStatus.OPERATIONAL,
            apogeeKm = 420.0,
            perigeeKm = 415.0,
            periodMin = 92.9,
            rcs = 402.5,
            orbitRegime = OrbitRegime.LEO,
            isInstitutional = true,
            categoryEs = "Estación Espacial",
        )

        val satRec = Sgp4Propagator.initSatRec(iss)
        val propTime = Sgp4Propagator.calendarToJulianDay(2026, 12, 5, 12, 30, 0.0)
        val propMillis = ((propTime - 2440587.5) * 86400000.0).toLong()
        val state = Sgp4Propagator.propagate(satRec, propMillis)

        assertNotNull(state)
        assertTrue("ISS alt should be ~380-460km, got ${state!!.altKm}", state.altKm in 380.0..460.0)
        assertTrue("ISS speed should be ~7.66 km/s, got ${state.velocityKmS}", state.velocityKmS in 7.4..7.9)
        assertTrue(state.latDeg in -55.0..55.0)

        val track = Sgp4Propagator.computeOrbitTrack(satRec, propMillis)
        assertNotNull(track)
        assertTrue(track!!.futurePoints.size >= 300)
        assertTrue(track.footprintPoints.size >= 180)
    }

    @Test
    fun `sun direction vector and subsolar lat lon are valid`() {
        val sun = Sgp4Propagator.computeSunDirectionGl(1796508000000L)
        val len = sqrt(sun[0] * sun[0] + sun[1] * sun[1] + sun[2] * sun[2])
        assertTrue(abs(len - 1.0f) < 0.01f)

        val subsolar = Sgp4Propagator.computeSubsolarLatLon(1796508000000L)
        assertTrue(subsolar[0] in -23.5..23.5)
        assertTrue(subsolar[1] in -180.0..180.0)
    }

    @Test
    fun `generates valid 69-char TLE lines from SatelliteRecord`() {
        val iss = SatelliteRecord(
            noradId = 25544,
            objectName = "ISS (ZARYA)",
            objectId = "1998-067A",
            agency = SpaceAgency.USA,
            ownerCode = "US",
            epochString = "2026-12-05T12:00:00.000000",
            epochJulianDay = Sgp4Propagator.parseIsoEpochToJulianDay("2026-12-05T12:00:00.000000"),
            meanMotion = 15.4956,
            eccentricity = 0.00065,
            inclinationDeg = 51.6416,
            raanDeg = 120.5,
            argPerigeeDeg = 45.2,
            meanAnomalyDeg = 180.0,
            bstar = 0.00012,
            meanMotionDot = 0.00015,
            meanMotionDdot = 0.0,
            revAtEpoch = 48500,
            launchDate = "1998-11-20",
            launchSiteCode = "TTMTR",
            launchSiteEs = "Cosmódromo de Baikonur (Kazajistán)",
            opsStatus = OperationalStatus.OPERATIONAL,
            apogeeKm = 420.0,
            perigeeKm = 415.0,
            periodMin = 92.9,
            rcs = 402.5,
            orbitRegime = OrbitRegime.LEO,
            isInstitutional = true,
            categoryEs = "Estación Espacial",
        )
        val elements = iss.toSgp4Elements()
        assertTrue(elements.noradId == 25544)
        assertTrue(elements.meanMotionRevPerDay == 15.4956)

        val (l1, l2) = Sgp4Propagator.toTleLines(iss)
        assertTrue("Line 1 length ${l1.length}: $l1", l1.length == 69)
        assertTrue("Line 2 length ${l2.length}: $l2", l2.length == 69)
        assertTrue(l1.startsWith("1 25544U 98067A"))
        assertTrue(l2.startsWith("2 25544 "))
    }
}
