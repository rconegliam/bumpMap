import argparse
import csv
import gzip
import json
from itertools import islice
from pathlib import Path

import psycopg

from build_national_snapshot import ADMIN_FILE, FORMAT_VERSION, WAYS_FILE, source_details


ADMIN_INSERT = """
    INSERT INTO map_admin_areas (id, level, name, parent_id, geom)
    SELECT id, level, name, NULLIF(parent_id, ''), ST_Transform(geom, 4326)
    FROM national_admin_batch
    ON CONFLICT (id) DO UPDATE
    SET level = EXCLUDED.level, name = EXCLUDED.name, parent_id = EXCLUDED.parent_id, geom = EXCLUDED.geom
    WHERE (map_admin_areas.level, map_admin_areas.name, map_admin_areas.parent_id, map_admin_areas.geom)
       IS DISTINCT FROM (EXCLUDED.level, EXCLUDED.name, EXCLUDED.parent_id, EXCLUDED.geom)
"""
WAY_INSERT = """
    INSERT INTO map_street_ways (id, name, ref, geom)
    SELECT id, name, NULLIF(ref, ''), geom FROM national_way_batch
    ON CONFLICT (id) DO NOTHING
"""
WAY_REF_UPDATE = """
    UPDATE map_street_ways way SET ref = batch.ref
    FROM national_way_batch batch
    WHERE way.id = batch.id AND way.ref IS NULL AND batch.ref <> ''
"""
BATCH_CANDIDATES = """
    SELECT observation.id, (observation.feature->'properties'->>'recording_id')::uuid
    FROM road_observations observation
    WHERE observation.id = ANY(%s)
      AND observation.feature->'properties'->>'recording_id' IS NOT NULL
      AND NOT EXISTS (
          SELECT 1 FROM public_map_samples sample WHERE sample.observation_id = observation.id
      )
"""
LOCK_RECORDINGS = """
    SELECT pg_advisory_xact_lock(hashtextextended(recording_id::text, 0))
    FROM unnest(%s::uuid[]) AS recordings(recording_id) ORDER BY recording_id
"""
REMATCH = """
    INSERT INTO public_map_samples
    SELECT sample.*
    FROM road_observations observation
    CROSS JOIN LATERAL bumpmap_match_public_sample(
        observation.id, observation.feature, observation.geometry
    ) sample
    WHERE observation.id = ANY(%s)
      AND NOT EXISTS (
          SELECT 1 FROM public_map_samples existing WHERE existing.observation_id = observation.id
      )
    ON CONFLICT (observation_id) DO NOTHING
"""


RELOCATE = """
    INSERT INTO observation_places
    SELECT observation.id, place.* FROM road_observations observation
    CROSS JOIN LATERAL bumpmap_locate_observation(observation.geometry) place
    WHERE observation.id = ANY(%s)
    ON CONFLICT (observation_id) DO UPDATE
    SET country_id = EXCLUDED.country_id, state_id = EXCLUDED.state_id,
        city_id = EXCLUDED.city_id, street_id = EXCLUDED.street_id
    WHERE (observation_places.country_id, observation_places.state_id,
           observation_places.city_id, observation_places.street_id)
       IS DISTINCT FROM (EXCLUDED.country_id, EXCLUDED.state_id, EXCLUDED.city_id, EXCLUDED.street_id)
"""


def verified_release(directory):
    manifest = json.loads((directory / "manifest.json").read_text(encoding="utf-8"))
    if manifest["format"] != FORMAT_VERSION:
        raise ValueError(f"Unsupported snapshot format: {manifest['format']}")
    for filename in (ADMIN_FILE, WAYS_FILE):
        details = manifest["files"][filename]
        if details["rows"] < 1 or any(details[key] != value
                                    for key, value in source_details(directory / filename).items()):
            raise ValueError(f"Unexpected snapshot count, size or checksum: {filename}")
    return manifest


def load_batches(connection, path, expected_rows, batch_size, table, insert, after=None):
    count = changed = enriched = 0
    with gzip.open(path, "rt", encoding="utf-8", newline="") as source:
        rows = csv.reader(source)
        while (batch := list(islice(rows, batch_size))):
            with connection.transaction():
                with connection.cursor().copy(f"COPY {table} FROM STDIN") as copy:
                    for row in batch:
                        copy.write_row(row)
                # Without statistics, every batch may scan the whole target table.
                connection.execute(f"ANALYZE {table}")
                changed += connection.execute(insert).rowcount
                if after:
                    enriched += connection.execute(after).rowcount
            count += len(batch)
            if count % (batch_size * 100) == 0:
                print(f"{path.name}: processed {count:,} rows", flush=True)
    if count != expected_rows:
        raise ValueError(f"{path.name}: expected {expected_rows} rows, got {count}")
    print(f"{path.name}: processed {count:,} rows, changed {changed:,}, enriched {enriched:,}", flush=True)


