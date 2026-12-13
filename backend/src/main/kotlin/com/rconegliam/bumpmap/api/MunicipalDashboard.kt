package com.rconegliam.bumpmap.api

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import java.text.Collator
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val DEFAULT_CITY = "BR-SP-3505708"
private val cityId = Regex("[A-Za-z0-9-]{1,40}")
internal const val MUNICIPAL_OBSERVATION_POINT = """
    CASE WHEN ST_GeometryType(observation.geometry) = 'ST_LineString'
         THEN ST_LineInterpolatePoint(observation.geometry, 0.5) ELSE observation.geometry END
"""

internal fun Route.municipalDashboardRoutes(store: ObservationStore, reads: PublicReads, places: PlaceIndex) {
    get("/v1/public/map/municipal") {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.response.header("X-Content-Type-Options", "nosniff")
        val city = call.request.queryParameters["city"] ?: DEFAULT_CITY
        if (!cityId.matches(city)) {
            call.respond(HttpStatusCode.BadRequest, ApiError("invalid_city"))
            return@get
        }
        val result = reads.run(call) {
            MunicipalResult(store.municipalDashboard(city)?.let { withMeasuredCities(it.jsonObject, places) })
        } ?: return@get
        if (result.data == null) call.respond(HttpStatusCode.NotFound, ApiError("unknown_city"))
        else call.respond(result.data)
    }
}

private data class MunicipalResult(val data: JsonElement?)

