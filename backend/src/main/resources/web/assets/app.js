import { messages } from "./messages.js";
import { createRoutePlanner } from "./routes.js";
import { createStatistics } from "./statistics.js";
import { createPlaceSearch } from "./place-search.js";
import {
    addTileLayers, coverageMaxZoom, isCoverage, isEvent, isSegment, source, styleUrl, tilePath,
} from "./observation-layers.js";

const brazilBounds = [[-74.0, -34.0], [-28.6, 5.4]];

const refresh = document.querySelector("#refresh");
const status = document.querySelector("#status");
const speedToggle = document.querySelector("#speeds");
const filters = document.querySelectorAll("[name=layer-filter]");
const localeButtons = document.querySelectorAll("[data-language]");
const tabs = [...document.querySelectorAll("[role=tab][data-view]")];
const mapAbout = document.querySelector("#map-about");
const statisticsRoot = document.createElement("div");
const statistics = createStatistics(statisticsRoot);

let language = "pt-BR";
let activeView = "map";
let map;
let routePlanner;
let placeSearch;
let mapReady = false;
let filter = "all";
let selected;
let popup;
let statusKey = "mapLoading";
let statusError = false;

const t = key => messages[language][key];
const number = value => new Intl.NumberFormat(language, { maximumFractionDigits: 1 }).format(value);
const speed = value => `${number(value)} km/h`;

function showStatus(key, error = false) {
    statusKey = key;
    statusError = error;
    status.textContent = t(key);
    status.dataset.error = String(error);
}

function updateMapLabels() {
    const labels = {
        ".maplibregl-ctrl-zoom-in": "zoomIn",
        ".maplibregl-ctrl-zoom-out": "zoomOut",
        ".maplibregl-ctrl-attrib-button": "toggleAttribution",
    };
    for (const [selector, key] of Object.entries(labels)) {
        const control = document.querySelector(selector);
        control?.setAttribute("aria-label", t(key));
        control?.setAttribute("title", t(key));
    }
    map?.getCanvas().setAttribute("aria-label", t("mapTitle"));
    popup?.getElement().querySelector(".maplibregl-popup-close-button")?.setAttribute("aria-label", t("close"));
}

function setLanguage(value) {
    language = value;
    document.documentElement.lang = value;
    document.title = `BumpMap — ${t("map")}`;
    for (const node of document.querySelectorAll("[data-text]")) node.textContent = t(node.dataset.text);
    for (const node of document.querySelectorAll("[data-label]")) node.setAttribute("aria-label", t(node.dataset.label));
    for (const button of localeButtons) button.setAttribute("aria-pressed", String(button.dataset.language === value));
    showStatus(statusKey, statusError);
    statistics.setLanguage(value);
    placeSearch?.setLanguage(value);
    routePlanner?.setLanguage(value);
    if (popup && selected) popup.setDOMContent(details(selected));
    updateMapLabels();
}

function tileUrl(version) {
    const url = new URL(tilePath.replace(/\{(z|x|y)\}/g, "__$1__"), location.origin).href.replace(/__(z|x|y)__/g, "{$1}");
    return version ? `${url}?v=${version}` : url;
}

function reportViewport() {
    if (!mapReady || activeView !== "map" || statusError) return;
    const coverage = map.getZoom() < coverageMaxZoom + 1;
    const visible = map.queryRenderedFeatures({ layers: coverage ? ["coverage-cells"] : ["measured-roads", "road-events"] });
    showStatus(coverage ? (visible.length ? "coverage" : "coverageEmpty") : visible.length ? "loaded" : "empty");
}

function reload() {
    if (!mapReady) return;
    popup?.remove();
    statusError = false;
    showStatus("loading");
    map.getSource(source).setTiles([tileUrl(Date.now())]);
}

function focusPlace(place) {
    if (!mapReady) return;
    const [west, south, east, north] = place.bbox;
    map.fitBounds([[west, south], [east, north]], { padding: 24, maxZoom: place.level === "city" ? 14 : 12 });
}

function details(data) {
    const content = document.createElement("div");
    const title = document.createElement("h3");
    const list = document.createElement("dl");
    const segment = data.kind === "segment";
    title.textContent = t(data.kind === "coverage" ? "coverageCell" : segment ? "section" : data.type);
    const rows = data.kind === "coverage" ? [
        ["quality", t(data.map_quality)], ["matchedRoadKm", number(data.matched_road_km)],
        ["measuredRoads", number(data.roads)], ["averagePoints", number(data.penalty_points)],
        ["potholePlural", number(data.potholes)], ["bumpPlural", number(data.speed_bumps)],
    ] : segment ? [
        ["quality", t(data.map_quality)], ["meanSpeed", speed(data.speed_kmh)],
        ["passages", number(data.passages)],
        ["points", number(data.penalty_points)], ["potholePlural", number(data.potholes)],
        ["bumpPlural", number(data.speed_bumps)],
    ] : [["speed", speed(data.speed_kmh)]];
    for (const [label, value] of rows) {
        const term = document.createElement("dt");
        const desc = document.createElement("dd");
        term.textContent = t(label);
        desc.textContent = value;
        list.append(term, desc);
    }
    content.append(title, list);
    return content;
}

function queryFeatures(point) {
    return map.queryRenderedFeatures(point, {
        layers: ["road-events", "measured-roads", "coverage-cells"],
    });
}

