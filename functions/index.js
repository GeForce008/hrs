// Push-Benachrichtigungen für den Wochenplan (Ronny & Sanny).
//
// Zwei Auslöser:
// 1. onDocumentUpdated: Partner-Aktivität, Spiele-Züge, Einkauf, Termine,
//    Kühlschrank-Notiz, Gutscheine, erledigte Aufgaben.
// 2. onSchedule (jede Minute): Aufgaben-/Termin-Erinnerungen und
//    morgendlicher Überblick, passend zu den Einstellungen in der App.
//
// Gesendet werden reine Daten-Nachrichten; der Service Worker
// (firebase-messaging-sw.js) zeigt sie als Benachrichtigung an.

const { onDocumentUpdated } = require('firebase-functions/v2/firestore');
const { onSchedule } = require('firebase-functions/v2/scheduler');
const { initializeApp } = require('firebase-admin/app');
const { getFirestore, FieldValue } = require('firebase-admin/firestore');
const { getMessaging } = require('firebase-admin/messaging');

initializeApp();
const db = getFirestore();

const PROFILES = ['Ronny', 'Sanny'];
const other = (profile) => (profile === 'Ronny' ? 'Sanny' : 'Ronny');

function prefsFor(data, profile) {
  return (data.notificationSettings && data.notificationSettings[profile]) || {};
}

function wants(data, profile, categoryKey) {
  const prefs = prefsFor(data, profile);
  if (prefs.enabled === false) return false;
  if (categoryKey && prefs[categoryKey] === false) return false;
  return true;
}

async function sendPush(roomRef, data, profile, categoryKey, title, body, tag) {
  if (!wants(data, profile, categoryKey)) return;
  const tokens = (data.pushTokens && data.pushTokens[profile]) || [];
  if (!tokens.length) return;
  const response = await getMessaging().sendEachForMulticast({
    tokens,
    data: { title, body: body || '', tag: tag || '', url: './' },
    webpush: { headers: { Urgency: 'high', TTL: '3600' } },
  });
  // Ungültige Tokens aufräumen, damit sie nicht ewig mitlaufen.
  const invalid = [];
  response.responses.forEach((res, i) => {
    if (!res.success) {
      const code = res.error && res.error.code;
      if (
        code === 'messaging/registration-token-not-registered' ||
        code === 'messaging/invalid-registration-token' ||
        code === 'messaging/invalid-argument'
      ) {
        invalid.push(tokens[i]);
      }
    }
  });
  if (invalid.length) {
    await roomRef.update({
      [`pushTokens.${profile}`]: FieldValue.arrayRemove(...invalid),
    });
  }
}

function todayKeyBerlin() {
  // Datum in Europe/Berlin als YYYY-MM-DD
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Europe/Berlin' }).format(new Date());
}

