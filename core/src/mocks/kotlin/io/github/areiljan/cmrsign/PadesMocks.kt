package io.github.areiljan.cmrsign

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Security
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date

fun keyPair(): KeyPair =
    KeyPairGenerator.getInstance("RSA")
        .apply { initialize(2048) }
        .generateKeyPair()

fun ecKeyPair(curve: String = "secp256r1"): KeyPair =
    KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec(curve)) }
        .generateKeyPair()

@JvmOverloads
fun certificate(keyPair: KeyPair, subject: String = "CN=CMR Sign Test Signer"): X509Certificate {
    val now = System.currentTimeMillis()
    return createCertificate(keyPair, Date(now - DAY_MILLIS), Date(now + TEN_YEARS_MILLIS), subject)
}

fun expiredCertificate(keyPair: KeyPair): X509Certificate {
    val now = System.currentTimeMillis()
    return createCertificate(keyPair, Date(now - 30 * DAY_MILLIS), Date(now - DAY_MILLIS))
}

fun unsignedPdf(): ByteArray =
    requireNotNull(object {}.javaClass.getResourceAsStream("/example-unsigned.pdf")) {
        "missing test resource: example-unsigned.pdf"
    }.use { it.readBytes() }

private fun createCertificate(keyPair: KeyPair, notBefore: Date, notAfter: Date, subjectName: String = "CN=CMR Sign Test Signer"): X509Certificate {
    if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
        Security.addProvider(BouncyCastleProvider())
    }

    val subject = X500Name(subjectName)
    val builder = JcaX509v3CertificateBuilder(
        subject,
        BigInteger.valueOf(System.currentTimeMillis()),
        notBefore,
        notAfter,
        subject,
        keyPair.public,
    )
    val signer = JcaContentSignerBuilder(if (keyPair.public.algorithm == "RSA") "SHA256withRSA" else "SHA256withECDSA")
        .setProvider(BouncyCastleProvider.PROVIDER_NAME)
        .build(keyPair.private)

    return JcaX509CertificateConverter()
        .setProvider(BouncyCastleProvider.PROVIDER_NAME)
        .getCertificate(builder.build(signer))
}

private const val DAY_MILLIS = 24L * 60 * 60 * 1000
private const val TEN_YEARS_MILLIS = 3650L * DAY_MILLIS
