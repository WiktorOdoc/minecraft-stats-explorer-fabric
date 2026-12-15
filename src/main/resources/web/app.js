'use strict';

// Same categories, columns and default sorting as the original Swing app.
const CATEGORIES = ['custom', 'mined', 'broken', 'dropped', 'used', 'crafted', 'picked_up', 'killed', 'killed_by'];

const numberFormat = new Intl.NumberFormat();

const CATEGORY_COLUMNS = [
    {
        key: 'stat', label: 'Statistic', type: 'text', value: row => row.stat,
        cell: row => h('a', { href: statHash(state.route.category, row.key), text: row.stat }),
    },
    { key: 'max', label: 'Server record', type: 'num', value: row => row.max, cell: row => formatNumber(row.max) },
    {
        key: 'holder', label: 'Record holder', type: 'text', value: row => (row.holder ? displayName(row.holder) : ''),
        cell: row => (row.holder ? nameNode(row.holder) : ''),
    },
    { key: 'total', label: 'Server total', type: 'num', value: row => row.total, cell: row => formatNumber(row.total) },
];

const STAT_COLUMNS = [
    {
        key: 'name', label: 'Player', type: 'text', value: row => displayName(row),
        cell: row => playerCell(row),
    },
    { key: 'value', label: 'Value', type: 'num', value: row => row.value, cell: row => formatNumber(row.value) },
];

// Time and distance stats get the extra "Formatted value" column; it sorts by the raw value.
const FORMATTED_COLUMN = {
    key: 'formatted', sortKey: 'value', label: 'Formatted value', type: 'num',
    value: row => row.value, cell: row => row.formatted,
};

const state = {
    session: null,
    route: null,       // { category, stat }
    data: null,        // last API response for the current view
    columns: [],
    tbody: null,
    totalElement: null,
    sort: { key: 'total', dir: 'desc' },
    filter: '',
    filterText: () => '',
    online: new Set(),
    requestId: 0,
    refreshTimer: null,
    retryTimer: null,
    lockTimer: null,
    shiftHeld: false,  // left Shift, which shows the mark buttons
    stale: false,      // the table needs a reload when Shift is released
    lastMark: null,    // { uuid, time }
};

const el = id => document.getElementById(id);

function h(tag, props = {}, ...children) {
    const node = document.createElement(tag);
    for (const [key, value] of Object.entries(props)) {
        if (key === 'className') node.className = value;
        else if (key === 'text') node.textContent = value;
        else node.setAttribute(key, value);
    }
    for (const child of children) {
        if (child !== null && child !== undefined) node.append(child);
    }
    return node;
}

const REQUEST_TIMEOUT_MS = 15000;
const DOUBLE_CLICK_MS = 500;

async function api(path, options = {}) {
    const response = await fetch(path, {
        credentials: 'same-origin', cache: 'no-store', signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS), ...options,
    });
    let body = {};
    try {
        body = await response.json();
    } catch {
        // empty or non-JSON body
    }
    return { status: response.status, body };
}

function postJson(path, data) {
    return api(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) });
}

// ---- startup ----

async function init() {
    el('login-form').addEventListener('submit', onLogin);
    el('logout-button').addEventListener('click', onLogout);
    el('refresh-button').addEventListener('click', () => load());

    const bots = el('bots-toggle');
    bots.checked = localStorage.getItem('mse-bots') !== 'off';
    bots.addEventListener('change', () => {
        localStorage.setItem('mse-bots', bots.checked ? 'on' : 'off');
        load();
    });

    const live = el('live-toggle');
    live.checked = localStorage.getItem('mse-live') !== 'off';
    live.addEventListener('change', () => {
        localStorage.setItem('mse-live', live.checked ? 'on' : 'off');
        if (live.checked) load(); else scheduleRefresh();
    });

    document.addEventListener('keydown', event => { if (event.code === 'ShiftLeft') setShiftHeld(true); });
    document.addEventListener('keyup', event => { if (event.code === 'ShiftLeft') setShiftHeld(false); });
    // A release is not reported while another window has the focus.
    document.addEventListener('pointermove', event => { if (!event.shiftKey) setShiftHeld(false); });
    window.addEventListener('blur', () => setShiftHeld(false));

    window.addEventListener('hashchange', route);
    document.addEventListener('visibilitychange', () => {
        if (!document.hidden && isAppVisible() && live.checked) load();
        else scheduleRefresh();
    });

    try {
        state.session = (await api('/api/session')).body;
    } catch {
        showMessage('Cannot reach the server.');
        return;
    }

    if (state.session.authRequired && !state.session.authenticated) showLogin();
    else showApp();
}

