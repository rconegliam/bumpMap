package com.rconegliam.bumpmap.api

import io.ktor.http.Parameters
import java.sql.ResultSet
import javax.sql.DataSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Every place in [items] has at least the requested measurements; [smallSamples] places were left out. */
@Serializable
internal data class MapQualityPage(
    val items: List<MapQualityItem>,
    val total: Long,
    @SerialName("small_samples") val smallSamples: Long,
    /** All measurements in the filtered area and period, including those outside any listed place. */
    val overall: MapQualitySummary? = null,
)

@Serializable
internal data class MapQualityItem(
    val id: String,
    val name: String,
    val city: String? = null,
    val state: String? = null,
    val country: String? = null,
    @SerialName("parent_id") val parentId: String? = null,
    val bounds: List<Double>? = null,
    val summary: MapQualitySummary,
)

@Serializable
internal data class MapQualitySummary(
    @SerialName("segment_count") val segmentCount: Long,
    @SerialName("observed_km") val observedKm: Double,
    @SerialName("average_penalty_points") val averagePenaltyPoints: Double,
    val potholes: Long,
    @SerialName("potholes_per_km") val potholesPerKm: Double? = null,
    @SerialName("speed_bumps") val speedBumps: Long,
    @SerialName("speed_bumps_per_km") val speedBumpsPerKm: Double? = null,
    val quality: MapQualityCounts,
)

@Serializable
internal data class MapQualityCounts(val good: Long, val fair: Long, val poor: Long, val bad: Long)

/** Highest places first by one of these measures. The names are also column names in the query. */
internal enum class MapQualityRank(val parameter: String) {
    POOR_SHARE("poor_share"),
    PENALTY("average_penalty_points"),
    POTHOLES("potholes_per_km"),
    BUMPS("speed_bumps_per_km"),
}

internal data class MapQualityQuery(
    val level: MapStatisticsLevel,
    val rank: MapQualityRank,
    val limit: Int,
    val minSegments: Int,
    val days: Int?,
    val filters: Map<MapStatisticsLevel, String>,
) {
    companion object {
        fun parse(parameters: Parameters): MapQualityQuery? {
            val level = MapStatisticsLevel.entries.find { it.parameter == parameters["level"] } ?: return null
            val rank = MapQualityRank.entries.find {
                it.parameter == (parameters["rank_by"] ?: MapQualityRank.POOR_SHARE.parameter)
            } ?: return null
            val limit = (parameters["limit"] ?: "20").toIntOrNull() ?: return null
            val minSegments = (parameters["min_segments"] ?: "1").toIntOrNull() ?: return null
            val days = parameters["days"]?.let { it.toIntOrNull() ?: return null }
            if (limit !in 1..100 || minSegments < 1 || (days != null && days !in 1..3650)) return null
            val filters = level.parseFilters(parameters) ?: return null
            return MapQualityQuery(level, rank, limit, minSegments, days, filters)
        }
    }
}

internal fun DataSource.readMapQuality(query: MapQualityQuery): MapQualityPage? = connection.use { connection ->
    if (!connection.validStatisticsFilters(query.filters)) return@use null
    connection.prepareStatement(qualitySql(query)).use { statement ->
        // Stay below the connection's 10 s read timeout.
        statement.queryTimeout = 8
        var position = 1
        query.deepestFilter?.let { statement.setString(position++, it.value) }
        query.days?.let { statement.setInt(position++, it) }
        repeat(3) { statement.setInt(position++, query.minSegments) }
        statement.setInt(position, query.limit)
        statement.executeQuery().use { rows ->
            check(rows.next()) // The first row sums up the whole area, even without measurements.
            val overall = if (rows.getLong("segment_count") > 0) rows.qualitySummary() else null
            val total = rows.getLong("total")
            val smallSamples = rows.getLong("small_samples")
            val items = buildList {
                while (rows.next()) {
                    val place = rows.placeNames(query.level)
                    add(MapQualityItem(
                        id = place.id,
                        name = place.name,
                        city = place.city,
                        state = place.state,
                        country = place.country,
                        parentId = rows.getString("parent_id"),
                        bounds = rows.placeBounds(),
                        summary = rows.qualitySummary(),
                    ))
                }
            }
            MapQualityPage(items, total, smallSamples, overall)
        }
    }
}

/** Valid filters are one chain of areas, so the smallest one implies the others. */
private val MapQualityQuery.deepestFilter get() = filters.entries.minByOrNull { it.key.ordinal }

