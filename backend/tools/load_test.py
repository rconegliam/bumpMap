"""Exercise the real upload and map endpoints against an isolated local database."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import math
from pathlib import Path
import secrets
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import ProxyHandler, Request, build_opener
import uuid


def request(base, path, payload=None, token=None):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    data = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload, separators=(",", ":")).encode()
    started = time.perf_counter()
    try:
        # Benchmark the origin directly, including on machines with proxy variables.
        with build_opener(ProxyHandler({})).open(
            Request(base + path, data, headers), timeout=15
        ) as response:
            status, body = response.status, response.read()
    except HTTPError as error:
        status, body = error.code, error.read()
    except (TimeoutError, URLError):
        status, body = 0, b""
    return status, (time.perf_counter() - started) * 1000, body


def read_routes(path):
    routes = json.loads(path.read_text())
    if not isinstance(routes, list) or not routes:
        raise ValueError("Expected a JSON array containing one or more GeoJSON LineStrings")
    fixtures = []
    for route in routes:
        points = route["coordinates"]
        if route["type"] != "LineString" or len(points) < 2:
            raise ValueError("Every fixture must be a LineString with at least two positions")
        segments = []
        for start, end in zip(points, points[1:]):
            # Approximate length is sufficient to generate same-road points for this fixture.
            length = 111_195 * math.hypot(
                (end[0] - start[0]) * math.cos(math.radians(start[1])), end[1] - start[1]
            )
            pieces = max(1, math.ceil(length / 25))
            positions = [
                [round(a + (b - a) * n / pieces, 7) for a, b in zip(start, end)]
                for n in range(pieces + 1)
            ]
            segments.extend([a, b] for a, b in zip(positions, positions[1:]) if a != b)
        if not segments:
            raise ValueError("Route fixture must cover a measurable distance")
        west, south = map(min, zip(*points))
        east, north = map(max, zip(*points))
        bbox = ",".join(f"{x:.6f}" for x in (west - .001, south - .001, east + .001, north + .001))
        fixtures.append((segments, bbox))
    return fixtures


def make_driver(index, fixtures, segments_per_upload):
    installation, trip = uuid.uuid4(), uuid.uuid4()
    token = secrets.token_hex(32)
    trip_name = f"bumpmap_summary_trimmed_{trip}"
    # Android's UUID.nameUUIDFromBytes is an MD5 UUID with no namespace prefix.
    recording_id = uuid.UUID(bytes=hashlib.md5(f"{installation}/{trip_name}".encode()).digest(), version=3)
    segments, _ = fixtures[index % len(fixtures)]
    features = [
        {
            "type": "Feature",
            "id": str(uuid.uuid4()),
            "geometry": {"type": "LineString", "coordinates": segments[i % len(segments)]},
            "properties": {
                "kind": "segment", "speed_kmh": 48.0, "roughness": 0.3,
                "recording_id": str(recording_id), "potholes": 0, "speed_bumps": 0,
            },
        }
        for i in range(segments_per_upload)
    ]
    query = urlencode({"recording_name": f"{trip_name}_0.ndjson"})
    return installation, token, "/v1/observations?" + query, {
        "type": "FeatureCollection", "features": features,
    }


def stats(results, expected):
    latencies = sorted(elapsed for _, elapsed, _ in results)
    p50 = latencies[math.ceil(len(latencies) * .50) - 1] if latencies else 0
    p95 = latencies[math.ceil(len(latencies) * .95) - 1] if latencies else 0
    statuses = Counter(status for status, _, _ in results)
    return {
        "statuses": statuses, "p50_ms": round(p50, 1), "p95_ms": round(p95, 1),
        "failed": len(results) - statuses[expected],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--origin", required=True)
    parser.add_argument("--routes", type=Path, required=True, help="JSON array of road LineStrings, max 0.99° each")
    parser.add_argument("--drivers", type=int, default=100)
    parser.add_argument("--reads", type=int, default=500)
    parser.add_argument("--workers", type=int, default=64)
    parser.add_argument("--segments", type=int, default=100)
    args = parser.parse_args()
    origin = urlsplit(args.origin)
    if (origin.scheme != "http" or origin.hostname not in {"127.0.0.1", "::1"}
            or origin.port is None or origin.username or origin.path or origin.query or origin.fragment):
        parser.error("Use the explicit loopback address and port of a disposable BumpMap environment")
    if not (1 <= args.drivers <= 5000 and 1 <= args.reads <= 50_000
            and 1 <= args.workers <= 512 and 1 <= args.segments <= 100):
        parser.error("Drivers, reads, workers and segments must be within the supported ranges")
    fixtures = read_routes(args.routes)
    drivers = [make_driver(i, fixtures, args.segments) for i in range(args.drivers)]
    map_paths = ["/v1/public/map/observations?" + urlencode({"bbox": bbox}) for _, bbox in fixtures]
    start = time.perf_counter()
    with ThreadPoolExecutor(max_workers=args.workers) as executor:
        registrations = list(executor.map(
            lambda driver: request(args.origin, "/v1/installations", {"id": str(driver[0])}, driver[1]),
            drivers,
        ))
        accepted = [driver for driver, result in zip(drivers, registrations) if result[0] == 204]
        uploads, reads = [], []
        # Interleave tasks so a backlog of reads cannot hide write load from the test.
        for i in range(max(len(accepted), args.reads)):
            if i < len(accepted):
                _, token, path, payload = accepted[i]
                uploads.append(executor.submit(request, args.origin, path, payload, token))
            if i < args.reads:
                reads.append(executor.submit(request, args.origin, map_paths[i % len(map_paths)]))
        results = {
            "registrations": stats(registrations, 204),
            "uploads": stats([future.result() for future in uploads], 200),
            "reads": stats([future.result() for future in reads], 200),
        }
    visibility = []
    for path in map_paths:
        status, _, body = request(args.origin, path)
        visibility.append(len(json.loads(body)["features"]) if status == 200 else 0)
    print(json.dumps({
        **results, "visible_features_per_fixture": visibility, "elapsed_s": round(time.perf_counter() - start, 2),
    }, indent=2))
    return int(any(result["failed"] for result in results.values()) or not all(visibility))


if __name__ == "__main__":
    raise SystemExit(main())