function showApp() {
    hideMessage();
    el('login-view').hidden = true;
    el('app-view').hidden = false;
    el('app-controls').hidden = false;
    el('logout-button').hidden = !state.session.authRequired;

    const tabs = el('tabs');
    if (tabs.childElementCount === 0) {
        for (const category of CATEGORIES) {
            const link = h('a', { href: '#' + category, text: category });
            link.dataset.category = category;
            tabs.append(link);
        }
    }
    route();
}

function isAppVisible() {
    return !el('app-view').hidden;
}

// ---- routing: #<category> or #<category>/<stat> ----

function statHash(category, statKey) {
    return '#' + category + '/' + encodeURIComponent(statKey);
}

function parseHash() {
    let hash = '';
    try {
        hash = decodeURIComponent(location.hash.slice(1));
    } catch {
        // malformed hash: fall back to the default tab
    }
    const slash = hash.indexOf('/');
    const category = slash < 0 ? hash : hash.slice(0, slash);
    const stat = slash < 0 ? '' : hash.slice(slash + 1);
    if (!CATEGORIES.includes(category)) return { category: 'custom', stat: null };
    return { category, stat: stat || null };
}

function route() {
    if (!isAppVisible()) return;

    const next = parseHash();
    state.route = next;
    state.data = null;
    state.filter = '';
    state.sort = next.stat ? { key: 'value', dir: 'desc' } : { key: 'total', dir: 'desc' };

    for (const link of el('tabs').children) {
        link.classList.toggle('active', link.dataset.category === next.category);
    }
    el('content').replaceChildren(h('p', { className: 'message', text: 'Loading…' }));
    load();
}

// ---- loading data ----

async function load() {
    const current = state.route;
    if (!current) return;

    clearTimeout(state.retryTimer);
    const requestId = ++state.requestId;
    const botsParam = el('bots-toggle').checked ? '' : '&bots=0';
    const url = (current.stat
        ? `/api/ranking?category=${encodeURIComponent(current.category)}&key=${encodeURIComponent(current.stat)}`
        : `/api/category?name=${encodeURIComponent(current.category)}`) + botsParam;

    let result;
    try {
        result = await api(url);
    } catch (error) {
        if (requestId !== state.requestId) return;
        const reason = error && error.name === 'TimeoutError' ? 'the server did not answer'
            : 'the server cannot be reached, or a browser extension (such as an ad blocker) blocked the request';
        el('status').textContent = 'Connection lost, retrying…';
        if (state.data === null) {
            // Nothing shown yet: say why instead of leaving "Loading…" up.
            el('content').replaceChildren(h('p', { className: 'message', text: `Could not load the data: ${reason}. Retrying…` }));
        }
        clearTimeout(state.retryTimer);
        state.retryTimer = setTimeout(load, 3000);
        return;
    }
    if (requestId !== state.requestId) return; // a newer request replaced this one

    const { status, body } = result;
    if (status === 401) {
        state.session.authenticated = false;
        showLogin('Your session has expired. Please log in again.');
        return;
    }
    if (status === 503 && body.loading) {
        state.data = null; // the table is replaced by the message, so the next answer has to build it again
        el('content').replaceChildren(h('p', { className: 'message', text: 'Loading player statistics…' }));
        state.retryTimer = setTimeout(load, 2000);
        return;
    }
    if (status !== 200) {
        state.data = null;
        el('content').replaceChildren(h('p', { className: 'message', text: body.error || `Error ${status}` }));
        scheduleRefresh();
        return;
    }

    if (isMarking()) {
        // Rows must not move under the cursor while marking, or the click would hit someone else.
        state.stale = true;
        scheduleRefresh();
        return;
    }

    const firstRender = state.data === null;
    state.data = body;
    updateStatus(body);
    try {
        if (current.stat) renderStat(firstRender);
        else renderCategory(firstRender);
    } catch (error) {
        showPageError(error);
        return;
    }
    scheduleRefresh();
}

