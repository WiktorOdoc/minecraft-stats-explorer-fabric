// How numbers, shares and durations are written on the page.

const numberFormat = new Intl.NumberFormat();
const percentFormat = new Intl.NumberFormat(undefined, { maximumFractionDigits: 4 });

export function formatNumber(value) {
    return numberFormat.format(value);
}

/** At most 3 significant figures and 4 decimal places: 12.3%, 0.0003%, and 0% for anything below 0.00005%. */
export function formatPercent(value, total) {
    const percent = total > 0 ? (value / total) * 100 : 0;
    const rounded = percent === 0 ? 0 : Number(percent.toPrecision(3));
    return percentFormat.format(rounded) + '%';
}

/** Game ticks as the server writes time stats: "1 hr, 2 min, 3 sec". */
export function formatTicks(ticks) {
    const seconds = Math.floor(ticks / 20);
    return `${Math.floor(seconds / 3600)} hr, ${Math.floor(seconds / 60) % 60} min, ${seconds % 60} sec`;
}

const relativeFormat = new Intl.RelativeTimeFormat('en', { numeric: 'auto' }); // the page's words are English
const AGO_UNITS = [['year', 365 * 86400], ['month', 30 * 86400], ['week', 7 * 86400], ['day', 86400], ['hour', 3600], ['minute', 60]];

/** How long ago something happened, from its age in milliseconds: "3 hours ago", "yesterday", "just now". */
export function formatAgo(ms) {
    const seconds = Math.max(0, ms / 1000);
    for (const [unit, size] of AGO_UNITS) {
        if (seconds >= size) return relativeFormat.format(-Math.floor(seconds / size), unit);
    }
    return 'just now';
}

/** A category's or statistic's name as the category tabs write it: "picked up" for picked_up. */
export function spaced(name) {
    return name.replaceAll('_', ' ');
}

const AVERAGE_NAMES = {
    life_duration: 'Average life duration',
    player_kill_death_ratio: 'Player K/D',
    kill_death_ratio: 'Overall K/D',
    session_duration: 'Average session',
};

const AVERAGE_HINTS = {
    life_duration: 'Play time divided by the number of lives (deaths + 1).',
    session_duration: 'Play time divided by the number of sessions (times left the game + 1).',
    player_kill_death_ratio: 'Player kills divided by deaths to players. No deaths counts as 1.',
    kill_death_ratio: 'Everything killed, players included, divided by deaths of any kind. No deaths counts as 1.',
};

const TOTAL_HINTS = {
    distance_on_foot: 'Walking, sprinting, crouching, swimming, walking on and under water, and climbing.',
    block_interactions: 'Opening containers, inspecting hoppers, droppers and dispensers, using workstations '
        + '(crafting table, furnace, anvil, ...) and enchanting.',
};

/** What an average or a less obvious total is made of, for a popup on its name; empty, which shows none, otherwise. */
export function statHint(category, stat) {
    if (category === 'averages') return AVERAGE_HINTS[stat] || '';
    return (category === 'totals' && TOTAL_HINTS[stat]) || '';
}

/**
 * A statistic's name in its category's tab; the combined ones read "Total distance", "Total picked up", ... and the
 * averages have names of their own.
 */
export function statName(category, stat) {
    if (category === 'averages') return AVERAGE_NAMES[stat] || spaced(stat);
    return category === 'totals' ? `Total ${spaced(stat)}` : spaced(stat);
}

/** A statistic's value in a category's table: averages are durations in ticks or ratios in hundredths. */
export function formatValue(category, stat, value) {
    if (category !== 'averages') return formatNumber(value);
    return stat.endsWith('_ratio') ? (value / 100).toFixed(2) : formatTicks(value);
}

/** A wait in seconds: "45s" or "3m 5s". */
export function formatDuration(seconds) {
    if (seconds < 60) return `${seconds}s`;
    const minutes = Math.floor(seconds / 60);
    return `${minutes}m ${seconds % 60}s`;
}
