// Every bus on Dec 5 was inside this box: [south, west], [north, east]
const OTTAWA = [[45.25, -75.93], [45.48, -75.45]];
const REFRESH_MS = 30_000;   // the poller saves a new snapshot every 30 s
const TIME_ZONE = 'America/Toronto';
const STALE_AFTER_S = 180;   // same 3-minute limit as the feed-health rule

const map = L.map('map');
map.fitBounds(OTTAWA);

L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
}).addTo(map);

// How each kind of bus is drawn
const KINDS = {
    running:   { label: 'Running a planned trip',         color: '#1f6feb', fill: '#1f6feb', weight: 1 },
    finished:  { label: 'Trip finished, still reporting', color: '#1f6feb', fill: '#a5c8fa', weight: 1 },
    cancelled: { label: 'On a trip marked cancelled',     color: '#d1242f', fill: '#ffffff', weight: 3 },
    unplanned: { label: 'Unplanned trip',                 color: '#57606a', fill: '#8c959f', weight: 1 }
};

// Extra popup line for statuses that need explaining
const NOTES = {
    SCHEDULED: 'Just started reporting; the status catches up within 30 s.',
    DUE:       'Just started reporting; the status catches up within 30 s.',
    CANCELLED: 'This trip was announced as cancelled, but this bus is reporting it.',
    COMPLETED: 'This trip counts as finished; the bus is still reporting it.',
    NONE:      'No trip with this ID is planned today.'
};

function kindOf(status) {
    switch (status) {
        case 'CANCELLED': return 'cancelled';
        case 'COMPLETED': return 'finished';
        case null:
        case undefined:   return 'unplanned';
        default:          return 'running';   // TRACKED, or a status one runner pass behind
    }
}

function styleOf(kind) {
    const k = KINDS[kind];
    return { radius: 6, color: k.color, weight: k.weight, fillColor: k.fill, fillOpacity: 0.9 };
}

// "1:42:07 p.m." in Ottawa time
function clock(instant) {
    return instant ? new Date(instant).toLocaleTimeString('en-CA', { timeZone: TIME_ZONE }) : 'unknown';
}

// Adds the date when it isn't today in Ottawa: "1:20:05 p.m." or "Dec 5, 10:58:12 p.m."
function when(instant) {
    const day = d => d.toLocaleDateString('en-CA', { timeZone: TIME_ZONE });
    const date = new Date(instant);
    if (day(date) === day(new Date())) return clock(instant);
    return `${date.toLocaleDateString('en-CA', { timeZone: TIME_ZONE, month: 'short', day: 'numeric' })}, ${clock(instant)}`;
}

// "3:52 p.m." in Ottawa time, for schedule times
function shortTime(instant) {
    return new Date(instant).toLocaleTimeString('en-CA', { timeZone: TIME_ZONE, hour: 'numeric', minute: '2-digit' });
}

// Adds one line of plain text (never read as HTML)
function addLine(parent, text, className) {
    const line = document.createElement('div');
    line.textContent = text;
    if (className) line.className = className;
    parent.append(line);
    return line;
}

function popupFor(p) {
    const box = document.createElement('div');
    addLine(box, p.headsign ? `Route ${p.route} to ${p.headsign}` : `Route ${p.route ?? '?'}`, 'popup-title');
    addLine(box, `Bus ${p.vehicleId}, trip ${p.tripId ?? 'none'}`);
    addLine(box, `Status: ${p.status ?? 'no planned trip'}`);
    const speed = p.speedMps == null ? '' : `, ${Math.round(p.speedMps * 3.6)} km/h`;
    addLine(box, `Reported at ${clock(p.reportedAt)}${speed}`);
    const note = NOTES[p.status ?? 'NONE'];
    if (note) addLine(box, note, 'popup-note');
    return box;
}

const markers = new Map();   // vehicleId -> its dot on the map

function showBuses(features) {
    const current = new Set();
    for (const feature of features) {
        const p = feature.properties;
        const position = L.GeoJSON.coordsToLatLng(feature.geometry.coordinates);   // [lon, lat] -> lat/lng
        const style = styleOf(kindOf(p.status));
        const marker = markers.get(p.vehicleId);
        if (marker) {
            marker.setLatLng(position).setStyle(style).setPopupContent(popupFor(p));
        } else {
            markers.set(p.vehicleId, L.circleMarker(position, style).bindPopup(popupFor(p)).addTo(map));
        }
        current.add(p.vehicleId);
    }
    for (const [vehicleId, marker] of markers) {
        if (!current.has(vehicleId)) {   // bus no longer in the feed
            marker.remove();
            markers.delete(vehicleId);
        }
    }
}

const legend = L.control({ position: 'bottomleft' });
legend.onAdd = () => L.DomUtil.create('div', 'legend');
legend.addTo(map);

