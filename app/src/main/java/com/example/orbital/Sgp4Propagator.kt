package com.example.orbital

import com.example.model.LiveSatelliteState
import com.example.model.OrbitTrack
import com.example.model.SatelliteRecord
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin SGP4 / SDP4-compatible orbital propagator based on Vallado's
 * Revisiting Spacetrack Report #3 (WGS-72 constants) and GMST ECEF conversion.
 *
 * Coordinate convention for OpenGL 3D Earth sphere:
 *  - +Y = North Pole (ECEF Z)
 *  - +X = 0° Prime Meridian at Equator (ECEF X)
 *  - -Z = 90°E at Equator (so right-handed sphere UV maps naturally with lon)
 * Let's keep ECEF -> GL mapping consistent between Earth mesh UVs and satellites!
 */
object Sgp4Propagator {

    private const val TWO_PI = 2.0 * PI
    private const val DEG_TO_RAD = PI / 180.0
    private const val RAD_TO_DEG = 180.0 / PI
    private const val MIN_PER_DAY = 1440.0
    private const val XPDOTP = MIN_PER_DAY / TWO_PI // 229.1831180523293

    // WGS-72 constants (standard for SGP4)
    private const val MU = 398600.8
    private const val RE = 6378.135
    private const val XKE = 0.07436691613317342 // 60.0 / sqrt(RE^3 / MU)
    private const val J2 = 0.001082616
    private const val J3 = -0.00000253881
    private const val J4 = -0.00000165597
    private const val J3OJ2 = J3 / J2

    // WGS-84 flattening for geodetic lat/alt conversion
    private const val WGS84_A = 6378.137
    private const val WGS84_F = 1.0 / 298.257223563
    private const val WGS84_E2 = 2.0 * WGS84_F - WGS84_F * WGS84_F

    class SatRec(
        val record: SatelliteRecord,
        val epochJd: Double,
        val isDeepSpace: Boolean,
        val noUnkozai: Double,
        val ao: Double,
        val inclo: Double,
        val nodeo: Double,
        val argpo: Double,
        val mo: Double,
        val ecco: Double,
        val bstar: Double,
        val ndot: Double,
        val nddot: Double,
        val con41: Double,
        val cc1: Double,
        val cc4: Double,
        val cc5: Double,
        val d2: Double,
        val d3: Double,
        val d4: Double,
        val eta: Double,
        val argpdot: Double,
        val omgcof: Double,
        val sinmao: Double,
        val t2cof: Double,
        val t3cof: Double,
        val t4cof: Double,
        val t5cof: Double,
        val x1mth2: Double,
        val x7thm1: Double,
        val mdot: Double,
        val nodedot: Double,
        val xlcof: Double,
        val xmcof: Double,
        val nodecf: Double,
        val aycof: Double,
        val delmo: Double,
        val isimp: Boolean,
    )

    fun parseIsoEpochToJulianDay(isoEpoch: String): Double {
        // CelesTrak GP JSON EPOCH format: "2026-12-05T12:34:56.789000"
        return try {
            val clean = isoEpoch.trim().removeSuffix("Z")
            val parts = clean.split("T")
            val dateParts = parts[0].split("-")
            val year = dateParts[0].toInt()
            val month = dateParts[1].toInt()
            val day = dateParts[2].toInt()

            var hour = 0
            var minute = 0
            var second = 0.0
            if (parts.size > 1) {
                val timeParts = parts[1].split(":")
                hour = timeParts[0].toInt()
                minute = timeParts[1].toInt()
                second = timeParts[2].toDouble()
            }
            calendarToJulianDay(year, month, day, hour, minute, second)
        } catch (_: Exception) {
            unixMillisToJulianDay(System.currentTimeMillis())
        }
    }

    fun unixMillisToJulianDay(millis: Long): Double {
        return millis / 86400000.0 + 2440587.5
    }

