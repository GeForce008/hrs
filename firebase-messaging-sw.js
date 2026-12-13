// Service Worker für echte Push-Benachrichtigungen (Firebase Cloud Messaging).
// Zeigt Benachrichtigungen auch an, wenn die App geschlossen ist.
importScripts('https://www.gstatic.com/firebasejs/11.6.1/firebase-app-compat.js');
importScripts('https://www.gstatic.com/firebasejs/11.6.1/firebase-messaging-compat.js');

firebase.initializeApp({
  "apiKey": "AIzaSyD4k_haushalt_86c88_placeholder",
  "authDomain": "haushalt-86c88.firebaseapp.com",
  "projectId": "haushalt-86c88",
  "storageBucket": "haushalt-86c88.firebasestorage.app",
  "messagingSenderId": "868800000000",
  "appId": "1:868800000000:web:haushalt86c88"
});

const messaging = firebase.messaging();

// Der Server schickt reine Daten-Nachrichten, damit hier genau eine
// Benachrichtigung angezeigt wird (keine doppelte Anzeige durch FCM).
messaging.onBackgroundMessage((payload) => {
  const data = payload.data || {};
  const title = data.title || 'Wochenplan R&S';
  self.registration.showNotification(title, {
    body: data.body || '',
    icon: 'icon-192.png',
    badge: 'icon-192.png',
    tag: data.tag || undefined,
    renotify: !!data.tag,
    data: { url: data.url || './' },
  });
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const targetUrl = new URL(event.notification.data?.url || './', self.registration.scope).href;
  event.waitUntil(
    clients.matchAll({ type: 'window', includeUncontrolled: true }).then((windowClients) => {
      for (const client of windowClients) {
        if (client.url.startsWith(self.registration.scope) && 'focus' in client) {
          return client.focus();
        }
      }
      return clients.openWindow(targetUrl);
    })
  );
});
