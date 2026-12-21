import csv
import gzip
import json
import os
import tempfile
import unittest
from pathlib import Path
from uuid import uuid4
from xml.etree.ElementTree import Element, SubElement, ElementTree

import psycopg
import shapely
from psycopg import sql
from psycopg.types.json import Jsonb
from shapely.geometry import Polygon

from build_national_snapshot import (
    ADMIN_FILE, FORMAT_VERSION, WAYS_FILE, admin_geometry, open_csv, source_details, verify_osm_md5, write_ways,
)
from import_national_snapshot import load_snapshot, rematch, verified_release


REGIONS = (
    ("BR-RR", "Roraima", "1400456", "Pacaraima", -61.15, 4.48),
    ("BR-SE", "Sergipe", "2804805", "Nossa Senhora do Socorro", -37.13, -10.87),
    ("BR-MT", "Mato Grosso", "5101837", "Boa Esperança do Norte", -55.25, -13.51),
    ("BR-SP", "São Paulo", "3504008", "Assis", -50.41, -22.66),
    ("BR-SC", "Santa Catarina", "4216602", "São José", -48.63, -27.61),
)
MIGRATIONS = Path(__file__).resolve().parents[1] / "src/main/resources/db/migration"


def linestring(lon, lat):
    return f"LINESTRING({lon} {lat}, {lon + 0.001} {lat})"


def polygon(lon, lat):
    east, north, west, south = lon + .01, lat + .01, lon - .01, lat - .01
    return f"SRID=4674;MULTIPOLYGON((({west} {south},{east} {south},{east} {north},{west} {north},{west} {south})))"


def create_snapshot(directory):
    osm = Element("osm", {"version": "0.6"})
    roads = (
        {"highway": "track"},
        {"highway": "primary", "ref": "BR-101"},
        {"highway": "unclassified", "name": "Estrada, Rural", "ref": "MT-001"},
        {"highway": "residential", "name": "Rua existente"},
        {"highway": "service", "access": "private", "motorcar": "yes"},
        {"highway": "track", "access": "private"},
        {"highway": "service", "area": "yes"},
        {"highway": "footway"},
        {"highway": "track", "motor_vehicle": "agricultural"},
    )
    for index, _ in enumerate(roads):
        _, _, _, _, lon, lat = REGIONS[index % len(REGIONS)]
        for offset in (0, 1):
            SubElement(osm, "node", id=str(index * 2 + offset + 1),
                       lat=str(lat), lon=str(lon + offset * .001), version="1")
    for index, tags in enumerate(roads):
        way = SubElement(osm, "way", id=str(9700000001 + index), version="1")
        for offset in (0, 1):
            SubElement(way, "nd", ref=str(index * 2 + offset + 1))
        for key, value in tags.items():
            SubElement(way, "tag", k=key, v=value)
    raw = directory / "fixture.osm"
    ElementTree(osm).write(raw, encoding="utf-8", xml_declaration=True)
    with (directory / ADMIN_FILE).open("wb") as output, open_csv(output) as stream:
        writer = csv.writer(stream)
        writer.writerow(("BR", "country", "Brasil", "", polygon(-50, -20)))
        for state, name, code, city, lon, lat in REGIONS:
            writer.writerow((state, "state", name, "BR", polygon(lon, lat)))
            writer.writerow((f"{state}-{code}", "city", city, state, polygon(lon, lat)))
    ways = write_ways(raw, directory / WAYS_FILE)
    manifest = {"format": FORMAT_VERSION, "release": "fixture", "files": {
        ADMIN_FILE: {"rows": 1 + 2 * len(REGIONS), **source_details(directory / ADMIN_FILE)},
        WAYS_FILE: {**ways, **source_details(directory / WAYS_FILE)},
    }}
    (directory / "manifest.json").write_text(json.dumps(manifest))
    return manifest


