package io.github.areiljan.cmrsign.pades

import ch.tutteli.atrium.api.fluent.en_GB.toBeGreaterThan
import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.verbs.expect
import io.github.areiljan.cmrsign.certificate
import io.github.areiljan.cmrsign.ecKeyPair
import io.github.areiljan.cmrsign.keyPair
import io.github.areiljan.cmrsign.unsignedPdf
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import org.bouncycastle.asn1.ASN1InputStream
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.ess.SigningCertificateV2
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.cms.CMSSignedData
import org.junit.jupiter.api.Test
import java.security.MessageDigest

class PadesSignerTest {
    @Test
    fun `sign pdf`() {
        val keyPair = keyPair()
        val certificate = certificate(keyPair)
        val unsigned = unsignedPdf()

        val signed = PadesSigner(keyPair.private, listOf(certificate)).sign(unsigned)

        expect(signed.size).toBeGreaterThan(unsigned.size)
        PDDocument.load(signed).use { document ->
            expect(document.signatureDictionaries.size).toEqual(1)
            expect(document.signatureDictionaries.first().subFilter).toEqual(PDSignature.SUBFILTER_ETSI_CADES_DETACHED.name)
        }
    }

    @Test
    fun `names the certificate subject, not the user who triggered an e-seal`() {
        val keyPair = keyPair()

        @Suppress("DEPRECATION")
        val signed = PadesSigner(keyPair.private, listOf(certificate(keyPair))).sign(unsignedPdf(), "Platform User")

        PDDocument.load(signed).use { expect(it.lastSignatureDictionary.name).toEqual("CMR Sign Test Signer") }
    }

    @Test
    fun `the name keeps commas and brackets from the certificate unescaped`() {
        val keyPair = keyPair()

        val signed = PadesSigner(keyPair.private, listOf(certificate(keyPair, "CN=eSigner.com (Esigner\\, LLC),O=Esigner"))).sign(unsignedPdf())

        PDDocument.load(signed).use { expect(it.lastSignatureDictionary.name).toEqual("eSigner.com (Esigner, LLC)") }
    }

    @Test
    fun `signed attributes bind the signing certificate by its sha-256 hash`() {
        val keyPair = keyPair()
        val certificate = certificate(keyPair)

        val signed = PadesSigner(keyPair.private, listOf(certificate)).sign(unsignedPdf())

        val attribute = cmsOf(signed).signerInfos.signers.single().signedAttributes
            .get(PKCSObjectIdentifiers.id_aa_signingCertificateV2)
        val certId = SigningCertificateV2.getInstance(attribute.attrValues.getObjectAt(0)).certs.single()
        expect(certId.certHash.toList())
            .toEqual(MessageDigest.getInstance("SHA-256").digest(certificate.encoded).toList())
    }

    @Test
    fun `leaves the signing time to the PDF signature dictionary as PAdES requires`() {
        val keyPair = keyPair()

        val signed = PadesSigner(keyPair.private, listOf(certificate(keyPair))).sign(unsignedPdf())

        expect(cmsOf(signed).signerInfos.signers.single().signedAttributes.get(CMSAttributes.signingTime)).toEqual(null)
        PDDocument.load(signed).use { expect(it.lastSignatureDictionary.signDate != null).toEqual(true) }
    }

    @Test
    fun `an EC key produces an ECDSA signature`() {
        val keys = ecKeyPair("secp384r1")

        val signer = cmsOf(PadesSigner(keys.private, listOf(certificate(keys))).sign(unsignedPdf())).signerInfos.signers.single()

        expect(signer.encryptionAlgOID).toEqual("1.2.840.10045.4.3.2")
        expect(signer.digestAlgOID).toEqual("2.16.840.1.101.3.4.2.1")
    }

    private fun cmsOf(pdf: ByteArray): CMSSignedData = PDDocument.load(pdf).use {
        val contents = it.lastSignatureDictionary.getContents(pdf)
        CMSSignedData(ASN1InputStream(contents).use { asn1 -> asn1.readObject().encoded })
    }
}
