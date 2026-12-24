package com.rconegliam.bumpmap.api

import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import javax.sql.DataSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class MapStatisticsPage(val items: List<MapStatisticsItem>, val total: Long)

@Serializable
internal data class MapStatisticsItem(
    val id: String,
    val name: String,
    val city: String? = null,
    val state: String? = null,
    val country: String? = null,
    @SerialName("segment_count") val segmentCount: Long,
    @SerialName("observed_km") val observedKm: Double,
    @SerialName("average_speed_kmh") val averageSpeedKmh: Double,
    @SerialName("average_penalty_points") val averagePenaltyPoints: Double,
    val potholes: Long,
    @SerialName("speed_bumps") val speedBumps: Long,
    @SerialName("ranking_position") val rankingPosition: Long? = null,
    val bounds: List<Double>? = null,
)

@Serializable
internal data class MapStatisticsArea(
    val id: String,
    val name: String,
    val level: String,
    @SerialName("parent_id") val parentId: String? = null,
)

/** Countries and states, or the direct children of [parent]. There are too many cities to list at once. */
internal fun DataSource.readStatisticsAreas(parent: String?): List<MapStatisticsArea> = connection.use { connection ->
    val scope = if (parent == null) "level IN ('country', 'state')" else "parent_id = ?"
    val sql = "SELECT id, name, level, parent_id FROM map_admin_areas WHERE $scope ORDER BY id COLLATE \"C\""
    connection.prepareStatement(sql).use { statement ->
        statement.queryTimeout = 8
        if (parent != null) statement.setString(1, parent)
        statement.executeQuery().use { rows ->
            buildList {
                while (rows.next()) add(MapStatisticsArea(
                    rows.getString("id"), rows.getString("name"), rows.getString("level"), rows.getString("parent_id"),
                ))
            }
        }
    }
}

internal fun DataSource.readMapStatistics(query: MapStatisticsQuery): MapStatisticsPage? =
    connection.use { connection ->
        if (!connection.validStatisticsFilters(query.filters)) return@use null
        connection.prepareStatement(statisticsSql(query)).use { statement ->
            statement.queryTimeout = 15
            val areaLevel = if (query.level == MapStatisticsLevel.STREET) MapStatisticsLevel.CITY else query.level
            var position = 1
            if (query.filters.isNotEmpty()) {
                position = statement.bindScope(position, areaLevel, query.filters)
            }
            statement.setInt(position++, query.limit)
            statement.setInt(position, query.offset)
            statement.executeQuery().use { rows ->
                check(rows.next()) // The total is returned even when the requested page is empty.
                val total = rows.getLong("total")
                val items = buildList {
                    do {
                        if (rows.getString("area_id") != null) add(rows.statisticsItem(query.level))
                    } while (rows.next())
                }
                MapStatisticsPage(items, total)
            }
        }
    }

internal fun Connection.validStatisticsFilters(filters: Map<MapStatisticsLevel, String>): Boolean {
    val deepest = filters.keys.minByOrNull { it.ordinal } ?: return true
    val ancestors = filters - deepest
    return prepareStatement("SELECT 1 FROM ${scopeSql(deepest, ancestors)} AND area.id = ?").use { statement ->
        statement.queryTimeout = 8
        val position = statement.bindScope(1, deepest, ancestors)
        statement.setString(position, filters.getValue(deepest))
        statement.executeQuery().use { it.next() }
    }
}

private fun PreparedStatement.bindScope(
    start: Int,
    level: MapStatisticsLevel,
    filters: Map<MapStatisticsLevel, String>,
): Int {
    setString(start, level.parameter)
    filters.values.forEachIndexed { index, id -> setString(start + 1 + index, id) }
    return start + 1 + filters.size
}

private fun scopeSql(level: MapStatisticsLevel, filters: Map<MapStatisticsLevel, String>): String {
    val aliases = listOf("area", "parent", "grandparent")
    fun alias(ancestor: MapStatisticsLevel) = aliases[ancestor.ordinal - level.ordinal]
    val joins = level.ancestors.takeWhile { it.ordinal <= (filters.keys.maxOfOrNull { it.ordinal } ?: level.ordinal) }
    return buildString {
        append("map_admin_areas area")
        for (ancestor in joins) {
            val current = alias(ancestor)
            val previous = aliases[ancestor.ordinal - level.ordinal - 1]
            append(" JOIN map_admin_areas $current ON $current.id = $previous.parent_id")
            append(" AND $current.level = '${ancestor.parameter}'")
        }
        append(" WHERE area.level = ?")
        for (ancestor in filters.keys) append(" AND ${alias(ancestor)}.id = ?")
    }
}

/** How a row's `area_name`, `parent_name`, `grandparent_name` and `street_name` read at one level. */
internal class PlaceNames(val id: String, val name: String, val city: String?, val state: String?, val country: String?)

internal fun ResultSet.placeNames(level: MapStatisticsLevel): PlaceNames {
    val areaId = getString("area_id")
    val areaName = getString("area_name")
    val parent = getString("parent_name")
    val grandparent = getString("grandparent_name")
    val street = getString("street_name")
    return PlaceNames(
        id = street?.let { "$areaId:$it" } ?: areaId,
        name = street ?: areaName,
        city = areaName.takeIf { level == MapStatisticsLevel.CITY || level == MapStatisticsLevel.STREET },
        state = when (level) {
            MapStatisticsLevel.CITY, MapStatisticsLevel.STREET -> parent
            MapStatisticsLevel.STATE -> areaName
            MapStatisticsLevel.COUNTRY -> null
        },
        country = when (level) {
            MapStatisticsLevel.CITY, MapStatisticsLevel.STREET -> grandparent
            MapStatisticsLevel.STATE -> parent
            MapStatisticsLevel.COUNTRY -> areaName
        },
    )
}

