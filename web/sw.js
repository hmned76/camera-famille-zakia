/*
 * Service worker minimal du portail Camera Famille Zakia.
 * Volontairement SANS cache : le direct MJPEG, les sessions et les commandes
 * ne doivent jamais être servis depuis une copie périmée. Sa présence suffit
 * pour que le site soit installable comme application (PWA).
 */
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));
self.addEventListener('fetch', () => { /* laisse le navigateur faire la requête réseau normale */ });
