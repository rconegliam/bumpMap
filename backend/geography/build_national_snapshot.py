import argparse
import csv
import gzip
import hashlib
import io
import json
import tempfile
from pathlib import Path
from zipfile import ZipFile

import osmium
import shapefile
import shapely
from shapely.geometry import LineString, MultiPolygon, shape

from build_snapshot import HIGHWAYS, digest, ewkt


FORMAT_VERSION = 1
ADMIN_FILE = "admin-areas.csv.gz"
WAYS_FILE = "street-ways.csv.gz"
OPERATIONAL_AREAS = {"4300001", "4300002"}


def source_details(path):
    return {"bytes": path.stat().st_size, "sha256": digest(path)}


def verify_osm_md5(path, expected):
    checksum = hashlib.md5(usedforsecurity=False)
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            checksum.update(block)
    if checksum.hexdigest() != expected:
        raise ValueError(f"Source MD5 mismatch: {path.name}")


def verified_sources(paths, checksum_file):
    expected = {}
    for line in checksum_file.read_text().splitlines():
        checksum, name = line.split(maxsplit=1)
        expected[name.lstrip("*")] = checksum
    sources = {path.name: source_details(path) for path in paths}
    for name, details in sources.items():
        if details["sha256"] != expected.get(name):
            raise ValueError(f"Source SHA-256 mismatch: {name}")
    return sources


def admin_geometry(source):
    geom = shape(source.__geo_interface__)
    if not geom.is_valid:
        geom = shapely.make_valid(geom, method="structure", keep_collapsed=False)
    if geom.geom_type == "Polygon":
        geom = MultiPolygon([geom])
    if geom.geom_type != "MultiPolygon" or geom.is_empty or not geom.is_valid:
        raise ValueError("Invalid IBGE boundary")
    return shapely.to_wkb(shapely.set_srid(geom, 4674), hex=True, byte_order=1, include_srid=True)


def ibge_features(path):
    with ZipFile(path) as archive:
        projection = archive.read(path.with_suffix(".prj").name).decode("ascii")
        if not projection.startswith('GEOGCS["GCS_SIRGAS_2000"'):
            raise ValueError(f"Expected geographic SIRGAS 2000 in {path.name}")
    with shapefile.Reader(str(path), encoding="utf-8") as reader:
        yield from reader.iterShapeRecords()


def admin_rows(country_zip, states_zip, cities_zip, expected_cities):
    country, = ibge_features(country_zip)
    if country.record["Pais"] != "Brasil":
        raise ValueError("Expected the Brazilian country boundary")
    yield "BR", "country", "Brasil", "", admin_geometry(country.shape)
    states = {}
    for feature in ibge_features(states_zip):
        record = feature.record
        code, uf = record["CD_UF"], record["SIGLA_UF"]
        if code in states or uf in states.values():
            raise ValueError(f"Duplicate state: {code}/{uf}")
        states[code] = uf
        yield f"BR-{uf}", "state", record["NM_UF"], "BR", admin_geometry(feature.shape)
    if len(states) != 27:
        raise ValueError(f"Expected 27 federative units, got {len(states)}")
    cities = set()
    for feature in ibge_features(cities_zip):
        record = feature.record
        code, state, uf = record["CD_MUN"], record["CD_UF"], record["SIGLA_UF"]
        if code in OPERATIONAL_AREAS:
            continue
        if (len(code) != 7 or not code.isascii() or not code.isdigit()
                or not code.startswith(state) or states.get(state) != uf or code in cities):
            raise ValueError(f"Unexpected IBGE municipality code or hierarchy: {code}/{state}/{uf}")
        cities.add(code)
        yield f"BR-{uf}-{code}", "city", record["NM_MUN"], f"BR-{uf}", admin_geometry(feature.shape)
    if len(cities) != expected_cities:
        raise ValueError(f"Expected {expected_cities} municipalities/equivalents, got {len(cities)}")


def open_csv(path):
    return io.TextIOWrapper(
        gzip.GzipFile(filename="", fileobj=path, mode="wb", compresslevel=3, mtime=0),
        encoding="utf-8", newline="",
    )


