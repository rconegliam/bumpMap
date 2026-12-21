import { messages } from "./messages.js";
import { addObservationLayers, colors, source, styleUrl } from "./observation-layers.js";
import { sortableHeading } from "./table-sort.js";
import { focusMap, validBounds, validPoint } from "./map-target.js";

const municipal = {
    "pt-BR": {
        monitoring: "Monitoramento viário", dashboardIntro: "Acompanhe as medições e priorize vistorias nos trechos com maior pontuação de penalidade.",
        state: "Estado", city: "Município", chooseCity: "Escolha um município", openReport: "Relatório para PDF", backDashboard: "Voltar ao painel",
        printReport: "Imprimir / salvar PDF", summary: "Resumo", overview: "Mapa dos trechos medidos",
        topSegments: "Top 50 piores trechos", worstStreets: "Ruas com maior penalidade média",
        method: "As cores das linhas seguem a penalidade: até 25 pontos pela rugosidade do pavimento e 20 por buraco em cada medição. Lombadas aparecem como marcadores e em contagens; nem elas nem a velocidade somam pontos. A quilometragem inclui medições repetidas e serve de base para lombadas por km. A distribuição de qualidade conta trechos observados do OpenStreetMap. Pontuação maior indica prioridade para vistoria, não laudo técnico.",
        km: "Km medidos", passages: "Viagens registradas", potholes: "Buracos", speed_bumps: "Lombadas",
        speed_bumps_per_km: "Lombadas por km",
        lastUpdate: "Último recebimento conhecido", unavailable: "Sem data registrada",
        generated: "Emitido em", period: "Período: todo o histórico disponível",
        street: "Rua", penalty: "Penalidade", quality: "Qualidade", location: "Coordenadas", segments: "Trechos",
        loading: "Carregando medições…", failure: "Não foi possível carregar as medições.",
        empty: "Ainda não há medições para esta classificação.", retry: "Tentar novamente",
    },
    en: {
        monitoring: "Road monitoring", dashboardIntro: "Review measurements and prioritize inspections on the segments with the highest penalty scores.",
        state: "State", city: "Municipality", chooseCity: "Choose a municipality", openReport: "Report for PDF", backDashboard: "Back to dashboard",
        printReport: "Print / save PDF", summary: "Summary", overview: "Map of measured segments",
        topSegments: "50 worst road segments", worstStreets: "Streets with highest average penalty",
        method: "Line colors reflect the penalty: up to 25 points for pavement roughness and 20 per pothole in each measurement. Speed bumps appear as markers and in counts; neither they nor travel speed add points. Measured distance includes repeat observations and is used to calculate speed bumps per km. The quality breakdown counts observed OpenStreetMap segments. Higher scores suggest inspection priorities and are not an engineering assessment.",
        km: "Measured km", passages: "Recorded trips", potholes: "Potholes", speed_bumps: "Speed bumps",
        speed_bumps_per_km: "Speed bumps per km",
        lastUpdate: "Latest known receipt", unavailable: "No date recorded",
        generated: "Issued", period: "Period: all available history",
        street: "Street", penalty: "Penalty", quality: "Quality", location: "Coordinates", segments: "Segments",
        loading: "Loading measurements…", failure: "Could not load the measurements.",
        empty: "There are no measurements to rank yet.", retry: "Try again",
    },
};

const byId = id => document.getElementById(id);
const params = new URLSearchParams(location.search);
const report = location.pathname === "/painel/relatorio";
const stateControl = byId("municipal-state");
const cityControl = byId("municipal-city");
const status = byId("municipal-status");
const content = byId("municipal-content");
const overview = byId("municipal-overview");
const qualityKeys = ["good", "fair", "poor", "bad"];
let language = params.get("lang") === "en" ? "en" : "pt-BR";
let selected = params.get("city");
let request;
let citiesRequest;
let data;
let map;
let popup;
let mapReady = false;
let mapStarted = false;
let mapTarget;
const generatedAt = new Date();
const tableSorts = new Map();

const t = key => municipal[language][key] ?? messages[language][key];
const number = value => new Intl.NumberFormat(language, { maximumFractionDigits: 2 }).format(value);
const date = value => new Intl.DateTimeFormat(language, {
    dateStyle: "medium", timeStyle: "short", timeZone: "America/Sao_Paulo",
}).format(new Date(value));
const element = (tag, text) => Object.assign(document.createElement(tag), text === undefined ? {} : { textContent: text });
const svg = tag => document.createElementNS("http://www.w3.org/2000/svg", tag);

