package io.github.areiljan.cmrsign.pades

import ch.tutteli.atrium.api.fluent.en_GB.toBeTheInstance
import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.verbs.expect
import io.github.areiljan.cmrsign.CmsValidator
import io.github.areiljan.cmrsign.DocumentToValidate
import io.github.areiljan.cmrsign.Indication
import io.github.areiljan.cmrsign.MediaType
import io.github.areiljan.cmrsign.Qualification
import io.github.areiljan.cmrsign.SignerIdentity
import io.github.areiljan.cmrsign.Verdict
import io.github.areiljan.cmrsign.certificate
import io.github.areiljan.cmrsign.expiredCertificate
import io.github.areiljan.cmrsign.keyPair
import io.github.areiljan.cmrsign.unsignedPdf
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.pdmodel.PDDocument
import java.io.ByteArrayOutputStream
import org.junit.jupiter.api.Test

class PadesValidatorTest {
    private val keyPair = keyPair()
    private val signed = PadesSigner(keyPair.private, listOf(certificate(keyPair))).sign(unsignedPdf(), "Test Signer")
    private val passed = Verdict.from(Indication.TOTAL_PASSED, null, Qualification.NA, SignerIdentity("Test Signer"), "report")
    private val validator = PadesValidator(CmsValidator { _, _ -> passed })

    @Test
    fun `intact pdf keeps the cms verdict`() {
        expect(validator.validate(DocumentToValidate(signed, MediaType.PDF))).toBeTheInstance(passed)
    }

    @Test
    fun `validates pdf bytes directly so Java callers need no MediaType`() {
        expect(validator.validate(signed)).toBeTheInstance(passed)
    }

    @Test
    fun `a claimed signing time outside the certificate validity is not accepted`() {
        val expiredKeys = keyPair()
        val signedWithExpired = PadesSigner(expiredKeys.private, listOf(expiredCertificate(expiredKeys))).sign(unsignedPdf(), "Test Signer")

        val verdict = validator.validate(signedWithExpired)

        expect(verdict.indication).toEqual(Indication.INDETERMINATE)
        expect(verdict.subIndication).toEqual(PadesValidator.SIG_CONSTRAINTS_FAILURE)
    }

    @Test
    fun `a later update that only adds PAdES validation material keeps the verdict`() {
        expect(validator.validate(updated(signed) { addDss(it) })).toBeTheInstance(passed)
    }

    @Test
    fun `validation material does not excuse another catalog change`() {
        val verdict = validator.validate(updated(signed) {
            addDss(it)
            it.documentCatalog.cosObject.setName(COSName.PAGE_MODE, "UseOutlines")
        })

        expect(verdict.subIndication).toEqual(PadesValidator.FORMAT_FAILURE)
    }

    @Test
    fun `validation material does not excuse a changed page`() {
        val verdict = validator.validate(updated(signed) {
            addDss(it)
            it.getPage(0).cosObject.setInt(COSName.ROTATE, 90)
            it.getPage(0).cosObject.isNeedToBeUpdated = true
            it.pages.cosObject.isNeedToBeUpdated = true
        })

        expect(verdict.subIndication).toEqual(PadesValidator.FORMAT_FAILURE)
    }

    private fun updated(pdf: ByteArray, change: (PDDocument) -> Unit): ByteArray =
        ByteArrayOutputStream().also { out -> PDDocument.load(pdf).use { change(it); it.saveIncremental(out) } }.toByteArray()
            .also { require(it.size > pdf.size) { "the update wrote nothing" } }

    private fun addDss(document: PDDocument) {
        val certificate = COSStream().apply { createOutputStream().use { it.write(byteArrayOf(1, 2, 3)) } }
        val dss = COSDictionary().apply { setItem(COSName.getPDFName("Certs"), COSArray().apply { add(certificate) }) }
        document.documentCatalog.cosObject.setItem(COSName.getPDFName("DSS"), dss)
        document.documentCatalog.cosObject.isNeedToBeUpdated = true
        dss.isNeedToBeUpdated = true
    }

    @Test
    fun `unsigned incremental update fails even when the cms passes`() {
        val updated = ByteArrayOutputStream()
        PDDocument.load(signed).use {
            it.documentInformation.title = "changed after signing"
            it.documentInformation.cosObject.isNeedToBeUpdated = true
            it.saveIncremental(updated)
        }

        val verdict = validator.validate(DocumentToValidate(updated.toByteArray(), MediaType.PDF))

        expect(verdict.indication).toEqual(Indication.TOTAL_FAILED)
        expect(verdict.subIndication).toEqual(PadesValidator.FORMAT_FAILURE)
    }
}
