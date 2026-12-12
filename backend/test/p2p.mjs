// Test de la messagerie pair-à-pair (0.14) côté relais : clés publiques, signalisation, tunnel de secours,
// copies chiffrées de bout en bout (boîte, 7 jours, effacées à l'accusé), groupes complets, Blocstagram neutralisé.
//   node test/p2p.mjs [url]   (wrangler dev --var ALLOW_OFFLINE:1)
// « Carol » joue une ancienne version (pas de clé publique) : elle ne doit jamais rien recevoir de nouveau d'obligatoire.
import WebSocket from "ws";
import crypto from "crypto";

const URL_ = process.argv[2] || "ws://127.0.0.1:8787/ws";
const sleep = ms => new Promise(r => setTimeout(r, ms));
const rnd = () => Math.random().toString(16).slice(2, 10);
const pk = () => crypto.generateKeyPairSync("x25519").publicKey.export({ format: "der", type: "spki" }).subarray(-32).toString("base64");

function client(name, uuid, key) {
  const ws = new WebSocket(URL_);
  const inbox = [];
  ws.on("message", (d, isBinary) => {
    if (isBinary) return;
    const m = JSON.parse(d.toString());
    inbox.push(m);
    if (m.t === "challenge") ws.send(JSON.stringify(key ? { t: "auth", name, uuid, p2p: 1, pk: key } : { t: "auth", name, uuid }));
  });
  const wait = async (t, pred = () => true) => {
    for (let i = 0; i < 100; i++) {
      const m = inbox.find(x => x.t === t && pred(x));
      if (m) { inbox.splice(inbox.indexOf(m), 1); return m; }
      await sleep(50);
    }
    throw new Error(name + " : pas de message " + t + " (reçus : " + inbox.map(x => x.t).join(",") + ")");
  };
  const none = async (t, pred = () => true, ms = 600) => { await sleep(ms); return !inbox.some(x => x.t === t && pred(x)); };
  const closed = new Promise(r => ws.on("close", r));
  return { ws, wait, none, send: o => ws.send(JSON.stringify(o)), inbox, close: async () => { ws.close(); await closed; await sleep(150); } };
}

const check = (c, msg) => { if (!c) throw new Error("ÉCHEC : " + msg); console.log("ok -", msg); };
const tag = rnd();
const uid = ch => tag.padEnd(32, ch).slice(0, 32);
const keyA = pk(), keyB = pk();
let a = client("Ana" + tag.slice(0, 4), uid("a"), keyA);
let b = client("Ben" + tag.slice(0, 4), uid("b"), keyB);
const c = client("Carol" + tag.slice(0, 4), uid("c"));          // ancienne version
const e = client("Eve" + tag.slice(0, 4), uid("e"), pk());       // pas amie
const okA = await a.wait("auth_ok"), okB = await b.wait("auth_ok"), okC = await c.wait("auth_ok"), okE = await e.wait("auth_ok");
check(okA.features.includes("p2p") && okA.features.includes("box") && okA.features.includes("groupx"), "auth_ok annonce p2p, box, groupx");
const stC = await c.wait("state");
check(Array.isArray(stC.posts) && stC.posts.length === 0, "state : posts toujours présent, vide (Blocstagram supprimé)");
const A = okA.me.number, B = okB.me.number, C = okC.me.number, E = okE.me.number;
for (const [x, y, ux, uy] of [[a, b, okA.me.uuid, okB.me.uuid], [a, c, okA.me.uuid, okC.me.uuid]]) {
  x.send({ t: "friend_req", uuid: uy }); await sleep(200); y.send({ t: "friend_accept", uuid: ux }); await sleep(200);
}
let soc = await a.wait("social", s => s.friends.length === 2);
check(soc.friends.find(f => f.number === B).pk === keyB, "liste d'amis : clé publique de Ben (client 0.14)");
check(!("pk" in soc.friends.find(f => f.number === C)), "liste d'amis : pas de clé pour Carol (ancienne version)");

