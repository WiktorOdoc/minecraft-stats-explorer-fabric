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

/** A wait in seconds: "45s" or "3m 5s". */
export function formatDuration(seconds) {
    if (seconds < 60) return `${seconds}s`;
    const minutes = Math.floor(seconds / 60);
    return `${minutes}m ${seconds % 60}s`;
}
