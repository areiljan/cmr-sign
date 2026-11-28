package io.github.areiljan.cmrsign

import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.fluent.en_GB.toThrow
import ch.tutteli.atrium.api.verbs.expect
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

class SignatureAlgorithmTest {
    @Test
    fun `an RSA key signs with RSA`() {
        expect(SignatureAlgorithm.forKey(keyPair().public)).toEqual(SignatureAlgorithm.RSA_SHA256)
    }

    @Test
    fun `an EC key signs with ECDSA on any NIST curve`() {
        expect(SignatureAlgorithm.forKey(ecKeyPair("secp256r1").public)).toEqual(SignatureAlgorithm.ECDSA_SHA256)
        expect(SignatureAlgorithm.forKey(ecKeyPair("secp384r1").public)).toEqual(SignatureAlgorithm.ECDSA_SHA256)
    }

    @Test
    fun `another key type is rejected`() {
        val ed25519 = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public

        expect { SignatureAlgorithm.forKey(ed25519) }.toThrow<UnsupportedOperationException>()
    }

    private fun ecKeyPair(curve: String) =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()
}