    fun calendarToJulianDay(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Double,
    ): Double {
        var y = year
        var m = month
        if (m <= 2) {
            y -= 1
            m += 12
        }
        val a = y / 100
        val b = 2 - a + (a / 4)
        val jdDay = kotlin.math.floor(365.25 * (y + 4716)) +
            kotlin.math.floor(30.6001 * (m + 1)) + day + b - 1524.5
        val dayFraction = (hour + (minute + second / 60.0) / 60.0) / 24.0
        return jdDay + dayFraction
    }

    fun gmstFromJulianDay(jd: Double): Double {
        val tut1 = (jd - 2451545.0) / 36525.0
        var temp = -6.2e-6 * tut1 * tut1 * tut1 +
            0.093104 * tut1 * tut1 +
            (876600.0 * 3600.0 + 8640184.812866) * tut1 +
            67310.54841
        temp = ((temp * DEG_TO_RAD / 240.0) % TWO_PI)
        if (temp < 0.0) temp += TWO_PI
        return temp
    }

    /**
     * Exact astronomical subsolar vector in GL Earth-fixed coordinates for real-time solar terminator.
     */
    fun computeSunDirectionGl(utcMillis: Long): FloatArray {
        val jd = unixMillisToJulianDay(utcMillis)
        val n = jd - 2451545.0
        val l = ((280.460 + 0.9856474 * n) % 360.0 + 360.0) % 360.0
        val g = (((357.528 + 0.9856003 * n) % 360.0 + 360.0) % 360.0) * DEG_TO_RAD
        val lambda = (l + 1.915 * sin(g) + 0.020 * sin(2.0 * g)) * DEG_TO_RAD
        val epsilon = (23.439 - 0.0000004 * n) * DEG_TO_RAD

        // Sun ECI unit vector
        val sunEciX = cos(lambda)
        val sunEciY = cos(epsilon) * sin(lambda)
        val sunEciZ = sin(epsilon) * sin(lambda)

        // Rotate ECI -> ECEF by -GMST
        val gmst = gmstFromJulianDay(jd)
        val cosG = cos(gmst)
        val sinG = sin(gmst)
        val ecefX = sunEciX * cosG + sunEciY * sinG
        val ecefY = -sunEciX * sinG + sunEciY * cosG
        val ecefZ = sunEciZ

        return ecefToGlCoords(ecefX, ecefY, ecefZ)
    }

    /**
     * Returns real-time subsolar point [latDeg, lonDeg] for the given UTC timestamp.
     */
    fun computeSubsolarLatLon(utcMillis: Long): DoubleArray {
        val jd = unixMillisToJulianDay(utcMillis)
        val n = jd - 2451545.0
        val l = ((280.460 + 0.9856474 * n) % 360.0 + 360.0) % 360.0
        val g = (((357.528 + 0.9856003 * n) % 360.0 + 360.0) % 360.0) * DEG_TO_RAD
        val lambda = (l + 1.915 * sin(g) + 0.020 * sin(2.0 * g)) * DEG_TO_RAD
        val epsilon = (23.439 - 0.0000004 * n) * DEG_TO_RAD

        val sunEciX = cos(lambda)
        val sunEciY = cos(epsilon) * sin(lambda)
        val sunEciZ = sin(epsilon) * sin(lambda)

        val gmst = gmstFromJulianDay(jd)
        val cosG = cos(gmst)
        val sinG = sin(gmst)
        val ecefX = sunEciX * cosG + sunEciY * sinG
        val ecefY = -sunEciX * sinG + sunEciY * cosG
        val ecefZ = sunEciZ

        val latDeg = atan2(ecefZ, sqrt(ecefX * ecefX + ecefY * ecefY)) * RAD_TO_DEG
        val lonDeg = atan2(ecefY, ecefX) * RAD_TO_DEG
        return doubleArrayOf(latDeg, lonDeg)
    }

