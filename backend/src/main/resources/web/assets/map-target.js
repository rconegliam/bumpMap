export function validBounds(bounds) {
    return Array.isArray(bounds) && bounds.length === 4 && bounds.every(Number.isFinite) &&
        bounds[0] >= -180 && bounds[0] <= bounds[2] && bounds[2] <= 180 &&
        bounds[1] >= -90 && bounds[1] <= bounds[3] && bounds[3] <= 90;
}

export function validPoint(lon, lat) {
    return Number.isFinite(lon) && Math.abs(lon) <= 180 && Number.isFinite(lat) && Math.abs(lat) <= 90;
}

export function targetFromSearch(search) {
    const params = new URLSearchParams(search);
    const readNumber = value => value?.trim() ? Number(value) : NaN;
    const bounds = params.get("bounds")?.split(",").map(readNumber);
    const zoom = readNumber(params.get("zoom"));
    const validZoom = Number.isFinite(zoom) && zoom >= 0 && zoom <= 22;
    if (validBounds(bounds)) return { bounds, maxZoom: validZoom ? zoom : 16 };
    const lon = readNumber(params.get("lon"));
    const lat = readNumber(params.get("lat"));
    if (validPoint(lon, lat)) return { center: [lon, lat], zoom: validZoom ? zoom : 17 };
    return null;
}

export function focusMap(map, target, padding) {
    if (target.bounds) {
        const [west, south, east, north] = target.bounds;
        if (west !== east || south !== north) {
            map.fitBounds([[west, south], [east, north]], { padding, maxZoom: target.maxZoom, duration: 0 });
        } else {
            map.jumpTo({ center: [west, south], zoom: target.maxZoom });
        }
    } else {
        map.jumpTo({ center: target.center, zoom: target.zoom });
    }
}
