package com.rconegliam.bumpmap.sync

import com.rconegliam.bumpmap.report.matching
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.text.NumberFormat
import java.util.Locale
import kotlin.concurrent.thread

class PilotMapApiTest {
    private data class RecordedRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class StubResponse(val status: Int, val body: String = "")

    @Test
    fun readViewportCallsUnauthenticatedPublicEndpointWithCursor() {
        val requests = mutableListOf<RecordedRequest>()
        withStubServer(
            handler = { request ->
                requests += request
                val body = if ("after=" !in request.target) {
                    """{"type":"FeatureCollection","features":[{"type":"Feature","id":"11111111-1111-1111-1111-111111111111",""" +
                        """"geometry":{"type":"LineString","coordinates":[[-46.7,-23.5],[-46.7001,-23.5001]]},""" +
                        """"properties":{"kind":"segment","speed_kmh":40.0,"potholes":0,"speed_bumps":1,"map_quality":"fair","penalty_points":15}}],""" +
                        """"next_cursor":"cursor-1"}"""
                } else {
                    """{"type":"FeatureCollection","features":[]}"""
                }
                StubResponse(200, body)
            },
        ) { baseUrl ->
            val viewport = runBlocking { PilotMapApi.readViewport("-46.8,-23.6,-46.6,-23.4", baseUrl) }
            assertEquals(1, viewport.features.size)
            assertFalse(viewport.hasMore)
            assertEquals(
                listOf(
                    "/v1/public/map/observations?bbox=-46.8,-23.6,-46.6,-23.4",
                    "/v1/public/map/observations?bbox=-46.8,-23.6,-46.6,-23.4&after=cursor-1",
                ),
                requests.map { it.target },
            )
            assertEquals(listOf("GET", "GET"), requests.map { it.method })
            assertNull(requests[0].headers["authorization"])
            assertNull(requests[1].headers["authorization"])
        }
    }

    @Test
    fun municipalReportReadsLocalizedNamesAndRankingsWithoutAuthentication() {
        val requests = mutableListOf<RecordedRequest>()
        withStubServer(handler = { request ->
            requests += request
            StubResponse(200, """
                {
                  "city": {"id":"BR-SP-3550308","name":"São Paulo"},
                  "cities": [{"id":"BR-SP-3550308","name":"São Paulo"}],
                  "summary": {
                    "km":52.11,"passages":15,"potholes":189,"speed_bumps":69,
                    "quality":{"good":23,"fair":81,"poor":23,"bad":0},
                    "last_update":"2026-12-06T15:25:07.371066+00:00"
                  },
                  "segments": [{
                    "name":"Avenida São João","penalty":12,"quality":"fair","passages":2,"potholes":3,
                    "speed_bumps":1,"latitude":-23.54,"longitude":-46.63
                  }],
                  "streets": [{"name":"Avenida São João","penalty":12.5,"segments":2,"potholes":3,"speed_bumps":1}],
                  "map":{"type":"FeatureCollection","features":[]}
                }
            """.trimIndent())
        }) { baseUrl ->
            val report = PilotMapApi.readMunicipalReport("BR-SP-3550308", baseUrl)
            PilotMapApi.readMunicipalReport(null, baseUrl)
            assertEquals(
                listOf("/v1/public/map/municipal?city=BR-SP-3550308", "/v1/public/map/municipal"),
                requests.map { it.target },
            )
            requests.forEach {
                assertEquals("GET", it.method)
                assertNull(it.headers["authorization"])
            }
            assertEquals("São Paulo", report.city.name)
            assertEquals(report.city, report.cities.single())
            assertEquals(69L, report.summary.speedBumps)
            assertEquals(81L, report.summary.quality.getValue("fair"))
            assertEquals("2026-12-06T15:25:07.371066+00:00", report.summary.lastUpdate)
            assertEquals("Avenida São João", report.segments.single().name)
            assertEquals(1L, report.segments.single().speedBumps)
            assertEquals(-23.54, report.segments.single().latitude, 0.0)
            assertEquals(12.5, report.streets.single().penalty, 0.0)

            val pt = NumberFormat.getNumberInstance(Locale.forLanguageTag("pt-BR")).apply { maximumFractionDigits = 2 }
            val en = NumberFormat.getNumberInstance(Locale.US).apply { maximumFractionDigits = 2 }
            assertEquals("1,32", report.summary.speedBumpsPerKm(pt))
            assertEquals("1.32", report.summary.speedBumpsPerKm(en))
            val lowRate = report.summary.copy(km = 500.0, speedBumps = 1)
            assertEquals("< 0,01", lowRate.speedBumpsPerKm(pt))
            assertEquals("< 0.01", lowRate.speedBumpsPerKm(en))
            assertEquals("0", lowRate.copy(speedBumps = 0).speedBumpsPerKm(pt))
            assertEquals("—", lowRate.copy(km = 0.0).speedBumpsPerKm(pt))
        }
    }

