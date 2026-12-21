# Offline geography

The backend packages a frozen baseline PostGIS lookup dataset. Flyway creates the
tables and indexes in V5 and imports the bundled gzip snapshots in V6.
The existing `migrate(pool)` call in `Application.kt` is the bootstrap: on
Railway, start the API normally (`/app/bin/bumpmap-api` in its image) with
the existing PostGIS connection variables. No additional service, startup
download, API key or observation-time geocoding is needed. Flyway applies
V6 once per database; its transaction and ID-based upserts allow safe replay.

## Nationwide release (on demand)

V19 only adds the nullable OSM `ref` column. It **does not** build, fetch or
import the national dataset during API startup. Deploy the API through V19,
then run the geography job explicitly, with direct access to the same
private PostGIS database. Deploy V20 **before** the import: with nationwide
IBGE outlines, statistics are too slow without the pieces it adds. The job does not deploy or update the routing graph.

- **Roads:** the [OSM France Brazil extract](https://download.openstreetmap.fr/extracts/south-america/)
  (release `br-20261221-ibge2025`: sequence 7424028, `2026-12-21T01:28:32Z`;
  the earlier `br-20261211-ibge2025` used sequence 7409842). Whole ways use their OSM IDs,
  including unnamed `track`, `unclassified`, `residential` and `service`
  roads when their access tags allow motor traffic. The builder honors the
  most specific access tag (`motorcar`, `motor_vehicle`, `vehicle`, `access`),
  excludes explicitly restricted ways, highway areas and non-motor-road
  classes, and counts incomplete or invalid ways it skips. It stores the
  way's `ref` separately and uses it as the label if there is no name.
  Ways with neither a name nor a ref have an empty label: they still match
  observations but are not candidates in named-street statistics. It does not
  infer refs from route relations or resolve conditional restrictions.
- **Boundaries:** [IBGE Malha Municipal Digital 2025](https://geoftp.ibge.gov.br/organizacao_do_territorio/malhas_territoriais/malhas_municipais/municipio_2025/Brasil/)
  supplies Brazil, all 27 federative units and 5,571 municipality-level
  entries, including Brasília and Fernando de Noronha. IBGE's two operational
  lake areas (`4300001`, `4300002`) are not classified as cities. PostGIS
  transforms SIRGAS 2000 (EPSG:4674) to WGS 84 (EPSG:4326). The V6/V16
  IDs and parent hierarchy remain stable (`BR` → `BR-<UF>` →
  `BR-<UF>-<IBGE code>`); existing boundaries are refreshed to the same
  IBGE vintage to avoid mixing different boundary datasets.
- **Preservation:** existing road names and geometries are never replaced and
  existing OSM IDs are never deleted. The import can fill a missing ref on
  an existing way. Rematch does not edit observations or reassign existing
  samples. It adds newly matched samples using the existing 35 m matcher and
  eligibility wrapper; the usual trigger refreshes features only for the
  affected roads. Rematch serializes with concurrent uploads for the same
  recording, so held recordings cannot be republished.
- **Attribution:** keep **© [OpenStreetMap contributors](https://www.openstreetmap.org/copyright)**
  visible and distribute the derived roads under the [ODbL](https://opendatacommons.org/licenses/odbl/1-0/).
  Treat road artifacts separately from IBGE boundaries and BumpMap
  observations. Boundary credit: **Fonte: IBGE — Malha Municipal Digital
  2025; adaptação: BumpMap.** The [IBGE data terms](https://biblioteca.ibge.gov.br/visualizacao/livros/liv102268.pdf)
  and attribution below also apply.

### Build and archive the release

From the repo root on a build machine with Python 3.10+, network access and
at least 20 GiB free disk (inputs, outputs and a temporary disk-backed OSM node
index), run the following. Keep the verified inputs, output manifest and
archives **outside git**. The OSM France URL is mutable: if its checksum has
changed, retrieve the exact bytes from your release cache rather than using
the newer file under the old release ID.

```sh
repo="$PWD"
cache="$HOME/bumpmap-geography-national"
release=br-20261221-ibge2025
mkdir -p "$cache"
python3 -m venv "$cache/venv"
"$cache/venv/bin/pip" install -r backend/geography/requirements-national.txt

osm=https://download.openstreetmap.fr/extracts/south-america
ibge=https://geoftp.ibge.gov.br/organizacao_do_territorio/malhas_territoriais/malhas_municipais/municipio_2025/Brasil
curl -fL --retry 2 "$osm/brazil.osm.pbf" -o "$cache/brazil.osm.pbf"
for kind in Pais UF Municipios; do
  curl -fL --retry 2 "$ibge/BR_${kind}_2025.zip" -o "$cache/BR_${kind}_2025.zip"
done
"$cache/venv/bin/python" backend/geography/build_national_snapshot.py \
  --release "$release" --output-dir "$cache/$release" \
  --sha256-file "$repo/backend/geography/br-20261221-source-sha256.txt" \
  --osm-pbf "$cache/brazil.osm.pbf" --osm-md5 c3641b86d82cd9f5d81234d91d2e1628 \
  --ibge-dir "$cache"
```

The builder requires a new output directory and verified SHA-256 inputs.
It writes the OSM replication metadata, input and gzip digests, byte and row
counts, and filter counts in `manifest.json`. Keep this directory together.
Compare it with the [reference manifest](../backend/geography/br-20261221-release.json)
for this release. The [earlier release](../backend/geography/national-2025-release.json)
was built with Python 3.10.12 from the extract in `national-2025-source-sha256.txt`.

The road pass looks up every way's points in a disk-backed node index. With
less than about 6 GiB of free memory, it rereads that index from disk and can
take hours. Filtering the extract first gives the same rows: `osmium
tags-filter brazil.osm.pbf w/highway` keeps only the ways the builder can
select and their points (2.37 GB to 0.91 GB in 70 s on the Unraid server), and
`osmium add-locations-to-ways --ignore-missing-nodes` then stores the
coordinates in the ways. Record the checksums of the original extract.
For a new release, use a new name and lock its inputs in a new checksum file.
[Geofabrik's dated Brazil extracts](https://download.geofabrik.de/south-america/brazil.html)
are an alternative, not interchangeable under the same release name or digest.

### Apply, verify and resume

1. Before applying to a shared system, restore a backup to a disposable
   PostGIS database and test the job there. Record the before/after row counts,
   size/volume headroom (including WAL), upload latency and replica lag.
2. Back up the target, confirm its deployed schema is at least V20, and place
   the release directory and scripts on an authorized worker with a **direct**
   database connection. Use the environment's `PGHOST`, `PGPORT`,
   `PGDATABASE`, `PGUSER` and secure password/TLS configuration as applicable;
   do not make the database public. The importing role needs sufficient
   permissions to write geography/samples, validate matches and analyze the
   tables. For staging or production, use a quiet interval.
3. Run import first, verify geographic coverage, then run rematch:

```sh
"$cache/venv/bin/python" backend/geography/import_national_snapshot.py \
  --phase import --snapshot "$cache/$release"
"$cache/venv/bin/python" backend/geography/import_national_snapshot.py \
  --phase rematch
```

The CLI also supports the combined default, `--snapshot "$cache/$release"`.
It verifies archive contents before applying them and commits progressively
(32 boundaries or 10,000 ways per transaction by default). Regions become
available as batches commit, not all at once. The rematch takes one brief
share lock to drain uploads that may have seen the previous road set,
then scans the observation primary key in pages of 500. Rematch only holds
recording locks within a page. If a database lock takes longer than 3 seconds,
the job exits; lower `--road-batch-size` or `--observation-batch-size` if
needed and rerun the failed phase. Rerunning from the start is safe: committed
upserts and samples are retained, and already matched rows are skipped.
There is no automatic rollback of a partially applied release: use the
prepared backup/restore plan if reverting is necessary.

Sanity checks (from `psql` on the target):

```sql
SELECT level, count(*) FROM map_admin_areas GROUP BY level ORDER BY level;
SELECT count(*) AS ways, count(ref) AS with_ref,
       count(*) FILTER (WHERE name = '') AS unnamed
FROM map_street_ways;
SELECT relname, pg_size_pretty(pg_total_relation_size(oid))
FROM pg_class WHERE oid IN ('map_admin_areas'::regclass, 'map_street_ways'::regclass);
SELECT count(*) AS published_held_samples
FROM public_map_samples JOIN public_map_held_recordings USING (recording_id);
```

Expect at least 5,571 city rows, 27 states and one country, and zero held
samples. Verify point lookups and uploads in a mix of urban and rural areas
across the five regions, and confirm that pre-existing sample IDs still
match their original ways.

### Measured footprint (Unraid, release `br-20261221-ibge2025`)

Measured on a copy of the production database (V20, 18,663 observations) on
the Unraid server while other jobs were running, PostgreSQL 17.5 / PostGIS 3.5:

| Step | Time |
| --- | ---: |
| V20 migration at API start | 5.8 s |
| Boundaries: 5,599 areas, split into 187,554 indexed pieces | 4 min |
| Roads: 6,860,482 rows, 6,286,262 new ways, 54,496 refs | 18 min |
| Rematch: 18,663 observations, 279 newly matched | 13 s |

Public statistics stayed under 0.8 s afterwards. Without V20, with the same
data, country and street statistics timed out after 10 s and the others took
6–10 s. A 500-segment upload took 2.6 s, 0.26 s more than without V20.

### Measured footprint (first release)

The locked France PBF is 2,360,038,515 bytes; the three IBGE ZIPs total
258,536,207 bytes. The France download took 1m42s on the build VM. The
Geofabrik download was much slower on the same VM; it was not needed for
this release. Building the national road archive took about 11m20s,
using a 5.2 GiB disk-backed node index and peaking at 5.5 GiB of resident
memory including mapped file pages. The administrative build took about
1m02s. Archive sizes and counts:

| Archive | Rows | Compressed bytes |
| --- | ---: | ---: |
| `admin-areas.csv.gz` | 5,599 | 334,898,390 |
| `street-ways.csv.gz` | 6,856,172 | 929,997,884 |

Of the selected ways, 4,075,656 have neither a name nor a ref and 287,224
have a ref. The builder skipped 16 incomplete ways.

The **full import** took 8m13s on a local PostgreSQL 17.5 / PostGIS 3.5.2
database upgraded from the V18 baseline. It inserted 6,281,878 new ways,
enriched 54,510 existing refs and kept 240 baseline ways absent from the
new extract. The final road and administrative tables (including indexes
and TOAST) occupied 3,562,405,888 and 367,099,904 bytes respectively.
The cluster generated about 10.6 GB of cumulative WAL during the import;
allow headroom for retained WAL and replicas in addition to table growth.
All 5,599 administrative polygons were valid. The eight-observation
rematch inserted three matches and published zero held samples. These
are local measurements, not a forecast for a shared database or a
multi-driver load test.

In a PostgreSQL 17.5 / PostGIS 3.5.2 clone of the V18 baseline, an
import of **all IBGE boundaries plus a Roraima road sample** took 40s
including checksum validation and an eight-observation rematch. The
2,727,474-byte road archive had 20,267 rows (14,886 new ways plus 924
new refs on existing ways). The local database held 367,124,480 bytes
of administrative data/indexes and 279,060,480 bytes of road data/indexes
after the sample, up from 1,171,456 and 270,172,160 bytes respectively.
All 5,599 imported polygons were valid, and one observation matched
without publishing any held samples. This is a sample import timing,
not a production capacity benchmark.

For local fixture tests with the PostGIS connection variables from
[backend/README.md](../backend/README.md#local-verification):

```sh
"$cache/venv/bin/python" -m unittest discover -s backend/geography -p 'test_national_geography.py' -v
```

## São Paulo highway expansion (V18)

V18 adds major São Paulo roads, including the Castello Branco (SP-280).
It uses the OpenStreetMap `motorway`, `trunk`, `primary` and `secondary`
classes and their links, applying the same access filters as V6. It uses
the road reference where a name is unavailable. Existing way IDs and
matched measurements are kept. The migration tries matching previously
unmatched measurements against the expanded network using the normal
public-map eligibility and 35-metre matching rules.

The snapshot contains 109,775 ways and is 9,503,647 bytes compressed
(SHA-256 `f028907c46bee1ef216d75ff84226d899cdd0d56081d976f212a10168b17f02d`).
The source is the OpenStreetMap France São Paulo extract linked below,
replication sequence 7409849 at `2026-12-11T00:55:29Z` (PBF SHA-256
`f9ea05cb5d51dcaaaa4f8cc9586aa5fb62761c576f7d3cee234fe61f25674a4d`).
The attribution and ODbL terms below also apply to this snapshot.

```sh
python backend/geography/build_highway_snapshot.py \
  --osm-pbf "$cache/sao-paulo.osm.pbf" \
  --output backend/src/main/resources/geography/v18-sp-highways.csv.gz
```

## Capital-city expansion (V16)

V16 adds the 26 Brazilian capitals not in V6 and their 26 federative
units, including Brasília and the Distrito Federal. It retains São Paulo
and Barueri and skips any road or area whose ID already exists. It
does not alter observations or rematch previously unmatched trips.

| V16 input | Rows | Compressed bytes | SHA-256 |
| --- | ---: | ---: | --- |
| `v16-admin-areas.csv.gz` | 52 | 397,504 | `5d90a9663f3ee19e6a1c8f71adc547f3e63a933adb0e0142885ca4efd0bf0004` |
| `v16-street-ways.csv.gz` | 385,308 | 22,827,180 | `588f2335c9148533cb967bac9d267cea3af1b7f863fa36a8791ccb7bf430908c` |

- Boundaries: the IBGE v3 state and municipality endpoints at
  `qualidade=maxima`, retrieved 2026-12-08. The IDs, names and hierarchy
  are defined in `backend/geography/build_capitals_snapshot.py`.
- Roads: [Geofabrik Brazil extract 2026-12-07](https://download.geofabrik.de/south-america/brazil/brazil-261207.osm.pbf)
  (2,112,031,540 bytes; replication sequence 4997, timestamp
  `2026-12-07T21:21:35Z`). The build uses the V6 road filters,
  retains whole ways intersecting a target municipality, and stores
  each selected OSM way ID once. Attribution and licensing below apply
  to both versions.
- The exact input digests are in `backend/geography/v16-source-sha256.txt`.
  For a reproducible rebuild, use input files matching that manifest.
  IBGE's URLs are mutable; a boundary refresh requires a new snapshot
  version if the source bytes change.

Run from the repository root with the geography requirements installed
as shown below. Put the verified raw inputs in a separate cache directory:

```sh
repo="$PWD"
cache="$HOME/bumpmap-geography-v16"
(cd "$cache" && sha256sum -c "$repo/backend/geography/v16-source-sha256.txt")
python backend/geography/build_capitals_snapshot.py \
  --cache-dir "$cache" --osm-pbf "$cache/brazil-261207.osm.pbf" \
  --version 16 --output-dir backend/src/main/resources/geography
```

## Original pilot coverage and attribution

| Table | Coverage | Rows | Compressed snapshot size |
| --- | --- | ---: | ---: |
| `map_admin_areas` | Brasil (`BR`), state of São Paulo (`BR-SP`), Barueri (`BR-SP-3505708`), and municipality of São Paulo (`BR-SP-3550308`) | 4 | 43,513 bytes |
| `map_street_ways` | Named motor-vehicle road candidates intersecting Barueri (2,942) or São Paulo (96,384), deduplicated by OSM way ID | 99,324 | 7,058,113 bytes |

- **Boundaries:** Instituto Brasileiro de Geografia e Estatística (IBGE),
  [API de Malhas Geográficas v3](https://servicodados.ibge.gov.br/api/docs/malhas?versao=3),
  retrieved 2026-11-28 at `qualidade=maxima`, using
  `paises/BR`, `estados/35`, `municipios/3505708` and `municipios/3550308`.
  The API returns generalized boundaries derived from Malha Municipal
  Digital. IBGE's [terms for the MMD and its derivatives](https://biblioteca.ibge.gov.br/visualizacao/livros/liv102268.pdf)
  describe a license compatible with [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
  BumpMap converted the boundaries to MultiPolygons and repaired an
  invalid nested shell in the Brazil geometry. Credit: **Fonte: IBGE —
  Malhas Geográficas; adaptação: BumpMap.**
- **Ways:** **© [OpenStreetMap contributors](https://www.openstreetmap.org/copyright)**,
  [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/).
  The source was the [OpenStreetMap France São Paulo state extract](https://download.openstreetmap.fr/extracts/south-america/brazil/southeast/),
  replication sequence 7390074, timestamp `2026-11-27T01:12:53Z`
  (383,050,531 bytes; verified against the provider's MD5).
  Keep OSM attribution visible when using the road layer; distribute this
  derived street database under the ODbL, including its share-alike terms.
  The street snapshot does not include BumpMap observations or IBGE polygons.

## Spatial lookups and limits

Both tables use SRID 4326 and longitude/latitude coordinates. The
administrative geometry is a `MultiPolygon`; each road is a `LineString`
with ID `osm-way-<OSM way ID>`, not a unique ID for an entire named street.

- Build a point as `ST_SetSRID(ST_MakePoint(lon, lat), 4326)`. Search
  `map_admin_areas` with `ST_Covers(geom, point)` so a point on the
  boundary counts. Prefer city, then state, then country; return no
  administrative match where no polygon covers the point. Resolve ties
  within a level by ID. Parent IDs identify the hierarchy; independently
  generalized boundaries can disagree close to their edges.
- Search for a street with `ST_DWithin(geom::geography, point::geography, radius_m)`
  (metres). Order candidates by `ST_Distance(geom::geography, point::geography)`
  and ID; return no match if there are no candidates within the radius.
  Use the indexed expressions without further wrapping the table geometry.
- In the pilot baseline, OSM ways stay whole when they intersect a pilot city,
  so a few extend past the municipal limits. That baseline excludes unnamed roads, areas,
  explicit no/private motor-vehicle access and non-motor-road highway
  classes. The builder also skips incomplete ways (two in this state
  extract). OSM tagging and proximity cannot guarantee travel permission
  or identify the correct street at a junction or overpass. This is not a
  routing graph: it does not model connectivity, turn restrictions,
  conditional access or live changes.
- Before the national import, outside the covered municipalities and São
  Paulo highway network, a state or country match can still be returned
  without a street. After import, an unmatched road is still possible near
  missing OSM geometry or outside the 35 m radius. Do not invent a city or a street
  for unmatched observations.

## Rebuilding a pilot baseline snapshot

Run from the repository root with Python 3.10+, GEOS supplied by the
pinned Shapely wheel, and network access on the **build workstation**.
Use a new cache for a refresh so the IBGE API is fetched again. Keep the
raw source files if you need to reproduce an exact release: the upstream
URLs are mutable and only the finished snapshot is committed.

```sh
cache="$HOME/bumpmap-geography-refresh"
mkdir -p "$cache"
python3 -m venv "$cache/venv"
"$cache/venv/bin/pip" install -r backend/geography/requirements.txt

source=https://download.openstreetmap.fr/extracts/south-america/brazil/southeast
curl -fL "$source/sao-paulo.osm.pbf.md5" -o "$cache/sao-paulo.osm.pbf.md5"
curl -fL "$source/sao-paulo.osm.pbf" -o "$cache/sao-paulo.osm.pbf"
(cd "$cache" && md5sum -c sao-paulo.osm.pbf.md5)

# Set version to the next available Flyway version, not 6.
version=7
"$cache/venv/bin/python" backend/geography/build_snapshot.py \
  --cache-dir "$cache" --osm-pbf "$cache/sao-paulo.osm.pbf" \
  --version "$version" --output-dir backend/src/main/resources/geography
```

Record the new PBF replication timestamp, source hashes, counts and sizes.
Package new versioned assets and add a Flyway migration that reads them.
Do not edit shipped V6 inputs: Flyway validates them via checksum. If a
refresh must remove retired ways, explicitly reconcile those IDs in the
new migration; upsert alone updates and inserts but never deletes. Run
the PostGIS backend verification in [backend/README.md](../backend/README.md)
against an empty database and review spatial coverage before publishing.

V6 input SHA-256 hashes:

```text
933da368ffec297004c1d934c7e4bb3653b9bd5ac8bc5c1d830458f187059aee  BR.geojson
36b0cd7eee6e61fe64a0e735383d12fc5671cc9255e03ab95ac3efd0ff3cc127  35.geojson
5612022721a83900281263a6b149710478f70596854d0d3867c1639167faf3a4  3505708.geojson
f1bdf75deb96e3f7a990387b2e74cde752ddb8e87eebe448de006e36926bb718  3550308.geojson
71f5399be1d561ec0fe7520b3c278e3168cda0f7d7716cc53b8f821d02baf114  sao-paulo.osm.pbf
```
