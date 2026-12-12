// Faux joueur (« Steve » par défaut) pour tester le mod contre le relais local :
//   node test/bot.mjs ws://127.0.0.1:8787/ws image.jpg [nom] [chiffre de l'uuid] [fichier du numéro] [fréquence de la voix]
// Répond aux SMS, publie une photo, envoie de l'argent, décroche les appels (voix + image de test).
import WebSocket from "ws";
import fs from "fs";
import dgram from "dgram";
import crypto from "crypto";

const url = process.argv[2] || "ws://127.0.0.1:8787/ws";
const jpg = process.argv[3] ? fs.readFileSync(process.argv[3]) : null;
const NAME = process.argv[4] || "Steve", UUID_CHAR = process.argv[5] || "5";
const NUMBER_FILE = process.argv[6] || "/tmp/bot-number.txt", FREQ = Number(process.argv[7] || 440);
const ws = new WebSocket(url);
let declineNext = false, active = null;
const send = o => ws.send(JSON.stringify(o));
let me = null, call = null, timer = null;

// Appel direct (pair-à-pair) : même format que DirectLink côté mod. iv(12) + AES-128-GCM(données) + tag(16).
let udp = null, key = null, peerAddr = null, frameId = 0;
function udpSend(plain, to) {
  const iv = crypto.randomBytes(12);
  const c = crypto.createCipheriv("aes-128-gcm", key, iv);
  const enc = Buffer.concat([c.update(plain), c.final(), c.getAuthTag()]);
  udp.send(Buffer.concat([iv, enc]), to.port, to.address);
}
function udpOpen(hexKey) {
  key = Buffer.from(hexKey, "hex");
  udp = dgram.createSocket("udp4");
  udp.on("message", (msg, rinfo) => {
    try {
      const d = crypto.createDecipheriv("aes-128-gcm", key, msg.subarray(0, 12));
      d.setAuthTag(msg.subarray(msg.length - 16));
      const plain = Buffer.concat([d.update(msg.subarray(12, msg.length - 16)), d.final()]);
      if (plain.length > 5) onUdpFragment(plain);
      if (!peerAddr) console.log("[bot] liaison directe établie avec", rinfo.address + ":" + rinfo.port);
      peerAddr = rinfo;
      udpSend(Buffer.from([0]), rinfo);
    } catch (_) {}
  });
  udp.bind(0, "127.0.0.1", () => send({ t: "p2p", cands: ["127.0.0.1:" + udp.address().port] }));
}
// Trame [type][données] : en direct si la liaison est établie, sinon par le relais.
function media(frame) {
  if (!peerAddr) return ws.send(frame);
  const payload = frame.subarray(1), count = Math.max(1, Math.ceil(payload.length / 1100));
  frameId = (frameId + 1) & 0xffff;
  for (let i = 0; i < count; i++) {
    const h = Buffer.from([frame[0], frameId >> 8, frameId & 255, i, count]);
    udpSend(Buffer.concat([h, payload.subarray(i * 1100, (i + 1) * 1100)]), peerAddr);
  }
}