class NationalSnapshotTest(unittest.TestCase):
    def test_preserves_small_ibge_polygon_components_at_full_precision(self):
        source = Polygon([(0, 0), (1e-8, 0), (1e-8, 1e-8), (0, 0)])
        boundary = shapely.from_wkb(admin_geometry(source))
        self.assertTrue(boundary.is_valid)
        self.assertEqual(4674, shapely.get_srid(boundary))
        self.assertEqual(source.area, boundary.area)

    def test_verifies_provider_md5(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "fixture.osm"
            path.write_bytes(b"")
            verify_osm_md5(path, "d41d8cd98f00b204e9800998ecf8427e")
            with self.assertRaisesRegex(ValueError, "MD5"):
                verify_osm_md5(path, "0" * 32)

    def test_builds_unnamed_roads_and_preserves_route_refs(self):
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            manifest = create_snapshot(directory)
            self.assertEqual(manifest, verified_release(directory))
            self.assertEqual(5, manifest["files"][WAYS_FILE]["rows"])
            self.assertEqual(2, manifest["files"][WAYS_FILE]["unnamed"])
            with gzip.open(directory / WAYS_FILE, "rt", newline="") as stream:
                self.assertEqual(
                    [("osm-way-9700000001", "", ""), ("osm-way-9700000002", "BR-101", "BR-101"),
                     ("osm-way-9700000003", "Estrada, Rural", "MT-001"),
                     ("osm-way-9700000004", "Rua existente", ""), ("osm-way-9700000005", "", "")],
                    [tuple(row[:3]) for row in csv.reader(stream)],
                )
            with (directory / WAYS_FILE).open("ab") as corrupt:
                corrupt.write(b"corrupt")
            with self.assertRaisesRegex(ValueError, "checksum"):
                verified_release(directory)


@unittest.skipUnless(os.environ.get("PGDATABASE"), "set PGDATABASE to an isolated local PostGIS database")
class NationalImportTest(unittest.TestCase):
    def setUp(self):
        self.connection = psycopg.connect(autocommit=True)
        self.addCleanup(self.connection.close)
        self.connection.execute("CREATE EXTENSION IF NOT EXISTS postgis")
        schema = sql.Identifier("national_geography_" + uuid4().hex)
        self.connection.execute(sql.SQL("CREATE SCHEMA {}").format(schema))
        self.addCleanup(self.connection.execute, sql.SQL("DROP SCHEMA {} CASCADE").format(schema))
        self.connection.execute(sql.SQL("SET search_path = {}, public").format(schema))
        with self.connection.transaction():
            for version in (1, 5, 8, 9, 10, 11, 12, 13, 14, 15, 17, 19):
                self.connection.execute(next(MIGRATIONS.glob(f"V{version}__*.sql")).read_text())
            self.connection.execute((MIGRATIONS.parent / "observation-places.sql").read_text())

    def observation(self, lon, lat, trip=None, speed=50):
        obs = uuid4()
        props = {"recording_id": str(trip or uuid4()), "kind": "segment",
                 "speed_kmh": speed, "score": 85, "potholes": 0, "speed_bumps": 0}
        self.connection.execute("""
            INSERT INTO road_observations (id, feature, geometry)
            VALUES (%s, %s, ST_GeomFromText(%s, 4326))
        """, (obs, Jsonb({"properties": props}), linestring(lon, lat)))
        return obs

    def test_import_and_rematch_keep_existing_and_held_observations(self):
        _, _, _, _, lon, lat = REGIONS[3]
        self.connection.execute("""
            INSERT INTO map_street_ways (id, name, geom)
            VALUES ('osm-way-9700000004', 'Preserved name', ST_GeomFromText(%s, 4326))
        """, (linestring(lon, lat + .005),))
        existing = self.observation(lon, lat + .005)
        previous_features = self.connection.execute("SELECT * FROM public_map_features").fetchall()
        self.assertTrue(previous_features)
        unmatched = [self.observation(lon, lat) for _, _, _, _, lon, lat in REGIONS]
        _, _, _, _, lon, lat = REGIONS[0]
        held = uuid4()
        withheld = [self.observation(lon, lat, held, speed) for speed in (210, 220, 50)]
        withheld += [self.observation(lon, lat, speed=230), self.observation(lon, lat + .003)]
        before = self.connection.execute("SELECT * FROM road_observations ORDER BY id").fetchall()
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            manifest = create_snapshot(directory)
            load_snapshot(self.connection, directory, manifest, road_batch_size=2)
            rematch(self.connection, batch_size=2)
            self.connection.execute("DROP TABLE national_admin_batch, national_way_batch")
            load_snapshot(self.connection, directory, manifest, road_batch_size=2)
            rematch(self.connection, batch_size=2)

        self.assertEqual(before, self.connection.execute("SELECT * FROM road_observations ORDER BY id").fetchall())
        self.assertEqual(previous_features, self.connection.execute(
            "SELECT * FROM public_map_features WHERE road_id = 'osm-way-9700000004'"
        ).fetchall())
        self.assertEqual({existing, *unmatched[:3], unmatched[4]}, {row[0] for row in self.connection.execute(
            "SELECT observation_id FROM public_map_samples"
        )})
        self.assertFalse(self.connection.execute(
            "SELECT 1 FROM public_map_samples WHERE observation_id = ANY(%s)", (withheld,)
        ).fetchall())
        # Measurements received before the import get their city and street too.
        named_streets = {1: "osm-way-9700000002", 2: "osm-way-9700000003"}
        self.assertEqual(
            [(None, state, f"{state}-{code}", named_streets.get(index))
             for index, (state, _, code, _, _, _) in enumerate(REGIONS)],
            [self.connection.execute("""
                SELECT country_id, state_id, city_id, street_id
                FROM observation_places WHERE observation_id = %s
            """, (observation,)).fetchone() for observation in unmatched],
        )
        self.assertEqual(("Preserved name", linestring(REGIONS[3][4], REGIONS[3][5] + .005).replace(", ", ",")),
                         self.connection.execute("""
            SELECT name, ST_AsText(geom) FROM map_street_ways WHERE id = 'osm-way-9700000004'
        """).fetchone())
        self.assertEqual(("Estrada, Rural", "MT-001"), self.connection.execute("""
            SELECT name, ref FROM map_street_ways WHERE id = 'osm-way-9700000003'
        """).fetchone())
        for state, _, code, _, lon, lat in REGIONS:
            self.assertEqual((f"{state}-{code}", state), self.connection.execute("""
                SELECT id, parent_id FROM map_admin_areas
                WHERE level = 'city' AND ST_Covers(geom, ST_SetSRID(ST_MakePoint(%s, %s), 4326))
            """, (lon, lat)).fetchone())
        self.assertFalse(self.connection.execute("""
            SELECT area.id FROM map_admin_areas area LEFT JOIN map_admin_area_parts part ON part.area_id = area.id
            GROUP BY area.id HAVING ABS(ST_Area(area.geom) - COALESCE(SUM(ST_Area(part.geom)), 0)) > 1e-12
        """).fetchall())


if __name__ == "__main__":
    unittest.main()
