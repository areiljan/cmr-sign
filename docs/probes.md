# Probes against real signers

Each probe signs `example-unsigned.pdf`, validates it and writes `validation-cades/build/<name>-{signed.pdf,report.xml}`. A probe runs only when its variables are set.

| Probe | Signer | Expected verdict |
|---|---|---|
| `CscProbeTest` | SSL.com CSC sandbox e-seal | `TOTAL_PASSED` / `NA` (root not on an EU trusted list) |
| `Pkcs11ProbeTest` | Estonian ID card via OpenSC | `TOTAL_PASSED` / `QESIG`, eFTI attested |
| `SmartIdDemoTest` | SK Smart-ID demo, auto-confirming account `40504040001` | `QESIG` on SK's test list, `NA` on the EU lists |

```bash
# CSC (add CSC_OTP or CSC_TOTP_SECRET for an OTP credential)
CSC_BASE_URL=https://cs-try.ssl.com/csc/v0 CSC_TOKEN_URL=https://oauth-sandbox.ssl.com/oauth2/token \
CSC_CLIENT_ID=... CSC_USERNAME=... CSC_PASSWORD=... CSC_CREDENTIAL_ID=... \
./gradlew :validation-cades:test --tests '*CscProbe*' --rerun

# ID card: find the PIN2 slot with `pkcs11-tool -L`; a wrong slot or PIN uses up an attempt
read -rs PKCS11_PIN && export PKCS11_PIN
PKCS11_SLOT=1 ./gradlew --no-daemon :validation-cades:test --tests '*Pkcs11Probe*' --rerun
unset PKCS11_PIN

# Smart-ID demo
SMARTID_DEMO=true ./gradlew --no-daemon :validation-cades:test --tests '*SmartIdDemo*' --rerun
```
