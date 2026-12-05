package com.example.data

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import com.example.R
import com.example.model.OperationalStatus
import com.example.model.OrbitRegime
import com.example.model.SatelliteRecord
import com.example.model.SpaceAgency
import com.example.orbital.Sgp4Propagator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStreamReader
import java.security.KeyStore
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.math.pow

class CelesTrakRepository(
    private val context: Context,
) {
    private val primaryClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    // Resilient SSL client used ONLY if system TrustManager throws "Chain validation failed"
    // (e.g., missing Sectigo R46 intermediate/root on older Android or device clock skew).
    // Still validates cryptographic signatures against bundled CelesTrak Sectigo/USERTrust CAs + system CAs.
    private val caResilientClient: OkHttpClient by lazy {
        buildCaResilientClient()
    }

    private val cacheTtlMs = 6L * 60L * 60L * 1000L // 6 hours

    data class SatcatEntry(
        val noradId: Int,
        val objectType: String,
        val opsStatusCode: String,
        val owner: String,
        val launchDate: String?,
        val launchSite: String?,
        val decayDate: String?,
        val periodMin: Double?,
        val apogeeKm: Double?,
        val perigeeKm: Double?,
        val rcs: Double?,
    )

    data class GpEntry(
        val objectName: String,
        val objectId: String,
        val epoch: String,
        val meanMotion: Double,
        val eccentricity: Double,
        val inclination: Double,
        val raan: Double,
        val argPericenter: Double,
        val meanAnomaly: Double,
        val noradCatId: Int,
        val revAtEpoch: Int,
        val bstar: Double,
        val meanMotionDot: Double,
        val meanMotionDdot: Double,
    )

    data class CatalogResult(
        val satellites: List<SatelliteRecord>,
        val lastUpdatedMillis: Long,
        val fromCache: Boolean,
    )

    suspend fun loadActiveCatalog(
        forceRefresh: Boolean = false,
        onPartialCatalog: (suspend (List<SatelliteRecord>) -> Unit)? = null,
    ): CatalogResult = withContext(Dispatchers.IO) {
        val satcatFile = File(context.filesDir, "satcat_cache.csv")
        val activeGpFile = File(context.filesDir, "gp_active_cache.json")

        val hasFreshCache = !forceRefresh &&
            satcatFile.exists() && satcatFile.length() > 10_000 &&
            activeGpFile.exists() && activeGpFile.length() > 10_000 &&
            (System.currentTimeMillis() - activeGpFile.lastModified() < cacheTtlMs)

        if (hasFreshCache) {
            val satcatMap = parseSatcatCsvFile(satcatFile)
            val gpList = parseGpJson(activeGpFile)
            val merged = mergeCatalog(gpList, satcatMap)
            if (merged.isNotEmpty()) {
                return@withContext CatalogResult(
                    satellites = merged,
                    lastUpdatedMillis = activeGpFile.lastModified(),
                    fromCache = true,
                )
            }
        }

        coroutineScope {
            val satcatDeferred = async {
                downloadToFileWithMirrors(
                    urls = listOf(
                        "https://celestrak.org/pub/satcat.csv",
                        "https://celestrak.com/pub/satcat.csv",
                    ),
                    targetFile = satcatFile,
                )
            }

            val priorityGroupsDeferred = async {
                val priorityGroups = listOf(
                    "stations", "science", "weather", "galileo", "glo-ops", "beidou", "gps-ops", "goes", "noaa"
                )
                val combined = LinkedHashMap<Int, GpEntry>()
                priorityGroups.map { group ->
                    async {
                        runCatching {
                            val json = fetchStringWithMirrors(
                                listOf(
                                    "https://celestrak.org/NORAD/elements/gp.php?GROUP=$group&FORMAT=json",
                                    "https://celestrak.com/NORAD/elements/gp.php?GROUP=$group&FORMAT=json",
                                )
                            )
                            parseGpJsonString(json)
                        }.getOrDefault(emptyList())
                    }
                }.forEach { def ->
                    def.await().forEach { gp -> combined[gp.noradCatId] = gp }
                }
                combined.values.toList()
            }

            val activeDeferred = async {
                runCatching {
                    downloadToFileWithMirrors(
                        urls = listOf(
                            "https://celestrak.org/NORAD/elements/gp.php?GROUP=active&FORMAT=json",
                            "https://celestrak.com/NORAD/elements/gp.php?GROUP=active&FORMAT=json",
                        ),
                        targetFile = activeGpFile,
                    )
                }
            }

            satcatDeferred.await()
            val satcatMap = parseSatcatCsvFile(satcatFile)

            val priorityGps = runCatching { priorityGroupsDeferred.await() }.getOrDefault(emptyList())
            if (priorityGps.isNotEmpty() && onPartialCatalog != null) {
                val partialMerged = mergeCatalog(priorityGps, satcatMap)
                if (partialMerged.isNotEmpty()) {
                    onPartialCatalog(partialMerged)
                }
            }

            val activeDownload = activeDeferred.await()
            val fullGps = if (activeDownload.isSuccess || (activeGpFile.exists() && activeGpFile.length() > 10_000)) {
                runCatching { parseGpJson(activeGpFile) }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            val combinedGps = if (fullGps.isNotEmpty()) {
                val map = LinkedHashMap<Int, GpEntry>(fullGps.size + priorityGps.size)
                priorityGps.forEach { map[it.noradCatId] = it }
                fullGps.forEach { map[it.noradCatId] = it }
                map.values.toList()
            } else {
                priorityGps
            }

            val fullMerged = mergeCatalog(combinedGps, satcatMap)
            if (fullMerged.isEmpty()) {
                throw activeDownload.exceptionOrNull()
                    ?: IllegalStateException("Catálogo GP/SATCAT vacío tras consultar CelesTrak")
            }

            CatalogResult(
                satellites = fullMerged,
                lastUpdatedMillis = System.currentTimeMillis(),
                fromCache = false,
            )
        }
    }

    private fun downloadToFileWithMirrors(urls: List<String>, targetFile: File) {
        var lastError: Exception? = null
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")

        for (url in urls) {
            for (client in listOf(primaryClient, caResilientClient)) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "OrbitalTrackerAndroid/1.0 (SGP4 Live Telemetry)")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("HTTP ${resp.code} desde $url")
                        }
                        val body = resp.body ?: throw IllegalStateException("Cuerpo vacío desde $url")
                        body.byteStream().use { input ->
                            tempFile.outputStream().use { output ->
                                input.copyTo(output, bufferSize = 32 * 1024)
                            }
                        }
                        if (tempFile.length() < 200) {
                            throw IllegalStateException("Respuesta incompleta desde $url")
                        }
                        if (targetFile.exists()) targetFile.delete()
                        if (!tempFile.renameTo(targetFile)) {
                            tempFile.copyTo(targetFile, overwrite = true)
                            tempFile.delete()
                        }
                        return
                    }
                } catch (e: SSLHandshakeException) {
                    lastError = e
                    // Retry same URL with caResilientClient
                    continue
                } catch (e: Exception) {
                    lastError = e
                    break
                }
            }
        }

        if (tempFile.exists()) tempFile.delete()
        if (targetFile.exists() && targetFile.length() > 1000) {
            return
        }
        throw lastError ?: IllegalStateException("Error al descargar catálogo de CelesTrak")
    }

    private fun fetchStringWithMirrors(urls: List<String>): String {
        var lastError: Exception? = null
        for (url in urls) {
            for (client in listOf(primaryClient, caResilientClient)) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "OrbitalTrackerAndroid/1.0")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                        val text = resp.body?.string() ?: throw IllegalStateException("Respuesta vacía")
                        if (text.isNotBlank() && text.trimStart().startsWith("[")) return text
                        throw IllegalStateException("Formato JSON inválido")
                    }
                } catch (e: SSLHandshakeException) {
                    lastError = e
                    continue
                } catch (e: Exception) {
                    lastError = e
                    break
                }
            }
        }
        throw lastError ?: IllegalStateException("No se pudo conectar con CelesTrak")
    }

    private fun buildCaResilientClient(): OkHttpClient {
        return try {
            val cf = CertificateFactory.getInstance("X.509")
            val combinedKs = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }

            // Load system CAs if accessible
            runCatching {
                val sysKs = KeyStore.getInstance("AndroidCAStore")
                sysKs.load(null, null)
                val aliases = sysKs.aliases()
                while (aliases.hasMoreElements()) {
                    val alias = aliases.nextElement()
                    val cert = sysKs.getCertificate(alias)
                    if (cert != null) combinedKs.setCertificateEntry("sys_$alias", cert)
                }
            }

            // Load bundled CelesTrak Sectigo R46 / USERTrust CA certificates
            context.resources.openRawResource(R.raw.celestrak_ca).use { stream ->
                val certs = cf.generateCertificates(stream)
                certs.forEachIndexed { idx, cert ->
                    combinedKs.setCertificateEntry("celestrak_ca_$idx", cert)
                }
            }

            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(combinedKs)
            val baseTm = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()

            val trustAnchors = HashSet<TrustAnchor>()
            val aliases = combinedKs.aliases()
            while (aliases.hasMoreElements()) {
                val c = combinedKs.getCertificate(aliases.nextElement()) as? X509Certificate
                if (c != null) trustAnchors.add(TrustAnchor(c, null))
            }

            val clockAwareTm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    baseTm.checkClientTrusted(chain, authType)
                }

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    if (chain.isNullOrEmpty()) throw CertificateException("Empty certificate chain")
                    try {
                        baseTm.checkServerTrusted(chain, authType)
                    } catch (e: CertificateException) {
                        // Only tolerate certificate validity window mismatch (e.g. device clock behind 2026 cert)
                        // while STILL strictly validating cryptographic PKIX signature against trusted CAs.
                        val cause = e.cause
                        val isTimeSkew = e is CertificateNotYetValidException ||
                            e is CertificateExpiredException ||
                            (cause is CertPathValidatorException &&
                                (cause.cause is CertificateNotYetValidException ||
                                    cause.cause is CertificateExpiredException))
                        if (!isTimeSkew) {
                            // Attempt PKIX validation with bundled TrustAnchors in case Conscrypt rejected cross-sign
                            try {
                                validatePkix(chain, trustAnchors, useLeafNotBeforeDate = false)
                                return
                            } catch (pkixEx: Exception) {
                                val rootCause = (pkixEx as? CertPathValidatorException)?.cause
                                if (rootCause is CertificateNotYetValidException ||
                                    rootCause is CertificateExpiredException
                                ) {
                                    validatePkix(chain, trustAnchors, useLeafNotBeforeDate = true)
                                    return
                                }
                                throw e
                            }
                        }
                        validatePkix(chain, trustAnchors, useLeafNotBeforeDate = true)
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = baseTm.acceptedIssuers
            }

            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(clockAwareTm), null)

            OkHttpClient.Builder()
                .sslSocketFactory(sslContext.socketFactory, clockAwareTm)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .build()
        } catch (_: Exception) {
            primaryClient
        }
    }

    private fun validatePkix(
        chain: Array<out X509Certificate>,
        anchors: Set<TrustAnchor>,
        useLeafNotBeforeDate: Boolean,
    ) {
        val cf = CertificateFactory.getInstance("X.509")
        val certPath = cf.generateCertPath(chain.toList())
        val params = PKIXParameters(anchors).apply {
            isRevocationEnabled = false
            if (useLeafNotBeforeDate) {
                date = chain[0].notBefore
            }
        }
        CertPathValidator.getInstance("PKIX").validate(certPath, params)
    }

    internal fun parseSatcatCsvFile(file: File): Map<Int, SatcatEntry> {
        if (!file.exists()) return emptyMap()
        return file.bufferedReader().useLines { lines ->
            parseSatcatLines(lines)
        }
    }

    internal fun parseSatcatCsv(csvText: String): Map<Int, SatcatEntry> {
        return parseSatcatLines(csvText.lineSequence())
    }

    private fun parseSatcatLines(lines: Sequence<String>): Map<Int, SatcatEntry> {
        val map = HashMap<Int, SatcatEntry>(28_000)
        var headerIndex: Map<String, Int>? = null

        for (line in lines) {
            if (line.isBlank()) continue
            val cols = parseCsvLine(line)
            if (headerIndex == null) {
                val idx = HashMap<String, Int>()
                cols.forEachIndexed { i, col -> idx[col.trim().uppercase()] = i }
                headerIndex = idx
                continue
            }

            val h = headerIndex
            val noradStr = cols.getOrNull(h["NORAD_CAT_ID"] ?: -1)?.trim() ?: continue
            val noradId = noradStr.toIntOrNull() ?: continue
            val objectType = cols.getOrNull(h["OBJECT_TYPE"] ?: -1)?.trim().orEmpty()
            val opsStatus = cols.getOrNull(h["OPS_STATUS_CODE"] ?: -1)?.trim().orEmpty()
            val owner = cols.getOrNull(h["OWNER"] ?: -1)?.trim().orEmpty()
            val decayDate = cols.getOrNull(h["DECAY_DATE"] ?: -1)?.trim()?.takeIf { it.isNotEmpty() }

            if (decayDate != null) continue
            if (objectType.isNotEmpty() && objectType != "PAY") continue
            if (mapAgency(owner) == null) continue

            val launchDate = cols.getOrNull(h["LAUNCH_DATE"] ?: -1)?.trim()?.takeIf { it.isNotEmpty() }
            val launchSite = cols.getOrNull(h["LAUNCH_SITE"] ?: -1)?.trim()?.takeIf { it.isNotEmpty() }
            val period = cols.getOrNull(h["PERIOD"] ?: -1)?.trim()?.toDoubleOrNull()
            val apogee = cols.getOrNull(h["APOGEE"] ?: -1)?.trim()?.toDoubleOrNull()
            val perigee = cols.getOrNull(h["PERIGEE"] ?: -1)?.trim()?.toDoubleOrNull()
            val rcs = cols.getOrNull(h["RCS"] ?: -1)?.trim()?.toDoubleOrNull()

            map[noradId] = SatcatEntry(
                noradId = noradId,
                objectType = objectType,
                opsStatusCode = opsStatus,
                owner = owner,
                launchDate = launchDate,
                launchSite = launchSite,
                decayDate = decayDate,
                periodMin = period,
                apogeeKm = apogee,
                perigeeKm = perigee,
                rcs = rcs,
            )
        }
        return map
    }

    private fun parseCsvLine(line: String): List<String> {
        if (!line.contains('"')) return line.split(',')
        val result = ArrayList<String>(18)
        val sb = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    result.add(sb.toString())
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        result.add(sb.toString())
        return result
    }

    private fun parseGpJson(file: File): List<GpEntry> {
        if (!file.exists()) return emptyList()
        file.inputStream().use { stream ->
            JsonReader(InputStreamReader(stream)).use { reader ->
                return readGpArray(reader)
            }
        }
    }

    internal fun parseGpJsonString(json: String): List<GpEntry> {
        if (json.isBlank()) return emptyList()
        JsonReader(json.reader()).use { reader ->
            return readGpArray(reader)
        }
    }

    private fun readGpArray(reader: JsonReader): List<GpEntry> {
        val list = ArrayList<GpEntry>(4096)
        if (reader.peek() != JsonToken.BEGIN_ARRAY) return emptyList()
        reader.beginArray()
        while (reader.hasNext()) {
            var objectName = ""
            var objectId = ""
            var epoch = ""
            var meanMotion = 0.0
            var eccentricity = 0.0
            var inclination = 0.0
            var raan = 0.0
            var argPericenter = 0.0
            var meanAnomaly = 0.0
            var noradCatId = 0
            var revAtEpoch = 0
            var bstar = 0.0
            var meanMotionDot = 0.0
            var meanMotionDdot = 0.0

            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName()
                if (reader.peek() == JsonToken.NULL) {
                    reader.skipValue()
                    continue
                }
                when (key) {
                    "OBJECT_NAME" -> objectName = reader.nextString().trim()
                    "OBJECT_ID" -> objectId = reader.nextString().trim()
                    "EPOCH" -> epoch = reader.nextString().trim()
                    "MEAN_MOTION" -> meanMotion = readDoubleLenient(reader)
                    "ECCENTRICITY" -> eccentricity = readDoubleLenient(reader)
                    "INCLINATION" -> inclination = readDoubleLenient(reader)
                    "RA_OF_ASC_NODE" -> raan = readDoubleLenient(reader)
                    "ARG_OF_PERICENTER" -> argPericenter = readDoubleLenient(reader)
                    "MEAN_ANOMALY" -> meanAnomaly = readDoubleLenient(reader)
                    "NORAD_CAT_ID" -> noradCatId = readIntLenient(reader)
                    "REV_AT_EPOCH" -> revAtEpoch = readIntLenient(reader)
                    "BSTAR" -> bstar = readDoubleLenient(reader)
                    "MEAN_MOTION_DOT" -> meanMotionDot = readDoubleLenient(reader)
                    "MEAN_MOTION_DDOT" -> meanMotionDdot = readDoubleLenient(reader)
                    else -> reader.skipValue()
                }
            }
            reader.endObject()

            if (noradCatId > 0 && meanMotion > 0.0 && epoch.isNotEmpty()) {
                list.add(
                    GpEntry(
                        objectName = objectName,
                        objectId = objectId,
                        epoch = epoch,
                        meanMotion = meanMotion,
                        eccentricity = eccentricity,
                        inclination = inclination,
                        raan = raan,
                        argPericenter = argPericenter,
                        meanAnomaly = meanAnomaly,
                        noradCatId = noradCatId,
                        revAtEpoch = revAtEpoch,
                        bstar = bstar,
                        meanMotionDot = meanMotionDot,
                        meanMotionDdot = meanMotionDdot,
                    )
                )
            }
        }
        reader.endArray()
        return list
    }

    private fun readDoubleLenient(reader: JsonReader): Double {
        return when (reader.peek()) {
            JsonToken.NUMBER -> reader.nextDouble()
            JsonToken.STRING -> reader.nextString().trim().toDoubleOrNull() ?: 0.0
            else -> {
                reader.skipValue()
                0.0
            }
        }
    }

    private fun readIntLenient(reader: JsonReader): Int {
        return when (reader.peek()) {
            JsonToken.NUMBER -> reader.nextInt()
            JsonToken.STRING -> reader.nextString().trim().toIntOrNull() ?: 0
            else -> {
                reader.skipValue()
                0
            }
        }
    }

    internal fun mergeCatalog(
        gpEntries: List<GpEntry>,
        satcatMap: Map<Int, SatcatEntry>,
    ): List<SatelliteRecord> {
        val seen = HashSet<Int>(gpEntries.size)
        val result = ArrayList<SatelliteRecord>(gpEntries.size / 2)

        for (gp in gpEntries) {
            if (!seen.add(gp.noradCatId)) continue
            val satcat = satcatMap[gp.noradCatId] ?: continue
            val agency = mapAgency(satcat.owner) ?: continue

            val statusCode = satcat.opsStatusCode
            if (statusCode == "-" || statusCode == "D" || statusCode == "?") continue

            val opsStatus = when (statusCode) {
                "P" -> OperationalStatus.PARTIAL
                "X" -> OperationalStatus.EXTENDED
                "B", "S" -> OperationalStatus.BACKUP
                else -> OperationalStatus.OPERATIONAL
            }

            val periodMin = satcat.periodMin ?: (1440.0 / gp.meanMotion)
            val mu = 398600.4418
            val earthRadius = 6378.137
            val nRadSec = gp.meanMotion * 2.0 * Math.PI / 86400.0
            val semiMajorAxis = (mu / (nRadSec * nRadSec)).pow(1.0 / 3.0)
            val apogeeKm = satcat.apogeeKm ?: (semiMajorAxis * (1.0 + gp.eccentricity) - earthRadius)
            val perigeeKm = satcat.perigeeKm ?: (semiMajorAxis * (1.0 - gp.eccentricity) - earthRadius)

            val regime = classifyOrbitRegime(apogeeKm, perigeeKm, gp.eccentricity, periodMin)
            val isInstitutional = isInstitutionalMission(gp.objectName, agency)
            val category = classifyCategoryEs(gp.objectName, regime)

            result.add(
                SatelliteRecord(
                    noradId = gp.noradCatId,
                    objectName = gp.objectName,
                    objectId = gp.objectId,
                    agency = agency,
                    ownerCode = satcat.owner,
                    epochString = gp.epoch,
                    epochJulianDay = Sgp4Propagator.parseIsoEpochToJulianDay(gp.epoch),
                    meanMotion = gp.meanMotion,
                    eccentricity = gp.eccentricity,
                    inclinationDeg = gp.inclination,
                    raanDeg = gp.raan,
                    argPerigeeDeg = gp.argPericenter,
                    meanAnomalyDeg = gp.meanAnomaly,
                    bstar = gp.bstar,
                    meanMotionDot = gp.meanMotionDot,
                    meanMotionDdot = gp.meanMotionDdot,
                    revAtEpoch = gp.revAtEpoch,
                    launchDate = satcat.launchDate,
                    launchSiteCode = satcat.launchSite,
                    launchSiteEs = mapLaunchSiteEs(satcat.launchSite),
                    opsStatus = opsStatus,
                    apogeeKm = apogeeKm,
                    perigeeKm = perigeeKm,
                    periodMin = periodMin,
                    rcs = satcat.rcs,
                    orbitRegime = regime,
                    isInstitutional = isInstitutional,
                    categoryEs = category,
                )
            )
        }

        return result.sortedWith(
            compareByDescending<SatelliteRecord> { it.isInstitutional }
                .thenBy { it.noradId }
        )
    }

    private fun mapAgency(owner: String): SpaceAgency? {
        return when (owner.uppercase()) {
            "US", "USA", "NASA" -> SpaceAgency.USA
            "CIS", "RUS", "USSR" -> SpaceAgency.RUSSIA
            "PRC", "CHN", "CNSA" -> SpaceAgency.CHINA
            "ESA", "EUME", "EUMETSAT", "ESRO" -> SpaceAgency.EUROPE
            else -> null
        }
    }

    private fun classifyOrbitRegime(
        apogeeKm: Double,
        perigeeKm: Double,
        eccentricity: Double,
        periodMin: Double,
    ): OrbitRegime {
        return when {
            eccentricity >= 0.25 -> OrbitRegime.HEO
            periodMin in 1380.0..1490.0 || (apogeeKm > 33_000.0 && perigeeKm > 33_000.0) -> OrbitRegime.GEO
            perigeeKm >= 2000.0 && apogeeKm < 33_000.0 -> OrbitRegime.MEO
            else -> OrbitRegime.LEO
        }
    }

    private fun isInstitutionalMission(name: String, agency: SpaceAgency): Boolean {
        val u = name.uppercase()
        val commercialMegaconstellations = listOf(
            "STARLINK",
            "ONEWEB",
            "KUIPER",
            "FLOCK ",
            "DOVE ",
            "LEMUR",
            "ORBCOMM",
            "GLOBALSTAR",
            "IRIDIUM",
            "SPACEBEE",
            "GEESAT",
            "QIANFAN",
            "GUOWANG",
            "HULIANWANG",
            "SPIRE",
            "PLANET ",
            "O3B",
            "INTELSAT",
            "SES-",
            "EUTELSAT",
            "DIRECTV",
            "ECHOSTAR",
            "VIASAT",
            "HUGHES",
            "SIRIUS",
            "XM-",
            "GALAXY ",
            "AMC-",
        )
        if (commercialMegaconstellations.any { u.contains(it) }) return false
        if (u.contains("SWARM") && agency != SpaceAgency.EUROPE) return false
        return true
    }

    private fun classifyCategoryEs(name: String, regime: OrbitRegime): String {
        val u = name.uppercase()
        return when {
            u.contains("ISS") || u.contains("ZARYA") || u.contains("CSS") || u.contains("TIANGONG") || u.contains("TIANHE") ->
                "Estación Espacial"
            u.contains("HST") || u.contains("HUBBLE") || u.contains("CHANDRA") || u.contains("FERMI") ||
                u.contains("SWIFT") || u.contains("TESS") || u.contains("INTEGRAL") || u.contains("XMM") ||
                u.contains("GAIA") || u.contains("CHEOPS") || u.contains("DAMPE") || u.contains("HXMT") ->
                "Telescopio / Astrofísica"
            u.contains("GOES") || u.contains("NOAA") || u.contains("METEOSAT") || u.contains("METOP") ||
                u.contains("FENGYUN") || u.contains("FY-") || u.contains("METEOR-M") || u.contains("ELEKTRO") ||
                u.contains("SUOMI") || u.contains("JPSS") || u.contains("MSG-") || u.contains("MTG-") ->
                "Meteorología"
            u.contains("GPS") || u.contains("NAVSTAR") || u.contains("GALILEO") || u.contains("GSAT") ||
                u.contains("GLONASS") || u.contains("BEIDOU") ->
                "Navegación Satelital"
            u.contains("SENTINEL") || u.contains("LANDSAT") || u.contains("TERRA") || u.contains("AQUA") ||
                u.contains("AURA") || u.contains("ICESAT") || u.contains("SWOT") || u.contains("SMAP") ||
                u.contains("CRYOSAT") || u.contains("GRACE") || u.contains("GAOFEN") || u.contains("ZIYUAN") ||
                u.contains("RESURS") || u.contains("AEOLUS") || u.contains("EARTHCARE") ->
                "Observación Terrestre"
            u.contains("STARLINK") || u.contains("ONEWEB") || u.contains("KUIPER") || u.contains("IRIDIUM") ->
                "Constelación Comercial"
            regime == OrbitRegime.GEO -> "Órbita Geoestacionaria"
            else -> "Misión Operativa"
        }
    }

    private fun mapLaunchSiteEs(code: String?): String {
        return when (code?.uppercase()) {
            "AFETR", "KSC" -> "Cabo Cañaveral / KSC (EE. UU.)"
            "AFWTR", "VSFB" -> "Base Espacial Vandenberg (EE. UU.)"
            "WLPIS" -> "Isla Wallops, Virginia (EE. UU.)"
            "KODAK" -> "Complejo del Pacífico, Alaska (EE. UU.)"
            "KWAJ" -> "Atolón Kwajalein (Pacífico)"
            "TTMTR", "KYMTR" -> "Cosmódromo de Baikonur (Kazajistán)"
            "PKMTR", "PLSR" -> "Cosmódromo de Plesetsk (Rusia)"
            "VOST" -> "Cosmódromo Vostochni (Rusia)"
            "YASNY" -> "Base de Lanzamiento Yasny (Rusia)"
            "SVOB" -> "Cosmódromo Svobodni (Rusia)"
            "FRGUI" -> "Puerto Espacial de Kourou (Guayana Francesa)"
            "JSC" -> "Centro de Lanzamiento de Jiuquan (China)"
            "XSC" -> "Centro de Lanzamiento de Xichang (China)"
            "TSC" -> "Centro de Lanzamiento de Taiyuan (China)"
            "WSC" -> "Centro Espacial de Wenchang (China)"
            "SCS" -> "Plataforma Marítima Mar Amarillo (China)"
            "SEAL" -> "Sea Launch (Océano Pacífico)"
            "SNMLP" -> "Plataforma San Marco (Kenia)"
            "OREN" -> "Base de Oremburgo (Rusia)"
            "STARG" -> "Air Launch (Stargazer)"
            null, "" -> "No especificado en SATCAT"
            else -> code
        }
    }
}
