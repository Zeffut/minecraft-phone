// Faux joueur « Steve » pour tester le mod contre le relais local :
//   node test/bot.mjs ws://127.0.0.1:8787/ws image.jpg
// Répond aux SMS, publie une photo, envoie de l'argent, décroche les appels (voix + image de test).
import WebSocket from "ws";
import fs from "fs";
import dgram from "dgram";
import crypto from "crypto";

const url = process.argv[2] || "ws://127.0.0.1:8787/ws";
const jpg = process.argv[3] ? fs.readFileSync(process.argv[3]) : null;
const ws = new WebSocket(url);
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
      Buffer.concat([d.update(msg.subarray(12, msg.length - 16)), d.final()]);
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

ws.on("message", (d, bin) => {
  if (bin) return;
  const m = JSON.parse(d.toString());
  if (m.t === "challenge") send({ t: "auth", name: "Steve", uuid: "5".repeat(32) });
  if (m.t === "auth_ok") {
    me = m.me;
    fs.writeFileSync("/tmp/bot-number.txt", me.number);
    console.log("[bot] connecté, numéro", me.number);
    if (jpg) send({ t: "post", text: "Coucher de soleil sur ma base 🌅 #minecraft", image: jpg.toString("base64") });
  }
  if (m.t === "sms" && me && m.msg.src !== me.number) {
    console.log("[bot] SMS reçu :", m.msg.body);
    const from = m.msg.src;
    setTimeout(() => send({ t: "sms", to: from, body: "Bien reçu « " + m.msg.body + " » ! On se retrouve au village ?" }), 400);
    if (/argent|thune|ém/i.test(m.msg.body)) setTimeout(() => send({ t: "pay", to: from, amount: 42, memo: "Pour le pain" }), 800);
    if (/fiche/i.test(m.msg.body)) setTimeout(() => send({ t: "share", to: from }), 600);
    if (/appelle|facetime/i.test(m.msg.body)) setTimeout(() => send({ t: "call", to: from, video: /facetime/i.test(m.msg.body) }), 1200);
    send({ t: "contact_set", number: from, name: "Mon pote" });
  }
  if (m.t === "ring") { console.log("[bot] ça sonne, je décroche"); call = m.id; setTimeout(() => send({ t: "answer", id: m.id }), 600); }
  if (m.t === "call_active") {
    console.log("[bot] appel actif", m.key ? "(clé directe reçue)" : "");
    if (m.key) udpOpen(m.key);
    let phase = 0;
    timer = setInterval(() => {
      const a = Buffer.alloc(641); a[0] = 1;
      for (let i = 0; i < 640; i++) { const s = Math.round(Math.sin(phase++ * 2 * Math.PI * 440 / 16000) * 4000); a[i + 1] = ulaw(s); }
      media(a);
      if (jpg && phase % 3200 < 640) media(Buffer.concat([Buffer.from([2]), jpg]));
    }, 40);
  }
  if (m.t === "call_end") {
    console.log("[bot] fin d'appel :", m.reason, peerAddr ? "(était en direct)" : "");
    clearInterval(timer);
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