def load_snapshot(connection, directory, manifest, road_batch_size):
    connection.execute("SELECT ref FROM map_street_ways LIMIT 0")
    connection.execute("""
        CREATE TEMP TABLE national_admin_batch (
            id text PRIMARY KEY, level text NOT NULL, name text NOT NULL, parent_id text,
            geom geometry(MultiPolygon, 4674) NOT NULL
        ) ON COMMIT DELETE ROWS
    """)
    connection.execute("""
        CREATE TEMP TABLE national_way_batch (
            id text PRIMARY KEY, name text NOT NULL, ref text,
            geom geometry(LineString, 4326) NOT NULL
        ) ON COMMIT DELETE ROWS
    """)
    csv.field_size_limit(64 * 1024 * 1024)
    rows = {name: manifest["files"][name]["rows"] for name in (ADMIN_FILE, WAYS_FILE)}
    load_batches(connection, directory / ADMIN_FILE, rows[ADMIN_FILE], 32, "national_admin_batch", ADMIN_INSERT)
    # Indexes grown one batch at a time are several times slower to search.
    connection.execute("REINDEX TABLE CONCURRENTLY map_admin_area_parts")
    connection.execute("ANALYZE map_admin_areas")
    connection.execute("ANALYZE map_admin_area_parts")
    load_batches(connection, directory / WAYS_FILE, rows[WAYS_FILE], road_batch_size,
                 "national_way_batch", WAY_INSERT, WAY_REF_UPDATE)
    connection.execute("ANALYZE map_street_ways")


def rematch(connection, batch_size):
    with connection.transaction():
        # Drain inserts whose trigger might have seen the pre-import road set.
        connection.execute("LOCK TABLE road_observations IN SHARE MODE")
        high = connection.execute("SELECT id FROM road_observations ORDER BY id DESC LIMIT 1").fetchone()
    if high is None:
        print("Rematch: no observations", flush=True)
        return
    prev = None
    scanned = matched = relocated = 0
    while True:
        with connection.transaction():
            if prev is None:
                page = connection.execute("""
                    SELECT id FROM road_observations WHERE id <= %s ORDER BY id LIMIT %s
                """, (high[0], batch_size))
            else:
                page = connection.execute("""
                    SELECT id FROM road_observations WHERE id > %s AND id <= %s ORDER BY id LIMIT %s
                """, (prev, high[0], batch_size))
            ids = [row[0] for row in page]
            if not ids:
                break
            relocated += connection.execute(RELOCATE, (ids,)).rowcount
            candidates = dict(connection.execute(BATCH_CANDIDATES, (ids,)).fetchall())
            if candidates:
                # Same order as uploads. A separate READ COMMITTED match statement sees a concurrent hold.
                connection.execute(LOCK_RECORDINGS, (sorted(set(candidates.values())),))
                matched += connection.execute(REMATCH, (list(candidates),)).rowcount
        prev = ids[-1]
        scanned += len(ids)
        if scanned % (batch_size * 100) == 0:
            print(f"Rematch: scanned {scanned:,}, inserted {matched:,}, relocated {relocated:,}", flush=True)
    print(f"Rematch: completed; scanned {scanned:,}, inserted {matched:,}, relocated {relocated:,}", flush=True)


def run(phase, directory, road_batch_size, observation_batch_size, lock_timeout):
    manifest = verified_release(directory) if phase != "rematch" else None
    with psycopg.connect(autocommit=True, application_name="bumpmap-national-geography") as connection:
        connection.execute("SET SESSION CHARACTERISTICS AS TRANSACTION ISOLATION LEVEL READ COMMITTED")
        connection.execute("SELECT set_config('lock_timeout', %s, false)", (f"{lock_timeout}ms",))
        locked, = connection.execute("SELECT pg_try_advisory_lock(711444, 1)").fetchone()
        if not locked:
            raise RuntimeError("Another geography import or rematch is running")
        if manifest is not None:
            print(f"Importing {manifest['release']}", flush=True)
            load_snapshot(connection, directory, manifest, road_batch_size)
        if phase != "import":
            rematch(connection, observation_batch_size)


def main():
    parser = argparse.ArgumentParser(description="Import a geography snapshot outside API startup (libpq PG* environment)")
    parser.add_argument("--snapshot", type=Path)
    parser.add_argument("--phase", choices=("all", "import", "rematch"), default="all")
    parser.add_argument("--road-batch-size", type=int, default=10_000)
    parser.add_argument("--observation-batch-size", type=int, default=500)
    parser.add_argument("--lock-timeout-ms", type=int, default=3000)
    args = parser.parse_args()
    if args.phase != "rematch" and not args.snapshot:
        parser.error("--snapshot is required for road and boundary import")
    if min(args.road_batch_size, args.observation_batch_size, args.lock_timeout_ms) <= 0:
        parser.error("batch sizes and lock timeout must be positive")
    run(args.phase, args.snapshot, args.road_batch_size, args.observation_batch_size, args.lock_timeout_ms)


if __name__ == "__main__":
    main()
