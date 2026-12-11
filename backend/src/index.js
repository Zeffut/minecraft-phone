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
// Messages enrichis (0.13) : photos, réactions, lu, en train d'écrire, groupes.
const FEATURES = ["media", "react", "read", "typing", "group"];
const MAX_MEDIA = 400_000; // base64 (~300 Ko de JPEG)
const MEDIA_DAYS = 30, MEDIA_KEEP = 1500;
const MEDIA_FALLBACK = "[Photo]"; // texte vu par les anciennes versions du mod
const REACTIONS = ["heart", "like", "dislike", "haha", "emph", "question"];
const MAX_GROUP = 10;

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
      DROP TABLE IF EXISTS calls;
      CREATE TABLE IF NOT EXISTS rooms (id TEXT PRIMARY KEY, video INTEGER NOT NULL, key TEXT NOT NULL, ts INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS members (room TEXT NOT NULL, uuid TEXT NOT NULL, state TEXT NOT NULL, slot INTEGER NOT NULL,
        inviter TEXT, ts INTEGER NOT NULL, PRIMARY KEY (room, uuid));
      CREATE INDEX IF NOT EXISTS members_uuid ON members(uuid);
      CREATE TABLE IF NOT EXISTS voicemails (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, src TEXT NOT NULL,
        ts INTEGER NOT NULL, secs INTEGER NOT NULL, data TEXT NOT NULL);
      CREATE INDEX IF NOT EXISTS voicemails_owner ON voicemails(owner);
      -- Ajouts 0.13 (Messages façon iMessage). Tables séparées : le format des tables existantes ne change pas.
      CREATE TABLE IF NOT EXISTS media (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, ts INTEGER NOT NULL,
        kind TEXT NOT NULL, w INTEGER NOT NULL, h INTEGER NOT NULL, data TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS msg_extra (id INTEGER PRIMARY KEY, media INTEGER, grp TEXT, gid INTEGER);
      CREATE TABLE IF NOT EXISTS reactions (msg INTEGER NOT NULL, uuid TEXT NOT NULL, emoji TEXT NOT NULL, ts INTEGER NOT NULL,
        PRIMARY KEY (msg, uuid));
      CREATE TABLE IF NOT EXISTS msg_reads (reader TEXT NOT NULL, peer TEXT NOT NULL, upto INTEGER NOT NULL, ts INTEGER NOT NULL,
        PRIMARY KEY (reader, peer));
      CREATE TABLE IF NOT EXISTS chat_groups (id TEXT PRIMARY KEY, name TEXT NOT NULL, owner TEXT NOT NULL, ts INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS chat_members (grp TEXT NOT NULL, uuid TEXT NOT NULL, PRIMARY KEY (grp, uuid));
      CREATE INDEX IF NOT EXISTS chat_members_uuid ON chat_members(uuid);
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
      // Quitte les appels en cours.
      for (const r of this.roomsOf(a.uuid)) this.leave(r.room, a.uuid, "Déconnecté", r.state === "ringing" ? "offline" : null);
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
    this.send(ws, { t: "auth_ok", me: this.me(uuid), verified, features: FEATURES });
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
      `SELECT m.id, m.body, m.ts, s.number AS src, d.number AS dst, x.media, x.grp, x.gid FROM messages m
       JOIN users s ON s.uuid = m.src JOIN users d ON d.uuid = m.dst LEFT JOIN msg_extra x ON x.id = m.id
       WHERE m.src = ? OR m.dst = ? ORDER BY m.id DESC LIMIT 400`, uuid, uuid).toArray().reverse().map(cleanMsg);
    const contacts = this.sql.exec("SELECT number, name FROM contacts WHERE owner = ? ORDER BY name COLLATE NOCASE", uuid).toArray();
    const groups = this.groupsOf(uuid);
    const numbers = new Set([...messages.flatMap(m => [m.src, m.dst]), ...contacts.map(c => c.number), ...groups.flatMap(g => g.members)]);
    const people = [...numbers].map(n => this.pub(this.byNumber(n))).filter(Boolean);
    // Champs ajoutés en 0.13 (reactions, reads, groups) : ignorés par les anciennes versions.
    this.send(ws, { t: "state", me: this.me(uuid), messages, contacts, people, posts: this.feed(uuid), txs: this.txs(uuid),
      reactions: this.reactionsFor(messages), reads: this.readsFor(uuid), groups });
    this.sendVoicemails(ws, uuid);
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
    // 0.13 : « media » (JPEG en base64) facultatif. Le texte stocké reste lisible par les anciennes versions.
    const media = this.saveMedia(ws, uuid, m);
    if (media === false) return;
    const body = media ? MEDIA_FALLBACK : String(m.body || "").slice(0, MAX_SMS).trim();
    const to = this.byNumber(m.to);
    if (!body) return;
    if (!to) return this.send(ws, { t: "error", msg: "Ce numéro n'existe pas", ref: "sms" });
    const me = this.user(uuid);
    const ts = Date.now();
    const id = this.sql.exec("INSERT INTO messages (src, dst, body, ts) VALUES (?, ?, ?, ?) RETURNING id", uuid, to.uuid, body, ts).one().id;
    const msg = { id, src: me.number, dst: to.number, body, ts };
    if (media) {
      this.sql.exec("INSERT INTO msg_extra (id, media) VALUES (?, ?)", id, media);
      msg.media = media;
    }
    this.send(ws, { t: "sms", msg, peer: this.pub(to), local: m.local });
    if (to.uuid !== uuid) this.sendTo(to.uuid, { t: "sms", msg, peer: this.pub(me) });
  }

  // ---- Messages enrichis (0.13) -------------------------------------------------------------
  // Nouveaux types seulement : les anciennes versions du mod ne les envoient jamais et ignorent ceux qu'elles reçoivent.

  /** Enregistre la photo jointe à un message. null = pas de photo, false = refusée (erreur envoyée). */
  saveMedia(ws, uuid, m) {
    if (m.media == null) return null;
    const data = typeof m.media === "string" ? m.media : "";
    if (data.length < 100 || data.length > MAX_MEDIA || !/^[A-Za-z0-9+/=]+$/.test(data)) {
      this.send(ws, { t: "error", msg: "Photo trop lourde", ref: "sms" });
      return false;
    }
    const w = Math.max(1, Math.min(4096, Math.floor(Number(m.mw) || 1))), h = Math.max(1, Math.min(4096, Math.floor(Number(m.mh) || 1)));
    const ts = Date.now();
    const id = this.sql.exec("INSERT INTO media (owner, ts, kind, w, h, data) VALUES (?, ?, 'jpg', ?, ?, ?) RETURNING id",
      uuid, ts, w, h, data).one().id;
    // Purge : 30 jours et 1500 photos au plus.
    this.sql.exec("DELETE FROM media WHERE ts < ? OR id <= ?", ts - MEDIA_DAYS * 86400_000, id - MEDIA_KEEP);
    return id;
  }

  on_media_get(ws, uuid, m) {
    const id = Number(m.id) || 0;
    // Seuls l'expéditeur et les destinataires d'un message qui contient la photo peuvent la lire.
    const ok = this.sql.exec(`SELECT 1 FROM msg_extra x JOIN messages mm ON mm.id = x.id
      WHERE x.media = ? AND (mm.src = ? OR mm.dst = ?) LIMIT 1`, id, uuid, uuid).toArray().length > 0;
    const r = ok ? this.sql.exec("SELECT id, w, h, data FROM media WHERE id = ?", id).toArray()[0] : null;
    this.send(ws, r ? { t: "media", id, w: r.w, h: r.h, data: r.data } : { t: "media", id, data: null });
  }

  groupsOf(uuid) {
    return this.sql.exec("SELECT g.* FROM chat_groups g JOIN chat_members c ON c.grp = g.id WHERE c.uuid = ?", uuid).toArray()
      .map(g => this.groupInfo(g));
  }

  groupInfo(g) {
    const members = this.sql.exec("SELECT u.number FROM chat_members c JOIN users u ON u.uuid = c.uuid WHERE c.grp = ?", g.id)
      .toArray().map(r => r.number);
    return { id: g.id, name: g.name, members };
  }

  memberUuids(grp) { return this.sql.exec("SELECT uuid FROM chat_members WHERE grp = ?", grp).toArray().map(r => r.uuid); }

  castGroup(grp, obj) { for (const u of this.memberUuids(grp)) this.sendTo(u, obj); }

  sendGroup(grp, extra) {
    const g = this.sql.exec("SELECT * FROM chat_groups WHERE id = ?", grp).toArray()[0];
    if (!g) return;
    const info = this.groupInfo(g);
    const people = info.members.map(n => this.pub(this.byNumber(n))).filter(Boolean);
    for (const u of this.memberUuids(grp)) this.sendTo(u, { t: "group", group: info, people, ...extra });
  }

  on_group_new(ws, uuid, m) {
    const nums = Array.isArray(m.members) ? m.members.slice(0, MAX_GROUP) : [];
    const users = [...new Map(nums.map(n => this.byNumber(n)).filter(u => u && u.uuid !== uuid).map(u => [u.uuid, u])).values()];
    if (users.length < 1) return this.send(ws, { t: "error", msg: "Ajoute au moins un destinataire", ref: "group" });
    const id = randomHex(8);
    const name = String(m.name || "").trim().slice(0, 32);
    this.sql.exec("INSERT INTO chat_groups (id, name, owner, ts) VALUES (?, ?, ?, ?)", id, name, uuid, Date.now());
    for (const u of [this.user(uuid), ...users]) this.sql.exec("INSERT OR IGNORE INTO chat_members (grp, uuid) VALUES (?, ?)", id, u.uuid);
    this.sendGroup(id, {});
    this.send(ws, { t: "group_made", id, ref: m.ref || null });
  }

  on_group_set(ws, uuid, m) {
    const grp = String(m.id || "");
    if (!this.memberUuids(grp).includes(uuid)) return;
    this.sql.exec("UPDATE chat_groups SET name = ? WHERE id = ?", String(m.name || "").trim().slice(0, 32), grp);
    this.sendGroup(grp, { by: this.user(uuid).number });
  }

  on_group_leave(ws, uuid, m) {
    const grp = String(m.id || "");
    if (!this.memberUuids(grp).includes(uuid)) return;
    this.sql.exec("DELETE FROM chat_members WHERE grp = ? AND uuid = ?", grp, uuid);
    this.send(ws, { t: "group_left", id: grp });
    if (this.memberUuids(grp).length === 0) this.sql.exec("DELETE FROM chat_groups WHERE id = ?", grp);
    else this.sendGroup(grp, {});
  }

  /** Message de groupe : une ligne par destinataire (les anciennes versions le voient comme un SMS de l'expéditeur). */
  on_gsms(ws, uuid, m) {
    const grp = String(m.grp || "");
    const members = this.memberUuids(grp);
    if (!members.includes(uuid)) return this.send(ws, { t: "error", msg: "Tu ne fais plus partie de ce groupe", ref: "sms" });
    const media = this.saveMedia(ws, uuid, m);
    if (media === false) return;
    const body = media ? MEDIA_FALLBACK : String(m.body || "").slice(0, MAX_SMS).trim();
    if (!body) return;
    const me = this.user(uuid);
    const ts = Date.now();
    let gid = 0, first = null;
    for (const u of members) {
      if (u === uuid) continue;
      const id = this.sql.exec("INSERT INTO messages (src, dst, body, ts) VALUES (?, ?, ?, ?) RETURNING id", uuid, u, body, ts).one().id;
      if (!gid) gid = id;
      this.sql.exec("INSERT INTO msg_extra (id, media, grp, gid) VALUES (?, ?, ?, ?)", id, media, grp, gid);
      const to = this.user(u);
      const msg = { id, src: me.number, dst: to.number, body, ts, grp, gid };
      if (media) msg.media = media;
      if (!first) first = msg;
      this.sendTo(u, { t: "sms", msg, peer: this.pub(me) });
    }
    if (first) this.send(ws, { t: "sms", msg: first, local: m.local });
  }

  /** Destinataires concernés par un message (2 personnes, ou tout le groupe). */
  partiesOf(id) {
    const row = this.sql.exec("SELECT m.src, m.dst, x.grp FROM messages m LEFT JOIN msg_extra x ON x.id = m.id WHERE m.id = ?", id).toArray()[0];
    if (!row) return null;
    return row.grp ? this.memberUuids(row.grp).concat(row.src) : [row.src, row.dst];
  }

  on_react(ws, uuid, m) {
    const id = Number(m.id) || 0;
    const parties = this.partiesOf(id);
    if (!parties || !parties.includes(uuid)) return;
    const emoji = REACTIONS.includes(m.emoji) ? m.emoji : "";
    if (emoji) this.sql.exec("INSERT INTO reactions (msg, uuid, emoji, ts) VALUES (?, ?, ?, ?) ON CONFLICT(msg, uuid) DO UPDATE SET emoji = excluded.emoji, ts = excluded.ts",
      id, uuid, emoji, Date.now());
    else this.sql.exec("DELETE FROM reactions WHERE msg = ? AND uuid = ?", id, uuid);
    const number = this.user(uuid).number;
    for (const u of new Set(parties)) this.sendTo(u, { t: "react", id, number, emoji });
  }

  reactionsFor(messages) {
    const ids = [...new Set(messages.map(m => m.gid || m.id))];
    const out = [];
    for (let i = 0; i < ids.length; i += 90) {
      const chunk = ids.slice(i, i + 90);
      out.push(...this.sql.exec(`SELECT r.msg AS id, u.number, r.emoji FROM reactions r JOIN users u ON u.uuid = r.uuid
        WHERE r.msg IN (${chunk.map(() => "?").join(",")})`, ...chunk).toArray());
    }
    return out;
  }

  /** Jusqu'où mes correspondants ont lu mes messages. */
  readsFor(uuid) {
    return this.sql.exec(`SELECT u.number AS by, r.upto AS upTo, r.ts FROM msg_reads r JOIN users u ON u.uuid = r.reader
      WHERE r.peer = ?`, uuid).toArray();
  }

  on_read(ws, uuid, m) {
    const peer = this.byNumber(m.peer);
    const upTo = Math.floor(Number(m.upTo) || 0);
    if (!peer || peer.uuid === uuid || upTo <= 0) return;
    const ts = Date.now();
    this.sql.exec(`INSERT INTO msg_reads (reader, peer, upto, ts) VALUES (?, ?, ?, ?)
      ON CONFLICT(reader, peer) DO UPDATE SET upto = MAX(upto, excluded.upto), ts = excluded.ts`, uuid, peer.uuid, upTo, ts);
    this.sendTo(peer.uuid, { t: "read", by: this.user(uuid).number, upTo, ts });
  }

  on_typing(ws, uuid, m) {
    const number = this.user(uuid).number, on = !!m.on;
    if (m.grp) {
      const grp = String(m.grp);
      const members = this.memberUuids(grp);
      if (!members.includes(uuid)) return;
      for (const u of members) if (u !== uuid) this.sendTo(u, { t: "typing", from: number, grp, on });
      return;
    }
    const to = this.byNumber(m.to);
    if (to && to.uuid !== uuid) this.sendTo(to.uuid, { t: "typing", from: number, on });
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

  // ---- Appels (voix + vidéo, à plusieurs) -----------------------------------------------------
  // Un appel = une « salle » (rooms) et ses participants (members) : ringing (ça sonne chez lui),
  // active (en ligne) ou held (mis en attente par ce participant). Chaque joueur a au plus un appel actif,
  // un appel en attente et peut recevoir un double appel. Au plus 6 participants.

  roomsOf(uuid) { return this.sql.exec("SELECT * FROM members WHERE uuid = ?", uuid).toArray(); }
  membersOf(room) { return this.sql.exec("SELECT * FROM members WHERE room = ? ORDER BY slot", room).toArray(); }
  room(id) { return this.sql.exec("SELECT * FROM rooms WHERE id = ?", id).toArray()[0]; }
  activeOf(uuid) { return this.roomsOf(uuid).find(r => r.state === "active"); }
  heldOf(uuid) { return this.roomsOf(uuid).find(r => r.state === "held"); }
  memberOf(room, uuid) { return this.sql.exec("SELECT * FROM members WHERE room = ? AND uuid = ?", room, uuid).toArray()[0]; }

  setState(room, uuid, state) { this.sql.exec("UPDATE members SET state = ?, ts = ? WHERE room = ? AND uuid = ?", state, Date.now(), room, uuid); }

  addMember(room, uuid, state, inviter) {
    const used = new Set(this.membersOf(room).map(m => m.slot));
    let slot = 0;
    while (used.has(slot)) slot++;
    this.sql.exec("INSERT OR REPLACE INTO members (room, uuid, state, slot, inviter, ts) VALUES (?, ?, ?, ?, ?, ?)",
      room, uuid, state, slot, inviter || null, Date.now());
  }

  /** Envoie l'état de l'appel à tous ses participants. */
  broadcastRoom(id) {
    const r = this.room(id);
    if (!r) return;
    const ms = this.membersOf(id);
    const members = ms.map(m => ({ ...this.pub(this.user(m.uuid)), state: m.state, slot: m.slot }));
    for (const m of ms) this.sendTo(m.uuid, { t: "call_state", id, video: !!r.video, key: r.key, me: m.state, slot: m.slot, members });
  }

  /** Un participant quitte l'appel (raccroche, refuse, se déconnecte). why : decline / dnd / timeout / offline / busy. */
  leave(id, uuid, reason, why) {
    const me = this.memberOf(id, uuid);
    if (!me) return;
    this.sql.exec("DELETE FROM members WHERE room = ? AND uuid = ?", id, uuid);
    this.sendTo(uuid, { t: "call_end", id, reason });
    const user = this.user(uuid);
    // Il ne répondait pas : on prévient celui qui l'appelait (qui peut laisser un message vocal).
    if (me.state === "ringing" && me.inviter && user) {
      const text = why === "dnd" ? user.name + " ne souhaite pas être dérangé"
        : why === "busy" ? user.name + " est déjà en ligne"
        : why === "offline" ? user.name + " n'est pas connecté"
        : why === "timeout" ? user.name + " ne répond pas" : user.name + " a refusé l'appel";
      this.sendTo(me.inviter, { t: "call_missed", id, peer: this.pub(user), reason: text });
    }
    this.settle(id, me.state === "ringing" && user ? user.name : null);
  }

  /** Termine l'appel s'il ne reste personne à qui parler, sinon diffuse le nouvel état. */
  settle(id, missedName) {
    const ms = this.membersOf(id);
    const connected = ms.filter(m => m.state !== "ringing"), ringing = ms.filter(m => m.state === "ringing");
    if (connected.length === 0 || (connected.length === 1 && ringing.length === 0)) {
      for (const m of ms) {
        this.sql.exec("DELETE FROM members WHERE room = ? AND uuid = ?", id, m.uuid);
        const solo = connected.length === 1 && missedName != null;
        this.sendTo(m.uuid, { t: "call_end", id, reason: m.state === "ringing" ? "Appel manqué" : solo ? "Pas de réponse" : "Appel terminé" });
        // Seul l'appelant reste : il pourra laisser un message vocal.
        if (m.state !== "ringing") this.resumeHeld(m.uuid);
      }
      this.sql.exec("DELETE FROM rooms WHERE id = ?", id);
      return;
    }
    this.broadcastRoom(id);
  }

  /** Après la fin de l'appel actif, l'appel en attente reprend tout seul. */
  resumeHeld(uuid) {
    if (this.activeOf(uuid)) return;
    const h = this.heldOf(uuid);
    if (h) { this.setState(h.room, uuid, "active"); this.broadcastRoom(h.room); }
  }

  /** Peut-on faire sonner ce joueur ? Renvoie la raison sinon. */
  ringable(to) {
    if (!this.online.has(to.uuid)) return "offline";
    const rs = this.roomsOf(to.uuid);
    if (rs.some(r => r.state === "ringing") || rs.length >= 2) return "busy";
    return null;
  }

  missedText(to, why) {
    return why === "offline" ? to.name + " n'est pas connecté" : to.name + " est déjà en ligne";
  }

  on_call(ws, uuid, m) {
    const to = this.byNumber(m.to);
    if (!to) return this.send(ws, { t: "call_end", reason: "Numéro inconnu" });
    if (to.uuid === uuid) return this.send(ws, { t: "call_end", reason: "Tu ne peux pas t'appeler toi-même" });
    const why = this.ringable(to);
    if (why) return this.send(ws, { t: "call_end", reason: this.missedText(to, why), vm: to.number });
    // Un nouvel appel met l'appel en cours en attente (on libère l'éventuel appel déjà en attente).
    const held = this.heldOf(uuid);
    if (held) this.leave(held.room, uuid, "Appel terminé");
    const act = this.activeOf(uuid);
    if (act) { this.setState(act.room, uuid, "held"); this.broadcastRoom(act.room); }
    const id = randomHex(8);
    this.sql.exec("INSERT INTO rooms (id, video, key, ts) VALUES (?, ?, ?, ?)", id, m.video ? 1 : 0, randomHex(16), Date.now());
    this.addMember(id, uuid, "active", null);
    this.addMember(id, to.uuid, "ringing", uuid);
    this.broadcastRoom(id);
  }

  /** Ajoute un joueur à l'appel en cours (appel groupé). */
  on_add(ws, uuid, m) {
    const act = this.activeOf(uuid);
    const to = this.byNumber(m.to);
    if (!act || !to || to.uuid === uuid) return;
    if (this.memberOf(act.room, to.uuid)) return;
    if (this.membersOf(act.room).length >= 6) return this.send(ws, { t: "error", msg: "6 participants au maximum" });
    const why = this.ringable(to);
    if (why) return this.send(ws, { t: "error", msg: this.missedText(to, why) });
    this.addMember(act.room, to.uuid, "ringing", uuid);
    this.broadcastRoom(act.room);
  }

  on_answer(ws, uuid, m) {
    const me = this.memberOf(m.id, uuid);
    if (!me || me.state !== "ringing") return;
    const act = this.activeOf(uuid);
    if (act) {
      if (m.mode === "end") this.leave(act.room, uuid, "Appel terminé");
      else {
        const held = this.heldOf(uuid);
        if (held) this.leave(held.room, uuid, "Appel terminé");
        this.setState(act.room, uuid, "held");
        this.broadcastRoom(act.room);
      }
    }
    this.setState(m.id, uuid, "active");
    this.broadcastRoom(m.id);
  }

  on_hangup(ws, uuid, m) {
    const rs = this.roomsOf(uuid);
    const r = m.id ? rs.find(x => x.room === m.id) : (rs.find(x => x.state === "active") || rs.find(x => x.state === "ringing"));
    if (!r) return;
    const why = r.state === "ringing" ? (["dnd", "timeout", "busy"].includes(m.why) ? m.why : "decline") : null;
    this.leave(r.room, uuid, r.state === "ringing" ? "Appel refusé" : "Appel terminé", why);
    if (r.state === "active") this.resumeHeld(uuid);
  }

  /** Échange l'appel actif et l'appel en attente. */
  on_swap(ws, uuid) {
    const act = this.activeOf(uuid), held = this.heldOf(uuid);
    if (act) { this.setState(act.room, uuid, "held"); this.broadcastRoom(act.room); }
    if (held) { this.setState(held.room, uuid, "active"); this.broadcastRoom(held.room); }
  }

  /** Fusionne l'appel en attente dans l'appel actif. */
  on_merge(ws, uuid) {
    const act = this.activeOf(uuid), held = this.heldOf(uuid);
    if (!act || !held) return;
    const others = this.membersOf(held.room).filter(x => x.uuid !== uuid);
    if (this.membersOf(act.room).length + others.length > 6) return this.send(ws, { t: "error", msg: "6 participants au maximum" });
    this.sql.exec("DELETE FROM members WHERE room = ?", held.room);
    this.sql.exec("DELETE FROM rooms WHERE id = ?", held.room);
    for (const o of others) {
      if (this.memberOf(act.room, o.uuid)) continue;
      this.addMember(act.room, o.uuid, o.state, o.inviter);
      this.sendTo(o.uuid, { t: "call_moved", from: held.room, to: act.room });
    }
    this.sendTo(uuid, { t: "call_moved", from: held.room, to: act.room });
    this.broadcastRoom(act.room);
  }

  on_call_video(ws, uuid, m) {
    const act = this.activeOf(uuid);
    if (!act) return;
    for (const o of this.membersOf(act.room)) {
      if (o.uuid !== uuid) this.sendTo(o.uuid, { t: "call_video", id: act.room, slot: act.slot, on: !!m.on });
    }
  }

  // Adresses pour l'appel direct (pair-à-pair, seulement à deux), transmises telles quelles à l'autre.
  on_p2p(ws, uuid, m) {
    const act = this.activeOf(uuid);
    if (!act || !Array.isArray(m.cands)) return;
    const others = this.membersOf(act.room).filter(o => o.uuid !== uuid);
    if (others.length !== 1 || others[0].state !== "active") return;
    const cands = m.cands.filter(x => typeof x === "string" && /^[0-9a-fA-F.:\[\]]{3,60}:[0-9]{1,5}$/.test(x)).slice(0, 8);
    this.sendTo(others[0].uuid, { t: "p2p", id: act.room, cands });
  }

  // Trames binaires : [type (1 = audio, 2 = vidéo)] + données. À deux, relayées telles quelles ;
  // à plusieurs, marquées de l'emplacement de l'émetteur : [type + 2][emplacement] + données.
  relayFrame(ws, att, data) {
    if (!att.uuid) return;
    const bytes = new Uint8Array(data);
    if (bytes.length < 2 || bytes.length > 64_000) return;
    if (bytes[0] !== FRAME_AUDIO && bytes[0] !== FRAME_VIDEO) return;
    const act = this.activeOf(att.uuid);
    if (!act) return;
    const targets = this.membersOf(act.room).filter(o => o.uuid !== att.uuid && o.state === "active");
    if (targets.length === 0) return;
    let out = data;
    if (targets.length > 1) {
      const t = new Uint8Array(bytes.length + 1);
      t[0] = bytes[0] + 2;
      t[1] = act.slot;
      t.set(bytes.subarray(1), 2);
      out = t;
    }
    for (const o of targets) {
      const peer = this.online.get(o.uuid);
      if (peer) { try { peer.send(out); } catch (_) {} }
    }
  }

  // ---- Messagerie vocale --------------------------------------------------------------------

  sendVoicemails(ws, uuid) {
    this.sql.exec("DELETE FROM voicemails WHERE ts < ?", Date.now() - 14 * 86400_000);
    const list = this.sql.exec("SELECT id, src, ts, secs FROM voicemails WHERE owner = ? ORDER BY id DESC", uuid).toArray()
      .map(v => ({ id: v.id, ts: v.ts, secs: v.secs, peer: this.pub(this.user(v.src)) })).filter(v => v.peer);
    this.send(ws, { t: "voicemails", list });
  }

  on_voicemail(ws, uuid, m) {
    const to = this.byNumber(m.to);
    const data = typeof m.data === "string" ? m.data : "";
    const secs = Math.max(1, Math.min(30, Math.round(Number(m.secs) || 0)));
    if (!to || to.uuid === uuid || data.length < 100 || data.length > 700_000 || !/^[A-Za-z0-9+/=]+$/.test(data)) return;
    const ts = Date.now();
    const id = this.sql.exec("INSERT INTO voicemails (owner, src, ts, secs, data) VALUES (?, ?, ?, ?, ?) RETURNING id",
      to.uuid, uuid, ts, secs, data).one().id;
    // 20 messages au plus par personne : les plus anciens partent.
    this.sql.exec("DELETE FROM voicemails WHERE owner = ? AND id NOT IN (SELECT id FROM voicemails WHERE owner = ? ORDER BY id DESC LIMIT 20)",
      to.uuid, to.uuid);
    this.sendTo(to.uuid, { t: "voicemail", vm: { id, ts, secs, peer: this.pub(this.user(uuid)) } });
    this.send(ws, { t: "vm_sent", peer: this.pub(to) });
  }

  on_vm_get(ws, uuid, m) {
    const v = this.sql.exec("SELECT id, data FROM voicemails WHERE id = ? AND owner = ?", Number(m.id) || 0, uuid).toArray()[0];
    if (v) this.send(ws, { t: "vm_data", id: v.id, data: v.data });
  }

  on_vm_del(ws, uuid, m) {
    this.sql.exec("DELETE FROM voicemails WHERE id = ? AND owner = ?", Number(m.id) || 0, uuid);
    this.sendVoicemails(ws, uuid);
  }

  on_ping(ws) { this.send(ws, { t: "pong" }); }
}

/** Retire les champs 0.13 vides d'un message (format identique à l'ancien pour un SMS simple). */
function cleanMsg(m) {
  const o = { id: m.id, body: m.body, ts: m.ts, src: m.src, dst: m.dst };
  if (m.media) o.media = m.media;
  if (m.grp) { o.grp = m.grp; o.gid = m.gid; }
  return o;
}

function randomHex(bytes) {
  const a = new Uint8Array(bytes);
  crypto.getRandomValues(a);
  return [...a].map(b => b.toString(16).padStart(2, "0")).join("");
}

function normNumber(n) {
  return String(n || "").replace(/[^0-9]/g, "").slice(0, 10);
}
