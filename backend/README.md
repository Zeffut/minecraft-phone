# Relais en ligne de Minecraft Phone

Cloudflare Worker + un Durable Object SQLite (`Hub`), offre gratuite.

- `GET /` : page de santé (« relais en ligne OK »).
- `GET /ws` (WebSocket) : protocole du mod (JSON + trames binaires audio/vidéo pour les appels).

Déploiement automatique par `.github/workflows/deploy-relay.yml` (secret `CLOUDFLARE_API_TOKEN`, modèle « Edit Cloudflare Workers »).
En local : `npm install && npx wrangler dev --var ALLOW_OFFLINE:1`, puis `npm test` (smoke, messages, friends, party, p2p).

## Messagerie pair-à-pair (0.14)

Le relais ne lit plus les messages des clients 0.14 entre eux : il fait la signalisation, garde une copie chiffrée
de bout en bout des textes et c'est tout. Les photos ne passent plus jamais par lui (sauf pour parler à une ancienne version).

- `auth` + `p2p: 1, pk: <clé publique X25519, base64>` : la clé est gardée (table `keys`) et donnée aux amis
  (champ `pk` des amis dans `social`, notification `{t:"pk", uuid, number, pk}` si elle change). Sans `p2p` : ancien client.
- `{t:"dsig", to, d}` → `{t:"dsig", from, d}` : signalisation de la liaison directe (UDP chiffré), entre amis réciproques,
  jamais stockée. Destinataire absent : `{t:"dsig", from, d:{k:"off"}}`.
- `{t:"tun", to, b}` → `{t:"tun", from, b}` : tunnel de secours (NAT symétrique), trames déjà chiffrées par les clients, jamais stockées.
- `{t:"box_put", to, mid, c}` : copie chiffrée (AES-GCM, clé dérivée entre les deux amis : le relais ne peut pas la lire),
  12 000 caractères au plus, 7 jours au plus (purge par alarme du Durable Object). Réponse `box_ok`, remise immédiate
  `{t:"box", items:[{id, from, mid, c, ts}]}` si le destinataire est là, sinon à sa connexion.
- `{t:"box_ack", ids}` (destinataire) : copies effacées ; l'expéditeur reçoit `{t:"box_done", to, mids}` (tout de suite ou à sa
  connexion : seule une trace sans texte reste en attendant). `{t:"box_del", to, mids}` (expéditeur) : remis en direct, copie retirée.
- Groupes : `group_add {id, members}`, `group_kick {id, number}` (tout le monde doit rester ami avec tout le monde).
- Blocstagram supprimé : `post`, `feed`, `post_image`, `like`, `post_del` répondent à vide, plus rien n'est stocké.
