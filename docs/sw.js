// AstraDrop: one registration per paired Android phone (scope ./d/<id>/), each with its own
// push subscription. A push says which phone wants to send and the one-time link to its page.
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (e) { e.waitUntil(self.clients.claim()); });

self.addEventListener('push', function (e) {
  var d = {};
  try { d = e.data ? e.data.json() : {}; } catch (_) { d = { b: e.data ? e.data.text() : '' }; }
  e.waitUntil(self.registration.showNotification(d.t || 'AstraDrop', {
    body: d.b || '',
    tag: 'astradrop-' + (d.a || ''),
    renotify: true,
    icon: 'icon-192.png',
    data: { u: d.u || '' }
  }));
});

self.addEventListener('notificationclick', function (e) {
  e.notification.close();
  var u = (e.notification.data && e.notification.data.u) || '';
  // only a phone on the local network, never anywhere else
  if (!/^https?:\/\/(10|172\.(1[6-9]|2\d|3[01])|192\.168)\.[0-9.]+(:\d+)?\//.test(u)) u = new URL('./', self.location).href;
  e.waitUntil(self.clients.openWindow(u));
});