def write_admin(output, boundaries, expected_cities):
    with output.open("wb") as raw, open_csv(raw) as compressed:
        csv.writer(compressed).writerows(admin_rows(*boundaries, expected_cities))


class MotorWays(osmium.SimpleHandler):
    def __init__(self, writer):
        super().__init__()
        self.writer = writer
        self.count = self.incomplete = self.invalid = self.unnamed = self.with_ref = 0

    def way(self, way):
        if (way.tags.get("highway") not in HIGHWAYS or way.tags.get("area") == "yes"
                or len(way.nodes) < 2):
            return
        access = next(
            (way.tags[key] for key in ("motorcar", "motor_vehicle", "vehicle", "access") if key in way.tags),
            None,
        )
        if access in {"no", "private", "customers", "permit", "agricultural", "forestry", "delivery",
                      "emergency", "military"}:
            return
        if not all(node.location.valid() for node in way.nodes):
            self.incomplete += 1
            return
        geom = LineString([(node.lon, node.lat) for node in way.nodes])
        if not geom.is_valid:
            self.invalid += 1
            return
        name, ref = (way.tags.get(key, "").strip() for key in ("name", "ref"))
        self.writer.writerow((f"osm-way-{way.id}", name or ref, ref, ewkt(geom)))
        self.count += 1
        self.unnamed += not (name or ref)
        self.with_ref += bool(ref)


def write_ways(pbf, output):
    with osmium.io.Reader(str(pbf)) as reader:
        header = reader.header()
        replication = {
            key: header.get(f"osmosis_replication_{key}")
            for key in ("sequence_number", "timestamp", "base_url")
        }
    with tempfile.TemporaryDirectory(dir=output.parent) as directory:
        with output.open("wb") as raw, open_csv(raw) as compressed:
            ways = MotorWays(csv.writer(compressed))
            ways.apply_file(str(pbf), locations=True, idx=f"sparse_file_array,{directory}/nodes")
    return {
        "rows": ways.count, "road_refs": ways.with_ref, "unnamed": ways.unnamed,
        "incomplete": ways.incomplete, "invalid": ways.invalid, "replication": replication,
    }


def main():
    parser = argparse.ArgumentParser(description="Build an offline OSM and IBGE geography release")
    parser.add_argument("--release", required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--sha256-file", type=Path, required=True)
    parser.add_argument("--osm-pbf", type=Path, required=True)
    parser.add_argument("--osm-md5", help="Pinned provider MD5 for the OSM extract (in addition to SHA-256)")
    parser.add_argument("--ibge-dir", type=Path, required=True)
    parser.add_argument("--ibge-year", type=int, default=2025)
    parser.add_argument("--expected-cities", type=int, default=5571)
    args = parser.parse_args()
    boundaries = [args.ibge_dir / f"BR_{kind}_{args.ibge_year}.zip" for kind in ("Pais", "UF", "Municipios")]
    if args.osm_md5:
        verify_osm_md5(args.osm_pbf, args.osm_md5)
    sources = verified_sources([args.osm_pbf, *boundaries], args.sha256_file)
    args.output_dir.mkdir()
    admin, roads = (args.output_dir / name for name in (ADMIN_FILE, WAYS_FILE))
    write_admin(admin, boundaries, args.expected_cities)
    ways = write_ways(args.osm_pbf, roads)
    if ways["rows"] == 0:
        raise ValueError("No motor vehicle ways in source")
    manifest = {
        "format": FORMAT_VERSION, "release": args.release, "ibge_year": args.ibge_year,
        "sources": sources, "files": {
            ADMIN_FILE: {"rows": args.expected_cities + 28, **source_details(admin)},
            WAYS_FILE: {**ways, **source_details(roads)},
        },
    }
    summary = json.dumps(manifest, indent=2, sort_keys=True)
    (args.output_dir / "manifest.json").write_text(summary + "\n", encoding="utf-8")
    print(summary)


if __name__ == "__main__":
    main()
