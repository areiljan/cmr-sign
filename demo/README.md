# CMR Sign demo

Klite + PostgreSQL + Svelte. It signs with a development CA whose keys are in memory, so its signatures validate only because the demo trusts that CA.

```bash
cp .env.example .env            # set a strong PLATFORM_API_KEY
docker compose up --build       # http://localhost:8080
```

Development: `docker compose up -d db`, `./gradlew :demo:run`; UI with `cd demo/ui && npm install && npm run dev` (http://localhost:8000).

Upload `core/src/mocks/resources/example-unsigned.pdf` and pick a signer class:
- *Registered:* **Start session** → (OTP if the provider asks) → review the SHA-256, consent, **Sign** → verdict.
- *Ad hoc:* enter the expected signer, **Create signing link**, open it, enter the code, consent, **Sign**. The link is single use, expires and locks after 3 wrong codes; the code proves possession of the link, not identity.

## API

Platform routes need `X-Api-Key`; `/api/links/*` and `/health` are public.

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/api/envelopes` | Create: base64 `payload`, `signerClass`, `eftiRole`, optional `signerName` |
| `GET` | `/api/envelopes/{id}` | Read the state |
| `POST` | `/api/envelopes/{id}/start` · `/authorize` · `/sign` | Registered flow: start the session, give the OTP, sign the reviewed hash |
| `POST` | `/api/envelopes/{id}/links` | Ad hoc: issue a link and code |
| `GET` | `/api/envelopes/{id}/documents/{version}` | Download a version; `ETag` is the SHA-256 |
| `GET` | `/api/envelopes/{id}/reports/{reportId}` | ETSI validation report (XML) |
| `GET` | `/api/links/{token}` · `/document` | Ad hoc: view the hash, download the document |
| `POST` | `/api/links/{token}/verify` · `/authorize` · `/sign` | Ad hoc: check the code, give the provider OTP, sign |

Provider sessions are in memory and expire after 5 minutes; concurrent sign requests on one link are not locked.
