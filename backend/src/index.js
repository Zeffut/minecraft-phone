// Relais en ligne du mod Minecraft Phone.
//
// Un seul Durable Object (« Hub ») garde les comptes, numéros, SMS, contacts, publications,
// la banque, et relaie la signalisation + l'audio/vidéo des appels. Les clients s'y connectent
// en WebSocket (API « hibernation » : le Hub dort quand personne ne parle).
//
// Authentification : sans mot de passe, avec le compte Minecraft officiel. Le relais envoie un
// « serverId » aléatoire, le client appelle sessionserver.mojang.com/session/minecraft/join avec
// son jeton de session, puis le relais vérifie avec .../hasJoined (comme un serveur en online-mode).

import { DurableObject } from "cloudflare:workers";

const UA = "mcphone-relay/1.0";
import MOJANG_KEYS from "./mojang-keys.json";

// ---- Vérification d'identité par certificat de profil Mojang ----------------------------------
// Les API Mojang refusent les requêtes venant de Cloudflare (403). On vérifie donc hors ligne :
// le client envoie le certificat de sa clé de chat (signé par Mojang) et signe le défi avec sa clé privée.
const b64 = (s) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0));
let mojangKeysPromise = null;
function mojangKeys() {
  if (!mojangKeysPromise) {
    mojangKeysPromise = Promise.all((MOJANG_KEYS.playerCertificateKeys || []).map((k) =>
      crypto.subtle.importKey("spki", b64(k.publicKey), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-1" }, false, ["verify"]).catch(() => null)
    )).then((l) => l.filter(Boolean));
  }
  return mojangKeysPromise;
}

async function verifyCertificate(uuid, m, challenge) {
  if (!m.key || !m.keySig || !m.sig || !m.keyExpires) return "pas de certificat";
  const expires = Number(m.keyExpires);
  if (!(expires > Date.now())) return "certificat expiré";
  const key = b64(m.key);
  const payload = new Uint8Array(24 + key.length);
  const dv = new DataView(payload.buffer);
  for (let i = 0; i < 16; i++) payload[i] = parseInt(uuid.substr(i * 2, 2), 16);
  dv.setBigInt64(16, BigInt(expires));
  payload.set(key, 24);
  const keys = await mojangKeys();
  if (!keys.length) return "clés Mojang absentes";
  let ok = false;
  for (const k of keys) {
    if (await crypto.subtle.verify("RSASSA-PKCS1-v1_5", k, b64(m.keySig), payload)) { ok = true; break; }
  }
  if (!ok) return "certificat non signé par Mojang";
  const player = await crypto.subtle.importKey("spki", key, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
  const good = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", player, b64(m.sig), new TextEncoder().encode("mcphone:" + challenge));
  return good ? null : "signature du défi invalide";
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/ws") {
      if (request.headers.get("Upgrade") !== "websocket") return new Response("WebSocket attendu", { status: 426 });
      const hub = env.HUB.get(env.HUB.idFromName("global"));
      return hub.fetch(request);
    }
    if (url.pathname === "/") return new Response("Minecraft Phone : relais en ligne OK (protocole 1)\n");
    if (url.pathname === "/diag") {
      // Vérifie que le serveur de sessions Mojang répond depuis Cloudflare (204 attendu pour une session inconnue).
      try {
        const r = await fetch("https://sessionserver.mojang.com/session/minecraft/hasJoined?username=Notch&serverId=diag" + Date.now(), { headers: { "User-Agent": UA } });
        const body = (await r.text()).slice(0, 200);
        let out = `hasJoined -> HTTP ${r.status}\n`;
        for (const u of ["https://api.minecraftservices.com/publickeys",
                         "https://api.minecraftservices.com/minecraft/profile/lookup/069a79f444e94726a5befca90e38aaf5",
                         "https://api.mojang.com/users/profiles/minecraft/Notch"]) {
          try { const x = await fetch(u, { headers: { "User-Agent": UA } }); out += `${u} -> HTTP ${x.status} ${(await x.text()).slice(0, 80).replace(/\s+/g, " ")}\n`; }
          catch (e) { out += `${u} -> ${e}\n`; }
        }
        return new Response(out + body.slice(0, 0));
      } catch (e) {
        return new Response(`hasJoined -> erreur ${e}\n`);
      }
    }
    return new Response("Introuvable", { status: 404 });
  },
};

