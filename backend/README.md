# BumpMap API pilot

This Ktor service stores road observations in PostgreSQL with PostGIS. It can expire legacy archives
in a private S3-compatible bucket. The website and current Android client read the public map without credentials.

| Method | Path | Result |
| --- | --- | --- |
| GET | `/`, `/assets/…` | Serves the public website shell and assets bundled under `src/main/resources/web` |
| GET | `/privacidade` | Serves the website privacy policy in Portuguese and English |
| GET | `/ads.txt` | Serves the AdSense seller declaration when configured, or 404 |
| GET | `/health` | 200 when the API can reach PostgreSQL, otherwise 503 |
| POST | `/v1/installations` | Registers an Android installation and returns 204 |
| POST | `/v1/observations` | Accepts a GeoJSON FeatureCollection with 1 to 100 observations and returns the accepted count |
| GET | `/v1/observations?bbox=west,south,east,north` | Returns up to 500 intersecting features in a GeoJSON FeatureCollection |
| GET | `/v1/public/map/observations?bbox=west,south,east,north` | Returns up to 500 aggregated road and obstacle features |
| GET | `/v1/public/map/tiles.json` | TileJSON 3.0.0 for the public map tiles |
| GET | `/v1/public/map/tiles/{z}/{x}/{y}.mvt` | Mapbox Vector Tile (z 0–16); layers `coverage` (z ≤ 9), `roads` and `events` (z ≥ 11) |
| GET | `/v1/public/map/tiles/{z}/{x}/{y}.geojson` | The same tile as a GeoJSON FeatureCollection with `tile` and `truncated` |
| GET | `/v1/public/map/places?q=&level=country\|state\|city&limit=8&lang=en` | Searches countries, states and municipalities by name, accent-insensitive, with an optional final state code |
| GET | `/v1/public/map/places/{id}` | Returns one place with its bounding box and whether it has measurements |
| GET | `/v1/public/map/statistics?level=city&sort=coverage&limit=20&offset=0` | Returns statistics or ranked results for measured cities, states, countries or streets |
| GET | `/v1/public/map/route?from=lon,lat&to=lon,lat` | Calculates a car route between two points in the pilot area |
| GET | `/v1/public/map/route/config` | Reports whether routing is enabled and whether the provider is external |
| PUT | `/v1/recordings/{id}/{kind}/{number}?parts=…&name=…` | Saves one part of an original recording file and returns 204 |

Read access to `/v1/observations` requires the legacy operator credential `BUMPMAP_API_TOKEN`.
Writes accept the registered installation credential scoped to the recording, or the legacy credential.
Use `Content-Type: application/json` or `application/geo+json` to submit observations.
Send `Accept: application/geo+json` to request that media type when reading them.
Upload acknowledgments and errors are returned as `application/json`.
Pass the returned `next_cursor` as `after` with the same bounding box to read
the next page. Bounding boxes use longitude and latitude in degrees and can
span up to one degree on each axis.

