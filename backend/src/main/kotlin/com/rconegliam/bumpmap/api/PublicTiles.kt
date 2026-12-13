package com.rconegliam.bumpmap.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.request.header
import io.ktor.server.request.host
import io.ktor.server.request.port
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import java.security.MessageDigest
import java.sql.Connection
import javax.sql.DataSource
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

internal const val TILE_MAX_ZOOM = 16
internal const val COVERAGE_MAX_ZOOM = 9
internal const val DETAIL_MIN_ZOOM = 14
internal const val EVENTS_MIN_ZOOM = 11
private const val COVERAGE_CELLS = 16
private const val MVT_EXTENT = 4096
private const val MVT_LAYER_LIMIT = 20_000
internal const val GEOJSON_LAYER_LIMIT = 5_000
private const val MERCATOR_ORIGIN = 20037508.342789244
private val BRAZIL_BOUNDS = listOf(-74.0, -34.0, -28.6, 5.4)
private val tileFile = Regex("(0|[1-9][0-9]{0,5})\\.(mvt|geojson)")
private val tileNumber = Regex("0|[1-9][0-9]{0,5}")
private val forwardedHost = Regex("[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?")

internal enum class TileFormat(val extension: String, val contentType: ContentType) {
    MVT("mvt", ContentType("application", "vnd.mapbox-vector-tile")),
    GEOJSON("geojson", ContentType("application", "geo+json")),
}

internal enum class TileDetail { COVERAGE, OVERVIEW, DETAIL }

internal data class TileKey(val z: Int, val x: Int, val y: Int, val format: TileFormat) {
    val detail: TileDetail get() = when {
        z <= COVERAGE_MAX_ZOOM -> TileDetail.COVERAGE
        z < DETAIL_MIN_ZOOM -> TileDetail.OVERVIEW
        else -> TileDetail.DETAIL
    }
    val events: Boolean get() = z >= EVENTS_MIN_ZOOM
    val maxAgeSeconds: Int get() = if (detail == TileDetail.COVERAGE) 300 else 60

    private val count get() = 1 shl z
    val west get() = x.toDouble() / count * 360 - 180
    val east get() = (x + 1).toDouble() / count * 360 - 180
    val north get() = latitude(y)
    val south get() = latitude(y + 1)
    val mercatorSize get() = 2 * MERCATOR_ORIGIN / count
    val mercatorWest get() = -MERCATOR_ORIGIN + x * mercatorSize
    val mercatorSouth get() = MERCATOR_ORIGIN - (y + 1) * mercatorSize

    private fun latitude(row: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2.0 * row / count))))

    companion object {
        /** Accepts only canonical XYZ keys so that each tile has exactly one cacheable URL. */
        fun parse(z: String?, x: String?, file: String?): TileKey? {
            if (z == null || x == null || file == null) return null
            if (!tileNumber.matches(z) || !tileNumber.matches(x)) return null
            val match = tileFile.matchEntire(file) ?: return null
            val zoom = z.toInt()
            if (zoom !in 0..TILE_MAX_ZOOM) return null
            val column = x.toInt()
            val row = match.groupValues[1].toInt()
            val count = 1 shl zoom
            if (column >= count || row >= count) return null
            val format = TileFormat.entries.single { it.extension == match.groupValues[2] }
            return TileKey(zoom, column, row, format)
        }
    }
}

internal class Tile(val bytes: ByteArray) {
    val etag: String = MessageDigest.getInstance("SHA-256").digest(bytes).take(16)
        .joinToString("", prefix = "W/\"", postfix = "\"") { "%02x".format(it) }
}

/** In-process LRU with a shared memory budget for both response formats. */
internal class TileCache(
    private val maxEntries: Int = 2048,
    private val maxBytes: Long = 32L * 1024 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val tile: Tile, val expiresAt: Long)

    private val entries = LinkedHashMap<TileKey, Entry>(64, 0.75f, true)
    private var bytes = 0L

    fun get(key: TileKey): Tile? = synchronized(entries) {
        val entry = entries[key] ?: return null
        if (entry.expiresAt <= clock()) {
            entries.remove(key)
            bytes -= entry.tile.bytes.size
            null
        } else entry.tile
    }

    fun put(key: TileKey, tile: Tile): Unit = synchronized(entries) {
        entries.remove(key)?.let { bytes -= it.tile.bytes.size }
        if (tile.bytes.size > maxBytes) return
        entries[key] = Entry(tile, clock() + key.maxAgeSeconds * 1000L)
        bytes += tile.bytes.size
        val oldest = entries.values.iterator()
        while (entries.size > maxEntries || bytes > maxBytes) {
            bytes -= oldest.next().tile.bytes.size
            oldest.remove()
        }
    }
}