function showLegend(features, receivedAt) {
    const counts = { running: 0, finished: 0, cancelled: 0, unplanned: 0 };
    for (const feature of features) counts[kindOf(feature.properties.status)]++;

    const box = legend.getContainer();
    box.replaceChildren();
    addLine(box, `${features.length} buses at ${clock(receivedAt)}`, 'legend-title');
    addLine(box, '', 'legend-age').id = 'positions-age';   // filled in every second
    for (const [kind, k] of Object.entries(KINDS)) {
        const row = addLine(box, `${k.label}: ${counts[kind]}`);
        const dot = document.createElement('span');
        dot.className = 'dot';
        dot.style.backgroundColor = k.fill;
        dot.style.border = `${k.weight}px solid ${k.color}`;
        row.prepend(dot);
    }
}

// Side panel: today's trips that didn't run as planned
const SECTIONS = [
    { key: 'ghost',     title: 'Ghosts',             note: "Never seen, while the feed was watched from the trip's start to its end." },
    { key: 'vanished',  title: 'Vanished',           note: 'Seen, then stopped reporting far from the last stop.' },
    { key: 'late',      title: 'Late, not seen yet', note: 'Over 10 min past the start and not seen; may still show up.' },
    { key: 'notJudged', title: 'Not judged',         note: 'Ended without a sighting while the app was not watching the whole time.' }
];
const openSections = new Set(['ghost', 'vanished', 'late']);   // "Not judged" starts closed
const routeFilter = document.getElementById('route-filter');
let tripGroups = null;

// MISSING splits at the scheduled end: before it the bus may still come, after it we can't tell
function groupTrips(ghosts, vanished, missing, now) {
    return {
        ghost: ghosts,
        vanished: vanished,
        late: missing.filter(trip => Date.parse(trip.scheduledEnd) > now),
        notJudged: missing.filter(trip => Date.parse(trip.scheduledEnd) <= now)
    };
}

// Route-number order: shorter names first, then text (6, 25, 39, E1, 105)
function byRouteNumber(a, b) {
    return a.length - b.length || a.localeCompare(b);
}

function fillRouteFilter(groups) {
    const routes = new Set();
    for (const trips of Object.values(groups)) {
        for (const trip of trips) routes.add(trip.route);
    }
    const chosen = routeFilter.value;
    if (chosen) routes.add(chosen);   // keep the choice even if its trips are gone
    routeFilter.replaceChildren(new Option('All routes', ''));
    for (const route of [...routes].sort(byRouteNumber)) routeFilter.add(new Option(route, route));
    routeFilter.value = chosen;
}

function detailFor(trip, key) {
    const times = `${shortTime(trip.scheduledStart)} to ${shortTime(trip.scheduledEnd)}`;
    if (key !== 'vanished') return times;
    const stop = trip.lastSeenStop != null && trip.lastStop != null
        ? ` at stop ${trip.lastSeenStop} of ${trip.lastStop}` : '';
    return `${times}; bus ${trip.vehicleId ?? '?'} last seen ${shortTime(trip.lastSeenAt)}${stop}`;
}

function tripItem(trip, key) {
    const item = document.createElement('li');
    addLine(item, `Route ${trip.route} to ${trip.headsign ?? '?'}`, 'trip-title');
    addLine(item, detailFor(trip, key), 'trip-detail');
    return item;
}

function showTrips() {
    if (tripGroups == null) return;   // nothing loaded yet
    const route = routeFilter.value;
    const box = document.getElementById('trip-lists');
    box.replaceChildren();
    for (const section of SECTIONS) {
        const trips = tripGroups[section.key].filter(trip => !route || trip.route === route);
        const block = document.createElement('details');
        block.open = openSections.has(section.key);
        block.addEventListener('toggle', () => {
            if (block.open) openSections.add(section.key); else openSections.delete(section.key);
        });
        const summary = document.createElement('summary');
        summary.textContent = `${section.title} (${trips.length})`;
        block.append(summary);
        addLine(block, section.note, 'section-note');
        const list = document.createElement('ul');
        for (const trip of trips) list.append(tripItem(trip, section.key));
        block.append(list);
        box.append(block);
    }
}

// Route table: today's ghost, vanished and cancelled trips per route, from /api/stats
const TOP_ROUTES = 10;
let lastStats = null;

function problemCount(r) {
    return r.counts.GHOST + r.counts.VANISHED + r.counts.CANCELLED;
}

function showDaySummary(stats) {
    const t = stats.totals;
    const planned = Object.values(t).reduce((sum, n) => sum + n, 0);   // every trip has exactly one status
    document.getElementById('day-summary').textContent =
        `${planned.toLocaleString('en-CA')} bus trips planned: ${t.GHOST} ghosts, `
        + `${t.VANISHED} vanished, ${t.CANCELLED} announced cancelled.`;
}