Add a client-generated lowercase UUID as each feature's `id`. Reuse it on
retries. Repeating identical features succeeds, while using the same UUID
with changed content returns 409 and rolls back the entire submission. The
allowed geometry and properties are the segment and automatic event fields
from the [recording format](../docs/recording-format.md#detections), with 2D
coordinates and no trip metadata.

## Pilot map

The site and current Android app use `/v1/public/map` without a read token.

Public map tiles use canonical XYZ keys so CDNs and browsers can cache them.
Zoom 0–9 tiles contain only `coverage` points: a 16 × 16 grid per tile that
summarizes measured road features (`roads`, `matched_road_km`, km-weighted
`penalty_points`, `map_quality`, `potholes`, `speed_bumps`). The length is the
full extent of the OpenStreetMap ways associated with measurements. Unmeasured roads are
never included. Zoom 10–13 tiles contain simplified measured lines, zoom 14–16
tiles contain full detail, and events start at zoom 11. Line and event
properties match the bbox endpoint, without `recording_id`. GeoJSON tiles hold
at most 5,000 features per type and set `truncated` when the limit is hit.
Responses send `Cache-Control: public` (300 s for coverage, 60 s otherwise,
`stale-while-revalidate=600`), an `ETag`, and 304 for `If-None-Match`; the
server also keeps an in-memory LRU limited to 2,048 tiles and 32 MiB of tile payloads. Invalid keys return 404
`invalid_tile`. The bbox endpoint is unchanged for older clients.
Place search reads `map_admin_areas` into memory and refreshes it every 10
minutes, so newly measured places can take up to that long to show as measured.
PostGIS builds the map summaries when observations arrive and backfills existing
observations during migration. It matches segment midpoints and obstacle
positions to the nearest way in the pilot OpenStreetMap snapshot within 35 metres.
Each way has an average speed and penalty. Detections of the same type are
grouped within a span of at most 10 metres along a way. The displayed position
is rounded to 5 metres along that way. Stored segment counts can supplement the obstacle
totals when detections are unavailable.

When either side of the requested bounding box spans more than 0.045 degrees,
the map serves simplified lines and groups markers of the same type within
120-metre sections of each way. Segments without a road match can still count in
administrative statistics.

The public map endpoint returns an `application/geo+json` FeatureCollection with the
same bounding box and `after` pagination rules as the legacy endpoint. It
supports gzip and results that fit on a single page can be cached for 20 seconds.
`next_cursor` is present only when there is another page.
Features have `type`, `id`, `geometry`, and `properties` without
`recording_id`. Each feature's properties include `kind` and mean `speed_kmh`.
Scored segments have `potholes`,
`speed_bumps`, `map_quality` (`good`, `fair`, `poor`, or `bad`), and
`penalty_points` (integer) plus `passages` (distinct recordings that contributed
a segment or an obstacle on the way).
Obstacle markers have `type`.
Map penalties use the current Android pavement calibration from `roughness`
(0.75 to 2.5), falling back to the stored `score` when roughness is absent.
Each measurement contributes `round(0.25 × (100 − pavement score)) + 20 × potholes`.
Speed and speed bumps are shown separately and do not add penalty points.
Line colors follow the rounded mean penalty per way: good below 8, fair below
20, poor below 40, and bad from 40. Marker colors identify the obstacle type.
The legacy `/v1/map` endpoints remain available with `BUMPMAP_MAP_READ_TOKEN`
for authenticated pilot clients.

### Statistics and rankings

Use `level=city|state|country|street` and `sort=coverage|best|worst`.
Coverage sorts by measured segment count. Best and worst sort by average
map penalty, which combines pavement roughness and potholes. The response
has `items` and `total`. Each item includes the segment
count, measured kilometres, mean speed and penalty, and obstacle totals.
Use `limit` from 1 to 100 (default 50) and a zero-based `offset` (default 0).
To order the full result before pagination, send `sort_by` and `direction`
together, e.g. `sort=best&sort_by=place&direction=asc`. Allowed columns are
`rank`, `place`, `segment_count`, `observed_km`, `average_speed_kmh`,
`average_penalty_points`, `potholes`, and `speed_bumps`. Direction is
`asc` or `desc`. With column sorting, each item includes `ranking_position`
relative to the original `sort` preset, within the filtered result.

Use optional filters with administrative area IDs:

| `level` | Available filters |
| --- | --- |
| `street` | `country`, `state`, `city` |
| `city` | `country`, `state` |
| `state` | `country` |
| `country` | none |

Filters can be used alone or combined, e.g.
`/v1/public/map/statistics?level=street&country=BR&state=BR-SP&sort=worst`.
When combined, areas must belong to the same hierarchy. Invalid, unknown,
incompatible or duplicate filters return `400 invalid_statistics_query`.
Valid areas without matching measurements return an empty list. Filters apply
before sorting, calculating `total`, and pagination.
`GET /v1/public/map/statistics/areas` lists supported areas as
`{id, name, level, parent_id}` entries (root countries have no parent).
The authenticated `/v1/map/statistics` and `/v1/map/statistics/areas` use the
same contract.

Statistics include qualifying recorded passages. The area is assigned by
the midpoint of each measured segment. A street must have an OpenStreetMap
name and match within 25 metres of that midpoint within the segment's city.
Ways with the same name in a city are grouped together. Repeated passages
add to the distance and obstacle totals, and small samples can appear in
rankings. Only places with qualifying data appear.
The [geography snapshot](../docs/geography.md) documents the boundary and
street sources and coverage.

### Car routes

Set the origin and destination on the map to draw a route and get an
estimated distance and duration. The [private OSRM service](../routing/)
calculates the route with OpenStreetMap's car profile. The estimate uses
the road network and typical speeds from the profile. BumpMap penalties
and live traffic are outside this estimate.

## Recording archives

Android queues finished recordings already on the phone and future recordings.
On the first upload it registers its installation UUID and a locally generated
random credential. The API stores the credential digest and accepts retrying
the same registration. Enrollment is anonymous and the API limits new
registrations and the daily upload volume per installation.
WorkManager uses an unmetered connection by default, resumes interrupted
uploads and removes files after confirmation.

Current Android versions publish trimmed drives in blocks to
`POST /v1/observations?recording_name=bumpmap_summary_trimmed_<trip-uuid>_<block>.ndjson`.
The API checks ownership against the trip ID derived from the registered
installation and trip name. Each block has distinct observation IDs, and an
identical retry leaves the public map counts unchanged. The API accepts blocks
with an installation credential even when the archive bucket is disabled.
Segments use roughness for server-side scoring. Obstacles carry position, type
and speed. The compact payload omits local timing and sensor readings.

The phone excludes the first and last 200 metres of measured travel, including
segments that cross either boundary. Installation credentials can submit only
blocks using the trimmed format; older app versions must upgrade to sync.
This prevents accidental legacy uploads, not false claims from custom clients:
the API cannot independently measure the omitted distances from a compact
partial block without receiving the private endpoints.

The PostgreSQL archive endpoint requires the operator
`BUMPMAP_API_TOKEN` and accepts
`application/octet-stream`. The recording ID is a stable UUID shared by its
`csv` and `ndjson` files. Each request includes an original file name, total
part count, and zero-based part number. Parts are 512 KiB except for the last.
An empty file is one empty part. A repeated identical part returns 204, while a
changed part or file description returns 409. Upload parts in order. If earlier
parts are missing, HTTP 412 tells the client to restart from part zero.
The PostgreSQL archive has its own storage quota of 512 MiB by default, configurable with
`BUMPMAP_ARCHIVE_MAX_BYTES`. The quota includes a 4 KiB allowance per part.
HTTP 507 means new parts no longer fit. Identical retries still return 204,
and deleting archive files in PostgreSQL releases their charges.

The `completed_recording_files` view lists files with every part in PostgreSQL.
To reconstruct a file, read the matching `recording_file_parts.contents` bytes
in `part_number` order and concatenate them. The archive has no HTTP download
route. Its NDJSON files are separate from the shared road-observation endpoint.

Migration V15 removes historical trip observations outside the interior
200-metre boundaries and refreshes the public summaries. It orders measured
segments by elapsed time; trip observations without reliable segment ordering
are removed entirely. Events need a timestamp and an interior matching segment.
Most historical app uploads stripped these timestamps, so their observations
cannot be retained safely. Observations with no trip ID are not attributed to
a trip and are unchanged. This migration does not rewrite existing raw archives.

To run retention on previously uploaded objects, set `BUMPMAP_BUCKET_ENDPOINT`, `BUMPMAP_BUCKET_NAME`,
`BUMPMAP_BUCKET_ACCESS_KEY`, `BUMPMAP_BUCKET_SECRET_KEY` and `BUMPMAP_BUCKET_REGION`.
For a Railway bucket, use references to its `ENDPOINT`, `BUCKET`, `ACCESS_KEY_ID`
and `SECRET_ACCESS_KEY` variables. Set the S3 signing region to `auto`.
Set `BUMPMAP_BUCKET_PATH_STYLE=true`
for providers that require path-style requests. Object parts use the key
`recordings-v2/{id}/{kind}/{number}`. Concatenate them in numeric order to
reconstruct the file. The API checks recordings daily and deletes all their
parts 30 days after the last received part. Run retention from a single API
replica so it shares the upload locks. Existing PostgreSQL archives and map observations are
outside that retention job.

## Municipal dashboard

The public municipal dashboard is at `/painel`; its print-ready report is at
`/painel/relatorio` (choose **Print / save PDF** in the browser). Both pages
accept an optional `city` geography ID and `lang=en`. The public
`/v1/public/map/municipal` API defaults to Barueri and returns the city
selector options (measured cities plus the selected city; use place search to find others), summary, ranked tables and city-assigned map features.
Distance includes repeat measurements; trip counts deduplicate recording IDs.
Rankings use the public map's scoring rules and the full history of observations
assigned to the city. A measured line is assigned by its midpoint. A line that
crosses the boundary contributes its pavement and speed score. Its obstacle
totals come from detections located within the city. A marker is shown when its
rounded road position is within 5 m of the city's portion of the road. Detections
farther away from that portion still count in the report. The latest receipt
date is known only for observations first received after migration V12.

## Website advertising

AdSense is off by default: no Google ad script or placements are served,
and `/ads.txt` returns 404. After Google approves the site, set
`BUMPMAP_ADSENSE_CLIENT` to its publisher ID (`ca-pub-` plus 16 digits) and
`BUMPMAP_ADSENSE_SLOT` to the 10-digit ID of a manual responsive display
unit. The public map and statistics share one banner below the content.
Setting the client without a slot renders a placeholder with no manual ad
request, useful for local preview. Keep Auto ads disabled in AdSense so the
site does not get additional automatic placements. Neither the municipal
dashboard nor its printable report loads AdSense. No Android SDK is included.

Before setting the production IDs, review LGPD and Google's consent rules.
Configure consent messaging in AdSense (or use another Google-certified
CMP as required for the regions served). Verify the public `/ads.txt` seller
record in AdSense. Do not pass BumpMap coordinates or routes as ad parameters.

## Local verification

With JDK 17 and Docker installed, run from the repository root.

```sh
docker run --rm -d --name bumpmap-test-postgis -p 127.0.0.1:5432:5432 \
  -e POSTGRES_DB=bumpmap_test -e POSTGRES_USER=bumpmap_test \
  -e POSTGRES_PASSWORD=bumpmap_test postgis/postgis:17-3.5
docker exec bumpmap-test-postgis pg_isready -U bumpmap_test -d bumpmap_test
PGHOST=127.0.0.1 PGDATABASE=bumpmap_test PGUSER=bumpmap_test PGPASSWORD=bumpmap_test \
  ./android/gradlew -p backend --no-daemon test installDist
docker stop bumpmap-test-postgis
```

## Railway

The `pilot` environment uses `api`, `postgis` and `routing` services.
Provision PostgreSQL with `postgis/postgis:17-3.5`, mount a persistent volume
at `/var/lib/postgresql/data`, and set `PGDATA` to a subdirectory of that path.
Keep the database on the private network and expose HTTPS only for the API.

Set `PGHOST`, `PGPORT`, `PGDATABASE`, `PGUSER`, and `PGPASSWORD` on the
API using private service variable references. Set `BUMPMAP_API_TOKEN` to a
random secret of at least 32 characters in Railway. Set `BUMPMAP_MAP_READ_TOKEN`
to a separate random secret of at least 32 characters to enable pilot map
queries. The service rejects a configuration that reuses the API token as the
map token. The API binds to `PORT` (default 8080) and applies database
migrations before serving requests.

Set `BUMPMAP_ROUTING_BASE_URL=http://routing.railway.internal:5000` on the
API to use the [private pilot router](../routing/README.md). For local
development with the router running, use `http://127.0.0.1:5000`.

From the repository root, an authorized Railway CLI can upload this directory
as the API service's build context.

```sh
railway up backend --path-as-root --service api --environment pilot --project <project-id>
```
