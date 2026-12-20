// What the page is showing right now, shared by all components.

export const state = {
    session: null,
    route: null,       // { category, stat }
    data: null,        // last API response for the current view
    columns: [],
    tbody: null,
    totalElement: null,
    sort: { key: 'total', dir: 'desc' },
    filter: '',
    filterText: () => '',
    showZeros: true,   // whether a ranking lists players with a value of 0
    groupRows: null,   // splits the sorted rows into headed groups (the players list), or null for one plain list
    online: new Set(),
    requestId: 0,
    refreshTimer: null,
    retryTimer: null,
    lockTimer: null,
    shiftHeld: false,  // left Shift, which shows the mark buttons
    stale: false,      // the table needs a reload when Shift is released
    holdRender: false, // the profile's OG nick is being edited: refreshes wait
    profileCategory: '', // the profile's open tab: a category, or '' for the most dominant stats
    profilePages: 1,   // how many pages of the profile's dominant stats are shown ("Show more")
    emptyText: 'No data yet.', // what the current table shows without rows
    lastMark: null,    // { uuid, time }
    rowElements: new Map(), // uuid -> { tr, row } of the rows shown
    tickBase: 0,       // performance.now() at the moment the stats were captured
    tickingRows: 0,    // online players among the rows, whose ticking stats grow
    lastTick: -1,
    ticker: null,
    viewTimer: null,   // a view's own timer (the profile's play time), stopped when the view changes
};

/**
 * Filled in by app.js, so components can reload the data or show the login form without importing app.js
 * (which imports them).
 */
export const actions = {
    load: () => {},
    showApp: () => {},
    showLogin: (/* message */) => {},
};

/**
 * The rows of the current table: a ranking's players (without those at 0 while zeros are hidden), the stats in a
 * profile's table, or the rows of a category or the players list.
 */
export function currentRows() {
    if (!state.data) return [];
    // Cut before sorting: sorting by another column reorders the shown stats, it does not bring in hidden ones.
    // A category tab shows all its rows.
    if (state.data.profile) {
        const { rows } = state.data.profile;
        return state.data.category ? rows : rows.slice(0, state.profilePages * state.data.pageSize);
    }
    if (!state.data.view) return state.data.rows;
    const rows = state.data.view.rows;
    return state.showZeros ? rows : rows.filter(row => row.value !== 0);
}

/** The API said the session is gone: back to the login form. */
export function sessionExpired() {
    state.session.authenticated = false;
    actions.showLogin('Your session has expired. Please log in again.');
}
