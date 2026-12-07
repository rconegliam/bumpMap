package com.rconegliam.bumpmap.api

import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ObservationApiTest {
    @Test
    fun acceptsCompactTripBlocksWithoutAnArchiveAndKeepsRetriesIdempotent() {
        val tripName = "bumpmap_summary_trimmed_${UUID.randomUUID()}"
        val installation = UUID.randomUUID()
        val otherInstallation = UUID.randomUUID()
        val token = "a".repeat(64)
        val otherToken = "b".repeat(64)
        val legacyToken = "synthetic-token-for-local-tests-only"
        val recordingId = UUID.nameUUIDFromBytes("$installation/$tripName".encodeToByteArray())
        val untrimmedTripName = tripName.replace("trimmed_", "")
        val untrimmedRecordingId = UUID.nameUUIDFromBytes("$installation/$untrimmedTripName".encodeToByteArray())
        val ids = List(3) { UUID.randomUUID().toString() }
        val segment = """
            {"type":"Feature","id":"${ids[0]}",
            "geometry":{"type":"LineString","coordinates":[[0.3002,0.3],[0.3007,0.3]]},
            "properties":{"kind":"segment","roughness":0.7,"speed_kmh":36.0,"recording_id":"$recordingId",
            "potholes":1,"speed_bumps":0}}
        """.trimIndent()
        val event = """
            {"type":"Feature","id":"${ids[2]}","geometry":{"type":"Point","coordinates":[0.3006,0.3]},
            "properties":{"kind":"event","type":"pothole","speed_kmh":34.0,"recording_id":"$recordingId"}}
        """.trimIndent()
        val bbox = "0.299,0.299,0.302,0.302"
        val roadId = "test-summary-${UUID.randomUUID()}"
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            pool.connection.use { connection ->
                connection.prepareStatement(
                    """
                    INSERT INTO map_street_ways (id, name, geom)
                    VALUES (?, 'Summary Way', ST_GeomFromText('LINESTRING(0.3 0.3, 0.301 0.3)', 4326))
                    """.trimIndent(),
                ).use {
                    it.setString(1, roadId)
                    it.executeUpdate()
                }
            }
            try {
                testApplication {
                    application {
                        bumpMapApi(
                            ObservationStore(pool), RecordingStore(pool), legacyToken,
                            installations = InstallationStore(pool),
                        )
                    }
                    suspend fun register(id: UUID, credential: String) = client.post("/v1/installations") {
                        bearerAuth(credential)
                        contentType(ContentType.Application.Json)
                        setBody("""{"id":"$id"}""")
                    }.status
                    suspend fun submit(block: Int, credential: String, vararg features: String, name: String = tripName) =
                        client.post("/v1/observations?recording_name=${name}_$block.ndjson") {
                            bearerAuth(credential)
                            contentType(ContentType.Application.Json)
                            setBody("""{"type":"FeatureCollection","features":[${features.joinToString()}]}""")
                    }

                    assertEquals(HttpStatusCode.NoContent, register(installation, token))
                    assertEquals(HttpStatusCode.NoContent, register(otherInstallation, otherToken))
                    val untrimmed = submit(
                        0, token, segment.replace(recordingId.toString(), untrimmedRecordingId.toString()),
                        name = untrimmedTripName,
                    )
                    assertEquals(HttpStatusCode.BadRequest, untrimmed.status)
                    assertEquals("invalid_observations", Json.decodeFromString<ApiError>(untrimmed.bodyAsText()).error)
                    assertEquals(HttpStatusCode.Forbidden, client.put("/v1/recordings/$recordingId/csv/0?parts=1&name=trip.csv") {
                        bearerAuth(token)
                        contentType(ContentType.Application.OctetStream)
                        setBody(byteArrayOf(1))
                    }.status)
                    assertEquals(HttpStatusCode.Forbidden, submit(0, otherToken, segment).status)
                    assertEquals(HttpStatusCode.Forbidden, submit(0, legacyToken, segment).status)
                    assertEquals(HttpStatusCode.OK, submit(0, token, segment).status)
                    assertEquals(HttpStatusCode.OK, submit(0, token, segment).status)
                    assertEquals(HttpStatusCode.Conflict, submit(0, token, segment.replace("36.0", "35.0")).status)
                    val secondSegment = segment.replace(ids[0], ids[1]).replace("36.0", "44.0")
                    assertEquals(HttpStatusCode.OK, submit(1, token, secondSegment, event).status)
                    val response = client.get("/v1/public/map/observations?bbox=$bbox")
                    val map = Json.decodeFromString<MapObservationPage>(response.bodyAsText())
                    val road = map.features.single { it.properties.kind == "segment" }.properties
                    assertEquals(1, road.passages)
                    assertEquals(40.0, road.speedKmh)
                    assertEquals(1, road.potholes)
                    assertEquals("pothole", map.features.single { it.properties.kind == "event" }.properties.eventType)
                }
            } finally {
                pool.connection.use { connection ->
                    for (id in ids) {
                        connection.prepareStatement("DELETE FROM road_observations WHERE id = ?").use {
                            it.setObject(1, UUID.fromString(id))
                            it.executeUpdate()
                        }
                    }
                    for (id in listOf(installation, otherInstallation)) {
                        connection.prepareStatement("DELETE FROM app_installations WHERE id = ?").use {
                            it.setObject(1, id)
                            it.executeUpdate()
                        }
                    }
                    connection.prepareStatement("DELETE FROM map_street_ways WHERE id = ?").use {
                        it.setString(1, roadId)
                        it.executeUpdate()
                    }
                }
            }
        }
    }

    @Test
    fun acceptsAndServesGeoJsonMediaType() {
        val token = "synthetic-token-for-local-tests-only"
        val id = UUID.randomUUID().toString()
        val geoJson = ContentType.parse("application/geo+json")
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            testApplication {
                application { bumpMapApi(ObservationStore(pool), RecordingStore(pool), token) }
                val submission = client.post("/v1/observations") {
                    bearerAuth(token)
                    contentType(geoJson)
                    accept(geoJson)
                    setBody("""{"type":"FeatureCollection","features":[${pointFeature(id)}]}""")
                }
                assertEquals(HttpStatusCode.OK, submission.status)
                assertEquals(ContentType.Application.Json, submission.contentType()?.withoutParameters())
                assertEquals("""{"accepted":1}""", submission.bodyAsText())

                val response = client.get("/v1/observations?bbox=-46.88,-23.52,-46.87,-23.50") {
                    bearerAuth(token)
                    accept(geoJson)
                }
                assertEquals(HttpStatusCode.OK, response.status)
                assertEquals(geoJson, response.contentType()?.withoutParameters())
                assertTrue(Json.decodeFromString<ObservationPage>(response.bodyAsText()).features.any { it.id == id })

                val invalidBox = client.get("/v1/observations?bbox=1,2,3,4") {
                    bearerAuth(token)
                    accept(geoJson)
                }
                assertEquals(HttpStatusCode.BadRequest, invalidBox.status)
                assertEquals(ContentType.Application.Json, invalidBox.contentType()?.withoutParameters())
                assertEquals("""{"error":"invalid_bbox_or_cursor"}""", invalidBox.bodyAsText())
            }
        }
    }

    @Test
    fun savesRetriesAndFiltersObservationsInPostgis() {
        val token = "synthetic-token-for-local-tests-only"
        val lineId = UUID.randomUUID().toString()
        val pointId = UUID.randomUUID().toString()
        val rolledBackId = UUID.randomUUID().toString()
        val measuredId = UUID.randomUUID().toString()
        val recordingId = UUID.randomUUID().toString()
        val point = pointFeature(pointId)
        val line = """
            {"type":"Feature","id":"$lineId",
            "geometry":{"type":"LineString","coordinates":[[-46.8772,-23.5112],[-46.8771,-23.5110]]},
            "properties":{"kind":"segment","quality":"good","score":96,"roughness":0.2,"speed_kmh":36.0}}
        """.trimIndent()
        val measured = line.replace(lineId, measuredId)
            .replace("\"speed_kmh\":36.0", """
                "speed_kmh":42.75,"recording_id":"$recordingId","potholes":2,"speed_bumps":1
            """.trimIndent())
        val bbox = "/v1/observations?bbox=-46.88,-23.52,-46.87,-23.50"
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            testApplication {
                application { bumpMapApi(ObservationStore(pool), RecordingStore(pool), token) }
                suspend fun save(vararg features: String) = client.post("/v1/observations") {
                    bearerAuth(token)
                    contentType(ContentType.Application.Json)
                    setBody("""{"type":"FeatureCollection","features":[${features.joinToString()}]}""")
                }
                suspend fun read(url: String) =
                    Json.decodeFromString<ObservationPage>(client.get(url) { bearerAuth(token) }.bodyAsText())

                assertEquals(HttpStatusCode.OK, client.get("/health").status)
                assertEquals(HttpStatusCode.Unauthorized, client.get(bbox).status)
                assertEquals(HttpStatusCode.BadRequest,
                    client.get("/v1/observations?bbox=1,2,3,4") { bearerAuth(token) }.status)
                assertEquals(HttpStatusCode.BadRequest, save(point, point).status)
                assertEquals(HttpStatusCode.BadRequest, save(point.replace("-46.8772", "181.0")).status)
                assertEquals(HttpStatusCode.BadRequest, save(point.replace("speed_kmh", "user_trip_id")).status)
                assertEquals(HttpStatusCode.PayloadTooLarge, save(" ".repeat(256 * 1024)).status)

                assertEquals(HttpStatusCode.OK, save(line, point).status)
                assertEquals(HttpStatusCode.OK, save(point, line).status)
                assertEquals(HttpStatusCode.BadRequest, save(measured.replace("\"potholes\":2", "\"potholes\":-2")).status)
                assertEquals(HttpStatusCode.OK, save(measured).status)
                assertEquals(HttpStatusCode.OK, save(measured).status)
                assertEquals(HttpStatusCode.Conflict,
                    save(pointFeature(rolledBackId), point.replace("pothole", "speed_bump")).status)

                val result = read(bbox)
                assertEquals("FeatureCollection", result.type)
                assertTrue(result.features.any { it.id == lineId && it.geometry.type == "LineString" })
                assertTrue(result.features.any { it.id == pointId && it.properties.eventType == "pothole" })
                assertFalse(result.features.any { it.id == rolledBackId })
                val returnedFeatures = Json.parseToJsonElement(
                    client.get(bbox) { bearerAuth(token) }.bodyAsText(),
                ).jsonObject.getValue("features").jsonArray
                val returnedPoint = returnedFeatures.single { it.jsonObject["id"]?.jsonPrimitive?.content == pointId }
                assertEquals(
                    Json.parseToJsonElement(point).jsonObject["properties"],
                    returnedPoint.jsonObject["properties"],
                )
                val otherArea = read("/v1/observations?bbox=-46.76,-23.60,-46.75,-23.59")
                assertFalse(otherArea.features.any { it.id in setOf(lineId, pointId) })
                val fromRecordings = read("$bbox&from_recordings=true").features
                assertFalse(fromRecordings.any { it.id in setOf(lineId, pointId) })
                val measurements = fromRecordings.single { it.id == measuredId }.properties
                assertEquals(42.75, measurements.speedKmh)
                assertEquals(2, measurements.potholes)
                assertEquals(1, measurements.speedBumps)
            }
        }
    }

    private fun pointFeature(id: String): String = """
        {"type":"Feature","id":"$id",
        "geometry":{"type":"Point","coordinates":[-46.8772,-23.5112]},
        "properties":{"kind":"event","type":"pothole","peak":5.1,"speed_kmh":28.0}}
    """.trimIndent()
}
