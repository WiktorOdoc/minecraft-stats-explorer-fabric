// One statistic's ranking: every player's value, its formatted form for times and distances, and their share of
// the server total.

import { el, h } from './dom.js';
import { formatNumber, formatPercent, formatTicks } from './format.js';
import { displayName, playerCell, searchName } from './player.js';
import { currentRows, state } from './state.js';
import { buildTable, fillTable, filterInput } from './table.js';
import { currentTotal, currentValue, isTicking, updateTicker, updateTotal } from './ticking.js';

const PLAYER_COLUMN = {
    key: 'name', label: 'Player', type: 'text', className: 'col-player',
    value: row => displayName(row), cell: row => playerCell(row),
};

const VALUE_COLUMN = {
    key: 'value', label: 'Value', type: 'num',
    value: currentValue, cell: row => formatNumber(currentValue(row)),
};

// Time and distance stats get the extra "Formatted value" column; it sorts by the raw value.
const FORMATTED_COLUMN = {
    key: 'formatted', sortKey: 'value', label: 'Formatted value', type: 'num',
    value: currentValue, cell: row => (isTicking(row) ? formatTicks(currentValue(row)) : row.formatted),
};

const PERCENT_COLUMN = {
    key: 'percent', sortKey: 'value', label: '% of total', type: 'num',
    value: currentValue, cell: row => formatPercent(currentValue(row), currentTotal()),
};

/** Fixed widths, so the columns stay put whatever the rows hold. */
function columnsFor(type) {
    if (type === 'PLAIN') {
        return [
            { ...PLAYER_COLUMN, width: '50%' },
            { ...VALUE_COLUMN, width: '25%' },
            { ...PERCENT_COLUMN, width: '25%' },
        ];
    }
    return [
        { ...PLAYER_COLUMN, width: '34%' },
        { ...VALUE_COLUMN, width: '18%' },
        { ...FORMATTED_COLUMN, width: '30%' },
        { ...PERCENT_COLUMN, width: '18%' },
    ];
}

export const STAT_SORT = { key: 'value', dir: 'desc' };

export function renderStat(firstRender) {
    const view = state.data.view;
    if (firstRender) {
        state.groupRows = null;
        state.totalElement = h('p', { className: 'total' });
        el('content').replaceChildren(
            h('a', { className: 'back-link', href: '#' + view.category, text: '← ' + view.category }),
            h('div', { className: 'view-header' },
                h('h2', { text: `${view.category}: ${view.stat}` }),
                filterInput('Filter players…', searchName)),
            buildTable(columnsFor(view.type), 'No players with this statistic.'),
            state.totalElement);
    }
    state.online = new Set(state.data.onlinePlayers || []);
    state.tickingRows = view.rows.filter(row => state.online.has(row.uuid)).length;
    updateTotal();
    fillTable(currentRows());
    updateTicker();
}