internal fun Route.publicTileRoutes(store: ObservationStore, reads: PublicReads, cache: TileCache = TileCache()) {
    get("/v1/public/map/tiles.json") {
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header(HttpHeaders.CacheControl, "public, max-age=3600")
        val forwardedProto = call.request.header("X-Forwarded-Proto")?.substringBefore(',')?.trim()
        val scheme = forwardedProto?.takeIf { it == "https" || it == "http" } ?: call.request.local.scheme
        val host = call.request.header(HttpHeaders.Host)?.takeIf(forwardedHost::matches)
            ?: "${call.request.host()}:${call.request.port()}"
        call.respondText(tileJson("$scheme://$host").toString(), ContentType.Application.Json)
    }
    route("/v1/public/map/tiles") {
        install(Compression) { gzip() }
        get("/{z}/{x}/{file}") {
            call.response.header("X-Content-Type-Options", "nosniff")
            val key = TileKey.parse(call.parameters["z"], call.parameters["x"], call.parameters["file"])
            if (key == null) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.NotFound, ApiError("invalid_tile"))
                return@get
            }
            val tile = cache.get(key) ?: reads.run(call) {
                cache.get(key) ?: Tile(store.publicTile(key)).also { cache.put(key, it) }
            } ?: return@get
            call.response.header(HttpHeaders.CacheControl, "public, max-age=${key.maxAgeSeconds}, stale-while-revalidate=600")
            call.response.header(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
            call.response.header(HttpHeaders.ETag, tile.etag)
            call.response.header("Access-Control-Allow-Origin", "*")
            val ifNoneMatch = call.request.header(HttpHeaders.IfNoneMatch)
            if (ifNoneMatch != null && ifNoneMatch.split(',').any { it.trim() == tile.etag || it.trim() == "*" }) {
                call.respond(HttpStatusCode.NotModified)
            } else {
                call.respondBytes(tile.bytes, key.format.contentType)
            }
        }
    }
}

private fun tileJson(origin: String): JsonObject = buildJsonObject {
    put("tilejson", "3.0.0")
    put("name", "BumpMap")
    put("attribution", "© OpenStreetMap contributors · IBGE")
    putJsonArray("tiles") { add(JsonPrimitive("$origin/v1/public/map/tiles/{z}/{x}/{y}.mvt")) }
    putJsonArray("geojson_tiles") { add(JsonPrimitive("$origin/v1/public/map/tiles/{z}/{x}/{y}.geojson")) }
    put("minzoom", 0)
    put("maxzoom", TILE_MAX_ZOOM)
    put("bounds", JsonArray(BRAZIL_BOUNDS.map(::JsonPrimitive)))
    put("center", buildJsonArray { add(JsonPrimitive(-51.9)); add(JsonPrimitive(-14.2)); add(JsonPrimitive(3)) })
    putJsonArray("vector_layers") {
        fun layer(id: String, min: Int, max: Int, fields: Map<String, String>) = add(buildJsonObject {
            put("id", id)
            put("minzoom", min)
            put("maxzoom", max)
            putJsonObject("fields") { fields.forEach { (name, type) -> put(name, type) } }
        })
        layer("coverage", 0, COVERAGE_MAX_ZOOM, mapOf(
            "kind" to "String", "roads" to "Number", "matched_road_km" to "Number",
            "penalty_points" to "Number", "map_quality" to "String", "potholes" to "Number", "speed_bumps" to "Number",
        ))
        layer("roads", COVERAGE_MAX_ZOOM + 1, TILE_MAX_ZOOM, mapOf(
            "id" to "String", "kind" to "String", "speed_kmh" to "Number", "potholes" to "Number",
            "speed_bumps" to "Number", "map_quality" to "String", "penalty_points" to "Number", "passages" to "Number",
        ))
        layer("events", EVENTS_MIN_ZOOM, TILE_MAX_ZOOM, mapOf(
            "id" to "String", "kind" to "String", "type" to "String", "speed_kmh" to "Number",
        ))
    }
}

private const val QUALITY_SQL = """CASE WHEN penalty < 8 THEN 'good' WHEN penalty < 20 THEN 'fair'
    WHEN penalty < 40 THEN 'poor' ELSE 'bad' END"""

private const val TILE_PARAMS_SQL = """
    WITH params AS MATERIALIZED (
        SELECT ST_MakeEnvelope(?, ?, ?, ?, 4326) AS box, ST_TileEnvelope(?, ?, ?) AS env,
               ?::double precision AS xmin, ?::double precision AS ymin, ?::double precision AS size
    )
"""

