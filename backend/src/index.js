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
const GRACE_MS = 20_000; // délai de reconnexion pendant un appel
const MAX_AMOUNT = 1_000_000;
const DAILY_BONUS = 100;
const MAX_SMS = 1000;
const MAX_POST = 500;
const MAX_IMAGE = 200_000; // base64
const FRAME_AUDIO = 1, FRAME_VIDEO = 2, FRAME_PARTY = 7;
// Quota de trames relayées par joueur : ~25 voix + ~15 vidéo par seconde en temps normal, 60/s de marge.
const FRAMES_PER_S = 60, FRAME_BURST = 120, BYTES_PER_S = 500_000, BYTES_BURST = 1_000_000;
// Messages enrichis (0.13) : photos, réactions, lu, en train d'écrire, groupes.
const FEATURES = ["media", "react", "read", "typing", "group", "p2p", "box", "groupx"];
// Messagerie pair-à-pair (0.14) : le relais ne fait que la signalisation (dsig), un tunnel de secours sans stockage (tun)
// et garde une copie CHIFFRÉE DE BOUT EN BOUT des textes (boîte « box ») pendant 7 jours au plus, effacée dès l'accusé.
// Il ne peut pas lire ces copies : la clé est dérivée entre amis (X25519) à partir des clés publiques annoncées ici.
const BOX_TTL = 7 * 86400_000;
const MAX_BOX = 12_000;      // base64 d'une copie chiffrée (texte seul : jamais de photo)
const MAX_TUN = 24_000;      // base64 d'une trame du tunnel de secours (relayée, jamais stockée)
const MAX_SIG = 2_000;       // signalisation (adresses, identifiant de session)
const PK_RE = /^[A-Za-z0-9+/]{43}=$/; // clé publique X25519 (32 octets en base64)
const MID_RE = /^[A-Za-z0-9_-]{4,40}$/;
const MAX_MEDIA = 400_000; // base64 (~300 Ko de JPEG)
const MEDIA_DAYS = 30, MEDIA_KEEP = 1500;
const MEDIA_FALLBACK = "[Photo]"; // texte vu par les anciennes versions du mod
const REACTIONS = ["heart", "like", "dislike", "haha", "emph", "question"];
const MAX_GROUP = 10;

// Règle de sécurité (Zeffut) : on ne communique JAMAIS avec quelqu'un qui n'est pas un ami réciproque
// (SMS, photos, réactions, « écrit… », lus, appels, FaceTime, messages vocaux, virements, groupes, écoute en groupe, P2P).
// C'est imposé ici, pour toutes les versions du mod. Les réglages ne font qu'ajouter des restrictions entre amis :
// friends (mes amis) ou nobody (personne). Pour les demandes d'ami : all / fof (amis d'amis) / nobody.
const PRIVACY_DEFAULTS = Object.freeze({ sms: "friends", calls: "friends", video: "friends", adds: "all", money: "friends", online: "friends",
  number: "all", phone: "all", reads: true, findName: true, findNumber: true, nearby: true });
const AMONG_FRIENDS = ["friends", "nobody"];
const PRIVACY_CHOICES = { sms: AMONG_FRIENDS, calls: AMONG_FRIENDS, video: AMONG_FRIENDS, adds: ["all", "fof", "nobody"],
  money: AMONG_FRIENDS, online: AMONG_FRIENDS, number: ["all", "friends"], phone: ["all", "friends", "nobody"],
  reads: "bool", findName: "bool", findNumber: "bool", nearby: "bool" };