function scheduleRefresh() {
    clearTimeout(state.refreshTimer);
    if (!el('live-toggle').checked || document.hidden || !isAppVisible()) return;
    const seconds = (state.session && state.session.refreshSeconds) || 10;
    state.refreshTimer = setTimeout(load, seconds * 1000);
}

function updateStatus(data) {
    const status = el('status');
    status.textContent = `${data.online} online`;
    status.title = 'Updated ' + new Date(data.updated).toLocaleTimeString();
}

/** Shows an unexpected error on the page, so a problem is visible instead of an endless "Loading…". */
function showPageError(error) {
    console.error(error);
    el('content').replaceChildren(
        h('p', { className: 'message', text: 'Something went wrong while showing this page: '
            + (error && error.message ? error.message : String(error)) }));
}

// ---- views ----

function renderCategory(firstRender) {
    if (firstRender) {
        const category = state.route.category;
        state.filterText = row => row.stat;
        el('content').replaceChildren(
            h('div', { className: 'view-header' },
                h('h2', { text: category.toUpperCase() }),
                filterInput('Filter statistics…')),
            buildTable(CATEGORY_COLUMNS));
        state.totalElement = null;
    }
    fillTable(state.data.rows);
}

function renderStat(firstRender) {
    const view = state.data.view;
    if (firstRender) {
        const columns = view.type === 'PLAIN' ? STAT_COLUMNS : [...STAT_COLUMNS, FORMATTED_COLUMN];
        state.filterText = row => displayName(row);
        state.totalElement = h('p', { className: 'total' });
        el('content').replaceChildren(
            h('a', { className: 'back-link', href: '#' + view.category, text: '← ' + view.category }),
            h('div', { className: 'view-header' },
                h('h2', { text: `${view.category}: ${view.stat}` }),
                filterInput('Filter players…')),
            buildTable(columns),
            state.totalElement);
    }
    state.online = new Set(state.data.onlinePlayers || []);
    state.totalElement.textContent = 'Server total: '
        + (view.type === 'PLAIN' ? formatNumber(view.total) : view.totalFormatted);
    fillTable(view.rows);
}

function filterInput(placeholder) {
    const input = h('input', { type: 'search', placeholder, 'aria-label': placeholder });
    input.addEventListener('input', () => {
        state.filter = input.value.trim().toLowerCase();
        fillTable(currentRows());
    });
    return input;
}

function currentRows() {
    if (!state.data) return [];
    return state.route.stat ? state.data.view.rows : state.data.rows;
}