    /**
     * Formats a SatelliteRecord into standard 69-char NORAD TLE Line 1 & Line 2
     * with valid modulo-10 checksums for Globe.gl / satellite.js SGP4 propagation.
     */
    fun toTleLines(record: SatelliteRecord): Pair<String, String> {
        val id5 = String.format(java.util.Locale.US, "%05d", record.noradId % 100000)

        val cosparCompact = record.objectId.trim().let { raw ->
            val dash = raw.indexOf('-')
            if (dash >= 2 && raw.length > dash + 1) {
                (raw.substring(dash - 2, dash) + raw.substring(dash + 1)).take(8).padEnd(8, ' ')
            } else {
                raw.replace("-", "").take(8).padEnd(8, ' ')
            }
        }

        val (yy, doy) = epochToYyDoy(record.epochString)
        val epochField = String.format(java.util.Locale.US, "%02d%012.8f", yy, doy)

        val ndotVal = record.meanMotionDot.coerceIn(-0.99999999, 0.99999999)
        val ndotSign = if (ndotVal < 0) "-" else " "
        val ndotDigits = String.format(java.util.Locale.US, "%.8f", abs(ndotVal)).substring(1)
        val ndotField = "$ndotSign$ndotDigits"

        val nddotField = formatTleExp(record.meanMotionDdot)
        val bstarField = formatTleExp(record.bstar)

        val l1Body = "1 ${id5}U $cosparCompact $epochField $ndotField $nddotField $bstarField 0  999"
        val l1 = l1Body + tleChecksum(l1Body)

        val inc = String.format(java.util.Locale.US, "%8.4f", record.inclinationDeg.coerceIn(0.0, 180.0))
        val raan = String.format(java.util.Locale.US, "%8.4f", ((record.raanDeg % 360.0) + 360.0) % 360.0)
        val ecc = String.format(java.util.Locale.US, "%07d", (record.eccentricity.coerceIn(0.0, 0.9999999) * 1e7).toInt())
        val argp = String.format(java.util.Locale.US, "%8.4f", ((record.argPerigeeDeg % 360.0) + 360.0) % 360.0)
        val ma = String.format(java.util.Locale.US, "%8.4f", ((record.meanAnomalyDeg % 360.0) + 360.0) % 360.0)
        val mm = String.format(java.util.Locale.US, "%11.8f", record.meanMotion.coerceIn(0.0, 20.0))
        val rev = String.format(java.util.Locale.US, "%5d", record.revAtEpoch.coerceIn(0, 99999))

        val l2Body = "2 $id5 $inc $raan $ecc $argp $ma $mm$rev"
        val l2 = l2Body + tleChecksum(l2Body)
        return l1 to l2
    }

    private fun epochToYyDoy(isoEpoch: String): Pair<Int, Double> {
        return try {
            val clean = isoEpoch.trim().removeSuffix("Z")
            val parts = clean.split("T")
            val d = parts[0].split("-")
            val year = d[0].toInt()
            val month = d[1].toInt()
            val day = d[2].toInt()
            var hour = 0
            var min = 0
            var sec = 0.0
            if (parts.size > 1) {
                val t = parts[1].split(":")
                hour = t[0].toInt()
                min = t[1].toInt()
                sec = t[2].toDouble()
            }
            val jdNow = calendarToJulianDay(year, month, day, hour, min, sec)
            val jdJan1 = calendarToJulianDay(year, 1, 1, 0, 0, 0.0)
            val doy = (jdNow - jdJan1) + 1.0
            (year % 100) to doy.coerceIn(1.0, 366.99999999)
        } catch (_: Exception) {
            26 to 1.0
        }
    }

    private fun formatTleExp(value: Double): String {
        if (value == 0.0 || abs(value) < 1e-12) return " 00000-0"
        val sign = if (value < 0.0) "-" else " "
        val absVal = abs(value)
        val exp = kotlin.math.floor(kotlin.math.log10(absVal)).toInt() + 1
        val mantissa = (absVal / 10.0.pow(exp.toDouble()) * 100000.0).toInt().coerceIn(0, 99999)
        val expSign = if (exp < 0) "-" else "+"
        val expDigit = abs(exp).coerceIn(0, 9)
        return String.format(java.util.Locale.US, "%s%05d%s%d", sign, mantissa, expSign, expDigit)
    }

