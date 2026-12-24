import { messages } from "./messages.js?v=3";
import { createRoutePlanner } from "./routes.js?v=2";
import { createStatistics } from "./statistics.js?v=2";
import { createCharts } from "./charts.js?v=2";
import { addObservationLayers, isEvent, isSegment, source, styleUrl } from "./observation-layers.js";
import { focusMap, targetFromSearch } from "./map-target.js";

const quality = new Set(["good", "fair", "poor", "bad"]);
const eventTypes = new Set(["pothole", "speed_bump"]);
const pilotBounds = [[-46.89, -23.60], [-46.61, -23.48]];
const placeZoom = { street: 16, city: 12, state: 12, country: 12 };
const maxBoxSpan = 1;
const maxPages = 20;
const legendPreference = "bumpmap.legend";
const busy = new Set(["mapLoading", "loading", "moving"]);
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const collection = features => ({ type: "FeatureCollection", features });
const boundedCoordinate = (value, max) => +Math.max(-max, Math.min(max, value)).toFixed(6);

const refresh = document.querySelector("#refresh");
const status = document.querySelector("#status");
const speedToggle = document.querySelector("#speeds");
const filters = document.querySelectorAll("[name=layer-filter]");
const localeButtons = document.querySelectorAll("[data-language]");
const tabs = [...document.querySelectorAll("[role=tab][data-view]")];
const mapTools = document.querySelector(".map-top");
const routeToggle = document.querySelector("#route-toggle");
const routePanel = document.querySelector("#route-panel");
const legendToggle = document.querySelector("#legend-toggle");
const legendPanel = document.querySelector("#legend-panel");
const aboutDialog = document.querySelector("#about-dialog");
const statisticsRoot = document.createElement("div");
const statistics = createStatistics(statisticsRoot, { onSelectPlace: selectPlace });
const chartsRoot = document.createElement("div");
const charts = createCharts(chartsRoot, { onSelectPlace: selectPlace });

let language = "pt-BR";
let activeView = "map";
let map;
let routePlanner;
let mapReady = false;
let mapTarget = targetFromSearch(location.search);
let filter = "all";
let selected;
let popup;
let pending;
let timer;
let statusKey = "mapLoading";
let statusError = false;

const t = key => messages[language][key];
const number = value => new Intl.NumberFormat(language, { maximumFractionDigits: 1 }).format(value);
const speed = value => `${number(value)} km/h`;

function showStatus(key, error = false) {
    statusKey = key;
    statusError = error;
    status.textContent = t(key);
    status.dataset.state = error ? "error" : busy.has(key) ? "busy" : key === "loaded" ? "idle" : "info";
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
    for (const node of document.querySelectorAll("[data-label]")) {
        node.setAttribute("aria-label", t(node.dataset.label));
        if (node.title) node.title = t(node.dataset.label);
    }
    for (const button of localeButtons) button.setAttribute("aria-pressed", String(button.dataset.language === value));
    showStatus(statusKey, statusError);
    statistics.setLanguage(value);
    charts.setLanguage(value);
    routePlanner?.setLanguage(value);
    if (popup && selected) popup.setDOMContent(details(selected));
    updateMapLabels();
}

function validPosition(position) {
    return Array.isArray(position) && position.length === 2 && position.every(Number.isFinite) &&
        Math.abs(position[0]) <= 180 && Math.abs(position[1]) <= 90;
}

function parseFeature(feature) {
    const { type, id, geometry, properties: data } = feature ?? {};
    if (type !== "Feature" || typeof id !== "string" || !uuid.test(id) ||
        !geometry || !data || !Number.isFinite(data.speed_kmh) || data.speed_kmh < 0) return null;
    const { kind, speed_kmh } = data;
    const { type: shape, coordinates } = geometry;
    let properties;
    if (kind === "segment" && quality.has(data.map_quality) && shape === "LineString" &&
        Array.isArray(coordinates) && coordinates.length >= 2 && coordinates.every(validPosition)) {
        const { map_quality, penalty_points, potholes, speed_bumps, passages } = data;
        if (!Number.isFinite(penalty_points) || penalty_points < 0 ||
            ![potholes, speed_bumps].every(value => Number.isSafeInteger(value) && value >= 0) ||
            !Number.isSafeInteger(passages) || passages < 1) return null;
        properties = { kind, speed_kmh, map_quality, penalty_points, potholes, speed_bumps, passages };
    } else if (kind === "event" && eventTypes.has(data.type) && shape === "Point" && validPosition(coordinates)) {
        properties = { kind, type: data.type, speed_kmh };
    } else {
        return null;
    }
    return { type, id, geometry: { type: shape, coordinates }, properties };
}

