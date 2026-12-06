// Every bus on Dec 5 was inside this box: [south, west], [north, east]
const OTTAWA = [[45.25, -75.93], [45.48, -75.45]];

const map = L.map('map');
map.fitBounds(OTTAWA);

L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors'
}).addTo(map);