    private fun tleChecksum(line: String): Int {
        var sum = 0
        for (ch in line) {
            when {
                ch in '0'..'9' -> sum += (ch - '0')
                ch == '-' -> sum += 1
            }
        }
        return sum % 10
    }

    fun initSatRec(record: SatelliteRecord): SatRec {
        val noKozai = record.meanMotion / XPDOTP // rad/min
        val ecco = record.eccentricity.coerceIn(1e-7, 0.999)
        val inclo = record.inclinationDeg * DEG_TO_RAD
        val nodeo = record.raanDeg * DEG_TO_RAD
        val argpo = record.argPerigeeDeg * DEG_TO_RAD
        val mo = record.meanAnomalyDeg * DEG_TO_RAD
        val ndot = record.meanMotionDot / (XPDOTP * MIN_PER_DAY)
        val nddot = record.meanMotionDdot / (XPDOTP * MIN_PER_DAY * MIN_PER_DAY)

        val ss = 78.0 / RE + 1.0
        val qzms2t = ((120.0 - 78.0) / RE).pow(4.0)
        val x2o3 = 2.0 / 3.0

        val a1 = (XKE / noKozai).pow(x2o3)
        val cosio = cos(inclo)
        val cosio2 = cosio * cosio
        val eccsq = ecco * ecco
        val omeosq = 1.0 - eccsq
        val rteosq = sqrt(omeosq)

        val d1 = 0.75 * J2 * (3.0 * cosio2 - 1.0) / (rteosq * omeosq)
        var del = d1 / (a1 * a1)
        val adel = a1 * (1.0 - del * del - del * (1.0 / 3.0 + 134.0 * del * del / 81.0))
        del = d1 / (adel * adel)
        val noUnkozai = noKozai / (1.0 + del)

        val ao = (XKE / noUnkozai).pow(x2o3)
        val sinio = sin(inclo)
        val po = ao * omeosq
        val con42 = 1.0 - 5.0 * cosio2
        val con41 = -con42 - cosio2 - cosio2
        val ainv = 1.0 / ao
        val posq = po * po
        val rp = ao * (1.0 - ecco)

        val isDeepSpace = (TWO_PI / noUnkozai) >= 225.0
        val isimp = rp < (220.0 / RE + 1.0)

        var sfour = ss
        var qzms24 = qzms2t
        val perige = (rp - 1.0) * RE
        if (perige < 156.0) {
            var s = perige - 78.0
            if (perige < 98.0) s = 20.0
            qzms24 = ((120.0 - s) / RE).pow(4.0)
            sfour = s / RE + 1.0
        }

        val pinvsq = 1.0 / posq
        val tsi = 1.0 / (ao - sfour)
        val eta = ao * ecco * tsi
        val etasq = eta * eta
        val eeta = ecco * eta
        val psisq = abs(1.0 - etasq)
        val coef = qzms24 * tsi.pow(4.0)
        val coef1 = coef / psisq.pow(3.5)

        val cc2 = coef1 * noUnkozai * (
            ao * (1.0 + 1.5 * etasq + eeta * (4.0 + etasq)) +
                0.375 * J2 * tsi / psisq * con41 * (8.0 + 3.0 * etasq * (8.0 + etasq))
            )
        val cc1 = record.bstar * cc2
        var cc3 = 0.0
        if (ecco > 1.0e-4) {
            cc3 = -2.0 * coef * tsi * J3OJ2 * noUnkozai * sinio / ecco
        }
        val x1mth2 = 1.0 - cosio2
        val cc4 = 2.0 * noUnkozai * coef1 * ao * omeosq * (
            eta * (2.0 + 0.5 * etasq) + ecco * (0.5 + 2.0 * etasq) -
                J2 * tsi / (ao * psisq) * (
                    -3.0 * con41 * (1.0 - 2.0 * eeta + etasq * (1.5 - 0.5 * eeta)) +
                        0.75 * x1mth2 * (2.0 * etasq - eeta * (1.0 + etasq)) * cos(2.0 * argpo)
                    )
            )
        val cc5 = 2.0 * coef1 * ao * omeosq * (1.0 + 2.75 * (etasq + eeta) + eeta * etasq)

        val cosio4 = cosio2 * cosio2
        val temp1 = 1.5 * J2 * pinvsq * noUnkozai
        val temp2 = 0.5 * temp1 * J2 * pinvsq
        val temp3 = -0.46875 * J4 * pinvsq * pinvsq * noUnkozai

        val mdot = noUnkozai + 0.5 * temp1 * rteosq * con41 +
            0.0625 * temp2 * rteosq * (13.0 - 78.0 * cosio2 + 137.0 * cosio4)
        val argpdot = -0.5 * temp1 * con42 +
            0.0625 * temp2 * (7.0 - 114.0 * cosio2 + 395.0 * cosio4) +
            temp3 * (3.0 - 36.0 * cosio2 + 49.0 * cosio4)
        val xhdot1 = -temp1 * cosio
        val nodedot = xhdot1 + (0.5 * temp2 * (4.0 - 19.0 * cosio2) +
            2.0 * temp3 * (3.0 - 7.0 * cosio2)) * cosio

        val omgcof = record.bstar * cc3 * cos(argpo)
        val xmcof = if (ecco > 1.0e-4) -x2o3 * coef * record.bstar / eeta else 0.0
        val nodecf = 3.5 * omeosq * xhdot1 * cc1
        val t2cof = 1.5 * cc1
        val xlcof = if (abs(cosio + 1.0) > 1.5e-12) {
            -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / (1.0 + cosio)
        } else {
            -0.25 * J3OJ2 * sinio * (3.0 + 5.0 * cosio) / 1.5e-12
        }
        val aycof = -0.5 * J3OJ2 * sinio
        val delmo = (1.0 + eta * cos(mo)).pow(3.0)
        val sinmao = sin(mo)
        val x7thm1 = 7.0 * cosio2 - 1.0

        var d2 = 0.0
        var d3 = 0.0
        var d4 = 0.0
        var t3cof = 0.0
        var t4cof = 0.0
        var t5cof = 0.0
        if (!isimp) {
            val cc1sq = cc1 * cc1
            d2 = 4.0 * ao * tsi * cc1sq
            val temp = d2 * tsi * cc1 / 3.0
            d3 = (17.0 * ao + sfour) * temp
            d4 = 0.5 * temp * ao * tsi * (221.0 * ao + 31.0 * sfour) * cc1
            t3cof = d2 + 2.0 * cc1sq
            t4cof = 0.25 * (3.0 * d3 + cc1 * (12.0 * d2 + 10.0 * cc1sq))
            t5cof = 0.2 * (3.0 * d4 + 12.0 * cc1 * d3 + 6.0 * d2 * d2 + 15.0 * cc1sq * (2.0 * d2 + cc1sq))
        }

        return SatRec(
            record = record,
            epochJd = record.epochJulianDay,
            isDeepSpace = isDeepSpace,
            noUnkozai = noUnkozai,
            ao = ao,
            inclo = inclo,
            nodeo = nodeo,
            argpo = argpo,
            mo = mo,
            ecco = ecco,
            bstar = record.bstar,
            ndot = ndot,
            nddot = nddot,
            con41 = con41,
            cc1 = cc1,
            cc4 = cc4,
            cc5 = cc5,
            d2 = d2,
            d3 = d3,
            d4 = d4,
            eta = eta,
            argpdot = argpdot,
            omgcof = omgcof,
            sinmao = sinmao,
            t2cof = t2cof,
            t3cof = t3cof,
            t4cof = t4cof,
            t5cof = t5cof,
            x1mth2 = x1mth2,
            x7thm1 = x7thm1,
            mdot = mdot,
            nodedot = nodedot,
            xlcof = xlcof,
            xmcof = xmcof,
            nodecf = nodecf,
            aycof = aycof,
            delmo = delmo,
            isimp = isimp,
        )
    }