    @Test
    fun citiesAreReadOneStateAtATimeAndSearchedWithoutAccents() {
        val requests = mutableListOf<RecordedRequest>()
        withStubServer(handler = { request ->
            requests += request
            StubResponse(200, """[
                {"id":"BR-SP-3525904","name":"Jundiaí","level":"city","parent_id":"BR-SP"},
                {"id":"BR-SP-3550308","name":"São Paulo","level":"city","parent_id":"BR-SP"}
            ]""")
        }) { baseUrl ->
            val cities = PilotMapApi.readCities("BR-SP", baseUrl)
            assertEquals("/v1/public/map/statistics/areas?parent=BR-SP", requests.single().target)
            assertNull(requests.single().headers["authorization"])
            assertEquals(listOf("Jundiaí", "São Paulo"), cities.map { it.name })
            assertEquals(listOf("São Paulo"), cities.matching(" sao P").map { it.name })
            assertEquals(listOf("Jundiaí"), cities.matching("JUNDIAI").map { it.name })
            assertEquals(cities, cities.matching(" "))
            assertEquals(emptyList<String>(), cities.matching("Campinas").map { it.name })
        }
    }

    @Test
    fun registerInstallationSendsJsonIdAndBearerToken() {
        val requests = mutableListOf<RecordedRequest>()
        val statuses = ArrayDeque(listOf(204, 409, 429))
        withStubServer(
            handler = { request ->
                requests += request
                StubResponse(statuses.removeFirst())
            },
        ) { baseUrl ->
            val token = "a".repeat(64)
            assertEquals(204, PilotMapApi.registerInstallation("install-123", token, baseUrl))
            assertEquals(409, PilotMapApi.registerInstallation("install-123", token, baseUrl))
            assertEquals(429, PilotMapApi.registerInstallation("install-123", token, baseUrl))
            val first = requests.first()
            assertEquals("POST", first.method)
            assertEquals("/v1/installations", first.target)
            assertEquals("application/json", first.headers["content-type"])
            assertEquals("Bearer $token", first.headers["authorization"])
            assertEquals("""{"id":"install-123"}""", first.body)
        }
    }

    private fun withStubServer(handler: (RecordedRequest) -> StubResponse, block: (String) -> Unit) {
        val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                client.use { conn ->
                    val input = BufferedInputStream(conn.getInputStream())
                    val requestLine = readLine(input) ?: return@use
                    val parts = requestLine.split(' ')
                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = readLine(input) ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                        }
                    }
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    val bodyBytes = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(bodyBytes, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    val response = handler(RecordedRequest(parts[0], parts[1], headers, bodyBytes.decodeToString()))
                    val payload = response.body.encodeToByteArray()
                    val output = BufferedOutputStream(conn.getOutputStream())
                    val head = buildString {
                        append("HTTP/1.1 ").append(response.status).append(" OK\r\n")
                        append("Connection: close\r\n")
                        if (response.status != 204) {
                            append("Content-Length: ").append(payload.size).append("\r\n")
                        }
                        append("\r\n")
                    }
                    output.write(head.encodeToByteArray())
                    if (response.status != 204 && payload.isNotEmpty()) output.write(payload)
                    output.flush()
                }
            }
        }
        try {
            block("http://127.0.0.1:${socket.localPort}")
        } finally {
            socket.close()
            worker.join(2_000)
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = mutableListOf<Byte>()
        while (true) {
            val next = input.read()
            if (next == -1) return if (bytes.isEmpty()) null else bytes.toByteArray().decodeToString()
            if (next == '\n'.code) {
                if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.removeAt(bytes.lastIndex)
                return bytes.toByteArray().decodeToString()
            }
            bytes += next.toByte()
        }
    }
}
