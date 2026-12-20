// A player's profile (#player/<uuid>): their skin, name, OG nick and UUID, play time, records and total stats, and
// their statistics in tabs: the most dominant ones, then everything they have in each category. Opening one adds a tab for it beside "Players", which stays until it is closed.
// With web.allow-editing, the card also sets the OG nick and marks the player as a bot or a player.

import { postJson } from './api.js';
import { el, h, isLive } from './dom.js';
import { formatAgo, formatNumber, formatPercent, formatTicks, spaced, statHint, statName } from './format.js';
import { canEdit } from './marking.js';
import { botIcon, isOfflineUuid } from './player.js';
import { CATEGORIES, PLAYERS, PROFILE, profileHash, statHash, AVERAGES, TOTALS } from './routing.js';
import { skinModel } from './skinModel.js';
import { actions, currentRows, sessionExpired, state } from './state.js';
import { buildTable, fillTable, filterInput } from './table.js';

const TICK_MS = 50;
/** The same limit as the server's. */
const MAX_OG_NAME = 32;

const COLUMNS = [
    {
        key: 'stat', label: 'Statistic', type: 'text', width: '46%',
        value: row => statLabel(row),
        cell: row => h('a', { href: statHash(row.category, row.key), text: statLabel(row),
            title: statHint(row.category, row.stat) }),
    },
    {
        key: 'value', label: 'Value', type: 'num', width: '27%',
        value: row => row.value, cell: row => (row.type === 'PLAIN' ? formatNumber(row.value) : row.formatted),
    },
    {
        // In dominance order by default: share of the total, then value.
        key: 'percent', label: '% of total', type: 'num', width: '27%',
        value: row => [row.value / row.total, row.value],
        title: row => `${formatNumber(row.value)} of ${formatNumber(row.total)} (#${row.rank})`,
        cell: row => percentCell(row),
    },
];

export const PROFILE_SORT = { key: 'percent', dir: 'desc' };

/** An average has no share of a total: the last column is the player's rank in it instead. */
const RANK_COLUMN = {
    key: 'percent', label: 'Rank', type: 'num', width: '27%',
    value: row => row.rank, cell: row => rankCell(row),
};

function columnsFor(category) {
    return category === AVERAGES ? [...COLUMNS.slice(0, 2), RANK_COLUMN] : COLUMNS;
}

/** With the category in front among the dominant stats; in a category's tab it goes without saying. */
function statLabel(row) {
    return state.data && state.data.category ? statName(row.category, row.stat) : `${row.category}: ${row.stat}`;
}

// ---- the profile tab ----

let tab = null;
let tabLink = null;

/** The tab for the last opened profile, hidden until one is opened. */
export function createProfileTab() {
    tabLink = h('a', { href: '#', text: 'Player' });
    const close = h('button', { type: 'button', className: 'tab-close', title: 'Close', 'aria-label': 'Close the profile tab', text: '×' });
    close.addEventListener('click', closeProfileTab);
    tab = h('span', { className: 'tab-profile' }, tabLink, close);
    tab.dataset.category = PROFILE;
    tab.hidden = true;
    return tab;
}

/** Shows the tab for this profile; the name follows once it is loaded. */
export function openProfileTab(uuid) {
    if (tab.dataset.uuid !== uuid) {
        tab.dataset.uuid = uuid;
        state.profileCategory = ''; // another player starts on the first tab and page again
        state.profilePages = 1;
        tabLink.textContent = 'Player';
        tabLink.title = uuid;
    }
    tabLink.href = profileHash(uuid);
    tab.hidden = false;
}

function closeProfileTab() {
    tab.hidden = true;
    delete tab.dataset.uuid;
    if (state.route && state.route.category === PROFILE) location.hash = '#' + PLAYERS;
}

// ---- the view ----