// Vidéo H.264 (≥ 0.13) : le bot dit qu'il sait la lire et renvoie au joueur ses propres images (écho),
// ce qui vérifie toute la chaîne encodage → transport → décodage → affichage.
const frags = new Map();
function onUdpFragment(p) {
  const type = p[0], id = (p[1] << 8) | p[2], idx = p[3], count = p[4];
  if (type !== 2) return;
  let f = frags.get(id);
  if (!f) { f = { n: 0, parts: new Array(count) }; frags.set(id, f); if (frags.size > 64) frags.delete(frags.keys().next().value); }
  if (!f.parts[idx]) { f.parts[idx] = p.subarray(5); f.n++; }
  if (f.n === count) { frags.delete(id); onVideo(Buffer.concat(f.parts)); }
}
function onVideo(v) {
  if (v.length >= 2 && v[0] === 0 && v[1] === 0x48) { if (!helloSent++) console.log("[bot] le joueur sait lire le H.264"); }
  else if (v[0] === 1) media(Buffer.concat([Buffer.from([2]), v]));
}
let helloSent = 0;
ws.on("message", (d, bin) => {
  if (bin) {
    if (NAME !== "Steve" || d.length < 2) return;
    if (d[0] === 2) onVideo(d.subarray(1));
    else if (d[0] === 4) onVideo(d.subarray(2));
    return;
  }
  const m = JSON.parse(d.toString());
  if (m.t === "challenge") send({ t: "auth", name: NAME, uuid: UUID_CHAR.repeat(32) });
  if (m.t === "auth_ok") {
    me = m.me;
    fs.writeFileSync(NUMBER_FILE, me.number);
    console.log("[bot] connecté, numéro", me.number);
    if (jpg && NAME === "Steve") send({ t: "post", text: "Coucher de soleil sur ma base 🌅 #minecraft", image: jpg.toString("base64") });
  }
  // 0.13 : messages de groupe, photos, réactions, accusés de lecture, « en train d'écrire ».
  if (m.t === "sms" && me && m.msg.src !== me.number && m.msg.grp && m.peer && (m.peer.name === "Steve" || m.peer.name === "Alex")) return;
  if (m.t === "sms" && me && m.msg.src !== me.number && m.msg.grp) {
    const grp = m.msg.grp;
    console.log("[bot] message de groupe :", m.msg.body);
    if (NAME === "Steve") {
      send({ t: "typing", grp, on: true });
      setTimeout(() => send({ t: "gsms", grp, body: "Trop bien ce groupe ! On construit quoi ?" }), 1500);
      if (/photo/i.test(m.msg.body) && jpg) setTimeout(() => send({ t: "gsms", grp, media: jpg.toString("base64"), mw: 640, mh: 360 }), 2200);
    } else {
      setTimeout(() => send({ t: "react", id: m.msg.gid || m.msg.id, emoji: "haha" }), 700);
      setTimeout(() => send({ t: "typing", grp, on: true }), 2600);
      setTimeout(() => send({ t: "gsms", grp, body: "Une ferme à villageois 😄" }), 4200);
    }
    return;
  }
  if (m.t === "sms" && me && m.msg.src !== me.number && m.msg.media) {
    console.log("[bot] photo reçue", m.msg.media);
    send({ t: "media_get", id: m.msg.media });
    send({ t: "read", peer: m.msg.src, upTo: m.msg.id });
    setTimeout(() => send({ t: "react", id: m.msg.id, emoji: "heart" }), 900);
    return;
  }
  if (m.t === "media" && m.data) console.log("[bot] photo téléchargée", m.id, m.data.length, "car. base64");
  if (m.t === "sms" && me && m.msg.src !== me.number && /photo|réagis/i.test(m.msg.body)) {
    const from = m.msg.src;
    send({ t: "read", peer: from, upTo: m.msg.id });
    if (/réagis/i.test(m.msg.body)) setTimeout(() => send({ t: "react", id: m.msg.id, emoji: "like" }), 500);
    setTimeout(() => send({ t: "typing", to: from, on: true }), 600);
    setTimeout(() => send({ t: "sms", to: from, body: "Regarde ce que j'ai construit !" }), 2600);
    if (/photo/i.test(m.msg.body) && jpg) setTimeout(() => send({ t: "sms", to: from, media: jpg.toString("base64"), mw: 640, mh: 360 }), 3200);
    return;
  }
  if (m.t === "sms" && me && m.msg.src !== me.number) {
    console.log("[bot] SMS reçu :", m.msg.body);
    const from = m.msg.src;
    send({ t: "read", peer: from, upTo: m.msg.id });
    setTimeout(() => send({ t: "sms", to: from, body: "Bien reçu « " + m.msg.body + " » ! On se retrouve au village ?" }), 400);
    if (/argent|thune|ém/i.test(m.msg.body)) setTimeout(() => send({ t: "pay", to: from, amount: 42, memo: "Pour le pain" }), 800);
    if (/fiche/i.test(m.msg.body)) setTimeout(() => send({ t: "share", to: from }), 600);
    if (/appelle|facetime/i.test(m.msg.body)) setTimeout(() => send({ t: "call", to: from, video: /facetime/i.test(m.msg.body) }), 1200);
    send({ t: "contact_set", number: from, name: "Mon pote" });
  }
  if (m.t === "sms" && me && m.msg.src !== me.number) {
    const from = m.msg.src;
    if (/refuse/i.test(m.msg.body)) declineNext = true;
    if (/laisse.*message/i.test(m.msg.body)) setTimeout(() => {
      // Message vocal de 3 s (bip), µ-law 16 kHz en base64.
      const a = Buffer.alloc(16000 * 3);
      for (let i = 0; i < a.length; i++) a[i] = ulaw(Math.round(Math.sin(i * 2 * Math.PI * FREQ / 16000) * 3000 * (i % 8000 < 6000 ? 1 : 0)));
      send({ t: "voicemail", to: from, secs: 3, data: a.toString("base64") });
    }, 500);
  }
  if (m.t === "call_state") {
    if (m.me === "ringing" && call !== m.id) {
      call = m.id;
      if (declineNext) { declineNext = false; console.log("[bot] je refuse l'appel"); setTimeout(() => send({ t: "hangup", id: m.id }), 600); }
      else { console.log("[bot] ça sonne, je décroche"); setTimeout(() => send({ t: "answer", id: m.id }), 600); }
    }
    const others = m.members.filter(x => x.slot !== m.slot);
    // Plus de vrai joueur dans l'appel : le bot raccroche aussi.
    if (m.me !== "ringing" && others.every(x => x.name === "Steve" || x.name === "Alex")) { send({ t: "hangup", id: m.id }); return; }
    const talking = m.me === "active" && others.some(x => x.state === "active");
    if (talking && active !== m.id) {
      active = m.id;
      console.log("[bot] appel actif avec", others.map(x => x.name).join(", "));
      clearInterval(timer);
      let phase = 0;
      timer = setInterval(() => {
        const a = Buffer.alloc(641); a[0] = 1;
        for (let i = 0; i < 640; i++) { const s = Math.round(Math.sin(phase++ * 2 * Math.PI * FREQ / 16000) * 4000); a[i + 1] = ulaw(s); }
        media(a);
        if (NAME === "Steve") { if (phase % 32000 < 640) media(Buffer.from([2, 0, 0x48, 1])); } // « je lis le H.264 » (écho)
        else if (jpg && phase % 3200 < 640) media(Buffer.concat([Buffer.from([2]), jpg])); // Alex : ancienne version (JPEG)
      }, 40);
    }
    // Liaison directe seulement à deux.
    if (talking && others.length === 1 && m.key && !udp) udpOpen(m.key);
    if (others.length > 1 && udp) { udp.close(); udp = null; peerAddr = null; console.log("[bot] appel de groupe : retour au relais"); }
  }
  if (m.t === "call_missed") console.log("[bot] appel manqué :", m.reason);
  if (m.t === "call_end") {
    console.log("[bot] fin d'appel :", m.reason, peerAddr ? "(était en direct)" : "");
    if (m.id === active) { clearInterval(timer); active = null; }
    if (udp) { udp.close(); udp = null; peerAddr = null; }
  }
  if (m.t === "bank" && m.received) console.log("[bot] virement reçu", m.received.amount);
});
ws.on("close", () => process.exit(0));

function ulaw(sample) {
  let sign = (sample >> 8) & 0x80;
  if (sign) sample = -sample;
  if (sample > 32635) sample = 32635;
  sample += 0x84;
  let exponent = 7;
  for (let mask = 0x4000; (sample & mask) === 0 && exponent > 0; mask >>= 1) exponent--;
  const mantissa = (sample >> (exponent + 3)) & 0x0f;
  return ~(sign | (exponent << 4) | mantissa) & 0xff;
}
