# CMR Sign

A Kotlin/JVM library and demo for signing and validating freight documents (such as CMR consignment notes) with PAdES and EU DSS. The signing key stays with a trust service behind the `SigningProvider` seam.

> **Status:** prototype, 0.5.0. Signs and validates end to end with a development identity and with SSL.com's CSC sandbox. Output is **not a legally valid eIDAS signature** unless the certificate comes from a provider on an EU trusted list.

```mermaid
flowchart LR
  subgraph JVM["Platform JVM"]
    APP["Your platform<br/>document lifecycle, ad hoc links, dataset"]
    CORE["CMR Sign<br/>session, PAdES, eFTI status"]
    DSS["validation-cades<br/>EU DSS"]
    APP -->|"method calls"| CORE
    CORE <-->|"CMS / verdict"| DSS
  end
  QTSP["Trust service (CSC API)"]
  GATE["eFTI Gate"]
  CORE <-->|"hash / signature"| QTSP
  APP -->|"dataset"| GATE
```

## What works

- **Sign** a PDF as PAdES B-B through any `SigningProvider` with an RSA or ECDSA (P-256, P-384) key; the algorithm follows the signer's certificate. The CSC v1 adapter supports implicit credentials and credentials that need an OTP; `CscOAuthClient` covers CSC v2 providers that redirect the signer (`oauth2code`, e.g. SIGN8), and `SmartIdClient` signs with Smart-ID (RP API v3), both with `PadesSigner.prepare`/`finish` signing in two steps around the signer's approval.
- **Authorize** with the signer: a session is `PENDING` until `authorize(session, otp)`, expires, and fails on a rejected OTP.
- **Bind** the certificate to the expected signer: `SignerIdentity.isBoundTo(name)` compares the CN; the demo refuses to sign on a mismatch.
- **Ad hoc signers** (demo): a single-use, expiring link plus a 6-digit code, locked after 3 wrong codes.
- **Validate** with EU DSS 6.5.1 against a fixed trust anchor, the EU LOTL or SK's Estonian test list, with online OCSP/CRL and AIA:

  | Case | Verdict |
  |---|---|
  | Valid signature | `TOTAL_PASSED` |
  | Tampered document | `TOTAL_FAILED` / `HASH_FAILURE` |
  | Unsigned incremental update | `TOTAL_FAILED` / `FORMAT_FAILURE` |
  | Untrusted chain | `INDETERMINATE` / `NO_CERTIFICATE_CHAIN_FOUND` |
  | Expired certificate | `INDETERMINATE` / `SIG_CONSTRAINTS_FAILURE` |

- **Derive the eFTI status** for `EFTI65_SENDER`, `EFTI115_CARRIER` or `EFTI84_CONSIGNEE`: attested only for `TOTAL_PASSED` with an AdES/AdESeal or qualified level. The ETSI report is stored with it. Development and sandbox certificates give `NA`, so "not attested".

## Signature levels

A technical summary, not legal advice.

| Level | Person | Organisation | Effect |
|---|---|---|---|
| Simple | e-signature | e-seal | Weak evidence |
| Advanced | AdES | AdESeal | Uniquely linked to and identifies the signer; enough for eFTI |
| Qualified | QES | QESeal | QES equals a handwritten signature (eIDAS art. 25(2)); QESeal presumes integrity and origin (art. 35(2)) |

AdES and AdESeal use the same pipeline: the certificate decides whether the result binds a person or an organisation. eFTI accepts both; the difference is who is bound. DSS derives the level; the caller cannot declare it.

## Modules

| Module | Purpose |
|---|---|
| `core` | Domain, state machine, `SigningProvider`/`Validator`; no web, DB, PDFBox or DSS |
| `pades` | PDFBox 2.0.37 signer and `PadesValidator` (CMS extraction, ByteRange check) |
| `validation-cades` | DSS validation of the detached CMS; the only module with DSS (LGPL) |
| `csc-provider` | CSC API v1 `SigningProvider`; CSC v2 `oauth2code` client |
| `smartid-provider` | Smart-ID RP API v3 client (notification flow) |
| `efti` | eFTI signature status from the verdict |
| `demo` | Klite + PostgreSQL + Svelte demo |