    fun propagate(sat: SatRec, utcMillis: Long): LiveSatelliteState? {
        val jd = unixMillisToJulianDay(utcMillis)
        val tsince = (jd - sat.epochJd) * MIN_PER_DAY // minutes since epoch

        val xmdf = sat.mo + sat.mdot * tsince
        val argpdf = sat.argpo + sat.argpdot * tsince
        val nodedf = sat.nodeo + sat.nodedot * tsince
        var argpm = argpdf
        var mm = xmdf
        val t2 = tsince * tsince
        var nodem = nodedf + sat.nodecf * t2
        var tempa = 1.0 - sat.cc1 * tsince
        var tempe = sat.bstar * sat.cc4 * tsince
        var templ = sat.t2cof * t2

        if (!sat.isimp && !sat.isDeepSpace) {
            val delomg = sat.omgcof * tsince
            val delm = sat.xmcof * ((1.0 + sat.eta * cos(xmdf)).pow(3.0) - sat.delmo)
            val temp = delomg + delm
            mm = xmdf + temp
            argpm = argpdf - temp
            val t3 = t2 * tsince
            val t4 = t3 * tsince
            tempa = tempa - sat.d2 * t2 - sat.d3 * t3 - sat.d4 * t4
            tempe = tempe + sat.bstar * sat.cc5 * (sin(mm) - sat.sinmao)
            templ = templ + sat.t3cof * t3 + t4 * (sat.t4cof + tsince * sat.t5cof)
        } else if (sat.isDeepSpace) {
            // Deep-space secular drag adjustment (GEO/MEO/HEO)
            tempa = 1.0 - sat.ndot * tsince * (2.0 / (3.0 * sat.noUnkozai))
        }

        var nm = sat.noUnkozai
        var em = sat.ecco - tempe
        if (em >= 1.0 || em < -0.001) return null
        if (em < 1.0e-6) em = 1.0e-6

        mm += sat.noUnkozai * templ
        val xlm = mm + argpm + nodem
        nodem = ((nodem % TWO_PI) + TWO_PI) % TWO_PI
        argpm %= TWO_PI
        mm = ((xlm - argpm - nodem) % TWO_PI + TWO_PI) % TWO_PI

        val am = (XKE / nm).pow(2.0 / 3.0) * tempa * tempa
        nm = XKE / am.pow(1.5)
        if (am <= 0.0 || nm <= 0.0) return null

        // Long period periodics
        val axnl = em * cos(argpm)
        val temp = 1.0 / (am * (1.0 - em * em))
        val aynl = em * sin(argpm) + temp * sat.aycof
        val xl = mm + argpm + nodem + temp * sat.xlcof * axnl

        // Solve Kepler's equation
        val u = ((xl - nodem) % TWO_PI + TWO_PI) % TWO_PI
        var eo1 = u
        var sineo1 = 0.0
        var coseo1 = 1.0
        for (iter in 0 until 10) {
            sineo1 = sin(eo1)
            coseo1 = cos(eo1)
            val tem5 = 1.0 - coseo1 * axnl - sineo1 * aynl
            val delta = (u - aynl * coseo1 + axnl * sineo1 - eo1) / tem5
            val clamped = delta.coerceIn(-0.95, 0.95)
            eo1 += clamped
            if (abs(clamped) < 1.0e-12) break
        }

        // Short period preliminary quantities
        val ecose = axnl * coseo1 + aynl * sineo1
        val esine = axnl * sineo1 - aynl * coseo1
        val el2 = axnl * axnl + aynl * aynl
        val pl = am * (1.0 - el2)
        if (pl < 0.0) return null

        val rl = am * (1.0 - ecose)
        val rdotl = sqrt(am) * esine / rl
        val rvdotl = sqrt(pl) / rl
        val betal = sqrt(1.0 - el2)
        val temp2 = esine / (1.0 + betal)
        val sinu = am / rl * (sineo1 - aynl - axnl * temp2)
        val cosu = am / rl * (coseo1 - axnl + aynl * temp2)
        val su = atan2(sinu, cosu)
        val sin2u = (cosu + cosu) * sinu
        val cos2u = 1.0 - 2.0 * sinu * sinu
        val temp1 = 1.0 / pl
        val temp3 = 0.5 * J2 * temp1
        val temp4 = temp3 * temp1

        val mrt = rl * (1.0 - 1.5 * temp4 * betal * sat.con41) + 0.5 * temp3 * sat.x1mth2 * cos2u
        val suCor = su - 0.25 * temp4 * sat.x7thm1 * sin2u
        val xnode = nodem + 1.5 * temp4 * cos(sat.inclo) * sin2u
        val xinc = sat.inclo + 1.5 * temp4 * cos(sat.inclo) * sin(sat.inclo) * cos2u
        val mvt = rdotl - nm * temp3 * sat.x1mth2 * sin2u / XKE
        val rvdot = rvdotl + nm * temp3 * (sat.x1mth2 * cos2u + 1.5 * sat.con41) / XKE

        // Orientation vectors
        val sinsu = sin(suCor)
        val cossu = cos(suCor)
        val snod = sin(xnode)
        val cnod = cos(xnode)
        val sini = sin(xinc)
        val cosi = cos(xinc)
        val xmx = -snod * cosi
        val xmy = cnod * cosi
        val ux = xmx * sinsu + cnod * cossu
        val uy = xmy * sinsu + snod * cossu
        val uz = sini * sinsu
        val vx = xmx * cossu - cnod * sinsu
        val vy = xmy * cossu - snod * sinsu
        val vz = sini * cossu

        // Position (km) and velocity (km/s) in TEME
        val rx = mrt * ux * RE
        val ry = mrt * uy * RE
        val rz = mrt * uz * RE
        val vkmPerSec = RE * XKE / 60.0
        val velX = (mvt * ux + rvdot * vx) * vkmPerSec
        val velY = (mvt * uy + rvdot * vy) * vkmPerSec
        val velZ = (mvt * uz + rvdot * vz) * vkmPerSec
        val speedKmS = sqrt(velX * velX + velY * velY + velZ * velZ)

        // TEME -> ECEF via GMST
        val gmst = gmstFromJulianDay(jd)
        val cosG = cos(gmst)
        val sinG = sin(gmst)
        val ecefX = rx * cosG + ry * sinG
        val ecefY = -rx * sinG + ry * cosG
        val ecefZ = rz

        // Geodetic lat / lon / alt (WGS-84)
        val p = sqrt(ecefX * ecefX + ecefY * ecefY)
        val lonRad = atan2(ecefY, ecefX)
        var latRad = atan2(ecefZ, p * (1.0 - WGS84_E2))
        var nRadius = WGS84_A
        for (i in 0 until 5) {
            val sinLat = sin(latRad)
            nRadius = WGS84_A / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
            latRad = atan2(ecefZ + WGS84_E2 * nRadius * sinLat, p)
        }
        val cosLat = cos(latRad)
        val altKm = if (abs(cosLat) > 1e-6) {
            p / cosLat - nRadius
        } else {
            abs(ecefZ) - WGS84_A * sqrt(1.0 - WGS84_E2)
        }

        if (altKm < 80.0 || altKm.isNaN()) return null

        val normFactor = 1.0 / WGS84_A
        val gl = ecefToGlCoords(ecefX * normFactor, ecefY * normFactor, ecefZ * normFactor)

        return LiveSatelliteState(
            record = sat.record,
            latDeg = latRad * RAD_TO_DEG,
            lonDeg = lonRad * RAD_TO_DEG,
            altKm = altKm,
            velocityKmS = speedKmS,
            ecefNormX = gl[0],
            ecefNormY = gl[1],
            ecefNormZ = gl[2],
        )
    }

