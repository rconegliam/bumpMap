-- V20 (run by db.migration.V20__observation_places). Uploads wait while it runs,
-- so the backfill and the insert trigger see the same measurements.
LOCK TABLE road_observations IN SHARE ROW EXCLUSIVE MODE;

-- IBGE outlines have up to 560,000 vertices, so finding the area around a point
-- by testing whole outlines is too slow. map_admin_areas stays the source of
-- truth; a trigger keeps these small, indexed pieces in step with it.
CREATE TABLE map_admin_area_parts (
    area_id text NOT NULL REFERENCES map_admin_areas (id) ON DELETE CASCADE,
    level text NOT NULL,
    geom geometry(Geometry, 4326) NOT NULL
);

CREATE FUNCTION bumpmap_split_admin_area() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM map_admin_area_parts WHERE area_id = NEW.id;
    INSERT INTO map_admin_area_parts (area_id, level, geom)
    SELECT NEW.id, NEW.level, ST_Subdivide(NEW.geom, 255);
    RETURN NULL;
END;
$$;

INSERT INTO map_admin_area_parts (area_id, level, geom)
SELECT id, level, ST_Subdivide(geom, 255) FROM map_admin_areas;

-- One index per level: a shared one mixes a country's pieces with thousands of cities'.
CREATE INDEX map_admin_area_parts_country_idx ON map_admin_area_parts USING gist (geom) WHERE level = 'country';
CREATE INDEX map_admin_area_parts_state_idx ON map_admin_area_parts USING gist (geom) WHERE level = 'state';
CREATE INDEX map_admin_area_parts_city_idx ON map_admin_area_parts USING gist (geom) WHERE level = 'city';
CREATE INDEX map_admin_area_parts_area_idx ON map_admin_area_parts (area_id);

CREATE TRIGGER split_admin_area
AFTER INSERT OR UPDATE OF level, geom ON map_admin_areas
FOR EACH ROW EXECUTE FUNCTION bumpmap_split_admin_area();

ANALYZE map_admin_area_parts;

-- Where each measured segment is: the areas around its midpoint and the nearest
-- named street within 25 m in the same city. Finding these takes about a
-- millisecond per segment, so statistics read them instead of searching again.
CREATE TABLE observation_places (
    observation_id uuid PRIMARY KEY REFERENCES road_observations (id) ON DELETE CASCADE,
    country_id text,
    state_id text,
    city_id text,
    street_id text
);

CREATE FUNCTION bumpmap_locate_observation(observation_geometry geometry)
RETURNS TABLE (country_id text, state_id text, city_id text, street_id text) LANGUAGE sql STABLE AS $$
    SELECT (SELECT part.area_id FROM map_admin_area_parts part
            WHERE part.level = 'country' AND ST_Covers(part.geom, midpoint.geom)
            ORDER BY part.area_id COLLATE "C" LIMIT 1),
           (SELECT part.area_id FROM map_admin_area_parts part
            WHERE part.level = 'state' AND ST_Covers(part.geom, midpoint.geom)
            ORDER BY part.area_id COLLATE "C" LIMIT 1),
           city.area_id,
           street.id
    FROM (SELECT ST_LineInterpolatePoint(observation_geometry, 0.5) AS geom
          WHERE ST_GeometryType(observation_geometry) = 'ST_LineString' OFFSET 0) midpoint
    LEFT JOIN LATERAL (
        SELECT part.area_id FROM map_admin_area_parts part
        WHERE part.level = 'city' AND ST_Covers(part.geom, midpoint.geom)
        ORDER BY part.area_id COLLATE "C" LIMIT 1
    ) city ON true
    LEFT JOIN LATERAL (
        -- OFFSET 0 keeps the 25 m geography index scan separate from the city check.
        SELECT nearby.id
        FROM (
            SELECT way.id, way.name, way.geom FROM map_street_ways way
            WHERE ST_DWithin(way.geom::geography, midpoint.geom::geography, 25)
            OFFSET 0
        ) nearby
        WHERE btrim(nearby.name) <> ''
          AND EXISTS (
              SELECT 1 FROM map_admin_area_parts part
              WHERE part.area_id = city.area_id AND part.level = 'city' AND ST_Intersects(part.geom, nearby.geom)
          )
        ORDER BY ST_Distance(nearby.geom::geography, midpoint.geom::geography), nearby.id COLLATE "C"
        LIMIT 1
    ) street ON true
$$;

CREATE FUNCTION bumpmap_locate_inserted_observations() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO observation_places
    SELECT observation.id, place.* FROM inserted_observations observation
    CROSS JOIN LATERAL bumpmap_locate_observation(observation.geometry) place;
    RETURN NULL;
END;
$$;

INSERT INTO observation_places
SELECT observation.id, place.* FROM road_observations observation
CROSS JOIN LATERAL bumpmap_locate_observation(observation.geometry) place;

CREATE INDEX observation_places_city_idx ON observation_places (city_id);
CREATE INDEX observation_places_state_idx ON observation_places (state_id);

CREATE TRIGGER locate_inserted_observations
AFTER INSERT ON road_observations
REFERENCING NEW TABLE AS inserted_observations
FOR EACH STATEMENT EXECUTE FUNCTION bumpmap_locate_inserted_observations();

ANALYZE observation_places;
