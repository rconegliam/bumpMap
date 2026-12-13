# BumpMap Brazil rollout

The public map shows observations submitted by drivers. The national road
network lets the API match new observations to roads even where the map has no
measurements yet. The car router runs on a separate private OSRM service.

## Stage and restore

1. Take an encrypted Railway volume backup and a custom-format logical dump
   from the private database. Keep both in restricted storage. Verify the logical
   dump by restoring it into a disposable PostGIS database running the same major
   versions and using the API to read representative pilot measurements.
2. Apply the API migrations and follow the geography import procedure on that
   clone. Confirm counts of roads and municipalities, matches for previously
   unmatched observations, and that held trips remain absent from the map. Check
   final database size and the peak volume use, including import staging, indexes
   and WAL. Leave room for uploads, WAL spikes and vacuum.
3. Exercise the Android upload and the public map with synthetic routes in all
   five regions. Run the mixed workload below and check that the browser
   and Android show the same measurements. Validate the national OSRM service
   independently using the routing runbook.

Keep the production PostGIS and routing services on the private network. Check
that the production volume and backup schedule support the measured footprint
before running the same import there.

In a local rerun on the V20 clone, the imported database occupied 3.95 GB.
The database plus allocated WAL peaked at 5.03 GB in samples taken every
five seconds. That total excludes other cluster files and future uploads.
Use a volume larger than the pilot's 5 GB before importing the full release.
The place API returned all 5,571 municipality IDs in this clone.

## Load and monitoring

On the disposable PostGIS clone, generate a JSON array of GeoJSON LineStrings
covering representative streets and highways. Start the API locally and run:

```sh
python3 backend/tools/load_test.py --origin http://127.0.0.1:18786 \
  --routes /path/to/fixtures.json --drivers 100 --reads 500 --workers 64
```

Review the status counts, response time percentiles and returned features. Use
both a peak on the same group of roads and a workload spread across several
regions. Raise traffic gradually and measure sustained ingestion as well as
bursts. Size `BUMPMAP_DB_POOL_SIZE` for the connection budget across all API
replicas and other Postgres clients. Tune `BUMPMAP_PUBLIC_READ_QUERIES` within
that pool, leaving two or more connections for uploads and other requests.
Tune `BUMPMAP_REGISTRATIONS_PER_HOUR` for
the onboarding window. The limit applies across replicas through Postgres.

### Local national benchmark

With the full geography loaded, a local run used a pool of 12 connections,
six concurrent public queries and a limit of 1,000 registrations per hour.
Over five minutes, 100 synthetic installations sent 1,200 authenticated
blocks of 100 segments each while clients made 4,500 public reads. All
requests succeeded. Upload p95 was 253 ms and public-read p95 was 5 ms.
The database grew by 97,492,992 bytes. A separate burst of 100 registrations,
100 uploads and 500 reads also succeeded, with p95 of 1.80 s for uploads
and 1.20 s for reads.

The five-minute run repeated five routes across Brazil's five regions and
reused a small set of tiles. Measure cold tiles and geographically dispersed
traffic before using these figures to size production. Check volume headroom
against the full import benchmark in the [geography runbook](geography.md#measured-footprint).

### Monitoring and rollback

Monitor database storage, API error and throttling rates, and time from receipt
to visible measurement. The upload transaction updates public aggregates before
it returns success. A synthetic upload followed by public reads can alert on the
full path in staging. Use the public `/health` response and a read-only map probe
in production. For a failed deployment, roll the API and routing configuration
back first. Restore a production backup only after reconciling writes made since
the backup.

## Installation erasure

New installation-authenticated summary uploads record ownership under the
installation UUID. A re-upload of an identical historical block can also record
its ownership. Historical trips whose ownership is still absent require separate
review. The installation ID is a support reference. Verify the requester's
control of the installation through the support process before erasing anything.

After the driver stops recording and clears pending uploads they want erased,
an operator can call `bumpmap_erase_installation_observations(uuid)` on the private
database and record the returned number of observations. This removes known
observations and their contributions to the derived map. Map cache entries
expire according to the endpoint's cache policy. Run the erasure again after
restoring from a backup taken before the request. Handle any older raw archives
under the archive retention and support procedures.
