// Small DOM helpers and the page-wide messages.

export const el = id => document.getElementById(id);

/** Creates an element: h('a', { href, className, text }, ...children). */
export function h(tag, props = {}, ...children) {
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

export function isAppVisible() {
    return !el('app-view').hidden;
}

/** True while the "Live" box is ticked. */
export function isLive() {
    return el('live-toggle').checked;
}

export function showMessage(text) {
    const message = el('message');
    message.textContent = text;
    message.hidden = false;
}

export function hideMessage() {
    el('message').hidden = true;
}

/** Replaces the view with a short message, such as "Loading…". */
export function showContentMessage(text) {
    el('content').replaceChildren(h('p', { className: 'message', text }));
}

/** Shows an unexpected error on the page, so a problem is visible instead of an endless "Loading…". */
export function showPageError(error) {
    console.error(error);
    showContentMessage('Something went wrong while showing this page: '
        + (error && error.message ? error.message : String(error)));
}
