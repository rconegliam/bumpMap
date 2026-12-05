package com.rconegliam.bumpmap.api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

private const val DEFAULT_CITY = "BR-SP-3505708"
private val cityId = Regex("[A-Za-z0-9-]{1,40}")

internal fun Route.municipalDashboardRoutes(store: ObservationStore, reads: PublicReads) {
    get("/v1/public/map/municipal") {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.response.header("X-Content-Type-Options", "nosniff")
        val city = call.request.queryParameters["city"] ?: DEFAULT_CITY
        if (!cityId.matches(city)) {
            call.respond(HttpStatusCode.BadRequest, ApiError("invalid_city"))
            return@get
        }
        val result = reads.run(call) { MunicipalResult(store.municipalDashboard(city)) } ?: return@get
        if (result.data == null) call.respond(HttpStatusCode.NotFound, ApiError("unknown_city"))
        else call.respond(result.data)
    }
}

private data class MunicipalResult(val data: JsonElement?)

internal fun DataSource.readMunicipalDashboard(city: String): JsonElement? =
    connection.use { connection ->
        connection.prepareStatement(municipalSql).use { statement ->
            statement.queryTimeout = 8
            statement.setString(1, city)
            statement.executeQuery().use { rows ->
                if (rows.next()) Json.parseToJsonElement(rows.getString(1)) else null
            }
        }
    }

private val municipalSql = """
    WITH city AS MATERIALIZED (
        SELECT id, name, geom FROM map_admin_areas WHERE level = 'city' AND id = ?
    ), measurements AS MATERIALIZED (
        SELECT observation.geometry, observation.received_at,
               observation.feature->'properties'->>'recording_id' AS recording_id,
               ST_GeometryType(observation.geometry) = 'ST_LineString' AS segment
        FROM city JOIN road_observations observation
          ON observation.geometry && city.geom
         AND ST_Covers(city.geom, CASE WHEN ST_GeometryType(observation.geometry) = 'ST_LineString'
                THEN ST_LineInterpolatePoint(observation.geometry, 0.5) ELSE observation.geometry END)
        WHERE observation.feature->'properties'->>'recording_id' IS NOT NULL
    ), features AS MATERIALIZED (
        SELECT feature.*, way.name,
               CASE WHEN penalty < 8 THEN 'good' WHEN penalty < 20 THEN 'fair'
                    WHEN penalty < 40 THEN 'poor' WHEN penalty IS NOT NULL THEN 'bad' END AS quality
        FROM city JOIN public_map_features feature
          ON feature.geom && city.geom AND NOT feature.overview
         AND ST_Covers(city.geom, CASE WHEN feature.event_type IS NULL
                THEN ST_LineInterpolatePoint(feature.geom, 0.5) ELSE feature.geom END)
        JOIN map_street_ways way ON way.id = feature.road_id
    ), segments AS MATERIALIZED (
        SELECT id, road_id, name, penalty, quality, passages, potholes, speed_bumps,
               ST_LineInterpolatePoint(geom, 0.5) AS midpoint
        FROM features WHERE event_type IS NULL
    ), ranked AS (
        SELECT id, name, penalty, quality, passages, potholes, speed_bumps,
               ST_X(midpoint) AS longitude, ST_Y(midpoint) AS latitude
        FROM segments ORDER BY penalty DESC, id LIMIT 50
    ), streets AS (
        SELECT name, COUNT(*) AS segments, ROUND(AVG(penalty), 1) AS penalty,
               SUM(potholes) AS potholes, SUM(speed_bumps) AS speed_bumps
        FROM segments GROUP BY name
        ORDER BY AVG(penalty) DESC, name COLLATE "C" LIMIT 50
    ), obstacles AS (
        SELECT GREATEST(COALESCE(MAX(potholes), 0), COUNT(*) FILTER (WHERE event_type = 'pothole')) AS potholes,
               GREATEST(COALESCE(MAX(speed_bumps), 0), COUNT(*) FILTER (WHERE event_type = 'speed_bump')) AS speed_bumps
        FROM features GROUP BY road_id
    )
    SELECT jsonb_build_object(
        'city', jsonb_build_object('id', city.id, 'name', city.name),
        'cities', (SELECT jsonb_agg(jsonb_build_object('id', id, 'name', name) ORDER BY name, id)
                   FROM map_admin_areas WHERE level = 'city'),
        'bounds', jsonb_build_array(ST_XMin(city.geom), ST_YMin(city.geom), ST_XMax(city.geom), ST_YMax(city.geom)),
        'summary', jsonb_build_object(
            'km', COALESCE((SELECT SUM(ST_Length(geometry::geography)) / 1000 FROM measurements WHERE segment), 0),
            'passages', (SELECT COUNT(DISTINCT recording_id) FROM measurements),
            'last_update', (SELECT MAX(received_at) FROM measurements),
            'potholes', (SELECT COALESCE(SUM(potholes), 0) FROM obstacles),
            'speed_bumps', (SELECT COALESCE(SUM(speed_bumps), 0) FROM obstacles),
            'quality', (SELECT jsonb_build_object(
                'good', COUNT(*) FILTER (WHERE quality = 'good'), 'fair', COUNT(*) FILTER (WHERE quality = 'fair'),
                'poor', COUNT(*) FILTER (WHERE quality = 'poor'), 'bad', COUNT(*) FILTER (WHERE quality = 'bad')
            ) FROM segments)
        ),
        'segments', COALESCE((SELECT jsonb_agg(to_jsonb(ranked) ORDER BY penalty DESC, id) FROM ranked), '[]'::jsonb),
        'streets', COALESCE((SELECT jsonb_agg(to_jsonb(streets) ORDER BY penalty DESC, name COLLATE "C") FROM streets), '[]'::jsonb),
        'map', jsonb_build_object('type', 'FeatureCollection', 'features', COALESCE((
            SELECT jsonb_agg(jsonb_build_object('type', 'Feature', 'id', id, 'geometry', ST_AsGeoJSON(geom, 6)::jsonb,
                'properties', jsonb_build_object(
                    'kind', CASE WHEN event_type IS NULL THEN 'segment' ELSE 'event' END,
                    'type', event_type, 'map_quality', quality, 'name', name, 'penalty_points', penalty
                )))
            FROM features
        ), '[]'::jsonb))
    ) FROM city
""".trimIndent()
