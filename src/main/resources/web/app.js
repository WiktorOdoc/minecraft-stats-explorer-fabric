// Entry point: starts the page, follows the address (#players, #player/<uuid>, #<category>, #<category>/<stat>) and
// loads the data for it. Everything else is in components/.

import { api } from './components/api.js';
import { CATEGORY_SORT, renderCategory } from './components/categoryView.js';
import { el, h, hideMessage, isAppVisible, isLive, showContentMessage, showMessage, showPageError } from './components/dom.js';
import { spaced } from './components/format.js';
import { initLogin, showLogin } from './components/login.js';
import { initMarking, isMarking } from './components/marking.js';
import { PLAYERS_SORT, renderPlayers } from './components/playersView.js';
import { createProfileTab, openProfileTab, PROFILE_SORT, renderProfile } from './components/profileView.js';
import { apiUrl, CATEGORIES, parseHash, PLAYERS, PROFILE, TOTALS, AVERAGES } from './components/routing.js';
import { isDraggingSkin } from './components/skinModel.js';
import { actions, currentRows, sessionExpired, state } from './components/state.js';
import { STAT_SORT, renderStat } from './components/statView.js';
import { fillTable } from './components/table.js';
import { resetTicks, updateTicker, updateTotal } from './components/ticking.js';

actions.load = load;
actions.showApp = showApp;
actions.showLogin = showLogin;

// ---- startup ----

