# Recording formats

Android 0.2.4 and later analyze sensor and GPS readings in memory. Every five
minutes and when recording stops, the phone queues a block of measured road
segments and detected obstacles. It removes each block after the server confirms
all its observations. Pending blocks upload when an allowed connection returns.

The phone uses elapsed times to associate detections with segments across block
boundaries. It stages measured segments immediately and updates their obstacle
counts as detections complete. The upload carries segment geometry, roughness,
mean speed and obstacle counts. Each event contributes its position, type and speed. Blocks of one drive
share a recording ID and each observation has a stable ID for retries.

## Legacy CSV (v2)

Android 0.2.3 and earlier wrote one CSV per trip, named `bumpmap_yyyyMMdd_HHmmss.csv`.

Lines starting with `#` are metadata (`# key=value`): format version, app version, device, Android SDK, start time (`started_at_epoch_ms`, `started_at_elapsed_ns`) and the sensor names (`null` = sensor not available).

Then a header line and one row per reading:

```
type,t_ns,v1,v2,v3,v4,v5,v6
```

| type | Meaning | v1..v6 |
|---|---|---|
| `a` | Accelerometer, raw, gravity included (m/s², phone axes) | x, y, z |
| `g` | Gyroscope (rad/s) | x, y, z |
| `v` | Gravity sensor (m/s²) | x, y, z |
| `l` | GPS fix | latitude, longitude, altitude (m), speed (m/s), bearing (°), accuracy (m) |
| `m` | Manual mark tapped by the passenger | `bump`, `pothole` or `rough` |
| `e` | Event detected automatically (v2) | `pothole` or `speed_bump`, peak (m/s²), latitude, longitude |

- `t_ns` is nanoseconds since device boot (`elapsedRealtimeNanos`) for every row type, so rows can be aligned directly. Wall-clock time = `started_at_epoch_ms + (t_ns - started_at_elapsed_ns) / 1e6`.
- Sensors are requested at 100 Hz, GPS at 1 Hz.
- Missing GPS values are written as `NaN`.
- Decimal separator is always `.`.

## Detections

While recording, `RoadAnalyzer` rates the road and detects events on the phone. The local NDJSON file contains one GeoJSON feature per line:

- `LineString` with `kind=segment`: about 25 m of road, with `quality` (`good`, `fair`, `poor`, `bad`), `score` (0-100), `roughness` and `speed_kmh`. Roughness is the vertical acceleration RMS scaled to 40 km/h: `rms * sqrt(40 km/h / speed)`. Movement below 12 km/h or a fix with accuracy worse than 25 m interrupts the segment. After the first zero-speed fix, stationary drift within the GPS accuracy does not affect the rating or move the line.
- `Point` with `kind=event`: `type` (`pothole`, `speed_bump`), `peak` and `speed_kmh`. In Android 0.2.1, speed bump detection uses at least 1.45 m/s² of 2 Hz low-passed vertical acceleration for 150 ms. Pothole detection uses at least 5.4 m/s² on the high-passed signal.
- New recordings also include `start_ns` and `end_ns` on segments and `t_ns` on events. These are elapsed nanoseconds used to associate events with the pass that recorded them.

An interruption can produce a shorter rated segment when the preceding stretch has enough motion samples. The line stops at the last measured point and resumes after the unrated interval.

Automatic events require a GPS fix no older than 2 seconds with accuracy within 25 m. The detector checks the minimum speed of 7 km/h at the start of the jolt. The marker uses the position estimated at that moment. If GPS becomes stale or inaccurate before classification, the detector discards the event.

Detection thresholds live in `DetectionConfig` and can be calibrated with real drives.

The shared map recalculates the pavement score from the recorded roughness, including
for older observations. Roughness up to 0.75 m/s² scores 100 and 2.5 m/s² or
more scores 0. Mean measured speed and obstacle counts also contribute to the
map rating.

## Central storage

Android registers the installation on its first upload. New blocks go directly
to PostGIS. Legacy pending CSV and NDJSON files still follow the archive flow.
With a private bucket configured, the app publishes their measured segments and
events to PostGIS and archives the original files in the bucket for 30 days. The PostgreSQL fallback
archives the files before publishing the measurements. An interrupted upload resumes
from the last acknowledged part. Android retains pending files until both steps are
confirmed, and both maps read summaries from PostgreSQL.
