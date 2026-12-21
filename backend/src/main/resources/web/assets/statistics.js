import { sortableHeading } from "./table-sort.js";
import { validBounds } from "./map-target.js";

const pageSize = 20;
const viewLevels = { cities: "city", states: "state", countries: "country" };
const levels = ["street", "city", "state", "country"];
const areaLevels = ["country", "state", "city"];
const allAreas = { country: "allCountries", state: "allStates", city: "allCities" };
const metrics = [
    "segment_count", "observed_km", "average_speed_kmh", "potholes", "speed_bumps", "average_penalty_points",
];

const messages = {
    "pt-BR": {
        cities: "Estatísticas por cidade", states: "Estatísticas por estado",
        countries: "Estatísticas por país", rankings: "Ranking de qualidade das vias",
        coverage: "Cobertura das medições",
        coverageNote: "A distância soma as passagens medidas, inclusive as repetidas no mesmo trecho. A penalidade combina rugosidade do pavimento e buracos, sem somar pontos por lombadas ou velocidade.",
        place: "Local", rank: "Posição", level: "Agrupar por", sort: "Ordenar por",
        street: "Rua", city: "Cidade", state: "Estado", country: "País",
        allCountries: "Todos os países", allStates: "Todos os estados", allCities: "Todas as cidades",
        chooseState: "Escolha um estado",
        loadingAreas: "Carregando filtros geográficos…",
        areaError: "Não foi possível carregar os filtros geográficos. Use Atualizar para tentar novamente.",
        best: "Melhores (menor penalidade média)", worst: "Piores (maior penalidade média)",
        byColumn: "Por coluna",
        segment_count: "Trechos medidos", observed_km: "Distância medida (km)",
        average_speed_kmh: "Velocidade média (km/h)", potholes: "Buracos",
        speed_bumps: "Lombadas", average_penalty_points: "Penalidade média (pontos)",
        notMeasured: "Sem medição", loading: "Carregando estatísticas…",
        malformed: "O serviço retornou estatísticas em um formato inesperado.",
        requestError: "Não foi possível carregar as estatísticas. Tente novamente.",
        empty: "Nenhuma medição disponível.", emptyPage: "Nenhum resultado nesta página.",
        pagination: "Páginas de resultados", previous: "Anterior", next: "Próxima",
        range: (first, last, total) => `${first}–${last} de ${total}`,
    },
    en: {
        cities: "City statistics", states: "State statistics",
        countries: "Country statistics", rankings: "Road quality rankings",
        coverage: "Measurement coverage",
        coverageNote: "Distance adds up all measured passages, including repeat trips over the same segment. The penalty combines pavement roughness and potholes, with no points for speed bumps or travel speed.",
        place: "Place", rank: "Rank", level: "Group by", sort: "Sort by",
        street: "Street", city: "City", state: "State", country: "Country",
        allCountries: "All countries", allStates: "All states", allCities: "All cities",
        chooseState: "Choose a state",
        loadingAreas: "Loading geographic filters…",
        areaError: "Could not load geographic filters. Use Refresh to try again.",
        best: "Best (lowest average penalty)", worst: "Worst (highest average penalty)",
        byColumn: "By column",
        segment_count: "Measured segments", observed_km: "Measured distance (km)",
        average_speed_kmh: "Average speed (km/h)", potholes: "Potholes",
        speed_bumps: "Speed bumps", average_penalty_points: "Average penalty (points)",
        notMeasured: "Not measured", loading: "Loading statistics…",
        malformed: "The statistics service returned data in an unexpected format.",
        requestError: "Could not load statistics. Try again.",
        empty: "No measurements available.", emptyPage: "No results on this page.",
        pagination: "Result pages", previous: "Previous", next: "Next",
        range: (first, last, total) => `${first}–${last} of ${total}`,
    },
};

