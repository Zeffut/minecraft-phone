// Amis, confidentialité et banque : node test/friends.mjs [url]  (wrangler dev --var ALLOW_OFFLINE:1, base neuve)
import WebSocket from "ws";

const URL_ = process.argv[2] || "ws://127.0.0.1:8787/ws";
const sleep = ms => new Promise(r => setTimeout(r, ms));
const rnd = () => Math.random().toString(16).slice(2, 10);

function client(name, uuid) {
  const ws = new WebSocket(URL_);
  const inbox = [];
  ws.on("message", (d, isBinary) => {
    if (isBinary) return;
    const m = JSON.parse(d.toString());
    inbox.push(m);
    if (m.t === "challenge") ws.send(JSON.stringify({ t: "auth", name, uuid }));
  });
  const wait = async (t, pred = () => true, ms = 5000) => {
    for (let i = 0; i < ms / 25; i++) {
      const k = inbox.findIndex(x => x.t === t && pred(x));
      if (k >= 0) return inbox.splice(k, 1)[0];
      await sleep(25);
    }
    throw new Error(name + " : pas de message " + t + " (reçus : " + inbox.map(x => x.t).join(",") + ")");
  };
  const any = async (preds, ms = 5000) => {
    for (let i = 0; i < ms / 25; i++) {
      const k = inbox.findIndex(x => preds.some(p => p(x)));
      if (k >= 0) return inbox.splice(k, 1)[0];
      await sleep(25);
    }
    throw new Error(name + " : rien reçu");
  };
  const none = async (t, pred = () => true, ms = 600) => { await sleep(ms); return !inbox.some(x => x.t === t && pred(x)); };
  const drain = () => inbox.splice(0);
  return { ws, wait, any, none, drain, send: o => ws.send(JSON.stringify(o)), inbox, uuid, name };
}

let n = 0;
const check = (c, msg) => { if (!c) throw new Error("ÉCHEC : " + msg); n++; console.log("ok -", msg); };
const tag = rnd();
const mk = async (name, ch) => {
  const c = client(name + tag.slice(0, 4), (ch + tag).padEnd(32, ch).slice(0, 32));
  c.me = (await c.wait("auth_ok")).me;
  await c.wait("state");
  const pv = await c.wait("privacy");
  c.privacyWasSet = pv.set;
  return c;
};

const a = await mk("Ann", "a"), b = await mk("Ben", "b"), c = await mk("Cat", "c"), d = await mk("Dan", "d");
check(a.privacyWasSet === false, "nouveau joueur : réglages par défaut ouverts (anciennes versions)");

// Une nouvelle version active les réglages anti-spam.
for (const x of [a, b, c]) { x.send({ t: "privacy_set", privacy: {} }); const p = await x.wait("privacy"); check(p.set && p.privacy.calls === "friends", x.name + " : anti-spam par défaut"); }

// SMS d'un inconnu -> demande d'ami avec le message
a.drain(); b.drain();
a.send({ t: "sms", to: b.me.number, body: "Salut, c'est Ann !" });
const held = await a.wait("error", m => m.ref === "sms");
check(held.held === true, "SMS d'inconnu retenu : " + held.msg);
const req = await b.wait("friend_event", m => m.kind === "request");
check(req.note === "Salut, c'est Ann !" && req.peer.uuid === a.uuid, "Ben reçoit la demande avec le message");
const sb = await b.wait("social", m => m.incoming.length === 1);
check(sb.incoming[0].note === "Salut, c'est Ann !", "demande listée chez Ben");
check(await b.none("sms"), "le SMS n'est pas remis tant que la demande n'est pas acceptée");

// Appel d'un inconnu refusé
c.send({ t: "call", to: b.me.number, video: false });
const ce = await c.wait("call_end");
check(/amis/.test(ce.reason), "appel d'un inconnu refusé : " + ce.reason);
c.send({ t: "call", to: b.me.number, video: true });
check(/FaceTime/.test((await c.wait("call_end")).reason), "FaceTime d'un inconnu refusé");

// Acceptation -> amis, le message est remis
b.send({ t: "friend_accept", uuid: a.uuid });
const smsB = await b.wait("sms");
check(smsB.msg.body === "Salut, c'est Ann !" && smsB.quiet, "message remis à l'acceptation");
const acc = await a.wait("friend_event", m => m.kind === "accepted");
check(acc.peer.uuid === b.uuid, "Ann est prévenue que Ben a accepté");
const sa = await a.wait("social", m => m.friends.some(f => f.uuid === b.uuid));
check(sa.friends.length === 1 && sa.outgoing.length === 0, "amis des deux côtés");
check((await a.wait("contacts", m => m.contacts.some(x => x.number === b.me.number))), "compat : Ben apparaît dans les contacts (anciennes versions)");

