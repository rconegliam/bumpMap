# Recording formats

Android 0.2.4 and later analyze sensor and GPS readings in memory. The current
version queues a block of measured road segments and detected obstacles every
minute and when recording stops. It removes each block after the server confirms
all its observations. Pending blocks upload when an allowed connection returns.

The phone uses elapsed times to associate detections with segments across block
boundaries. It stages only whole segments with at least 200 metres of measured
road before and after them, and only obstacles matched to the interior of those
segments. Segments crossing either boundary are not shared. Unmeasured gaps do
not count toward the distance, so more than 200 metres may be withheld. The
latest 200 metres stay in memory and are discarded when recording ends. This
does not change the local live trace. The upload carries segment geometry, roughness,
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
more scores 0. The map penalty combines the pavement score and pothole counts.
Mean speed and speed-bump counts are displayed separately and do not affect the penalty.

## Central storage

Android registers the installation on its first upload. Trimmed blocks go directly
to PostGIS; the public map reads derived summaries. The registration identifies
an installation, not a named user. The compact observations contain metrics
and omit the local quality label, score, obstacle peak, raw readings and elapsed times.

Original CSV and NDJSON files left by older versions stay on the device. Android
can rebuild a trimmed summary from a timed, ordered legacy NDJSON with its
matching CSV present; the CSV itself is never sent. CSV-only trips, untimed
detections and old partial upload blocks are not uploaded because their complete
sequence of measured segments cannot be established.