function speedBumpsPerKm({ speed_bumps, km }) {
    if (km <= 0) return "—";
    const rate = speed_bumps / km;
    const minimum = 0.01;
    return rate > 0 && rate < minimum ? `< ${number(minimum)}` : number(rate);
}

function url(path) {
    const search = new URLSearchParams();
    if (selected) search.set("city", selected);
    if (language === "en") search.set("lang", language);
    return search.size ? path + "?" + search : path;
}

function translate() {
    document.documentElement.lang = language;
    for (const node of document.querySelectorAll("[data-text]")) node.textContent = t(node.dataset.text);
    for (const node of document.querySelectorAll("[data-label]")) node.setAttribute("aria-label", t(node.dataset.label));
    for (const button of document.querySelectorAll("[data-language]")) {
        button.setAttribute("aria-pressed", String(button.dataset.language === language));
    }
    const title = report ? t("topSegments") : t("municipalDashboard");
    document.querySelector("h1").textContent = title;
    document.title = `BumpMap — ${title}${data ? ` — ${data.city.name}` : ""}`;
    byId("municipal-report").href = url("/painel/relatorio");
    byId("municipal-back").href = url("/painel");
}

function applyMapTarget() {
    if (!mapReady || !mapTarget) return;
    const target = mapTarget;
    mapTarget = undefined;
    popup?.remove();
    focusMap(map, target, 28);
    byId("municipal-map").scrollIntoView({ block: "nearest" });
}

function mapLink(label, target) {
    if (!target) return label;
    const link = element(report ? "a" : "button", label);
    link.className = "map-link";
    if (report) {
        const search = new URLSearchParams(target.bounds ? { bounds: target.bounds.join(","), zoom: target.maxZoom }
            : { lat: target.center[1], lon: target.center[0], zoom: target.zoom });
        link.href = "/?" + search;
    } else {
        link.type = "button";
        link.addEventListener("click", () => {
            mapTarget = target;
            applyMapTarget();
        });
    }
    return link;
}

function segmentLink(row, name) {
    const { latitude, longitude } = row;
    if (!validPoint(longitude, latitude)) return name ? row.name : "—";
    const label = name ? row.name : `${latitude.toFixed(5)}, ${longitude.toFixed(5)}`;
    return mapLink(label, { center: [longitude, latitude], zoom: 17 });
}

function boundsLink(label, bounds, maxZoom) {
    return mapLink(label, validBounds(bounds) ? { bounds, maxZoom } : null);
}

function renderTable(root, rows, columns) {
    const focus = root.contains(document.activeElement) ? document.activeElement.dataset.sortColumn : null;
    root.replaceChildren();
    if (!rows.length) {
        root.append(element("p", t("empty")));
        return;
    }
    const table = element("table");
    const head = table.createTHead().insertRow();
    const { column, direction } = tableSorts.get(root) ?? { column: "penalty", direction: "desc" };
    const ordered = rows.map((row, index) => ({ row, rank: index + 1 }));
    if (tableSorts.has(root)) {
        const compareText = new Intl.Collator(language, { numeric: true }).compare;
        const value = columns.find(([key]) => key === column)[2];
        ordered.sort((a, b) => {
            const left = value(a.row, a.rank);
            const right = value(b.row, b.rank);
            const comparison = column === "location" ? left[0] - right[0] || left[1] - right[1]
                : typeof left === "number" ? left - right : compareText(left, right);
            return (direction === "asc" ? comparison : -comparison) || a.rank - b.rank;
        });
    }
    for (const [key] of columns) {
        const cell = element("th");
        sortableHeading(cell, key, key === "#" ? "#" : t(key), column, direction, language, (column, direction) => {
            tableSorts.set(root, { column, direction });
            renderTable(root, rows, columns);
        });
        head.append(cell);
    }
    const body = table.createTBody();
    for (const { row, rank } of ordered) {
        const tr = body.insertRow();
        for (const [, display] of columns) tr.insertCell().append(display(row, rank));
    }
    root.append(table);
    if (focus) head.querySelector(`button[data-sort-column="${focus}"]`)?.focus({ preventScroll: true });
}

