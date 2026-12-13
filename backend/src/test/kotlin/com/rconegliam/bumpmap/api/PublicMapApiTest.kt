package com.rconegliam.bumpmap.api

import io.ktor.client.call.body
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.util.UUID
import java.util.zip.GZIPInputStream
import javax.sql.DataSource
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive

class PublicMapApiTest {
    @Test
    fun installationsContributeToTheSamePublicMapWithoutExposingTripGeometry() {
        val installations = List(2) { UUID.randomUUID() }
        val tokens = listOf("a".repeat(64), "b".repeat(64))
        val tripName = "bumpmap_summary_trimmed_${UUID.randomUUID()}"
        val recordings = installations.map { UUID.nameUUIDFromBytes("$it/$tripName".encodeToByteArray()) }
        val road = "test-road-${UUID.randomUUID()}"
        val trips = recordings.mapIndexed { index, recording ->
            Observation(
                type = "Feature",
                id = UUID.randomUUID().toString(),
                geometry = Json.decodeFromString(
                    """{"type":"LineString","coordinates":[[0.1003,0.1001],[0.1006,0.1001]]}""",
                ),
                properties = ObservationProperties(
                    kind = "segment", roughness = 0.7, speedKmh = 20.0 + index * 20,
                    recordingId = recording.toString(), potholes = index, speedBumps = 0,
                ),
            )
        }
        fun obstacle(lon: Double, lat: Double, type: String, recording: UUID) = Observation(
            type = "Feature",
            id = UUID.randomUUID().toString(),
            geometry = Json.decodeFromString("""{"type":"Point","coordinates":[$lon,$lat]}"""),
            properties = ObservationProperties(
                kind = "event", speedKmh = 22.0, eventType = type, peak = 3.5,
                recordingId = recording.toString(),
            ),
        )
        val events = listOf(
            obstacle(0.10020, 0.1001, "pothole", recordings[0]),
            obstacle(0.10022, 0.1001, "pothole", recordings[1]),
            // The next two are about 8 m apart, but the last is >10 m from the first.
            obstacle(0.10027, 0.1001, "pothole", UUID.randomUUID()),
            obstacle(0.10034, 0.1001, "pothole", recordings[1]),
            obstacle(0.10065, 0.1001, "pothole", recordings[1]),
            obstacle(0.11030, 0.1101, "speed_bump", recordings[0]),
            // The first group and the next detection would both round to 10 m.
            obstacle(0.11000, 0.1100, "speed_bump", recordings[0]),
            obstacle(0.110086, 0.1100, "speed_bump", recordings[0]),
            obstacle(0.110087, 0.1100, "speed_bump", recordings[0]),
            obstacle(0.110092, 0.1100, "speed_bump", recordings[0]),
        )
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            pool.connection.use { connection ->
                connection.prepareStatement(
                    """
                    INSERT INTO map_street_ways (id, name, geom)
                    VALUES (?, 'Fixture Way', ST_GeomFromText('LINESTRING(0.1 0.1, 0.101 0.1)', 4326)),
                           (?, 'Fixture Event Way', ST_GeomFromText('LINESTRING(0.11 0.11, 0.111 0.11)', 4326))
                    """.trimIndent(),
                ).use {
                    it.setString(1, road)
                    it.setString(2, "$road-events")
                    it.executeUpdate()
                }
            }
            try {
                testApplication {
                    application {
                        bumpMapApi(
                            ObservationStore(pool), RecordingStore(pool), "legacy-test-token",
                            installations = InstallationStore(pool),
                        )
                    }
                    suspend fun register(id: UUID, token: String) = client.post("/v1/installations") {
                        bearerAuth(token)
                        contentType(ContentType.Application.Json)
                        setBody("""{"id":"$id"}""")
                    }.status
                    suspend fun upload(id: UUID, token: String?) =
                        client.put("/v1/recordings/$id/ndjson/0?parts=1&name=bumpmap_trip.ndjson") {
                            token?.let { bearerAuth(it) }
                            contentType(ContentType.Application.OctetStream)
                            setBody(byteArrayOf())
                        }.status
                    suspend fun publish(trip: Observation, token: String?, useSummary: Boolean = true) =
                        client.post(if (useSummary) "/v1/observations?recording_name=${tripName}_0.ndjson" else "/v1/observations") {
                        token?.let { bearerAuth(it) }
                        contentType(ContentType.Application.Json)
                        val observation = if (useSummary) trip.copy(properties = trip.properties.copy(peak = null)) else trip
                        setBody("""{"type":"FeatureCollection","features":[${Json.encodeToString(observation)}]}""")
                    }.status

                    assertEquals(HttpStatusCode.Unauthorized, upload(recordings[0], null))
                    assertEquals(HttpStatusCode.Unauthorized, publish(trips[0], null))
                    for (index in installations.indices) {
                        assertEquals(HttpStatusCode.NoContent, register(installations[index], tokens[index]))
                    }
                    assertEquals(HttpStatusCode.NoContent, register(installations[0], tokens[0]))
                    assertEquals(HttpStatusCode.Conflict, register(installations[0], tokens[1]))
                    assertEquals(HttpStatusCode.Forbidden, upload(recordings[0], tokens[1]))
                    assertEquals(HttpStatusCode.BadRequest, publish(trips[0], tokens[0], useSummary = false))
                    for (index in installations.indices) {
                        repeat(2) {
                            assertEquals(HttpStatusCode.Forbidden, upload(recordings[index], tokens[index]))
                            assertEquals(HttpStatusCode.OK, publish(trips[index], tokens[index]))
                        }
                    }
                    assertEquals(HttpStatusCode.Forbidden, publish(trips[0], tokens[1]))
                    val detailedPath = "/v1/public/map/observations?bbox=0.09,0.09,0.12,0.12"
                    // A count from an older recording is usable, but it cannot locate an obstacle.
                    val oldPage = Json.decodeFromString<MapObservationPage>(client.get(detailedPath).bodyAsText())
                    assertEquals(1, oldPage.features.single().properties.potholes)
                    for (event in events) {
                        val installation = recordings.indexOf(UUID.fromString(event.properties.recordingId))
                        val token = tokens.getOrNull(installation) ?: "legacy-test-token"
                        repeat(2) { assertEquals(HttpStatusCode.OK, publish(event, token, useSummary = installation >= 0)) }
                    }
                    assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/observations?bbox=0,0,1,1") {
                        bearerAuth(tokens[0])
                    }.status)
                    val map = client.get(detailedPath)
                    assertEquals(HttpStatusCode.OK, map.status)
                    assertEquals("public, max-age=20", map.headers["Cache-Control"])
                    assertEquals("Accept-Encoding", map.headers["Vary"])
                    val page = Json.decodeFromString<MapObservationPage>(map.bodyAsText())
                    val compressed = client.get(detailedPath) { header(HttpHeaders.AcceptEncoding, "gzip") }
                    assertEquals("gzip", compressed.headers[HttpHeaders.ContentEncoding])
                    val decoded = GZIPInputStream(compressed.body<ByteArray>().inputStream()).bufferedReader().use {
                        it.readText()
                    }
                    assertEquals(page, Json.decodeFromString<MapObservationPage>(decoded))
                    val segment = page.features.single { it.properties.kind == "segment" }
                    assertEquals(30.0, segment.properties.speedKmh)
                    assertEquals(3, segment.properties.potholes)
                    assertEquals(3, segment.properties.passages)
                    assertEquals("fair", segment.properties.mapQuality)
                    assertEquals(10L, segment.properties.penaltyPoints)
                    assertEquals(
                        Json.decodeFromString<Geometry>("""{"type":"LineString","coordinates":[[0.1,0.1],[0.101,0.1]]}"""),
                        segment.geometry,
                    )
                    val obstacles = page.features.filter { it.properties.kind == "event" }
                    assertEquals(6, obstacles.size)
                    val potholes = obstacles.filter { it.properties.eventType == "pothole" }
                        .sortedBy { it.geometry.coordinates[0].jsonPrimitive.double }
                    val bumps = obstacles.filter { it.properties.eventType == "speed_bump" }
                        .sortedBy { it.geometry.coordinates[0].jsonPrimitive.double }
                    assertEquals(3, bumps.map { it.geometry }.distinct().size)
                    for ((marker, measured) in (potholes + bumps.last()).zip(listOf(events[1], events[3], events[4], events[5]))) {
                        val (lon, lat) = marker.geometry.coordinates.map { it.jsonPrimitive.double }
                        val (measuredLon, measuredLat) = measured.geometry.coordinates.map { it.jsonPrimitive.double }
                        assertTrue(abs(lon - measuredLon) <= 0.00003, "Projected longitude for ${marker.id}")
                        assertEquals(measuredLat - 0.0001, lat, absoluteTolerance = 0.000001)
                    }
                    val overview = client.get("/v1/public/map/observations?bbox=0,0,0.2,0.2")
                    val overviewPage = Json.decodeFromString<MapObservationPage>(overview.bodyAsText())
                    assertEquals(1, overviewPage.features.count { it.properties.eventType == "pothole" })
                    assertEquals(1, overviewPage.features.count { it.properties.eventType == "speed_bump" })
                    assertFalse(map.bodyAsText().contains("recording_id"))
                    assertTrue((trips + events).none { trip -> page.features.any { it.id == trip.id } })
                    deleteObservation(pool, events[4].id)
                    val afterDeletion = Json.decodeFromString<MapObservationPage>(client.get(detailedPath).bodyAsText())
                    assertEquals(2, afterDeletion.features.count { it.properties.eventType == "pothole" })
                    fun eraseInstallation(): Long = pool.connection.use { connection ->
                        connection.prepareStatement("SELECT bumpmap_erase_installation_observations(?)").use {
                            it.setObject(1, installations[0])
                            it.executeQuery().use { rows ->
                                check(rows.next())
                                rows.getLong(1)
                            }
                        }
                    }
                    assertEquals(7L, eraseInstallation())
                    assertEquals(0L, eraseInstallation())
                    val afterErasure = Json.decodeFromString<MapObservationPage>(client.get(detailedPath).bodyAsText())
                    assertEquals(2, afterErasure.features.single { it.properties.kind == "segment" }.properties.passages)
                    assertEquals(HttpStatusCode.OK, client.get("/v1/public/map/statistics?level=city").status)
                    assertEquals(HttpStatusCode.OK, client.get("/v1/public/map/route/config").status)
                }
            } finally {
                pool.connection.use { connection ->
                    for (recording in recordings) {
                        connection.prepareStatement("DELETE FROM recording_files WHERE recording_id = ?").use {
                            it.setObject(1, recording)
                            it.executeUpdate()
                        }
                    }
                    for (trip in trips + events) {
                        connection.prepareStatement("DELETE FROM road_observations WHERE id = ?").use {
                            it.setObject(1, UUID.fromString(trip.id))
                            it.executeUpdate()
                        }
                    }
                    for (id in installations) {
                        connection.prepareStatement("DELETE FROM app_installations WHERE id = ?").use {
                            it.setObject(1, id)
                            it.executeUpdate()
                        }
                    }
                    connection.prepareStatement("DELETE FROM map_street_ways WHERE id IN (?, ?)").use {
                        it.setString(1, road)
                        it.setString(2, "$road-events")
                        it.executeUpdate()
                    }
                }
            }
        }
    }

    @Test
    fun distancesOnABendUseTheLengthOfEachLeg() {
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            pool.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        """
                        WITH road AS (SELECT 'SRID=4326;LINESTRING(0 60,0.001 60,0.001 60.01)'::geography AS way)
                        SELECT abs(bumpmap_event_position_m(way, 'SRID=4326;POINT(0.00022 60)'::geography)
                               - bumpmap_event_position_m(way, 'SRID=4326;POINT(0.0001 60)'::geography))
                        FROM road
                        """.trimIndent(),
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(6.7, result.getDouble(1), absoluteTolerance = 0.1)
                    }
                }
            }
        }
    }

    private fun deleteObservation(pool: DataSource, id: String) {
        pool.connection.use { connection ->
            connection.prepareStatement("DELETE FROM road_observations WHERE id = ?").use {
                it.setObject(1, UUID.fromString(id))
                it.executeUpdate()
            }
        }
    }
}