function viewportBox() {
    const bounds = map.getBounds();
    const raw = [bounds.getWest(), bounds.getSouth(), bounds.getEast(), bounds.getNorth()];
    if (!raw.every(Number.isFinite)) return { error: "invalidViewport" };
    const box = raw.map((value, i) => boundedCoordinate(value, i % 2 === 0 ? 180 : 90));
    const [west, south, east, north] = box;
    if (east <= west || north <= south) return { error: "invalidViewport" };
    if (east - west > maxBoxSpan + Number.EPSILON * 180 || north - south > maxBoxSpan + Number.EPSILON * 180) {
        return { error: "zoom" };
    }
    return { bbox: box.join(",") };
}

async function getPage(bbox, after, signal, forceRefresh) {
    const params = new URLSearchParams({ bbox });
    if (after) params.set("after", after);
    let response;
    try {
        response = await fetch(`/v1/public/map/observations?${params}`, {
            headers: { Accept: "application/geo+json, application/json" },
            cache: forceRefresh ? "reload" : "default",
            credentials: "omit",
            redirect: "error",
            signal,
        });
    } catch {
        throw new Error("networkError");
    }
    if (response.status === 429) throw new Error("rateLimit");
    if (response.status >= 500) throw new Error("serverError");
    if (!response.ok) throw new Error("requestError");

    let page;
    try {
        page = await response.json();
    } catch {
        throw new Error("malformed");
    }
    if (page?.type !== "FeatureCollection" || !Array.isArray(page.features) ||
        (page.next_cursor != null && (typeof page.next_cursor !== "string" || !uuid.test(page.next_cursor)))) {
        throw new Error("malformed");
    }
    return page;
}

function cancelRequest() {
    clearTimeout(timer);
    pending?.abort();
    pending = undefined;
}

function clearMap() {
    popup?.remove();
    map?.getSource(source)?.setData(collection([]));
}

async function loadViewport(forceRefresh = false) {
    cancelRequest();
    if (!mapReady || activeView !== "map") return;
    const { bbox, error } = viewportBox();
    if (error) {
        clearMap();
        showStatus(error, error !== "zoom");
        return;
    }

    const request = pending = new AbortController();
    const features = new Map();
    const cursors = new Set();
    let after;
    showStatus("loading");
    try {
        for (let i = 0; i < maxPages; i++) {
            const page = await getPage(bbox, after, request.signal, forceRefresh);
            if (pending !== request) return;
            for (const entry of page.features) {
                const feature = parseFeature(entry);
                if (feature && !features.has(feature.id)) features.set(feature.id, feature);
            }
            after = page.next_cursor;
            if (!after) break;
            if (cursors.has(after)) throw new Error("malformed");
            cursors.add(after);
        }
        popup?.remove();
        map.getSource(source).setData(collection([...features.values()]));
        showStatus(after ? "limited" : features.size ? "loaded" : "empty");
    } catch (error) {
        if (pending !== request) return;
        showStatus(Object.hasOwn(messages[language], error.message) ? error.message : "requestError", true);
    } finally {
        if (pending === request) pending = undefined;
    }
}

function details(data) {
    const content = document.createElement("div");
    const title = document.createElement("h3");
    const list = document.createElement("dl");
    const segment = data.kind === "segment";
    title.textContent = t(segment ? "section" : data.type);
    const rows = segment ? [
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
        layers: ["road-events", "measured-roads"],
    });
}

function inspect(event) {
    const feature = queryFeatures(event.point)[0];
    if (!feature) return;
    popup?.remove();
    selected = feature.properties;
    popup = new maplibregl.Popup({ className: "observation-popup" })
        .setLngLat(selected.kind === "event" ? feature.geometry.coordinates : event.lngLat)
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
    map.setFilter("road-speeds", roadFilter);
    map.setLayoutProperty("road-speeds", "visibility", speedToggle.checked ? "visible" : "none");
}

function addSpeedLayer() {
    map.addLayer({
        id: "road-speeds", source, type: "symbol", filter: isSegment,
        paint: { "text-color": "#000", "text-halo-color": "#fff", "text-halo-width": 2 },
        layout: {
            "symbol-placement": "line-center",
            "text-field": ["concat", ["to-string", ["round", ["get", "speed_kmh"]]], " km/h"],
            "text-font": ["Noto Sans Regular"], "text-size": 12, visibility: "none",
        },
    });
}

