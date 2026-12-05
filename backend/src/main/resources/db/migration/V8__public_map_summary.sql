-- Block concurrent writes until existing observations and the new trigger agree.
LOCK TABLE road_observations IN SHARE ROW EXCLUSIVE MODE;

CREATE TABLE public_map_samples (
    observation_id uuid PRIMARY KEY REFERENCES road_observations (id) ON DELETE CASCADE,
    road_id text NOT NULL REFERENCES map_street_ways (id) ON DELETE CASCADE,
    recording_id uuid NOT NULL,
    speed double precision NOT NULL,
    penalty bigint,
    potholes integer,
    speed_bumps integer,
    event_type text,
    position_m double precision
);

CREATE INDEX public_map_samples_road_idx ON public_map_samples (road_id);

CREATE TABLE public_map_features (
    overview boolean NOT NULL,
    id uuid NOT NULL,
    road_id text NOT NULL REFERENCES map_street_ways (id) ON DELETE CASCADE,
    geom geometry(Geometry, 4326) NOT NULL,
    event_type text,
    speed double precision NOT NULL,
    penalty bigint,
    potholes integer,
    speed_bumps integer,
    passages integer,
    PRIMARY KEY (overview, id)
);

CREATE INDEX public_map_features_geom_idx ON public_map_features USING gist (geom);
CREATE INDEX public_map_features_road_idx ON public_map_features (road_id);

CREATE FUNCTION bumpmap_match_public_sample(observation_id uuid, feature jsonb, geom geometry)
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
               ST_LineLocatePoint(way.geom, position) * ST_Length(way.geom::geography)
           END
    FROM measurements
    CROSS JOIN LATERAL (
        SELECT way.id, way.geom FROM map_street_ways way
        WHERE ST_DWithin(way.geom::geography, position::geography, 35)
        ORDER BY ST_Distance(way.geom::geography, position::geography), way.id COLLATE "C"
        LIMIT 1
    ) way
$$;

CREATE FUNCTION bumpmap_refresh_public_map(roads text[]) RETURNS void LANGUAGE plpgsql AS $$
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
        SELECT road_id, ROUND(AVG(speed)::numeric, 1) AS speed, ROUND(AVG(penalty))::bigint AS penalty,
               MAX(potholes) AS potholes, MAX(speed_bumps) AS speed_bumps,
               COUNT(DISTINCT recording_id)::integer AS passages
        FROM samples WHERE penalty IS NOT NULL
        GROUP BY road_id
    ), event_gaps AS (
        SELECT *, position_m - LAG(position_m) OVER road_events AS gap
        FROM samples WHERE event_type IS NOT NULL
        WINDOW road_events AS (PARTITION BY road_id, event_type ORDER BY position_m, observation_id)
    ), event_groups AS (
        SELECT *, COUNT(*) FILTER (WHERE gap > 10) OVER road_events AS group_id
        FROM event_gaps
        WINDOW road_events AS (PARTITION BY road_id, event_type ORDER BY position_m, observation_id)
    ), street_events AS (
        SELECT road_id, event_type, ROUND(AVG(speed)::numeric) AS speed,
               ROUND((PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY position_m)) / 5)::bigint * 5 AS position_m
        FROM event_groups
        GROUP BY road_id, event_type, group_id
    ), event_counts AS (
        SELECT road_id, COUNT(*) FILTER (WHERE event_type = 'pothole')::integer AS potholes,
               COUNT(*) FILTER (WHERE event_type = 'speed_bump')::integer AS speed_bumps
        FROM street_events GROUP BY road_id
    ), overview_events AS (
        SELECT road_id, event_type, ROUND(AVG(speed)) AS speed,
               PERCENTILE_DISC(0.5) WITHIN GROUP (ORDER BY position_m) AS position_m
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
    SELECT events.overview, md5('bumpmap/road/' || road_id || '/event/' || event_type || '/' || position_m)::uuid,
           road_id, ST_LineInterpolatePoint(way.geom, LEAST(1., COALESCE(
               position_m / NULLIF(ST_Length(way.geom::geography), 0), 0))),
           event_type, events.speed, NULL, NULL, NULL, NULL
    FROM events JOIN map_street_ways way ON way.id = road_id;
END;
$$;

CREATE FUNCTION bumpmap_refresh_public_map_after_samples() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM bumpmap_refresh_public_map(ARRAY(SELECT DISTINCT road_id FROM changed_samples));
    RETURN NULL;
END;
$$;

CREATE FUNCTION bumpmap_match_inserted_observations() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO public_map_samples
    SELECT sample.* FROM inserted_observations observation
    CROSS JOIN LATERAL bumpmap_match_public_sample(observation.id, observation.feature, observation.geometry) sample;
    RETURN NULL;
END;
$$;

INSERT INTO public_map_samples
SELECT sample.* FROM road_observations observation
CROSS JOIN LATERAL bumpmap_match_public_sample(observation.id, observation.feature, observation.geometry) sample;

SELECT bumpmap_refresh_public_map(ARRAY(SELECT DISTINCT road_id FROM public_map_samples));

CREATE TRIGGER refresh_public_map_after_insert
AFTER INSERT ON public_map_samples
REFERENCING NEW TABLE AS changed_samples
FOR EACH STATEMENT EXECUTE FUNCTION bumpmap_refresh_public_map_after_samples();

CREATE TRIGGER refresh_public_map_after_delete
AFTER DELETE ON public_map_samples
REFERENCING OLD TABLE AS changed_samples
FOR EACH STATEMENT EXECUTE FUNCTION bumpmap_refresh_public_map_after_samples();

CREATE TRIGGER match_inserted_observations
AFTER INSERT ON road_observations
REFERENCING NEW TABLE AS inserted_observations
FOR EACH STATEMENT EXECUTE FUNCTION bumpmap_match_inserted_observations();
