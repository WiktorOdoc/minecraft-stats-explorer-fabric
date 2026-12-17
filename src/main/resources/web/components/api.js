// Requests to the mod's JSON API.

const REQUEST_TIMEOUT_MS = 15000;

/** Resolves to { status, body }; rejects only if the server cannot be reached or does not answer in time. */
export async function api(path, options = {}) {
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

export function postJson(path, data) {
    return api(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) });
}
