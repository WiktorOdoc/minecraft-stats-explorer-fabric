// The sortable, filterable table every view is built on.
//
// A column is { key, label, type: 'text' | 'num', width, value(row), cell(row) }, optionally with sortKey (sort by
// another column's key), alignLeft (a 'num' column shown left-aligned), className (added to its cells),
// title(row) (the cell's tooltip) and header() (a control shown after the label, such as a drop-down list).
// The widths are fixed, so the columns keep their size whatever the rows hold.

import { h } from './dom.js';
import { currentRows, state } from './state.js';

/** Builds an empty table for these columns and makes it the current one; emptyText is shown when it has no rows. */
export function buildTable(columns, emptyText = 'No data yet.') {
    state.columns = columns;
    state.emptyText = emptyText;
    const colgroup = h('colgroup');
    const headRow = h('tr');
    for (const column of columns) {
        const col = h('col');
        col.style.width = column.width; // not a style attribute: the Content-Security-Policy blocks those
        colgroup.append(col);
        const th = h('th', { scope: 'col', text: column.label, className: cellClass(column) });
        if (column.header) th.append(column.header());
        th.dataset.sortKey = column.sortKey || column.key;
        th.addEventListener('click', event => {
            if (event.target.closest('select, input, button')) return; // a control in the heading, not a sort
            const sortKey = column.sortKey || column.key;
            if (state.sort.key === sortKey) {
                state.sort.dir = state.sort.dir === 'asc' ? 'desc' : 'asc';
            } else {
                state.sort = { key: sortKey, dir: column.type === 'text' ? 'asc' : 'desc' };
            }
            fillTable(currentRows());
        });
        headRow.append(th);
    }
    state.tbody = h('tbody');
    return h('div', { className: 'table-wrap' },
        h('table', {}, colgroup, h('thead', {}, headRow), state.tbody));
}

/** Shows these rows, filtered and sorted, in the current table. */
export function fillTable(allRows) {
    const columns = state.columns;
    let rows = allRows || [];
    if (state.filter) {
        rows = rows.filter(row => state.filterText(row).toLowerCase().includes(state.filter));
    }

    const sortColumn = columns.find(column => column.key === state.sort.key) || columns[0];
    const direction = state.sort.dir === 'asc' ? 1 : -1;
    rows = [...rows].sort((a, b) => compare(sortColumn.value(a), sortColumn.value(b)) * direction);

    for (const th of state.tbody.parentElement.querySelectorAll('thead th')) {
        const sorted = th.dataset.sortKey === state.sort.key;
        th.classList.toggle('sorted-asc', sorted && state.sort.dir === 'asc');
        th.classList.toggle('sorted-desc', sorted && state.sort.dir === 'desc');
        th.setAttribute('aria-sort', sorted ? (state.sort.dir === 'asc' ? 'ascending' : 'descending') : 'none');
    }

    const groups = state.groupRows ? state.groupRows(rows) : [{ label: null, rows }];
    const fragment = document.createDocumentFragment();
    state.rowElements = new Map();
    for (const group of groups) {
        if (group.label) {
            fragment.append(h('tr', { className: 'group-row' },
                h('th', { scope: 'colgroup', colspan: String(columns.length), text: group.label })));
        }
        appendRows(fragment, group.rows, columns);
    }
    if (rows.length === 0) {
        fragment.append(h('tr', {}, h('td', {
            className: 'empty', colspan: String(columns.length),
            text: state.filter ? 'Nothing matches the filter.' : state.emptyText,
        })));
    }
    state.tbody.replaceChildren(fragment);
}

function appendRows(fragment, rows, columns) {
    for (const row of rows) {
        const tr = h('tr');
        if (row.uuid) {
            tr.dataset.uuid = row.uuid;
            state.rowElements.set(row.uuid, { tr, row });
        }
        for (const column of columns) {
            const td = h('td', { className: cellClass(column) }, column.cell(row));
            if (column.title) td.title = column.title(row);
            tr.append(td);
        }
        fragment.append(tr);
    }
}

function cellClass(column) {
    const classes = [];
    if (column.type === 'num' && !column.alignLeft) classes.push('num');
    if (column.className) classes.push(column.className);
    return classes.join(' ');
}

/** Numbers by value, arrays element by element (e.g. [share, value]), anything else as text. */
function compare(a, b) {
    if (Array.isArray(a) && Array.isArray(b)) {
        for (let i = 0; i < Math.min(a.length, b.length); i++) {
            const result = compare(a[i], b[i]);
            if (result !== 0) return result;
        }
        return a.length - b.length;
    }
    if (typeof a === 'number' && typeof b === 'number') return a - b;
    return String(a).localeCompare(String(b), undefined, { sensitivity: 'base', numeric: true });
}

/** The search box above a table; filterText(row) is what it searches in. */
export function filterInput(placeholder, filterText) {
    state.filterText = filterText;
    const input = h('input', { type: 'search', placeholder, 'aria-label': placeholder });
    input.addEventListener('input', () => {
        state.filter = input.value.trim().toLowerCase();
        fillTable(currentRows());
    });
    return input;
}
