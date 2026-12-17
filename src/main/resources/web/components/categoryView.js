// A category tab: every statistic in it, with the server record, its holder and the server total.

import { el, h } from './dom.js';
import { formatNumber } from './format.js';
import { displayName, nameNode } from './player.js';
import { statHash } from './routing.js';
import { state } from './state.js';
import { buildTable, fillTable, filterInput } from './table.js';

const COLUMNS = [
    {
        key: 'stat', label: 'Statistic', type: 'text', width: '34%', value: row => row.stat,
        cell: row => h('a', { href: statHash(state.route.category, row.key), text: row.stat }),
    },
    {
        key: 'max', label: 'Server record', type: 'num', width: '18%',
        value: row => row.max, cell: row => formatNumber(row.max),
    },
    {
        key: 'holder', label: 'Record holder', type: 'text', width: '30%', className: 'col-player',
        value: row => (row.holder ? displayName(row.holder) : ''),
        cell: row => (row.holder ? nameNode(row.holder) : ''),
    },
    {
        key: 'total', label: 'Server total', type: 'num', width: '18%',
        value: row => row.total, cell: row => formatNumber(row.total),
    },
];

export const CATEGORY_SORT = { key: 'total', dir: 'desc' };

export function renderCategory(firstRender) {
    if (firstRender) {
        state.groupRows = null;
        state.totalElement = null;
        el('content').replaceChildren(
            h('div', { className: 'view-header' },
                h('h2', { text: state.route.category.toUpperCase() }),
                filterInput('Filter statistics…', row => row.stat)),
            buildTable(COLUMNS));
    }
    fillTable(state.data.rows);
}