const START_BALANCE = 500;
const DAILY_BONUS = 100;
const MAX_SMS = 1000;
const MAX_POST = 500;
const MAX_IMAGE = 200_000; // base64
const FRAME_AUDIO = 1, FRAME_VIDEO = 2;

export class Hub extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.env = env;
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS users (uuid TEXT PRIMARY KEY, name TEXT NOT NULL, number TEXT UNIQUE NOT NULL,
        balance INTEGER NOT NULL, daily INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL, seen INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, src TEXT NOT NULL, dst TEXT NOT NULL,
        body TEXT NOT NULL, ts INTEGER NOT NULL);
      CREATE INDEX IF NOT EXISTS messages_src ON messages(src);
      CREATE INDEX IF NOT EXISTS messages_dst ON messages(dst);
      CREATE TABLE IF NOT EXISTS contacts (owner TEXT NOT NULL, number TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY (owner, number));
      CREATE TABLE IF NOT EXISTS posts (id INTEGER PRIMARY KEY AUTOINCREMENT, author TEXT NOT NULL, text TEXT NOT NULL,
        image TEXT, ts INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS likes (post INTEGER NOT NULL, uuid TEXT NOT NULL, PRIMARY KEY (post, uuid));
      CREATE TABLE IF NOT EXISTS txs (id INTEGER PRIMARY KEY AUTOINCREMENT, src TEXT, dst TEXT NOT NULL, amount INTEGER NOT NULL,
        memo TEXT NOT NULL, ts INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS calls (id TEXT PRIMARY KEY, caller TEXT NOT NULL, callee TEXT NOT NULL, video INTEGER NOT NULL,
        state TEXT NOT NULL, ts INTEGER NOT NULL);
    `);
    // Sockets authentifiés par uuid (reconstruit après hibernation).
    this.online = new Map();
    for (const ws of ctx.getWebSockets()) {
      const a = ws.deserializeAttachment();
      if (a && a.uuid) this.online.set(a.uuid, ws);
    }
  }

  async fetch(request) {
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    const challenge = randomHex(20);
    server.serializeAttachment({ challenge });
    server.send(JSON.stringify({ t: "challenge", serverId: challenge }));
    return new Response(null, { status: 101, webSocket: client });
  }

  // ---- Utilitaires ---------------------------------------------------------------------------

  send(ws, obj) {
    try { ws.send(JSON.stringify(obj)); } catch (_) { /* socket fermé */ }
  }

  sendTo(uuid, obj) {
    const ws = this.online.get(uuid);
    if (ws) this.send(ws, obj);
  }

  user(uuid) { return this.sql.exec("SELECT * FROM users WHERE uuid = ?", uuid).toArray()[0]; }

  byNumber(number) { return this.sql.exec("SELECT * FROM users WHERE number = ?", normNumber(number)).toArray()[0]; }

  pub(u) { return u ? { uuid: u.uuid, name: u.name, number: u.number, online: this.online.has(u.uuid) } : null; }

  newNumber() {
    for (;;) {
      const n = "06" + String(Math.floor(Math.random() * 1e8)).padStart(8, "0");
      if (!this.byNumber(n)) return n;
    }
  }

  // ---- WebSocket -----------------------------------------------------------------------------

  async webSocketMessage(ws, raw) {
    const att = ws.deserializeAttachment() || {};
    if (typeof raw !== "string") return this.relayFrame(ws, att, raw);
    let m;
    try { m = JSON.parse(raw); } catch (_) { return; }
    if (!m || typeof m.t !== "string") return;
    try {
      if (!att.uuid) {
        if (m.t === "auth") await this.auth(ws, att, m);
        return;
      }
      const h = this["on_" + m.t];
      if (typeof h === "function") await h.call(this, ws, att.uuid, m);
    } catch (e) {
      this.send(ws, { t: "error", msg: "Erreur du relais : " + (e && e.message || e), ref: m.t });
    }
  }

  async webSocketClose(ws) { this.drop(ws); }
  async webSocketError(ws) { this.drop(ws); }

  drop(ws) {
    const a = ws.deserializeAttachment() || {};
    if (a.uuid && this.online.get(a.uuid) === ws) {
      this.online.delete(a.uuid);
      if (a.server && a.phone) this.castServer(a.server, a.uuid, { t: "phone", uuid: a.uuid, on: false });
      this.sql.exec("UPDATE users SET seen = ? WHERE uuid = ?", Date.now(), a.uuid);
      // Raccroche un appel en cours.
      for (const c of this.sql.exec("SELECT * FROM calls WHERE caller = ? OR callee = ?", a.uuid, a.uuid).toArray()) {
        this.endCall(c, "Déconnecté");
      }
    }
  }

  async auth(ws, att, m) {
    const name = String(m.name || "").slice(0, 16);
    let uuid = String(m.uuid || "").replace(/-/g, "").toLowerCase();
    if (!/^[a-z0-9_]{1,16}$/i.test(name)) return this.send(ws, { t: "auth_err", reason: "Pseudo invalide" });
    let verified = false;
    let authStatus = 0;
    let certErr = null;
    if (/^[0-9a-f]{32}$/.test(uuid)) {
      try { certErr = await verifyCertificate(uuid, m, att.challenge); } catch (e) { certErr = "erreur " + e; }
      if (certErr === null) verified = true;
    }
    if (!verified) try {
      const r = await fetch(`https://sessionserver.mojang.com/session/minecraft/hasJoined?username=${encodeURIComponent(name)}&serverId=${att.challenge}`, { headers: { "User-Agent": UA } });
      authStatus = r.status;
      if (r.status === 200) {
        const p = await r.json();
        if (p && p.id) { uuid = p.id.toLowerCase(); verified = true; }
      }
    } catch (_) { /* Mojang injoignable */ }
    if (!verified && this.env.ALLOW_OFFLINE !== "1") {
      return this.send(ws, { t: "auth_err", reason: `Compte Minecraft non vérifié (${certErr || "?"} ; Mojang ${authStatus})` });
    }
    if (!/^[0-9a-f]{32}$/.test(uuid)) return this.send(ws, { t: "auth_err", reason: "UUID invalide" });

    const now = Date.now();
    let u = this.user(uuid);
    if (!u) {
      this.sql.exec("INSERT INTO users (uuid, name, number, balance, daily, created, seen) VALUES (?, ?, ?, ?, 0, ?, ?)",
        uuid, name, this.newNumber(), START_BALANCE, now, now);
      this.sql.exec("INSERT INTO txs (src, dst, amount, memo, ts) VALUES (NULL, ?, ?, ?, ?)", uuid, START_BALANCE, "Bienvenue à la MineBanque", now);
    } else if (u.name !== name) {
      this.sql.exec("UPDATE users SET name = ? WHERE uuid = ?", name, uuid);
    }
    const old = this.online.get(uuid);
    if (old && old !== ws) {
      this.send(old, { t: "kicked", reason: "Connecté ailleurs" });
      old.serializeAttachment({});
      try { old.close(4000, "Connecté ailleurs"); } catch (_) {}
    }
    ws.serializeAttachment({ uuid, name });
    this.online.set(uuid, ws);
    this.send(ws, { t: "auth_ok", me: this.me(uuid), verified });
    this.on_sync(ws, uuid);
  }

  me(uuid) {
    const u = this.user(uuid);
    return { uuid: u.uuid, name: u.name, number: u.number, balance: u.balance,
      dailyReady: Date.now() - u.daily > 20 * 3600 * 1000 };
  }

  // ---- Présence en jeu : téléphone sorti, vu par les joueurs du même serveur ------------------
  // `server` est un condensé de l'adresse du serveur calculé par le client (jamais l'adresse elle-même).

  castServer(server, except, obj) {
    for (const [u, w] of this.online) {
      if (u === except) continue;
      const a = w.deserializeAttachment() || {};
      if (a.server === server) this.send(w, obj);
    }
  }

  on_presence(ws, uuid, m) {
    const att = ws.deserializeAttachment() || {};
    const server = typeof m.server === "string" && /^[0-9a-f]{16,64}$/.test(m.server) ? m.server : null;
    const phone = !!m.phone && !!server;
    const prevServer = att.server || null, prevPhone = !!att.phone;
    att.server = server;
    att.phone = phone;
    ws.serializeAttachment(att);
    if (prevServer && prevServer !== server && prevPhone) this.castServer(prevServer, uuid, { t: "phone", uuid, on: false });
    if (!server) return;
    if (server !== prevServer) {
      const list = [];
      for (const [u, w] of this.online) {
        if (u === uuid) continue;
        const a = w.deserializeAttachment() || {};
        if (a.server === server && a.phone) list.push(u);
      }
      this.send(ws, { t: "phones", uuids: list });
    }
    if (server !== prevServer ? phone : phone !== prevPhone) this.castServer(server, uuid, { t: "phone", uuid, on: phone });
  }

  // ---- Synchronisation ----------------------------------------------------------------------

  on_sync(ws, uuid) {
    const messages = this.sql.exec(
      `SELECT m.id, m.body, m.ts, s.number AS src, d.number AS dst FROM messages m
       JOIN users s ON s.uuid = m.src JOIN users d ON d.uuid = m.dst
       WHERE m.src = ? OR m.dst = ? ORDER BY m.id DESC LIMIT 400`, uuid, uuid).toArray().reverse();
    const contacts = this.sql.exec("SELECT number, name FROM contacts WHERE owner = ? ORDER BY name COLLATE NOCASE", uuid).toArray();
    const numbers = new Set([...messages.flatMap(m => [m.src, m.dst]), ...contacts.map(c => c.number)]);
    const people = [...numbers].map(n => this.pub(this.byNumber(n))).filter(Boolean);
    this.send(ws, { t: "state", me: this.me(uuid), messages, contacts, people, posts: this.feed(uuid), txs: this.txs(uuid) });
  }

  feed(uuid, before) {
    const rows = this.sql.exec(
      `SELECT p.id, p.text, p.ts, p.image IS NOT NULL AS hasImage, u.name, u.number,
         (SELECT COUNT(*) FROM likes l WHERE l.post = p.id) AS likes,
         (SELECT COUNT(*) FROM likes l WHERE l.post = p.id AND l.uuid = ?) AS liked
       FROM posts p JOIN users u ON u.uuid = p.author WHERE p.id < ? ORDER BY p.id DESC LIMIT 30`,
      uuid, before || Number.MAX_SAFE_INTEGER).toArray();
    return rows.map(r => ({ ...r, hasImage: !!r.hasImage, liked: !!r.liked }));
  }

  txs(uuid) {
    return this.sql.exec(
      `SELECT t.id, t.amount, t.memo, t.ts, s.name AS srcName, s.number AS srcNumber, d.name AS dstName, d.number AS dstNumber,
         CASE WHEN t.dst = ? THEN 1 ELSE 0 END AS incoming
       FROM txs t LEFT JOIN users s ON s.uuid = t.src JOIN users d ON d.uuid = t.dst
       WHERE t.src = ? OR t.dst = ? ORDER BY t.id DESC LIMIT 50`, uuid, uuid, uuid).toArray()
      .map(r => ({ ...r, incoming: !!r.incoming }));
  }

  // ---- SMS et contacts ----------------------------------------------------------------------

  on_sms(ws, uuid, m) {
    const body = String(m.body || "").slice(0, MAX_SMS).trim();
    const to = this.byNumber(m.to);
    if (!body) return;
    if (!to) return this.send(ws, { t: "error", msg: "Ce numéro n'existe pas", ref: "sms" });
    const me = this.user(uuid);
    const ts = Date.now();
    const id = this.sql.exec("INSERT INTO messages (src, dst, body, ts) VALUES (?, ?, ?, ?) RETURNING id", uuid, to.uuid, body, ts).one().id;
    const msg = { id, src: me.number, dst: to.number, body, ts };
    this.send(ws, { t: "sms", msg, peer: this.pub(to), local: m.local });
    if (to.uuid !== uuid) this.sendTo(to.uuid, { t: "sms", msg, peer: this.pub(me) });
  }

  on_contact_set(ws, uuid, m) {
    const number = normNumber(m.number);
    const name = String(m.name || "").trim().slice(0, 32);
    if (!number || !name) return;
    this.sql.exec("INSERT INTO contacts (owner, number, name) VALUES (?, ?, ?) ON CONFLICT(owner, number) DO UPDATE SET name = excluded.name",
      uuid, number, name);
    this.sendContacts(ws, uuid);
  }

  on_contact_del(ws, uuid, m) {
    this.sql.exec("DELETE FROM contacts WHERE owner = ? AND number = ?", uuid, normNumber(m.number));
    this.sendContacts(ws, uuid);
  }

  sendContacts(ws, uuid) {
    const contacts = this.sql.exec("SELECT number, name FROM contacts WHERE owner = ? ORDER BY name COLLATE NOCASE", uuid).toArray();
    const people = contacts.map(c => this.pub(this.byNumber(c.number))).filter(Boolean);
    this.send(ws, { t: "contacts", contacts, people });
  }

  on_lookup(ws, uuid, m) {
    let u = null;
    if (m.number) u = this.byNumber(m.number);
    else if (m.name) u = this.sql.exec("SELECT * FROM users WHERE name = ? COLLATE NOCASE", String(m.name)).toArray()[0];
    this.send(ws, { t: "lookup", query: m.number || m.name, person: this.pub(u) });
  }

  // Recherche de joueurs par pseudo (début du nom) ou numéro, pour l'ajout rapide de contacts.
  on_search(ws, uuid, m) {
    const q = String(m.q || "").trim().slice(0, 16);
    let rows = [];
    if (/^[0-9 ]{2,}$/.test(q)) {
      rows = this.sql.exec("SELECT * FROM users WHERE number LIKE ? AND uuid != ? LIMIT 8", normNumber(q) + "%", uuid).toArray();
    } else if (/^[A-Za-z0-9_]{2,16}$/.test(q)) {
      rows = this.sql.exec("SELECT * FROM users WHERE name LIKE ? ESCAPE '\\' AND uuid != ? ORDER BY length(name) LIMIT 8",
        q.replace(/_/g, "\\_") + "%", uuid).toArray();
    }
    rows.sort((a, b) => (this.online.has(b.uuid) ? 1 : 0) - (this.online.has(a.uuid) ? 1 : 0));
    this.send(ws, { t: "search", q, people: rows.map(u => this.pub(u)) });
  }

  // Joueurs connectés au même serveur Minecraft (avec le mod), pour les ajouter d'un geste.
  on_nearby(ws, uuid) {
    const att = ws.deserializeAttachment() || {};
    const people = [];
    if (att.server) {
      for (const [u, w] of this.online) {
        if (u === uuid) continue;
        const a = w.deserializeAttachment() || {};
        if (a.server === att.server) { const p = this.pub(this.user(u)); if (p) people.push(p); }
      }
    }
    this.send(ws, { t: "nearby", people: people.slice(0, 50) });
  }

  // « AirDrop » : envoie sa fiche à un joueur, qui peut l'ajouter en un geste.
  on_share(ws, uuid, m) {
    const to = this.byNumber(m.to);
    if (!to || to.uuid === uuid || !this.online.has(to.uuid)) return this.send(ws, { t: "error", msg: "Ce joueur n'est pas connecté" });
    const now = Date.now(), att = ws.deserializeAttachment() || {};
    if (att.lastShare && now - att.lastShare < 1500) return;
    att.lastShare = now;
    ws.serializeAttachment(att);
    this.sendTo(to.uuid, { t: "share", peer: this.pub(this.user(uuid)) });
    this.send(ws, { t: "shared", peer: this.pub(to) });
  }

  // ---- Réseau social ------------------------------------------------------------------------

  on_post(ws, uuid, m) {
    const text = String(m.text || "").slice(0, MAX_POST).trim();
    let image = typeof m.image === "string" && m.image.length <= MAX_IMAGE ? m.image : null;
    if (!text && !image) return;
    const ts = Date.now();
    const id = this.sql.exec("INSERT INTO posts (author, text, image, ts) VALUES (?, ?, ?, ?) RETURNING id", uuid, text, image, ts).one().id;
    // On garde les 1000 dernières publications.
    this.sql.exec("DELETE FROM posts WHERE id <= ?", id - 1000);
    const u = this.user(uuid);
    const post = { id, text, ts, hasImage: !!image, name: u.name, number: u.number, likes: 0, liked: false };
    for (const [other, sock] of this.online) this.send(sock, { t: "post", post, mine: other === uuid });
  }

  on_feed(ws, uuid, m) { this.send(ws, { t: "feed", posts: this.feed(uuid, m.before), before: m.before || null }); }

  on_post_image(ws, uuid, m) {
    const r = this.sql.exec("SELECT image FROM posts WHERE id = ?", Number(m.id)).toArray()[0];
    this.send(ws, { t: "post_image", id: Number(m.id), image: r ? r.image : null });
  }

  on_like(ws, uuid, m) {
    const id = Number(m.id);
    const liked = this.sql.exec("SELECT 1 FROM likes WHERE post = ? AND uuid = ?", id, uuid).toArray().length > 0;
    if (liked) this.sql.exec("DELETE FROM likes WHERE post = ? AND uuid = ?", id, uuid);
    else this.sql.exec("INSERT OR IGNORE INTO likes (post, uuid) VALUES (?, ?)", id, uuid);
    const likes = this.sql.exec("SELECT COUNT(*) AS n FROM likes WHERE post = ?", id).one().n;
    for (const [other, sock] of this.online) {
      this.send(sock, { t: "like", id, likes, ...(other === uuid ? { liked: !liked } : {}) });
    }
  }

  on_post_del(ws, uuid, m) {
    const id = Number(m.id);
    this.sql.exec("DELETE FROM posts WHERE id = ? AND author = ?", id, uuid);
    this.sql.exec("DELETE FROM likes WHERE post = ?", id);
    for (const sock of this.online.values()) this.send(sock, { t: "post_del", id });
  }

  // ---- Banque -------------------------------------------------------------------------------

  on_pay(ws, uuid, m) {
    const amount = Math.floor(Number(m.amount));
    const memo = String(m.memo || "Virement").slice(0, 60);
    const to = this.byNumber(m.to);
    if (!to) return this.send(ws, { t: "error", msg: "Ce numéro n'existe pas", ref: "pay" });
    if (to.uuid === uuid) return this.send(ws, { t: "error", msg: "Impossible de se payer soi-même", ref: "pay" });
    if (!(amount > 0 && amount <= 1_000_000)) return this.send(ws, { t: "error", msg: "Montant invalide", ref: "pay" });
    const ok = this.ctx.storage.transactionSync(() => {
      const me = this.user(uuid);
      if (me.balance < amount) return false;
      this.sql.exec("UPDATE users SET balance = balance - ? WHERE uuid = ?", amount, uuid);
      this.sql.exec("UPDATE users SET balance = balance + ? WHERE uuid = ?", amount, to.uuid);
      this.sql.exec("INSERT INTO txs (src, dst, amount, memo, ts) VALUES (?, ?, ?, ?, ?)", uuid, to.uuid, amount, memo, Date.now());
      return true;
    });
    if (!ok) return this.send(ws, { t: "error", msg: "Solde insuffisant", ref: "pay" });
    this.send(ws, { t: "bank", me: this.me(uuid), txs: this.txs(uuid), sent: { amount, to: this.pub(to) } });
    const from = this.user(uuid);
    this.sendTo(to.uuid, { t: "bank", me: this.me(to.uuid), txs: this.txs(to.uuid), received: { amount, memo, from: this.pub(from) } });
  }

  on_daily(ws, uuid) {
    const u = this.user(uuid);
    const now = Date.now();
    if (now - u.daily < 20 * 3600 * 1000) return this.send(ws, { t: "error", msg: "Bonus déjà récupéré aujourd'hui", ref: "daily" });
    this.sql.exec("UPDATE users SET balance = balance + ?, daily = ? WHERE uuid = ?", DAILY_BONUS, now, uuid);
    this.sql.exec("INSERT INTO txs (src, dst, amount, memo, ts) VALUES (NULL, ?, ?, ?, ?)", uuid, DAILY_BONUS, "Bonus quotidien", now);
    this.send(ws, { t: "bank", me: this.me(uuid), txs: this.txs(uuid) });
  }

  on_bank(ws, uuid) { this.send(ws, { t: "bank", me: this.me(uuid), txs: this.txs(uuid) }); }

  // ---- Appels (voix + vidéo) ------------------------------------------------------------------

  callOf(uuid) {
    return this.sql.exec("SELECT * FROM calls WHERE caller = ? OR callee = ?", uuid, uuid).toArray()[0];
  }

  on_call(ws, uuid, m) {
    const to = this.byNumber(m.to);
    const video = m.video ? 1 : 0;
    if (!to) return this.send(ws, { t: "call_end", reason: "Numéro inconnu" });
    if (to.uuid === uuid) return this.send(ws, { t: "call_end", reason: "Tu ne peux pas t'appeler toi-même" });
    const old = this.callOf(uuid);
    if (old) this.endCall(old, "Raccroché");
    if (!this.online.has(to.uuid)) return this.send(ws, { t: "call_end", reason: to.name + " n'est pas connecté" });
    if (this.callOf(to.uuid)) return this.send(ws, { t: "call_end", reason: to.name + " est déjà en ligne" });
    const id = randomHex(8);
    this.sql.exec("INSERT INTO calls (id, caller, callee, video, state, ts) VALUES (?, ?, ?, ?, 'ringing', ?)", id, uuid, to.uuid, video, Date.now());
    const me = this.user(uuid);
    this.send(ws, { t: "calling", id, peer: this.pub(to), video: !!video });
    this.sendTo(to.uuid, { t: "ring", id, peer: this.pub(me), video: !!video });
  }

  on_answer(ws, uuid, m) {
    const c = this.callOf(uuid);
    if (!c || c.id !== m.id || c.callee !== uuid) return;
    this.sql.exec("UPDATE calls SET state = 'active', ts = ? WHERE id = ?", Date.now(), c.id);
    // Clé de l'appel : chiffre la liaison directe (pair-à-pair) si les deux clients arrivent à l'établir.
    const key = randomHex(16);
    this.sendTo(c.caller, { t: "call_active", id: c.id, key });
    this.sendTo(c.callee, { t: "call_active", id: c.id, key });
  }

  // Adresses pour l'appel direct (pair-à-pair), transmises telles quelles à l'autre participant.
  on_p2p(ws, uuid, m) {
    const c = this.callOf(uuid);
    if (!c || c.state !== "active" || !Array.isArray(m.cands)) return;
    const cands = m.cands.filter(x => typeof x === "string" && /^[0-9a-fA-F.:\[\]]{3,60}:[0-9]{1,5}$/.test(x)).slice(0, 8);
    const peer = c.caller === uuid ? c.callee : c.caller;
    this.sendTo(peer, { t: "p2p", id: c.id, cands });
  }

  on_hangup(ws, uuid) {
    const c = this.callOf(uuid);
    if (c) this.endCall(c, c.state === "ringing" && c.callee === uuid ? "Appel refusé" : "Appel terminé");
  }

  on_call_video(ws, uuid, m) {
    const c = this.callOf(uuid);
    if (!c) return;
    const peer = c.caller === uuid ? c.callee : c.caller;
    this.sendTo(peer, { t: "call_video", id: c.id, on: !!m.on });
  }

  endCall(c, reason) {
    this.sql.exec("DELETE FROM calls WHERE id = ?", c.id);
    this.sendTo(c.caller, { t: "call_end", id: c.id, reason });
    this.sendTo(c.callee, { t: "call_end", id: c.id, reason });
  }

  // Trames binaires : [type (1 = audio, 2 = vidéo)] + données. Relayées telles quelles à l'autre participant.
  relayFrame(ws, att, data) {
    if (!att.uuid) return;
    const bytes = new Uint8Array(data);
    if (bytes.length < 2 || bytes.length > 64_000) return;
    if (bytes[0] !== FRAME_AUDIO && bytes[0] !== FRAME_VIDEO) return;
    const c = this.callOf(att.uuid);
    if (!c || c.state !== "active") return;
    const peer = this.online.get(c.caller === att.uuid ? c.callee : c.caller);
    if (peer) { try { peer.send(data); } catch (_) {} }
  }

  on_ping(ws) { this.send(ws, { t: "pong" }); }
}

function randomHex(bytes) {
  const a = new Uint8Array(bytes);
  crypto.getRandomValues(a);
  return [...a].map(b => b.toString(16).padStart(2, "0")).join("");
}

function normNumber(n) {
  return String(n || "").replace(/[^0-9]/g, "").slice(0, 10);
}
