// Ancien client simulé (mod 0.12 / 0.13, sans messagerie pair-à-pair) pour vérifier la rétrocompatibilité :
// il n'annonce pas de clé publique, ne connaît ni la boîte chiffrée ni la signalisation, et répond aux SMS en texte.
// Comme les anciennes versions, il ajoute Alice en contact (ce qui, avec la demande d'Alice, fait d'eux des amis).
//   node tools/old-client.mjs ws://127.0.0.1:8787/ws /tmp/mcduo/old-number.txt /tmp/mcduo/old.log /tmp/mcduo
import { createRequire } from "module";
import fs from "fs";
import path from "path";
import { fileURLToPath } from "url";

const here = path.dirname(fileURLToPath(import.meta.url));
const WebSocket = createRequire(path.join(here, "../backend/package.json"))("ws");
const url = process.argv[2] || "ws://127.0.0.1:8787/ws";
const NUMBER_FILE = process.argv[3] || "/tmp/old-number.txt", LOG = process.argv[4] || "/tmp/old.log";
const SYNC = process.argv[5] || path.dirname(NUMBER_FILE);
const ws = new WebSocket(url);
const send = o => ws.send(JSON.stringify(o));
const log = s => { fs.appendFileSync(LOG, s + "\n"); console.log("[vieux]", s); };
const NEW_TYPES = new Set(["dsig", "tun", "box", "box_ok", "box_done", "pk"]);
let me = null, added = false;

ws.on("message", d => {
  const m = JSON.parse(d.toString());
  if (NEW_TYPES.has(m.t)) log("ERREUR : type 0.14 reçu par l'ancien client : " + m.t);
  if (m.t === "challenge") send({ t: "auth", name: "Vieux", uuid: "7".repeat(32) });
  if (m.t === "auth_ok") { me = m.me; fs.writeFileSync(NUMBER_FILE, me.number); log("connecté " + me.number); }
  // Un ancien mod ne lit que src / dst / body : la photo doit lui arriver en texte.
  if (m.t === "sms" && me && m.msg.src !== me.number && !m.msg.grp) {
    log("SMS de " + m.msg.src + " : " + m.msg.body);
    setTimeout(() => send({ t: "sms", to: m.msg.src, body: "Vieux mod ici, j'ai reçu : " + m.msg.body }), 800);
  }
  if (m.t === "sms" && me && m.msg.grp) log("GROUPE " + m.msg.grp + " : " + m.msg.body);
  if (m.t === "error") log("erreur du relais : " + m.msg);
});
// Ajoute Alice en contact dès que son numéro est connu (geste d'une ancienne version).
const timer = setInterval(() => {
  const f = path.join(SYNC, "A.number");
  if (!me || added || !fs.existsSync(f)) return;
  added = true;
  send({ t: "contact_set", number: fs.readFileSync(f, "utf8").trim(), name: "Alice" });
  log("contact ajouté : Alice");
}, 500);
ws.on("close", () => { clearInterval(timer); process.exit(0); });