// Entre amis : SMS et appel passent
a.send({ t: "sms", to: b.me.number, body: "Tu viens ?" });
check((await b.wait("sms", m => m.msg.body === "Tu viens ?")), "SMS entre amis");
a.send({ t: "call", to: b.me.number, video: false });
const st = await b.wait("call_state");
check(st.me === "ringing", "appel entre amis : ça sonne");
b.send({ t: "hangup", id: st.id, why: "decline" });
await a.wait("call_end");

// Réponse autorisée à quelqu'un qui a écrit le premier : D (ancienne version, réglages ouverts) écrit à C
d.send({ t: "sms", to: c.me.number, body: "yo" });
check((await d.wait("error", m => m.ref === "sms")).held, "C filtre l'inconnu D");
c.send({ t: "sms", to: d.me.number, body: "re" });
check((await d.wait("sms", m => m.msg.body === "re")), "D (réglages ouverts) reçoit le SMS de C");
d.send({ t: "sms", to: c.me.number, body: "merci" });
check((await c.wait("sms", m => m.msg.body === "merci")), "D peut répondre à C qui lui a écrit");
c.send({ t: "friend_decline", uuid: d.uuid });
await c.wait("social", m => m.incoming.length === 0);
d.send({ t: "friend_req", uuid: c.uuid });
check(/demain/.test((await d.wait("error", m => m.ref === "friend")).msg), "après un refus, pas de nouvelle demande avant 24 h");

// Compat : ancienne version ajoute un contact = demande d'ami
d.send({ t: "contact_set", number: a.me.number, name: "Annie" });
check((await a.wait("friend_event", m => m.kind === "request" && m.peer.uuid === d.uuid)), "contact_set (ancienne version) = demande d'ami");
a.send({ t: "friend_decline", uuid: d.uuid });

// Blocage : C bloque B
b.send({ t: "privacy_set", privacy: { sms: "all", calls: "all" } });
await b.wait("privacy");
b.drain(); c.send({ t: "block", uuid: b.uuid });
await c.wait("social", m => m.blocked.some(x => x.uuid === b.uuid));
b.send({ t: "sms", to: c.me.number, body: "hey" });
check((await b.wait("error", m => m.ref === "sms")).msg === "Message non distribué", "bloqué : SMS refusé");
b.send({ t: "call", to: c.me.number });
check(/pas disponible/.test((await b.wait("call_end")).reason), "bloqué : appel refusé");
c.send({ t: "sms", to: b.me.number, body: "hey" });
check((await c.wait("error", m => m.ref === "sms")).msg === "Message non distribué", "celui qui bloque ne peut pas écrire non plus");
b.send({ t: "search", q: c.name.slice(0, 4) });
check((await b.wait("search")).people.every(p => p.uuid !== c.uuid), "bloqué : invisible dans la recherche");
b.send({ t: "friend_req", uuid: c.uuid });
check((await b.wait("error", m => m.ref === "friend")), "bloqué : pas de demande d'ami");
c.send({ t: "unblock", uuid: b.uuid });
await c.wait("social", m => m.blocked.length === 0);

// Confidentialité de la recherche et du numéro
d.send({ t: "search", q: a.name.slice(0, 5) });
const fa = (await d.wait("search")).people.find(p => p.uuid === a.uuid);
check(fa && fa.number === a.me.number && fa.online === false, "recherche : statut en ligne réservé aux amis");
a.send({ t: "privacy_set", privacy: { number: "friends", findName: false } });
await a.wait("privacy");
d.send({ t: "search", q: a.name.slice(0, 5) });
check((await d.wait("search")).people.every(p => p.uuid !== a.uuid), "introuvable par pseudo quand désactivé");
d.send({ t: "search", q: a.me.number.slice(0, 8) });
check((await d.wait("search")).people.every(p => p.uuid !== a.uuid), "introuvable par numéro quand masqué");
b.send({ t: "search", q: a.name.slice(0, 5) });
const fb = (await b.wait("search")).people.find(p => p.uuid === a.uuid);
check(fb && fb.number === a.me.number && fb.online, "un ami trouve toujours Ann, avec numéro et statut");
a.send({ t: "privacy_set", privacy: { bogus: 1, calls: "n'importe quoi", reads: "oui" } });
const pv = (await a.wait("privacy")).privacy;
check(pv.calls === "friends" && pv.reads === true && !("bogus" in pv), "valeurs de réglages invalides ignorées");