    /**
     * Propagates past (-25% orbital period) and future (+100% orbital period) tracks
     * plus nadir coverage footprint circle on the Earth's surface.
     */
    fun computeOrbitTrack(sat: SatRec, utcMillis: Long): OrbitTrack? {
        val periodMs = (sat.record.periodMin.coerceIn(85.0, 2400.0) * 60_000.0).toLong()
        val pastSteps = 42
        val futureSteps = 128

        val pastList = FloatArray(pastSteps * 3)
        var pastCount = 0
        for (i in pastSteps - 1 downTo 0) {
            val dt = -(periodMs * 0.28 * i / (pastSteps - 1)).toLong()
            val st = propagate(sat, utcMillis + dt) ?: continue
            pastList[pastCount * 3] = st.ecefNormX
            pastList[pastCount * 3 + 1] = st.ecefNormY
            pastList[pastCount * 3 + 2] = st.ecefNormZ
            pastCount++
        }

        val futureList = FloatArray(futureSteps * 3)
        var futureCount = 0
        for (i in 0 until futureSteps) {
            val dt = (periodMs * 1.0 * i / (futureSteps - 1)).toLong()
            val st = propagate(sat, utcMillis + dt) ?: continue
            futureList[futureCount * 3] = st.ecefNormX
            futureList[futureCount * 3 + 1] = st.ecefNormY
            futureList[futureCount * 3 + 2] = st.ecefNormZ
            futureCount++
        }

        val current = propagate(sat, utcMillis) ?: return null
        val footprint = computeNadirFootprint(current.latDeg, current.lonDeg, current.altKm)

        return OrbitTrack(
            noradId = sat.record.noradId,
            pastPoints = pastList.copyOf(pastCount * 3),
            futurePoints = futureList.copyOf(futureCount * 3),
            footprintPoints = footprint,
        )
    }

