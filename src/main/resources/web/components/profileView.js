// A player's profile (#player/<uuid>): their skin, name and UUID, play time, records and total stats, and their most
// notable statistics. Opening one adds a tab for it beside "Players", which stays until it is closed.

import { el, h, isLive } from './dom.js';
import { formatNumber, formatPercent, formatTicks } from './format.js';
import { botIcon, isOfflineUuid } from './player.js';
import { PLAYERS, PROFILE, profileHash, statHash } from './routing.js';
import { state } from './state.js';
import { buildTable, fillTable } from './table.js';

const TICK_MS = 50;

const COLUMNS = [
    {
        key: 'stat', label: 'Statistic', type: 'text', width: '46%',
        value: row => `${row.category}: ${row.stat}`,
        cell: row => h('a', { href: statHash(row.category, row.key), text: `${row.category}: ${row.stat}` }),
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

export function renderProfile() {
    const profile = state.data.profile;
    const online = (state.data.onlinePlayers || []).includes(profile.uuid);
    tabLink.textContent = profile.name || 'Unknown player';

    const playTime = h('dd', { text: profile.playTimeFormatted });
    state.groupRows = null;
    state.totalElement = null;
    el('content').replaceChildren(
        h('section', { className: 'profile-card' },
            skinNode(profile),
            h('div', { className: 'profile-info' },
                h('h2', { className: 'profile-name' },
                    h('span', { className: profile.name ? '' : 'unknown', text: profile.name || 'Unknown name' }),
                    profile.kind === 'BOT' ? h('span', { className: 'tag', text: 'bot', title: 'Bot (e.g. a Carpet fake player)' }) : null,
                    online ? h('span', { className: 'online-dot', title: 'Online now' }) : null),
                h('p', { className: 'profile-uuid', text: profile.uuid }),
                h('dl', { className: 'profile-facts' },
                    fact('Time played', playTime),
                    fact('Records', h('dd', { text: formatNumber(profile.records), title: 'Server records held, shared ones included' })),
                    fact('Total stats', h('dd', { text: formatNumber(profile.stats) }))))),
        h('h3', { className: 'profile-section', text: 'Most notable statistics' }),
        buildTable(COLUMNS));
    fillTable(profile.notable);

    // While they are online, play time counts up between refreshes, like on the rankings.
    clearInterval(state.viewTimer);
    if (online) {
        state.viewTimer = setInterval(() => {
            const ticks = isLive() ? Math.max(0, Math.floor((performance.now() - state.tickBase) / TICK_MS)) : 0;
            playTime.textContent = formatTicks(profile.playTime + ticks);
        }, 250);
    }
}

function fact(label, value) {
    return h('div', {}, h('dt', { text: label }), value);
}

/** The front of the whole skin, the robot for bots with made-up names, or a gray figure while it loads. */
function skinNode(profile) {
    if (profile.skin) {
        const file = state.data.slim ? `${profile.skin}-slim` : profile.skin;
        return h('img', { className: 'profile-skin', src: `/bodies/${file}.png`, alt: '', width: '96', height: '192' });
    }
    if (profile.kind === 'BOT' && isOfflineUuid(profile.uuid)) return botIcon('profile-skin head-bot');
    return h('span', { className: 'profile-skin skin-none', title: 'Skin not loaded yet' });
}

/** A trophy if the player holds the server record (shared or not), then their share. */
function percentCell(row) {
    const share = formatPercent(row.value, row.total);
    if (row.rank !== 1) return share;
    return h('span', { className: 'record' },
        h('span', { className: 'trophy', title: 'Server record' }, trophyIcon()), share);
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