internal fun ResultSet.placeBounds(): List<Double>? = getDouble("west").takeUnless { wasNull() }?.let {
    listOf(it, getDouble("south"), getDouble("east"), getDouble("north"))
}

private fun ResultSet.statisticsItem(level: MapStatisticsLevel): MapStatisticsItem {
    val place = placeNames(level)
    return MapStatisticsItem(
        id = place.id,
        name = place.name,
        city = place.city,
        state = place.state,
        country = place.country,
        segmentCount = getLong("segment_count"),
        observedKm = getDouble("observed_km"),
        averageSpeedKmh = getDouble("average_speed_kmh"),
        averagePenaltyPoints = getDouble("average_penalty_points"),
        potholes = getLong("potholes"),
        speedBumps = getLong("speed_bumps"),
        rankingPosition = getLong("ranking_position").takeUnless { wasNull() },
        bounds = placeBounds(),
    )
}

/** The measurements that count in public statistics, given an `observation` row and its `props.value`. */
internal const val COUNTED_SEGMENT_SQL = """props.value->>'kind' = 'segment'
              AND props.value->>'recording_id' IS NOT NULL
              AND bumpmap_allows_public_observation(props.value)
              AND props.value->>'potholes' IS NOT NULL
              AND props.value->>'speed_bumps' IS NOT NULL
              AND (props.value->>'roughness' IS NOT NULL OR props.value->>'score' IS NOT NULL)"""

private fun statisticsSql(query: MapStatisticsQuery): String {
    val matchStreets = query.level == MapStatisticsLevel.STREET
    val streetName = if (matchStreets) "btrim(street.name)" else "NULL::text"
    val streetJoin = if (matchStreets) "JOIN map_street_ways street ON street.id = place.street_id" else ""
    val streetGeometry = if (matchStreets) "street.geom AS street_geom," else ""
    val streetExtent = if (matchStreets) ", ST_Extent(street_geom) AS extent" else ""
    val extent = if (matchStreets) "page.extent" else "area.geom"
    val scoped = query.filters.isNotEmpty()
    val areaLevel = if (matchStreets) MapStatisticsLevel.CITY else query.level
    val areaId = "place.${areaLevel.parameter}_id"
    val scope = if (scoped) "AND $areaId IN (SELECT area.id FROM ${scopeSql(areaLevel, query.filters)})" else ""
    val tieBreakers = "area_id COLLATE \"C\", street_name COLLATE \"C\""
    val defaultOrder = "${query.sort.order}, $tieBreakers"
    val order = query.column?.let { "${it.expression} ${query.direction} NULLS LAST, $tieBreakers" } ?: defaultOrder
    val rank = if (query.column == null) "NULL::bigint" else "ROW_NUMBER() OVER (ORDER BY $defaultOrder)"
    val names = if (query.column == MapStatisticsColumn.PLACE) "JOIN map_admin_areas named ON named.id = grouped.area_id" else ""
    val place = if (query.column == MapStatisticsColumn.PLACE) {
        ", COALESCE(street_name, named.name) COLLATE \"und-x-icu\" AS place_name"
    } else ""
    return """
        WITH matched AS (
            SELECT $areaId AS area_id, $streetName AS street_name,
                   $streetGeometry
                   ST_Length(observation.geometry::geography) AS length_metres,
                   (props.value->>'speed_kmh')::double precision AS speed_kmh,
                   (props.value->>'roughness')::double precision AS roughness,
                   (props.value->>'score')::integer AS score,
                   (props.value->>'potholes')::integer AS potholes,
                   (props.value->>'speed_bumps')::integer AS speed_bumps
            FROM observation_places place
            JOIN road_observations observation ON observation.id = place.observation_id
            $streetJoin
            CROSS JOIN LATERAL (SELECT observation.feature->'properties' AS value) props
            WHERE $areaId IS NOT NULL
              AND $COUNTED_SEGMENT_SQL
              $scope
        ), grouped AS MATERIALIZED (
            SELECT area_id, street_name, COUNT(*) AS segment_count, SUM(length_metres) / 1000 AS observed_km,
                   AVG(speed_kmh) AS average_speed_kmh,
                   AVG(bumpmap_map_penalty(COALESCE(bumpmap_pavement_score(roughness), score),
                                           potholes)) AS average_penalty_points,
                   SUM(potholes) AS potholes, SUM(speed_bumps) AS speed_bumps$streetExtent
            FROM matched
            GROUP BY area_id, street_name
        )
        SELECT totals.total, page.*, area.name AS area_name, parent.name AS parent_name,
               grandparent.name AS grandparent_name,
               ST_XMin($extent) AS west, ST_YMin($extent) AS south, ST_XMax($extent) AS east, ST_YMax($extent) AS north
        FROM (SELECT COUNT(*) AS total FROM grouped) totals
        LEFT JOIN (
            SELECT grouped.*, $rank AS ranking_position $place
            FROM grouped $names
            ORDER BY $order LIMIT ? OFFSET ?
        ) page ON true
        LEFT JOIN map_admin_areas area ON area.id = page.area_id
        LEFT JOIN map_admin_areas parent ON parent.id = area.parent_id
        LEFT JOIN map_admin_areas grandparent ON grandparent.id = parent.parent_id
        ORDER BY $order
    """.trimIndent()
}
