package com.rconegliam.bumpmap.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import java.util.UUID
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

internal class PublicReads(queryConcurrency: Int = 2, maxQueued: Int = 256) {
    init {
        require(queryConcurrency > 0 && maxQueued >= queryConcurrency)
    }

    private val requests = Semaphore(maxQueued)
    private val queries = Semaphore(queryConcurrency)

    suspend fun <T : Any> run(call: ApplicationCall, query: () -> T): T? {
        if (requests.tryAcquire()) {
            var acquired = false
            try {
                // Leave database connections free for ingestion and allow short read bursts to queue.
                val ready = withTimeoutOrNull(2_000) {
                    queries.acquire()
                    acquired = true
                    true
                }
                if (ready == true) return withContext(Dispatchers.IO) { query() }
            } finally {
                if (acquired) queries.release()
                requests.release()
            }
        }
        call.response.header(HttpHeaders.RetryAfter, "2")
        call.respond(HttpStatusCode.TooManyRequests, ApiError("map_busy"))
        return null
    }

    suspend inline fun <reified T : Any> respond(call: ApplicationCall, noinline query: () -> T) {
        run(call, query)?.let { call.respond(it) }
    }
}

internal fun Route.publicMapRoutes(store: ObservationStore, reads: PublicReads) {
    route("/v1/public/map/observations") {
        install(Compression) { gzip() }
        get {
            call.response.header("X-Content-Type-Options", "nosniff")
            val box = BoundingBox.parse(call.request.queryParameters["bbox"])
            val rawCursor = call.request.queryParameters["after"]
            val after = rawCursor?.let(::parseId)
            if (box == null || (rawCursor != null && after == null)) {
                call.respond(HttpStatusCode.BadRequest, ApiError("invalid_bbox_or_cursor"))
                return@get
            }
            val page = reads.run(call) { store.publicMap(box, after) } ?: return@get
            val cacheControl = if (after == null && page.nextCursor == null) "public, max-age=20" else "no-store"
            call.response.header(HttpHeaders.CacheControl, cacheControl)
            call.response.header(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
            call.respondText(Json.encodeToString(page), ContentType("application", "geo+json"))
        }
    }
}

internal fun DataSource.readPublicMap(box: BoundingBox, after: UUID?): MapObservationPage =
    connection.use { connection ->
        connection.prepareStatement(publicMapSql).use { statement ->
            statement.queryTimeout = 10
            statement.setDouble(1, box.west)
            statement.setDouble(2, box.south)
            statement.setDouble(3, box.east)
            statement.setDouble(4, box.north)
            // Use the same detail level for all clients, including existing APKs.
            statement.setBoolean(5, maxOf(box.east - box.west, box.north - box.south) > 0.045)
            statement.setObject(6, after)
            statement.setObject(7, after)
            statement.setInt(8, PAGE_SIZE + 1)
            val features = statement.executeQuery().use { rows ->
                buildList {
                    while (rows.next()) {
                        val kind = rows.getString("kind")
                        val penalty = rows.getLong("penalty")
                        val speed = rows.getDouble("speed")
                        val properties = if (kind == "segment") {
                            MapProperties(
                                kind = kind,
                                speedKmh = speed,
                                potholes = rows.getInt("potholes"),
                                speedBumps = rows.getInt("speed_bumps"),
                                mapQuality = mapQuality(penalty),
                                penaltyPoints = penalty,
                                passages = rows.getInt("passages"),
                            )
                        } else MapProperties(kind, speed, eventType = rows.getString("event_type"))
                        add(MapObservation(
                            "Feature",
                            rows.getString("id"),
                            Json.decodeFromString<Geometry>(rows.getString("geometry")),
                            properties,
                        ))
                    }
                }
            }
            val page = features.take(PAGE_SIZE)
            MapObservationPage("FeatureCollection", page, page.lastOrNull()?.id?.takeIf { features.size > PAGE_SIZE })
        }
    }

private val publicMapSql = """
    SELECT id, CASE WHEN event_type IS NULL THEN 'segment' ELSE 'event' END AS kind,
           event_type, ST_AsGeoJSON(geom, 6) AS geometry, speed, potholes, speed_bumps, penalty, passages
    FROM public_map_features
    WHERE ST_Intersects(geom, ST_MakeEnvelope(?, ?, ?, ?, 4326)) AND overview = ?
      AND (?::uuid IS NULL OR id > ?::uuid)
    ORDER BY id LIMIT ?
""".trimIndent()
