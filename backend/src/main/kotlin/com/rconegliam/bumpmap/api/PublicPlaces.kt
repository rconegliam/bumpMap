package com.rconegliam.bumpmap.api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource
import kotlin.concurrent.thread
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

private const val PLACE_REFRESH_MILLIS = 10 * 60 * 1000L
private val placeLevels = setOf("country", "state", "city")
private val stateId = Regex("[A-Z]{2}-([A-Z0-9]{2})")
private val placeId = Regex("[A-Za-z0-9-]{1,40}")
private val nonAlphanumeric = Regex("[^a-z0-9]+")
private val marks = Regex("\\p{M}+")

@Serializable
internal data class Place(
    val id: String,
    val name: String,
    val level: String,
    @SerialName("parent_id") val parentId: String? = null,
    /** Federative unit code (e.g. `SP`) for states and their cities. */
    val state: String? = null,
    /** `[west, south, east, north]` in degrees. */
    val bbox: List<Double>,
    /** Whether at least one measured road intersects the area. */
    val measured: Boolean,
) {
    @Transient val key: String = normalizePlace(name)
    @Transient val words: List<String> = key.split(' ')
}

@Serializable
internal data class PlacePage(val items: List<Place>)

internal fun normalizePlace(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFD).replace(marks, "").lowercase(Locale.ROOT)
        .replace(nonAlphanumeric, " ").trim()

/** In-memory index of every administrative area; IBGE's ~5,600 municipalities fit comfortably in memory. */
internal class PlaceIndex(
    private val load: () -> List<Place>,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Snapshot(val places: List<Place>, val byId: Map<String, Place>, val states: Map<String, String>, val loadedAt: Long)

    @Volatile private var snapshot: Snapshot? = null
    private val refreshing = AtomicBoolean(false)
    private val lock = Any()

    private fun current(): Snapshot {
        snapshot?.let { existing ->
            if (clock() - existing.loadedAt >= PLACE_REFRESH_MILLIS && refreshing.compareAndSet(false, true)) {
                // Serve the previous snapshot while a single background refresh runs.
                thread(name = "bumpmap-place-refresh", isDaemon = true) {
                    try {
                        reload()
                    } catch (_: Exception) {
                    } finally {
                        refreshing.set(false)
                    }
                }
            }
            return existing
        }
        return synchronized(lock) { snapshot ?: reload() }
    }

    private fun reload(): Snapshot {
        val places = load()
        val states = places.filter { it.level == "state" && it.state != null }.associate { it.state!!.lowercase() to it.id }
        return Snapshot(places, places.associateBy(Place::id), states, clock()).also { snapshot = it }
    }

    fun place(id: String): Place? = current().byId[id]

    fun measuredCities(): List<Place> = current().places.filter { it.level == "city" && it.measured }

    fun search(query: String, level: String?, limit: Int, locale: Locale = Locale.forLanguageTag("pt-BR")): List<Place> {
        val index = current()
        val collator = Collator.getInstance(locale)
        val candidates = index.places.filter { level == null || it.level == level }
        var key = normalizePlace(query)
        if (key.isEmpty()) {
            return candidates.filter { it.measured && it.level != "country" }
                .sortedWith(compareBy<Place, String>(collator) { it.name }.thenBy { it.id }).take(limit)
        }
        val cityState = if (level == "city") index.states[key] else null
        if (cityState != null) {
            return candidates.filter { it.parentId == cityState }
                .sortedWith(compareBy<Place> { !it.measured }.thenBy(collator) { it.name }.thenBy { it.id })
                .take(limit)
        }
        // "Campinas SP" or "Campinas, sp" restricts the result to one federative unit.
        var stateFilter: String? = null
        val tokens = key.split(' ')
        if (tokens.size > 1 && index.states.containsKey(tokens.last())) {
            stateFilter = index.states.getValue(tokens.last())
            key = tokens.dropLast(1).joinToString(" ")
        }
        val queryWords = key.split(' ')
        fun rank(place: Place): Int? {
            if (stateFilter != null && place.parentId != stateFilter && place.id != stateFilter) return null
            return when {
                place.key == key -> 0
                place.state?.lowercase() == key && place.level == "state" -> 0
                place.key.startsWith(key) -> 1
                queryWords.all { word -> place.words.any { it.startsWith(word) } } -> 2
                place.key.contains(key) -> 3
                else -> null
            }
        }
        return candidates.mapNotNull { place -> rank(place)?.let { place to it } }
            .sortedWith(
                compareBy<Pair<Place, Int>> { it.second }
                    .thenBy { if (it.first.measured) 0 else 1 }
                    .thenBy { placeLevels.indexOf(it.first.level) }
                    .thenBy { it.first.name.length }
                    .thenBy(collator) { it.first.name }
                    .thenBy { it.first.id },
            )
            .take(limit).map { it.first }
    }
}

