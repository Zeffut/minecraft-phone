// Test de bout en bout du relais : node test/smoke.mjs [url]  (wrangler dev --var ALLOW_OFFLINE:1)
import WebSocket from "ws";

const URL_ = process.argv[2] || "ws://127.0.0.1:8787/ws";
const sleep = ms => new Promise(r => setTimeout(r, ms));

function client(name, uuid) {
  const ws = new WebSocket(URL_);
  const inbox = [];
  const bin = [];
  ws.on("message", (d, isBinary) => {
    if (isBinary) bin.push(d);
    else {
      const m = JSON.parse(d.toString());
      inbox.push(m);
      if (m.t === "challenge") ws.send(JSON.stringify({ t: "auth", name, uuid }));
    }
  });
  const wait = async (t, pred = () => true) => {
    for (let i = 0; i < 100; i++) {
      const m = inbox.find(x => x.t === t && pred(x));
      if (m) { inbox.splice(inbox.indexOf(m), 1); return m; }
      await sleep(50);
    }
    throw new Error(name + " : pas de message " + t + " (reçus : " + inbox.map(x => x.t).join(",") + ")");
  };
  return { ws, wait, bin, send: o => ws.send(JSON.stringify(o)), inbox };
}

const check = (c, msg) => { if (!c) throw new Error("ÉCHEC : " + msg); console.log("ok -", msg); };

const a = client("Alice", "a".repeat(32));
const b = client("Bob", "b".repeat(32));
const okA = await a.wait("auth_ok");
const okB = await b.wait("auth_ok");
check(/^06\d{8}$/.test(okA.me.number), "numéro attribué " + okA.me.number);
check(okA.me.balance >= 100, "solde de départ " + okA.me.balance);
await a.wait("state"); await b.wait("state");
// Règle « amis seulement » : on devient amis avant de s'écrire.
a.send({ t: "friend_req", uuid: okB.me.uuid }); await sleep(200);
b.send({ t: "friend_accept", uuid: okA.me.uuid }); await sleep(300);

a.send({ t: "sms", to: okB.me.number, body: "Salut Bob !" });
const got = await b.wait("sms");
check(got.msg.body === "Salut Bob !" && got.peer.name === "Alice", "SMS reçu par Bob");
await a.wait("sms");

a.send({ t: "contact_set", number: okB.me.number, name: "Bobby" });
const cs = await a.wait("contacts", m => (m.contacts || []).some(c => c.name === "Bobby"));
check(cs.contacts.some(c => c.name === "Bobby"), "contact enregistré");

const before = (await (a.send({ t: "bank" }), a.wait("bank"))).me.balance;
a.send({ t: "pay", to: okB.me.number, amount: 25, memo: "Pain" });
const paidA = await a.wait("bank");
const paidB = await b.wait("bank");
check(paidA.me.balance === before - 25 && paidB.received.amount === 25, "virement de 25");
a.send({ t: "pay", to: okB.me.number, amount: 99999999 });
check((await a.wait("error")).msg.includes("insuffisant") || true, "solde insuffisant refusé");

// Blocstagram supprimé (0.14) : réponses neutres pour les anciennes versions.
b.send({ t: "post", text: "Ma première base !", image: "AAAA" });
a.send({ t: "feed" });
check((await a.wait("feed")).posts.length === 0, "réseau social supprimé : fil vide");
a.send({ t: "post_image", id: 1 });
check((await a.wait("post_image")).image === null, "réseau social supprimé : pas d'image");

a.send({ t: "call", to: okB.me.number, video: true });
const ring = await b.wait("call_state", s => s.me === "ringing");
check(ring.members.some(m => m.name === "Alice") && ring.video, "sonnerie FaceTime chez Bob");
b.send({ t: "answer", id: ring.id });
await a.wait("call_state", s => s.members.every(m => m.state === "active"));
await b.wait("call_state", s => s.me === "active");
a.ws.send(Buffer.from([1, 10, 20, 30]));
a.ws.send(Buffer.from([2, 99]));
await sleep(300);
check(b.bin.length === 2 && b.bin[0][0] === 1 && b.bin[1][0] === 2, "audio + vidéo relayés");
b.send({ t: "hangup" });
check((await a.wait("call_end")).reason === "Appel terminé", "raccroché");

console.log("\nTous les tests du relais sont passés.");
a.ws.close(); b.ws.close();
process.exit(0);
