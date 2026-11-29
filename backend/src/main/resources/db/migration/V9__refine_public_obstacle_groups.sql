-- Keep measurements and summaries in sync while migrating their linear reference.
LOCK TABLE road_observations IN SHARE ROW EXCLUSIVE MODE;

CREATE FUNCTION bumpmap_event_position_m(way geography, measured_point geography)
RETURNS double precision LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
    SELECT ST_LineLocatePoint(way, measured_point) * ST_Length(way)
$$;

CREATE OR REPLACE FUNCTION bumpmap_match_public_sample(observation_id uuid, feature jsonb, geom geometry)
RETURNS SETOF public_map_samples LANGUAGE sql STABLE AS $$
    WITH input AS (
        SELECT feature->'properties' AS props
    ), measurements AS (
        SELECT (props->>'recording_id')::uuid AS recording_id,
               LEAST((props->>'speed_kmh')::double precision, 300) AS speed,
               (props->>'potholes')::integer AS potholes,
               (props->>'speed_bumps')::integer AS speed_bumps,
               props->>'type' AS event_type,
               CASE WHEN props->>'kind' = 'event' THEN geom
                    ELSE ST_LineInterpolatePoint(geom, 0.5) END AS position,
               CASE WHEN props->>'roughness' IS NOT NULL THEN
                   FLOOR(100 * (1 - LEAST(1., GREATEST(0.,
                       ((props->>'roughness')::double precision - 0.6) / (2.5::double precision - 0.6)
                   ))) + 0.5)
               ELSE (props->>'score')::integer END AS pavement_score
        FROM input
        WHERE props->>'recording_id' IS NOT NULL AND (
            (props->>'kind' = 'segment' AND props->>'potholes' IS NOT NULL
                AND props->>'speed_bumps' IS NOT NULL
                AND (props->>'roughness' IS NOT NULL OR props->>'score' IS NOT NULL))
            OR props->>'kind' = 'event'
        )
    )
    SELECT $1, way.id, recording_id, speed,
           FLOOR((100 - LEAST(100, GREATEST(0, pavement_score))) * 0.25::double precision
               + (1 - LEAST(60., GREATEST(0., speed)) / 60) * 10 + 0.5)::bigint
               + potholes * 20::bigint + speed_bumps * 12::bigint,
           potholes, speed_bumps, event_type,
           CASE WHEN event_type IS NOT NULL THEN
               bumpmap_event_position_m(way.geom::geography, position::geography)
           END
    FROM measurements
    CROSS JOIN LATERAL (
        SELECT way.id, way.geom FROM map_street_ways way
        WHERE ST_DWithin(way.geom::geography, position::geography, 35)
        ORDER BY ST_Distance(way.geom::geography, position::geography), way.id COLLATE "C"
        LIMIT 1
    ) way
$$;

-- Start a new cluster once a sample exceeds the distance from its first sample.
-- Neighbor-to-neighbor gaps alone can link multiple obstacles into one marker.
CREATE FUNCTION bumpmap_public_event_groups(roads text[])
RETURNS TABLE (road_id text, event_type text, speed double precision,
               position_m double precision, group_id integer)
LANGUAGE plpgsql STABLE AS $$
DECLARE
    sample record;
    group_start double precision;
BEGIN
    group_id := 0;
    FOR sample IN
        SELECT s.road_id, s.event_type, s.speed, s.position_m
        FROM public_map_samples s
        WHERE s.road_id = ANY(roads) AND s.event_type IS NOT NULL
        ORDER BY s.road_id, s.event_type, s.position_m, s.observation_id
    LOOP
        IF road_id IS DISTINCT FROM sample.road_id OR event_type IS DISTINCT FROM sample.event_type
           OR sample.position_m > group_start + 10 THEN
            group_start := sample.position_m;
            group_id := group_id + 1;
        END IF;
        road_id := sample.road_id;
        event_type := sample.event_type;
        speed := sample.speed;
        position_m := sample.position_m;
        RETURN NEXT;
    END LOOP;
END;
$$;

