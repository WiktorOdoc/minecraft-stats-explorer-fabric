// A category tab: every statistic in it, with the server record, its holder and the server total.

import { el, h } from './dom.js';
import { formatValue, spaced, statHint, statName } from './format.js';
import { displayName, nameNode } from './player.js';
import { AVERAGES, statHash } from './routing.js';
import { state } from './state.js';
import { buildTable, fillTable, filterInput } from './table.js';

const COLUMNS = [
    {
        key: 'stat', label: 'Statistic', type: 'text', width: '34%', value: row => statName(state.route.category, row.stat),
        cell: row => h('a', { href: statHash(state.route.category, row.key), text: statName(state.route.category, row.stat),
            title: statHint(state.route.category, row.stat) }),
    },
    {
        key: 'max', label: 'Server record', type: 'num', width: '18%',
        value: row => row.max, cell: row => formatValue(state.route.category, row.stat, row.max),
    },
    {
        key: 'holder', label: 'Record holder', type: 'text', width: '30%', className: 'col-player',
        value: row => (row.holder ? displayName(row.holder) : ''),
        cell: row => (row.holder ? nameNode(row.holder) : ''),
    },
    {
        key: 'total', label: 'Server total', type: 'num', width: '18%',
        value: row => row.total,
        cell: row => formatValue(state.route.category, row.stat, row.total),
    },
];

export const CATEGORY_SORT = { key: 'total', dir: 'desc' };

export function renderCategory(firstRender) {
    if (firstRender) {
        state.groupRows = null;
        state.totalElement = null;
        el('content').replaceChildren(
            h('div', { className: 'view-header' },
                h('h2', { text: spaced(state.route.category).toUpperCase() }),
                filterInput('Filter statistics…', row => `${row.stat} ${statName(state.route.category, row.stat)}`)),
            // Averages cannot be added up: the server's figure is an average too.
            buildTable(state.route.category === AVERAGES
                ? COLUMNS.map(column => (column.key === 'total' ? { ...column, label: 'Server average' } : column))
                : COLUMNS));
    }
    fillTable(state.data.rows);
}