/** Lists measured cities plus the selected one so the selector stays small with nationwide boundaries. */
private fun withMeasuredCities(dashboard: JsonObject, places: PlaceIndex): JsonObject {
    val city = dashboard.getValue("city").jsonObject
    val selected = buildJsonObject {
        put("id", city.getValue("id"))
        put("name", city.getValue("name"))
    }
    val measured = places.measuredCities().map { buildJsonObject { put("id", it.id); put("name", it.name) } }
    val cities = (measured + selected).distinctBy { it.getValue("id") }
        .sortedWith(compareBy<JsonObject, String>(Collator.getInstance(Locale.forLanguageTag("pt-BR"))) {
            it.getValue("name").jsonPrimitive.content
        }.thenBy { it.getValue("id").jsonPrimitive.content })
    return JsonObject(dashboard + ("cities" to JsonArray(cities)))
}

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
        SELECT observation.id, observation.geometry, observation.received_at,
               observation.feature->'properties'->>'recording_id' AS recording_id,
               ST_GeometryType(observation.geometry) = 'ST_LineString' AS segment
        FROM city JOIN road_observations observation
          ON observation.geometry && city.geom
         AND ST_Covers(city.geom, $MUNICIPAL_OBSERVATION_POINT)
        WHERE observation.feature->'properties'->>'recording_id' IS NOT NULL
          AND bumpmap_allows_public_observation(observation.feature->'properties')
    ), samples AS MATERIALIZED (
        SELECT sample.*, CASE WHEN sample.penalty IS NOT NULL
               THEN ST_Covers(city.geom, measurement.geometry) END AS fully_in_city
        FROM measurements measurement
        JOIN public_map_samples sample ON sample.observation_id = measurement.id
        CROSS JOIN city
    ), ways AS MATERIALIZED (
        SELECT way.id, way.name, way.geom AS full_geom,
               CASE WHEN ST_Covers(city.geom, way.geom) THEN way.geom
                    ELSE ST_CollectionExtract(ST_Intersection(way.geom, city.geom), 2) END AS geom
        FROM (SELECT DISTINCT road_id FROM samples) measured
        JOIN map_street_ways way ON way.id = measured.road_id
        CROSS JOIN city
        WHERE way.geom && city.geom
    ), ratings AS (
        SELECT road_id,
               ROUND(AVG(CASE WHEN fully_in_city THEN penalty
                         ELSE penalty - potholes * 20::bigint
                         END))::bigint AS penalty,
               MAX(potholes) FILTER (WHERE fully_in_city) AS potholes,
               MAX(speed_bumps) FILTER (WHERE fully_in_city) AS speed_bumps,
               COUNT(DISTINCT recording_id)::integer AS passages
        FROM samples GROUP BY road_id HAVING COUNT(penalty) > 0
    ), event_groups AS (
        SELECT road_id, event_type,
               ROUND((PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY position_m)) / 5)::bigint * 5 AS position_m,
               FLOOR(MIN(position_m) / 5)::bigint AS anchor_bin
        FROM city CROSS JOIN LATERAL bumpmap_public_event_groups(
            ARRAY(SELECT id FROM ways WHERE NOT ST_IsEmpty(geom)), city.geom
        )
        GROUP BY road_id, event_type, group_id
    ), events AS MATERIALIZED (
        SELECT md5('bumpmap/road/' || road_id || '/event/' || event_type || '/' || anchor_bin)::uuid AS id,
               road_id, way.name, event_type, snapped.point AS road_point,
               ST_ClosestPoint(way.geom, snapped.point) AS city_point
        FROM event_groups JOIN ways way ON way.id = road_id
        CROSS JOIN LATERAL (
            SELECT ST_LineInterpolatePoint(way.full_geom::geography, LEAST(1., COALESCE(
                position_m / NULLIF(ST_Length(way.full_geom::geography), 0), 0)))::geometry AS point
        ) snapped
    ), event_counts AS (
        SELECT road_id, COUNT(*) FILTER (WHERE event_type = 'pothole') AS potholes,
               COUNT(*) FILTER (WHERE event_type = 'speed_bump') AS speed_bumps
        FROM events GROUP BY road_id
    ), segments AS MATERIALIZED (
        SELECT md5('bumpmap/road/' || road_id || '/segment')::uuid AS id, road_id, name, geom,
               penalty, CASE WHEN penalty < 8 THEN 'good' WHEN penalty < 20 THEN 'fair'
                             WHEN penalty < 40 THEN 'poor' ELSE 'bad' END AS quality,
               passages, GREATEST(COALESCE(ratings.potholes, 0), COALESCE(event_counts.potholes, 0)) AS potholes,
               GREATEST(COALESCE(ratings.speed_bumps, 0), COALESCE(event_counts.speed_bumps, 0)) AS speed_bumps,
               ST_LineInterpolatePoint(ST_GeometryN(geom, 1), 0.5) AS midpoint
        FROM ratings JOIN ways way ON way.id = road_id
        LEFT JOIN event_counts USING (road_id)
        WHERE NOT ST_IsEmpty(geom)
    ), ranked AS (
        SELECT id, name, penalty, quality, passages, potholes, speed_bumps,
               ST_X(midpoint) AS longitude, ST_Y(midpoint) AS latitude
        FROM segments ORDER BY penalty DESC, id LIMIT 50
    ), streets AS (
        SELECT name, COUNT(*) AS segments, ROUND(AVG(penalty), 1) AS penalty,
               SUM(potholes) AS potholes, SUM(speed_bumps) AS speed_bumps
        FROM segments WHERE btrim(name) <> '' GROUP BY name
        ORDER BY AVG(penalty) DESC, name COLLATE "C" LIMIT 50
    ), obstacles AS (
        SELECT COALESCE(segments.potholes, event_counts.potholes) AS potholes,
               COALESCE(segments.speed_bumps, event_counts.speed_bumps) AS speed_bumps
        FROM segments FULL JOIN event_counts USING (road_id)
    ), features AS (
        SELECT id, name, geom, quality, penalty, NULL::text AS event_type FROM segments
        UNION ALL
        SELECT id, name, city_point, NULL, NULL, event_type FROM events
        -- Allow up to one display grid step at the border. More distant snaps
        -- still count in the report but have no reliable in-city marker.
        WHERE ST_DWithin(road_point::geography, city_point::geography, 5)
    )
    SELECT jsonb_build_object(
        'city', jsonb_build_object('id', city.id, 'name', city.name),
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
