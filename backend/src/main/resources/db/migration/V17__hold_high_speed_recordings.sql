LOCK TABLE road_observations IN SHARE ROW EXCLUSIVE MODE;

CREATE FUNCTION bumpmap_over_public_speed_cap(props jsonb)
RETURNS boolean LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
    SELECT COALESCE((props->>'speed_kmh')::double precision > 200, false)
$$;

CREATE TABLE public_map_held_recordings (
    recording_id uuid PRIMARY KEY
);

CREATE INDEX road_observations_fast_segments_idx
    ON road_observations (((feature->'properties'->>'recording_id')::uuid))
    WHERE feature->'properties'->>'kind' = 'segment'
      AND bumpmap_over_public_speed_cap(feature->'properties');

CREATE INDEX public_map_samples_recording_idx ON public_map_samples (recording_id);

INSERT INTO public_map_held_recordings
SELECT (feature->'properties'->>'recording_id')::uuid
FROM road_observations
WHERE feature->'properties'->>'kind' = 'segment'
  AND bumpmap_over_public_speed_cap(feature->'properties')
  AND feature->'properties'->>'recording_id' IS NOT NULL
GROUP BY (feature->'properties'->>'recording_id')::uuid
HAVING COUNT(*) >= 2;

CREATE FUNCTION bumpmap_allows_public_observation(props jsonb)
RETURNS boolean LANGUAGE sql STABLE STRICT PARALLEL SAFE AS $$
    SELECT NOT bumpmap_over_public_speed_cap(props)
       AND NOT EXISTS (SELECT 1 FROM public_map_held_recordings
                       WHERE recording_id = (props->>'recording_id')::uuid)
$$;

ALTER FUNCTION bumpmap_match_public_sample(uuid, jsonb, geometry)
    RENAME TO bumpmap_match_eligible_public_sample;

CREATE FUNCTION bumpmap_match_public_sample(observation_id uuid, feature jsonb, geom geometry)
RETURNS SETOF public_map_samples LANGUAGE plpgsql STABLE AS $$
BEGIN
    IF bumpmap_allows_public_observation(feature->'properties') THEN
        RETURN QUERY SELECT * FROM bumpmap_match_eligible_public_sample(observation_id, feature, geom);
    END IF;
END;
$$;

DELETE FROM public_map_samples sample
USING road_observations observation
WHERE sample.observation_id = observation.id
  AND NOT bumpmap_allows_public_observation(observation.feature->'properties');

CREATE OR REPLACE FUNCTION bumpmap_match_inserted_observations() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    affected_recording uuid;
BEGIN
    -- Serialize uploads for the same recording, including slower uploads racing a hold.
    FOR affected_recording IN
        SELECT DISTINCT (feature->'properties'->>'recording_id')::uuid
        FROM inserted_observations WHERE feature->'properties'->>'recording_id' IS NOT NULL
        ORDER BY 1
    LOOP
        PERFORM pg_advisory_xact_lock(hashtextextended(affected_recording::text, 0));
    END LOOP;

    WITH fast_recordings AS (
        SELECT DISTINCT (feature->'properties'->>'recording_id')::uuid AS recording_id
        FROM inserted_observations
        WHERE feature->'properties'->>'kind' = 'segment'
          AND bumpmap_over_public_speed_cap(feature->'properties')
          AND feature->'properties'->>'recording_id' IS NOT NULL
    ), newly_held AS (
        INSERT INTO public_map_held_recordings
        SELECT trip.recording_id FROM fast_recordings trip
        WHERE (SELECT COUNT(*) FROM (
            SELECT 1 FROM road_observations observation
            WHERE (observation.feature->'properties'->>'recording_id')::uuid = trip.recording_id
              AND observation.feature->'properties'->>'kind' = 'segment'
              AND bumpmap_over_public_speed_cap(observation.feature->'properties')
            LIMIT 2
        ) fast_segments) = 2
        ON CONFLICT DO NOTHING
        RETURNING recording_id
    )
    DELETE FROM public_map_samples sample
    USING newly_held
    WHERE sample.recording_id = newly_held.recording_id;

    INSERT INTO public_map_samples
    SELECT sample.* FROM inserted_observations observation
    CROSS JOIN LATERAL bumpmap_match_public_sample(observation.id, observation.feature, observation.geometry) sample;
    RETURN NULL;
END;
$$;
