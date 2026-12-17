export const styleUrl = "https://tiles.openfreemap.org/styles/liberty";
export const source = "observations";
export const colors = {
    good: "#2e7d32", fair: "#f9a825", poor: "#ef6c00", bad: "#c62828",
    pothole: "#212121", speed_bump: "#1565c0",
};
export const isSegment = ["==", ["get", "kind"], "segment"];
export const isEvent = ["==", ["get", "kind"], "event"];
export const isCoverage = ["==", ["get", "kind"], "coverage"];
export const tilePath = "/v1/public/map/tiles/{z}/{x}/{y}.mvt";
/** Matches the server: z0-9 summarize measured roads in cells, higher zooms show the roads themselves. */
export const coverageMaxZoom = 9;

const qualityColor = ["match", ["get", "map_quality"],
    "good", colors.good, "fair", colors.fair, "poor", colors.poor, "bad", colors.bad, "#777"];

function observationLayers(sourceLayers) {
    const layer = (id, sourceLayer, spec) => ({ id, source, ...(sourceLayers ? { "source-layer": sourceLayer } : {}), ...spec });
    return [
        layer("measured-roads", "roads", {
            type: "line", filter: isSegment,
            layout: { "line-join": "round", "line-cap": "round" },
            paint: { "line-width": ["interpolate", ["linear"], ["zoom"], 10, 2, 16, 7], "line-color": qualityColor },
        }),
        layer("road-events", "events", {
            type: "circle", filter: isEvent,
            paint: {
                "circle-radius": ["match", ["get", "type"], "pothole", 3, 6],
                "circle-stroke-width": ["match", ["get", "type"], "pothole", 1, 2],
                "circle-stroke-color": "#fff",
                "circle-color": ["match", ["get", "type"], "speed_bump", colors.speed_bump, colors.pothole],
            },
        }),
    ];
}

export function addObservationLayers(map, data) {
    map.addSource(source, { type: "geojson", data });
    for (const layer of observationLayers(false)) map.addLayer(layer);
}

/** Adds the national vector tile source: measured coverage cells at small scale, roads and events when zoomed in. */
export function addTileLayers(map, tileUrl) {
    map.addSource(source, {
        type: "vector", tiles: [tileUrl], minzoom: 0, maxzoom: 16,
        attribution: "BumpMap",
    });
    map.addLayer({
        id: "coverage-cells", source, "source-layer": "coverage", type: "circle", filter: isCoverage,
        maxzoom: coverageMaxZoom + 1,
        paint: {
            "circle-radius": ["interpolate", ["linear"], ["sqrt", ["get", "matched_road_km"]], 0, 3, 3, 7, 10, 14, 30, 22],
            "circle-color": qualityColor,
            "circle-opacity": 0.78,
            "circle-stroke-width": 1,
            "circle-stroke-color": "#fff",
        },
    });
    for (const layer of observationLayers(true)) map.addLayer(layer);
}
