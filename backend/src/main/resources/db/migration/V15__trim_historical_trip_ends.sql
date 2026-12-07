LOCK TABLE road_observations IN SHARE ROW EXCLUSIVE MODE;

WITH recorded AS MATERIALIZED (
    SELECT id, geometry, feature->'properties'->>'recording_id' AS trip,
           feature->'properties'->>'kind' AS kind,
           CASE WHEN feature->'properties'->>'start_ns' ~ '^[0-9]{1,19}$'
                THEN (feature->'properties'->>'start_ns')::numeric END AS start_ns,
           CASE WHEN feature->'properties'->>'end_ns' ~ '^[0-9]{1,19}$'
                THEN (feature->'properties'->>'end_ns')::numeric END AS end_ns,
           CASE WHEN feature->'properties'->>'t_ns' ~ '^[0-9]{1,19}$'
                THEN (feature->'properties'->>'t_ns')::numeric END AS event_ns
    FROM road_observations
    WHERE feature->'properties'->>'recording_id' IS NOT NULL
), segments AS (
    SELECT *, lag(end_ns) OVER trip_order AS previous_end,
           ST_Length(geometry::geography) AS length
    FROM recorded WHERE kind = 'segment'
    WINDOW trip_order AS (PARTITION BY trip ORDER BY start_ns, end_ns, id)
), measured AS (
    SELECT *, bool_and(start_ns IS NOT NULL AND end_ns IS NOT NULL AND end_ns > start_ns
                       AND length > 0 AND (previous_end IS NULL OR previous_end <= start_ns))
                  OVER (PARTITION BY trip) AS ordered,
           sum(length) OVER (PARTITION BY trip ORDER BY start_ns, end_ns, id
                             ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS before_m,
           sum(length) OVER (PARTITION BY trip ORDER BY start_ns, end_ns, id
                             ROWS BETWEEN 1 FOLLOWING AND UNBOUNDED FOLLOWING) AS after_m
    FROM segments
), interior AS MATERIALIZED (
    SELECT id, trip, start_ns, end_ns, geometry FROM measured
    WHERE ordered AND before_m >= 200 AND after_m >= 200
), keep AS (
    SELECT id FROM interior
    UNION ALL
    SELECT event.id FROM recorded event WHERE event.kind = 'event'
    AND EXISTS (
        SELECT 1 FROM interior
        WHERE interior.trip = event.trip AND event.event_ns > interior.start_ns
          AND event.event_ns < interior.end_ns
          AND ST_DWithin(event.geometry::geography, interior.geometry::geography, 18)
    )
)
-- Cascade removes samples and their delete trigger rebuilds the affected map features.
DELETE FROM road_observations
WHERE id IN (SELECT id FROM recorded EXCEPT SELECT id FROM keep);