// ---- Signalisation ----
a.send({ t: "dsig", to: B, d: { k: "offer", sid: "s1", cands: ["127.0.0.1:5000"] } });
const sig = await b.wait("dsig");
check(sig.from === A && sig.d.k === "offer" && sig.d.cands[0] === "127.0.0.1:5000", "dsig transmis entre amis");
a.send({ t: "dsig", to: E, d: { k: "offer", sid: "s2" } });
const errE = await a.wait("error", x => x.ref === "dsig");
check(errE.notFriend === true, "dsig refusé vers une non-amie (notFriend)");
check(await e.none("dsig"), "la non-amie ne reçoit rien");
a.send({ t: "dsig", to: B, d: { k: "x", pad: "y".repeat(3000) } });
check(await b.none("dsig"), "signalisation trop grosse ignorée");

// ---- Retour d'un ami attendu : prévenu par « here » ----
await b.close();
a.send({ t: "dsig", to: B, d: { k: "offer", sid: "s4" } });
check((await a.wait("dsig", x => x.d.k === "off")).from === B, "destinataire absent : réponse off");
b = client("Ben" + tag.slice(0, 4), uid("b"), keyB);
await b.wait("auth_ok");
check((await a.wait("dsig", x => x.d.k === "here")).from === B, "au retour de Ben, Ana est prévenue (here)");

// ---- Tunnel de secours (sans stockage) ----
a.send({ t: "tun", to: B, b: "QUJDRA==" });
check((await b.wait("tun")).b === "QUJDRA==", "tunnel : trame relayée entre amis");
a.send({ t: "tun", to: E, b: "QUJDRA==" });
await a.wait("tun_off");
check(await e.none("tun"), "tunnel refusé vers une non-amie");

// ---- Boîte : destinataire connecté ----
const blob = crypto.randomBytes(120).toString("base64");
a.send({ t: "box_put", to: B, mid: "m1" + tag, c: blob });
await a.wait("box_ok", x => x.mid === "m1" + tag);
const box1 = await b.wait("box");
check(box1.items.length === 1 && box1.items[0].c === blob && box1.items[0].from === A, "copie chiffrée remise tout de suite, octets intacts");
b.send({ t: "box_ack", ids: [box1.items[0].id] });
check((await a.wait("box_done")).mids[0] === "m1" + tag, "accusé : l'expéditeur est prévenu (box_done)");
b.send({ t: "box_ack", ids: [box1.items[0].id] });
check(await a.none("box_done"), "accusé en double sans effet");
a.send({ t: "box_put", to: E, mid: "m2" + tag, c: blob });
check((await a.wait("error", x => x.ref === "sms")).notFriend === true, "copie refusée vers une non-amie");
a.send({ t: "box_put", to: B, mid: "m3" + tag, c: "x".repeat(20000) });
await a.wait("error", x => x.ref === "box");
check(true, "copie trop grosse refusée (texte seulement, jamais de photo)");

// ---- Boîte : destinataire hors ligne, expéditeur parti avant son retour ----
await b.close();
a.send({ t: "box_put", to: B, mid: "m4" + tag, c: blob });
await a.wait("box_ok", x => x.mid === "m4" + tag);
a.send({ t: "box_put", to: B, mid: "m4" + tag, c: blob });
await a.wait("box_ok", x => x.mid === "m4" + tag);
a.send({ t: "box_put", to: B, mid: "m5" + tag, c: blob });
await a.wait("box_ok", x => x.mid === "m5" + tag);
a.send({ t: "box_del", to: B, mids: ["m5" + tag] });   // m5 remis en direct entre-temps : copie retirée
await sleep(200);
await a.close();
b = client("Ben" + tag.slice(0, 4), uid("b"), keyB);
await b.wait("auth_ok");
const box2 = await b.wait("box");
check(box2.items.length === 1 && box2.items[0].mid === "m4" + tag, "au retour de Ben : une seule copie (doublon ignoré, copie retirée absente)");
b.send({ t: "box_ack", ids: box2.items.map(x => x.id) });
await sleep(300);
a = client("Ana" + tag.slice(0, 4), uid("a"), keyA);
await a.wait("auth_ok");
check((await a.wait("box_done")).mids.includes("m4" + tag), "au retour d'Ana : accusé de remise gardé pour elle (sans le texte)");

