LOCK TABLE road_observations IN SHARE ROW EXCLUSIVE MODE;

CREATE FUNCTION bumpmap_map_penalty(score integer, potholes integer)
RETURNS bigint LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
    SELECT ROUND((100 - LEAST(100, GREATEST(0, score))) * 0.25)::bigint + potholes * 20::bigint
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
               COALESCE(bumpmap_pavement_score((props->>'roughness')::double precision),
                        (props->>'score')::integer) AS pavement_score
        FROM input
        WHERE props->>'recording_id' IS NOT NULL AND (
            (props->>'kind' = 'segment' AND props->>'potholes' IS NOT NULL
                AND props->>'speed_bumps' IS NOT NULL
                AND (props->>'roughness' IS NOT NULL OR props->>'score' IS NOT NULL))
            OR props->>'kind' = 'event'
        )
    )
    SELECT $1, way.id, recording_id, speed,
           bumpmap_map_penalty(pavement_score, potholes),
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

DROP FUNCTION bumpmap_map_penalty(integer, double precision, integer, integer);

DO $$
DECLARE
    changed_roads text[];
BEGIN
    WITH recalculated AS (
        SELECT sample.observation_id,
               bumpmap_map_penalty(
                   COALESCE(bumpmap_pavement_score((observation.feature->'properties'->>'roughness')::double precision),
                            (observation.feature->'properties'->>'score')::integer),
                   sample.potholes
               ) AS penalty
        FROM public_map_samples sample
        JOIN road_observations observation ON observation.id = sample.observation_id
        WHERE sample.event_type IS NULL
    ), updated AS (
        UPDATE public_map_samples sample
        SET penalty = recalculated.penalty
        FROM recalculated
        WHERE sample.observation_id = recalculated.observation_id
          AND sample.penalty IS DISTINCT FROM recalculated.penalty
        RETURNING sample.road_id
    )
    SELECT ARRAY(SELECT DISTINCT road_id FROM updated) INTO changed_roads;

    PERFORM bumpmap_refresh_public_map(changed_roads);
END;
$$;
