package com.rconegliam.bumpmap.api

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.testing.testApplication
import java.util.UUID
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.postgresql.ds.PGSimpleDataSource

class MapStatisticsApiTest {
    @Test
    fun authenticatesAndValidatesBeforeQuerying() {
        databasePool(System.getenv()).use { pool ->
            testApplication {
                application { statisticsApi(pool) }
                for (token in listOf(null, WRITE_TOKEN, "wrong-map-token")) {
                    val response = client.get("$STATISTICS_URL?level=city") {
                        token?.let { bearerAuth(it) }
                    }
                    assertEquals(HttpStatusCode.Unauthorized, response.status)
                    assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
                }
                val invalidQueries = listOf(
                    "", "level=continent", "level=city&sort=name", "level=city&limit=0",
                    "level=city&limit=101", "level=city&limit=two", "level=city&offset=-1",
                    "level=city&offset=2147483648",
                    "level=country&country=XT", "level=state&state=XT-01", "level=city&city=XT-01-A",
                    "level=street&city=", "level=street&state=%25", "level=street&state=XT-01&state=XT-02",
                    "level=city&sort_by=place", "level=city&direction=asc",
                    "level=city&sort_by=name&direction=asc", "level=city&sort_by=place&direction=down",
                    "level=city&sort_by=place&sort_by=rank&direction=asc",
                    "level=city&sort_by=place&direction=asc&direction=desc",
                )
                for (query in invalidQueries) {
                    val response = client.get("$STATISTICS_URL?$query") { bearerAuth(READ_TOKEN) }
                    assertEquals(HttpStatusCode.BadRequest, response.status, query)
                    assertEquals("""{"error":"invalid_statistics_query"}""", response.bodyAsText(), query)
                    assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
                }
            }
        }
    }

    @Test
    fun aggregatesMeasuredPassagesAtEachAdministrativeLevelAndMatchesMapScoring() = withSchema { database ->
        val store = ObservationStore(database)
        val west = seedObservations(store)
        testApplication {
            application { statisticsApi(database) }
            val cities = client.statistics("level=city")
            assertEquals(3L, cities.total)
            assertEquals(listOf("XT-01-B", "XT-01-C", "XT-01-A"), cities.items.map { it.id })
            val alpha = cities.items.last()
            assertEquals("Alpha", alpha.name)
            assertEquals("Alpha", alpha.city)
            assertEquals("Central", alpha.state)
            assertEquals("Testland", alpha.country)
            assertEquals(5L, alpha.segmentCount)
            assertEquals(5 * MEASURED_KM, alpha.observedKm, 0.00001)
            assertEquals(56.4, alpha.averageSpeedKmh, 0.00001)
            assertEquals(1L, alpha.potholes)
            assertEquals(2L, alpha.speedBumps)

            val mapResponse = client.get("/v1/map/observations?bbox=-0.05,-0.05,0.1,0.1") {
                bearerAuth(READ_TOKEN)
            }
            assertEquals(HttpStatusCode.OK, mapResponse.status)
            val westScores = Json.parseToJsonElement(mapResponse.bodyAsText()).jsonObject.getValue("features")
                .jsonArray.map { it.jsonObject }
                .filter { it.getValue("id").jsonPrimitive.content in west }
                .map { it.getValue("properties").jsonObject.getValue("penalty_points").jsonPrimitive.long }
            assertEquals(listOf(0L, 0L, 8L, 25L, 32L), westScores.sorted())
            assertEquals(westScores.average(), alpha.averagePenaltyPoints)

            // Some measurements have state or country coverage only.
            val state = client.statistics("level=state").items.single()
            assertEquals("XT-01", state.id)
            assertEquals("Central", state.state)
            assertEquals("Testland", state.country)
            assertEquals(8L, state.segmentCount)
            assertEquals(69.0 / 8, state.averagePenaltyPoints)

            val country = client.statistics("level=country").items.single()
            assertEquals("XT", country.id)
            assertEquals("Testland", country.country)
            assertEquals(9L, country.segmentCount)
            assertEquals(9 * MEASURED_KM, country.observedKm, 0.00001)
        }
    }

