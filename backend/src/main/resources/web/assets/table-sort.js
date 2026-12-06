export function nextDirection(column, activeColumn, direction) {
    return column === activeColumn && direction === "asc" ? "desc" : "asc";
}

export function sortableHeading(cell, column, label, activeColumn, direction, language, onSort) {
    cell.scope = "col";
    const active = column === activeColumn;
    if (active) cell.setAttribute("aria-sort", direction === "asc" ? "ascending" : "descending");
    const next = nextDirection(column, activeColumn, direction);
    const button = document.createElement("button");
    button.type = "button";
    button.className = "table-sort";
    button.dataset.sortColumn = column;
    const action = language === "pt-BR"
        ? (next === "asc" ? "ordem crescente" : "ordem decrescente")
        : (next === "asc" ? "ascending order" : "descending order");
    button.setAttribute("aria-label", `${label}: ${action}`);
    const icon = document.createElement("span");
    icon.setAttribute("aria-hidden", "true");
    icon.textContent = active ? (direction === "asc" ? "▲" : "▼") : "↕";
    button.append(label, " ", icon);
    button.addEventListener("click", () => onSort(column, next));
    cell.append(button);
}
