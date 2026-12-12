// Test des messages enrichis (0.13) et de la rétrocompatibilité avec les anciennes versions du mod.
//   node test/messages.mjs [url]   (wrangler dev --var ALLOW_OFFLINE:1)
// « Carol » joue une ancienne version (0.12) : elle n'envoie que les anciens types et doit recevoir des
// messages au format d'avant (sms texte), sans jamais rien d'obligatoire en plus.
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
  const wait = async (t, pred = () => true) => {
    for (let i = 0; i < 100; i++) {
      const m = inbox.find(x => x.t === t && pred(x));
      if (m) { inbox.splice(inbox.indexOf(m), 1); return m; }
      await sleep(50);
    }
    throw new Error(name + " : pas de message " + t + " (reçus : " + inbox.map(x => x.t).join(",") + ")");
  };
  const none = async (t, ms = 600) => { await sleep(ms); return !inbox.some(x => x.t === t); };
  return { ws, wait, none, send: o => ws.send(JSON.stringify(o)), inbox };
}

const check = (c, msg) => { if (!c) throw new Error("ÉCHEC : " + msg); console.log("ok -", msg); };
const OLD_TYPES = new Set(["challenge", "auth_ok", "auth_err", "state", "sms", "contacts", "search", "nearby", "share", "shared", "lookup",
  "post", "feed", "post_image", "like", "post_del", "bank", "error", "kicked", "phones", "phone", "pong",
  "call_state", "call_end", "call_missed", "call_moved", "call_video", "p2p", "voicemails", "voicemail", "vm_sent", "vm_data"]);

const tag = rnd();
const a = client("Ana" + tag.slice(0, 4), tag.padEnd(32, "a").slice(0, 32));
const b = client("Ben" + tag.slice(0, 4), tag.padEnd(32, "b").slice(0, 32));
const c = client("Carol" + tag.slice(0, 4), tag.padEnd(32, "c").slice(0, 32)); // ancienne version
const okA = await a.wait("auth_ok"), okB = await b.wait("auth_ok"), okC = await c.wait("auth_ok");
check(Array.isArray(okA.features) && okA.features.includes("media"), "auth_ok annonce les fonctions : " + okA.features);
await a.wait("state"); await b.wait("state"); const stC = await c.wait("state");
check(Array.isArray(stC.messages) && Array.isArray(stC.contacts) && Array.isArray(stC.people), "state garde ses anciens champs");
const A = okA.me.number, B = okB.me.number, C = okC.me.number;
// Règle « amis seulement » : tout le monde est ami avec tout le monde avant de s'écrire.
const sleepF = ms => new Promise(r => setTimeout(r, ms));
for (const [x, y, ux, uy] of [[a, b, okA.me.uuid, okB.me.uuid], [a, c, okA.me.uuid, okC.me.uuid], [b, c, okB.me.uuid, okC.me.uuid]]) {
  x.send({ t: "friend_req", uuid: uy }); await sleepF(200); y.send({ t: "friend_accept", uuid: ux }); await sleepF(200);
}

// SMS simple : format inchangé (pas de champ en plus).
a.send({ t: "sms", to: B, body: "Salut", local: 7 });
const echo = await a.wait("sms");
const got = await b.wait("sms");
check(echo.local === 7 && got.msg.body === "Salut", "SMS simple + écho local");
check(Object.keys(got.msg).sort().join() === "body,dst,id,src,ts", "SMS simple au format 0.12 : " + Object.keys(got.msg));

// Photo : petit JPEG factice (base64 valide).
const jpeg = Buffer.alloc(3000, 7).toString("base64");
a.send({ t: "sms", to: B, media: jpeg, mw: 320, mh: 240, local: 8 });
const ph = await b.wait("sms");
check(ph.msg.media > 0 && ph.msg.body === "[Photo]", "photo : id média " + ph.msg.media + ", texte de repli " + ph.msg.body);
b.send({ t: "media_get", id: ph.msg.media });
const md = await b.wait("media");
check(md.data === jpeg && md.w === 320 && md.h === 240, "media_get renvoie la photo");
c.send({ t: "media_get", id: ph.msg.media }); // Carol n'est pas concernée
const mdc = await c.wait("media");
check(mdc.data === null, "photo refusée à un tiers");
a.send({ t: "sms", to: B, media: "!!!", local: 9 });
check((await a.wait("error")).msg === "Photo trop lourde", "photo invalide refusée");

// Photo vers une ancienne version : elle reçoit un SMS texte.
a.send({ t: "sms", to: C, media: jpeg, mw: 10, mh: 10 });
const old = await c.wait("sms");
check(old.msg.body === "[Photo]" && typeof old.msg.id === "number", "ancienne version : photo reçue en SMS « [Photo] »");

