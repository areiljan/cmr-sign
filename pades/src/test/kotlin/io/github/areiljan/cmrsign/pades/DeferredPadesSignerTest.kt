package io.github.areiljan.cmrsign.pades

import ch.tutteli.atrium.api.fluent.en_GB.messageToContain
import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.fluent.en_GB.toThrow
import ch.tutteli.atrium.api.verbs.expect
import io.github.areiljan.cmrsign.CmsValidator
import io.github.areiljan.cmrsign.Indication
import io.github.areiljan.cmrsign.Qualification
import io.github.areiljan.cmrsign.SignerIdentity
import io.github.areiljan.cmrsign.Verdict
import io.github.areiljan.cmrsign.certificate
import io.github.areiljan.cmrsign.ecKeyPair
import io.github.areiljan.cmrsign.keyPair
import io.github.areiljan.cmrsign.unsignedPdf
import org.apache.pdfbox.pdmodel.PDDocument
import org.bouncycastle.asn1.ASN1InputStream
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.junit.jupiter.api.Test
import java.security.KeyPair
import java.security.Signature

class DeferredPadesSignerTest {
    @Test
    fun `an RSA signature computed outside completes a verifiable PAdES signature`() {
        val keys = keyPair()
        val certificate = certificate(keys)
        val signer = PadesSigner.deferred(listOf(certificate))

        val prepared = signer.prepare(unsignedPdf())
        val signed = signer.finish(prepared, sign(keys, "SHA256withRSA", prepared.dataToSign))

        expect(verifies(signed)).toEqual(true)
        expect(PadesValidator(passing).validate(signed).indication).toEqual(Indication.TOTAL_PASSED)
    }

    @Test
    fun `a raw r-s ECDSA value is converted to DER`() {
        val keys = ecKeyPair()
        val signer = PadesSigner.deferred(listOf(certificate(keys)))

        val prepared = signer.prepare(unsignedPdf())
        val signed = signer.finish(prepared, sign(keys, "SHA256withECDSAinP1363Format", prepared.dataToSign))

        expect(verifies(signed)).toEqual(true)
    }

    @Test
    fun `the prepared PDF can wait in storage and be finished by a new signer instance`() {
        val keys = keyPair()
        val chain = listOf(certificate(keys))
        val prepared = PadesSigner.deferred(chain).prepare(unsignedPdf())
        val restored = PreparedSignature(prepared.pdf.copyOf(), prepared.dataToSign.copyOf())

        val signed = PadesSigner.deferred(chain).finish(restored, sign(keys, "SHA256withRSA", restored.dataToSign))

        expect(verifies(signed)).toEqual(true)
    }

    @Test
    fun `a different certificate cannot finish someone else's prepared signature`() {
        val keys = keyPair()
        val prepared = PadesSigner.deferred(listOf(certificate(keys))).prepare(unsignedPdf())
        val other = keyPair()

        expect { PadesSigner.deferred(listOf(certificate(other))).finish(prepared, sign(other, "SHA256withRSA", prepared.dataToSign)) }
            .toThrow<IllegalArgumentException> { messageToContain("does not belong") }
    }

    @Test
    fun `a finished PDF is not signed a second time`() {
        val keys = keyPair()
        val signer = PadesSigner.deferred(listOf(certificate(keys)))
        val prepared = signer.prepare(unsignedPdf())
        val signed = signer.finish(prepared, sign(keys, "SHA256withRSA", prepared.dataToSign))

        expect { signer.finish(PreparedSignature(signed, prepared.dataToSign), ByteArray(256)) }
            .toThrow<IllegalArgumentException> { messageToContain("already signed") }
    }

    @Test
    fun `a deferred signer does not sign by itself`() {
        expect { PadesSigner.deferred(listOf(certificate(keyPair()))).sign(unsignedPdf()) }.toThrow<Exception>()
    }

    private val passing = CmsValidator { _, _ -> Verdict.from(Indication.TOTAL_PASSED, null, Qualification.NA, SignerIdentity("Test Signer"), "report") }

    private fun sign(keys: KeyPair, algorithm: String, data: ByteArray): ByteArray =
        Signature.getInstance(algorithm).run {
            initSign(keys.private)
            update(data)
            sign()
        }

    private fun verifies(pdf: ByteArray): Boolean = PDDocument.load(pdf).use { document ->
        val dictionary = document.lastSignatureDictionary
        val cms = CMSSignedData(
            CMSProcessableByteArray(dictionary.getSignedContent(pdf)),
            ASN1InputStream(dictionary.getContents(pdf)).use { it.readObject().encoded },
        )
        val certificate = cms.certificates.getMatches(null).single()
        cms.signerInfos.signers.single().verify(JcaSimpleSignerInfoVerifierBuilder().build(certificate))
    }
}
