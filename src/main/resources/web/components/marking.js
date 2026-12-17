// Marking players as bots or real players: hold left Shift over a row and click (only with web.allow-editing).

import { postJson } from './api.js';
import { h } from './dom.js';
import { actions, currentRows, sessionExpired, state } from './state.js';

const DOUBLE_CLICK_MS = 500;

/** Watches left Shift, which shows the mark buttons. */
export function initMarking() {
    document.addEventListener('keydown', event => { if (event.code === 'ShiftLeft') setShiftHeld(true); });
    document.addEventListener('keyup', event => { if (event.code === 'ShiftLeft') setShiftHeld(false); });
    // A release is not reported while another window has the focus.
    document.addEventListener('pointermove', event => { if (!event.shiftKey) setShiftHeld(false); });
    window.addEventListener('blur', () => setShiftHeld(false));
}

export function canEdit() {
    return Boolean(state.data && state.data.editing);
}

/** While true, the table must not be rebuilt: rows moving under the cursor would make a click hit someone else. */
export function isMarking() {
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
        actions.load();
    }
}

// Browsers scroll sideways on Shift + wheel, which would make a long list impossible to go through.
function scrollWhileMarking(event) {
    if (event.ctrlKey) return; // zooming
    event.preventDefault();
    const unit = [1, 40, window.innerHeight][event.deltaMode]; // pixels, lines or pages
    window.scrollBy(0, (event.deltaY || event.deltaX) * unit);
}

/** The button that turns this row's player into a bot or back; onMarked(row) redraws its cell. */
export function markButton(row, onMarked) {
    const kind = row.kind === 'BOT' ? 'PLAYER' : 'BOT';
    const button = h('button', {
        type: 'button', className: kind === 'BOT' ? 'mark' : 'mark mark-player',
        text: kind === 'BOT' ? 'Mark as bot' : 'Mark as player',
    });
    button.addEventListener('mousedown', event => event.preventDefault()); // Shift+click would select text
    button.addEventListener('click', () => {
        const last = state.lastMark;
        // The second click of a double click would hit the new button and undo the first.
        if (last && last.uuid === row.uuid && Date.now() - last.time < DOUBLE_CLICK_MS) return;
        mark(row.uuid, kind, button, onMarked);
    });
    return button;
}

async function mark(uuid, kind, button, onMarked) {
    button.disabled = true;
    let result;
    try {
        result = await postJson('/api/mark', { uuid, kind });
    } catch {
        result = { status: 0, body: { error: 'Cannot reach the server' } };
    }

    const { status, body } = result;
    if (status === 401) {
        sessionExpired();
        return;
    }
    if (status !== 200) {
        button.disabled = false;
        button.textContent = body.error || `Error ${status}`;
        return;
    }

    state.lastMark = { uuid, time: Date.now() };
    const row = currentRows().find(r => r.uuid === uuid);
    if (row) {
        Object.assign(row, { kind: body.kind, skin: body.skin });
        onMarked(row);
    }
    if (isMarking()) state.stale = true; // totals, records and hidden bots follow when Shift is released
    else actions.load();
}
