// The login form, the lockout countdown after wrong passwords, and logging out.

import { postJson } from './api.js';
import { el, hideMessage } from './dom.js';
import { formatDuration } from './format.js';
import { actions, state } from './state.js';
import { updateTicker } from './ticking.js';

export function initLogin() {
    el('login-form').addEventListener('submit', onLogin);
    el('logout-button').addEventListener('click', onLogout);
}

export function showLogin(message) {
    clearTimeout(state.refreshTimer);
    clearTimeout(state.retryTimer);
    clearInterval(state.viewTimer);
    state.holdRender = false;
    state.route = null;
    state.data = null;
    hideMessage();
    updateTicker();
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
        actions.showApp();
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

async function onLogout() {
    try {
        await postJson('/api/logout', {});
    } catch {
        // the cookie is cleared by the server; if it is unreachable, just show the login form
    }
    state.session.authenticated = false;
    showLogin();
}
