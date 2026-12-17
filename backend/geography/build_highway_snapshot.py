import argparse
from pathlib import Path

from build_snapshot import NamedWays, ewkt, write_snapshot


HIGHWAYS = {"motorway", "trunk", "primary", "secondary"}
HIGHWAYS |= {f"{highway}_link" for highway in HIGHWAYS}


def main():
    parser = argparse.ArgumentParser(description="Build the São Paulo highway snapshot")
    parser.add_argument("--osm-pbf", type=Path, required=True, help="São Paulo state extract")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    ways = NamedWays({}, highways=HIGHWAYS, allow_ref=True)
    ways.apply_file(str(args.osm_pbf), locations=True)
    if not ways.rows:
        raise ValueError("OSM extract contains no named or numbered highways")
    print(f"{len(ways.rows):,} ways. Incomplete ways skipped: {ways.incomplete:,}")
    write_snapshot(
        args.output,
        ((f"osm-way-{key}", name, ewkt(geom)) for key, name, geom in sorted(ways.rows)),
    )


if __name__ == "__main__":
    main()
