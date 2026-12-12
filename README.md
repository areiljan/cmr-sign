# CMR Sign

A Kotlin/JVM library for signing freight documents (such as CMR consignment notes) as PAdES and validating them with EU DSS, including the eFTI signature status. The signing key stays with the signer's provider; the library only sends a hash.

> **Status:** prototype, 0.6.0. A signature is legally qualified only if its certificate comes from a provider on an EU trusted list.

## Modules

| Module | Purpose |
|---|---|
| `core` | Domain types and `SigningProvider`/`Validator`; no PDFBox or DSS |
| `pades` | PAdES signer (PDFBox 2.0.37), one step or `prepare`/`finish`, and `PadesValidator` |
| `validation-cades` | DSS validation against a trust anchor, the EU LOTL or SK's test list (the only module with DSS, LGPL) |
| `csc-provider` | CSC API v1 provider (implicit, OTP) and CSC v2 `oauth2code` client |
| `smartid-provider` | Smart-ID RP API v3 client |
| `efti` | eFTI signature status (`EFTI65`/`115`/`84`) from the verdict |
| `demo` | Demo app, see [demo/README.md](demo/README.md) |

Published through [JitPack](https://jitpack.io) as `com.github.areiljan.cmr-sign:<module>:<tag>`; `./gradlew publishToMavenLocal` installs them locally. How to call them: [docs/integration.md](docs/integration.md).

## Develop

Requires JDK 21+ and Docker (the demo tests start PostgreSQL).

```bash
./gradlew test
```

Probes against a CSC sandbox, an Estonian ID card and the Smart-ID demo: [docs/probes.md](docs/probes.md).

## Limitations

- PAdES B-B only, no long-term validation; only the last signature in a PDF is checked.
- The eFTI status describes the PDF signature; it is not written into the eFTI dataset.
- `CscOAuthClient` is tested against stubs only, Smart-ID against SK's demo only.

## License

MIT. `validation-cades` depends on EU DSS (LGPL); keep the third-party notices and comply with the LGPL when distributing a combined build.