Modules are published through [JitPack](https://jitpack.io) as `com.github.areiljan.cmr-sign:<module>:<tag>`; the version in `gradle.properties` matches the tag. `./gradlew publishToMavenLocal` installs them locally. Integration contract: [docs/integration.md](docs/integration.md).

## Getting started

Requires JDK 21+ and Docker with Compose.

```bash
cp .env.example .env            # set a strong PLATFORM_API_KEY
docker compose up --build       # http://localhost:8080
```

Development: `docker compose up -d db`, `./gradlew test`, `./gradlew :demo:run`; UI with `cd demo/ui && npm install && npm run dev` (http://localhost:8000).

**Demo:** upload `core/src/mocks/resources/example-unsigned.pdf` and pick a signer class.
- *Registered:* **Start session** → (OTP if the provider asks) → review the SHA-256, consent, **Sign** → verdict.
- *Ad hoc:* enter the expected signer, **Create signing link**, open it, enter the code, consent, **Sign**.

### Probe a real CSC provider

`CscProbeTest` runs only when `CSC_BASE_URL` is set; it signs, validates and writes `validation-cades/build/csc-probe-{signed.pdf,report.xml}`. For an OTP credential, add `CSC_OTP` or `CSC_TOTP_SECRET` (base64).

```bash
CSC_BASE_URL=https://cs-try.ssl.com/csc/v0 CSC_TOKEN_URL=https://oauth-sandbox.ssl.com/oauth2/token \
CSC_CLIENT_ID=... CSC_USERNAME=... CSC_PASSWORD=... CSC_CREDENTIAL_ID=... \
./gradlew :validation-cades:test --tests '*CscProbe*' --rerun
```

SSL.com's sandbox e-seal gives `TOTAL_PASSED` / `NA`: its root is not on an EU trusted list.

### Probe a smart card (Estonian ID card)

`Pkcs11ProbeTest` runs only when `PKCS11_SLOT` is set. It signs with the card's non-repudiation certificate through SunPKCS11 and OpenSC (`PKCS11_LIBRARY`, default `/usr/lib/opensc-pkcs11.so`), adds the issuer from the certificate's AIA, validates against the EU trusted lists and writes `validation-cades/build/pkcs11-probe-{signed.pdf,report.xml}`. Find the signing slot with `pkcs11-tool -L`; type the PIN without echo:

```bash
read -rs PKCS11_PIN && export PKCS11_PIN
PKCS11_SLOT=1 ./gradlew --no-daemon :validation-cades:test --tests '*Pkcs11Probe*' --rerun
unset PKCS11_PIN
```

A wrong slot or PIN uses up a PIN attempt; three wrong PINs block it.

### Probe Smart-ID (SK demo)

`SmartIdDemoTest` runs only when `SMARTID_DEMO=true`. It signs with SK's auto-confirming demo account `PNOEE-40504040001`, validates against SK's test list (`TOTAL_PASSED` / `QESIG`) and the EU lists (`NA`), and writes `validation-cades/build/smartid-demo-{signed.pdf,report.xml}`.

```bash
SMARTID_DEMO=true ./gradlew --no-daemon :validation-cades:test --tests '*SmartIdDemo*' --rerun
```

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

## Roadmap

- [x] CSC v1 adapter with OTP authorization
- [x] Ad hoc link and code flow (demo)
- [x] Organisational seal through the same pipeline (`SignerKind.ORGANISATION`)
- [x] EU LOTL trust source, online OCSP/CRL
- [x] Signature algorithm from the signer's key (RSA, ECDSA)
- [x] CSC `oauth2code` redirect (stub-tested)
- [x] Positive eFTI status with a trusted-list certificate (Estonian ID card)
- [x] Smart-ID (SK demo)
- [ ] PIN credentials, Smart-ID device-link flow
- [ ] Webhooks, OpenAPI description

Out of scope: acting as a QTSP, a full eFTI CMDS, long-term validation (B-LT/B-LTA).

## Limitations

- The reference provider is a development CA with keys in memory; its signatures validate only because the demo trusts its certificates directly.
- Provider sessions are in memory and expire after 5 minutes; one OTP authorizes one signature.
- The link code proves possession of the link, not identity; a personal AdES needs a provider-issued personal certificate.
- Concurrent sign requests on one link are not locked.

## License

MIT. `validation-cades` depends on EU DSS (LGPL); keep the third-party notices and comply with the LGPL when distributing a combined build.