// Réactions.
b.send({ t: "react", id: got.msg.id, emoji: "heart" });
const ra = await a.wait("react"), rb = await b.wait("react");
check(ra.id === got.msg.id && ra.emoji === "heart" && ra.number === B && rb.emoji === "heart", "réaction relayée aux deux");
b.send({ t: "react", id: got.msg.id, emoji: "" });
check((await a.wait("react")).emoji === "", "réaction retirée");
b.send({ t: "react", id: got.msg.id, emoji: "haha" });
await a.wait("react"); await b.wait("react");
c.send({ t: "react", id: got.msg.id, emoji: "heart" });
check(await a.none("react"), "réaction d'un tiers ignorée");

// Lu / en train d'écrire.
b.send({ t: "read", peer: A, upTo: ph.msg.id });
const rd = await a.wait("read");
check(rd.by === B && rd.upTo === ph.msg.id, "accusé de lecture");
b.send({ t: "typing", to: A, on: true });
const ty = await a.wait("typing");
check(ty.from === B && ty.on === true, "en train d'écrire");

// Groupe : Ana, Ben et Carol (ancienne version).
const ref = rnd();
a.send({ t: "group_new", name: "La bande", members: [B, C], ref });
const made = await a.wait("group_made");
check(made.ref === ref && made.id, "groupe créé " + made.id);
const gA = await a.wait("group");
check(gA.group.members.length === 3 && gA.group.name === "La bande", "infos du groupe");
await b.wait("group");
a.send({ t: "gsms", grp: made.id, body: "Coucou la bande", local: 11 });
const gecho = await a.wait("sms", m => m.local === 11);
const gb = await b.wait("sms", m => m.msg.grp === made.id);
const gc = await c.wait("sms");
check(gecho.local === 11 && gecho.msg.grp === made.id && gecho.msg.gid > 0, "écho du message de groupe");
check(gb.msg.gid === gecho.msg.gid && gb.msg.body === "Coucou la bande", "Ben reçoit le message de groupe");
check(gc.msg.body === "Coucou la bande" && gc.msg.src === A && gc.msg.dst === C, "ancienne version : message de groupe reçu comme SMS d'Ana");
b.send({ t: "react", id: gb.msg.gid, emoji: "like" });
const gr = await c.wait("react").catch(() => null); // Carol l'ignore, mais ne plante pas : c'est un type inconnu pour elle
check(gr && gr.emoji === "like", "réaction de groupe diffusée (ignorée par l'ancienne version)");
await a.wait("react");
b.send({ t: "typing", grp: made.id, on: true });
check((await a.wait("typing")).grp === made.id, "en train d'écrire dans le groupe");
b.send({ t: "gsms", grp: made.id, media: jpeg, mw: 5, mh: 5 });
const gph = await a.wait("sms", m => m.msg.media);
a.send({ t: "media_get", id: gph.msg.media });
check((await a.wait("media")).data === jpeg, "photo de groupe lisible par un membre");
a.send({ t: "group_set", id: made.id, name: "Les copains" });
check((await b.wait("group", m => m.group.name === "Les copains")).by === A, "groupe renommé");
c.send({ t: "group_leave", id: made.id });
await c.wait("group_left");
check(!!(await a.wait("group", m => m.group.members.length === 2)), "départ d'un membre");
c.send({ t: "gsms", grp: made.id, body: "hop" });
check((await c.wait("error")).msg.includes("plus partie"), "ancien membre ne peut plus écrire");

// Resynchronisation : nouveaux champs présents.
a.send({ t: "sync" });
const st = await a.wait("state");
check(st.groups.some(g => g.id === made.id), "state : groupes");
check(st.messages.some(m => m.media) && st.messages.some(m => m.grp === made.id && m.gid), "state : photos et groupes dans les messages");
check(st.reactions.some(r => r.id === got.msg.id && r.emoji === "haha"), "state : réactions");
check(st.reads.some(r => r.by === B), "state : accusés de lecture");
const plain = st.messages.find(m => m.id === echo.msg.id);
check(Object.keys(plain).sort().join() === "body,dst,id,src,ts", "state : SMS simple au format 0.12");

// Carol (ancienne version) : tout ce qu'elle a reçu, les types inconnus sont ignorés par son client ; on vérifie qu'aucun
// message obligatoire n'a changé de forme pour elle.
const unknown = [...new Set(c.inbox.map(m => m.t).filter(t => !OLD_TYPES.has(t)))];
console.log("info - types nouveaux reçus par l'ancienne version (ignorés par son client) :", unknown.join(", ") || "aucun");
for (const x of [a, b, c]) x.ws.close();
console.log("TOUT EST OK");
process.exit(0);