export function renderProfile(firstRender) {
    const profile = state.data.profile;
    const online = (state.data.onlinePlayers || []).includes(profile.uuid);
    tabLink.textContent = profile.name || 'Unknown player';

    const playTime = h('dd', { text: profile.playTimeFormatted });
    const ogLine = profile.ogName ? h('p', { className: 'profile-og', text: `OG nick: ${profile.ogName}` }) : null;
    state.groupRows = null;
    state.totalElement = null;
    // Built once per tab; refreshes only replace the card and the rows, so typing in the filter is not interrupted.
    if (firstRender) buildFrame(profile.uuid);
    el('content').querySelector('.profile-card-holder').replaceChildren(
        h('section', { className: 'profile-card' },
            skinNode(profile),
            h('div', { className: 'profile-info' },
                h('h2', { className: 'profile-name' },
                    h('span', { className: profile.name ? '' : 'unknown', text: profile.name || 'Unknown name' }),
                    profile.kind === 'BOT' ? h('span', { className: 'tag', text: 'bot', title: 'Bot (e.g. a Carpet fake player)' }) : null,
                    online ? h('span', { className: 'online-dot', title: 'Online now' }) : null),
                ogLine,
                h('p', { className: 'profile-uuid', text: profile.uuid }),
                updatedLine(),
                h('dl', { className: 'profile-facts' },
                    fact('Time played', playTime),
                    fact('Records', h('dd', { text: formatNumber(profile.records), title: 'Server records held, shared ones included' })),
                    fact('Total stats', h('dd', { text: formatNumber(profile.stats) })))),
            // Top right, beside the name: the edit buttons, then NameMC with laby.net below it.
            h('div', { className: 'profile-corner' },
                canEdit() ? editButtons(profile, ogLine) : null,
                state.data.mojang ? profileLinks(profile.uuid) : null)));
    fillTable(currentRows());
    const more = currentRows().length < profile.rows.length && !state.data.category;
    el('content').querySelector('.show-more-holder').replaceChildren(...(more ? [showMoreButton()] : []));

    // While they are online, play time counts up between refreshes, like on the rankings.
    clearInterval(state.viewTimer);
    if (online) {
        state.viewTimer = setInterval(() => {
            const ticks = isLive() ? Math.max(0, Math.floor((performance.now() - state.tickBase) / TICK_MS)) : 0;
            playTime.textContent = formatTicks(profile.playTime + ticks);
        }, 250);
    }
}

const DOMINANT_HINT = 'Biggest % of the server total, only within the top 10% of players.';

/** The empty card's place, the tabs, and the open tab's table. */
function buildFrame(uuid) {
    const category = state.data.category || '';
    const tab = (value, label) => {
        const link = h('a', { href: profileHash(uuid), text: label });
        link.classList.toggle('tab-dominant', value === '');
        if (value === '') link.title = DOMINANT_HINT;
        link.classList.toggle('tab-totals', value === TOTALS);
        link.classList.toggle('tab-averages', value === AVERAGES);
        link.classList.toggle('active', value === category);
        link.addEventListener('click', event => {
            event.preventDefault();
            if (value !== category) openCategory(value);
        });
        return link;
    };
    el('content').replaceChildren(
        h('div', { className: 'profile-card-holder' }),
        h('nav', { className: 'tabs', 'aria-label': 'Statistics of this player' },
            tab('', 'Most dominant statistics'),
            h('span', { className: 'tab-divider', 'aria-hidden': 'true' }),
            ...CATEGORIES.map(value => tab(value, spaced(value))),
            h('span', { className: 'tab-divider', 'aria-hidden': 'true' }),
            tab(TOTALS, 'Totals'),
            tab(AVERAGES, 'Averages')),
        category ? h('div', { className: 'view-header' },
            h('h2', { text: spaced(category).toUpperCase() }),
            filterInput('Filter statistics…', row => `${row.stat} ${statName(category, row.stat)}`)) : '',
        buildTable(columnsFor(category), emptyText(category)),
        h('div', { className: 'show-more-holder' }));
}

function emptyText(category) {
    if (!category) return 'No statistics yet.';
    return `No ${spaced(category)} statistics.`;
}

/** Another tab of the same profile. The old one stays on screen until the data for the new one is here. */
function openCategory(category) {
    state.profileCategory = category;
    state.filter = '';
    state.sort = category === AVERAGES ? { key: 'stat', dir: 'asc' } : { ...PROFILE_SORT }; // no shares to sort by
    state.holdRender = false; // an unsaved OG nick is dropped, as when going elsewhere
    state.data = null;        // so the answer builds the tab anew
    actions.load();
}

/** Shows the next page of dominant stats, which came with the profile: no request is needed. */
function showMoreButton() {
    const button = h('button', { type: 'button', className: 'secondary show-more', text: 'Show more' });
    button.addEventListener('click', () => {
        state.profilePages++;
        fillTable(currentRows());
        if (currentRows().length >= state.data.profile.rows.length) button.remove();
    });
    return button;
}

function fact(label, value) {
    return h('div', {}, h('dt', { text: label }), value);
}

/** The player's NameMC and laby.net pages, each in a new tab. */
function profileLinks(uuid) {
    return h('div', { className: 'profile-links' },
        externalLink(`https://namemc.com/profile/${uuid}`, 'NameMC', 'Name history and skins on NameMC'),
        externalLink(`https://laby.net/@${uuid}`, 'laby.net', 'Name history, skins and capes on laby.net'));
}

function externalLink(href, text, title) {
    return h('a', { href, target: '_blank', rel: 'noopener noreferrer', text: `${text} ↗`, title });
}

/** When the name and skin were last confirmed; nothing for bots without a Mojang account. */
function updatedLine() {
    const checked = state.data.checked;
    if (!checked) return null;
    return h('p', { className: 'profile-updated', text: `Last updated ${formatAgo(state.data.now - checked)}` });
}

