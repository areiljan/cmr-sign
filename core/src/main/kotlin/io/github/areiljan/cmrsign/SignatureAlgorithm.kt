package io.github.areiljan.cmrsign

import java.security.PublicKey
import java.security.cert.X509Certificate

/** The signature algorithm follows the signer's key; callers never choose it. Digest is SHA-256. */
enum class SignatureAlgorithm(val jcaName: String, val oid: String) {
    RSA_SHA256("SHA256withRSA", "1.2.840.113549.1.1.11"),
    ECDSA_SHA256("SHA256withECDSA", "1.2.840.10045.4.3.2");

    companion object {
        const val SHA256_OID = "2.16.840.1.101.3.4.2.1"

        @JvmStatic
        fun forKey(key: PublicKey): SignatureAlgorithm = when (key.algorithm) {
            "RSA" -> RSA_SHA256
            "EC", "ECDSA" -> ECDSA_SHA256
            else -> throw UnsupportedOperationException("unsupported signing key algorithm: ${key.algorithm}")
        }

        @JvmStatic
        fun forCertificate(certificate: X509Certificate): SignatureAlgorithm = forKey(certificate.publicKey)
    }
}
