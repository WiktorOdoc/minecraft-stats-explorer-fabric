// The page's address: #players, #player/<uuid>, #<category> or #<category>/<stat>.

// Same categories as the original Swing app.
export const CATEGORIES = ['custom', 'mined', 'broken', 'dropped', 'used', 'crafted', 'picked_up', 'killed', 'killed_by'];

/** The combined stats, computed by the server; routed like a category, with its own tab. */
export const TOTALS = 'totals';

/** Ratios such as K/D, also computed by the server. They have no server total and no shares. */
export const AVERAGES = 'averages';

/** The players list, routed like a category. */
export const PLAYERS = 'players';

/** A player's profile: #player/<uuid>. */
export const PROFILE = 'player';

export function statHash(category, statKey) {
    return '#' + category + '/' + encodeURIComponent(statKey);
}

export function profileHash(uuid) {
    return '#' + PROFILE + '/' + uuid;
}

/**
 * The current route, { category, stat, uuid }: stat is null except in a ranking, uuid is set only for a profile.
 */
export function parseHash() {
    let hash = '';
    try {
        hash = decodeURIComponent(location.hash.slice(1));
    } catch {
        // malformed hash: fall back to the default tab
    }
    const slash = hash.indexOf('/');
    const category = slash < 0 ? hash : hash.slice(0, slash);
    const stat = slash < 0 ? '' : hash.slice(slash + 1);
    if (category === PLAYERS) return { category, stat: null };
    if (category === PROFILE && stat) return { category, stat: null, uuid: stat };
    if (!CATEGORIES.includes(category) && category !== TOTALS && category !== AVERAGES) return { category: 'custom', stat: null };
    return { category, stat: stat || null };
}

/** The API request for a route. */
/** @param profileCategory only for a profile: the category to list all stats of, or '' for the dominant ones */
export function apiUrl(route, includeBots, profileCategory = '') {
    const params = new URLSearchParams();
    let path;
    if (route.category === PLAYERS) {
        path = '/api/players';
    } else if (route.category === PROFILE) {
        path = '/api/player';
        params.set('uuid', route.uuid);
        if (profileCategory) params.set('category', profileCategory);
    } else if (route.stat) {
        path = '/api/ranking';
        params.set('category', route.category);
        params.set('key', route.stat);
    } else {
        path = '/api/category';
        params.set('name', route.category);
    }
    if (!includeBots) params.set('bots', '0');
    const query = params.toString();
    return query ? `${path}?${query}` : path;
}
