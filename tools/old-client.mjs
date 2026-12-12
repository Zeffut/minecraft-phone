// Ancien client simulé (mod < 0.13) pour vérifier la rétrocompatibilité du relais :
// il ne connaît ni les photos, ni les réactions, ni les groupes, et répond aux SMS en texte.
//   node tools/old-client.mjs ws://127.0.0.1:8787/ws /tmp/mcduo/old-number.txt /tmp/mcduo/old.log
import { createRequire } from "module";
import fs from "fs";
import path from "path";
import { fileURLToPath } from "url";

const here = path.dirname(fileURLToPath(import.meta.url));
const WebSocket = createRequire(path.join(here, "../backend/package.json"))("ws");
const url = process.argv[2] || "ws://127.0.0.1:8787/ws";
const NUMBER_FILE = process.argv[3] || "/tmp/old-number.txt", LOG = process.argv[4] || "/tmp/old.log";
const ws = new WebSocket(url);
const send = o => ws.send(JSON.stringify(o));
const log = s => { fs.appendFileSync(LOG, s + "\n"); console.log("[vieux]", s); };
let me = null;

ws.on("message", d => {
  const m = JSON.parse(d.toString());
  if (m.t === "challenge") send({ t: "auth", name: "Vieux", uuid: "7".repeat(32) });
  if (m.t === "auth_ok") { me = m.me; fs.writeFileSync(NUMBER_FILE, me.number); log("connecté " + me.number); }
  // Un ancien mod ne lit que src / dst / body : la photo doit lui arriver en texte.
  if (m.t === "sms" && me && m.msg.src !== me.number && !m.msg.grp) {
    log("SMS de " + m.msg.src + " : " + m.msg.body);
    setTimeout(() => send({ t: "sms", to: m.msg.src, body: "Vieux mod ici, j'ai reçu : " + m.msg.body }), 800);
  }
  if (m.t === "sms" && me && m.msg.grp) log("GROUPE " + m.msg.grp + " : " + m.msg.body);
});
ws.on("close", () => process.exit(0));
