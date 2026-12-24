package com.rconegliam.bumpmap.api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.auth.authenticate
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val MapStatisticsHeaders = createRouteScopedPlugin("MapStatisticsHeaders") {
    onCall { call ->
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.response.header("X-Content-Type-Options", "nosniff")
    }
}

internal fun Route.mapStatisticsRoutes(store: ObservationStore, publicReads: PublicReads? = null) {
    route(if (publicReads == null) "/v1/map/statistics" else "/v1/public/map/statistics") {
        install(MapStatisticsHeaders)
        val endpoints: Route.() -> Unit = {
            get {
                val query = MapStatisticsQuery.parse(call.request.queryParameters)
                if (query == null) {
                    call.respond(HttpStatusCode.BadRequest, ApiError("invalid_statistics_query"))
                    return@get
                }
                val result = if (publicReads != null) {
                    publicReads.run(call) { StatisticsResult(store.mapStatistics(query)) } ?: return@get
                } else withContext(Dispatchers.IO) { StatisticsResult(store.mapStatistics(query)) }
                val page = result.page
                if (page == null) call.respond(HttpStatusCode.BadRequest, ApiError("invalid_statistics_query"))
                else call.respond(page)
            }
            get("/quality") {
                val query = MapQualityQuery.parse(call.request.queryParameters)
                if (query == null) {
                    call.respond(HttpStatusCode.BadRequest, ApiError("invalid_statistics_query"))
                    return@get
                }
                val result = if (publicReads != null) {
                    publicReads.run(call) { QualityResult(store.mapQuality(query)) } ?: return@get
                } else withContext(Dispatchers.IO) { QualityResult(store.mapQuality(query)) }
                val page = result.page
                if (page == null) call.respond(HttpStatusCode.BadRequest, ApiError("invalid_statistics_query"))
                else call.respond(page)
            }
            get("/areas") {
                val parent = call.request.queryParameters["parent"]
                if (parent != null && !adminAreaId.matches(parent)) {
                    call.respond(HttpStatusCode.BadRequest, ApiError("invalid_statistics_query"))
                    return@get
                }
                if (publicReads != null) publicReads.respond(call) { store.statisticsAreas(parent) }
                else call.respond(withContext(Dispatchers.IO) { store.statisticsAreas(parent) })
            }
        }
        if (publicReads == null) authenticate("map-read", build = endpoints) else endpoints()
    }
}

internal enum class MapStatisticsLevel(val parameter: String) {
    STREET("street"), CITY("city"), STATE("state"), COUNTRY("country");

    val ancestors: List<MapStatisticsLevel> get() = entries.drop(ordinal + 1)

    /** The area filters in [parameters], or null when one is repeated, malformed or not above this level. */
    fun parseFilters(parameters: Parameters): Map<MapStatisticsLevel, String>? = buildMap {
        for (area in STREET.ancestors) {
            val values = parameters.getAll(area.parameter) ?: continue
            val id = values.singleOrNull() ?: return null
            if (area !in ancestors || !adminAreaId.matches(id)) return null
            put(area, id)
        }
    }
}

private data class StatisticsResult(val page: MapStatisticsPage?)
private data class QualityResult(val page: MapQualityPage?)
private val adminAreaId = Regex("[A-Za-z0-9-]{1,40}")

internal enum class MapStatisticsSort(val parameter: String, val order: String) {
    BEST("best", "average_penalty_points ASC"),
    WORST("worst", "average_penalty_points DESC"),
    COVERAGE("coverage", "segment_count DESC"),
}

internal enum class MapStatisticsColumn(val parameter: String, val expression: String = parameter) {
    RANK("rank", "ranking_position"),
    PLACE("place", "place_name"),
    SEGMENTS("segment_count"),
    DISTANCE("observed_km"),
    SPEED("average_speed_kmh"),
    POTHOLES("potholes"),
    BUMPS("speed_bumps"),
    PENALTY("average_penalty_points"),
}

internal enum class MapStatisticsDirection { ASC, DESC }

internal data class MapStatisticsQuery(
    val level: MapStatisticsLevel,
    val sort: MapStatisticsSort,
    val limit: Int,
    val offset: Int,
    val filters: Map<MapStatisticsLevel, String>,
    val column: MapStatisticsColumn?,
    val direction: MapStatisticsDirection?,
) {
    companion object {
        fun parse(parameters: Parameters): MapStatisticsQuery? {
            val level = MapStatisticsLevel.entries.find { it.parameter == parameters["level"] } ?: return null
            val sort = MapStatisticsSort.entries.find {
                it.parameter == (parameters["sort"] ?: "best")
            } ?: return null
            val column = parameters.getAll("sort_by")?.let { values ->
                MapStatisticsColumn.entries.find { it.parameter == values.singleOrNull() } ?: return null
            }
            val direction = parameters.getAll("direction")?.let { values ->
                MapStatisticsDirection.entries.find { it.name.lowercase() == values.singleOrNull() } ?: return null
            }
            if ((column == null) != (direction == null)) return null
            val limit = (parameters["limit"] ?: "50").toIntOrNull() ?: return null
            val offset = (parameters["offset"] ?: "0").toIntOrNull() ?: return null
            if (limit !in 1..100 || offset < 0) return null
            val filters = level.parseFilters(parameters) ?: return null
            return MapStatisticsQuery(level, sort, limit, offset, filters, column, direction)
        }
    }
}
