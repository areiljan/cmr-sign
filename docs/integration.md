# CMR Sign integration

Status: 0.6.0 prototype. Modules: see README; probes: docs/probes.md.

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
- CSC v2 with `oauth2code` (SIGN8): `CscOAuthClient(apiUrl, oauthUrl,
  clientId, clientSecret, redirectUri, accountId)`. Redirect the signer to
  `serviceAuthorization(state).url`, exchange the callback code with
  `accessToken(code, codeVerifier)`, read `credential(serviceToken)`,
  prepare the PDF, redirect to `credentialAuthorization(state, id,
  dataToSign).url`, exchange again and call `signHash(credentialToken,
  credential, dataToSign)`. Keep each `codeVerifier` until its callback;
  `accountId` adds SIGN8's `account_token` (HS256, key SHA-256 of the
  client secret).
- Smart-ID (RP API v3, notification flow): `SmartIdClient(apiUrl,
  relyingPartyUuid, relyingPartyName)`, defaults to SK's demo. Call
  `startCertificateChoice("EE", personalCode)` and poll
  `certificateChoice(sessionId)` until it is not null; prepare the PDF with
  its `identity.certificateChain`; `startSigning(certificate, dataToSign,
  displayText)` returns the verification code to show; poll
  `signature(sessionId, certificate, dataToSign)` and pass the value to
  `finish`. Polls wait up to 5 s on Smart-ID's side. A refusal or timeout
  throws `SmartIdException(endResult)`. The client requires a QUALIFIED
  certificate and checks the signature against it; signatures are
  `sha256WithRSAEncryption`.
- Validate: `PadesValidator` with `DssCmsValidator` (trust anchor)
  or `DssLotlCmsValidator` (EU LOTL). `DssLotlCmsValidator.estonianTestLists()`
  uses SK's test trusted list instead, so Smart-ID demo signatures come out
  qualified; never use it in production. Missing intermediates are fetched
  from the certificate's AIA.
  Both cache OCSP responses and CRLs for 5 minutes by default
  (`revocationCacheTtl`; `Duration.ZERO` disables), so create one validator
  and reuse it.
- eFTI status: `EftiSignatureStatus.from(...)`; `atLeastAdvanced` is true
  only for `TOTAL_PASSED` with AdES/AdESeal.
- CSC config: `CSC_BASE_URL`, `CSC_TOKEN_URL`, `CSC_CLIENT_ID`,
  `CSC_USERNAME`, `CSC_PASSWORD`, `CSC_CREDENTIAL_ID`; pass
  `SignerKind.ORGANISATION` for an e-seal credential. Supported CSC
  `authMode`: `implicit`, `explicit` with OTP (offline, or online via
  `credentials/sendOTP`). PIN and `oauth2code` credentials are rejected
  there; use `CscOAuthClient` for `oauth2code`.
- Ad hoc: the platform owns the link and its OTP (demo: `POST
  /api/envelopes/{id}/links`, then the public `/api/links/{token}` routes:
  `verify`, `authorize`, `sign`). The link is single use, expires and locks
  after 3 wrong codes.

Limits: provider sessions in memory, one OTP authorizes one signature,
`CscOAuthClient` is checked against stubs only until a SIGN8 UAT account
exists, `SmartIdClient` only against SK's demo (no TLS pinning, no
device-link flow), PAdES B-B, no eFTI CMDS write.