function inspect(event) {
    const feature = queryFeatures(event.point)[0];
    if (!feature) return;
    popup?.remove();
    selected = feature.properties;
    popup = new maplibregl.Popup({ className: "observation-popup" })
        .setLngLat(selected.kind === "segment" ? event.lngLat : feature.geometry.coordinates)
        .setDOMContent(details(selected))
        .addTo(map);
    popup.on("close", () => { popup = selected = undefined; });
    updateMapLabels();
}

function updateLayers() {
    if (!mapReady) return;
    popup?.remove();
    const count = { pothole: "potholes", speed_bump: "speed_bumps" }[filter];
    const roadFilter = count ? ["all", isSegment, [">", ["get", count], 0]] : isSegment;
    map.setFilter("measured-roads", roadFilter);
    map.setFilter("road-events", count ? ["all", isEvent, ["==", ["get", "type"], filter]] : isEvent);
    map.setFilter("coverage-cells", count ? ["all", isCoverage, [">", ["get", count], 0]] : isCoverage);
    map.setFilter("road-speeds", roadFilter);
    map.setLayoutProperty("road-speeds", "visibility", speedToggle.checked ? "visible" : "none");
}

function addSpeedLayer() {
    map.addLayer({
        id: "road-speeds", source, "source-layer": "roads", type: "symbol", filter: isSegment, minzoom: 13,
        paint: { "text-color": "#000", "text-halo-color": "#fff", "text-halo-width": 2 },
        layout: {
            "symbol-placement": "line-center",
            "text-field": ["concat", ["to-string", ["round", ["get", "speed_kmh"]]], " km/h"],
            "text-font": ["Noto Sans Regular"], "text-size": 12, visibility: "none",
        },
    });
}

function initMap() {
    if (!window.maplibregl) {
        showStatus("mapError", true);
        return;
    }
    try {
        map = new maplibregl.Map({
            container: "map", style: styleUrl, bounds: brazilBounds,
            fitBoundsOptions: { padding: 16 }, maxZoom: 18,
            renderWorldCopies: false, dragRotate: false, pitchWithRotate: false,
        });
    } catch {
        showStatus("mapError", true);
        return;
    }
    map.addControl(new maplibregl.NavigationControl({ showCompass: false }), "top-right");
    updateMapLabels();
    map.on("error", event => {
        if (!mapReady) {
            showStatus("mapError", true);
        } else if (event.sourceId === source && activeView === "map") {
            const code = event.error?.status;
            showStatus(code === 429 ? "rateLimit" : code >= 500 ? "serverError" : code ? "requestError" : "networkError", true);
        }
    });
    map.on("load", () => {
        addTileLayers(map, tileUrl());
        addSpeedLayer();
        mapReady = true;
        routePlanner = createRoutePlanner({
            root: document.querySelector("#route-planner"),
            map,
        });
        routePlanner.setLanguage(language);
        updateLayers();
        updateMapLabels();
        showStatus("loading");
    });
    map.on("movestart", () => {
        if (!mapReady || activeView !== "map") return;
        statusError = false;
        showStatus("moving");
    });
    map.on("idle", reportViewport);
    map.on("click", event => {
        if (!mapReady) return;
        if (routePlanner?.handleMapClick(event)) popup?.remove();
        else inspect(event);
    });
    map.on("mousemove", event => {
        if (!mapReady) return;
        const cursor = routePlanner?.isPicking?.() ? "crosshair" :
            queryFeatures(event.point).length ? "pointer" : "";
        map.getCanvas().style.cursor = cursor;
    });
}

function switchView(view) {
    if (activeView === view) return;
    activeView = view;
    for (const tab of tabs) {
        const active = tab.dataset.view === view;
        tab.tabIndex = active ? 0 : -1;
        tab.setAttribute("aria-selected", String(active));
        document.getElementById(tab.getAttribute("aria-controls")).hidden = !active;
    }
    mapAbout.hidden = view !== "map";
    if (view === "map") {
        statistics.hide();
        map?.resize();
        reportViewport();
    } else {
        document.getElementById(`view-${view}`).append(statisticsRoot);
        statistics.show(view);
    }
}

refresh.addEventListener("click", () => {
    if (activeView !== "map") {
        statistics.refresh();
        return;
    }
    reload();
});
speedToggle.addEventListener("change", updateLayers);
for (const control of filters) {
    control.addEventListener("change", () => {
        filter = control.value;
        updateLayers();
    });
}
for (const button of localeButtons) {
    button.addEventListener("click", () => setLanguage(button.dataset.language));
}
for (const [index, tab] of tabs.entries()) {
    tab.addEventListener("click", () => switchView(tab.dataset.view));
    tab.addEventListener("keydown", event => {
        let next;
        switch (event.key) {
            case "ArrowLeft": next = (index + tabs.length - 1) % tabs.length; break;
            case "ArrowRight": next = (index + 1) % tabs.length; break;
            case "Home": next = 0; break;
            case "End": next = tabs.length - 1; break;
            default: return;
        }
        event.preventDefault();
        tabs[next].focus();
    });
}
placeSearch = createPlaceSearch({
    root: document.querySelector("#place-search"), t, language, onSelect: focusPlace,
});
initMap();
document.querySelector("#view-cities").append(statisticsRoot);
statistics.show("cities");