function showRouteTable(stats) {
    const rows = stats.routes
        .filter(r => problemCount(r) > 0)
        .sort((a, b) => b.counts.GHOST - a.counts.GHOST
            || b.counts.VANISHED - a.counts.VANISHED
            || b.counts.CANCELLED - a.counts.CANCELLED);   // stable: ties keep the API's route order
    const body = document.querySelector('#route-table tbody');
    body.replaceChildren();
    for (const r of rows.slice(0, TOP_ROUTES)) {
        const row = body.insertRow();
        const values = [r.route, r.counts.GHOST, r.counts.VANISHED, r.counts.CANCELLED, r.trips];
        values.forEach((value, i) => {
            const cell = row.insertCell();
            cell.textContent = value;
            if ((i === 1 || i === 2) && value > 0) cell.className = 'bad';   // ghost or vanished
        });
        if (r.route === routeFilter.value) row.className = 'chosen';
        row.addEventListener('click', () => chooseRoute(r.route));
    }
    document.getElementById('route-table-note').textContent =
        rows.length === 0 ? 'No ghost, vanished or cancelled trips yet today.'
            : rows.length > TOP_ROUTES ? `and ${rows.length - TOP_ROUTES} more routes` : '';
}

// Clicking a route filters the lists; clicking it again shows all routes
function chooseRoute(route) {
    const known = [...routeFilter.options].some(option => option.value === route);
    if (!known) routeFilter.add(new Option(route, route));
    routeFilter.value = routeFilter.value === route ? '' : route;
    showRouteChoice();
}

function showRouteChoice() {
    showTrips();
    if (lastStats != null) showRouteTable(lastStats);   // moves the highlight
}

routeFilter.addEventListener('change', showRouteChoice);

// "Positions 25 s old", counted up every second between refreshes
let positionsAgeAtFetch = null;   // seconds, measured by the server
let fetchedAt = 0;                // performance.now() when that answer arrived

function showPositionsAge() {
    const line = document.getElementById('positions-age');
    if (line == null || positionsAgeAtFetch == null) return;
    const seconds = Math.round(positionsAgeAtFetch + (performance.now() - fetchedAt) / 1000);
    line.textContent = seconds < 120 ? `Updated ${seconds} sec ago` : `Updated ${Math.round(seconds / 60)} min ago`;
}

setInterval(showPositionsAge, 1000);

const banner = document.getElementById('feed-banner');
let shownSnapshot = null;   // receivedAt of the buses now on the map

// level: 'ok', 'warning' or 'problem' (one CSS class each)
function setBanner(level, text) {
    banner.className = level;
    banner.textContent = text;
}

// One class on the map greys out every bus dot at once
function setStale(stale) {
    map.getContainer().classList.toggle('stale', stale);
}

function showFeedState(health) {
    const vehicles = health.vehiclePositions;   // null if never downloaded
    if (vehicles == null) {
        setStale(true);
        setBanner('problem', 'No bus positions have been downloaded yet.');
    } else if (vehicles.ageSeconds > STALE_AFTER_S) {
        setStale(true);
        setBanner('problem', `Bus positions are ${Math.round(vehicles.ageSeconds / 60)} min old `
            + `(from ${when(vehicles.builtAt)}). Grey dots show where the buses were then.`);
    } else if (!health.healthy) {
        setStale(false);
        setBanner('warning', 'The live feed has a problem: no new ghost or vanished verdicts until it is healthy again.');
    } else {
        setStale(false);
        setBanner('ok', `Live. Feeds healthy since ${when(health.healthySince)}; `
            + 'only trips starting after that can newly become ghosts.');
    }
}

function showUnreachable() {
    setStale(true);
    setBanner('problem', shownSnapshot
        ? `Can't reach the app. Grey dots show the buses at ${when(shownSnapshot)}`
        : "Can't reach the app.");
}

async function getJson(url) {
    const response = await fetch(url);
    if (!response.ok) throw new Error(`${url}: HTTP ${response.status}`);
    return response.json();
}

async function refresh() {
    try {
        const [buses, health, ghosts, vanished, missing, stats] = await Promise.all([
            getJson('/api/vehicles/live'),
            getJson('/api/feed/health'),
            getJson('/api/trips?status=GHOST'),
            getJson('/api/trips?status=VANISHED'),
            getJson('/api/trips?status=MISSING'),
            getJson('/api/stats')
        ]);
        showBuses(buses.features);
        showLegend(buses.features, buses.receivedAt);
        shownSnapshot = buses.receivedAt;
        showFeedState(health);
        positionsAgeAtFetch = health.vehiclePositions?.ageSeconds ?? null;
        fetchedAt = performance.now();
        showPositionsAge();
        tripGroups = groupTrips(ghosts.trips, vanished.trips, missing.trips, Date.parse(health.checkedAt));
        fillRouteFilter(tripGroups);
        showTrips();
        lastStats = stats;
        showDaySummary(stats);
        showRouteTable(stats);
    } catch (error) {
        console.warn('Could not refresh; keeping the last positions.', error);
        showUnreachable();
    }
}

// Waits 30 s after each refresh finishes (fixed delay), so a slow answer never overlaps the next
async function refreshForever() {
    await refresh();
    setTimeout(refreshForever, REFRESH_MS);
}

refreshForever();