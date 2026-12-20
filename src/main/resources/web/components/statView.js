// One statistic's ranking: every player's value, its formatted form for times and distances, and their share of
// the server total.

import { el, h } from './dom.js';
import { formatNumber, formatPercent, formatTicks, statHint, statName } from './format.js';
import { AVERAGES, TOTALS } from './routing.js';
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
function columnsFor(category, type) {
    // An average is shown formatted only, and has no share of a total.
    if (category === AVERAGES) {
        return [
            { ...PLAYER_COLUMN, width: '60%' },
            { ...VALUE_COLUMN, width: '40%', cell: row => row.formatted },
        ];
    }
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
                h('h2', { text: view.category === TOTALS || view.category === AVERAGES ? statName(view.category, view.stat)
                    : `${view.category}: ${view.stat}`, title: statHint(view.category, view.stat) }),
                filterInput('Filter players…', searchName)),
            buildTable(columnsFor(view.category, view.type), 'No players with this statistic.'),
            state.totalElement);
    }
    state.online = new Set(state.data.onlinePlayers || []);
    state.tickingRows = view.rows.filter(row => state.online.has(row.uuid)).length;
    updateTotal();
    fillTable(currentRows());
    updateTicker();
}