CREATE OR REPLACE FUNCTION bumpmap_refresh_public_map(roads text[]) RETURNS void LANGUAGE plpgsql AS $$
BEGIN
    IF cardinality(roads) = 0 THEN
        RETURN;
    END IF;

    -- Lock in the same order in concurrent uploads. Under READ COMMITTED the
    -- next statements see samples committed by the previous holder of each lock.
    PERFORM id FROM map_street_ways WHERE id = ANY(roads) ORDER BY id FOR NO KEY UPDATE;
    DELETE FROM public_map_features WHERE road_id = ANY(roads);

    INSERT INTO public_map_features
        (overview, id, road_id, geom, event_type, speed, penalty, potholes, speed_bumps, passages)
    WITH samples AS MATERIALIZED (
        SELECT * FROM public_map_samples WHERE road_id = ANY(roads)
    ), segments AS (
        SELECT road_id, ROUND((AVG(speed) FILTER (WHERE penalty IS NOT NULL))::numeric, 1) AS speed,
               ROUND(AVG(penalty))::bigint AS penalty,
               MAX(potholes) AS potholes, MAX(speed_bumps) AS speed_bumps,
               COUNT(DISTINCT recording_id)::integer AS passages
        FROM samples
        GROUP BY road_id
        HAVING COUNT(penalty) > 0
    ), street_events AS (
        SELECT road_id, event_type, ROUND(AVG(speed)::numeric) AS speed,
               ROUND((PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY position_m)) / 5)::bigint * 5 AS position_m,
               FLOOR(MIN(position_m) / 5)::bigint AS anchor_bin
        FROM bumpmap_public_event_groups(roads)
        GROUP BY road_id, event_type, group_id
    ), event_counts AS (
        SELECT road_id, COUNT(*) FILTER (WHERE event_type = 'pothole')::integer AS potholes,
               COUNT(*) FILTER (WHERE event_type = 'speed_bump')::integer AS speed_bumps
        FROM street_events GROUP BY road_id
    ), overview_events AS (
        SELECT road_id, event_type, ROUND(AVG(speed)) AS speed,
               PERCENTILE_DISC(0.5) WITHIN GROUP (ORDER BY position_m) AS position_m,
               position_m / 120 AS anchor_bin
        FROM street_events
        GROUP BY road_id, event_type, position_m / 120
    ), events AS (
        SELECT false AS overview, * FROM street_events
        UNION ALL
        SELECT true, * FROM overview_events
    )
    SELECT detail.overview, md5('bumpmap/road/' || road_id || '/segment')::uuid, road_id,
           CASE WHEN detail.overview THEN ST_SimplifyPreserveTopology(way.geom, 0.00008)
                ELSE way.geom END, NULL, segments.speed, segments.penalty,
           GREATEST(segments.potholes, event_counts.potholes),
           GREATEST(segments.speed_bumps, event_counts.speed_bumps), segments.passages
    FROM segments JOIN map_street_ways way ON way.id = road_id
    LEFT JOIN event_counts USING (road_id)
    CROSS JOIN (VALUES (false), (true)) detail(overview)
    UNION ALL
    -- Two clusters can round to the same median, so use the distinct start bins for their IDs.
    SELECT events.overview, md5('bumpmap/road/' || road_id || '/event/' || event_type || '/' || anchor_bin)::uuid,
           road_id, ST_LineInterpolatePoint(way.geom::geography, LEAST(1., COALESCE(
               position_m / NULLIF(ST_Length(way.geom::geography), 0), 0)))::geometry,
           event_type, events.speed, NULL, NULL, NULL, NULL
    FROM events JOIN map_street_ways way ON way.id = road_id;
END;
$$;

UPDATE public_map_samples sample
SET position_m = bumpmap_event_position_m(way.geom::geography, observation.geometry::geography)
FROM road_observations observation, map_street_ways way
WHERE sample.observation_id = observation.id AND sample.road_id = way.id AND sample.event_type IS NOT NULL;

SELECT bumpmap_refresh_public_map(ARRAY(SELECT DISTINCT road_id FROM public_map_samples));
