package io.github.areiljan.cmrsign.cades

import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.verbs.expect
import io.github.areiljan.cmrsign.DocumentToValidate
import io.github.areiljan.cmrsign.Indication
import io.github.areiljan.cmrsign.MediaType
import io.github.areiljan.cmrsign.Qualification
import io.github.areiljan.cmrsign.SignatureAlgorithm
import io.github.areiljan.cmrsign.efti.EftiDataElement
import io.github.areiljan.cmrsign.efti.EftiSignatureStatus
import io.github.areiljan.cmrsign.pades.PadesSigner
import io.github.areiljan.cmrsign.pades.PadesValidator
import io.github.areiljan.cmrsign.unsignedPdf
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.x509.AccessDescription
import org.bouncycastle.asn1.x509.AuthorityInformationAccess
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File
import java.net.URI
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

@EnabledIfEnvironmentVariable(named = "PKCS11_SLOT", matches = "\\d+")
class Pkcs11ProbeTest {
    private val library = System.getenv("PKCS11_LIBRARY") ?: "/usr/lib/opensc-pkcs11.so"
    private val slot = System.getenv("PKCS11_SLOT").toInt()

    @Test
    fun `a qualified certificate on a smart card signs a pdf that the EU trusted lists accept`() {
        val validator = DssLotlCmsValidator()
        val provider = java.security.Security.getProvider("SunPKCS11")
            .configure("--name=cmrsign\nlibrary=$library\nslotListIndex=$slot")
        val keyStore = KeyStore.getInstance("PKCS11", provider)
        keyStore.load(null, requireNotNull(System.getenv("PKCS11_PIN")?.takeIf { it.isNotBlank() }) { "PKCS11_PIN is not set" }.toCharArray())

        val alias = keyStore.aliases().toList().single { (keyStore.getCertificate(it) as X509Certificate).keyUsage?.get(1) == true }
        val certificate = keyStore.getCertificate(alias) as X509Certificate
        val chain = listOf(certificate) + listOfNotNull(issuer(certificate))
        val signer = PadesSigner.deferred(chain)

        val prepared = signer.prepare(unsignedPdf())
        val value = Signature.getInstance(SignatureAlgorithm.forCertificate(certificate).jcaName, provider).run {
            initSign(keyStore.getKey(alias, null) as PrivateKey)
            update(prepared.dataToSign)
            sign()
        }
        val signed = signer.finish(prepared, value)
        File("build/pkcs11-probe-signed.pdf").writeBytes(signed)

        val verdict = PadesValidator(validator).validate(DocumentToValidate(signed, MediaType.PDF))
        File("build/pkcs11-probe-report.xml").writeText(verdict.report)
        val efti = EftiSignatureStatus.from(EftiDataElement.EFTI65_SENDER, verdict, "probe")
        println("PKCS#11 probe: ${verdict.indication} ${verdict.subIndication} ${verdict.qualification}, eFTI attested: ${efti.atLeastAdvanced}")

        expect(verdict.indication).toEqual(Indication.TOTAL_PASSED)
        expect(verdict.qualification).toEqual(Qualification.QESIG)
        expect(efti.atLeastAdvanced).toEqual(true)
    }

    private fun issuer(certificate: X509Certificate): X509Certificate? {
        val extension = certificate.getExtensionValue(Extension.authorityInfoAccess.id) ?: return null
        val url = AuthorityInformationAccess.getInstance(ASN1OctetString.getInstance(extension).octets).accessDescriptions
            .firstOrNull { it.accessMethod == AccessDescription.id_ad_caIssuers && it.accessLocation.tagNo == GeneralName.uniformResourceIdentifier }
            ?.accessLocation?.name?.toString() ?: return null
        return URI(url).toURL().openStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }
    }
}
