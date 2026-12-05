CREATE FUNCTION bumpmap_public_event_groups(roads text[], area geometry)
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
          AND (area IS NULL OR EXISTS (
              SELECT 1 FROM road_observations observation
              WHERE observation.id = s.observation_id AND ST_Covers(area, observation.geometry)
          ))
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
        -- Bound the display median to the first two grid points of its group.
        -- Group starts are over 10 m apart, so their 5 m grid ranges cannot overlap.
        position_m := LEAST(sample.position_m, (FLOOR(group_start / 5) + 1) * 5);
        RETURN NEXT;
    END LOOP;
END;
$$;

CREATE OR REPLACE FUNCTION bumpmap_public_event_groups(roads text[])
RETURNS TABLE (road_id text, event_type text, speed double precision,
               position_m double precision, group_id integer)
LANGUAGE sql STABLE AS $$
    SELECT * FROM bumpmap_public_event_groups(roads, NULL::geometry)
$$;