function buildTable(columns) {
    state.columns = columns;
    const headRow = h('tr');
    for (const column of columns) {
        const th = h('th', { scope: 'col', text: column.label });
        if (column.type === 'num') th.classList.add('num');
        th.dataset.sortKey = column.sortKey || column.key;
        th.addEventListener('click', () => {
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
    return h('div', { className: 'table-wrap' }, h('table', {}, h('thead', {}, headRow), state.tbody));
}

function fillTable(allRows) {
    const columns = state.columns;
    let rows = allRows || [];
    if (state.filter) {
        rows = rows.filter(row => state.filterText(row).toLowerCase().includes(state.filter));
    }

    const sortColumn = columns.find(column => column.key === state.sort.key) || columns[0];
    const direction = state.sort.dir === 'asc' ? 1 : -1;
    rows = [...rows].sort((a, b) => compare(sortColumn.value(a), sortColumn.value(b)) * direction);

    for (const th of state.tbody.parentElement.querySelectorAll('th')) {
        const sorted = th.dataset.sortKey === state.sort.key;
        th.classList.toggle('sorted-asc', sorted && state.sort.dir === 'asc');
        th.classList.toggle('sorted-desc', sorted && state.sort.dir === 'desc');
        th.setAttribute('aria-sort', sorted ? (state.sort.dir === 'asc' ? 'ascending' : 'descending') : 'none');
    }

    const fragment = document.createDocumentFragment();
    for (const row of rows) {
        const tr = h('tr');
        if (row.uuid) tr.dataset.uuid = row.uuid;
        for (const column of columns) {
            const td = h('td', {}, column.cell(row));
            if (column.type === 'num') td.classList.add('num');
            tr.append(td);
        }
        fragment.append(tr);
    }
    if (rows.length === 0) {
        fragment.append(h('tr', {}, h('td', {
            className: 'empty', colspan: String(columns.length),
            text: state.filter ? 'Nothing matches the filter.' : 'No data yet.',
        })));
    }
    state.tbody.replaceChildren(fragment);
}

function compare(a, b) {
    if (typeof a === 'number' && typeof b === 'number') return a - b;
    return String(a).localeCompare(String(b), undefined, { sensitivity: 'base', numeric: true });
}

function formatNumber(value) {
    return numberFormat.format(value);
}

/** A player's name, or their UUID while the name is not known. */
function displayName(player) {
    return player.name || player.uuid;
}

function playerCell(row) {
    const fragment = document.createDocumentFragment();
    const player = nameNode(row);
    if (canEdit()) player.append(markButton(row));
    fragment.append(player);
    if (state.online.has(row.uuid)) {
        fragment.append(h('span', { className: 'online-dot', title: 'Online now' }));
    }
    return fragment;
}

/** Head, name and bot tag. The head always comes first and has a fixed size, so names line up. */
function nameNode(player) {
    const name = player.name
        ? h('span', { text: player.name })
        : h('span', {
            className: 'unknown', text: player.uuid,
            title: 'Name not known',
        });

    const node = h('span', { className: 'player' }, headNode(player), name);
    if (player.kind === 'BOT') {
        name.classList.add('bot-name');
        node.append(h('span', { className: 'tag', text: 'bot', title: 'Bot (e.g. a Carpet fake player)' }));
    }
    return node;
}

/** The skin's face (the classic Steve's, if there is none), a bot icon for made-up bots, or gray while it loads. */
function headNode(player) {
    if (player.skin) {
        return h('img', { className: 'head', src: `/heads/${player.skin}.png`, alt: '', width: '24', height: '24' });
    }
    if (player.kind === 'BOT' && isOfflineUuid(player.uuid)) return botIcon();
    return h('span', { className: 'head head-none', title: 'Skin not loaded yet' });
}

/** Version 3 UUIDs are offline-mode ones: no Mojang account, so no skin. */
function isOfflineUuid(uuid) {
    return uuid.charAt(14) === '3';
}

const SVG_NS = 'http://www.w3.org/2000/svg';

/** A small outline robot head, drawn in the text colour. */
function botIcon() {
    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('class', 'head head-bot');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    const shapes = [
        ['rect', { x: 4, y: 7.5, width: 16, height: 12, rx: 3 }],         // head
        ['line', { x1: 12, y1: 4.5, x2: 12, y2: 7.5 }],                   // antenna
        ['circle', { cx: 12, cy: 3, r: 1.5 }],
        ['line', { x1: 1.5, y1: 11.5, x2: 1.5, y2: 15.5 }],               // ears
        ['line', { x1: 22.5, y1: 11.5, x2: 22.5, y2: 15.5 }],
        ['circle', { cx: 9, cy: 12.5, r: 1.6, class: 'filled' }],         // eyes
        ['circle', { cx: 15, cy: 12.5, r: 1.6, class: 'filled' }],
        ['line', { x1: 9.5, y1: 16.5, x2: 14.5, y2: 16.5 }],              // mouth
    ];
    for (const [tag, attributes] of shapes) {
        const shape = document.createElementNS(SVG_NS, tag);
        for (const [name, value] of Object.entries(attributes)) shape.setAttribute(name, String(value));
        svg.append(shape);
    }
    return svg;
}

// ---- marking bots and players: hold left Shift over a row ----

function canEdit() {
    return Boolean(state.data && state.data.editing);
}

function isMarking() {
    return state.shiftHeld && canEdit();
}

function setShiftHeld(held) {
    if (state.shiftHeld === held) return;
    state.shiftHeld = held;
    document.body.classList.toggle('marking', isMarking());
    if (isMarking()) window.addEventListener('wheel', scrollWhileMarking, { passive: false });
    else window.removeEventListener('wheel', scrollWhileMarking);
    if (!held && state.stale) {
        state.stale = false;
        load();
    }
}

// Browsers scroll sideways on Shift + wheel, which would make a long list impossible to go through.
function scrollWhileMarking(event) {
    if (event.ctrlKey) return; // zooming
    event.preventDefault();
    const unit = [1, 40, window.innerHeight][event.deltaMode]; // pixels, lines or pages
    window.scrollBy(0, (event.deltaY || event.deltaX) * unit);
}

function markButton(row) {
    const kind = row.kind === 'BOT' ? 'PLAYER' : 'BOT';
    const button = h('button', {
        type: 'button', className: 'mark', text: kind === 'BOT' ? 'Mark as bot' : 'Mark as player',
    });
    button.addEventListener('mousedown', event => event.preventDefault()); // Shift+click would select text
    button.addEventListener('click', () => {
        const last = state.lastMark;
        // The second click of a double click would hit the new button and undo the first.
        if (last && last.uuid === row.uuid && Date.now() - last.time < DOUBLE_CLICK_MS) return;
        mark(row.uuid, kind, button);
    });
    return button;
}

async function mark(uuid, kind, button) {
    button.disabled = true;
    let result;
    try {
        result = await postJson('/api/mark', { uuid, kind });
    } catch {
        result = { status: 0, body: { error: 'Cannot reach the server' } };
    }

    const { status, body } = result;
    if (status === 401) {
        state.session.authenticated = false;
        showLogin('Your session has expired. Please log in again.');
        return;
    }
    if (status !== 200) {
        button.disabled = false;
        button.textContent = body.error || `Error ${status}`;
        return;
    }

    state.lastMark = { uuid, time: Date.now() };
    const row = state.data && state.data.view && state.data.view.rows.find(r => r.uuid === uuid);
    if (row) {
        Object.assign(row, { kind: body.kind, skin: body.skin });
        // Only this cell: rebuilding the table would swallow a click that is under way on the next row.
        const tr = state.tbody.querySelector(`tr[data-uuid="${uuid}"]`);
        if (tr) tr.cells[0].replaceChildren(playerCell(row));
    }
    if (isMarking()) state.stale = true; // totals, records and hidden bots follow when Shift is released
    else load();
}

// ---- login ----

function showLogin(message) {
    clearTimeout(state.refreshTimer);
    clearTimeout(state.retryTimer);
    state.route = null;
    state.data = null;
    hideMessage();
    el('app-view').hidden = true;
    el('app-controls').hidden = true;
    el('login-view').hidden = false;
    el('insecure-warning').hidden = !state.session || state.session.secure || state.session.httpWarnings === false;
    el('login-error').textContent = message || '';
    el('password').value = '';
    el('password').focus();
}

async function onLogin(event) {
    event.preventDefault();
    const button = el('login-button');
    const password = el('password').value;
    button.disabled = true;
    el('login-error').textContent = '';

    let result;
    try {
        result = await postJson('/api/login', { password });
    } catch {
        el('login-error').textContent = 'Cannot reach the server.';
        button.disabled = false;
        return;
    }

    el('password').value = '';
    const { status, body } = result;
    if (status === 200) {
        state.session.authenticated = true;
        button.disabled = false;
        showApp();
        return;
    }

    el('login-error').textContent = status === 401 ? 'Wrong password.'
        : status === 429 ? 'Too many wrong passwords.'
        : (body.error || `Error ${status}`);
    if (body.retryAfter > 0) startLockCountdown(body.retryAfter);
    else button.disabled = false;
}

function startLockCountdown(seconds) {
    const button = el('login-button');
    let remaining = seconds;
    clearInterval(state.lockTimer);
    const tick = () => {
        if (remaining <= 0) {
            clearInterval(state.lockTimer);
            button.disabled = false;
            button.textContent = 'Log in';
            return;
        }
        button.disabled = true;
        button.textContent = `Try again in ${formatDuration(remaining)}`;
        remaining--;
    };
    tick();
    state.lockTimer = setInterval(tick, 1000);
}

function formatDuration(seconds) {
    if (seconds < 60) return `${seconds}s`;
    const minutes = Math.floor(seconds / 60);
    return `${minutes}m ${seconds % 60}s`;
}

async function onLogout() {
    try {
        await postJson('/api/logout', {});
    } catch {
        // the cookie is cleared by the server; if it is unreachable, just show the login form
    }
    state.session.authenticated = false;
    showLogin();
}

// ---- messages ----

function showMessage(text) {
    const message = el('message');
    message.textContent = text;
    message.hidden = false;
}

function hideMessage() {
    el('message').hidden = true;
}

window.addEventListener('error', event => showPageError(event.error || event.message));
window.addEventListener('unhandledrejection', event => showPageError(event.reason));

init();