function drawOverview() {
    const [west, south, east, north] = data.bounds;
    const cosine = Math.cos((north + south) * Math.PI / 360);
    const scale = Math.min(680 / ((east - west) * cosine), 226 / (north - south));
    const project = ([lon, lat]) => [
        (360 + (lon - (east + west) / 2) * cosine * scale).toFixed(2),
        (130 + ((south + north) / 2 - lat) * scale).toFixed(2),
    ];
    const nodes = data.map.features.flatMap(({ geometry, properties }) => {
        if (geometry.type === "Point") {
            const circle = svg("circle");
            const [x, y] = project(geometry.coordinates);
            for (const [key, value] of Object.entries({ cx: x, cy: y, r: 3, fill: colors[properties.type] })) {
                circle.setAttribute(key, value);
            }
            return [circle];
        }
        const parts = geometry.type === "MultiLineString" ? geometry.coordinates : [geometry.coordinates];
        return parts.map(points => {
            const line = svg("polyline");
            line.setAttribute("points", points.map(point => project(point).join(",")).join(" "));
            line.setAttribute("stroke", colors[properties.map_quality]);
            return line;
        });
    });
    const northLabel = svg("text");
    northLabel.setAttribute("x", "691");
    northLabel.setAttribute("y", "24");
    northLabel.textContent = "↑ N";
    overview.replaceChildren(...nodes, northLabel);
}

function render() {
    translate();
    if (!data) return;
    const { summary } = data;
    const metrics = {
        km: number(summary.km),
        passages: number(summary.passages),
        potholes: number(summary.potholes),
        speed_bumps: number(summary.speed_bumps),
        speed_bumps_per_km: speedBumpsPerKm(summary),
    };
    const kpis = byId("municipal-kpis");
    kpis.replaceChildren(...Object.entries(metrics).map(([key, value]) => {
        const tile = element("div");
        tile.append(element("dt", t(key)), element("dd", value));
        return tile;
    }));
    byId("municipal-updated").textContent = `${t("lastUpdate")}: ${summary.last_update ? date(summary.last_update) : t("unavailable")}`;
    const cityLink = boundsLink(data.city.name, data.bounds, 12);
    if (report) {
        byId("report-meta").replaceChildren(cityLink, ` · ${t("generated")} ${date(generatedAt)} · ${t("period")}`);
    } else {
        byId("municipal-city-map").replaceChildren(cityLink);
        byId("municipal-city-map").hidden = false;
    }
    const total = qualityKeys.reduce((sum, key) => sum + summary.quality[key], 0);
    byId("municipal-quality").replaceChildren(...qualityKeys.map(key => {
        const item = element("li");
        const swatch = element("span");
        swatch.className = `swatch ${key}`;
        const percentage = new Intl.NumberFormat(language, { style: "percent", maximumFractionDigits: 1 })
            .format(total ? summary.quality[key] / total : 0);
        item.append(swatch, `${t(key)}: ${number(summary.quality[key])} (${percentage})`);
        return item;
    }));
    const rank = ["#", (_, rank) => String(rank), (_, rank) => rank];
    const name = row => row.name;
    const field = key => [key, row => number(row[key]), row => row[key]];
    renderTable(byId("municipal-segments"), data.segments, [
        rank, ["street", row => segmentLink(row, true), name],
        field("penalty"), ["quality", row => t(row.quality), row => qualityKeys.indexOf(row.quality)],
        field("potholes"),
        field("speed_bumps"), field("passages"), ["location", row => segmentLink(row, false), row => [row.latitude, row.longitude]],
    ]);
    renderTable(byId("municipal-streets"), data.streets, [
        rank, ["street", row => boundsLink(row.name, row.bounds, 16), name],
        field("penalty"), field("segments"), field("potholes"), field("speed_bumps"),
    ]);
    drawOverview();
}

function renderMap() {
    if (!data || !mapReady) return;
    const [west, south, east, north] = data.bounds;
    popup?.remove();
    map.getSource(source).setData(data.map);
    map.resize();
    if (mapTarget) applyMapTarget();
    else map.fitBounds([[west, south], [east, north]], { padding: 28, maxZoom: 15, duration: 0 });
}