    @Test
    fun sortsColumnValuesAcrossPagesAndKeepsOriginalRank() = withSchema { database ->
        seedObservations(ObservationStore(database))
        database.connection.use { connection ->
            connection.createStatement().use { it.executeUpdate("UPDATE map_admin_areas SET name = 'Álpha' WHERE id = 'XT-01-A'") }
        }
        testApplication {
            application { statisticsApi(database) }
            val query = "level=city&state=XT-01&limit=1"
            val alpha = client.statistics("$query&sort_by=place&direction=asc")
            assertEquals(3L, alpha.total)
            assertEquals("Álpha", alpha.items.single().name)
            assertEquals(3L, alpha.items.single().rankingPosition)
            assertEquals("Beta", client.statistics("$query&sort_by=place&direction=asc&offset=1").items.single().name)
            assertEquals("Gamma", client.statistics("$query&sort_by=place&direction=desc").items.single().name)
            assertEquals("Álpha", client.statistics("$query&sort_by=segment_count&direction=desc").items.single().name)
            assertEquals("Álpha", client.statistics("$query&sort_by=rank&direction=desc").items.single().name)
            assertEquals(1L, client.statistics("$query&sort_by=rank&direction=asc").items.single().rankingPosition)
            for (column in listOf("observed_km", "average_speed_kmh", "potholes", "speed_bumps", "average_penalty_points")) {
                assertEquals(3L, client.statistics("$query&sort_by=$column&direction=desc").total)
            }
        }
    }

    @Test
    fun ranksTheNearestNamedStreetAndUsesStablePaging() = withSchema { database ->
        val store = ObservationStore(database)
        testApplication {
            application { statisticsApi(database) }
            assertEquals(MapStatisticsPage(emptyList(), 0), client.statistics("level=street"))
            seedObservations(store)

            val streets = client.statistics("level=street&sort=coverage")
            assertEquals(2L, streets.total)
            val (alpha, beta) = streets.items
            assertEquals("Shared Road", alpha.name)
            assertEquals(alpha.name, beta.name)
            assertNotEquals(alpha.id, beta.id)
            assertEquals("Alpha", alpha.city)
            assertEquals("Beta", beta.city)
            assertEquals(3L, alpha.segmentCount)
            assertEquals(1L, beta.segmentCount)
            assertEquals(3 * MEASURED_KM, alpha.observedKm, 0.00001)
            assertEquals(64.0, alpha.averageSpeedKmh)
            assertEquals(57.0 / 3, alpha.averagePenaltyPoints)
            assertEquals(2.0, beta.averagePenaltyPoints)
            assertEquals(1L, alpha.potholes)
            assertEquals(2L, alpha.speedBumps)
            assertEquals(listOf(beta.id, alpha.id), client.statistics("level=street&sort=best").items.map { it.id })
            assertEquals(listOf(alpha.id, beta.id), client.statistics("level=street&sort=worst").items.map { it.id })

            val first = client.statistics("level=city&sort=coverage&limit=1&offset=1")
            val second = client.statistics("level=city&sort=coverage&limit=1&offset=2")
            assertEquals("XT-01-B", first.items.single().id)
            assertEquals("XT-01-C", second.items.single().id)
            assertEquals(3L, first.total)
            assertEquals(3L, second.total)
            assertEquals(MapStatisticsPage(emptyList(), 3), client.statistics("level=city&limit=1&offset=3"))
        }
    }