export function createStatistics(root, { onSelectPlace } = {}) {
    const doc = root.ownerDocument;
    const element = (tag, className) => {
        const node = doc.createElement(tag);
        if (className) node.className = className;
        return node;
    };
    const title = element("h2");
    const note = element("p", "stats-note");
    const controls = element("div", "stats-controls");
    const areaStatus = element("p", "stats-status");
    const toolbar = element("div", "stats-toolbar");
    const status = element("p", "stats-status");
    const pages = element("nav", "stats-pages");
    const previous = element("button");
    const next = element("button");
    const results = element("div", "stats-results");
    const labels = [];

    function label(node, key) {
        labels.push([node, key]);
        return node;
    }

    function select(key, keys) {
        const field = element("label");
        const input = element("select");
        for (const value of keys) {
            const option = label(element("option"), value);
            option.value = value;
            input.append(option);
        }
        field.append(label(element("span"), key), input);
        controls.append(field);
        return input;
    }

    const levelSelect = select("level", levels);
    const sortSelect = select("sort", ["best", "worst"]);
    const columnOption = label(element("option"), "byColumn");
    columnOption.value = "column";
    columnOption.disabled = true;
    columnOption.hidden = true;
    sortSelect.append(columnOption);
    const areaSelects = Object.fromEntries(areaLevels.map(key => [key, select(key, [])]));
    areaStatus.setAttribute("role", "status");
    status.setAttribute("role", "status");
    status.setAttribute("aria-live", "polite");
    status.setAttribute("aria-atomic", "true");
    results.setAttribute("role", "region");
    results.tabIndex = 0;
    previous.type = next.type = "button";
    pages.append(label(previous, "previous"), label(next, "next"));
    toolbar.append(status, pages);
    root.classList.add("stats-panel");
    root.replaceChildren(title, label(note, "coverageNote"), controls, areaStatus, toolbar, results);
    root.hidden = true;

    let language = "pt-BR";
    let view;
    let offset = 0;
    let pending;
    let page;
    let state = "loading";
    let preset = "best";
    let columnSort;
    let areas;
    // There are thousands of cities, so each state's list is loaded when first needed.
    const loadedStates = new Set();
    let areasPending = false;
    let areasFailed = false;
    const t = key => messages[language][key];
    const level = () => view === "rankings" ? levelSelect.value : viewLevels[view];
    const visibleAreas = () => view ? areaLevels.filter(key => levels.indexOf(key) > levels.indexOf(level())) : [];

    function renderAreaOptions() {
        const names = new Intl.Collator(language);
        for (const key of areaLevels) {
            const input = areaSelects[key];
            const previous = input.value;
            const country = areaSelects.country.value;
            const region = areaSelects.state.value;
            const options = [...(areas?.values() ?? [])].filter(area => {
                if (area.level !== key) return false;
                if (key === "state") return !country || area.parent_id === country;
                if (key === "city") return area.parent_id === region;
                return true;
            }).sort((a, b) => names.compare(a.name, b.name) || a.id.localeCompare(b.id));
            function option(text, value) {
                const node = element("option");
                node.value = value;
                node.textContent = text;
                return node;
            }
            const placeholder = key === "city" && !region ? "chooseState" : allAreas[key];
            input.replaceChildren(option(t(placeholder), ""), ...options.map(area => option(area.name, area.id)));
            if (options.some(area => area.id === previous)) input.value = previous;
            input.disabled = !areas || (key === "city" && !loadedStates.has(region));
        }
    }

    async function loadAreas() {
        const geography = visibleAreas();
        if (areasPending || !geography.length) return;
        const region = areas && geography.includes("city") ? areaSelects.state.value : "";
        if (areas && (!region || loadedStates.has(region))) {
            areasFailed = false;
            return;
        }
        areasPending = true;
        areasFailed = false;
        render();
        try {
            const query = region ? "?" + new URLSearchParams({ parent: region }) : "";
            const response = await fetch("/v1/public/map/statistics/areas" + query, {
                headers: { Accept: "application/json" },
                cache: "no-store",
                credentials: "omit",
                redirect: "error",
            });
            if (!response.ok) throw new Error("area request failed");
            const data = await response.json();
            if (!Array.isArray(data) || !data.every(area => typeof area?.id === "string" &&
                typeof area.name === "string" && areaLevels.includes(area.level))) {
                throw new Error("invalid areas");
            }
            areas = new Map([...(areas ?? []), ...data.map(area => [area.id, area])]);
            if (region) loadedStates.add(region);
            renderAreaOptions();
        } catch {
            areasFailed = true;
        } finally {
            areasPending = false;
            render();
        }
        // The state may have changed while its list, or the previous one, was loading.
        if (!areasFailed) await loadAreas();
    }

    function renderTable(number) {
        const ranking = view === "rankings";
        const focus = results.contains(document.activeElement) ? document.activeElement.dataset.sortColumn : null;
        const sort = columnSort ?? (ranking
            ? { column: "average_penalty_points", direction: preset === "best" ? "asc" : "desc" }
            : { column: "segment_count", direction: "desc" });
        const table = element("table");
        const caption = element("caption");
        caption.textContent = t(ranking ? "rankings" : "coverage");
        results.setAttribute("aria-label", caption.textContent);
        const head = element("thead");
        const headings = element("tr");
        for (const key of [...(ranking ? ["rank"] : []), "place", ...metrics]) {
            const th = element("th");
            sortableHeading(th, key, t(key), sort.column, sort.direction, language, (column, direction) => {
                columnSort = { column, direction };
                if (ranking) sortSelect.value = "column";
                offset = 0;
                load(true);
            });
            headings.append(th);
        }
        head.append(headings);
        const body = element("tbody");
        const currentLevel = level();
        const parents = levels.slice(levels.indexOf(currentLevel) + 1);
        for (const [index, item] of page.items.entries()) {
            const row = element("tr");
            if (ranking) {
                const rank = element("td", "stats-number");
                rank.textContent = number.format(item.ranking_position ?? offset + index + 1);
                row.append(rank);
            }
            const name = element("th", "stats-place");
            name.scope = "row";
            if (onSelectPlace && validBounds(item.bounds)) {
                const link = element("button", "map-link");
                link.type = "button";
                link.textContent = item.name;
                link.addEventListener("click", () => onSelectPlace(item, currentLevel));
                name.append(link);
            } else {
                name.textContent = item.name;
            }
            const places = parents.map(key => item[key]).filter(value => typeof value === "string" && value);
            if (places.length) {
                const location = element("span", "stats-location");
                location.textContent = places.join(", ");
                name.append(location);
            }
            row.append(name);
            for (const key of metrics) {
                const cell = element("td", "stats-number");
                const measured = Number.isFinite(item[key]);
                cell.textContent = measured ? number.format(item[key]) : t("notMeasured");
                cell.classList.toggle("stats-unmeasured", !measured);
                row.append(cell);
            }
            body.append(row);
        }
        table.append(caption, head, body);
        results.replaceChildren(table);
        if (focus) results.querySelector(`button[data-sort-column="${focus}"]`)?.focus({ preventScroll: true });
    }

    function render() {
        const number = new Intl.NumberFormat(language, { maximumFractionDigits: 2 });
        const count = page?.items.length ?? 0;
        const hasPrevious = offset > 0;
        const hasNext = count > 0 && offset + pageSize < page.total;
        title.textContent = view ? t(view) : "";
        const geography = visibleAreas();
        const ranking = view === "rankings";
        controls.hidden = !ranking && !geography.length;
        levelSelect.parentElement.hidden = sortSelect.parentElement.hidden = !ranking;
        for (const key of areaLevels) areaSelects[key].parentElement.hidden = !geography.includes(key);
        areaStatus.hidden = !geography.length || (!areasPending && !areasFailed);
        areaStatus.dataset.error = String(areasFailed);
        areaStatus.textContent = areasFailed ? t("areaError") : t("loadingAreas");
        pages.setAttribute("aria-label", t("pagination"));
        if (state !== "loading") pages.hidden = !hasPrevious && !hasNext;
        previous.setAttribute("aria-disabled", String(!hasPrevious || state === "loading"));
        next.setAttribute("aria-disabled", String(!hasNext || state === "loading"));
        status.dataset.error = String(["malformed", "requestError"].includes(state));
        status.textContent = state === "loaded" ? t("range")(
            number.format(offset + 1), number.format(offset + count), number.format(page.total),
        ) : t(state);
        results.hidden = !count;
        results.setAttribute("aria-busy", String(state === "loading"));
        if (count) {
            if (state !== "loading") renderTable(number);
        }
        else results.replaceChildren();
    }

    function cancelRequest() {
        pending?.abort();
        pending = undefined;
    }

    async function load(keepTable = false) {
        void loadAreas();
        cancelRequest();
        if (!keepTable) page = undefined;
        state = "loading";
        render();

        const request = pending = new AbortController();
        const isCurrent = () => pending === request && !request.signal.aborted;
        const params = new URLSearchParams({
            level: level(),
            sort: view === "rankings" ? preset : "coverage",
            limit: pageSize,
            offset,
        });
        if (columnSort) {
            params.set("sort_by", columnSort.column);
            params.set("direction", columnSort.direction);
        }
        for (const key of visibleAreas()) {
            if (areaSelects[key].value) params.set(key, areaSelects[key].value);
        }
        try {
            const response = await fetch(`/v1/public/map/statistics?${params}`, {
                headers: { Accept: "application/json" },
                cache: "no-store",
                credentials: "omit",
                redirect: "error",
                signal: request.signal,
            });
            if (!isCurrent()) return;
            if (!response.ok) {
                page = undefined;
                state = "requestError";
            } else {
                const data = await response.json().catch(() => null);
                if (!isCurrent()) return;
                if (!Array.isArray(data?.items) || !Number.isSafeInteger(data.total) || data.total < 0 ||
                    !data.items.every(item => typeof item?.name === "string")) {
                    page = undefined;
                    state = "malformed";
                } else {
                    page = data;
                    state = data.items.length ? "loaded" : data.total ? "emptyPage" : "empty";
                }
            }
        } catch (error) {
            if (!isCurrent() || error.name === "AbortError") return;
            page = undefined;
            state = "requestError";
        } finally {
            if (isCurrent()) pending = undefined;
        }
        render();
    }

    function changePage(button, step) {
        if (button.getAttribute("aria-disabled") === "true") return;
        offset += step * pageSize;
        load();
    }

    for (const control of [levelSelect, sortSelect]) {
        control.addEventListener("change", () => {
            if (view !== "rankings") return;
            if (control === sortSelect) {
                preset = sortSelect.value;
                columnSort = undefined;
            }
            offset = 0;
            load();
        });
    }
    for (const [index, key] of areaLevels.entries()) {
        areaSelects[key].addEventListener("change", () => {
            for (const child of areaLevels.slice(index + 1)) areaSelects[child].value = "";
            renderAreaOptions();
            offset = 0;
            load();
        });
    }
    previous.addEventListener("click", () => changePage(previous, -1));
    next.addEventListener("click", () => changePage(next, 1));

    function setLanguage(value) {
        language = value === "en" ? "en" : "pt-BR";
        root.lang = language;
        for (const [node, key] of labels) node.textContent = t(key);
        renderAreaOptions();
        render();
    }

    function show(nextView) {
        if (nextView !== "rankings" && !Object.hasOwn(viewLevels, nextView)) {
            hide();
            return;
        }
        if (view === nextView) return;
        offset = 0;
        columnSort = undefined;
        sortSelect.value = preset;
        view = nextView;
        root.hidden = false;
        return load();
    }

    function hide() {
        cancelRequest();
        root.hidden = true;
        view = undefined;
        offset = 0;
        page = undefined;
        state = "loading";
        render();
    }

    setLanguage(language);
    return { show, setLanguage, hide, refresh: load };
}
