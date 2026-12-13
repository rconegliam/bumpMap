package com.rconegliam.bumpmap.sync

import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import com.rconegliam.bumpmap.BuildConfig
import com.rconegliam.bumpmap.report.MunicipalReport
import com.rconegliam.bumpmap.report.ReportCity
import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val INSTALLATIONS = "/v1/installations"
private const val OBSERVATIONS = "/v1/observations"
private const val PUBLIC_MAP_OBSERVATIONS = "/v1/public/map/observations"
private const val PUBLIC_MUNICIPAL_REPORT = "/v1/public/map/municipal"
private const val PUBLIC_PLACES = "/v1/public/map/places"
private const val MAX_VIEWPORT_PAGES = 4

internal data class PilotViewport(val features: List<Feature>, val hasMore: Boolean)

internal object PilotMapApi {
    private val gson = Gson()

    fun registerInstallation(
        installationId: String,
        token: String,
        baseUrl: String = BuildConfig.API_BASE_URL,
    ): Int {
        val body = JsonObject().apply { addProperty("id", installationId) }.toString().encodeToByteArray()
        return connection(INSTALLATIONS, token, baseUrl).run {
            try {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setFixedLengthStreamingMode(body.size)
                outputStream.use { it.write(body) }
                responseCode
            } finally {
                disconnect()
            }
        }
    }

    fun publish(
        features: List<Feature>,
        token: String,
        baseUrl: String = BuildConfig.API_BASE_URL,
        recordingName: String? = null,
    ): Int {
        val body = FeatureCollection.fromFeatures(features).toJson().encodeToByteArray()
        val path = recordingName?.let { "$OBSERVATIONS?recording_name=$it" } ?: OBSERVATIONS
        return connection(path, token, baseUrl).run {
            try {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/geo+json")
                setFixedLengthStreamingMode(body.size)
                outputStream.use { it.write(body) }
                responseCode
            } finally {
                disconnect()
            }
        }
    }

    fun putPart(
        path: String,
        bytes: ByteArray,
        token: String,
        baseUrl: String = BuildConfig.API_BASE_URL,
    ): Int =
        connection(path, token, baseUrl).run {
            try {
                requestMethod = "PUT"
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/octet-stream")
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
                responseCode
            } finally {
                disconnect()
            }
        }

    suspend fun readViewport(
        bbox: String,
        baseUrl: String = BuildConfig.API_BASE_URL,
    ): PilotViewport {
        val features = mutableListOf<Feature>()
        var cursor: String? = null
        repeat(MAX_VIEWPORT_PAGES) {
            currentCoroutineContext().ensureActive()
            val after = cursor?.let { "&after=$it" }.orEmpty()
            val page = readPublic("$PUBLIC_MAP_OBSERVATIONS?bbox=$bbox$after", baseUrl) {
                JsonParser.parseReader(it).asJsonObject
            }
            page.getAsJsonArray("features")?.forEach { features.add(Feature.fromJson(it.toString())) }
            cursor = page.get("next_cursor")?.takeUnless { it.isJsonNull }?.asString
            if (cursor == null) return PilotViewport(features, hasMore = false)
        }
        return PilotViewport(features, hasMore = true)
    }

    fun readMunicipalReport(city: String?, baseUrl: String = BuildConfig.API_BASE_URL): MunicipalReport {
        val query = city?.let { "?city=${URLEncoder.encode(it, Charsets.UTF_8.name())}" }.orEmpty()
        return readPublic(PUBLIC_MUNICIPAL_REPORT + query, baseUrl) { reader ->
            gson.fromJson(reader, MunicipalReport::class.java) ?: throw IOException("Empty municipal report")
        }
    }

    fun searchMunicipalities(
        query: String,
        language: String,
        baseUrl: String = BuildConfig.API_BASE_URL,
    ): List<ReportCity> {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val lang = if (language == "en") "en" else "pt"
        return readPublic("$PUBLIC_PLACES?level=city&limit=30&lang=$lang&q=$encoded", baseUrl) { reader ->
            gson.fromJson(reader, Municipalities::class.java)?.items
                ?: throw IOException("Empty municipality search")
        }
    }

    private data class Municipalities(val items: List<ReportCity>)

    private fun <T> readPublic(path: String, baseUrl: String, read: (Reader) -> T): T =
        connection(path, baseUrl = baseUrl).run {
            try {
                if (responseCode != HttpURLConnection.HTTP_OK) throw IOException("Public map data unavailable")
                inputStream.bufferedReader().use(read)
            } finally {
                disconnect()
            }
        }

    private fun connection(
        path: String,
        token: String? = null,
        baseUrl: String = BuildConfig.API_BASE_URL,
    ) =
        (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
        }
}