exports.pushOnRoomUpdate = onDocumentUpdated(
  { document: 'wochenplan_rooms/{roomId}', region: 'europe-west3' },
  async (event) => {
    const before = event.data.before.data() || {};
    const after = event.data.after.data() || {};
    const roomRef = event.data.after.ref;

    // Nur Token-/Zeitstempel-Änderungen sind kein Ereignis.
    const relevant = [
      'mpGames', 'shoppingList', 'fridgeNote', 'calendarEvents',
      'redeemedVouchers', 'completed',
    ];
    const changed = relevant.some(
      (field) => JSON.stringify(before[field]) !== JSON.stringify(after[field])
    );
    if (!changed) return;

    const jobs = [];

    // Spiele: Zugwechsel
    const games = [
      ['unoMatch', 'UNO'],
      ['bsMatch', 'Schiffe versenken'],
      ['memMatch', 'Memory'],
      ['rommeMatch', 'Rommé'],
    ];
    for (const [key, label] of games) {
      const oldMatch = (before.mpGames && before.mpGames[key]) || {};
      const newMatch = (after.mpGames && after.mpGames[key]) || {};
      if (
        newMatch.status === 'playing' &&
        newMatch.turn &&
        oldMatch.turn !== newMatch.turn
      ) {
        jobs.push(sendPush(roomRef, after, newMatch.turn, 'games',
          `${label}: Du bist dran!`, 'Dein Zug im Duell wartet.', `rs_turn_${key}`));
      }
    }

    // Einkaufszettel: neuer Eintrag vom Partner
    const oldShopIds = new Set((before.shoppingList || []).map((i) => i.id));
    for (const item of after.shoppingList || []) {
      if (!oldShopIds.has(item.id) && PROFILES.includes(item.addedBy)) {
        jobs.push(sendPush(roomRef, after, other(item.addedBy), 'shopping',
          `Neuer Einkaufs-Eintrag von ${item.addedBy}`, item.text, `rs_shop_${item.id}`));
      }
    }

    // Kühlschrank-Notiz
    const oldNote = before.fridgeNote || {};
    const newNote = after.fridgeNote || {};
    if (
      newNote.text &&
      (newNote.updatedAt || 0) > (oldNote.updatedAt || 0) &&
      PROFILES.includes(newNote.author)
    ) {
      jobs.push(sendPush(roomRef, after, other(newNote.author), 'partnerActivity',
        `Neue Kühlschrank-Notiz von ${newNote.author}`, newNote.text, 'rs_fridge_note'));
    }

    // Neuer Kalender-Termin (nicht an den Ersteller)
    const oldEventIds = new Set((before.calendarEvents || []).map((e) => e.id));
    for (const ev of after.calendarEvents || []) {
      if (oldEventIds.has(ev.id)) continue;
      const targets = ev.person === 'Beide' ? PROFILES : [ev.person];
      for (const target of targets) {
        if (!PROFILES.includes(target) || target === ev.createdBy) continue;
        jobs.push(sendPush(roomRef, after, target, 'calendar',
          'Neuer gemeinsamer Termin', `${ev.title} (${ev.date})`, `rs_new_ev_${ev.id}`));
      }
    }

    // Gutschein eingelöst
    const oldVoucherIds = new Set((before.redeemedVouchers || []).map((v) => v.id));
    for (const voucher of after.redeemedVouchers || []) {
      if (!oldVoucherIds.has(voucher.id) && PROFILES.includes(voucher.by)) {
        jobs.push(sendPush(roomRef, after, other(voucher.by), 'partnerActivity',
          `${voucher.by} hat einen Gutschein eingelöst!`, voucher.title, `rs_voucher_${voucher.id}`));
      }
    }

    // Aufgabe heute erledigt
    const today = todayKeyBerlin();
    const oldDone = (before.completed && before.completed[today]) || {};
    const newDone = (after.completed && after.completed[today]) || {};
    const schedule = after.schedule || [];
    for (const entryId of Object.keys(newDone)) {
      if (!newDone[entryId] || oldDone[entryId]) continue;
      const task = schedule.find((t) => t.id === entryId);
      if (!task) continue;
      // Wer abgehakt hat, steht nicht in den Daten; wie in der App wird
      // der jeweils andere informiert.
      const actor = task.person === 'Beide' ? null : task.person;
      const targets = actor ? [other(actor)] : PROFILES;
      for (const target of targets) {
        jobs.push(sendPush(roomRef, after, target, 'partnerActivity',
          'Aufgabe erledigt!', `${task.name} (+${task.stars || 2} ⭐)`, `rs_done_${entryId}`));
      }
    }

    await Promise.allSettled(jobs);
  }
);

