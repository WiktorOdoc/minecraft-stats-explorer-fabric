// How a player is shown in a table: head, name, bot tag, online dot, and the mark button while editing.

import { h } from './dom.js';
import { canEdit, markButton } from './marking.js';
import { profileHash } from './routing.js';
import { state } from './state.js';

/** A player's name, or their UUID while the name is not known. */
export function displayName(player) {
    return player.name || player.uuid;
}

/** What the players filters search in: the name and the OG nick. */
export function searchName(player) {
    return player.ogName ? `${displayName(player)} ${player.ogName}` : displayName(player);
}

/** The player column of a ranking or the players list. */
export function playerCell(row) {
    const fragment = document.createDocumentFragment();
    const player = nameNode(row);
    if (canEdit()) player.append(markButton(row, redrawPlayerCell));
    fragment.append(player);
    if (state.online.has(row.uuid)) {
        fragment.append(h('span', { className: 'online-dot', title: 'Online now' }));
    }
    return fragment;
}

/** Only this cell: rebuilding the table would swallow a click that is under way on the next row. */
function redrawPlayerCell(row) {
    const shown = state.rowElements.get(row.uuid);
    if (shown) shown.tr.cells[0].replaceChildren(playerCell(row));
}

/**
 * Head, name and bot tag, all one link to the player's profile. The head always comes first and has a fixed size,
 * so names line up. The mark button goes beside the link, inside the returned element.
 */
export function nameNode(player) {
    const name = player.name
        ? h('span', { text: player.name })
        : h('span', { className: 'unknown', text: player.uuid, title: 'Name not known' });

    const link = h('a', { href: profileHash(player.uuid), className: 'player-link' }, headNode(player), name);
    if (player.ogName) link.title = `OG nick: ${player.ogName}`;
    if (player.kind === 'BOT') {
        name.classList.add('bot-name');
        link.append(h('span', { className: 'tag', text: 'bot', title: 'Bot (e.g. a Carpet fake player)' }));
    }
    return h('span', { className: 'player' }, link);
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
export function isOfflineUuid(uuid) {
    return uuid.charAt(14) === '3';
}

const SVG_NS = 'http://www.w3.org/2000/svg';

/** A small outline robot head, drawn in the text colour. */
export function botIcon(className = 'head head-bot') {
    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('class', className);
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