// ---- Purge des 7 jours ----
await b.close();
a.send({ t: "box_put", to: B, mid: "m6" + tag, c: blob });
await a.wait("box_ok", x => x.mid === "m6" + tag);
a.send({ t: "test_age", ms: 6 * 86400_000 });
check((await a.wait("test_aged")).left >= 1, "6 jours : la copie est encore là");
a.send({ t: "test_age", ms: 2 * 86400_000 });
const aged = await a.wait("test_aged");
check(aged.purged >= 1 && aged.left === 0, "plus de 7 jours : copie purgée");
b = client("Ben" + tag.slice(0, 4), uid("b"), keyB);
await b.wait("auth_ok"); await b.wait("state");
check(await b.none("box"), "Ben ne reçoit pas la copie expirée");

// ---- Clé changée : les amis connectés sont prévenus ----
await b.close();
const keyB2 = pk();
b = client("Ben" + tag.slice(0, 4), uid("b"), keyB2);
await b.wait("auth_ok");
check((await a.wait("pk", x => x.number === B)).pk === keyB2, "clé changée : notification pk aux amis connectés");

// ---- L'ancienne version garde son chemin (SMS relais) ----
a.send({ t: "sms", to: C, body: "Coucou Carol", local: 3 });
const smsC = await c.wait("sms");
check(smsC.msg.body === "Coucou Carol" && Object.keys(smsC.msg).sort().join() === "body,dst,id,src,ts", "SMS vers l'ancienne version au format d'avant");
const NEW = new Set(["dsig", "tun", "tun_off", "box", "box_ok", "box_done", "pk", "test_aged"]);
check(!c.inbox.some(x => NEW.has(x.t)), "l'ancienne version ne reçoit aucun type 0.14");

// ---- Groupes complets ----
a.send({ t: "group_new", members: [B], name: "Duo", ref: "r1" });
const made = await a.wait("group_made");
a.send({ t: "group_add", id: made.id, members: [C] });
const refused = await a.wait("error", x => x.ref === "group");
check(/ami/.test(refused.msg), "ajout refusé : Carol n'est pas amie avec Ben (" + refused.msg + ")");
b.send({ t: "friend_req", uuid: okC.me.uuid }); await sleep(200); c.send({ t: "friend_accept", uuid: okB.me.uuid }); await sleep(300);
a.send({ t: "group_add", id: made.id, members: [C] });
const g = await b.wait("group", x => x.group.id === made.id && x.added);
check(g.group.members.length === 3 && g.added[0] === C, "membre ajouté, tout le groupe est prévenu");
await c.wait("group", x => x.group.id === made.id);
a.send({ t: "group_add", id: made.id, members: [E] });
check(/amis/.test((await a.wait("error", x => x.ref === "group")).msg), "ajout d'une non-amie refusé");
b.send({ t: "group_kick", id: made.id, number: C });
const kicked = await c.wait("group_left", x => x.id === made.id);
check(kicked.kicked && kicked.by === B, "membre retiré : il est prévenu");
check((await a.wait("group", x => x.removed === C)).group.members.length === 2, "le groupe voit le retrait");

// ---- Plus amis : les copies en attente sont effacées ----
await b.close();
a.send({ t: "box_put", to: B, mid: "m7" + tag, c: blob });
await a.wait("box_ok", x => x.mid === "m7" + tag);
a.send({ t: "friend_del", uuid: okB.me.uuid });
await sleep(300);
b = client("Ben" + tag.slice(0, 4), uid("b"), keyB2);
await b.wait("auth_ok"); await b.wait("state");
check(await b.none("box"), "plus amis : la copie n'est jamais remise");
a.send({ t: "dsig", to: B, d: { k: "offer", sid: "s3" } });
check((await a.wait("error", x => x.ref === "dsig")).notFriend, "plus amis : plus de signalisation");

// ---- Blocstagram neutralisé ----
c.send({ t: "post", text: "Ma base", image: "AAAA" });
check(await a.none("post"), "publication ignorée (rien diffusé, rien stocké)");
c.send({ t: "feed" });
check((await c.wait("feed")).posts.length === 0, "fil vide");
c.send({ t: "post_image", id: 1 });
check((await c.wait("post_image")).image === null, "image de publication : null");
c.send({ t: "like", id: 1 });
check((await c.wait("like")).likes === 0, "j'aime : 0, sans effet");
c.send({ t: "post_del", id: 1 });
await c.wait("post_del");

console.log("\nTOUT EST OK");
for (const x of [a, b, c, e]) x.ws.close();
process.exit(0);