// Accusés de lecture
b.send({ t: "read", peer: a.me.number, upTo: smsB.msg.id });
check((await a.wait("read", m => m.by === b.me.number)), "accusé de lecture transmis");
b.send({ t: "privacy_set", privacy: { reads: false } });
await b.wait("privacy");
b.send({ t: "read", peer: a.me.number, upTo: smsB.msg.id + 1 });
check(await a.none("read"), "accusés de lecture désactivés : rien n'est transmis");

// ---- Banque ----
// Virement à un non-ami refusé (réglage par défaut), à un ami accepté
const bal = async x => { x.send({ t: "bank" }); return (await x.wait("bank", m => !m.sent && !m.received)).me.balance; };
const a0 = await bal(a), b0 = await bal(b);
c.send({ t: "pay", to: a.me.number, amount: 5 });
check(/amis/.test((await c.wait("error", m => m.ref === "pay")).msg), "virement d'un non-ami refusé");
for (const bad of [0, -5, 1.5, "10", 1e12, NaN]) {
  a.send({ t: "pay", to: b.me.number, amount: bad, ref: "bad" + rnd() });
  check((await a.wait("error", m => m.ref === "pay")).msg === "Montant invalide", "montant refusé : " + JSON.stringify(bad));
}
const ref = "op" + rnd() + rnd();
for (let i = 0; i < 5; i++) a.send({ t: "pay", uuid: b.uuid, amount: 7, memo: "Pain\u0000\nfrais", ref });
const sent = [];
for (let i = 0; i < 5; i++) sent.push(await a.wait("bank", m => m.sent));
check(sent.filter(s => !s.sent.dup).length === 1 && sent.every(s => s.sent.id === sent[0].sent.id), "même clé envoyée 5 fois : un seul virement");
check(sent[0].sent.memo === "Pain frais", "motif nettoyé");
check((await bal(a)) === a0 - 7 && (await bal(b)) === b0 + 7, "soldes exacts après rejeu");
a.send({ t: "pay", uuid: b.uuid, amount: 8, ref });
check((await a.wait("error", m => m.ref === "pay")).msg === "Opération déjà utilisée", "clé réutilisée pour un autre montant refusée");

const PAYR = [m => m.t === "bank" && m.sent, m => m.t === "error" && m.ref === "pay"];
// Double dépense : B vide son compte vers A en rafale depuis deux connexions concurrentes
const bNow = await bal(b);
const b2 = client(b.name, b.uuid);
await b2.wait("auth_ok");
await b.wait("kicked").catch(() => {});
const half = Math.floor(bNow / 2) + 1;
b2.send({ t: "pay", uuid: a.uuid, amount: half, ref: "x" + rnd() + rnd() });
b2.send({ t: "pay", uuid: a.uuid, amount: half, ref: "y" + rnd() + rnd() });
const r1 = await b2.any(PAYR);
const r2 = await b2.any(PAYR);
const oks = [r1, r2].filter(r => r.t === "bank").length;
check(oks === 1, "pas de double dépense (1 seul des 2 virements de " + half + " passe)");
b2.send({ t: "bank" });
check((await b2.wait("bank", m => !m.sent)).me.balance === bNow - half, "solde jamais négatif");

// Limite de débit
let limited = false;
for (let i = 0; i < 14; i++) b2.send({ t: "pay", uuid: a.uuid, amount: 1, ref: "r" + i + rnd() + rnd() });
for (let i = 0; i < 14; i++) {
  const r = await b2.any(PAYR);
  if (r.t === "error" && /Doucement/.test(r.msg)) limited = true;
}
check(limited, "limite de virements par minute");

// Bonus quotidien : deux demandes simultanées n'en donnent qu'un
const dd = await mk("Eve", "e");
dd.send({ t: "daily" }); dd.send({ t: "daily" });
await sleep(800);
const dailies = dd.inbox.filter(m => m.t === "bank").length, errs = dd.inbox.filter(m => m.t === "error" && m.ref === "daily").length;
check(dailies === 1 && errs === 1, "bonus quotidien : un seul malgré le double clic");

// Audit : solde = journal pour tout le monde
for (const x of [a, b2, c, d, dd]) { x.send({ t: "bank_audit" }); const au = await x.wait("bank_audit"); check(au.ok, x.name + " : solde " + au.balance + " = journal " + au.ledger); }

console.log(`\n${n} vérifications OK`);
process.exit(0);
