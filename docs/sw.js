// AstraDrop: one registration per paired Android phone (scope ./d/<id>/), each with its own
// push subscription. A push says which phone wants to send and the one-time link to its page.
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (e) { e.waitUntil(self.clients.claim()); });

self.addEventListener('push', function (e) {
  var d = {};
  try { d = e.data ? e.data.json() : {}; } catch (_) { d = { b: e.data ? e.data.text() : '' }; }
  // a fixed worker reaches this iPhone even if the Home Screen app isn't opened (best effort)
  try { self.registration.update(); } catch (_) {}
  var shown = self.registration.showNotification(d.t || 'AstraDrop', {
    body: d.b || '',
    tag: 'astradrop-' + (d.a || ''),
    renotify: true,
    icon: 'icon-round-192.png',
    data: { u: d.u || '', l: d.l || '', a: d.a || '' }
  });
  // "got it", to the phone that sent it (only ever a phone on the local network)
  var ack = Promise.resolve();
  if (d.n && /^https:\/\/(10|172-(1[6-9]|2\d|3[01])|192-168)-[0-9-]+\.local-ip\.sh(:\d+)?\//.test(d.u || '')) {
    ack = fetch(new URL(d.u).origin + '/ack?n=' + encodeURIComponent(d.n), { mode: 'no-cors', cache: 'no-store' }).catch(function () {});
  }
  e.waitUntil(Promise.all([shown, ack]));
});

self.addEventListener('notificationclick', function (e) {
  e.notification.close();
  var u = (e.notification.data && e.notification.data.u) || '';
  var l = (e.notification.data && e.notification.data.l) || '';
  var a = (e.notification.data && e.notification.data.a) || '';
  // iOS only opens this app's own pages from a notification (a phone's local address was refused,
  // which left the user on the setup page with no files), so open ours and let it go on from there
  var home = new URL('../../', self.registration.scope);
  if (/^https?:\/\/((10|172\.(1[6-9]|2\d|3[01])|192\.168)\.[0-9.]+|(10|172-(1[6-9]|2\d|3[01])|192-168)-[0-9-]+\.local-ip\.sh)(:\d+)?\//.test(u)) home.search = 'go=' + encodeURIComponent(u) + (/^[a-z]{2}$/.test(l) ? '&l=' + l : '') + (/^[A-Za-z0-9]{1,40}$/.test(a) ? '&a=' + a : '');
  // Windows, Linux, ChromeOS: the browser opens the phone's page itself (a Mac may be an iPad, so it goes the iPhone way)
  var pc = /Windows|Linux|CrOS/.test(self.navigator.userAgent) && !/Android/.test(self.navigator.userAgent);
  if (pc && home.search) { e.waitUntil(self.clients.openWindow(u)); return; }
  e.waitUntil(self.clients.openWindow(home.href));
});
