package io.github.areiljan.cmrsign.pades

import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.fluent.en_GB.toThrow
import ch.tutteli.atrium.api.verbs.expect
import io.github.areiljan.cmrsign.ecKeyPair
import org.junit.jupiter.api.Test
import java.security.Signature

class EcdsaSignatureTest {
    private val keys = ecKeyPair("secp256r1")
    private val data = "data to sign".toByteArray()

    @Test
    fun `a DER signature passes through unchanged`() {
        val der = sign("SHA256withECDSA")

        expect(EcdsaSignature.toDer(der).toList()).toEqual(der.toList())
    }

    @Test
    fun `a raw r||s signature becomes DER that verifies`() {
        val raw = sign("SHA256withECDSAinP1363Format")

        expect(verify(EcdsaSignature.toDer(raw))).toEqual(true)
    }

    @Test
    fun `an odd-length value is rejected`() {
        expect { EcdsaSignature.toDer(byteArrayOf(1, 2, 3)) }.toThrow<IllegalArgumentException>()
    }

    private fun sign(algorithm: String) = Signature.getInstance(algorithm).run {
        initSign(keys.private)
        update(data)
        sign()
    }

    private fun verify(der: ByteArray) = Signature.getInstance("SHA256withECDSA").run {
        initVerify(keys.public)
        update(data)
        verify(der)
    }
}