function initMap() {
    if (report || mapStarted) return;
    mapStarted = true;
    const script = element("script");
    script.src = "https://unpkg.com/maplibre-gl@4.7.1/dist/maplibre-gl.js";
    script.integrity = "sha384-SYKAG6cglRMN0RVvhNeBY0r3FYKNOJtznwA0v7B5Vp9tr31xAHsZC0DqkQ/pZDmj";
    script.crossOrigin = "anonymous";
    script.addEventListener("load", () => {
        try {
            const [west, south, east, north] = data.bounds;
            map = new maplibregl.Map({
                container: "municipal-map", style: styleUrl, renderWorldCopies: false,
                dragRotate: false, pitchWithRotate: false,
                bounds: [[west, south], [east, north]], fitBoundsOptions: { padding: 28, maxZoom: 15 },
            });
        } catch { return; }
        map.addControl(new maplibregl.NavigationControl({ showCompass: false }), "top-right");
        map.once("load", () => {
            addObservationLayers(map, data?.map ?? { type: "FeatureCollection", features: [] });
            mapReady = true;
            document.body.classList.add("map-ready");
            renderMap();
        });
        map.on("click", event => {
            if (!mapReady) return;
            const feature = map.queryRenderedFeatures(event.point, { layers: ["road-events", "measured-roads"] })[0];
            if (!feature) return;
            const { name, type, map_quality, penalty_points } = feature.properties;
            const detail = type ? t(type) : `${t(map_quality)} · ${number(penalty_points)}`;
            popup?.remove();
            popup = new maplibregl.Popup().setLngLat(event.lngLat).setText(`${name} — ${detail}`).addTo(map);
        });
    });
    document.head.append(script);
}

function showStatus(key, action = load) {
    status.textContent = key ? t(key) : "";
    if (key === "failure") {
        const retry = element("button", t("retry"));
        retry.type = "button";
        retry.addEventListener("click", () => action());
        status.append(" ", retry);
    }
}

function cityOptions(cities) {
    return cities.map(city => new Option(city.name, city.id));
}

// Lists the chosen state's cities without replacing the report on screen.
async function loadCities() {
    citiesRequest?.abort();
    const active = citiesRequest = new AbortController();
    const state = stateControl.value;
    cityControl.disabled = true;
    if (!content.hidden) showStatus();
    try {
        const query = new URLSearchParams({ parent: state });
        const response = await fetch("/v1/public/map/statistics/areas?" + query, { signal: active.signal });
        if (!response.ok) throw new Error(String(response.status));
        const names = new Intl.Collator(language);
        const cities = (await response.json()).sort((a, b) => names.compare(a.name, b.name));
        if (active.signal.aborted) return;
        const placeholder = Object.assign(new Option(t("chooseCity"), ""), { disabled: true });
        placeholder.dataset.text = "chooseCity";
        cityControl.replaceChildren(placeholder, ...cityOptions(cities));
        cityControl.value = cities.some(city => city.id === selected) ? selected : "";
        cityControl.disabled = false;
    } catch {
        if (!active.signal.aborted) showStatus("failure", loadCities);
    }
}

async function load() {
    citiesRequest?.abort();
    request?.abort();
    const active = request = new AbortController();
    mapTarget = undefined;
    byId("municipal-city-map").hidden = true;
    stateControl.disabled = cityControl.disabled = true;
    content.hidden = byId("municipal-print").hidden = byId("municipal-report").hidden = true;
    showStatus("loading");
    try {
        const response = await fetch(url("/v1/public/map/municipal"), { signal: active.signal });
        if (!response.ok) throw new Error(String(response.status));
        const result = await response.json();
        if (active.signal.aborted) return;
        data = result;
        selected = data.city.id;
        stateControl.replaceChildren(...cityOptions(data.states));
        stateControl.value = data.city.state_id;
        cityControl.replaceChildren(...cityOptions(data.cities));
        cityControl.value = selected;
        content.hidden = false;
        byId("municipal-print").hidden = !report;
        byId("municipal-report").hidden = report;
        showStatus();
        render();
        initMap();
        renderMap();
    } catch {
        if (!active.signal.aborted) {
            data = undefined;
            showStatus("failure");
        }
    } finally {
        if (!active.signal.aborted) {
            stateControl.disabled = !stateControl.options.length;
            cityControl.disabled = !cityControl.options.length;
        }
    }
}

document.body.classList.toggle("report", report);
byId("report-meta").hidden = byId("municipal-back").hidden = !report;
stateControl.addEventListener("change", loadCities);
cityControl.addEventListener("change", () => {
    selected = cityControl.value;
    history.replaceState(null, "", url(location.pathname));
    load();
});
for (const button of document.querySelectorAll("[data-language]")) button.addEventListener("click", () => {
    language = button.dataset.language;
    history.replaceState(null, "", url(location.pathname));
    if (data) render();
    else {
        translate();
        showStatus(cityControl.disabled && !status.querySelector("button") ? "loading" : "failure");
    }
});
byId("municipal-print").addEventListener("click", () => window.print());
translate();
load();