    @Test
    fun ranksANearbyStreetInsideTheSegmentsCityOverACloserStreetOutsideIt() = withSchema { database ->
        database.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    INSERT INTO map_street_ways VALUES
                        ('inside', 'Inside Road', ST_GeomFromText('LINESTRING (0.0098 0.0119, 0.0098 0.0121)', 4326)),
                        ('outside', 'Outside Road', ST_GeomFromText('LINESTRING (0.01002 0.0119, 0.01002 0.0121)', 4326))
                    """.trimIndent()
                )
            }
        }
        assertTrue(ObservationStore(database).save(listOf(Observation(
            "Feature", UUID.randomUUID().toString(),
            Json.decodeFromString("""{"type":"LineString","coordinates":[[0.0099,0.012],[0.01,0.012]]}"""),
            ObservationProperties(
                kind = "segment", speedKmh = 60.0, quality = "good", score = 70, roughness = 0.5,
                recordingId = UUID.randomUUID().toString(), potholes = 0, speedBumps = 0,
            ),
        ))))
        testApplication {
            application { statisticsApi(database) }
            val item = client.statistics("level=street").items.single()
            assertEquals("Inside Road", item.name)
            assertEquals("Alpha", item.city)
        }
    }

    private fun Application.statisticsApi(database: DataSource) {
        bumpMapApi(ObservationStore(database), RecordingStore(database), WRITE_TOKEN, READ_TOKEN)
    }

    @Test
    fun filtersAllStatisticsLevelsByAncestorsBeforeSortingAndPagination() = withSchema { database ->
        database.connection.use { connection ->
            connection.createStatement().use { sql ->
                sql.execute("""
                    INSERT INTO map_admin_areas
                    SELECT id, level, name, parent_id, ST_Multi(ST_MakeEnvelope(1, 1, 2, 2, 4326))
                    FROM (VALUES ('YT', 'country', 'Otherland', NULL),
                                 ('YT-01', 'state', 'North', 'YT'),
                                 ('YT-01-A', 'city', 'Delta', 'YT-01')) AS areas(id, level, name, parent_id);
                    INSERT INTO map_street_ways VALUES
                    ('6', 'Shared Road', ST_GeomFromText('LINESTRING(1.1 1.1, 1.2 1.1)', 4326));
                """.trimIndent())
            }
        }
        val store = ObservationStore(database)
        seedObservations(store)
        assertTrue(store.save(listOf(Observation(
            "Feature", UUID.randomUUID().toString(),
            Json.decodeFromString("""{"type":"LineString","coordinates":[[1.12,1.1],[1.13,1.1]]}"""),
            ObservationProperties(
                kind = "segment", speedKmh = 30.0, quality = "good", score = 100, roughness = 0.75,
                recordingId = UUID.randomUUID().toString(), potholes = 0, speedBumps = 0,
            ),
        ))))
        testApplication {
            application { statisticsApi(database) }
            val areas = client.get("/v1/public/map/statistics/areas")
            assertEquals(HttpStatusCode.OK, areas.status)
            assertTrue(MapStatisticsArea("YT-01-A", "Delta", "city", "YT-01") in
                Json.decodeFromString<List<MapStatisticsArea>>(areas.bodyAsText()))
            val all = client.statistics("level=street")
            assertEquals(setOf("Alpha", "Beta", "Delta"), all.items.map { it.city }.toSet())
            val state = client.statistics("level=street&country=XT&state=XT-01&sort=worst&limit=1")
            assertEquals(listOf("Alpha"), state.items.map { it.city })
            assertEquals(2L, state.total)
            val next = client.statistics("level=street&state=XT-01&sort=worst&limit=1&offset=1")
            assertEquals(listOf("Beta"), next.items.map { it.city })
            assertEquals(2L, next.total)
            assertEquals(listOf("Delta"), client.statistics("level=street&country=YT").items.map { it.city })
            assertEquals(listOf("Beta"), client.statistics("level=street&city=XT-01-B").items.map { it.city })
            assertEquals(listOf("Alpha"), client.statistics(
                "level=street&country=XT&state=XT-01&city=XT-01-A",
            ).items.map { it.city })
            assertEquals(MapStatisticsPage(emptyList(), 0), client.statistics("level=street&city=XT-01-D"))
            assertEquals(listOf("Delta"), client.statistics("level=city&state=YT-01").items.map { it.name })
            assertEquals(listOf("Delta"), client.statistics("level=city&country=YT").items.map { it.name })
            assertEquals(listOf("North"), client.statistics("level=state&country=YT").items.map { it.name })

            for (query in listOf(
                "level=street&state=YT-01&city=XT-01-A", "level=street&country=YT&city=XT-01-A",
                "level=city&state=XT", "level=state&country=XX",
            )) {
                val response = client.get("/v1/public/map/statistics?$query")
                assertEquals(HttpStatusCode.BadRequest, response.status, query)
                assertEquals("""{"error":"invalid_statistics_query"}""", response.bodyAsText())
            }
        }
    }

    @Test
    fun municipalDashboardScopesRankingsAndMapToOneCityWithoutExposingRecordings() = withSchema { database ->
        seedObservations(ObservationStore(database))
        testApplication {
            application { statisticsApi(database) }
            for (path in listOf("/painel", "/painel/relatorio")) {
                val page = client.get(path)
                assertEquals(HttpStatusCode.OK, page.status)
                assertTrue(page.bodyAsText().contains("Top 50 piores trechos"))
            }
            val path = "/v1/public/map/municipal"
            assertEquals(HttpStatusCode.BadRequest, client.get("$path?city=%25").status)
            assertEquals(HttpStatusCode.NotFound, client.get("$path?city=XT-01").status)
            val response = client.get("$path?city=XT-01-A")
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
            val body = response.bodyAsText()
            val dashboard = Json.parseToJsonElement(body).jsonObject
            val summary = dashboard.getValue("summary").jsonObject
            assertEquals(5 * MEASURED_KM, summary.getValue("km").jsonPrimitive.double, 0.00001)
            assertEquals(2L, summary.getValue("passages").jsonPrimitive.long)
            assertEquals(1L, summary.getValue("potholes").jsonPrimitive.long)
            assertTrue(summary.getValue("last_update").jsonPrimitive.content.startsWith("20"))
            assertEquals(1L, summary.getValue("quality").jsonObject.getValue("poor").jsonPrimitive.long)
            val segments = dashboard.getValue("segments").jsonArray
            assertEquals(listOf(25L, 13L), segments.map { it.jsonObject.getValue("penalty").jsonPrimitive.long })
            assertEquals("Shared Road", dashboard.getValue("streets").jsonArray.first()
                .jsonObject.getValue("name").jsonPrimitive.content)
            assertEquals(3, dashboard.getValue("map").jsonObject.getValue("features").jsonArray.size)
            assertTrue(!body.contains("recording_id"))

            val empty = Json.parseToJsonElement(client.get("$path?city=XT-01-D").bodyAsText()).jsonObject
            assertTrue(empty.getValue("segments").jsonArray.isEmpty())
            assertEquals(0, empty.getValue("summary").jsonObject.getValue("km").jsonPrimitive.double.toInt())

            val gamma = Json.parseToJsonElement(client.get("$path?city=XT-01-C").bodyAsText()).jsonObject
            assertEquals(1, gamma.getValue("segments").jsonArray.size)
            assertTrue(gamma.getValue("streets").jsonArray.isEmpty())
        }
    }

    @Test
    fun servesNormalizedTilesWithMeasuredCoverageOnly() = withSchema { database ->
        seedObservations(ObservationStore(database))
        testApplication {
            application { statisticsApi(database) }
            fun tile(z: Int, lon: Double, lat: Double): String {
                val n = 1 shl z
                val x = ((lon + 180) / 360 * n).toInt()
                val rad = Math.toRadians(lat)
                val y = ((1 - kotlin.math.ln(kotlin.math.tan(rad) + 1 / kotlin.math.cos(rad)) / Math.PI) / 2 * n).toInt()
                return "/v1/public/map/tiles/$z/$x/$y"
            }
            suspend fun features(path: String): List<JsonObject> {
                val response = client.get(path)
                assertEquals(HttpStatusCode.OK, response.status, path)
                assertEquals("application/geo+json", response.headers[HttpHeaders.ContentType])
                assertTrue(!response.bodyAsText().contains("recording_id"))
                return Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("features").jsonArray
                    .map { it.jsonObject }
            }
            fun JsonObject.properties() = getValue("properties").jsonObject
            fun JsonObject.kind() = properties().getValue("kind").jsonPrimitive.content

            val detail = features("${tile(16, 0.005, 0.005)}.geojson")
            assertTrue(detail.any { it.kind() == "segment" })
            assertTrue(detail.any { it.kind() == "event" && it.properties().getValue("type").jsonPrimitive.content == "pothole" })
            val overview = features("${tile(12, 0.005, 0.005)}.geojson")
            assertTrue(overview.isNotEmpty() && overview.all { it.kind() == "segment" || it.kind() == "event" })

            val coverage = features("${tile(5, 0.005, 0.005)}.geojson")
            assertTrue(coverage.isNotEmpty())
            assertTrue(coverage.all { it.kind() == "coverage" && it.getValue("geometry").jsonObject
                .getValue("type").jsonPrimitive.content == "Point" })
            val km = coverage.sumOf { it.properties().getValue("matched_road_km").jsonPrimitive.double }
            // Only roads matched to measurements count; the fixture has a handful of ~22 m sections.
            assertTrue(km in 0.01..1.0, km.toString())
            assertEquals(coverage.map { it.getValue("id") }, features("${tile(5, 0.005, 0.005)}.geojson").map { it.getValue("id") })
            assertTrue(features("${tile(5, 120.0, 40.0)}.geojson").isEmpty())
            assertTrue(features("${tile(16, 0.03, 0.03)}.geojson").isEmpty())

            val mvt = client.get("${tile(14, 0.005, 0.005)}.mvt")
            assertEquals(HttpStatusCode.OK, mvt.status)
            assertEquals("application/vnd.mapbox-vector-tile", mvt.headers[HttpHeaders.ContentType])
            assertEquals("public, max-age=60, stale-while-revalidate=600", mvt.headers[HttpHeaders.CacheControl])
            val bytes = mvt.body<ByteArray>()
            assertTrue(String(bytes, Charsets.ISO_8859_1).contains("roads"))
            val etag = assertNotNull(mvt.headers[HttpHeaders.ETag])
            val cached = client.get("${tile(14, 0.005, 0.005)}.mvt") { header(HttpHeaders.IfNoneMatch, etag) }
            assertEquals(HttpStatusCode.NotModified, cached.status)
            val coverageMvt = client.get("${tile(3, 0.005, 0.005)}.mvt")
            assertEquals("public, max-age=300, stale-while-revalidate=600", coverageMvt.headers[HttpHeaders.CacheControl])
            assertTrue(String(coverageMvt.body<ByteArray>(), Charsets.ISO_8859_1).contains("coverage"))
            val empty = client.get("${tile(14, 120.0, 40.0)}.mvt")
            assertEquals(HttpStatusCode.OK, empty.status)
            assertEquals(0, empty.body<ByteArray>().size)

            for (path in listOf("17/0/0.mvt", "2/4/0.mvt", "02/0/0.mvt", "2/0/0.png", "2/0/x.mvt")) {
                val invalid = client.get("/v1/public/map/tiles/$path")
                assertEquals(HttpStatusCode.NotFound, invalid.status, path)
                assertEquals("""{"error":"invalid_tile"}""", invalid.bodyAsText())
            }
            val tileJson = Json.parseToJsonElement(client.get("/v1/public/map/tiles.json") {
                header("X-Forwarded-Proto", "https")
                header(HttpHeaders.Host, "bumpmap.example")
            }.bodyAsText()).jsonObject
            assertEquals("https://bumpmap.example/v1/public/map/tiles/{z}/{x}/{y}.mvt",
                tileJson.getValue("tiles").jsonArray.single().jsonPrimitive.content)
            assertEquals(listOf("coverage", "roads", "events"), tileJson.getValue("vector_layers").jsonArray
                .map { it.jsonObject.getValue("id").jsonPrimitive.content })

            // The legacy bounding-box endpoint keeps its contract.
            val legacy = client.get("/v1/public/map/observations?bbox=0,0,0.02,0.02")
            assertEquals(HttpStatusCode.OK, legacy.status)
            assertEquals("public, max-age=20", legacy.headers[HttpHeaders.CacheControl])
        }
    }

    @Test
    fun geoJsonTileSkipsRoadsWithOnlyBoundingBoxOverlap() = withSchema { database ->
        database.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("""
                    INSERT INTO public_map_features (overview, id, road_id, geom, speed, penalty)
                    VALUES (false, '00000000-0000-0000-0000-000000000001', '1',
                            ST_GeomFromText('LINESTRING(-0.001 0.004, -0.001 0.006, 0.003 0.006)', 4326), 30, 5)
                """.trimIndent())
            }
        }
        testApplication {
            application { statisticsApi(database) }
            val response = client.get("/v1/public/map/tiles/16/32768/32767.geojson")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("features").jsonArray.isEmpty())
        }
    }

    @Test
    fun searchesPlacesAndListsOnlyMeasuredCitiesOnTheDashboard() = withSchema { database ->
        database.connection.use { connection ->
            connection.createStatement().use {
                it.execute("""
                    INSERT INTO map_admin_areas VALUES
                    ('XT-01-E', 'city', 'Éden Distante', 'XT-01', ST_Multi(ST_MakeEnvelope(0.02, 0.02, 0.03, 0.03, 4326))),
                    ('XT-01-F', 'city', 'Foxtrot', 'XT-01', ST_Multi(ST_MakeEnvelope(0.02, 0.00, 0.03, 0.01, 4326))),
                    ('XT-01-G', 'city', 'Golf', 'XT-01', ST_Multi(ST_MakeEnvelope(0.0045, 0.0049, 0.0048, 0.0051, 4326)))
                """.trimIndent())
            }
        }
        seedObservations(ObservationStore(database))
        testApplication {
            application { statisticsApi(database) }
            suspend fun places(query: String): List<JsonObject> {
                val response = client.get("/v1/public/map/places?$query")
                assertEquals(HttpStatusCode.OK, response.status, query)
                assertEquals("public, max-age=300", response.headers[HttpHeaders.CacheControl])
                return Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("items").jsonArray.map { it.jsonObject }
            }
            val eden = places("q=eden&level=city").single()
            assertEquals("XT-01-E", eden.getValue("id").jsonPrimitive.content)
            assertEquals("XT-01", eden.getValue("parent_id").jsonPrimitive.content)
            assertEquals(false, eden.getValue("measured").jsonPrimitive.boolean)
            assertEquals(listOf(0.02, 0.02, 0.03, 0.03), eden.getValue("bbox").jsonArray.map { it.jsonPrimitive.double })
            assertEquals(true, places("q=ALPHA").single().getValue("measured").jsonPrimitive.boolean)
            assertEquals(false, places("q=golf").single().getValue("measured").jsonPrimitive.boolean)
            assertEquals(true, places("q=foxtrot").single().getValue("measured").jsonPrimitive.boolean)
            assertEquals(listOf("XT-01-A", "XT-01-B", "XT-01-F", "XT-01-C"),
                places("level=city").map { it.getValue("id").jsonPrimitive.content })
            assertEquals("Alpha", Json.parseToJsonElement(client.get("/v1/public/map/places/XT-01-A").bodyAsText())
                .jsonObject.getValue("name").jsonPrimitive.content)
            assertEquals(HttpStatusCode.NotFound, client.get("/v1/public/map/places/XT-99").status)
            for (query in listOf("level=street", "limit=0", "limit=51", "q=" + "a".repeat(81), "q=a&q=b")) {
                val response = client.get("/v1/public/map/places?$query")
                assertEquals(HttpStatusCode.BadRequest, response.status, query)
                assertEquals("""{"error":"invalid_place_query"}""", response.bodyAsText())
            }

            fun cities(body: String) = Json.parseToJsonElement(body).jsonObject.getValue("cities").jsonArray
                .map { it.jsonObject.getValue("id").jsonPrimitive.content }
            assertEquals(listOf("XT-01-A", "XT-01-B", "XT-01-F", "XT-01-C"),
                cities(client.get("/v1/public/map/municipal?city=XT-01-A").bodyAsText()))
            assertEquals(listOf("XT-01-A", "XT-01-B", "XT-01-E", "XT-01-F", "XT-01-C"),
                cities(client.get("/v1/public/map/municipal?city=XT-01-E").bodyAsText()))

            val areas = client.get("/v1/public/map/statistics/areas") { header(HttpHeaders.AcceptEncoding, "gzip") }
            assertEquals("public, max-age=300", areas.headers[HttpHeaders.CacheControl])
            assertEquals("gzip", areas.headers[HttpHeaders.ContentEncoding])
        }
    }

    @Test
    fun municipalDashboardScoresBothSidesOfABorderRoadIndependently() = withSchema { database ->
        database.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    INSERT INTO map_street_ways VALUES (
                        'border', 'Border Road', ST_GeomFromText('LINESTRING (0.008 0.015, 0.011 0.015)', 4326)
                    )
                    """.trimIndent()
                )
            }
        }
        val westTrip = UUID.randomUUID().toString()
        val eastTrip = UUID.randomUUID().toString()
        fun segment(start: Double, end: Double, roughness: Double, speed: Double, potholes: Int, bumps: Int, trip: String) =
            Observation(
                "Feature", UUID.randomUUID().toString(),
                Json.decodeFromString("""{"type":"LineString","coordinates":[[$start,0.015],[$end,0.015]]}"""),
                ObservationProperties(
                    kind = "segment", speedKmh = speed, quality = "good", score = 70, roughness = roughness,
                    recordingId = trip, potholes = potholes, speedBumps = bumps,
                ),
            )
        fun event(lon: Double, trip: String) = Observation(
            "Feature", UUID.randomUUID().toString(),
            Json.decodeFromString("""{"type":"Point","coordinates":[$lon,0.015]}"""),
            ObservationProperties(
                kind = "event", speedKmh = 30.0, eventType = "pothole", peak = 8.0, recordingId = trip,
            ),
        )
        assertTrue(ObservationStore(database).save(listOf(
            segment(0.0097, 0.00999, 0.5, 60.0, 1, 0, westTrip),
            segment(0.00990, 0.01004, 0.5, 60.0, 9, 9, westTrip),
            segment(0.01001, 0.01025, 2.5, 30.0, 2, 1, eastTrip),
            event(0.00996, westTrip), event(0.00998, westTrip), event(0.01004, eastTrip),
        )))

        testApplication {
            application { statisticsApi(database) }
            for ((city, penalty, potholes, bumps) in listOf(
                listOf("XT-01-A", "10", "1", "0"),
                listOf("XT-01-B", "65", "2", "1"),
            )) {
                val response = client.get("/v1/public/map/municipal?city=$city")
                assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
                val dashboard = Json.parseToJsonElement(response.bodyAsText()).jsonObject
                val summary = dashboard.getValue("summary").jsonObject
                val road = dashboard.getValue("segments").jsonArray.single().jsonObject
                val street = dashboard.getValue("streets").jsonArray.single().jsonObject
                assertEquals(1L, road.getValue("passages").jsonPrimitive.long)
                assertEquals(penalty.toLong(), road.getValue("penalty").jsonPrimitive.long)
                for (reportRow in listOf(summary, road, street)) {
                    assertEquals(potholes.toLong(), reportRow.getValue("potholes").jsonPrimitive.long)
                    assertEquals(bumps.toLong(), reportRow.getValue("speed_bumps").jsonPrimitive.long)
                }
                val features = dashboard.getValue("map").jsonObject.getValue("features").jsonArray
                val geometries = features.map { it.jsonObject.getValue("geometry").jsonObject }
                val point = geometries.single { it.getValue("type").jsonPrimitive.content == "Point" }
                val line = geometries.single { it.getValue("type").jsonPrimitive.content == "LineString" }
                val positions = line.getValue("coordinates").jsonArray + listOf(point.getValue("coordinates"))
                val ranges = if (city.endsWith("-A")) 0.008..0.01 else 0.01..0.011
                assertTrue(positions.all { it.jsonArray[0].jsonPrimitive.double in ranges })
            }
        }
    }

    @Test
    fun municipalDashboardDoesNotMoveObstacleMarkersToDistantRoadSections() = withSchema { database ->
        database.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    INSERT INTO map_street_ways VALUES (
                        'border', 'Border Road',
                        ST_GeomFromText('LINESTRING (0.0097 0.014, 0.0101 0.014, 0.0101 0.017)', 4326)
                    )
                    """.trimIndent()
                )
            }
        }
        val trip = UUID.randomUUID().toString()
        fun event(lon: Double, lat: Double) = Observation(
            "Feature", UUID.randomUUID().toString(),
            Json.decodeFromString("""{"type":"Point","coordinates":[$lon,$lat]}"""),
            ObservationProperties(
                kind = "event", speedKmh = 30.0, eventType = "pothole", peak = 8.0, recordingId = trip,
            ),
        )
        // Both detections are inside Alpha. The second matches the road running
        // outside Alpha, about 220 m from the only in-city part of that road.
        assertTrue(ObservationStore(database).save(listOf(event(0.009999, 0.014), event(0.00998, 0.016))))
        testApplication {
            application { statisticsApi(database) }
            val response = client.get("/v1/public/map/municipal?city=XT-01-A")
            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
            val dashboard = Json.parseToJsonElement(response.bodyAsText()).jsonObject
            assertEquals(2L, dashboard.getValue("summary").jsonObject.getValue("potholes").jsonPrimitive.long)
            val features = dashboard.getValue("map").jsonObject.getValue("features").jsonArray
            assertEquals(1, features.size)
            val geometry = features.single().jsonObject.getValue("geometry").jsonObject
            assertEquals("Point", geometry.getValue("type").jsonPrimitive.content)
            val position = geometry.getValue("coordinates").jsonArray
            assertEquals(0.01, position[0].jsonPrimitive.double)
            assertEquals(0.014, position[1].jsonPrimitive.double)
        }
    }

    private suspend fun HttpClient.statistics(query: String): MapStatisticsPage {
        val response = get("$STATISTICS_URL?$query") { bearerAuth(READ_TOKEN) }
        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.OK, response.status, body)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        return Json.decodeFromString(body)
    }

    private fun seedObservations(store: ObservationStore): Set<String> {
        val recording = UUID.randomUUID().toString()
        val otherRecording = UUID.randomUUID().toString()
        fun segment(
            start: Double, end: Double, latitude: Double, speed: Double, roughness: Double?,
            potholes: Int = 0, bumps: Int = 0, recordingId: String = recording,
        ): Observation = Observation(
            "Feature", UUID.randomUUID().toString(),
            Json.decodeFromString("""{"type":"LineString","coordinates":[[$start,$latitude],[$end,$latitude]]}"""),
            ObservationProperties(
                kind = "segment", speedKmh = speed, quality = "good", score = 70, roughness = roughness,
                recordingId = recordingId, potholes = potholes, speedBumps = bumps,
            ),
        )

        val west = listOf(
            segment(0.0049, 0.0051, 0.00520, 75.0, 0.1), // About 22 m from Shared Road.
            segment(0.0049, 0.0051, 0.00520, 30.0, 1.60, 1, 1, otherRecording),
            segment(0.0069, 0.0071, 0.005, 87.0, 2.9, bumps = 1),
            segment(0.0049, 0.0051, 0.00523, 30.0, null), // About 25.4 m from Shared Road.
            segment(0.0099, 0.0101, 0.010, 60.0, 0.6), // Midpoint is on the two-city border.
        )
        val event = Observation(
            "Feature", UUID.randomUUID().toString(),
            Json.decodeFromString("""{"type":"Point","coordinates":[0.005,0.005]}"""),
            ObservationProperties(
                kind = "event", speedKmh = 30.0, eventType = "pothole", peak = 8.0, recordingId = recording,
            ),
        )
        val unrecorded = segment(0.0049, 0.0051, 0.005, 35.0, 0.9).let {
            it.copy(properties = it.properties.copy(recordingId = null, potholes = null, speedBumps = null))
        }
        assertTrue(store.save(west + listOf(
            segment(0.0149, 0.0151, 0.005, 90.0, 0.9),
            segment(0.0049, 0.0051, 0.025, 90.0, 0.9),
            segment(0.0249, 0.0251, 0.005, 60.0, 0.6),
            segment(0.0349, 0.0351, 0.005, 60.0, 0.6),
            segment(0.0599, 0.0601, 0.005, 15.0, 4.0, potholes = 10),
            unrecorded, event,
        )))
        return west.map { it.id }.toSet()
    }

    private fun withSchema(test: (DataSource) -> Unit) {
        databasePool(System.getenv()).use { pool ->
            migrate(pool)
            val schema = "map_stats_" + UUID.randomUUID().toString().replace("-", "")
            pool.connection.use { connection ->
                connection.createStatement().use { it.execute("CREATE SCHEMA $schema") }
            }
            try {
                val original = pool.dataSource as PGSimpleDataSource
                val database = PGSimpleDataSource().apply {
                    setURL(original.getURL())
                    user = original.user
                    password = original.password
                    currentSchema = "$schema,public"
                }
                database.connection.use { connection ->
                    connection.createStatement().use { it.execute(FIXTURE_SQL) }
                }
                test(database)
            } finally {
                pool.connection.use { connection ->
                    connection.createStatement().use { it.execute("DROP SCHEMA $schema CASCADE") }
                }
            }
        }
    }

    private companion object {
        const val WRITE_TOKEN = "synthetic-test-write-token-unused-outside-tests"
        const val READ_TOKEN = "synthetic-test-map-token-unused-outside-tests"
        const val STATISTICS_URL = "/v1/map/statistics"
        const val MEASURED_KM = 0.0222639
        val FIXTURE_SQL = """
            CREATE TABLE road_observations (LIKE public.road_observations INCLUDING ALL);
            CREATE TABLE map_admin_areas (
                id text PRIMARY KEY,
                level text NOT NULL CHECK (level IN ('country', 'state', 'city')),
                name text NOT NULL,
                parent_id text REFERENCES map_admin_areas,
                geom geometry(MultiPolygon, 4326) NOT NULL
            );
            CREATE INDEX ON map_admin_areas USING GIST (geom);
            CREATE TABLE map_street_ways (
                id text PRIMARY KEY,
                name text NOT NULL,
                geom geometry(LineString, 4326) NOT NULL
            );
            CREATE INDEX ON map_street_ways USING GIST ((geom::geography));
            INSERT INTO map_admin_areas
            SELECT id, level, name, parent_id, ST_Multi(ST_MakeEnvelope(xmin, ymin, xmax, ymax, 4326))
            FROM (VALUES
                ('XT',      'country', 'Testland', NULL,    -0.02, -0.02, 0.04, 0.04),
                ('XT-01',   'state',   'Central',  'XT',    -0.01, -0.01, 0.03, 0.03),
                ('XT-01-A', 'city',    'Alpha',    'XT-01',  0.00,  0.00, 0.01, 0.02),
                ('XT-01-B', 'city',    'Beta',     'XT-01',  0.01,  0.00, 0.02, 0.02),
                ('XT-01-C', 'city',    'Gamma',    'XT-01',  0.00,  0.02, 0.01, 0.03),
                ('XT-01-D', 'city',    'Empty',    'XT-01', -0.01,  0.00, 0.00, 0.02)
            ) AS bounds(id, level, name, parent_id, xmin, ymin, xmax, ymax);
            INSERT INTO map_street_ways VALUES
                ('1', 'Parallel Road', ST_GeomFromText('LINESTRING (0.0065 0.00516, 0.0075 0.00516)', 4326)),
                ('2', 'Shared Road',   ST_GeomFromText('LINESTRING (0.0045 0.005, 0.0055 0.005)', 4326)),
                ('3', 'Shared Road',   ST_GeomFromText('LINESTRING (0.0065 0.005, 0.0075 0.005)', 4326)),
                ('4', 'Shared Road',   ST_GeomFromText('LINESTRING (0.0145 0.005, 0.0155 0.005)', 4326)),
                ('5', '  ',           ST_GeomFromText('LINESTRING (0.0045 0.025, 0.0055 0.025)', 4326));

            CREATE TABLE public_map_samples (LIKE public.public_map_samples INCLUDING ALL);
            CREATE TABLE public_map_features (LIKE public.public_map_features INCLUDING ALL);
            CREATE TRIGGER match_inserted_observations
            AFTER INSERT ON road_observations
            REFERENCING NEW TABLE AS inserted_observations
            FOR EACH STATEMENT EXECUTE FUNCTION bumpmap_match_inserted_observations();
            CREATE TRIGGER refresh_public_map_after_insert
            AFTER INSERT ON public_map_samples
            REFERENCING NEW TABLE AS changed_samples
            FOR EACH STATEMENT EXECUTE FUNCTION bumpmap_refresh_public_map_after_samples();
        """.trimIndent()
    }
}