/** Réglages qui ne peuvent JAMAIS s'ouvrir au-delà des amis (les anciennes valeurs all / fof valent « mes amis »). */
const FRIENDS_ONLY = new Set(["sms", "calls", "video", "money", "online"]);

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
      -- Blocstagram (réseau social) supprimé en 0.14 : plus aucun stockage, les anciens clients reçoivent des listes vides.
      DROP TABLE IF EXISTS posts;
      DROP TABLE IF EXISTS likes;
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
      -- Liens entre joueurs (ligne orientée a -> b) : friend (dans les deux sens), req (a demande b en ami),
      -- declined (b a refusé la demande de a, ts = date du refus), block (a bloque b).
      CREATE TABLE IF NOT EXISTS links (a TEXT NOT NULL, b TEXT NOT NULL, kind TEXT NOT NULL, note TEXT, ts INTEGER NOT NULL, PRIMARY KEY (a, b));
      CREATE INDEX IF NOT EXISTS links_b ON links(b);
      CREATE TABLE IF NOT EXISTS privacy (uuid TEXT PRIMARY KEY, data TEXT NOT NULL);
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
      -- Ajouts 0.13 (Messages façon iPhone). Tables séparées : le format des tables existantes ne change pas.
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
      CREATE TABLE IF NOT EXISTS grace (uuid TEXT PRIMARY KEY, until INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS parties (id TEXT PRIMARY KEY, host TEXT NOT NULL, state TEXT, cover TEXT, ts INTEGER NOT NULL);
      CREATE TABLE IF NOT EXISTS party_members (party TEXT NOT NULL, uuid TEXT NOT NULL, state TEXT NOT NULL, inviter TEXT,
        ts INTEGER NOT NULL, PRIMARY KEY (party, uuid));
      CREATE INDEX IF NOT EXISTS party_members_uuid ON party_members(uuid);
      -- 0.14 : clé publique X25519 des clients qui parlent la messagerie pair-à-pair (absente = ancien client).
      CREATE TABLE IF NOT EXISTS keys (uuid TEXT PRIMARY KEY, pk TEXT NOT NULL, ts INTEGER NOT NULL);
      -- Copies chiffrées de bout en bout (illisibles par le relais). data NULL = remise faite, l'expéditeur n'est pas encore prévenu.
      CREATE TABLE IF NOT EXISTS boxes (id INTEGER PRIMARY KEY AUTOINCREMENT, src TEXT NOT NULL, dst TEXT NOT NULL, mid TEXT NOT NULL,
        data TEXT, ts INTEGER NOT NULL);
      CREATE UNIQUE INDEX IF NOT EXISTS boxes_key ON boxes(src, dst, mid);
      CREATE INDEX IF NOT EXISTS boxes_dst ON boxes(dst, id);
      CREATE INDEX IF NOT EXISTS boxes_ts ON boxes(ts);
    `);
    this.migrateFriends();
    this.migrateLedger();
    // Battement de cœur des clients : « ping » → « pong » sans réveiller l'objet (gratuit).
    try { ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong")); } catch (_) {}
    this.dropNotes();
    // Sockets authentifiés par uuid (reconstruit après hibernation).
    this.online = new Map();
    this.rates = new Map();
    // Qui attend le retour de qui (messagerie pair-à-pair) : en mémoire seulement, sinon les clients réessaient d'eux-mêmes.
    this.waiters = new Map();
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

  /**
   * Fiche publique d'un joueur vue par `viewer` (facultatif) : le statut en ligne suit ses réglages ;
   * avec `discover` (recherche, joueurs autour, demandes), son numéro est masqué s'il le réserve à ses amis.
   */
  pub(u, viewer, discover) {
    if (!u) return null;
    let online = this.online.has(u.uuid);
    let number = u.number;
    if (viewer && viewer !== u.uuid) {
      const p = this.priv(u.uuid);
      if (online && !this.allowed(u.uuid, viewer, p.online)) online = false;
      if (discover && !this.allowed(u.uuid, viewer, p.number)) number = "";
    }
    return { uuid: u.uuid, name: u.name, number, online };
  }

  // ---- Amis, blocage et confidentialité --------------------------------------------------------

  link(a, b) { const r = this.sql.exec("SELECT kind, note, ts FROM links WHERE a = ? AND b = ?", a, b).toArray()[0]; return r || null; }
  kind(a, b) { const r = this.link(a, b); return r ? r.kind : null; }
  isFriend(a, b) { return this.kind(a, b) === "friend"; }
  /** L'un des deux a bloqué l'autre. */
  blocked(a, b) { return this.kind(a, b) === "block" || this.kind(b, a) === "block"; }
  mutualFriend(a, b) {
    return this.sql.exec(`SELECT 1 FROM links x JOIN links y ON y.a = x.b AND y.b = ? AND y.kind = 'friend'
      WHERE x.a = ? AND x.kind = 'friend' LIMIT 1`, b, a).toArray().length > 0;
  }

  priv(uuid) {
    const r = this.sql.exec("SELECT data FROM privacy WHERE uuid = ?", uuid).toArray()[0];
    let p = PRIVACY_DEFAULTS;
    if (r) try { p = { ...PRIVACY_DEFAULTS, ...JSON.parse(r.data) }; } catch (_) {}
    for (const k of FRIENDS_ONLY) if (p[k] !== "nobody") p = { ...p, [k]: "friends" };
    return p;
  }

  /** Peuvent-ils communiquer ? Seulement entre amis réciproques (jamais en cas de blocage). */
  canTalk(a, b) { return a === b || (this.isFriend(a, b) && this.isFriend(b, a) && !this.blocked(a, b)); }

  /** Pour une communication : amis réciproques ET réglage de `owner` (friends / nobody) qui l'autorise. */
  talk(owner, other, level) { return owner === other || (this.canTalk(owner, other) && level !== "nobody"); }

  /** `owner` autorise-t-il `other` pour ce niveau (all / fof / friends / nobody) ? Jamais en cas de blocage. */
  allowed(owner, other, level) {
    if (owner === other) return true;
    if (this.blocked(owner, other)) return false;
    if (level === "all") return true;
    if (level === "nobody") return false;
    if (this.isFriend(owner, other)) return true;
    return level === "fof" && this.mutualFriend(owner, other);
  }

  /** Journal de la banque : type d'opération, clé d'idempotence et soldes après l'opération (colonnes ajoutées en v2). */
  migrateLedger() {
    const cols = new Set(this.sql.exec("PRAGMA table_info(txs)").toArray().map(c => c.name));
    if (!cols.has("kind")) this.sql.exec("ALTER TABLE txs ADD COLUMN kind TEXT");
    if (!cols.has("ref")) this.sql.exec("ALTER TABLE txs ADD COLUMN ref TEXT");
    if (!cols.has("src_bal")) this.sql.exec("ALTER TABLE txs ADD COLUMN src_bal INTEGER");
    if (!cols.has("dst_bal")) this.sql.exec("ALTER TABLE txs ADD COLUMN dst_bal INTEGER");
    this.sql.exec("CREATE UNIQUE INDEX IF NOT EXISTS txs_ref ON txs(src, ref) WHERE ref IS NOT NULL AND src IS NOT NULL");
    this.sql.exec("CREATE UNIQUE INDEX IF NOT EXISTS txs_mint_ref ON txs(dst, ref) WHERE ref IS NOT NULL AND src IS NULL");
    this.sql.exec("CREATE INDEX IF NOT EXISTS txs_src ON txs(src, ts)");
    this.sql.exec("CREATE INDEX IF NOT EXISTS txs_dst ON txs(dst, ts)");
  }

  /**
   * Seule porte d'entrée pour bouger de l'argent. Tout se fait dans une transaction SQLite du Durable Object
   * (un seul fil d'exécution : pas de concurrence possible entre deux virements) :
   *  - `src` null = création monétaire (bonus, bienvenue, plus tard remboursements du shop) ;
   *  - débit conditionnel (jamais de solde négatif), montants entiers bornés ;
   *  - `ref` = clé d'idempotence : rejouer la même opération ne débite qu'une fois et renvoie la même ligne ;
   *  - journal append-only avec les soldes après l'opération, vérifiable par audit().
   * Renvoie { tx, dup } ou { err }.
   */
  transfer({ src, dst, amount, memo, kind, ref }) {
    if (!Number.isSafeInteger(amount) || amount <= 0 || amount > MAX_AMOUNT) return { err: "Montant invalide" };
    if (src && src === dst) return { err: "Impossible de se payer soi-même" };
    memo = cleanMemo(memo) || "Virement";
    ref = typeof ref === "string" && /^[A-Za-z0-9:_-]{8,64}$/.test(ref) ? ref : null;
    return this.ctx.storage.transactionSync(() => {
      if (ref) {
        const prev = src ? this.sql.exec("SELECT * FROM txs WHERE src = ? AND ref = ?", src, ref).toArray()[0]
                         : this.sql.exec("SELECT * FROM txs WHERE src IS NULL AND dst = ? AND ref = ?", dst, ref).toArray()[0];
        if (prev) return prev.dst === dst && prev.amount === amount ? { tx: prev, dup: true } : { err: "Opération déjà utilisée" };
      }
      if (!this.user(dst)) return { err: "Destinataire introuvable" };
      if (src) {
        const r = this.sql.exec("UPDATE users SET balance = balance - ? WHERE uuid = ? AND balance >= ?", amount, src, amount);
        if (r.rowsWritten !== 1) return { err: "Solde insuffisant" };
      }
      this.sql.exec("UPDATE users SET balance = balance + ? WHERE uuid = ?", amount, dst);
      const srcBal = src ? this.user(src).balance : null, dstBal = this.user(dst).balance;
      if ((srcBal !== null && srcBal < 0) || dstBal > Number.MAX_SAFE_INTEGER / 2) throw new Error("solde incohérent");
      const tx = this.sql.exec(`INSERT INTO txs (src, dst, amount, memo, ts, kind, ref, src_bal, dst_bal) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING *`,
        src || null, dst, amount, memo, Date.now(), kind || (src ? "pay" : "mint"), ref, srcBal, dstBal).one();
      return { tx, dup: false };
    });
  }

  /** Vérifie qu'un compte est cohérent : solde = entrées − sorties du journal. */
  audit(uuid) {
    const u = this.user(uuid);
    const r = this.sql.exec(`SELECT COALESCE(SUM(CASE WHEN dst = ? THEN amount ELSE 0 END), 0) -
      COALESCE(SUM(CASE WHEN src = ? THEN amount ELSE 0 END), 0) AS net FROM txs WHERE src = ? OR dst = ?`, uuid, uuid, uuid, uuid).one();
    return { ok: !!u && r.net === u.balance, balance: u ? u.balance : 0, ledger: r.net };
  }

  /** Une seule fois : efface les messages joints aux demandes d'ami (règle « amis seulement », 2026-12-12). */
  dropNotes() {
    if (this.sql.exec("SELECT 1 FROM meta WHERE k = 'notes_v2'").toArray().length) return;
    this.sql.exec("UPDATE links SET note = NULL WHERE note IS NOT NULL");
    this.sql.exec("INSERT INTO meta (k, v) VALUES ('notes_v2', ?)", String(Date.now()));
  }

  /** Une seule fois : les contacts réciproques deviennent amis, les contacts à sens unique des demandes. */
  migrateFriends() {
    if (this.sql.exec("SELECT 1 FROM meta WHERE k = 'friends_v1'").toArray().length) return;
    const now = Date.now();
    const pairs = this.sql.exec(`SELECT c.owner AS a, u.uuid AS b FROM contacts c JOIN users u ON u.number = c.number WHERE u.uuid != c.owner`).toArray();
    const set = new Set(pairs.map(p => p.a + ">" + p.b));
    for (const p of pairs) {
      const kind = set.has(p.b + ">" + p.a) ? "friend" : "req";
      this.sql.exec("INSERT OR IGNORE INTO links (a, b, kind, note, ts) VALUES (?, ?, ?, NULL, ?)", p.a, p.b, kind, now);
    }
    this.sql.exec("INSERT INTO meta (k, v) VALUES ('friends_v1', ?)", String(now));
  }

  /** Cible d'une action d'ami : par uuid (numéro parfois masqué) ou par numéro. */
  target(m) {
    const id = String(m.uuid || "").replace(/-/g, "").toLowerCase();
    if (/^[0-9a-f]{32}$/.test(id)) return this.user(id);
    return m.number || m.to ? this.byNumber(m.number || m.to) : null;
  }

  sendSocial(uuid) {
    if (!this.online.has(uuid)) return;
    const rows = this.sql.exec("SELECT * FROM links WHERE a = ? OR b = ? ORDER BY ts DESC", uuid, uuid).toArray();
    const nicks = new Map(this.sql.exec("SELECT number, name FROM contacts WHERE owner = ?", uuid).toArray().map(c => [c.number, c.name]));
    // 0.14 : clé publique des amis qui parlent la messagerie pair-à-pair (champ ignoré par les anciennes versions).
    const pks = new Map(this.sql.exec(`SELECT k.uuid, k.pk FROM keys k JOIN links l ON l.b = k.uuid WHERE l.a = ? AND l.kind = 'friend'`, uuid)
      .toArray().map(r => [r.uuid, r.pk]));
    const friends = [], incoming = [], outgoing = [], blocked = [];
    for (const r of rows) {
      if (r.a === uuid) {
        const u = this.user(r.b);
        if (!u) continue;
        if (r.kind === "friend") {
          const f = { ...this.pub(u, uuid), nick: nicks.get(u.number) || null, since: r.ts };
          if (pks.has(u.uuid)) f.pk = pks.get(u.uuid);
          friends.push(f);
        }
        else if (r.kind === "req") outgoing.push({ ...this.pub(u, uuid, true), ts: r.ts });
        else if (r.kind === "block") blocked.push({ ...this.pub(u, uuid, true), ts: r.ts });
      } else if (r.kind === "req") {
        const u = this.user(r.a);
        if (u) incoming.push({ ...this.pub(u, uuid, true), note: null, ts: r.ts });
      }
    }
    friends.sort((x, y) => (x.nick || x.name).localeCompare(y.nick || y.name, "fr", { sensitivity: "base" }));
    this.sendTo(uuid, { t: "social", friends, incoming, outgoing, blocked });
  }

  sendPrivacy(ws, uuid) {
    const set = this.sql.exec("SELECT 1 FROM privacy WHERE uuid = ?", uuid).toArray().length > 0;
    this.send(ws, { t: "privacy", privacy: this.priv(uuid), set });
  }

  /** Après un changement de lien : listes à jour des deux côtés (+ ancienne liste de contacts). */
  socialChanged(...uuids) {
    for (const u of uuids) {
      this.sendSocial(u);
      const ws = this.online.get(u);
      if (ws) this.sendContacts(ws, u);
    }
  }

  ensureContact(owner, u) {
    this.sql.exec("INSERT OR IGNORE INTO contacts (owner, number, name) VALUES (?, ?, ?)", owner, u.number, u.name);
  }

  /** Demande d'ami de `uuid` à `to`. Renvoie null si c'est fait (ou devenu ami), sinon la raison du refus. */
  ask(uuid, to, note) {
    if (!to) return "Joueur introuvable";
    if (to.uuid === uuid) return "C'est toi !";
    const mine = this.kind(uuid, to.uuid);
    if (mine === "friend") return null;
    if (mine === "block") return "Débloque d'abord ce joueur";
    if (this.kind(to.uuid, uuid) === "block") return "Impossible d'envoyer une demande à ce joueur";
    if (this.kind(to.uuid, uuid) === "req") { this.befriend(to.uuid, uuid); return null; }
    if (mine === "req") return null;
    const p = this.priv(to.uuid);
    if (p.adds === "nobody") return to.name + " n'accepte pas de demandes d'ami";
    if (p.adds === "fof" && !this.mutualFriend(uuid, to.uuid)) return to.name + " n'accepte que les amis de ses amis";
    const prev = this.link(uuid, to.uuid);
    if (prev && prev.kind === "declined" && Date.now() - prev.ts < 24 * 3600_000) return "Tu pourras renvoyer une demande à " + to.name + " demain";
    const pending = this.sql.exec("SELECT COUNT(*) AS n FROM links WHERE a = ? AND kind = 'req'", uuid).one().n;
    if (pending >= 30) return "Trop de demandes en attente : annule-en quelques-unes";
    const ts = Date.now();
    note = null; // Une demande d'ami reste une simple demande (pas de message joint).
    this.sql.exec("INSERT OR REPLACE INTO links (a, b, kind, note, ts) VALUES (?, ?, 'req', ?, ?)", uuid, to.uuid, note, ts);
    this.ensureContact(uuid, to);
    this.sendTo(to.uuid, { t: "friend_event", kind: "request", peer: this.pub(this.user(uuid), to.uuid, true), note });
    this.socialChanged(uuid, to.uuid);
    return null;
  }

  /** `from` avait demandé `to` en ami : ils deviennent amis (le message joint à la demande est remis). */
  befriend(from, to) {
    const req = this.link(from, to);
    const ts = Date.now();
    this.sql.exec("INSERT OR REPLACE INTO links (a, b, kind, note, ts) VALUES (?, ?, 'friend', NULL, ?)", from, to, ts);
    this.sql.exec("INSERT OR REPLACE INTO links (a, b, kind, note, ts) VALUES (?, ?, 'friend', NULL, ?)", to, from, ts);
    const uf = this.user(from), ut = this.user(to);
    this.ensureContact(from, ut);
    this.ensureContact(to, uf);
    if (false && req && req.note) {
      const id = this.sql.exec("INSERT INTO messages (src, dst, body, ts) VALUES (?, ?, ?, ?) RETURNING id", from, to, req.note, req.ts).one().id;
      const msg = { id, src: uf.number, dst: ut.number, body: req.note, ts: req.ts };
      this.sendTo(from, { t: "sms", msg, peer: this.pub(ut, from) });
      this.sendTo(to, { t: "sms", msg, peer: this.pub(uf, to), quiet: true });
    }
    this.sendTo(from, { t: "friend_event", kind: "accepted", peer: this.pub(ut, from) });
    this.socialChanged(from, to);
  }

  /** Plus amis : on coupe tout ce qu'ils partagent encore (appels, écoute en groupe). */
  separate(a, b) {
    const mine = new Set(this.roomsOf(a).map(r => r.room));
    for (const r of this.roomsOf(b)) if (mine.has(r.room)) this.leave(r.room, a, "Appel terminé", r.state === "ringing" ? "decline" : null);
    const pa = this.partyOf ? this.partyOf(a) : null, pb = this.partyOf ? this.partyOf(b) : null;
    if (pa && pb && pa.id === pb.id) this.partyLeave(pa.host === a ? b : a, "plus amis");
  }

  unfriend(a, b) {
    this.separate(a, b);
    this.sql.exec("DELETE FROM links WHERE ((a = ? AND b = ?) OR (a = ? AND b = ?)) AND kind != 'block'", a, b, b, a);
    // Plus amis : les copies chiffrées encore en attente entre eux ne seront jamais remises.
    this.sql.exec("DELETE FROM boxes WHERE (src = ? AND dst = ?) OR (src = ? AND dst = ?)", a, b, b, a);
    const ua = this.user(a), ub = this.user(b);
    if (ub) this.sql.exec("DELETE FROM contacts WHERE owner = ? AND number = ?", a, ub.number);
    if (ua) this.sql.exec("DELETE FROM contacts WHERE owner = ? AND number = ?", b, ua.number);
  }

  on_friend_req(ws, uuid, m) {
    const to = this.target(m);
    const err = this.ask(uuid, to, m.note);
    if (err) return this.send(ws, { t: "error", msg: err, ref: "friend" });
    this.send(ws, { t: "friend_sent", peer: this.pub(to, uuid, true), friend: this.isFriend(uuid, to.uuid) });
  }

  on_sync_social(ws, uuid) { this.sendSocial(uuid); }

  on_friend_accept(ws, uuid, m) {
    const from = this.target(m);
    if (from && this.kind(from.uuid, uuid) === "req") this.befriend(from.uuid, uuid);
    else this.sendSocial(uuid);
  }

  on_friend_decline(ws, uuid, m) {
    const from = this.target(m);
    if (from && this.kind(from.uuid, uuid) === "req") {
      this.sql.exec("UPDATE links SET kind = 'declined', note = NULL, ts = ? WHERE a = ? AND b = ?", Date.now(), from.uuid, uuid);
      this.sql.exec("DELETE FROM contacts WHERE owner = ? AND number = ?", from.uuid, this.user(uuid).number);
    }
    this.sendSocial(uuid);
  }

  on_friend_cancel(ws, uuid, m) {
    const to = this.target(m);
    if (to && this.kind(uuid, to.uuid) === "req") {
      this.sql.exec("DELETE FROM links WHERE a = ? AND b = ?", uuid, to.uuid);
      this.sql.exec("DELETE FROM contacts WHERE owner = ? AND number = ?", uuid, to.number);
      this.socialChanged(uuid, to.uuid);
    } else this.sendSocial(uuid);
  }

  on_friend_del(ws, uuid, m) {
    const to = this.target(m);
    if (to) { this.unfriend(uuid, to.uuid); this.socialChanged(uuid, to.uuid); }
  }

  on_nick(ws, uuid, m) {
    const to = this.target(m);
    const name = String(m.name || "").trim().slice(0, 32);
    if (!to || !this.isFriend(uuid, to.uuid)) return;
    if (name) this.sql.exec("INSERT INTO contacts (owner, number, name) VALUES (?, ?, ?) ON CONFLICT(owner, number) DO UPDATE SET name = excluded.name", uuid, to.number, name);
    else this.sql.exec("UPDATE contacts SET name = ? WHERE owner = ? AND number = ?", to.name, uuid, to.number);
    this.socialChanged(uuid);
  }

  on_block(ws, uuid, m) {
    const to = this.target(m);
    if (!to || to.uuid === uuid) return;
    this.unfriend(uuid, to.uuid);
    this.sql.exec("DELETE FROM links WHERE a = ? AND b = ?", to.uuid, uuid);
    this.sql.exec("INSERT OR REPLACE INTO links (a, b, kind, note, ts) VALUES (?, ?, 'block', NULL, ?)", uuid, to.uuid, Date.now());
    // Un appel qui sonne entre les deux s'arrête.
    for (const r of this.roomsOf(to.uuid)) {
      if (r.state === "ringing" && r.inviter === uuid) this.leave(r.room, to.uuid, "Appel terminé");
    }
    for (const r of this.roomsOf(uuid)) {
      if (r.state === "ringing" && r.inviter === to.uuid) this.leave(r.room, uuid, "Appel refusé", "decline");
    }
    this.socialChanged(uuid, to.uuid);
  }

  on_unblock(ws, uuid, m) {
    const to = this.target(m);
    if (to && this.kind(uuid, to.uuid) === "block") this.sql.exec("DELETE FROM links WHERE a = ? AND b = ?", uuid, to.uuid);
    this.sendSocial(uuid);
  }

  on_privacy_set(ws, uuid, m) {
    const cur = this.sql.exec("SELECT data FROM privacy WHERE uuid = ?", uuid).toArray()[0];
    let data = {};
    try { data = cur ? JSON.parse(cur.data) : {}; } catch (_) {}
    const p = m.privacy && typeof m.privacy === "object" ? m.privacy : {};
    for (const [k, allowedValues] of Object.entries(PRIVACY_CHOICES)) {
      if (!(k in p)) continue;
      const v = p[k];
      if (allowedValues === "bool" ? typeof v === "boolean" : allowedValues.includes(v)) data[k] = v;
    }
    this.sql.exec("INSERT INTO privacy (uuid, data) VALUES (?, ?) ON CONFLICT(uuid) DO UPDATE SET data = excluded.data", uuid, JSON.stringify(data));
    this.sendPrivacy(ws, uuid);
    // La visibilité du téléphone en main a peut-être changé : on rediffuse.
    const att = ws.deserializeAttachment() || {};
    if (att.server && att.phone) this.castPhone(att.server, uuid, true);
  }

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
      // Quitte les appels en cours. Les clients récents (resume) gardent leur place quelques secondes :
      // une coupure réseau brève (box, Wi-Fi, changement de serveur) ne raccroche plus l'appel.
      let keep = false;
      for (const r of this.roomsOf(a.uuid)) {
        if (a.resume && r.state !== "ringing") keep = true;
        else this.leave(r.room, a.uuid, "Déconnecté", r.state === "ringing" ? "offline" : null);
      }
      this.partyLeave(a.uuid, "déconnecté");
      if (keep) {
        const until = Date.now() + GRACE_MS;
        this.sql.exec("INSERT OR REPLACE INTO grace (uuid, until) VALUES (?, ?)", a.uuid, until);
        this.scheduleGrace();
      }
    }
  }

  scheduleGrace() {
    const next = this.sql.exec("SELECT MIN(until) AS t FROM grace").toArray()[0];
    if (next && next.t) this.ctx.storage.setAlarm(next.t + 50);
  }

  /** Fin du délai de reconnexion : ceux qui ne sont pas revenus quittent leurs appels. */
  async alarm() {
    const now = Date.now();
    for (const g of this.sql.exec("SELECT uuid FROM grace WHERE until <= ?", now).toArray()) {
      this.sql.exec("DELETE FROM grace WHERE uuid = ?", g.uuid);
      if (this.online.has(g.uuid)) continue;
      for (const r of this.roomsOf(g.uuid)) this.leave(r.room, g.uuid, "Déconnecté", r.state === "ringing" ? "offline" : null);
    }
    this.scheduleGrace();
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
      this.sql.exec("INSERT INTO users (uuid, name, number, balance, daily, created, seen) VALUES (?, ?, ?, 0, 0, ?, ?)",
        uuid, name, this.newNumber(), now, now);
      this.transfer({ src: null, dst: uuid, amount: START_BALANCE, memo: "Bienvenue à la MineBanque", kind: "welcome", ref: "welcome:" + uuid.slice(0, 20) });
    } else if (u.name !== name) {
      this.sql.exec("UPDATE users SET name = ? WHERE uuid = ?", name, uuid);
    }
    const old = this.online.get(uuid);
    if (old && old !== ws) {
      this.send(old, { t: "kicked", reason: "Connecté ailleurs" });
      old.serializeAttachment({});
      try { old.close(4000, "Connecté ailleurs"); } catch (_) {}
    }
    ws.serializeAttachment({ uuid, name, resume: m.resume === true });
    this.online.set(uuid, ws);
    // Écoute en groupe restée ouverte après une coupure : on la quitte proprement.
    this.partyLeave(uuid, "déconnecté");
    this.setKey(uuid, m);
    this.send(ws, { t: "auth_ok", me: this.me(uuid), verified, features: FEATURES });
    this.on_sync(ws, uuid);
    // Reconnexion : l'appel en cours reprend (état renvoyé à tous ses participants).
    this.sql.exec("DELETE FROM grace WHERE uuid = ?", uuid);
    const rooms = this.roomsOf(uuid);
    if (m.resume === true) for (const r of rooms) this.broadcastRoom(r.room);
    else for (const r of rooms) this.leave(r.room, uuid, "Déconnecté", r.state === "ringing" ? "offline" : null); // ancien client : il a oublié l'appel
    this.wakeWaiters(uuid);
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

  /** Téléphone sorti / rangé : seuls ceux que ses réglages autorisent le voient (les autres le voient rangé). */
  castPhone(server, uuid, on) {
    const lvl = this.priv(uuid).phone;
    for (const [u, w] of this.online) {
      if (u === uuid) continue;
      const a = w.deserializeAttachment() || {};
      if (a.server === server) this.send(w, { t: "phone", uuid, on: on && this.allowed(uuid, u, lvl) });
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
        if (a.server === server && a.phone && this.allowed(u, uuid, this.priv(u).phone)) list.push(u);
      }
      this.send(ws, { t: "phones", uuids: list });
    }
    if (server !== prevServer ? phone : phone !== prevPhone) this.castPhone(server, uuid, phone);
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
    const people = [...numbers].map(n => this.pub(this.byNumber(n), uuid)).filter(Boolean);
    // Champs ajoutés en 0.13 (reactions, reads, groups) : ignorés par les anciennes versions.
    this.send(ws, { t: "state", me: this.me(uuid), messages, contacts, people, posts: [], txs: this.txs(uuid),
      reactions: this.reactionsFor(messages), reads: this.readsFor(uuid), groups });
    this.sendVoicemails(ws, uuid);
    this.sendSocial(uuid);
    this.sendPrivacy(ws, uuid);
    this.boxSync(ws, uuid);
  }

  txs(uuid) {
    return this.sql.exec(
      `SELECT t.id, t.amount, t.memo, t.ts, t.kind, s.name AS srcName, s.number AS srcNumber, d.name AS dstName, d.number AS dstNumber,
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
    if (to.uuid !== uuid && !this.talk(to.uuid, uuid, this.priv(to.uuid).sms)) {
      const msg = this.blocked(uuid, to.uuid) ? "Message non distribué"
        : !this.canTalk(uuid, to.uuid) ? "Tu ne peux écrire qu'à tes amis. Envoie d'abord une demande d'ami à " + to.name + "."
        : to.name + " ne reçoit pas de messages en ce moment";
      return this.send(ws, { t: "error", msg, ref: "sms", notFriend: !this.canTalk(uuid, to.uuid), peer: this.pub(to, uuid, true), local: m.local });
    }
    const ts = Date.now();
    const id = this.sql.exec("INSERT INTO messages (src, dst, body, ts) VALUES (?, ?, ?, ?) RETURNING id", uuid, to.uuid, body, ts).one().id;
    const msg = { id, src: me.number, dst: to.number, body, ts };
    if (media) {
      this.sql.exec("INSERT INTO msg_extra (id, media) VALUES (?, ?)", id, media);
      msg.media = media;
    }
    this.send(ws, { t: "sms", msg, peer: this.pub(to, uuid), local: m.local });
    if (to.uuid !== uuid) this.sendTo(to.uuid, { t: "sms", msg, peer: this.pub(me, to.uuid) });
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
    const all = [...new Map(nums.map(n => this.byNumber(n)).filter(u => u && u.uuid !== uuid).map(u => [u.uuid, u])).values()];
    // Anti-spam : on ne met dans un groupe que des joueurs qui acceptent nos messages.
    // Un groupe ne réunit que des amis réciproques : chacun doit être ami avec tous les autres.
    const users = all.filter(u => this.talk(u.uuid, uuid, this.priv(u.uuid).sms));
    if (users.length < all.length) return this.send(ws, { t: "error", msg: "Tu ne peux mettre dans un groupe que tes amis : " + all.filter(u => !users.includes(u)).map(u => u.name).join(", "), ref: "group" });
    if (users.length < 1) return this.send(ws, { t: "error", msg: "Ajoute au moins un destinataire", ref: "group" });
    const strangers = this.strangers(users.map(u => u.uuid));
    if (strangers) return this.send(ws, { t: "error", msg: strangers + " : tout le monde doit être ami avec tout le monde dans un groupe", ref: "group" });
    const id = randomHex(8);
    const name = String(m.name || "").trim().slice(0, 32);
    this.sql.exec("INSERT INTO chat_groups (id, name, owner, ts) VALUES (?, ?, ?, ?)", id, name, uuid, Date.now());
    for (const u of [this.user(uuid), ...users]) this.sql.exec("INSERT OR IGNORE INTO chat_members (grp, uuid) VALUES (?, ?)", id, u.uuid);
    this.sendGroup(id, {});
    this.send(ws, { t: "group_made", id, ref: m.ref || null });
  }

  /** Dans cette liste, deux joueurs qui ne sont pas amis réciproques ? Renvoie « A et B », sinon null. */
  strangers(uuids) {
    for (let i = 0; i < uuids.length; i++) for (let k = i + 1; k < uuids.length; k++) {
      if (!this.canTalk(uuids[i], uuids[k])) return this.user(uuids[i]).name + " et " + this.user(uuids[k]).name + " ne sont pas amis";
    }
    return null;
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
      if (u === uuid || !this.talk(u, uuid, this.priv(u).sms)) continue;
      const id = this.sql.exec("INSERT INTO messages (src, dst, body, ts) VALUES (?, ?, ?, ?) RETURNING id", uuid, u, body, ts).one().id;
      if (!gid) gid = id;
      this.sql.exec("INSERT INTO msg_extra (id, media, grp, gid) VALUES (?, ?, ?, ?)", id, media, grp, gid);
      const to = this.user(u);
      const msg = { id, src: me.number, dst: to.number, body, ts, grp, gid };
      if (media) msg.media = media;
      if (!first) first = msg;
      this.sendTo(u, { t: "sms", msg, peer: this.pub(me, u) });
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
    for (const u of new Set(parties)) if (u === uuid || this.canTalk(uuid, u)) this.sendTo(u, { t: "react", id, number, emoji });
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
    // Seulement ceux qui partagent leurs accusés de lecture (réglage de confidentialité « reads »).
    return this.sql.exec(`SELECT u.uuid, u.number AS by, r.upto AS upTo, r.ts FROM msg_reads r JOIN users u ON u.uuid = r.reader
      WHERE r.peer = ?`, uuid).toArray().filter(r => this.priv(r.uuid).reads !== false && this.canTalk(uuid, r.uuid))
      .map(({ uuid: _, ...r }) => r);
  }

  on_read(ws, uuid, m) {
    const peer = this.byNumber(m.peer);
    const upTo = Math.floor(Number(m.upTo) || 0);
    if (!peer || peer.uuid === uuid || upTo <= 0) return;
    const ts = Date.now();
    this.sql.exec(`INSERT INTO msg_reads (reader, peer, upto, ts) VALUES (?, ?, ?, ?)
      ON CONFLICT(reader, peer) DO UPDATE SET upto = MAX(upto, excluded.upto), ts = excluded.ts`, uuid, peer.uuid, upTo, ts);
    if (this.priv(uuid).reads !== false && this.canTalk(uuid, peer.uuid)) this.sendTo(peer.uuid, { t: "read", by: this.user(uuid).number, upTo, ts });
  }

  on_typing(ws, uuid, m) {
    const number = this.user(uuid).number, on = !!m.on;
    if (m.grp) {
      const grp = String(m.grp);
      const members = this.memberUuids(grp);
      if (!members.includes(uuid)) return;
      for (const u of members) if (u !== uuid && this.canTalk(uuid, u)) this.sendTo(u, { t: "typing", from: number, grp, on });
      return;
    }
    const to = this.byNumber(m.to);
    if (to && to.uuid !== uuid && this.canTalk(uuid, to.uuid)) this.sendTo(to.uuid, { t: "typing", from: number, on });
  }

  // ---- Groupes complets (0.14) : ajouter / retirer des membres ------------------------------------

  on_group_add(ws, uuid, m) {
    const grp = String(m.id || "");
    const cur = this.memberUuids(grp);
    if (!cur.includes(uuid)) return this.send(ws, { t: "error", msg: "Tu ne fais plus partie de ce groupe", ref: "group" });
    const nums = Array.isArray(m.members) ? m.members.slice(0, MAX_GROUP) : [];
    const add = [...new Map(nums.map(n => this.byNumber(n)).filter(u => u && !cur.includes(u.uuid)).map(u => [u.uuid, u])).values()];
    if (!add.length) return;
    if (cur.length + add.length > MAX_GROUP + 1) return this.send(ws, { t: "error", msg: "Un groupe compte " + (MAX_GROUP + 1) + " personnes au plus", ref: "group" });
    const refused = add.filter(u => !this.talk(u.uuid, uuid, this.priv(u.uuid).sms));
    if (refused.length) return this.send(ws, { t: "error", msg: "Tu ne peux ajouter que tes amis : " + refused.map(u => u.name).join(", "), ref: "group" });
    const strangers = this.strangers([...cur, ...add.map(u => u.uuid)]);
    if (strangers) return this.send(ws, { t: "error", msg: strangers + " : tout le monde doit être ami avec tout le monde dans un groupe", ref: "group" });
    for (const u of add) this.sql.exec("INSERT OR IGNORE INTO chat_members (grp, uuid) VALUES (?, ?)", grp, u.uuid);
    this.sendGroup(grp, { by: this.user(uuid).number, added: add.map(u => u.number) });
  }

  on_group_kick(ws, uuid, m) {
    const grp = String(m.id || "");
    const cur = this.memberUuids(grp);
    const target = this.byNumber(m.number);
    if (!cur.includes(uuid) || !target || target.uuid === uuid || !cur.includes(target.uuid)) return;
    this.sql.exec("DELETE FROM chat_members WHERE grp = ? AND uuid = ?", grp, target.uuid);
    const by = this.user(uuid).number;
    this.sendTo(target.uuid, { t: "group_left", id: grp, kicked: true, by });
    this.sendGroup(grp, { by, removed: target.number });
  }

  // ---- Messagerie pair-à-pair (0.14) ------------------------------------------------------------
  // Nouveaux types seulement (dsig, tun, box_*) : les anciennes versions ne les envoient jamais et ne les reçoivent pas.

  /** Clé publique annoncée à la connexion (champ « pk » de auth). Sans elle : ancien client, on oublie la clé. */
  setKey(uuid, m) {
    const pk = m.p2p && typeof m.pk === "string" && PK_RE.test(m.pk) ? m.pk : null;
    const cur = this.sql.exec("SELECT pk FROM keys WHERE uuid = ?", uuid).toArray()[0];
    if (!pk) { if (cur) this.sql.exec("DELETE FROM keys WHERE uuid = ?", uuid); return; }
    if (cur && cur.pk === pk) return;
    this.sql.exec("INSERT INTO keys (uuid, pk, ts) VALUES (?, ?, ?) ON CONFLICT(uuid) DO UPDATE SET pk = excluded.pk, ts = excluded.ts", uuid, pk, Date.now());
    // Clé nouvelle ou changée : prévenir les amis connectés (rare : première connexion en 0.14 ou clé réinitialisée).
    const u = this.user(uuid);
    for (const r of this.sql.exec("SELECT b FROM links WHERE a = ? AND kind = 'friend'", uuid).toArray()) {
      if (this.online.has(r.b) && this.canTalk(uuid, r.b)) this.sendTo(r.b, { t: "pk", uuid, number: u.number, pk });
    }
  }

  /** Ce joueur revient : ceux qui avaient quelque chose à lui remettre en direct sont prévenus. */
  wakeWaiters(uuid) {
    const w = this.waiters.get(uuid);
    if (!w) return;
    this.waiters.delete(uuid);
    const number = this.user(uuid).number;
    for (const src of w) if (this.online.has(src) && this.canTalk(uuid, src)) this.sendTo(src, { t: "dsig", from: number, d: { k: "here" } });
  }

  /** Limite de débit en mémoire (perdue à l'hibernation, ce qui est sans importance). */
  rate(uuid, kind, cost, max, windowMs) {
    const k = uuid + ":" + kind, now = Date.now();
    let r = this.rates.get(k);
    if (!r || now - r.t0 > windowMs) { r = { t0: now, n: 0 }; this.rates.set(k, r); }
    r.n += cost;
    if (this.rates.size > 5000) this.rates.clear();
    return r.n <= max;
  }

  /** Destinataire d'un échange pair-à-pair : il faut être amis réciproques (et qu'il accepte les messages). */
  peerFor(ws, uuid, m, ref) {
    const to = this.target(m);
    if (!to || to.uuid === uuid) return null;
    if (!this.talk(to.uuid, uuid, this.priv(to.uuid).sms)) {
      const notFriend = !this.canTalk(uuid, to.uuid);
      const msg = this.blocked(uuid, to.uuid) ? "Message non distribué"
        : notFriend ? "Tu ne peux écrire qu'à tes amis. Envoie d'abord une demande d'ami à " + to.name + "."
        : to.name + " ne reçoit pas de messages en ce moment";
      this.send(ws, { t: "error", msg, ref, notFriend, peer: this.pub(to, uuid, true), mid: m.mid || null, local: m.local });
      return null;
    }
    return to;
  }

  /** Signalisation de la liaison directe (adresses, session) : transmise telle quelle, jamais stockée. */
  on_dsig(ws, uuid, m) {
    if (!m.d || typeof m.d !== "object" || JSON.stringify(m.d).length > MAX_SIG) return;
    if (!this.rate(uuid, "sig", 1, 60, 10_000)) return;
    const to = this.peerFor(ws, uuid, m, "dsig");
    if (!to) return;
    if (!this.online.has(to.uuid)) {
      // On préviendra l'expéditeur quand le destinataire reviendra (il a des messages ou des photos en attente pour lui).
      if (!this.waiters.has(to.uuid)) this.waiters.set(to.uuid, new Set());
      const w = this.waiters.get(to.uuid);
      if (w.size < 200) w.add(uuid);
      if (this.waiters.size > 20000) this.waiters.clear();
      return this.send(ws, { t: "dsig", from: to.number, d: { k: "off", sid: m.d.sid || null } });
    }
    this.sendTo(to.uuid, { t: "dsig", from: this.user(uuid).number, d: m.d });
  }

  /** Tunnel de secours quand la liaison directe ne passe pas (NAT symétrique) : trames chiffrées relayées, jamais stockées. */
  on_tun(ws, uuid, m) {
    const b = typeof m.b === "string" ? m.b : "";
    if (!b || b.length > MAX_TUN || !this.rate(uuid, "tun", b.length, 3_000_000, 10_000)) return;
    const to = this.target(m);
    if (!to || to.uuid === uuid || !this.canTalk(uuid, to.uuid) || !this.online.has(to.uuid)) return this.send(ws, { t: "tun_off", to: m.to || null });
    this.sendTo(to.uuid, { t: "tun", from: this.user(uuid).number, b });
  }

  /** Copie chiffrée d'un texte (ou réaction / accusé), gardée 7 jours au plus. Remise tout de suite si le destinataire est là. */
  on_box_put(ws, uuid, m) {
    const c = typeof m.c === "string" ? m.c : "";
    const mid = typeof m.mid === "string" && MID_RE.test(m.mid) ? m.mid : null;
    if (!mid || c.length < 16 || c.length > MAX_BOX || !/^[A-Za-z0-9+/=]+$/.test(c)) return this.send(ws, { t: "error", msg: "Message trop long", ref: "box", mid });
    if (!this.rate(uuid, "box", 1, 120, 60_000)) return this.send(ws, { t: "box_slow", to: m.to || null, mid });
    const to = this.peerFor(ws, uuid, m, "sms");
    if (!to) return;
    const ts = Date.now();
    const row = this.sql.exec("INSERT OR IGNORE INTO boxes (src, dst, mid, data, ts) VALUES (?, ?, ?, ?, ?) RETURNING id", uuid, to.uuid, mid, c, ts).toArray()[0];
    this.armAlarm();
    this.send(ws, { t: "box_ok", to: to.number, mid });
    if (row && this.online.has(to.uuid)) this.sendTo(to.uuid, { t: "box", items: [{ id: row.id, from: this.user(uuid).number, mid, c, ts }] });
  }

  /** Le destinataire a bien reçu ces copies : elles sont effacées ; l'expéditeur est prévenu (tout de suite ou à sa connexion). */
  on_box_ack(ws, uuid, m) {
    const ids = (Array.isArray(m.ids) ? m.ids : []).map(Number).filter(Number.isSafeInteger).slice(0, 300);
    if (!ids.length) return;
    const me = this.user(uuid).number;
    const done = new Map();
    for (let i = 0; i < ids.length; i += 90) {
      const chunk = ids.slice(i, i + 90), q = chunk.map(() => "?").join(",");
      for (const r of this.sql.exec(`SELECT id, src, mid FROM boxes WHERE dst = ? AND data IS NOT NULL AND id IN (${q})`, uuid, ...chunk).toArray()) {
        if (!done.has(r.src)) done.set(r.src, []);
        done.get(r.src).push(r);
      }
    }
    const now = Date.now();
    for (const [src, rows] of done) {
      const q = rows.map(() => "?").join(","), rid = rows.map(r => r.id);
      if (this.online.has(src)) {
        this.sendTo(src, { t: "box_done", to: me, mids: rows.map(r => r.mid) });
        this.sql.exec(`DELETE FROM boxes WHERE id IN (${q})`, ...rid);
      } else {
        // Contenu effacé tout de suite ; seule reste la trace « remis » (sans texte) jusqu'à la connexion de l'expéditeur.
        this.sql.exec(`UPDATE boxes SET data = NULL, ts = ? WHERE id IN (${q})`, now, ...rid);
      }
    }
  }

  /** L'expéditeur a remis ces messages en direct : plus besoin de la copie. */
  on_box_del(ws, uuid, m) {
    const to = this.target(m);
    const mids = (Array.isArray(m.mids) ? m.mids : []).filter(x => typeof x === "string" && MID_RE.test(x)).slice(0, 200);
    if (!to || !mids.length) return;
    for (let i = 0; i < mids.length; i += 90) {
      const chunk = mids.slice(i, i + 90);
      this.sql.exec(`DELETE FROM boxes WHERE src = ? AND dst = ? AND mid IN (${chunk.map(() => "?").join(",")})`, uuid, to.uuid, ...chunk);
    }
  }

  /** À la connexion : copies en attente pour moi, et accusés de remise de mes propres copies. */
  boxSync(ws, uuid) {
    const done = this.sql.exec(`SELECT b.id, b.mid, u.number FROM boxes b JOIN users u ON u.uuid = b.dst
      WHERE b.src = ? AND b.data IS NULL`, uuid).toArray();
    if (done.length) {
      const by = new Map();
      for (const r of done) { if (!by.has(r.number)) by.set(r.number, []); by.get(r.number).push(r.mid); }
      for (const [to, mids] of by) this.send(ws, { t: "box_done", to, mids });
      for (let i = 0; i < done.length; i += 90) {
        const chunk = done.slice(i, i + 90).map(r => r.id);
        this.sql.exec(`DELETE FROM boxes WHERE id IN (${chunk.map(() => "?").join(",")})`, ...chunk);
      }
    }
    const rows = this.sql.exec(`SELECT b.id, b.src, b.mid, b.data AS c, b.ts, u.number AS "from" FROM boxes b JOIN users u ON u.uuid = b.src
      WHERE b.dst = ? AND b.data IS NOT NULL ORDER BY b.id LIMIT 300`, uuid).toArray();
    const ok = new Map(), drop = [];
    const items = [];
    for (const r of rows) {
      if (!ok.has(r.src)) ok.set(r.src, this.canTalk(uuid, r.src));
      // Plus amis entre-temps : la copie n'est jamais remise.
      if (!ok.get(r.src)) { drop.push(r.id); continue; }
      items.push({ id: r.id, from: r.from, mid: r.mid, c: r.c, ts: r.ts });
    }
    for (let i = 0; i < drop.length; i += 90) {
      const chunk = drop.slice(i, i + 90);
      this.sql.exec(`DELETE FROM boxes WHERE id IN (${chunk.map(() => "?").join(",")})`, ...chunk);
    }
    if (items.length) this.send(ws, { t: "box", items });
  }

  /** Purge des copies de plus de 7 jours : une alarme du Durable Object, posée seulement s'il y a des copies. */
  armAlarm() {
    if (this.alarmArmed) return;
    this.alarmArmed = true;
    this.ctx.storage.getAlarm().then(a => { if (a == null) return this.ctx.storage.setAlarm(Date.now() + 6 * 3600_000); }).catch(() => { this.alarmArmed = false; });
  }

  purgeBoxes(now = Date.now()) {
    return this.sql.exec("DELETE FROM boxes WHERE ts < ?", now - BOX_TTL).rowsWritten;
  }

  async alarm() {
    this.purgeBoxes();
    this.alarmArmed = false;
    if (this.sql.exec("SELECT 1 FROM boxes LIMIT 1").toArray().length) {
      this.alarmArmed = true;
      await this.ctx.storage.setAlarm(Date.now() + 6 * 3600_000);
    }
  }

  /** Tests locaux seulement (ALLOW_OFFLINE) : vieillit les copies pour vérifier la purge des 7 jours. */
  on_test_age(ws, uuid, m) {
    if (this.env.ALLOW_OFFLINE !== "1") return;
    const ms = Math.max(0, Number(m.ms) || 0);
    this.sql.exec("UPDATE boxes SET ts = ts - ? WHERE src = ? OR dst = ?", ms, uuid, uuid);
    const purged = this.purgeBoxes();
    this.send(ws, { t: "test_aged", purged, left: this.sql.exec("SELECT COUNT(*) AS n FROM boxes WHERE src = ? OR dst = ?", uuid, uuid).one().n });
  }

  on_contact_set(ws, uuid, m) {
    const number = normNumber(m.number);
    const name = String(m.name || "").trim().slice(0, 32);
    if (!number || !name) return;
    this.sql.exec("INSERT INTO contacts (owner, number, name) VALUES (?, ?, ?) ON CONFLICT(owner, number) DO UPDATE SET name = excluded.name",
      uuid, number, name);
    // Anciennes versions : ajouter un contact = demander en ami (en silence si c'est refusé).
    const to = this.byNumber(number);
    if (to && to.uuid !== uuid && !this.isFriend(uuid, to.uuid)) this.ask(uuid, to, null);
    this.sendContacts(ws, uuid);
    this.sendSocial(uuid);
  }

  on_contact_del(ws, uuid, m) {
    const number = normNumber(m.number);
    this.sql.exec("DELETE FROM contacts WHERE owner = ? AND number = ?", uuid, number);
    const to = this.byNumber(number);
    if (to && to.uuid !== uuid && this.kind(uuid, to.uuid) !== "block") { this.unfriend(uuid, to.uuid); this.socialChanged(to.uuid); }
    this.sendContacts(ws, uuid);
    this.sendSocial(uuid);
  }

  sendContacts(ws, uuid) {
    const contacts = this.sql.exec("SELECT number, name FROM contacts WHERE owner = ? ORDER BY name COLLATE NOCASE", uuid).toArray();
    const people = contacts.map(c => this.pub(this.byNumber(c.number), uuid)).filter(Boolean);
    this.send(ws, { t: "contacts", contacts, people });
  }

  on_lookup(ws, uuid, m) {
    let u = null;
    if (m.number) u = this.byNumber(m.number);
    else if (m.name) u = this.sql.exec("SELECT * FROM users WHERE name = ? COLLATE NOCASE", String(m.name)).toArray()[0];
    if (u && !this.findable(u.uuid, uuid, m.number ? "number" : "name")) u = null;
    this.send(ws, { t: "lookup", query: m.number || m.name, person: this.pub(u, uuid, true) });
  }

  /** `u` peut-il être trouvé par `viewer` (par pseudo, numéro ou « autour de moi ») ? Ses amis le trouvent toujours. */
  findable(u, viewer, how) {
    if (u === viewer) return true;
    if (this.blocked(u, viewer)) return false;
    if (this.isFriend(u, viewer)) return true;
    const p = this.priv(u);
    if (how === "number") return p.findNumber && p.number === "all";
    if (how === "nearby") return p.nearby;
    return p.findName;
  }

  // Recherche de joueurs par pseudo (début du nom) ou numéro, pour l'ajout rapide de contacts.
  on_search(ws, uuid, m) {
    const q = String(m.q || "").trim().slice(0, 16);
    let rows = [];
    if (/^[0-9 ]{2,}$/.test(q)) {
      rows = this.sql.exec("SELECT * FROM users WHERE number LIKE ? AND uuid != ? LIMIT 16", normNumber(q) + "%", uuid).toArray();
    } else if (/^[A-Za-z0-9_]{2,16}$/.test(q)) {
      rows = this.sql.exec("SELECT * FROM users WHERE name LIKE ? ESCAPE '\\' AND uuid != ? ORDER BY length(name) LIMIT 16",
        q.replace(/_/g, "\\_") + "%", uuid).toArray();
    }
    const how = /^[0-9 ]{2,}$/.test(q) ? "number" : "name";
    const people = rows.filter(u => this.findable(u.uuid, uuid, how)).map(u => this.pub(u, uuid, true));
    people.sort((a, b) => (b.online ? 1 : 0) - (a.online ? 1 : 0));
    this.send(ws, { t: "search", q, people });
  }

  // Joueurs connectés au même serveur Minecraft (avec le mod), pour les ajouter d'un geste.
  on_nearby(ws, uuid) {
    const att = ws.deserializeAttachment() || {};
    const people = [];
    if (att.server) {
      for (const [u, w] of this.online) {
        if (u === uuid) continue;
        const a = w.deserializeAttachment() || {};
        if (a.server === att.server && this.findable(u, uuid, "nearby")) { const p = this.pub(this.user(u), uuid, true); if (p) people.push(p); }
      }
    }
    this.send(ws, { t: "nearby", people: people.slice(0, 50) });
  }

  // « AirDrop » : envoie sa fiche à un joueur, qui peut l'ajouter en un geste.
  on_share(ws, uuid, m) {
    const to = this.target(m);
    if (!to || to.uuid === uuid || !this.online.has(to.uuid) || this.blocked(uuid, to.uuid)) return this.send(ws, { t: "error", msg: "Ce joueur n'est pas connecté" });
    const now = Date.now(), att = ws.deserializeAttachment() || {};
    if (att.lastShare && now - att.lastShare < 1500) return;
    att.lastShare = now;
    ws.serializeAttachment(att);
    // Partager sa fiche = proposer d'être amis : l'autre n'a plus qu'à accepter.
    if (!this.isFriend(uuid, to.uuid)) this.ask(uuid, to, null);
    // L'autre voit le numéro de celui qui lui envoie sa fiche (c'est le but).
    this.sendTo(to.uuid, { t: "share", peer: this.pub(this.user(uuid), to.uuid) });
    this.send(ws, { t: "shared", peer: this.pub(to, uuid, true) });
  }

  // ---- Réseau social (Blocstagram) : supprimé en 0.14 -----------------------------------------
  // Réponses neutres pour que les anciennes versions du mod ne plantent pas : rien n'est publié ni stocké.

  on_post() { /* plus de publications */ }

  on_feed(ws, uuid, m) { this.send(ws, { t: "feed", posts: [], before: m.before || null }); }

  on_post_image(ws, uuid, m) { this.send(ws, { t: "post_image", id: Number(m.id) || 0, image: null }); }

  on_like(ws, uuid, m) { this.send(ws, { t: "like", id: Number(m.id) || 0, likes: 0, liked: false }); }

  on_post_del(ws, uuid, m) { this.send(ws, { t: "post_del", id: Number(m.id) || 0 }); }

  // ---- Banque -------------------------------------------------------------------------------

  on_pay(ws, uuid, m) {
    const ref = typeof m.ref === "string" ? m.ref : null;
    const fail = (msg) => this.send(ws, { t: "error", msg, ref: "pay", op: ref });
    const amount = typeof m.amount === "number" ? m.amount : NaN;
    const to = this.target(m);
    if (!to) return fail("Ce numéro n'existe pas");
    if (to.uuid === uuid) return fail("Impossible de se payer soi-même");
    if (!Number.isSafeInteger(amount) || amount <= 0 || amount > MAX_AMOUNT) return fail("Montant invalide");
    if (this.blocked(uuid, to.uuid)) return fail("Virement impossible vers ce joueur");
    if (!this.canTalk(uuid, to.uuid)) return fail("Tu ne peux envoyer de l'argent qu'à tes amis");
    if (!this.talk(to.uuid, uuid, this.priv(to.uuid).money)) return fail(to.name + " ne reçoit pas de virements en ce moment");
    // Limites anti-abus (ignorées pour un rejeu idempotent) : 12 virements par minute, 200 par jour.
    const dupe = ref && this.sql.exec("SELECT 1 FROM txs WHERE src = ? AND ref = ?", uuid, ref).toArray().length;
    if (!dupe) {
      const now = Date.now();
      const perMin = this.sql.exec("SELECT COUNT(*) AS n FROM txs WHERE src = ? AND ts > ?", uuid, now - 60_000).one().n;
      const perDay = this.sql.exec("SELECT COUNT(*) AS n FROM txs WHERE src = ? AND ts > ?", uuid, now - 86400_000).one().n;
      if (perMin >= 12) return fail("Doucement ! Trop de virements d'un coup, réessaie dans une minute");
      if (perDay >= 200) return fail("Limite de 200 virements par jour atteinte");
    }
    const r = this.transfer({ src: uuid, dst: to.uuid, amount, memo: m.memo, kind: "pay", ref });
    if (r.err) return fail(r.err);
    const memo = r.tx.memo;
    this.send(ws, { t: "bank", me: this.me(uuid), txs: this.txs(uuid), sent: { amount, memo, to: this.pub(to, uuid), op: ref, id: r.tx.id, dup: r.dup } });
    if (r.dup) return;
    const from = this.user(uuid);
    this.sendTo(to.uuid, { t: "bank", me: this.me(to.uuid), txs: this.txs(to.uuid), received: { amount, memo, from: this.pub(from, to.uuid), id: r.tx.id } });
  }

  on_daily(ws, uuid) {
    const now = Date.now();
    // Réservation atomique du bonus : un double clic ou deux PC en même temps n'en donnent qu'un.
    const day = Math.floor(now / 3600_000);
    const ok = this.sql.exec("UPDATE users SET daily = ? WHERE uuid = ? AND daily < ?", now, uuid, now - 20 * 3600 * 1000).rowsWritten === 1;
    if (!ok) return this.send(ws, { t: "error", msg: "Bonus déjà récupéré aujourd'hui", ref: "daily" });
    this.transfer({ src: null, dst: uuid, amount: DAILY_BONUS, memo: "Bonus quotidien", kind: "daily", ref: "daily:" + day });
    this.send(ws, { t: "bank", me: this.me(uuid), txs: this.txs(uuid) });
  }

  on_bank_audit(ws, uuid) { this.send(ws, { t: "bank_audit", ...this.audit(uuid) }); }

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

  /** Raison si `to` n'accepte pas d'appel de `uuid` (blocage, réglages de confidentialité), sinon null. */
  callRefusal(uuid, to, video) {
    if (this.blocked(uuid, to.uuid)) return to.name + " n'est pas disponible";
    if (!this.canTalk(uuid, to.uuid)) return "Tu ne peux appeler que tes amis. Envoie d'abord une demande d'ami à " + to.name + ".";
    const p = this.priv(to.uuid);
    if (this.talk(to.uuid, uuid, video ? p.video : p.calls)) return null;
    return to.name + " n'accepte pas " + (video ? "les appels vidéo" : "les appels") + " en ce moment";
  }

  missedText(to, why) {
    return why === "offline" ? to.name + " n'est pas connecté" : to.name + " est déjà en ligne";
  }

  on_call(ws, uuid, m) {
    const to = this.byNumber(m.to);
    if (!to) return this.send(ws, { t: "call_end", reason: "Numéro inconnu" });
    if (to.uuid === uuid) return this.send(ws, { t: "call_end", reason: "Tu ne peux pas t'appeler toi-même" });
    const refused = this.callRefusal(uuid, to, !!m.video);
    if (refused) return this.send(ws, { t: "call_end", reason: refused });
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
    const refused = this.callRefusal(uuid, to, !!this.room(act.room).video);
    if (refused) return this.send(ws, { t: "error", msg: refused });
    // Appel de groupe : le nouveau doit être ami avec chacun des participants.
    const strangers = this.strangers([...this.membersOf(act.room).map(x => x.uuid), to.uuid]);
    if (strangers) return this.send(ws, { t: "error", msg: strangers + " : dans un appel de groupe, tout le monde doit être ami" });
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
    const strangers = this.strangers([...new Set([...this.membersOf(act.room), ...others].map(x => x.uuid))]);
    if (strangers) return this.send(ws, { t: "error", msg: strangers + " : impossible de fusionner les appels" });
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
    if (others.length !== 1 || others[0].state !== "active" || !this.canTalk(uuid, others[0].uuid)) return;
    const cands = m.cands.filter(x => typeof x === "string" && /^[0-9a-fA-F.:\[\]]{3,60}:[0-9]{1,5}$/.test(x)).slice(0, 8);
    this.sendTo(others[0].uuid, { t: "p2p", id: act.room, cands });
  }

  // Trames binaires : [type (1 = audio, 2 = vidéo)] + données. À deux, relayées telles quelles ;
  // à plusieurs, marquées de l'emplacement de l'émetteur : [type + 2][emplacement] + données.
  relayFrame(ws, att, data) {
    if (!att.uuid) return;
    const bytes = new Uint8Array(data);
    if (bytes.length < 2 || bytes.length > 64_000) return;
    if (bytes[0] === FRAME_PARTY) return this.relayPartyFrame(att.uuid, bytes, data);
    if (bytes[0] !== FRAME_AUDIO && bytes[0] !== FRAME_VIDEO) return;
    if (!this.allowFrame(att.uuid, bytes.length)) return;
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

  /** Son du PC de l'hôte d'une écoute partagée (Opus) : seulement de l'hôte vers les membres « in » de son écoute
   *  (tous amis réciproques de l'hôte, vérifié à l'invitation et au retrait d'un ami). */
  relayPartyFrame(uuid, bytes, data) {
    if (bytes.length > 16_000 || !this.allowFrame(uuid, bytes.length)) return;
    const p = this.partyOf(uuid);
    if (!p || p.host !== uuid) return;
    for (const o of this.partyMembers(p.id)) {
      if (o.uuid === uuid || o.state !== "in") continue;
      const peer = this.online.get(o.uuid);
      if (peer) { try { peer.send(data); } catch (_) {} }
    }
  }

  /** Quota par joueur sur les trames relayées (seau à jetons) : protège le relais d'un client défaillant ou abusif. */
  allowFrame(uuid, size) {
    if (!this.buckets) this.buckets = new Map();
    const now = Date.now();
    let b = this.buckets.get(uuid);
    if (!b) { b = { n: FRAME_BURST, bytes: BYTES_BURST, t: now }; this.buckets.set(uuid, b); }
    const dt = (now - b.t) / 1000;
    b.t = now;
    b.n = Math.min(FRAME_BURST, b.n + dt * FRAMES_PER_S);
    b.bytes = Math.min(BYTES_BURST, b.bytes + dt * BYTES_PER_S);
    if (b.n < 1 || b.bytes < size) return false;
    b.n -= 1;
    b.bytes -= size;
    if (this.buckets.size > 5000) this.buckets.clear();
    return true;
  }

  // ---- Messagerie vocale --------------------------------------------------------------------

  sendVoicemails(ws, uuid) {
    this.sql.exec("DELETE FROM voicemails WHERE ts < ?", Date.now() - 14 * 86400_000);
    const list = this.sql.exec("SELECT id, src, ts, secs FROM voicemails WHERE owner = ? ORDER BY id DESC", uuid).toArray()
      .map(v => ({ id: v.id, ts: v.ts, secs: v.secs, peer: this.pub(this.user(v.src), uuid) })).filter(v => v.peer);
    this.send(ws, { t: "voicemails", list });
  }

  on_voicemail(ws, uuid, m) {
    const to = this.byNumber(m.to);
    const data = typeof m.data === "string" ? m.data : "";
    const secs = Math.max(1, Math.min(30, Math.round(Number(m.secs) || 0)));
    if (!to || to.uuid === uuid || data.length < 100 || data.length > 700_000 || !/^[A-Za-z0-9+/=]+$/.test(data)) return;
    if (this.callRefusal(uuid, to, false)) return this.send(ws, { t: "error", msg: "Message vocal non distribué", ref: "voicemail" });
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

  // ---- Écoute en groupe -----------------------------------------------------------------------
  // Une « soirée » (parties) : un hôte choisit la musique, les invités (party_members, state invited / in)
  // la suivent en direct. Le relais transmet l'état de lecture, la pochette et, à la demande, le fichier audio
  // de l'hôte (par morceaux) — rien n'est conservé à part le dernier état.

  partyOf(uuid) {
    return this.sql.exec("SELECT p.* FROM parties p JOIN party_members m ON m.party = p.id WHERE m.uuid = ? AND m.state = 'in'", uuid).toArray()[0];
  }
  partyMembers(id) { return this.sql.exec("SELECT * FROM party_members WHERE party = ? ORDER BY ts", id).toArray(); }

  partyCast(id, obj, except) {
    for (const m of this.partyMembers(id)) if (m.state === "in" && m.uuid !== except) this.sendTo(m.uuid, obj);
  }

  partySnapshot(id) {
    const p = this.sql.exec("SELECT * FROM parties WHERE id = ?", id).toArray()[0];
    if (!p) return;
    this.sql.exec("DELETE FROM party_members WHERE party = ? AND state = 'invited' AND ts < ?", id, Date.now() - 5 * 60_000);
    const ms = this.partyMembers(id);
    const members = ms.map(m => ({ ...this.pub(this.user(m.uuid)), state: m.state })).filter(m => m.uuid);
    this.partyCast(id, { t: "party", id, host: p.host, members });
  }

  partyLeave(uuid, why) {
    const p = this.partyOf(uuid);
    if (!p) return;
    if (p.host === uuid) {
      const name = (this.user(uuid) || {}).name || "L'hôte";
      for (const m of this.partyMembers(p.id)) {
        if (m.uuid !== uuid && m.state === "in") this.sendTo(m.uuid, { t: "party_end", id: p.id, reason: name + " a arrêté l'écoute" });
        if (m.state === "invited") this.sendTo(m.uuid, { t: "party_uninvite", id: p.id });
      }
      this.sendTo(uuid, { t: "party_end", id: p.id, reason: null });
      this.sql.exec("DELETE FROM party_members WHERE party = ?", p.id);
      this.sql.exec("DELETE FROM parties WHERE id = ?", p.id);
      return;
    }
    this.sql.exec("DELETE FROM party_members WHERE party = ? AND uuid = ?", p.id, uuid);
    this.sendTo(uuid, { t: "party_end", id: p.id, reason: null });
    this.partySnapshot(p.id);
  }

  on_party_new(ws, uuid) {
    this.partyLeave(uuid);
    const id = randomHex(8);
    this.sql.exec("INSERT INTO parties (id, host, state, cover, ts) VALUES (?, ?, NULL, NULL, ?)", id, uuid, Date.now());
    this.sql.exec("INSERT INTO party_members (party, uuid, state, inviter, ts) VALUES (?, ?, 'in', NULL, ?)", id, uuid, Date.now());
    this.partySnapshot(id);
  }

  on_party_invite(ws, uuid, m) {
    const p = this.partyOf(uuid);
    const to = this.byNumber(m.to);
    if (!p || !to || to.uuid === uuid) return;
    if (!this.online.has(to.uuid)) return this.send(ws, { t: "error", msg: to.name + " n'est pas connecté", ref: "party" });
    if (!this.canTalk(uuid, to.uuid) || !this.canTalk(p.host, to.uuid)) {
      return this.send(ws, { t: "error", msg: "Tu ne peux inviter que des amis (de toi et de l'hôte)", ref: "party" });
    }
    const cur = this.sql.exec("SELECT state FROM party_members WHERE party = ? AND uuid = ?", p.id, to.uuid).toArray()[0];
    if (cur && cur.state === "in") return;
    if (this.partyMembers(p.id).length >= 12) return this.send(ws, { t: "error", msg: "12 personnes au maximum", ref: "party" });
    this.sql.exec("INSERT OR REPLACE INTO party_members (party, uuid, state, inviter, ts) VALUES (?, ?, 'invited', ?, ?)", p.id, to.uuid, uuid, Date.now());
    let title = null;
    try { title = p.state ? JSON.parse(p.state).title || null : null; } catch (_) {}
    this.sendTo(to.uuid, { t: "party_invite", id: p.id, peer: this.pub(this.user(uuid)), host: this.pub(this.user(p.host)), title });
    this.partySnapshot(p.id);
  }

  on_party_join(ws, uuid, m) {
    const id = String(m.id || "");
    const inv = this.sql.exec("SELECT * FROM party_members WHERE party = ? AND uuid = ? AND state = 'invited'", id, uuid).toArray()[0];
    const p = this.sql.exec("SELECT * FROM parties WHERE id = ?", id).toArray()[0];
    if (!inv || !p) return this.send(ws, { t: "party_end", id, reason: "Cette écoute est terminée" });
    const cur = this.partyOf(uuid);
    if (cur && cur.id !== id) this.partyLeave(uuid);
    this.sql.exec("UPDATE party_members SET state = 'in', ts = ? WHERE party = ? AND uuid = ?", Date.now(), id, uuid);
    this.partySnapshot(id);
    if (p.state) this.send(ws, { t: "party_sync", id, s: JSON.parse(p.state) });
    if (p.cover) this.send(ws, { t: "party_cover", id, data: p.cover });
    const name = (this.user(uuid) || {}).name;
    this.partyCast(id, { t: "party_joined", id, name }, uuid);
  }

  on_party_decline(ws, uuid, m) {
    const id = String(m.id || "");
    this.sql.exec("DELETE FROM party_members WHERE party = ? AND uuid = ? AND state = 'invited'", id, uuid);
    this.partySnapshot(id);
  }

  on_party_leave(ws, uuid) { this.partyLeave(uuid); }

  on_party_set(ws, uuid, m) {
    const p = this.partyOf(uuid);
    if (!p || p.host !== uuid || !m.s || typeof m.s !== "object") return;
    const json = JSON.stringify(m.s);
    if (json.length > 4000) return;
    this.sql.exec("UPDATE parties SET state = ?, ts = ? WHERE id = ?", json, Date.now(), p.id);
    this.partyCast(p.id, { t: "party_sync", id: p.id, s: m.s }, uuid);
  }

  on_party_cover(ws, uuid, m) {
    const p = this.partyOf(uuid);
    if (!p || p.host !== uuid) return;
    const data = typeof m.data === "string" && m.data.length <= MAX_IMAGE && /^[A-Za-z0-9+/=]*$/.test(m.data) ? m.data : null;
    this.sql.exec("UPDATE parties SET cover = ? WHERE id = ?", data, p.id);
    this.partyCast(p.id, { t: "party_cover", id: p.id, data }, uuid);
  }

  // Un invité n'a pas le fichier joué par l'hôte : il le lui demande.
  on_party_need(ws, uuid, m) {
    const p = this.partyOf(uuid);
    if (!p || p.host === uuid || typeof m.sha !== "string" || !/^[0-9a-f]{40}$/.test(m.sha)) return;
    this.sendTo(p.host, { t: "party_need", sha: m.sha, from: uuid });
  }

  // Morceau du fichier audio, de l'hôte vers un invité.
  on_party_file(ws, uuid, m) {
    const p = this.partyOf(uuid);
    if (!p || p.host !== uuid || typeof m.to !== "string") return;
    const to = this.sql.exec("SELECT 1 FROM party_members WHERE party = ? AND uuid = ? AND state = 'in'", p.id, m.to).toArray()[0];
    const i = Number(m.i), n = Number(m.n);
    if (!to || !(n >= 1 && n <= 200 && i >= 0 && i < n) || typeof m.sha !== "string" || !/^[0-9a-f]{40}$/.test(m.sha)) return;
    if (typeof m.data !== "string" || m.data.length > 300_000 || !/^[A-Za-z0-9+/=]*$/.test(m.data)) return;
    const ext = /^[a-z0-9]{1,5}$/.test(String(m.ext || "")) ? m.ext : "bin";
    this.sendTo(m.to, { t: "party_file", sha: m.sha, i, n, ext, data: m.data });
  }

  // Un invité dit à l'hôte s'il entend vraiment la musique (sinon pourquoi) : affiché dans la liste des participants.
  on_party_status(ws, uuid, m) {
    const p = this.partyOf(uuid);
    if (!p || p.host === uuid || !m.st || typeof m.st !== "object") return;
    if (!this.rate(uuid, "pst", 1, 20, 10_000)) return;
    const c = String(m.st.c || "");
    if (!["play", "dl", "err", "mute", "noout", "wait"].includes(c)) return;
    const pc = Math.max(0, Math.min(100, Math.round(Number(m.st.p) || 0)));
    this.sendTo(p.host, { t: "party_status", id: p.id, from: uuid, st: { c, p: pc } });
  }

  on_party_react(ws, uuid, m) {
    const p = this.partyOf(uuid);
    if (!p || !["heart", "star", "music", "fire"].includes(m.e)) return;
    this.partyCast(p.id, { t: "party_react", id: p.id, e: m.e, name: (this.user(uuid) || {}).name }, uuid);
  }

  // Horloge du relais : sert aux invités à se caler précisément sur l'hôte.
  on_party_clock(ws, uuid, m) { this.send(ws, { t: "party_clock", c: Number(m.c) || 0, s: Date.now() }); }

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

/** Motif de virement : texte simple, sans caractères de contrôle, 60 caractères au plus. */
function cleanMemo(s) {
  return String(s || "").replace(/[\u0000-\u001f\u007f\u2028\u2029]/g, " ").replace(/\s+/g, " ").trim().slice(0, 60);
}

function normNumber(n) {
  return String(n || "").replace(/[^0-9]/g, "").slice(0, 10);
}
