export const styleUrl = "https://tiles.openfreemap.org/styles/liberty";
export const source = "observations";
export const colors = {
    good: "#2e7d32", fair: "#f9a825", poor: "#ef6c00", bad: "#c62828",
    pothole: "#212121", speed_bump: "#1565c0",
};
export const isSegment = ["==", ["get", "kind"], "segment"];
export const isEvent = ["==", ["get", "kind"], "event"];

export function addObservationLayers(map, data) {
    map.addSource(source, { type: "geojson", data });
    map.addLayer({
        id: "measured-roads", source, type: "line", filter: isSegment,
        layout: { "line-join": "round", "line-cap": "round" },
        paint: {
            "line-width": ["interpolate", ["linear"], ["zoom"], 10, 2, 16, 7],
            "line-color": ["match", ["get", "map_quality"],
                "good", colors.good, "fair", colors.fair, "poor", colors.poor, "bad", colors.bad, "#777"],
        },
    });
    map.addLayer({
        id: "road-events", source, type: "circle", filter: isEvent,
        paint: {
            "circle-radius": ["match", ["get", "type"], "pothole", 3, 6],
            "circle-stroke-width": ["match", ["get", "type"], "pothole", 1, 2],
            "circle-stroke-color": "#fff",
            "circle-color": ["match", ["get", "type"], "speed_bump", colors.speed_bump, colors.pothole],
        },
    });
}
