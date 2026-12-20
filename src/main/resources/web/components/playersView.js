// The players list: online players first, then everyone else, with how many stats they have, how many server records
// they hold and the stat in which they hold the largest share of the server total.

import { el, h } from './dom.js';
import { formatNumber, formatPercent } from './format.js';
import { displayName, playerCell, searchName } from './player.js';
import { statHash } from './routing.js';
import { state } from './state.js';
import { buildTable, fillTable, filterInput } from './table.js';

const COLUMNS = [
    {
        key: 'name', label: 'Player', type: 'text', width: '32%', className: 'col-player',
        value: row => displayName(row), cell: row => playerCell(row),
    },
    {
        key: 'stats', label: 'Total stats', type: 'num', width: '15%',
        value: row => row.stats, cell: row => formatNumber(row.stats),
    },
    {
        key: 'records', label: 'Records', type: 'num', width: '13%',
        value: row => row.records, cell: row => formatNumber(row.records),
    },
    {
        // Sorts by the share of the server total, the same thing that picked the stat, then by the value.
        key: 'dominant', label: 'Most dominant stat', type: 'num', alignLeft: true, width: '40%',
        value: row => (row.dominant ? [row.dominant.value / row.dominant.total, row.dominant.value] : [-1, -1]),
        cell: row => dominantCell(row.dominant),
    },
];

export const PLAYERS_SORT = { key: 'stats', dir: 'desc' };

export function renderPlayers(firstRender) {
    if (firstRender) {
        state.groupRows = groupByOnline;
        state.totalElement = null;
        el('content').replaceChildren(
            h('div', { className: 'view-header' },
                h('h2', { text: 'PLAYERS' }),
                filterInput('Filter players…', searchName)),
            buildTable(COLUMNS));
    }
    state.online = new Set(state.data.onlinePlayers || []);
    fillTable(state.data.rows);
}

/** Online players under their own heading, above the rest; each group keeps the table's sort order. */
function groupByOnline(rows) {
    const online = rows.filter(row => state.online.has(row.uuid));
    const offline = rows.filter(row => !state.online.has(row.uuid));
    return [
        { label: `Online (${online.length})`, rows: online },
        { label: `Offline (${offline.length})`, rows: offline },
    ].filter(group => group.rows.length > 0);
}

/** The stat, linked to its ranking, then "55% (23,243)": the share of the server total and the player's value. */
function dominantCell(dominant) {
    if (!dominant) return '';
    return h('span', { className: 'dominant' },
        h('a', { href: statHash(dominant.category, dominant.key), text: `${dominant.category}: ${dominant.stat}` }),
        h('span', {
            className: 'share',
            text: `${formatPercent(dominant.value, dominant.total)} (${formatNumber(dominant.value)})`,
            title: `${formatNumber(dominant.value)} of ${formatNumber(dominant.total)}`,
        }));
}