// ---- editing: the OG nick and bot or player ----

/** "Add/Edit OG nick" and "Mark as bot/player". ogLine is the shown OG nick, or null. */
function editButtons(profile, ogLine) {
    const edit = h('button', {
        type: 'button', className: 'secondary profile-og-button', text: profile.ogName ? 'Edit OG nick' : 'Add OG nick',
    });
    edit.addEventListener('click', () => {
        const form = ogForm(profile, () => {
            form.replaceWith(ogLine || '');
            edit.hidden = false;
            resumeRefresh();
        });
        if (ogLine) ogLine.replaceWith(form);
        else el('content').querySelector('.profile-name').after(form);
        edit.hidden = true;
        form.querySelector('input').focus();
    });

    const kind = profile.kind === 'BOT' ? 'PLAYER' : 'BOT';
    const mark = h('button', {
        type: 'button', className: kind === 'BOT' ? 'secondary' : 'secondary profile-mark-player',
        text: kind === 'BOT' ? 'Mark as bot' : 'Mark as player',
    });
    mark.addEventListener('click', () => send(mark, '/api/mark', { uuid: profile.uuid, kind }));
    return h('div', { className: 'profile-actions' }, edit, mark);
}

/** The OG nick field: Enter or Save saves (empty removes it), Esc or Cancel goes back. */
function ogForm(profile, cancel) {
    state.holdRender = true; // a refresh would rebuild the card and throw away what is being typed
    const input = h('input', {
        type: 'text', value: profile.ogName || '', maxLength: MAX_OG_NAME, placeholder: 'OG nick (empty removes it)',
        'aria-label': 'OG nick',
    });
    const save = h('button', { type: 'submit', text: 'Save' });
    const back = h('button', { type: 'button', className: 'secondary', text: 'Cancel' });
    const form = h('form', { className: 'profile-og-edit' }, input, save, back);
    form.addEventListener('submit', event => {
        event.preventDefault();
        send(save, '/api/ogname', { uuid: profile.uuid, name: input.value.trim() });
    });
    back.addEventListener('click', cancel);
    input.addEventListener('keydown', event => { if (event.key === 'Escape') cancel(); });
    return form;
}

/** Posts a change, then reloads the profile; an error shows on the button. */
async function send(button, path, data) {
    button.disabled = true;
    let result;
    try {
        result = await postJson(path, data);
    } catch {
        result = { status: 0, body: { error: 'Cannot reach the server' } };
    }
    if (result.status === 401) {
        state.holdRender = false;
        sessionExpired();
        return;
    }
    if (result.status !== 200) {
        button.disabled = false;
        button.textContent = result.body.error || `Error ${result.status}`;
        return;
    }
    resumeRefresh();
}

function resumeRefresh() {
    state.holdRender = false;
    actions.load();
}

/** The skin as a 3D model, the robot for bots with made-up names, or a gray figure while it loads. */
function skinNode(profile) {
    if (profile.skin) return skinModel(profile.uuid, profile.skin, Boolean(state.data.slim));
    if (profile.kind === 'BOT' && isOfflineUuid(profile.uuid)) return botIcon('profile-skin head-bot');
    return h('span', { className: 'profile-skin skin-none', title: 'Skin not loaded yet' });
}

/** A trophy if the player holds the server record (shared or not), then their share. */
function percentCell(row) {
    const share = formatPercent(row.value, row.total);
    return row.rank === 1 ? withTrophy(share) : share;
}

/** "#2", or "#1" with a trophy. Nobody holds a record of 0. */
function rankCell(row) {
    const rank = `#${row.rank}`;
    return row.rank === 1 && row.value > 0 ? withTrophy(rank) : rank;
}

function withTrophy(text) {
    return h('span', { className: 'record' },
        h('span', { className: 'trophy', title: 'Server record' }, trophyIcon()), text);
}

const SVG_NS = 'http://www.w3.org/2000/svg';

/** A cup with two handles on a stand, in the trophy colour. */
function trophyIcon() {
    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    const shapes = [
        ['path', { d: 'M7 3h10v6a5 5 0 0 1-10 0z', class: 'filled' }],          // bowl
        ['path', { d: 'M7 5H4v2a3 3 0 0 0 3 3' }],                              // left handle
        ['path', { d: 'M17 5h3v2a3 3 0 0 1-3 3' }],                             // right handle
        ['rect', { x: 11, y: 13, width: 2, height: 5, class: 'filled' }],       // stem
        ['rect', { x: 7, y: 18, width: 10, height: 3, rx: 1, class: 'filled' }], // base
    ];
    for (const [tag, attributes] of shapes) {
        const shape = document.createElementNS(SVG_NS, tag);
        for (const [name, value] of Object.entries(attributes)) shape.setAttribute(name, String(value));
        svg.append(shape);
    }
    return svg;
}
