# CMR Sign integration

Status: 0.4.1 prototype. Modules and examples: see README.

- Session: `provider.startSession(signer)` returns a `ProviderSession`.
  `AUTHORIZED` → sign now; `PENDING` with `Activation.OTP` → pass the
  signer's code to `provider.authorize(session, code)` first.
  `completeSession` and `sign` refuse a session that is not `AUTHORIZED`;
  an expired session is `EXPIRED`, a rejected OTP makes it `FAILED`.
- Identity binding: `identity.isBoundTo(expectedSigner)` compares the
  certificate CN with the signer the platform expects; refuse to sign on false.
- Sign: `PadesSigner.forProvider(provider, session.id, identity).sign(pdf)`.
  The PDF `/Name` is the signing certificate's CN, not a caller-supplied name.
  The algorithm follows the signer certificate's key: RSA → SHA256withRSA,
  EC → SHA256withECDSA. A provider may return ECDSA as DER or raw `r||s`;
  CMR Sign converts it to DER. Other key types are rejected.
- Sign later: when the provider shows the hash to the signer before it
  signs (a redirect or app approval), split the signature in two.
  `PadesSigner.deferred(chain).prepare(pdf)` returns a `PreparedSignature`
  (`pdf` with an empty placeholder, `dataToSign`); store both, get the
  signature over `dataToSign`, then `finish(prepared, signatureValue)`.
  `finish` refuses another chain's preparation and an already signed PDF.
- Validate: `PadesValidator` with `DssCmsValidator` (trust anchor)
  or `DssLotlCmsValidator` (EU LOTL).
  Both cache OCSP responses and CRLs for 5 minutes by default
  (`revocationCacheTtl`; `Duration.ZERO` disables), so create one validator
  and reuse it.
- eFTI status: `EftiSignatureStatus.from(...)`; `atLeastAdvanced` is true
  only for `TOTAL_PASSED` with AdES/AdESeal.
- CSC config: `CSC_BASE_URL`, `CSC_TOKEN_URL`, `CSC_CLIENT_ID`,
  `CSC_USERNAME`, `CSC_PASSWORD`, `CSC_CREDENTIAL_ID`; pass
  `SignerKind.ORGANISATION` for an e-seal credential. Supported CSC
  `authMode`: `implicit`, `explicit` with OTP (offline, or online via
  `credentials/sendOTP`). PIN and `oauth2code` credentials are rejected.
- Ad hoc: the platform owns the link and its OTP (demo: `POST
  /api/envelopes/{id}/links`, then the public `/api/links/{token}` routes:
  `verify`, `authorize`, `sign`). The link is single use, expires and locks
  after 3 wrong codes.

Limits: provider sessions in memory, one OTP authorizes one signature,
no `oauth2code` redirect, PAdES B-B, no eFTI CMDS write.
