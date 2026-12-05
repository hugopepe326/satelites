package com.example.data

import com.example.model.SatelliteRecord
import com.example.model.WikidataMissionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * On-demand encyclopedic enrichment from Wikidata SPARQL + Wikipedia Spanish REST API
 * using official NORAD_CAT_ID (P377) or COSPAR International Designator (P247).
 */
class WikidataRepository {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val memoryCache = ConcurrentHashMap<Int, WikidataMissionInfo>()

    suspend fun fetchMissionInfo(record: SatelliteRecord): WikidataMissionInfo =
        withContext(Dispatchers.IO) {
            memoryCache[record.noradId]?.let { return@withContext it }

            val sparqlResult = runCatching { queryWikidataSparql(record) }.getOrNull()
            if (sparqlResult != null) {
                // If we found a Spanish Wikipedia article, try fetching its concise extract
                val wikiExtract = sparqlResult.wikipediaUrl?.let { articleUrl ->
                    runCatching { fetchEsWikiExtract(articleUrl) }.getOrNull()
                }
                val enriched = if (!wikiExtract.isNullOrBlank()) {
                    sparqlResult.copy(descriptionEs = wikiExtract)
                } else {
                    sparqlResult
                }
                memoryCache[record.noradId] = enriched
                return@withContext enriched
            }

            val fallback = WikidataMissionInfo(noradId = record.noradId)
            memoryCache[record.noradId] = fallback
            fallback
        }

    private fun queryWikidataSparql(record: SatelliteRecord): WikidataMissionInfo? {
        val noradStr = record.noradId.toString()
        val cosparStr = record.objectId.trim().replace("\"", "")

        val unionClause = if (cosparStr.isNotEmpty()) {
            "{ ?item wdt:P377 \"$noradStr\". } UNION { ?item wdt:P247 \"$cosparStr\". }"
        } else {
            "{ ?item wdt:P377 \"$noradStr\". }"
        }

        val sparql = """
            SELECT ?item ?itemLabel ?itemDescription ?image ?operatorLabel ?rocketLabel ?manufacturerLabel ?mass ?article WHERE {
              $unionClause
              OPTIONAL { ?item wdt:P18 ?image. }
              OPTIONAL { ?item wdt:P137 ?operator. }
              OPTIONAL { ?item wdt:P375 ?rocket. }
              OPTIONAL { ?item wdt:P176 ?manufacturer. }
              OPTIONAL { ?item wdt:P2067 ?mass. }
              OPTIONAL {
                ?article schema:about ?item ;
                         schema:isPartOf <https://es.wikipedia.org/> .
              }
              SERVICE wikibase:label { bd:serviceParam wikibase:language "es,en". }
            }
            LIMIT 1
        """.trimIndent()

        val encoded = URLEncoder.encode(sparql, "UTF-8")
        val url = "https://query.wikidata.org/sparql?format=json&query=$encoded"

        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/sparql-results+json")
            .header("User-Agent", "OrbitalTrackerAndroid/1.0 (https://celestrak.org)")
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string() ?: return null
            val root = JSONObject(body)
            val bindings = root.optJSONObject("results")?.optJSONArray("bindings") ?: return null
            if (bindings.length() == 0) return null

            val row = bindings.getJSONObject(0)
            fun valOf(key: String): String? =
                row.optJSONObject(key)?.optString("value")?.takeIf { it.isNotBlank() }

            val itemUrl = valOf("item")
            val rawImage = valOf("image")?.let { img ->
                // Enforce HTTPS and thumbnail width for fast mobile rendering
                val httpsUrl = img.replace("http://", "https://")
                if (httpsUrl.contains("Special:FilePath")) "$httpsUrl?width=800" else httpsUrl
            }
            val massRaw = valOf("mass")?.toDoubleOrNull()?.let { kg ->
                if (kg >= 1000) String.format("%,.0f kg", kg) else String.format("%.0f kg", kg)
            }

            return WikidataMissionInfo(
                noradId = record.noradId,
                title = valOf("itemLabel"),
                descriptionEs = valOf("itemDescription"),
                operatorName = valOf("operatorLabel"),
                launchVehicle = valOf("rocketLabel"),
                manufacturer = valOf("manufacturerLabel"),
                massKg = massRaw,
                imageUrl = rawImage,
                wikipediaUrl = valOf("article"),
                wikidataUrl = itemUrl,
            )
        }
    }

    private fun fetchEsWikiExtract(articleUrl: String): String? {
        val slug = articleUrl.substringAfter("/wiki/", "")
        if (slug.isBlank()) return null
        val summaryUrl = "https://es.wikipedia.org/api/rest_v1/page/summary/$slug"
        val req = Request.Builder()
            .url(summaryUrl)
            .header("User-Agent", "OrbitalTrackerAndroid/1.0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = JSONObject(resp.body?.string() ?: return null)
            return json.optString("extract").takeIf { it.isNotBlank() }
        }
    }
}
