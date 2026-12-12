package io.github.areiljan.cmrsign.cades

import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.verbs.expect
import io.github.areiljan.cmrsign.DocumentToValidate
import io.github.areiljan.cmrsign.Indication
import io.github.areiljan.cmrsign.MediaType
import io.github.areiljan.cmrsign.Qualification
import io.github.areiljan.cmrsign.efti.EftiDataElement
import io.github.areiljan.cmrsign.efti.EftiSignatureStatus
import io.github.areiljan.cmrsign.pades.PadesSigner
import io.github.areiljan.cmrsign.pades.PadesValidator
import io.github.areiljan.cmrsign.smartid.SmartIdClient
import io.github.areiljan.cmrsign.unsignedPdf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File

@EnabledIfEnvironmentVariable(named = "SMARTID_DEMO", matches = "true")
class SmartIdDemoTest {
    private val client = SmartIdClient()

    @Test
    fun `a Smart-ID demo signature is qualified against the Estonian test list and not against the EU lists`() {
        val choice = client.startCertificateChoice("EE", "40504040001")
        val certificate = generateSequence { client.certificateChoice(choice) }.first()
        val signer = PadesSigner.deferred(certificate.identity.certificateChain)
        val prepared = signer.prepare(unsignedPdf())
        val signing = client.startSigning(certificate, prepared.dataToSign, "Allkirjasta CMR")
        val signed = signer.finish(prepared, generateSequence { client.signature(signing.sessionId, certificate, prepared.dataToSign) }.first())
        File("build/smartid-demo-signed.pdf").writeBytes(signed)

        val test = PadesValidator(DssLotlCmsValidator.estonianTestLists()).validate(DocumentToValidate(signed, MediaType.PDF))
        File("build/smartid-demo-report.xml").writeText(test.report)
        val eu = PadesValidator(DssLotlCmsValidator()).validate(DocumentToValidate(signed, MediaType.PDF))
        println("Smart-ID demo: test list ${test.indication} ${test.subIndication} ${test.qualification}, EU lists ${eu.indication} ${eu.subIndication} ${eu.qualification}")

        expect(test.indication).toEqual(Indication.TOTAL_PASSED)
        expect(test.qualification).toEqual(Qualification.QESIG)
        expect(EftiSignatureStatus.from(EftiDataElement.EFTI84_CONSIGNEE, test, "smart-id").atLeastAdvanced).toEqual(true)
        expect(EftiSignatureStatus.from(EftiDataElement.EFTI84_CONSIGNEE, eu, "smart-id").atLeastAdvanced).toEqual(false)
    }
}