/** Line features for overview and detail tiles. [geometry] receives `f.geom` and the tile parameters. */
private fun lineRowsSql(geometry: String, events: Boolean, limit: Int, exactBounds: Boolean = false) = """
    roads AS (
        SELECT $geometry AS geom, f.id::text AS id, 'segment' AS kind, f.speed AS speed_kmh,
               f.potholes, f.speed_bumps, f.penalty AS penalty_points,
               ${QUALITY_SQL.replace("penalty", "f.penalty")} AS map_quality, f.passages
        FROM public_map_features f CROSS JOIN params
        WHERE f.overview = ? AND f.event_type IS NULL AND f.geom && params.box
        ${if (exactBounds) "AND ST_Intersects(f.geom, params.box)" else ""}
        ORDER BY f.id LIMIT $limit
    ), events AS (
        SELECT $geometry AS geom, f.id::text AS id, 'event' AS kind, f.event_type AS type, f.speed AS speed_kmh
        FROM public_map_features f CROSS JOIN params
        WHERE $events AND f.overview = ? AND f.event_type IS NOT NULL AND f.geom && params.box
        ORDER BY f.id LIMIT $limit
    )
"""

/**
 * Coverage cells aggregate measured roads only. Each road counts once, in the cell holding its midpoint,
 * so a road crossing tiles is not double-counted and unmeasured roads never appear.
 */
private fun coverageRowsSql(limit: Int) = """
    measured AS (
        SELECT ST_X(mid) AS mx, ST_Y(mid) AS my, GREATEST(length_km, 0.001) AS length_km,
               penalty, COALESCE(potholes, 0) AS potholes, COALESCE(speed_bumps, 0) AS speed_bumps
        FROM (
            SELECT ST_Transform(CASE WHEN ST_GeometryType(f.geom) = 'ST_LineString'
                       THEN ST_LineInterpolatePoint(f.geom, 0.5) ELSE ST_PointOnSurface(f.geom) END, 3857) AS mid,
                   ST_Length(f.geom::geography) / 1000 AS length_km, f.penalty, f.potholes, f.speed_bumps
            FROM public_map_features f CROSS JOIN params
            WHERE f.overview = false AND f.event_type IS NULL AND f.geom && params.box
        ) roads
    ), cells AS (
        SELECT floor((mx - params.xmin) / (params.size / $COVERAGE_CELLS))::int AS cx,
               floor((my - params.ymin) / (params.size / $COVERAGE_CELLS))::int AS cy,
               SUM(mx * length_km) / SUM(length_km) AS x, SUM(my * length_km) / SUM(length_km) AS y,
               COUNT(*)::int AS roads, ROUND(SUM(length_km)::numeric, 2)::double precision AS matched_road_km,
               ROUND(SUM(penalty * length_km) / SUM(length_km))::bigint AS penalty,
               SUM(potholes)::int AS potholes, SUM(speed_bumps)::int AS speed_bumps
        FROM measured CROSS JOIN params
        WHERE mx >= params.xmin AND mx < params.xmin + params.size
          AND my >= params.ymin AND my < params.ymin + params.size
        GROUP BY 1, 2
        ORDER BY 1, 2 LIMIT $limit
    ), coverage AS (
        SELECT ST_SetSRID(ST_MakePoint(x, y), 3857) AS point, cx, cy, 'coverage' AS kind, roads, matched_road_km,
               penalty AS penalty_points, $QUALITY_SQL AS map_quality, potholes, speed_bumps
        FROM cells
    )
"""

private fun mvtSql(key: TileKey) = if (key.detail == TileDetail.COVERAGE) """
    $TILE_PARAMS_SQL, ${coverageRowsSql(MVT_LAYER_LIMIT)}
    SELECT COALESCE((SELECT ST_AsMVT(tile, 'coverage', $MVT_EXTENT, 'geom') FROM (
        SELECT ST_AsMVTGeom(point, params.env, $MVT_EXTENT, 0, true) AS geom, kind, roads, matched_road_km,
               penalty_points, map_quality, potholes, speed_bumps
        FROM coverage CROSS JOIN params
    ) tile WHERE geom IS NOT NULL), ''::bytea)
""" else """
    $TILE_PARAMS_SQL, ${lineRowsSql("ST_AsMVTGeom(ST_Transform(f.geom, 3857), params.env, $MVT_EXTENT, 64, true)", key.events, MVT_LAYER_LIMIT)}
    SELECT COALESCE((SELECT ST_AsMVT(roads, 'roads', $MVT_EXTENT, 'geom') FROM roads WHERE geom IS NOT NULL), ''::bytea)
        || COALESCE((SELECT ST_AsMVT(events, 'events', $MVT_EXTENT, 'geom') FROM events WHERE geom IS NOT NULL), ''::bytea)
"""

