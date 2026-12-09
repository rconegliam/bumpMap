import argparse
import csv
import gzip
import io
from pathlib import Path

from build_snapshot import NamedWays, digest, ewkt, load_areas, write_snapshot


CAPITALS = (
    ("AC", "12", "Acre", "1200401", "Rio Branco"),
    ("AL", "27", "Alagoas", "2704302", "Maceió"),
    ("AP", "16", "Amapá", "1600303", "Macapá"),
    ("AM", "13", "Amazonas", "1302603", "Manaus"),
    ("BA", "29", "Bahia", "2927408", "Salvador"),
    ("CE", "23", "Ceará", "2304400", "Fortaleza"),
    ("DF", "53", "Distrito Federal", "5300108", "Brasília"),
    ("ES", "32", "Espírito Santo", "3205309", "Vitória"),
    ("GO", "52", "Goiás", "5208707", "Goiânia"),
    ("MA", "21", "Maranhão", "2111300", "São Luís"),
    ("MT", "51", "Mato Grosso", "5103403", "Cuiabá"),
    ("MS", "50", "Mato Grosso do Sul", "5002704", "Campo Grande"),
    ("MG", "31", "Minas Gerais", "3106200", "Belo Horizonte"),
    ("PA", "15", "Pará", "1501402", "Belém"),
    ("PB", "25", "Paraíba", "2507507", "João Pessoa"),
    ("PR", "41", "Paraná", "4106902", "Curitiba"),
    ("PE", "26", "Pernambuco", "2611606", "Recife"),
    ("PI", "22", "Piauí", "2211001", "Teresina"),
    ("RJ", "33", "Rio de Janeiro", "3304557", "Rio de Janeiro"),
    ("RN", "24", "Rio Grande do Norte", "2408102", "Natal"),
    ("RS", "43", "Rio Grande do Sul", "4314902", "Porto Alegre"),
    ("RO", "11", "Rondônia", "1100205", "Porto Velho"),
    ("RR", "14", "Roraima", "1400100", "Boa Vista"),
    ("SC", "42", "Santa Catarina", "4205407", "Florianópolis"),
    ("SE", "28", "Sergipe", "2800308", "Aracaju"),
    ("TO", "17", "Tocantins", "1721000", "Palmas"),
)


class SnapshotWays(NamedWays):
    def __init__(self, cities, writer):
        super().__init__(cities)
        self.writer = writer
        self.count = 0

    def add_row(self, way_id, name, geom):
        self.writer.writerow((f"osm-way-{way_id}", name, ewkt(geom)))
        self.count += 1


def main():
    parser = argparse.ArgumentParser(description="Build an offline IBGE/OSM capitals snapshot")
    parser.add_argument("--cache-dir", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--osm-pbf", type=Path, required=True)
    parser.add_argument("--version", type=int, required=True)
    parser.add_argument("--all-roads", action="store_true", help="Export all eligible ways for sizing only")
    args = parser.parse_args()
    args.cache_dir.mkdir(parents=True, exist_ok=True)
    args.output_dir.mkdir(parents=True, exist_ok=True)

    areas = []
    for uf, state_code, state_name, city_code, city_name in CAPITALS:
        state_id = f"BR-{uf}"
        areas.extend((
            (state_id, "state", state_name, "BR", "estados", state_code),
            (f"{state_id}-{city_code}", "city", city_name, state_id, "municipios", city_code),
        ))
    rows = load_areas(args.cache_dir, areas) if not args.all_roads else []
    cities = {key: geom for key, level, _, _, geom in rows if level == "city"}
    print(f"{args.osm_pbf.name} sha256:{digest(args.osm_pbf)}", flush=True)

    street_name = "brazil-street-ways-sizing.csv.gz" if args.all_roads else f"v{args.version}-street-ways.csv.gz"
    path = args.output_dir / street_name
    with path.open("wb") as file:
        with gzip.GzipFile(filename="", fileobj=file, mode="wb", mtime=0) as compressed:
            with io.TextIOWrapper(compressed, encoding="utf-8", newline="") as output:
                ways = SnapshotWays(cities, csv.writer(output))
                ways.apply_file(str(args.osm_pbf), locations=True, idx="flex_mem")
    if not ways.count or not all(ways.counts.values()):
        raise ValueError(f"Source does not cover all requested areas: {ways.counts}")
    print(f"{ways.count:,} distinct OSM ways; ways intersecting each city: {ways.counts}")
    print(f"{ways.incomplete:,} incomplete named routable ways skipped")
    print(f"{path.name}: {path.stat().st_size:,} bytes, sha256:{digest(path)}")

    if rows:
        write_snapshot(
            args.output_dir / f"v{args.version}-admin-areas.csv.gz",
            ((key, level, name, parent, ewkt(geom)) for key, level, name, parent, geom in rows),
        )


if __name__ == "__main__":
    main()
