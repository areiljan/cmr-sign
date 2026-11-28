package io.github.areiljan.cmrsign.pades

import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.DERSequence
import java.math.BigInteger

/** CMS needs a DER `SEQUENCE { r, s }`; some providers return the raw `r || s` concatenation instead. */
internal object EcdsaSignature {
    fun toDer(signature: ByteArray): ByteArray {
        if (isDer(signature)) return signature
        require(signature.isNotEmpty() && signature.size % 2 == 0) { "ECDSA signature is neither DER nor r||s (${signature.size} bytes)" }
        val half = signature.size / 2
        return DERSequence(
            arrayOf(
                ASN1Integer(BigInteger(1, signature.copyOfRange(0, half))),
                ASN1Integer(BigInteger(1, signature.copyOfRange(half, signature.size))),
            ),
        ).encoded
    }

    private fun isDer(signature: ByteArray): Boolean = runCatching {
        val sequence = ASN1Sequence.getInstance(signature)
        sequence.size() == 2 && sequence.all { it is ASN1Integer } && sequence.encoded.contentEquals(signature)
    }.getOrDefault(false)
}
