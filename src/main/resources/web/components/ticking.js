// Play time counts up between refreshes, in the browser only: online players' ticking stats grow by one every game
// tick from the moment the stats were captured, until the next refresh brings the real values.

import { isAppVisible, isLive } from './dom.js';
import { formatNumber, formatTicks } from './format.js';
import { state } from './state.js';

// Stats that grow by one every game tick for each online player.
const TICKING_STATS = new Set(['minecraft:play_time', 'minecraft:total_world_time']);
const TICK_MS = 50;

function isTickingView() {
    const view = state.data && state.data.view;
    return Boolean(view && view.category === 'custom' && TICKING_STATS.has(view.key) && isLive());
}

/** Game ticks since the stats were captured, while the shown stat ticks; 0 otherwise. */
export function liveTicks() {
    return isTickingView() ? Math.max(0, Math.floor((performance.now() - state.tickBase) / TICK_MS)) : 0;
}

/** Call when new data arrives: counting starts again from the stats' capture time. */
export function resetTicks(data) {
    // The snapshot may be older than this answer; its age comes from the server's clock alone.
    state.tickBase = performance.now() - Math.max(0, (data.now || data.updated) - data.updated);
    state.lastTick = -1;
}

export function isTicking(row) {
    return state.online.has(row.uuid) && liveTicks() > 0;
}

export function currentValue(row) {
    return state.online.has(row.uuid) ? row.value + liveTicks() : row.value;
}

export function currentTotal() {
    return state.data.view.total + liveTicks() * state.tickingRows;
}

/** The "Server total" line under a ranking. */
export function updateTotal() {
    const view = state.data.view;
    const label = view.category === 'averages' ? 'Server average: ' : 'Server total: ';
    state.totalElement.textContent = label + (view.type === 'PLAIN' ? formatNumber(view.total)
        : liveTicks() > 0 ? formatTicks(currentTotal()) : view.totalFormatted);
}

/** Starts or stops counting, as the view, the Live box and the tab's visibility allow. */
export function updateTicker() {
    const run = isAppVisible() && !document.hidden && isTickingView() && state.tickingRows > 0;
    if (run && !state.ticker) state.ticker = setInterval(tick, TICK_MS);
    else if (!run && state.ticker) {
        clearInterval(state.ticker);
        state.ticker = null;
    }
}

/** Online players' values and the total every tick; everyone's share of the total once a second. */
function tick() {
    const ticks = liveTicks();
    if (ticks === state.lastTick || !state.tbody) return;
    const newSecond = Math.floor(ticks / 20) !== Math.floor(state.lastTick / 20);
    state.lastTick = ticks;

    const columns = state.columns;
    for (const { tr, row } of state.rowElements.values()) {
        const online = state.online.has(row.uuid);
        if (!online && !newSecond) continue;
        columns.forEach((column, index) => {
            if ((online && column.key !== 'name') || column.key === 'percent') {
                tr.cells[index].replaceChildren(column.cell(row));
            }
        });
    }
    updateTotal();
}
