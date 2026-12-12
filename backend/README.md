# Relais en ligne de Minecraft Phone

Cloudflare Worker + un Durable Object SQLite (`Hub`), offre gratuite.

- `GET /` : page de santé (« relais en ligne OK »).
- `GET /ws` (WebSocket) : protocole du mod (JSON + trames binaires audio/vidéo pour les appels).

Déploiement automatique par `.github/workflows/deploy-relay.yml` (secret `CLOUDFLARE_API_TOKEN`, modèle « Edit Cloudflare Workers »).
En local : `npm install && npx wrangler dev --var ALLOW_OFFLINE:1`, puis `node test/smoke.mjs`.
