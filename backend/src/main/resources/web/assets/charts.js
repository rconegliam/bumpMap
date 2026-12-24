import { validBounds } from "./map-target.js";

const levels = ["street", "city", "state", "country"];
const areaLevels = ["country", "state", "city"];
const qualities = ["good", "fair", "poor", "bad"];
const ranks = ["poor_share", "average_penalty_points", "potholes_per_km", "speed_bumps_per_km"];
// Each kind of obstacle: its class, its count and its rate.
const obstacles = [["pothole", "potholes", "potholes_per_km"], ["speed_bump", "speed_bumps", "speed_bumps_per_km"]];
const defaults = { days: "", level: "city", rank: "poor_share", min: "10", limit: "10" };
const noAreas = { country: "", state: "", city: "" };
const plural = (count, one, many) => count === 1 ? one : many;

const messages = {
    "pt-BR": {
        title: "Gráficos de qualidade das vias",
        note: "Cada trecho medido é classificado pela penalidade, que combina rugosidade do pavimento e buracos. As lombadas são contadas à parte e não mudam a classificação. Passagens repetidas no mesmo lugar contam de novo. O período usa a data em que a medição chegou ao BumpMap.",
        days: "Período", days_: "Todo o período", days_7: "Últimos 7 dias", days_30: "Últimos 30 dias",
        days_90: "Últimos 90 dias", days_365: "Últimos 12 meses",
        level: "Agrupar por", street: "Rua", city: "Cidade", state: "Estado", country: "País",
        allCountries: "Todos os países", allStates: "Todos os estados", allCities: "Todas as cidades",
        chooseState: "Escolha um estado",
        rank: "Ordenar por", poor_share: "Trechos ruins ou péssimos", average_penalty_points: "Penalidade média",
        potholes_per_km: "Buracos por km", speed_bumps_per_km: "Lombadas por km",
        min: "Amostra mínima", min_1: "Sem mínimo", min_10: "10 trechos", min_50: "50 trechos",
        min_100: "100 trechos", min_500: "500 trechos",
        limit: "Mostrar", limit_10: "10 lugares", limit_25: "25 lugares", limit_50: "50 lugares",
        clear: "Limpar filtros",
        good: "Boa", fair: "Regular", poor: "Ruim", bad: "Péssima", pothole: "Buracos", speed_bump: "Lombadas",
        segment_count: "Trechos medidos", observed_km: "Distância medida (km)",
        potholes: "Buracos", speed_bumps: "Lombadas",
        potholes_count: (count, format) => `${format(count)} ${plural(count, "buraco", "buracos")}`,
        speed_bumps_count: (count, format) => `${format(count)} ${plural(count, "lombada", "lombadas")}`,
        allSegments: "Todos os trechos filtrados",
        overall: "Qualidade de todos os trechos filtrados",
        worst_street: "Piores ruas", worst_city: "Piores cidades",
        worst_state: "Piores estados", worst_country: "Piores países",
        bumps_street: "Ruas com mais lombadas", bumps_city: "Cidades com mais lombadas",
        bumps_state: "Estados com mais lombadas", bumps_country: "Países com mais lombadas",
        shares: "Proporção de qualidade dos trechos",
        obstacles: "Buracos e lombadas por km",
        sameOrder: "Mesma ordem do primeiro gráfico",
        openMap: "Selecione um nome para ver no mapa", openCities: "Selecione um nome para ver as cidades",
        openStates: "Selecione um nome para ver os estados", openStreets: "Selecione um nome para ver as ruas",
        table: "Ver os dados em tabela", place: "Local",
        loading: "Carregando gráficos…",
        areaError: "Não foi possível carregar os filtros geográficos. Use Atualizar para tentar novamente.",
        requestError: "Não foi possível carregar os gráficos. Use Atualizar para tentar novamente.",
        empty: "Nenhuma medição com estes filtros.",
        noPlaces: "Nenhum lugar com a amostra mínima escolhida.",
        shown: (count, total, level, format) => `Mostrando ${format(count)} de ${format(total)} ${{
            street: plural(total, "rua", "ruas"), city: plural(total, "cidade", "cidades"),
            state: plural(total, "estado", "estados"), country: plural(total, "país", "países"),
        }[level]}.`,
        left: (count, min, format) => `${format(count)} ${plural(count, "lugar", "lugares")} com menos de ${format(min)} trechos ${
            plural(count, "ficou", "ficaram")} de fora.`,
    },
    en: {
        title: "Road quality charts",
        note: "Each measured segment is rated by its penalty, which combines pavement roughness and potholes. Speed bumps are counted separately and do not change the rating. Repeat trips over the same place count again. The period uses the date each measurement reached BumpMap.",
        days: "Period", days_: "All time", days_7: "Last 7 days", days_30: "Last 30 days",
        days_90: "Last 90 days", days_365: "Last 12 months",
        level: "Group by", street: "Street", city: "City", state: "State", country: "Country",
        allCountries: "All countries", allStates: "All states", allCities: "All cities",
        chooseState: "Choose a state",
        rank: "Sort by", poor_share: "Poor or bad segments", average_penalty_points: "Average penalty",
        potholes_per_km: "Potholes per km", speed_bumps_per_km: "Speed bumps per km",
        min: "Minimum sample", min_1: "No minimum", min_10: "10 segments", min_50: "50 segments",
        min_100: "100 segments", min_500: "500 segments",
        limit: "Show", limit_10: "10 places", limit_25: "25 places", limit_50: "50 places",
        clear: "Clear filters",
        good: "Good", fair: "Fair", poor: "Poor", bad: "Bad", pothole: "Potholes", speed_bump: "Speed bumps",
        segment_count: "Measured segments", observed_km: "Measured distance (km)",
        potholes: "Potholes", speed_bumps: "Speed bumps",
        potholes_count: (count, format) => `${format(count)} ${plural(count, "pothole", "potholes")}`,
        speed_bumps_count: (count, format) => `${format(count)} ${plural(count, "speed bump", "speed bumps")}`,
        allSegments: "All filtered segments",
        overall: "Quality of all filtered segments",
        worst_street: "Worst streets", worst_city: "Worst cities",
        worst_state: "Worst states", worst_country: "Worst countries",
        bumps_street: "Streets with the most speed bumps", bumps_city: "Cities with the most speed bumps",
        bumps_state: "States with the most speed bumps", bumps_country: "Countries with the most speed bumps",
        shares: "Share of segments by quality",
        obstacles: "Potholes and speed bumps per km",
        sameOrder: "Same order as the first chart",
        openMap: "Select a name to see it on the map", openCities: "Select a name to see its cities",
        openStates: "Select a name to see its states", openStreets: "Select a name to see its streets",
        table: "Show data as a table", place: "Place",
        loading: "Loading charts…",
        areaError: "Could not load geographic filters. Use Refresh to try again.",
        requestError: "Could not load the charts. Use Refresh to try again.",
        empty: "No measurements match these filters.",
        noPlaces: "No places have the chosen minimum sample.",
        shown: (count, total, level, format) => `Showing ${format(count)} of ${format(total)} ${{
            street: plural(total, "street", "streets"), city: plural(total, "city", "cities"),
            state: plural(total, "state", "states"), country: plural(total, "country", "countries"),
        }[level]}.`,
        left: (count, min, format) => `${format(count)} ${plural(count, "place", "places")} with fewer than ${format(min)} segments ${
            plural(count, "was", "were")} left out.`,
    },
};
const allAreas = { country: "allCountries", state: "allStates", city: "allCities" };
const hints = { street: "openMap", city: "openStreets", state: "openCities", country: "openStates" };

