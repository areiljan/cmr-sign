package io.github.areiljan.cmrsign.cades

import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.verbs.expect
import io.github.areiljan.cmrsign.Indication
import io.github.areiljan.cmrsign.ProviderSession
import io.github.areiljan.cmrsign.SessionStatus
import io.github.areiljan.cmrsign.SignerIdentity
import io.github.areiljan.cmrsign.SigningProvider
import io.github.areiljan.cmrsign.certificate
import io.github.areiljan.cmrsign.ecKeyPair
import io.github.areiljan.cmrsign.pades.PadesSigner
import io.github.areiljan.cmrsign.pades.PadesValidator
import io.github.areiljan.cmrsign.unsignedPdf
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.security.KeyPair
import java.security.Signature

class EcdsaRoundTripTest {
    @ParameterizedTest
    @ValueSource(strings = ["secp256r1", "secp384r1"])
    fun `an EC key signs a PDF that DSS accepts`(curve: String) {
        val keys = ecKeyPair(curve)
        val certificate = certificate(keys)

        val signed = PadesSigner(keys.private, listOf(certificate)).sign(unsignedPdf(), "EC Signer")

        expect(PadesValidator(DssCmsValidator(listOf(certificate))).validate(signed).indication).toEqual(Indication.TOTAL_PASSED)
    }

    @ParameterizedTest
    @ValueSource(strings = ["SHA256withECDSA", "SHA256withECDSAinP1363Format"])
    fun `a provider may return a DER or a raw r||s ECDSA signature`(format: String) {
        val provider = EcProvider(ecKeyPair("secp256r1"), format)
        val identity = provider.completeSession("session")

        val signed = PadesSigner.forProvider(provider, "session", identity).sign(unsignedPdf(), "EC Signer")

        expect(PadesValidator(DssCmsValidator(identity.certificateChain)).validate(signed).indication).toEqual(Indication.TOTAL_PASSED)
    }

    private class EcProvider(private val keys: KeyPair, private val format: String) : SigningProvider {
        private val certificate = certificate(keys)

        override fun startSession(signer: String) = ProviderSession("session", SessionStatus.AUTHORIZED)

        override fun session(session: String) = ProviderSession(session, SessionStatus.AUTHORIZED)

        override fun completeSession(session: String) = SignerIdentity(certificate.subjectX500Principal.name, listOf(certificate))

        override fun sign(session: String, dataToSign: ByteArray): ByteArray = Signature.getInstance(format).run {
            initSign(keys.private)
            update(dataToSign)
            sign()
        }
    }
}