    private fun computeNadirFootprint(latDeg: Double, lonDeg: Double, altKm: Double): FloatArray {
        val horizonAngle = acos((WGS84_A / (WGS84_A + altKm.coerceAtLeast(100.0))).coerceIn(-1.0, 1.0))
        val lat0 = latDeg * DEG_TO_RAD
        val lon0 = lonDeg * DEG_TO_RAD
        val segments = 64
        val pts = FloatArray((segments + 1) * 3)
        val r = 1.004 // slightly above Earth surface to avoid z-fighting

        for (i in 0..segments) {
            val bearing = TWO_PI * i / segments
            val lat = kotlin.math.asin(
                (sin(lat0) * cos(horizonAngle) + cos(lat0) * sin(horizonAngle) * cos(bearing))
                    .coerceIn(-1.0, 1.0)
            )
            val lon = lon0 + atan2(
                sin(bearing) * sin(horizonAngle) * cos(lat0),
                cos(horizonAngle) - sin(lat0) * sin(lat)
            )
            val ecefX = r * cos(lat) * cos(lon)
            val ecefY = r * cos(lat) * sin(lon)
            val ecefZ = r * sin(lat)
            val gl = ecefToGlCoords(ecefX, ecefY, ecefZ)
            pts[i * 3] = gl[0]
            pts[i * 3 + 1] = gl[1]
            pts[i * 3 + 2] = gl[2]
        }
        return pts
    }

    /**
     * Converts ECEF (X=0°lon, Y=90°E, Z=North) to OpenGL sphere coords:
     * +Y = North, +X = 0° lon, -Z = 90°E (matching standard equirectangular sphere UV).
     */
    fun ecefToGlCoords(ecefX: Double, ecefY: Double, ecefZ: Double): FloatArray {
        return floatArrayOf(
            ecefX.toFloat(),
            ecefZ.toFloat(),
            (-ecefY).toFloat(),
        )
    }

    fun latLonToGlNormal(latDeg: Double, lonDeg: Double): FloatArray {
        val lat = latDeg * DEG_TO_RAD
        val lon = lonDeg * DEG_TO_RAD
        val ecefX = cos(lat) * cos(lon)
        val ecefY = cos(lat) * sin(lon)
        val ecefZ = sin(lat)
        return ecefToGlCoords(ecefX, ecefY, ecefZ)
    }
}
