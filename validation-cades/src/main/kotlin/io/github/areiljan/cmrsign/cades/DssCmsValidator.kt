package io.github.areiljan.cmrsign.cades

import eu.europa.esig.dss.enumerations.Indication as DssIndication
import eu.europa.esig.dss.enumerations.SignatureQualification as DssQualification
import eu.europa.esig.dss.model.InMemoryDocument
import eu.europa.esig.dss.policy.ValidationPolicyFacade
import eu.europa.esig.dss.validation.policy.ValidationPolicyLoader
import eu.europa.esig.dss.enumerations.Level
import eu.europa.esig.dss.model.x509.CertificateToken
import eu.europa.esig.dss.spi.validation.CommonCertificateVerifier
import eu.europa.esig.dss.spi.x509.CertificateSource
import eu.europa.esig.dss.spi.x509.CommonTrustedCertificateSource
import eu.europa.esig.dss.validation.SignedDocumentValidator
import eu.europa.esig.dss.validation.reports.Reports
import io.github.areiljan.cmrsign.CmsValidator
import io.github.areiljan.cmrsign.Indication
import io.github.areiljan.cmrsign.Qualification
import io.github.areiljan.cmrsign.SignerIdentity
import io.github.areiljan.cmrsign.Verdict
import java.security.cert.X509Certificate
import java.time.Duration

/**
 * Validates against fixed trust anchors. OCSP responses and CRLs are cached for
 * [revocationCacheTtl] (default 5 minutes; zero disables), so reuse one instance.
 */
class DssCmsValidator @JvmOverloads constructor(
    private val trustedCertificates: List<X509Certificate>,
    revocationCacheTtl: Duration = CachingDataLoader.DEFAULT_TTL,
) : CmsValidator {
    private val revocation = RevocationSources(revocationCacheTtl)

    override fun validate(cms: ByteArray, signedContent: ByteArray): Verdict {
        val trusted = CommonTrustedCertificateSource().apply {
            trustedCertificates.forEach { addCertificate(CertificateToken(it)) }
        }
        return validateCms(trusted, revocation, cms, signedContent)
    }
}

internal fun validateCms(trustSource: CertificateSource, revocation: RevocationSources, cms: ByteArray, signedContent: ByteArray): Verdict {
    val validator = SignedDocumentValidator.fromDocument(InMemoryDocument(cms))
    validator.setDetachedContents(listOf(InMemoryDocument(signedContent)))
    validator.setCertificateVerifier(
        CommonCertificateVerifier().apply {
            setTrustedCertSources(trustSource)
            ocspSource = revocation.ocsp
            crlSource = revocation.crl
            aiaSource = revocation.aia
        },
    )

    val reports = validator.validateDocument(padesPolicy)
    val simple = reports.simpleReport
    val id = requireNotNull(simple.firstSignatureId) { "no signature found in the CMS" }

    return Verdict.from(
        indication = indicationOf(simple.getIndication(id)),
        subIndication = simple.getSubIndication(id)?.name,
        qualification = qualificationOf(simple.getSignatureQualification(id)),
        signer = signerIdentity(reports, id),
        report = reports.xmlValidationReport,
    )
}

private val padesPolicy by lazy {
    val constraints = ValidationPolicyFacade.newFacade().unmarshall(
        requireNotNull(ValidationPolicyFacade::class.java.getResourceAsStream("/policy/constraint.xml")) { "missing DSS default policy" },
    )
    constraints.signatureConstraints.signedAttributes.signingTime.level = Level.WARN
    val xml = ValidationPolicyFacade.newFacade().marshall(constraints)
    ValidationPolicyLoader.fromValidationPolicy(xml.byteInputStream()).create()
}

private fun signerIdentity(reports: Reports, signatureId: String): SignerIdentity {
    val certificateId = reports.simpleReport.getCertificateChain(signatureId)
        ?.certificate?.firstOrNull()?.id
    val certificate = requireNotNull(certificateId?.let { reports.diagnosticData.getCertificateById(it) }) {
        "no signing certificate reported for signature $signatureId"
    }

    return SignerIdentity(subjectName = certificate.certificateDN)
}

private fun indicationOf(dss: DssIndication): Indication = when (dss) {
    DssIndication.TOTAL_PASSED -> Indication.TOTAL_PASSED
    DssIndication.TOTAL_FAILED -> Indication.TOTAL_FAILED
    DssIndication.INDETERMINATE -> Indication.INDETERMINATE
    else -> throw UnsupportedOperationException("unsupported DSS indication: $dss")
}

internal fun qualificationOf(dss: DssQualification?): Qualification = when (dss) {
    DssQualification.QESIG -> Qualification.QESIG
    DssQualification.QESEAL -> Qualification.QESEAL
    DssQualification.UNKNOWN_QC_QSCD -> Qualification.QES
    DssQualification.ADESIG, DssQualification.ADESIG_QC -> Qualification.ADESIG
    DssQualification.ADESEAL, DssQualification.ADESEAL_QC -> Qualification.ADESEAL
    DssQualification.UNKNOWN, DssQualification.UNKNOWN_QC -> Qualification.ADES
    else -> Qualification.NA
}