private fun ResultSet.qualitySummary() = MapQualitySummary(
    segmentCount = getLong("segment_count"),
    observedKm = getDouble("observed_km"),
    averagePenaltyPoints = getDouble("average_penalty_points"),
    potholes = getLong("potholes"),
    potholesPerKm = getDouble("potholes_per_km").takeUnless { wasNull() },
    speedBumps = getLong("speed_bumps"),
    speedBumpsPerKm = getDouble("speed_bumps_per_km").takeUnless { wasNull() },
    quality = MapQualityCounts(getLong("good"), getLong("fair"), getLong("poor"), getLong("bad")),
)

// The quality limits match mapQuality() in MapRoutes.kt.
private fun qualitySql(query: MapQualityQuery): String {
    val streets = query.level == MapStatisticsLevel.STREET
    val areaLevel = if (streets) MapStatisticsLevel.CITY else query.level
    val streetName = if (streets) "btrim(street.name)" else "NULL::text"
    val streetGeometry = if (streets) "street.geom" else "NULL::geometry"
    val streetJoin = if (streets) "LEFT JOIN map_street_ways street ON street.id = place.street_id" else ""
    val hasPlace = if (streets) "street_name IS NOT NULL" else "area_id IS NOT NULL"
    val extent = if (streets) "page.extent" else "area.geom"
    val area = query.deepestFilter?.let { "AND place.${it.key.parameter}_id = ?" }.orEmpty()
    val period = query.days?.let { "AND observation.received_at >= now() - make_interval(days => ?)" }.orEmpty()
    val order = "${query.rank.parameter} DESC NULLS LAST, average_penalty_points DESC, segment_count DESC, " +
        "area_id COLLATE \"C\", street_name COLLATE \"C\""
    return """
        WITH measured AS (
            SELECT place.${areaLevel.parameter}_id AS area_id, $streetName AS street_name,
                   $streetGeometry AS street_geom,
                   ST_Length(observation.geometry::geography) / 1000 AS km,
                   (props.value->>'potholes')::integer AS potholes,
                   (props.value->>'speed_bumps')::integer AS speed_bumps,
                   bumpmap_map_penalty(COALESCE(bumpmap_pavement_score((props.value->>'roughness')::double precision),
                                                (props.value->>'score')::integer),
                                       (props.value->>'potholes')::integer) AS penalty
            FROM observation_places place
            JOIN road_observations observation ON observation.id = place.observation_id
            $streetJoin
            CROSS JOIN LATERAL (SELECT observation.feature->'properties' AS value) props
            WHERE $COUNTED_SEGMENT_SQL
              $area
              $period
        ), grouped AS MATERIALIZED (
            SELECT GROUPING(area_id) = 1 AS overall, area_id, street_name, ST_Extent(street_geom) AS extent,
                   COUNT(*) AS segment_count, SUM(km) AS observed_km, AVG(penalty) AS average_penalty_points,
                   SUM(potholes) AS potholes, SUM(potholes) / NULLIF(SUM(km), 0) AS potholes_per_km,
                   SUM(speed_bumps) AS speed_bumps, SUM(speed_bumps) / NULLIF(SUM(km), 0) AS speed_bumps_per_km,
                   COUNT(*) FILTER (WHERE penalty < 8) AS good,
                   COUNT(*) FILTER (WHERE penalty >= 8 AND penalty < 20) AS fair,
                   COUNT(*) FILTER (WHERE penalty >= 20 AND penalty < 40) AS poor,
                   COUNT(*) FILTER (WHERE penalty >= 40) AS bad,
                   COUNT(*) FILTER (WHERE penalty >= 20)::double precision / NULLIF(COUNT(*), 0) AS poor_share
            FROM measured
            GROUP BY GROUPING SETS ((area_id, street_name), ())
        ), places AS (
            SELECT * FROM grouped WHERE NOT overall AND $hasPlace
        )
        SELECT counts.*, page.*, area.name AS area_name, area.parent_id, parent.name AS parent_name,
               grandparent.name AS grandparent_name,
               ST_XMin($extent) AS west, ST_YMin($extent) AS south, ST_XMax($extent) AS east, ST_YMax($extent) AS north
        FROM (
            SELECT COUNT(*) FILTER (WHERE segment_count >= ?) AS total,
                   COUNT(*) FILTER (WHERE segment_count < ?) AS small_samples
            FROM places
        ) counts
        CROSS JOIN (
            (SELECT * FROM grouped WHERE overall)
            UNION ALL
            (SELECT * FROM places WHERE segment_count >= ? ORDER BY $order LIMIT ?)
        ) page
        LEFT JOIN map_admin_areas area ON area.id = page.area_id
        LEFT JOIN map_admin_areas parent ON parent.id = area.parent_id
        LEFT JOIN map_admin_areas grandparent ON grandparent.id = parent.parent_id
        ORDER BY overall DESC, $order
    """.trimIndent()
}
