package io.github.areiljan.cmrsign.cades

import eu.europa.esig.dss.service.http.commons.CommonsDataLoader
import eu.europa.esig.dss.service.http.commons.FileCacheDataLoader
import eu.europa.esig.dss.spi.tsl.TrustedListsCertificateSource
import eu.europa.esig.dss.model.x509.CertificateToken
import eu.europa.esig.dss.spi.DSSUtils
import eu.europa.esig.dss.spi.x509.CommonCertificateSource
import eu.europa.esig.dss.spi.x509.KeyStoreCertificateSource
import eu.europa.esig.dss.tsl.function.OfficialJournalSchemeInformationURI
import eu.europa.esig.dss.tsl.job.TLValidationJob
import eu.europa.esig.dss.tsl.source.LOTLSource
import io.github.areiljan.cmrsign.CmsValidator
import io.github.areiljan.cmrsign.Verdict
import java.io.File
import java.time.Duration

/**
 * Validates against the EU list of trusted lists. The LOTL signature is checked against the
 * signing certificates published in the Official Journal (bundled `eu-lotl-oj-keystore.p12`),
 * and pivots announced at [ojUrl] are followed. The online refresh happens in the constructor,
 * so create one instance at startup and reuse it. OCSP responses and CRLs are cached for
 * [revocationCacheTtl] (default 5 minutes; zero disables).
 */
class DssLotlCmsValidator private constructor(
    private val trustSource: TrustedListsCertificateSource,
    revocationCacheTtl: Duration,
) : CmsValidator {
    @JvmOverloads
    constructor(
        lotlUrl: String = EU_LOTL_URL,
        ojUrl: String = CURRENT_OJ_URL,
        cacheDirectory: File = defaultCacheDirectory(),
        revocationCacheTtl: Duration = CachingDataLoader.DEFAULT_TTL,
    ) : this(loadTrustedLists(euLotl(lotlUrl, ojUrl), cacheDirectory), revocationCacheTtl)

    private val revocation = RevocationSources(revocationCacheTtl)

    val trustedCertificateCount: Int get() = trustSource.numberOfCertificates

    override fun validate(cms: ByteArray, signedContent: ByteArray): Verdict =
        validateCms(trustSource, revocation, cms, signedContent)

    companion object {
        const val EU_LOTL_URL = "https://ec.europa.eu/tools/lotl/eu-lotl.xml"
        const val CURRENT_OJ_URL = "https://eur-lex.europa.eu/eli/C/2026/1944/oj"
        private const val OJ_KEYSTORE = "/eu-lotl-oj-keystore.p12"
        private const val OJ_KEYSTORE_PASSWORD = "dss-password"

        internal fun ojKeystore() = KeyStoreCertificateSource(
            requireNotNull(DssLotlCmsValidator::class.java.getResourceAsStream(OJ_KEYSTORE)) { "missing $OJ_KEYSTORE" },
            "PKCS12",
            OJ_KEYSTORE_PASSWORD.toCharArray(),
        )

        const val ESTONIAN_TEST_LOTL_URL = "https://open-eid.github.io/test-TL/tl-mp-test-EE.xml"
        private const val ESTONIAN_TEST_LOTL_SIGNER = "/ee-test-tl-signer.crt"

        /**
         * Validates against SK's Estonian test trusted list instead of the EU one, so signatures from the
         * Smart-ID and ID card test environments come out qualified. Never use it in production.
         */
        @JvmStatic
        @JvmOverloads
        fun estonianTestLists(
            cacheDirectory: File = defaultCacheDirectory(),
            revocationCacheTtl: Duration = CachingDataLoader.DEFAULT_TTL,
        ): DssLotlCmsValidator {
            val signer = requireNotNull(DssLotlCmsValidator::class.java.getResourceAsStream(ESTONIAN_TEST_LOTL_SIGNER)) {
                "missing $ESTONIAN_TEST_LOTL_SIGNER"
            }.use { CertificateToken(DSSUtils.loadCertificate(it).certificate) }
            val lotl = LOTLSource().apply {
                url = ESTONIAN_TEST_LOTL_URL
                certificateSource = CommonCertificateSource().apply { addCertificate(signer) }
            }
            return DssLotlCmsValidator(loadTrustedLists(lotl, cacheDirectory), revocationCacheTtl)
        }

        private fun defaultCacheDirectory() = File(System.getProperty("java.io.tmpdir"), "cmr-sign-tsl-cache")

        private fun euLotl(lotlUrl: String, ojUrl: String) = LOTLSource().apply {
            url = lotlUrl
            certificateSource = ojKeystore()
            signingCertificatesAnnouncementPredicate = OfficialJournalSchemeInformationURI(ojUrl)
            isPivotSupport = true
        }

        private fun loadTrustedLists(lotl: LOTLSource, cacheDirectory: File): TrustedListsCertificateSource {
            val trustedLists = TrustedListsCertificateSource()
            TLValidationJob().apply {
                setTrustedListCertificateSource(trustedLists)
                setListOfTrustedListSources(lotl)
                setOnlineDataLoader(FileCacheDataLoader(CommonsDataLoader()).apply {
                    setFileCacheDirectory(cacheDirectory)
                    setCacheExpirationTime(0)
                })
                onlineRefresh()
            }
            check(trustedLists.numberOfCertificates > 0) { "no trusted-list certificates loaded from ${lotl.url}" }
            return trustedLists
        }
    }
}
