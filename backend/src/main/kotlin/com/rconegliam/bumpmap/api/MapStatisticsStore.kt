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

internal fun DataSource.readStatisticsAreas(): List<MapStatisticsArea> = connection.use { connection ->
    connection.createStatement().use { statement ->
        statement.queryTimeout = 8
        statement.executeQuery("SELECT id, name, level, parent_id FROM map_admin_areas ORDER BY id COLLATE \"C\"").use { rows ->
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
            statement.setString(position++, areaLevel.parameter)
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

private fun Connection.validStatisticsFilters(filters: Map<MapStatisticsLevel, String>): Boolean {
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

private fun ResultSet.statisticsItem(level: MapStatisticsLevel): MapStatisticsItem {
    val areaId = getString("area_id")
    val areaName = getString("area_name")
    val parent = getString("parent_name")
    val grandparent = getString("grandparent_name")
    val street = getString("street_name")
    return MapStatisticsItem(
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
        segmentCount = getLong("segment_count"),
        observedKm = getDouble("observed_km"),
        averageSpeedKmh = getDouble("average_speed_kmh"),
        averagePenaltyPoints = getDouble("average_penalty_points"),
        potholes = getLong("potholes"),
        speedBumps = getLong("speed_bumps"),
        rankingPosition = getLong("ranking_position").takeUnless { wasNull() },
        bounds = getDouble("west").takeUnless { wasNull() }?.let {
            listOf(it, getDouble("south"), getDouble("east"), getDouble("north"))
        },
    )
}

private fun statisticsSql(query: MapStatisticsQuery): String {
    val matchStreets = query.level == MapStatisticsLevel.STREET
    val streetName = if (matchStreets) "street.name" else "NULL::text"
    val streetMatch = if (matchStreets) STREET_MATCH else ""
    val streetGeometry = if (matchStreets) "street.geom AS street_geom," else ""
    val streetExtent = if (matchStreets) ", ST_Extent(street_geom) AS extent" else ""
    val extent = if (matchStreets) "page.extent" else "area.geom"
    val scoped = query.filters.isNotEmpty()
    val areaLevel = if (matchStreets) MapStatisticsLevel.CITY else query.level
    val scopedAreas = if (scoped) """
        scoped_areas AS MATERIALIZED (
            SELECT area.id, area.geom FROM ${scopeSql(areaLevel, query.filters)}
        ),
    """.trimIndent() else ""
    val scopeJoin = if (scoped) "JOIN scoped_areas scope ON scope.id = area.id" else ""
    val bounds = if (scoped) "AND observation.geometry && (SELECT ST_Extent(geom)::geometry FROM scoped_areas)" else ""
    val tieBreakers = "area_id COLLATE \"C\", street_name COLLATE \"C\""
    val defaultOrder = "${query.sort.order}, $tieBreakers"
    val order = query.column?.let { "${it.expression} ${query.direction} NULLS LAST, $tieBreakers" } ?: defaultOrder
    val rank = if (query.column == null) "NULL::bigint" else "ROW_NUMBER() OVER (ORDER BY $defaultOrder)"
    val names = if (query.column == MapStatisticsColumn.PLACE) "JOIN map_admin_areas named ON named.id = grouped.area_id" else ""
    val place = if (query.column == MapStatisticsColumn.PLACE) {
        ", COALESCE(street_name, named.name) COLLATE \"und-x-icu\" AS place_name"
    } else ""
    return """
        WITH $scopedAreas matched AS (
            SELECT area.id AS area_id, $streetName AS street_name,
                   $streetGeometry
                   ST_Length(observation.geometry::geography) AS length_metres,
                   (props.value->>'speed_kmh')::double precision AS speed_kmh,
                   (props.value->>'roughness')::double precision AS roughness,
                   (props.value->>'score')::integer AS score,
                   (props.value->>'potholes')::integer AS potholes,
                   (props.value->>'speed_bumps')::integer AS speed_bumps
            FROM road_observations observation
            CROSS JOIN LATERAL (SELECT observation.feature->'properties' AS value) props
            CROSS JOIN LATERAL (
                SELECT CASE WHEN ST_GeometryType(observation.geometry) = 'ST_LineString'
                            THEN ST_LineInterpolatePoint(observation.geometry, 0.5) END AS geom
            ) midpoint
            JOIN LATERAL (
                SELECT area.id, area.geom
                FROM map_admin_areas area
                WHERE area.level = ? AND ST_Covers(area.geom, midpoint.geom)
                ORDER BY area.id COLLATE "C"
                LIMIT 1
            ) area ON true
            $scopeJoin
            $streetMatch
            WHERE props.value->>'kind' = 'segment'
              AND props.value->>'recording_id' IS NOT NULL
              AND bumpmap_allows_public_observation(props.value)
              AND props.value->>'potholes' IS NOT NULL
              AND props.value->>'speed_bumps' IS NOT NULL
              AND (props.value->>'roughness' IS NOT NULL OR props.value->>'score' IS NOT NULL)
              $bounds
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

// OFFSET 0 keeps the 25 m geography index scan separate from the broad city intersection.
private val STREET_MATCH = """
    JOIN LATERAL (
        SELECT btrim(nearby.name) AS name, nearby.geom
        FROM (
            SELECT way.id, way.name, way.geom
            FROM map_street_ways way
            WHERE ST_DWithin(way.geom::geography, midpoint.geom::geography, 25)
            OFFSET 0
        ) nearby
        WHERE btrim(nearby.name) <> ''
          AND ST_Intersects(nearby.geom, area.geom)
        ORDER BY ST_Distance(nearby.geom::geography, midpoint.geom::geography), nearby.id COLLATE "C"
        LIMIT 1
    ) street ON true
""".trimIndent()