// Erinnerungen jede Minute prüfen (Aufgaben, Termine, Tagesüberblick).
exports.pushReminders = onSchedule(
  { schedule: 'every 1 minutes', timeZone: 'Europe/Berlin', region: 'europe-west3' },
  async () => {
    const rooms = await db.collection('wochenplan_rooms').get();
    const now = new Date();
    const berlinNow = new Date(now.toLocaleString('en-US', { timeZone: 'Europe/Berlin' }));
    const today = todayKeyBerlin();
    const dayKeys = ['So', 'Mo', 'Di', 'Mi', 'Do', 'Fr', 'Sa'];
    const todayDayKey = dayKeys[berlinNow.getDay()];
    const nowMins = berlinNow.getHours() * 60 + berlinNow.getMinutes();

    for (const roomDoc of rooms.docs) {
      const data = roomDoc.data() || {};
      const sentRef = roomDoc.ref.collection('pushState').doc('sent');
      const sentSnap = await sentRef.get();
      const sent = (sentSnap.exists && sentSnap.data().keys) || {};
      const newKeys = {};
      const jobs = [];

      const queue = (profile, categoryKey, key, title, body) => {
        if (sent[key] || newKeys[key]) return;
        newKeys[key] = Date.now();
        jobs.push(sendPush(roomDoc.ref, data, profile, categoryKey, title, body, key));
      };

      for (const profile of PROFILES) {
        const prefs = prefsFor(data, profile);
        if (prefs.enabled === false) continue;
        const lead = Number(prefs.leadMinutes ?? 5);
        const doneMap = (data.completed && data.completed[today]) || {};
        const myTasks = (data.schedule || []).filter(
          (e) => e.day === todayDayKey && (e.person === profile || e.person === 'Beide')
        );

        // Morgendlicher Überblick ab 08:30
        if (prefs.dailyDigest !== false && nowMins >= 8 * 60 + 30 && nowMins <= 11 * 60) {
          const openTasks = myTasks.filter((e) => !doneMap[e.id]).length;
          const todayEvents = eventsForDate(data, today).filter(
            (ev) => ev.person === profile || ev.person === 'Beide'
          ).length;
          if (openTasks > 0 || todayEvents > 0) {
            queue(profile, 'dailyDigest', `digest_${profile}_${today}`,
              `Guten Morgen ${profile}!`,
              `Heute stehen ${openTasks} ${openTasks === 1 ? 'Aufgabe' : 'Aufgaben'} & ${todayEvents} ${todayEvents === 1 ? 'Termin' : 'Termine'} an.`);
          }
        }

        // Aufgaben-Erinnerungen
        if (prefs.tasks !== false) {
          for (const entry of myTasks) {
            if (doneMap[entry.id] || !entry.time) continue;
            const [hh, mm] = entry.time.split(':').map(Number);
            if (Number.isNaN(hh) || Number.isNaN(mm)) continue;
            const targetMins = hh * 60 + mm;
            if (nowMins >= targetMins - lead && nowMins <= targetMins + 1) {
              queue(profile, 'tasks', `task_${profile}_${entry.id}_${today}_${lead}`,
                lead > 0 ? `In ${lead} Min (${entry.time} Uhr): ${entry.name}` : `Jetzt dran (${entry.time} Uhr): ${entry.name}`,
                entry.note || `${entry.category} • +${entry.stars || 2} ⭐`);
            }
          }
        }

        // Termin-Erinnerungen
        if (prefs.calendar !== false) {
          for (const ev of eventsForDate(data, today)) {
            if (ev.person !== profile && ev.person !== 'Beide') continue;
            if (ev.allDay) {
              if (nowMins >= 9 * 60) {
                queue(profile, 'calendar', `cal_${profile}_${ev.id}_${today}_allday`,
                  `Heute: ${ev.title}`, ev.note || 'Ganztägiger Eintrag im Kalender');
              }
            } else if (ev.time) {
              const [hh, mm] = ev.time.split(':').map(Number);
              if (Number.isNaN(hh) || Number.isNaN(mm)) continue;
              const targetMins = hh * 60 + mm;
              if (nowMins >= targetMins - lead && nowMins <= targetMins + 1) {
                queue(profile, 'calendar', `cal_${profile}_${ev.id}_${today}_${lead}`,
                  lead > 0 ? `Termin in ${lead} Min (${ev.time} Uhr)` : `Termin jetzt (${ev.time} Uhr)`,
                  `${ev.title}${ev.note ? ` • ${ev.note}` : ''}`);
              }
            }
          }
        }
      }

      await Promise.allSettled(jobs);
      if (Object.keys(newKeys).length) {
        // Gesendete Schlüssel merken (max. 7 Tage), damit nichts doppelt kommt.
        const cutoff = Date.now() - 7 * 24 * 60 * 60 * 1000;
        const merged = { ...sent, ...newKeys };
        for (const key of Object.keys(merged)) {
          if (merged[key] < cutoff) delete merged[key];
        }
        await sentRef.set({ keys: merged });
      }
    }
  }
);

function eventsForDate(data, dateKey) {
  const md = dateKey.slice(5);
  return (data.calendarEvents || []).filter((ev) => {
    if (ev.repeatYearly) return (ev.date || '').slice(5) === md;
    return ev.date === dateKey;
  });
}
