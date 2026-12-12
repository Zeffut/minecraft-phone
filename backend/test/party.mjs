// Test de l'écoute en groupe contre le relais local (wrangler dev --var ALLOW_OFFLINE:1) :
//   node test/party.mjs ws://127.0.0.1:8787/ws
import WebSocket from "ws";
import crypto from "crypto";

const url = process.argv[2] || "ws://127.0.0.1:8787/ws";
const wait = (ms) => new Promise(r => setTimeout(r, ms));

function client(name, ch) {
  const ws = new WebSocket(url);
  const c = { name, ws, msgs: [], me: null, send: o => ws.send(JSON.stringify(o)) };
  c.ready = new Promise(res => {
    ws.on("message", raw => {
      const m = JSON.parse(raw.toString());
      if (m.t === "challenge") c.send({ t: "auth", name, uuid: ch.repeat(32) });
      if (m.t === "auth_ok") { c.me = m.me; res(); }
      c.msgs.push(m);
    });
  });
  c.next = async (t, ms = 3000) => {
    const end = Date.now() + ms;
    while (Date.now() < end) {
      const i = c.msgs.findIndex(m => m.t === t);
      if (i >= 0) return c.msgs.splice(i, 1)[0];
      await wait(20);
    }
    throw new Error(`${name} : pas de message ${t}`);
  };
  return c;
}

const ok = (cond, what) => { if (!cond) throw new Error("ÉCHEC : " + what); console.log("ok -", what); };

const A = client("PartyHost", "a"), B = client("PartyGuest", "b");
await Promise.all([A.ready, B.ready]);
// Règle « amis seulement » : l'hôte et l'invité doivent être amis réciproques.
A.send({ t: "friend_req", uuid: B.me.uuid });
await wait(300);
B.send({ t: "friend_accept", uuid: A.me.uuid });
await wait(300);
A.send({ t: "party_new" });
const p = await A.next("party");
ok(p.host === A.me.uuid && p.members.length === 1, "création de l'écoute");
A.send({ t: "party_invite", to: B.me.number });
const inv = await B.next("party_invite");
ok(inv.id === p.id && inv.peer.name === "PartyHost", "invitation reçue");
const s = { kind: "file", id: "0".repeat(40), ext: "mp3", size: 400000, title: "Chanson", artist: "Moi", dur: 120, playing: true, pos: 12.5, at: Date.now() };
A.send({ t: "party_set", s });
A.send({ t: "party_cover", data: "QUJD" });
await wait(200);
B.send({ t: "party_join", id: inv.id });
const sync = await B.next("party_sync");
ok(sync.s.title === "Chanson" && sync.s.pos === 12.5, "état envoyé au nouvel invité");
ok((await B.next("party_cover")).data === "QUJD", "pochette envoyée au nouvel invité");
const snap = await A.next("party_joined");
ok(snap.name === "PartyGuest", "l'hôte est prévenu de l'arrivée");
B.send({ t: "party_clock", c: 123 });
const clk = await B.next("party_clock");
ok(clk.c === 123 && Math.abs(clk.s - Date.now()) < 5000, "horloge du relais");
// Transfert de fichier
const file = crypto.randomBytes(400000);
const sha = crypto.createHash("sha1").update(file).digest("hex");
B.send({ t: "party_need", sha });
const need = await A.next("party_need");
ok(need.sha === sha && need.from === B.me.uuid, "demande du fichier transmise à l'hôte");
const CH = 192 * 1024, n = Math.ceil(file.length / CH);
for (let i = 0; i < n; i++) A.send({ t: "party_file", to: need.from, sha, i, n, ext: "mp3", data: file.subarray(i * CH, (i + 1) * CH).toString("base64") });
const parts = [];
for (let i = 0; i < n; i++) parts.push(await B.next("party_file"));
parts.sort((x, y) => x.i - y.i);
const got = Buffer.concat(parts.map(x => Buffer.from(x.data, "base64")));
ok(crypto.createHash("sha1").update(got).digest("hex") === sha, `fichier reçu intact (${n} morceaux)`);
// Seul l'hôte change l'état
B.send({ t: "party_set", s: { ...s, title: "Pirate" } });
await wait(300);
ok(!A.msgs.some(m => m.t === "party_sync"), "un invité ne peut pas changer la musique");
B.send({ t: "party_react", e: "heart" });
ok((await A.next("party_react")).name === "PartyGuest", "réaction transmise");
// Fin
A.send({ t: "party_leave" });
const end = await B.next("party_end");
ok(end.reason && end.reason.includes("PartyHost"), "fin de l'écoute quand l'hôte part");
// Déconnexion d'un invité
A.send({ t: "party_new" }); const p2 = await A.next("party");
A.send({ t: "party_invite", to: B.me.number }); const inv2 = await B.next("party_invite");
B.send({ t: "party_join", id: inv2.id }); await B.next("party");
await wait(300);
A.msgs.length = 0;
B.ws.close();
let after = await A.next("party", 5000);
console.log(JSON.stringify(after.members.map(m => m.name + ":" + m.state)));
ok(after.members.length === 1, "l'invité déconnecté quitte l'écoute");
A.ws.close();
console.log("TOUT EST BON");
process.exit(0);
