// Amis de démo pour les captures Modrinth : des bots qui parlent au VRAI relais (wrangler dev local).
// Ils deviennent amis entre eux, envoient une demande d'ami au vrai client, puis exécutent les ordres
// que le client de test dépose dans $SC/cmd-*.json ({bot, msg}) : SMS, réactions, virements…
// Ils répondent seuls aux appels et rejoignent les écoutes en groupe.  node tools/showcase/bots.mjs ws://127.0.0.1:8788/ws
import WebSocket from "ws";
import fs from "fs";
import crypto from "crypto";

const URL_ = process.argv[2] || "ws://127.0.0.1:8788/ws";
const SC = process.env.SC || "/tmp/sc";
const sleep = ms => new Promise(r => setTimeout(r, ms));
fs.mkdirSync(SC, { recursive: true });

// Noms = skins officiels du jeu (le client injecte la tête correspondante).
const NAMES = ["Alex", "Kai", "Noor", "Sunny", "Zuri", "Makena", "Efe", "Ari"];
const PENDING = ["Efe", "Ari"]; // restent en « demandes reçues »
const uuidOf = n => crypto.createHash("md5").update("mcphone-demo:" + n).digest("hex");

function client(name) {
  const uuid = uuidOf(name);
  const ws = new WebSocket(URL_);
  const c = { name, uuid, ws, me: null, inbox: [], send: o => ws.send(JSON.stringify(o)) };
  ws.on("message", (d, bin) => {
    if (bin) return;
    const m = JSON.parse(d.toString());
    if (m.t === "challenge") return c.send({ t: "auth", name, uuid });
    if (m.t === "auth_ok") c.me = m.me;
    if (m.t === "call_state" && m.me === "ringing") setTimeout(() => c.send({ t: "answer", id: m.id }), 1800);
    if (m.t === "party_invite") setTimeout(() => {
      c.send({ t: "party_join", id: m.id });
      setTimeout(() => c.send({ t: "party_react", e: ["heart", "fire", "music", "star"][NAMES.indexOf(name) % 4] }), 1500 + Math.random() * 3000);
    }, 1200 + Math.random() * 1500);
    if (m.t === "friend_event" && m.kind === "request" && !PENDING.includes(name)) c.send({ t: "friend_accept", uuid: m.peer.uuid });
    c.inbox.push(m);
  });
  ws.on("close", () => console.log("[bots] déconnecté :", name));
  return c;
}

const bots = {};
for (const n of NAMES) bots[n] = client(n);
for (let i = 0; i < 200 && Object.values(bots).some(b => !b.me); i++) await sleep(50);
console.log("[bots] connectés :", Object.values(bots).map(b => b.name + "=" + b.me.number).join(" "));
for (const b of Object.values(bots)) b.send({ t: "privacy_set", privacy: {} });
// Amis entre eux (pour les groupes).
const list = Object.values(bots);
for (let i = 0; i < list.length; i++) for (let k = i + 1; k < list.length; k++) {
  list[i].send({ t: "friend_req", uuid: list[k].uuid }); await sleep(30);
  list[k].send({ t: "friend_accept", uuid: list[i].uuid }); await sleep(30);
}
fs.writeFileSync(SC + "/bots.json", JSON.stringify(Object.fromEntries(list.map(b => [b.name, { uuid: b.uuid, number: b.me.number }]))));
console.log("[bots] prêts, j'attends le vrai client…");

// Demandes d'ami au vrai client.
while (!fs.existsSync(SC + "/me")) await sleep(200);
const [meNum, meUuid] = fs.readFileSync(SC + "/me", "utf8").trim().split(" ");
for (const b of list) { b.send({ t: "friend_req", uuid: meUuid }); await sleep(150); }
fs.writeFileSync(SC + "/requested", "1");
console.log("[bots] demandes d'ami envoyées à", meNum);

// Ordres du client de test.
for (;;) {
  for (const f of fs.readdirSync(SC).filter(f => f.startsWith("cmd-") && f.endsWith(".json")).sort()) {
    const p = SC + "/" + f;
    let cmd;
    try { cmd = JSON.parse(fs.readFileSync(p, "utf8")); } catch { continue; }
    fs.renameSync(p, p + ".done");
    const b = bots[cmd.bot];
    if (!b) { console.log("[bots] bot inconnu", cmd.bot); continue; }
    if (cmd.media) { cmd.msg.media = fs.readFileSync(cmd.media).toString("base64"); }
    b.send(cmd.msg);
    console.log("[bots]", cmd.bot, "→", cmd.msg.t, (cmd.msg.body || "").slice(0, 40));
  }
  await sleep(100);
}