function selectPlace(item, level) {
    mapTarget = { bounds: item.bounds, maxZoom: placeZoom[level] };
    switchView("map");
    tabs.find(tab => tab.dataset.view === "map").focus({ preventScroll: true });
    document.getElementById("map").scrollIntoView({ block: "nearest" });
}

function applyMapTarget() {
    if (!mapReady || activeView !== "map" || !mapTarget) return;
    const target = mapTarget;
    mapTarget = null;
    focusMap(map, target, mapPadding());
}

/** Keeps fitted places clear of the controls floating over the map. */
function mapPadding(gap = 24) {
    const { width, height } = map.getContainer().getBoundingClientRect();
    const panel = routePanel.hidden ? null : routePanel.getBoundingClientRect();
    const beside = panel && panel.width < width / 2;
    const covered = beside ? mapTools.firstElementChild : mapTools;
    const top = covered.getBoundingClientRect().bottom - map.getContainer().getBoundingClientRect().top;
    return {
        top: Math.min(top + gap, height / 2),
        left: beside ? Math.min(panel.width + gap * 2, width / 2) : gap,
        right: gap, bottom: Math.min(gap * 2, height / 4),
    };
}

function togglePanel(button, panel, open) {
    panel.hidden = !open;
    button.setAttribute("aria-expanded", String(open));
}

function storedLegend() {
    try {
        return localStorage.getItem(legendPreference) === "shown";
    } catch {
        return false;
    }
}

function initMap() {
    if (!window.maplibregl) {
        showStatus("mapError", true);
        return;
    }
    try {
        map = new maplibregl.Map({
            container: "map", style: styleUrl, bounds: pilotBounds,
            fitBoundsOptions: { padding: { top: 72, right: 24, bottom: 48, left: 24 }, maxZoom: 12 },
            renderWorldCopies: false, dragRotate: false, pitchWithRotate: false,
        });
    } catch {
        showStatus("mapError", true);
        return;
    }
    map.addControl(new maplibregl.NavigationControl({ showCompass: false }), "bottom-right");
    updateMapLabels();
    map.on("error", () => {
        if (!mapReady) {
            showStatus("mapError", true);
        }
    });
    map.on("load", () => {
        addObservationLayers(map, collection([]));
        addSpeedLayer();
        mapReady = true;
        routePlanner = createRoutePlanner({
            root: document.querySelector("#route-planner"),
            map,
            getPadding: mapPadding,
        });
        routePlanner.setLanguage(language);
        routeToggle.disabled = false;
        updateLayers();
        updateMapLabels();
        applyMapTarget();
        loadViewport();
    });
    map.on("movestart", () => {
        cancelRequest();
        if (!mapReady || activeView !== "map") return;
        popup?.remove();
        showStatus("moving");
    });
    map.on("moveend", () => {
        if (mapReady && activeView === "map") {
            clearTimeout(timer);
            timer = setTimeout(loadViewport, 250);
        }
    });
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
    document.body.dataset.view = view;
    if (view !== "charts") charts.hide();
    if (view === "map" || view === "charts") statistics.hide();
    if (view === "map") {
        map?.resize();
        applyMapTarget();
        loadViewport();
    } else {
        cancelRequest();
        if (view === "charts") {
            charts.show();
            return;
        }
        document.getElementById(`view-${view}`).append(statisticsRoot);
        statistics.show(view);
    }
}

refresh.addEventListener("click", () => {
    if (activeView !== "map") {
        (activeView === "charts" ? charts : statistics).refresh();
        return;
    }
    loadViewport(true);
});
speedToggle.addEventListener("change", updateLayers);
routeToggle.addEventListener("click", () => togglePanel(routeToggle, routePanel, routePanel.hidden));
legendToggle.addEventListener("click", () => {
    togglePanel(legendToggle, legendPanel, legendPanel.hidden);
    try {
        localStorage.setItem(legendPreference, legendPanel.hidden ? "hidden" : "shown");
    } catch {
        // The legend still works when the browser blocks storage.
    }
});
document.querySelector("#about-open").addEventListener("click", () => aboutDialog.showModal());
aboutDialog.addEventListener("click", event => {
    if (event.target === aboutDialog) aboutDialog.close();
});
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
togglePanel(legendToggle, legendPanel, storedLegend());
initMap();
document.querySelector("#view-charts").append(chartsRoot);
document.querySelector("#view-cities").append(statisticsRoot);
statistics.show("cities");
