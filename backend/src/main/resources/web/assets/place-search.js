const debounceMs = 200;
const limit = 8;

/**
 * Accessible combobox that searches the nationwide IBGE place index.
 * `t` resolves message keys; `onSelect` receives the place returned by /v1/public/map/places.
 */
export function createPlaceSearch({ root, t, language, level, onSelect, labelKey = "searchPlace" }) {
    const id = `place-search-${Math.random().toString(36).slice(2)}`;
    const label = document.createElement("label");
    const caption = document.createElement("span");
    const input = document.createElement("input");
    const list = document.createElement("ul");
    const hint = document.createElement("p");
    let lang = language;
    let places = [];
    let active = -1;
    let timer;
    let request;

    root.classList.add("place-search");
    label.htmlFor = `${id}-input`;
    Object.assign(input, { id: `${id}-input`, type: "search", autocomplete: "off", spellcheck: false, maxLength: 80 });
    input.setAttribute("role", "combobox");
    input.setAttribute("aria-autocomplete", "list");
    input.setAttribute("aria-expanded", "false");
    input.setAttribute("aria-controls", `${id}-list`);
    list.id = `${id}-list`;
    list.setAttribute("role", "listbox");
    list.hidden = true;
    hint.className = "place-search-hint";
    hint.setAttribute("role", "status");
    hint.setAttribute("aria-live", "polite");
    label.append(caption);
    root.append(label, input, list, hint);

    function close() {
        list.hidden = true;
        active = -1;
        input.setAttribute("aria-expanded", "false");
        input.removeAttribute("aria-activedescendant");
    }

    function highlight(index) {
        active = index;
        for (const [i, option] of [...list.children].entries()) option.setAttribute("aria-selected", String(i === index));
        if (index >= 0) input.setAttribute("aria-activedescendant", `${id}-option-${index}`);
        else input.removeAttribute("aria-activedescendant");
    }

    function choose(index) {
        const place = places[index];
        if (!place) return;
        input.value = place.state && place.level === "city" ? `${place.name} – ${place.state}` : place.name;
        places = [];
        list.replaceChildren();
        close();
        hint.textContent = "";
        onSelect(place);
    }

    function render() {
        list.replaceChildren(...places.map((place, index) => {
            const option = document.createElement("li");
            const name = document.createElement("span");
            const meta = document.createElement("small");
            option.id = `${id}-option-${index}`;
            option.setAttribute("role", "option");
            option.setAttribute("aria-selected", "false");
            name.textContent = place.name;
            const where = place.level === "city" ? place.state : t(`placeLevel_${place.level}`);
            meta.textContent = [where, t(place.measured ? "measuredPlace" : "unmeasuredPlace")].filter(Boolean).join(" · ");
            meta.dataset.measured = String(place.measured);
            option.append(name, meta);
            option.addEventListener("mousedown", event => event.preventDefault());
            option.addEventListener("click", () => choose(index));
            return option;
        }));
        list.hidden = !places.length;
        input.setAttribute("aria-expanded", String(!list.hidden));
        hint.textContent = places.length ? "" : t("noPlaces");
        highlight(-1);
    }

    function valid(place) {
        return place && typeof place.id === "string" && typeof place.name === "string" &&
            ["country", "state", "city"].includes(place.level) && typeof place.measured === "boolean" &&
            Array.isArray(place.bbox) && place.bbox.length === 4 && place.bbox.every(Number.isFinite);
    }

    async function search() {
        const query = input.value.trim();
        request?.abort();
        if (!query) {
            places = [];
            close();
            hint.textContent = "";
            return;
        }
        const active = request = new AbortController();
        const params = new URLSearchParams({ q: query, limit: String(limit) });
        if (level) params.set("level", level);
        if (lang === "en") params.set("lang", "en");
        try {
            const response = await fetch(`/v1/public/map/places?${params}`, {
                headers: { Accept: "application/json" }, credentials: "omit", redirect: "error", signal: active.signal,
            });
            if (!response.ok) throw new Error(String(response.status));
            const body = await response.json();
            if (request !== active) return;
            places = Array.isArray(body?.items) ? body.items.filter(valid) : [];
            render();
        } catch {
            if (active.signal.aborted) return;
            places = [];
            close();
            hint.textContent = t("placeSearchError");
        }
    }

    input.addEventListener("input", () => {
        clearTimeout(timer);
        timer = setTimeout(search, debounceMs);
    });
    input.addEventListener("keydown", event => {
        if (event.key === "ArrowDown" || event.key === "ArrowUp") {
            if (!places.length) return;
            event.preventDefault();
            list.hidden = false;
            input.setAttribute("aria-expanded", "true");
            const step = event.key === "ArrowDown" ? 1 : -1;
            highlight((active + step + places.length) % places.length);
        } else if (event.key === "Enter") {
            if (!places.length) return;
            event.preventDefault();
            choose(active >= 0 ? active : 0);
        } else if (event.key === "Escape") {
            close();
        }
    });
    input.addEventListener("blur", close);
    input.addEventListener("focus", () => {
        if (places.length && input.value.trim()) {
            list.hidden = false;
            input.setAttribute("aria-expanded", "true");
        }
    });

    function setLanguage(value) {
        lang = value;
        caption.textContent = t(labelKey);
        input.placeholder = t("searchPlaceholder");
        if (places.length) render();
        else if (hint.textContent) hint.textContent = t(input.value.trim() ? "noPlaces" : "placeSearchError");
    }

    setLanguage(language);
    return { setLanguage };
}