internal fun Route.publicPlaceRoutes(index: PlaceIndex, reads: PublicReads) {
    route("/v1/public/map/places") {
        install(Compression) { gzip() }
        get {
            call.response.header("X-Content-Type-Options", "nosniff")
            val parameters = call.request.queryParameters
            val query = parameters["q"].orEmpty()
            val level = parameters["level"]
            val limit = parameters["limit"]?.toIntOrNull() ?: 8
            if (query.length > 80 || (level != null && level !in placeLevels) || limit !in 1..50 ||
                parameters.getAll("q").orEmpty().size > 1
            ) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.BadRequest, ApiError("invalid_place_query"))
                return@get
            }
            val locale = if (parameters["lang"] == "en") Locale.ENGLISH else Locale.forLanguageTag("pt-BR")
            val page = reads.run(call) { PlacePage(index.search(query, level, limit, locale)) } ?: return@get
            call.response.header(HttpHeaders.CacheControl, "public, max-age=300")
            call.respond(page)
        }
        get("/{id}") {
            call.response.header("X-Content-Type-Options", "nosniff")
            val id = call.parameters["id"].orEmpty()
            if (!placeId.matches(id)) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.BadRequest, ApiError("invalid_place"))
                return@get
            }
            val result = reads.run(call) { PlaceResult(index.place(id)) } ?: return@get
            if (result.place == null) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.NotFound, ApiError("unknown_place"))
            } else {
                call.response.header(HttpHeaders.CacheControl, "public, max-age=300")
                call.respond(result.place)
            }
        }
    }
}

private class PlaceResult(val place: Place?)

internal fun DataSource.readPlaces(): List<Place> = connection.use { connection ->
    connection.createStatement().use { statement ->
        statement.queryTimeout = 60
        statement.executeQuery(placesSql).use { rows ->
            buildList {
                while (rows.next()) {
                    val id = rows.getString("id")
                    val level = rows.getString("level")
                    val parent = rows.getString("parent_id")
                    val state = when (level) {
                        "state" -> stateId.matchEntire(id)?.groupValues?.get(1)
                        "city" -> parent?.let { stateId.matchEntire(it)?.groupValues?.get(1) }
                        else -> null
                    }
                    add(Place(
                        id, rows.getString("name"), level, parent, state,
                        listOf("west", "south", "east", "north").map { rows.getDouble(it) },
                        rows.getBoolean("measured"),
                    ))
                }
            }
        }
    }
}

private val placesSql = """
    SELECT area.id, area.name, area.level, area.parent_id,
           ST_XMin(area.geom) AS west, ST_YMin(area.geom) AS south,
           ST_XMax(area.geom) AS east, ST_YMax(area.geom) AS north,
           EXISTS (
               SELECT 1 FROM road_observations observation
               WHERE observation.geometry && area.geom
                 AND observation.feature->'properties'->>'recording_id' IS NOT NULL
                 AND bumpmap_allows_public_observation(observation.feature->'properties')
                 AND ST_Covers(area.geom, $MUNICIPAL_OBSERVATION_POINT)
           ) AS measured
    FROM map_admin_areas area
    ORDER BY area.id COLLATE "C"
""".trimIndent()
