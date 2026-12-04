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
    data: { u: d.u || '', l: d.l || '' }
  }));
});

self.addEventListener('notificationclick', function (e) {
  e.notification.close();
  var u = (e.notification.data && e.notification.data.u) || '';
  var l = (e.notification.data && e.notification.data.l) || '';
  // iOS only opens this app's own pages from a notification (a phone's local address was refused,
  // which left the user on the setup page with no files), so open ours and let it go on from there
  var home = new URL('../../', self.registration.scope);
  if (/^https?:\/\/((10|172\.(1[6-9]|2\d|3[01])|192\.168)\.[0-9.]+|(10|172-(1[6-9]|2\d|3[01])|192-168)-[0-9-]+\.local-ip\.sh)(:\d+)?\//.test(u)) home.search = 'go=' + encodeURIComponent(u) + (/^[a-z]{2}$/.test(l) ? '&l=' + l : '');
  e.waitUntil(self.clients.openWindow(home.href));
});