async function init() {
    initLogin();
    initMarking();
    el('refresh-button').addEventListener('click', () => load());

    const bots = el('bots-toggle');
    bots.checked = localStorage.getItem('mse-bots') !== 'off';
    bots.addEventListener('change', () => {
        localStorage.setItem('mse-bots', bots.checked ? 'on' : 'off');
        load();
    });

    const zeros = el('zeros-toggle');
    zeros.checked = state.showZeros = localStorage.getItem('mse-zeros') !== 'off';
    zeros.addEventListener('change', () => {
        state.showZeros = zeros.checked;
        localStorage.setItem('mse-zeros', zeros.checked ? 'on' : 'off');
        if (state.data && state.data.view) fillTable(currentRows()); // the rows are already here: no reload
    });

    const live = el('live-toggle');
    live.checked = localStorage.getItem('mse-live') !== 'off';
    live.addEventListener('change', () => {
        localStorage.setItem('mse-live', live.checked ? 'on' : 'off');
        if (live.checked) load();
        else {
            scheduleRefresh();
            if (state.ticker) { // back to the values from the server
                fillTable(currentRows());
                updateTotal();
            }
        }
        updateTicker();
    });

    window.addEventListener('hashchange', route);
    document.addEventListener('visibilitychange', () => {
        if (!document.hidden && isAppVisible() && isLive()) load();
        else scheduleRefresh();
        updateTicker();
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
        const players = h('a', { href: '#' + PLAYERS, className: 'tab-players', text: 'Players' });
        players.dataset.category = PLAYERS;
        tabs.append(players, createProfileTab(), h('span', { className: 'tab-divider', 'aria-hidden': 'true' }));
        for (const category of CATEGORIES) {
            const link = h('a', { href: '#' + category, text: spaced(category) });
            link.dataset.category = category;
            tabs.append(link);
        }
        const divider = h('span', { className: 'tab-divider', 'aria-hidden': 'true' });
        const totals = h('a', { href: '#' + TOTALS, className: 'tab-totals', text: 'Totals' });
        totals.dataset.category = TOTALS;
        const averages = h('a', { href: '#' + AVERAGES, className: 'tab-averages', text: 'Averages' });
        averages.dataset.category = AVERAGES;
        tabs.append(divider, totals, averages);
    }
    route();
}

// ---- routing ----

function route() {
    if (!isAppVisible()) return;

    const next = parseHash();
    state.route = next;
    state.data = null;
    state.filter = '';
    state.sort = { ...(next.category === PLAYERS ? PLAYERS_SORT : next.category === PROFILE ? PROFILE_SORT
        : next.stat ? STAT_SORT : CATEGORY_SORT) };
    // Averages have no totals or shares to sort by, neither as a category nor as a profile's tab.
    if (!next.stat && (next.category === AVERAGES || (next.category === PROFILE && state.profileCategory === AVERAGES))) {
        state.sort = { key: 'stat', dir: 'asc' };
    }
    clearInterval(state.viewTimer);
    state.holdRender = false; // an unsaved OG nick is dropped when going elsewhere
    el('zeros-label').hidden = !next.stat; // only rankings have rows to hide
    if (next.category === PROFILE) openProfileTab(next.uuid);

    for (const link of el('tabs').children) {
        link.classList.toggle('active', link.dataset.category === next.category);
    }
    showContentMessage('Loading…');
    updateTicker();
    load();
}

// ---- loading data ----

async function load() {
    const current = state.route;
    if (!current) return;

    clearTimeout(state.retryTimer);
    const requestId = ++state.requestId;

    let result;
    try {
        result = await api(apiUrl(current, el('bots-toggle').checked, state.profileCategory));
    } catch (error) {
        if (requestId !== state.requestId) return;
        const reason = error && error.name === 'TimeoutError' ? 'the server did not answer'
            : 'the server cannot be reached, or a browser extension (such as an ad blocker) blocked the request';
        el('status').textContent = 'Connection lost, retrying…';
        if (state.data === null) {
            // Nothing shown yet: say why instead of leaving "Loading…" up.
            showContentMessage(`Could not load the data: ${reason}. Retrying…`);
        }
        clearTimeout(state.retryTimer);
        state.retryTimer = setTimeout(load, 3000);
        return;
    }
    if (requestId !== state.requestId) return; // a newer request replaced this one

    const { status, body } = result;
    if (status === 401) {
        sessionExpired();
        return;
    }
    if (status === 503 && body.loading) {
        state.data = null; // the table is replaced by the message, so the next answer has to build it again
        showContentMessage('Loading player statistics…');
        state.retryTimer = setTimeout(load, 2000);
        return;
    }
    if (status !== 200) {
        state.data = null;
        showContentMessage(body.error || `Error ${status}`);
        scheduleRefresh();
        return;
    }

    if (isMarking() || state.holdRender || isDraggingSkin()) {
        // Rows must not move under the cursor while marking, or the click would hit someone else; an OG nick being
        // typed must not be thrown away; and the skin being turned must stay where it is.
        state.stale = true;
        scheduleRefresh();
        return;
    }

    const firstRender = state.data === null;
    state.data = body;
    // A bot's profile always compares it with everyone (the server includes the bots whatever is asked), so the
    // checkbox would do nothing there.
    el('bots-label').hidden = current.category === PROFILE && body.profile.kind === 'BOT';
    resetTicks(body);
    updateStatus(body);
    try {
        if (current.category === PLAYERS) renderPlayers(firstRender);
        else if (current.category === PROFILE) renderProfile(firstRender);
        else if (current.stat) renderStat(firstRender);
        else renderCategory(firstRender);
    } catch (error) {
        showPageError(error);
        return;
    }
    scheduleRefresh();
}

function scheduleRefresh() {
    clearTimeout(state.refreshTimer);
    if (!isLive() || document.hidden || !isAppVisible()) return;
    const seconds = (state.session && state.session.refreshSeconds) || 10;
    state.refreshTimer = setTimeout(load, seconds * 1000);
}

function updateStatus(data) {
    const status = el('status');
    status.textContent = `${data.online} online`;
    status.title = 'Updated ' + new Date(data.updated).toLocaleTimeString();
}

window.addEventListener('error', event => showPageError(event.error || event.message));
window.addEventListener('unhandledrejection', event => showPageError(event.reason));

init();