const validSummary = value => [value?.segment_count, value?.observed_km, value?.average_penalty_points,
    value?.potholes, value?.speed_bumps, ...qualities.map(key => value?.quality?.[key])].every(Number.isFinite) && value.segment_count > 0;
const validPage = data => Array.isArray(data?.items) && Number.isSafeInteger(data.total) &&
    Number.isSafeInteger(data.small_samples) && (data.overall == null || validSummary(data.overall)) &&
    data.items.every(item => typeof item?.id === "string" && typeof item.name === "string" && validSummary(item.summary));

async function getJson(path, signal) {
    const response = await fetch(`/v1/public/map/statistics/${path}`, {
        headers: { Accept: "application/json" },
        cache: "no-store",
        credentials: "omit",
        redirect: "error",
        signal,
    });
    if (!response.ok) throw new Error("request failed");
    return response.json();
}

export function createCharts(root, { onSelectPlace } = {}) {
    const element = (tag, className, ...children) => {
        const node = document.createElement(tag);
        if (className) node.className = className;
        node.append(...children);
        return node;
    };
    const text = (tag, className, value) => element(tag, className, value);
    const labels = [];
    const label = (node, key) => {
        labels.push([node, key]);
        return node;
    };

    let language = "pt-BR";
    let visible = false;
    let choices = { ...defaults };
    let filters = { ...noAreas };
    let page;
    // The level and rank of the page on screen, which stays there while another one loads.
    let shown = { ...defaults };
    let state = "loading";
    let pending;
    let areas;
    const loadedStates = new Set();
    let areasPending = false;
    let areasFailed = false;
    let formats;
    const t = key => messages[language][key];
    const visibleAreas = () => areaLevels.filter(key => levels.indexOf(key) > levels.indexOf(choices.level));

    const controls = element("div", "stats-controls charts-controls");
    function field(key) {
        const input = element("select");
        controls.append(element("label", "", label(element("span"), key), input));
        return input;
    }
    function choice(key, values, textKey) {
        const input = field(key);
        for (const value of values) {
            const option = label(element("option"), textKey(value));
            option.value = value;
            input.append(option);
        }
        input.value = choices[key];
        input.addEventListener("change", () => {
            choices[key] = input.value;
            load();
        });
        return input;
    }
    const inputs = {
        days: choice("days", ["", "7", "30", "90", "365"], value => `days_${value}`),
        level: choice("level", levels, value => value),
    };
    const areaInputs = Object.fromEntries(areaLevels.map(key => [key, field(key)]));
    inputs.rank = choice("rank", ranks, value => value);
    inputs.min = choice("min", ["1", "10", "50", "100", "500"], value => `min_${value}`);
    inputs.limit = choice("limit", ["10", "25", "50"], value => `limit_${value}`);
    const clear = label(element("button", "charts-clear"), "clear");
    clear.type = "button";
    controls.append(clear);

    const status = element("p", "stats-status charts-status");
    status.setAttribute("role", "status");
    const tiles = element("dl", "charts-tiles");
    const overallBar = element("div", "charts-overall-bar");
    overallBar.setAttribute("role", "img");
    const overall = element("figure", "charts-card",
        element("figcaption", "", label(element("h3"), "overall")), overallBar, legend(qualities));
    const worstTitle = element("h3");
    worstTitle.tabIndex = -1;
    const worstNote = element("p", "charts-subtitle");
    const worstRows = element("ol", "charts-rows");
    const shareRows = element("ol", "charts-rows charts-shares");
    const axis = element("div", "charts-axis");
    axis.setAttribute("aria-hidden", "true");
    const obstacleRows = element("ol", "charts-rows charts-obstacles");
    const places = element("div", "charts-pair",
        element("figure", "charts-card", element("figcaption", "", worstTitle, worstNote), worstRows),
        element("figure", "charts-card", element("figcaption", "", label(element("h3"), "shares"),
            label(element("p", "charts-subtitle"), "sameOrder")), shareRows, axis, legend(qualities)),
        element("figure", "charts-card charts-wide", element("figcaption", "", label(element("h3"), "obstacles"),
            label(element("p", "charts-subtitle"), "sameOrder")), legend(obstacles.map(([key]) => key)), obstacleRows));
    const placeLists = [worstRows, shareRows, obstacleRows];
    const tableRegion = element("div", "stats-results");
    tableRegion.setAttribute("role", "region");
    tableRegion.tabIndex = 0;
    const table = element("details", "charts-table", label(element("summary"), "table"), tableRegion);
    const body = element("div", "charts-body", tiles, overall, places, table);
    const tooltip = element("div", "charts-tooltip");
    tooltip.setAttribute("role", "tooltip");
    tooltip.hidden = true;
    root.classList.add("stats-panel", "charts-panel");
    root.replaceChildren(label(element("h2"), "title"), label(element("p", "stats-note"), "note"),
        controls, status, body, tooltip);
    root.hidden = true;

    function legend(keys) {
        const list = element("ul", "charts-legend");
        for (const key of keys) {
            list.append(element("li", "", element("span", `charts-key ${key}`), label(element("span"), key)));
        }
        return list;
    }

    const share = (summary, key) => summary.quality[key] / summary.segment_count;
    const poorShare = summary => share(summary, "poor") + share(summary, "bad");
    const rankValue = (summary, rank) => rank === "poor_share" ? poorShare(summary) : summary[rank] ?? 0;
    const rankText = (summary, rank) => rank === "poor_share"
        ? formats.percent.format(poorShare(summary)) : formats.decimal.format(rankValue(summary, rank));
    const worstName = () => t(`${shown.rank === "speed_bumps_per_km" ? "bumps" : "worst"}_${shown.level}`);
    const distribution = summary => qualities.map(key => `${t(key)} ${formats.percent.format(share(summary, key))}`).join(", ");
    const parents = item => levels.slice(levels.indexOf(shown.level) + 1).map(key => item[key]).filter(Boolean).join(", ");

    function showTooltip(name, summary, x, y) {
        const rows = element("dl");
        for (const key of qualities) {
            rows.append(element("dt", "", element("span", `charts-line ${key}`), t(key)),
                text("dd", "", `${formats.percent.format(share(summary, key))} (${formats.whole.format(summary.quality[key])})`));
        }
        for (const [key, value] of [
            ["average_penalty_points", formats.decimal.format(summary.average_penalty_points)],
            ...obstacles.map(([, count, rate]) =>
                [rate, `${rankText(summary, rate)} (${formats.whole.format(summary[count])})`]),
            ["segment_count", formats.whole.format(summary.segment_count)],
        ]) rows.append(text("dt", "", t(key)), text("dd", "", value));
        tooltip.replaceChildren(text("strong", "", name), rows);
        tooltip.hidden = false;
        const { width, height } = tooltip.getBoundingClientRect();
        tooltip.style.left = `${Math.max(8, Math.min(x + 14, document.documentElement.clientWidth - width - 8))}px`;
        tooltip.style.top = `${y + height + 22 > window.innerHeight ? Math.max(8, y - height - 14) : y + 14}px`;
    }

    function hideTooltip() {
        tooltip.hidden = true;
        for (const row of places.querySelectorAll("[data-active]")) delete row.dataset.active;
    }

    /** Shows a mark's values on hover, tap and keyboard focus. */
    function describe(node, name, summary, index) {
        const activate = (x, y) => {
            hideTooltip();
            if (index !== undefined) {
                for (const list of placeLists) list.children[index].dataset.active = "";
            }
            showTooltip(name, summary, x, y);
        };
        node.addEventListener("pointermove", event => activate(event.clientX, event.clientY));
        node.addEventListener("pointerdown", event => activate(event.clientX, event.clientY));
        node.addEventListener("pointerleave", event => {
            if (event.pointerType !== "touch") hideTooltip();
        });
        node.addEventListener("focusin", event => {
            if (!event.target.matches(":focus-visible")) return;
            const box = node.getBoundingClientRect();
            activate(box.left + box.width / 3, box.bottom - 10);
        });
        node.addEventListener("focusout", hideTooltip);
    }

    function qualityParts(summary) {
        return qualities.filter(key => summary.quality[key] > 0).map(key => {
            const part = element("span", key);
            part.style.flexGrow = summary.quality[key];
            return part;
        });
    }

    function placeName(item, link) {
        const name = element("div", "charts-name");
        if (link) {
            const button = text("button", "map-link", item.name);
            button.type = "button";
            button.addEventListener("click", () => open(item));
            name.append(button);
        } else {
            name.append(text("span", "", item.name));
        }
        const location = parents(item);
        if (location) name.append(text("span", "stats-location", location));
        return name;
    }

    const canOpen = item => shown.level !== "street" || (onSelectPlace && validBounds(item.bounds));

    /** Moves one level down, from a country to its states and so on until a street opens on the map. */
    function open(item) {
        hideTooltip();
        if (shown.level === "street") {
            onSelectPlace(item, "street");
            return;
        }
        if (shown.level === "country") filters = { ...noAreas, country: item.id };
        if (shown.level === "state") filters = { country: item.parent_id ?? "", state: item.id, city: "" };
        if (shown.level === "city") {
            const region = areas?.get(item.parent_id);
            filters = { country: region?.parent_id ?? filters.country, state: item.parent_id ?? "", city: item.id };
        }
        choices.level = inputs.level.value = levels[levels.indexOf(shown.level) - 1];
        renderAreas();
        load();
        worstTitle.focus({ preventScroll: true });
    }

    function renderTiles(summary) {
        tiles.replaceChildren(...[
            ["poor_share", rankText(summary, "poor_share")],
            ["average_penalty_points", rankText(summary, "average_penalty_points")],
            ...obstacles.map(([, count, rate]) =>
                [rate, rankText(summary, rate), t(`${count}_count`)(summary[count], formats.whole.format)]),
            ["segment_count", formats.whole.format(summary.segment_count)],
            ["observed_km", formats.whole.format(summary.observed_km)],
        ].map(([key, value, detail]) => element("div", "", text("dt", "", t(key)), text("dd", "", value),
            ...(detail ? [text("dd", "charts-detail", detail)] : []))));
    }

    function renderOverall(summary) {
        const parts = qualityParts(summary);
        for (const part of parts) part.append(text("span", "", formats.percent.format(share(summary, part.className))));
        const bar = element("div", "charts-overall-parts", ...parts);
        describe(bar, t("overall"), summary);
        overallBar.replaceChildren(bar);
        overallBar.setAttribute("aria-label", distribution(summary));
        fitOverallLabels();
    }

    /** A part too narrow for its share leaves it to the tooltip and the table. */
    function fitOverallLabels() {
        for (const value of overallBar.querySelectorAll(".charts-overall-parts > span > span")) {
            value.style.visibility = value.offsetWidth + 16 > value.parentElement.clientWidth ? "hidden" : "";
        }
    }

    /** One bar with its value, as long as its part of the highest value in the chart. */
    function track(summary, rank, highest, kind = "") {
        const number = text("span", "charts-value", rankText(summary, rank));
        if (kind) number.prepend(text("span", "visually-hidden", `${t(rank)}: `));
        const value = rankValue(summary, rank);
        if (!value) return element("div", "charts-track", number);
        const bar = element("span", `charts-bar ${kind}`);
        bar.style.setProperty("--size", value / highest);
        return element("div", "charts-track", bar, number);
    }

    function renderPlaces() {
        const highest = Math.max(...page.items.map(item => rankValue(item.summary, shown.rank)), 0);
        const mostObstacles = Math.max(...page.items.flatMap(item => obstacles.map(([, , rate]) => rankValue(item.summary, rate))), 0);
        worstTitle.textContent = worstName();
        worstNote.textContent = `${t(shown.rank)}. ${t(hints[shown.level])}.`;
        worstRows.dataset.rank = shown.rank;
        for (const list of placeLists) list.replaceChildren();
        for (const [index, item] of page.items.entries()) {
            const worst = element("li", "", placeName(item, canOpen(item)), track(item.summary, shown.rank, highest));
            const parts = element("div", "charts-parts", ...qualityParts(item.summary));
            parts.setAttribute("role", "img");
            parts.setAttribute("aria-label", distribution(item.summary));
            const shares = element("li", "", placeName(item, false), parts);
            const counted = element("li", "", placeName(item, false), element("div", "charts-tracks",
                ...obstacles.map(([key, , rate]) => track(item.summary, rate, mostObstacles, key))));
            for (const [list, row] of [[worstRows, worst], [shareRows, shares], [obstacleRows, counted]]) {
                list.append(row);
                describe(row, item.name, item.summary, index);
            }
        }
        axis.replaceChildren(...[0, 0.5, 1].map(value => text("span", "", formats.tick.format(value))));
    }

    function renderTable() {
        const shares = qualities.map(key => [t(key), summary => formats.percent.format(share(summary, key))]);
        const columns = [
            [t("poor_share"), summary => rankText(summary, "poor_share")],
            ...shares,
            [t("average_penalty_points"), summary => rankText(summary, "average_penalty_points")],
            ...obstacles.flatMap(([, count, rate]) => [
                [t(rate), summary => rankText(summary, rate)],
                [t(count), summary => formats.whole.format(summary[count])],
            ]),
            [t("segment_count"), summary => formats.whole.format(summary.segment_count)],
            [t("observed_km"), summary => formats.decimal.format(summary.observed_km)],
        ];
        const heading = (value, className) => {
            const cell = text("th", className, value);
            cell.scope = "col";
            return cell;
        };
        const rowHeading = (...content) => {
            const cell = element("th", "stats-place", ...content);
            cell.scope = "row";
            return cell;
        };
        const tableRow = (name, summary) =>
            element("tr", "", name, ...columns.map(([, value]) => text("td", "stats-number", value(summary))));
        const rows = page.items.map(item => {
            const place = rowHeading();
            if (onSelectPlace && validBounds(item.bounds)) {
                const link = text("button", "map-link", item.name);
                link.type = "button";
                const level = shown.level;
                link.addEventListener("click", () => onSelectPlace(item, level));
                place.append(link);
            } else {
                place.append(item.name);
            }
            const location = parents(item);
            if (location) place.append(text("span", "stats-location", location));
            return tableRow(place, item.summary);
        });
        const caption = text("caption", "", worstName());
        tableRegion.setAttribute("aria-label", caption.textContent);
        tableRegion.replaceChildren(element("table", "", caption,
            element("thead", "", element("tr", "", heading(t("place")), ...columns.map(([name]) => heading(name, "stats-number")))),
            element("tbody", "", ...rows),
            element("tfoot", "", tableRow(rowHeading(t("allSegments")), page.overall))));
    }

    function renderStatus() {
        const whole = value => formats.whole.format(value);
        let message;
        if (state !== "loaded") message = t(state);
        else if (!page.overall) message = t("empty");
        else {
            message = page.items.length ? t("shown")(page.items.length, page.total, shown.level, whole) : t("noPlaces");
            if (page.small_samples) message += ` ${t("left")(page.small_samples, Number(shown.min), whole)}`;
        }
        if (areasFailed) message += ` ${t("areaError")}`;
        status.textContent = message;
        status.dataset.error = String(state === "requestError" || areasFailed);
        body.setAttribute("aria-busy", String(state === "loading"));
    }

    function render() {
        hideTooltip();
        renderStatus();
        body.hidden = !page?.overall;
        if (body.hidden) return;
        renderTiles(page.overall);
        renderOverall(page.overall);
        places.hidden = table.hidden = !page.items.length;
        if (page.items.length) {
            renderPlaces();
            renderTable();
        }
    }

    function renderAreas() {
        const names = new Intl.Collator(language);
        const shownAreas = visibleAreas();
        for (const key of areaLevels) {
            const input = areaInputs[key];
            input.parentElement.hidden = !shownAreas.includes(key);
            const options = [...(areas?.values() ?? [])].filter(area => area.level === key && (
                key === "country" || (key === "state" ? !filters.country || area.parent_id === filters.country
                    : area.parent_id === filters.state)
            )).sort((a, b) => names.compare(a.name, b.name) || a.id.localeCompare(b.id));
            const option = (name, value) => {
                const node = text("option", "", name);
                node.value = value;
                return node;
            };
            const placeholder = key === "city" && !filters.state ? "chooseState" : allAreas[key];
            input.replaceChildren(option(t(placeholder), ""), ...options.map(area => option(area.name, area.id)));
            input.value = filters[key];
            input.disabled = !areas || (key === "city" && !loadedStates.has(filters.state));
        }
    }

    /** Lists countries and states once, and each state's cities when first needed: Brazil has 5,571. */
    async function loadAreas() {
        if (areasPending) return;
        const region = areas && visibleAreas().includes("city") ? filters.state : "";
        if (areas && (!region || loadedStates.has(region))) return;
        areasPending = true;
        areasFailed = false;
        try {
            const data = await getJson("areas" + (region ? `?${new URLSearchParams({ parent: region })}` : ""));
            if (!Array.isArray(data) || !data.every(area => typeof area?.id === "string" &&
                typeof area.name === "string" && areaLevels.includes(area.level))) throw new Error("invalid areas");
            areas = new Map([...(areas ?? []), ...data.map(area => [area.id, area])]);
            if (region) loadedStates.add(region);
        } catch {
            areasFailed = true;
        } finally {
            areasPending = false;
            renderAreas();
            renderStatus();
        }
        // The state may have changed while its list, or the previous one, was loading.
        if (!areasFailed) await loadAreas();
    }

    async function load() {
        renderAreas();
        void loadAreas();
        pending?.abort();
        const request = pending = new AbortController();
        const requested = { ...choices };
        const params = new URLSearchParams({
            level: requested.level, rank_by: requested.rank, limit: requested.limit, min_segments: requested.min,
        });
        if (requested.days) params.set("days", requested.days);
        for (const key of visibleAreas()) if (filters[key]) params.set(key, filters[key]);
        state = "loading";
        renderStatus();
        try {
            const data = await getJson(`quality?${params}`, request.signal);
            if (pending !== request) return;
            if (!validPage(data)) throw new Error("invalid page");
            page = data;
            shown = requested;
            state = "loaded";
        } catch {
            if (pending !== request) return;
            page = undefined;
            state = "requestError";
        }
        pending = undefined;
        render();
    }

    for (const [index, key] of areaLevels.entries()) {
        areaInputs[key].addEventListener("change", () => {
            filters[key] = areaInputs[key].value;
            for (const child of areaLevels.slice(index + 1)) filters[child] = "";
            load();
        });
    }
    clear.addEventListener("click", () => {
        choices = { ...defaults };
        filters = { ...noAreas };
        for (const [key, input] of Object.entries(inputs)) input.value = choices[key];
        load();
    });
    document.addEventListener("pointerdown", event => {
        if (!event.target.closest?.(".charts-rows li, .charts-overall-parts")) hideTooltip();
    });
    document.addEventListener("scroll", hideTooltip, { passive: true, capture: true });
    document.addEventListener("keydown", event => {
        if (event.key === "Escape") hideTooltip();
    });
    new ResizeObserver(fitOverallLabels).observe(overallBar);

    function setLanguage(value) {
        language = value === "en" ? "en" : "pt-BR";
        const format = options => new Intl.NumberFormat(language, options);
        formats = {
            whole: format({ maximumFractionDigits: 0 }),
            decimal: format({ minimumFractionDigits: 1, maximumFractionDigits: 1 }),
            percent: format({ style: "percent", minimumFractionDigits: 1, maximumFractionDigits: 1 }),
            tick: format({ style: "percent" }),
        };
        root.lang = language;
        for (const [node, key] of labels) node.textContent = t(key);
        renderAreas();
        render();
    }

    function show() {
        if (visible) return;
        visible = true;
        root.hidden = false;
        return load();
    }

    function hide() {
        visible = false;
        pending?.abort();
        pending = undefined;
        hideTooltip();
        root.hidden = true;
    }

    setLanguage(language);
    return { show, hide, setLanguage, refresh: load };
}