private fun geoJsonSql(key: TileKey) = if (key.detail == TileDetail.COVERAGE) """
    $TILE_PARAMS_SQL, ${coverageRowsSql(GEOJSON_LAYER_LIMIT + 1)}
    SELECT md5(concat_ws('/', 'bumpmap/coverage', ?, ?, ?, cx, cy))::uuid::text AS id, kind,
           ST_AsGeoJSON(ST_Transform(point, 4326), 6) AS geometry, roads, matched_road_km, penalty_points,
           map_quality, potholes, speed_bumps
    FROM coverage ORDER BY cx, cy
""" else """
    $TILE_PARAMS_SQL, ${lineRowsSql("ST_AsGeoJSON(f.geom, 6)", key.events, GEOJSON_LAYER_LIMIT + 1, exactBounds = true)}
    SELECT id, kind, geom AS geometry, speed_kmh, potholes, speed_bumps, penalty_points, map_quality, passages,
           NULL AS type FROM roads
    UNION ALL
    SELECT id, kind, geom, speed_kmh, NULL, NULL, NULL, NULL, NULL, type FROM events
"""

private fun Connection.tileStatement(sql: String, key: TileKey) = prepareStatement(sql).apply {
    queryTimeout = 10
    var index = 1
    for (value in listOf(key.west, key.south, key.east, key.north)) setDouble(index++, value)
    for (value in listOf(key.z, key.x, key.y)) setInt(index++, value)
    for (value in listOf(key.mercatorWest, key.mercatorSouth, key.mercatorSize)) setDouble(index++, value)
    if (key.detail == TileDetail.COVERAGE) {
        if (key.format == TileFormat.GEOJSON) for (value in listOf(key.z, key.x, key.y)) setInt(index++, value)
    } else {
        setBoolean(index++, key.detail == TileDetail.OVERVIEW)
        setBoolean(index, key.detail == TileDetail.OVERVIEW)
    }
}

internal fun DataSource.readPublicTile(key: TileKey): ByteArray = connection.use { connection ->
    when (key.format) {
        TileFormat.MVT -> connection.tileStatement(mvtSql(key), key).use { statement ->
            statement.executeQuery().use { rows -> if (rows.next()) rows.getBytes(1) ?: ByteArray(0) else ByteArray(0) }
        }
        TileFormat.GEOJSON -> connection.tileStatement(geoJsonSql(key), key).use { statement ->
            statement.executeQuery().use { rows ->
                val counts = mutableMapOf<String, Int>()
                var truncated = false
                val features = buildJsonArray {
                    while (rows.next()) {
                        val kind = rows.getString("kind")
                        val count = counts.merge(kind, 1, Int::plus)!!
                        if (count > GEOJSON_LAYER_LIMIT) {
                            truncated = true
                            continue
                        }
                        add(buildJsonObject {
                            put("type", "Feature")
                            put("id", rows.getString("id"))
                            put("geometry", kotlinx.serialization.json.Json.parseToJsonElement(rows.getString("geometry")))
                            put("properties", buildJsonObject {
                                put("kind", kind)
                                when (kind) {
                                    "coverage" -> {
                                        put("roads", rows.getInt("roads"))
                                        put("matched_road_km", rows.getDouble("matched_road_km"))
                                        put("penalty_points", rows.getLong("penalty_points"))
                                        put("map_quality", rows.getString("map_quality"))
                                        put("potholes", rows.getInt("potholes"))
                                        put("speed_bumps", rows.getInt("speed_bumps"))
                                    }
                                    "segment" -> {
                                        put("speed_kmh", rows.getDouble("speed_kmh"))
                                        put("potholes", rows.getInt("potholes"))
                                        put("speed_bumps", rows.getInt("speed_bumps"))
                                        put("map_quality", rows.getString("map_quality"))
                                        put("penalty_points", rows.getLong("penalty_points"))
                                        put("passages", rows.getInt("passages"))
                                    }
                                    else -> {
                                        put("speed_kmh", rows.getDouble("speed_kmh"))
                                        put("type", rows.getString("type"))
                                    }
                                }
                            })
                        })
                    }
                }
                buildJsonObject {
                    put("type", "FeatureCollection")
                    put("features", features)
                    putJsonObject("tile") {
                        put("z", key.z)
                        put("x", key.x)
                        put("y", key.y)
                        put("detail", key.detail.name.lowercase())
                    }
                    put("truncated", truncated)
                }.toString().encodeToByteArray()
            }
        }
    }
}
