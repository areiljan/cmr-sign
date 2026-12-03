package io.github.areiljan.cmrsign.pades

import io.github.areiljan.cmrsign.SignatureAlgorithm
import io.github.areiljan.cmrsign.SignerIdentity
import io.github.areiljan.cmrsign.SigningProvider
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1String
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.DERSet
import org.bouncycastle.asn1.cms.Attribute
import org.bouncycastle.asn1.cms.AttributeTable
import org.bouncycastle.asn1.cms.CMSAttributes
import org.bouncycastle.asn1.ess.ESSCertIDv2
import org.bouncycastle.asn1.ess.SigningCertificateV2
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cms.CMSAttributeTableGenerator
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.DigestCalculator
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import org.bouncycastle.util.encoders.Hex
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.PrivateKey
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Calendar

class PadesSigner private constructor(
    private val certificateChain: List<X509Certificate>,
    private val contentSigner: () -> ContentSigner,
) {
    constructor(privateKey: PrivateKey, certificateChain: List<X509Certificate>) : this(
        certificateChain,
        {
            JcaContentSignerBuilder(SignatureAlgorithm.forCertificate(certificateChain.first()).jcaName)
                .setProvider(BouncyCastleProvider.PROVIDER_NAME).build(privateKey)
        },
    )

    init {
        require(certificateChain.isNotEmpty()) { "certificate chain must not be empty" }
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(BouncyCastleProvider())
        }
    }

    /**
     * Signs [pdf] as an incremental update. The signature dictionary's `/Name` is the signing
     * certificate's CN: the field is not covered by the signature, so it must not claim anyone
     * other than the certificate's subject (an e-seal names the organisation, not the user who acted).
     */
    fun sign(pdf: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        PDDocument.load(pdf).use { document ->
            val signature = signatureFor(commonName(certificateChain.first()))
            document.addSignature(signature) { content -> buildCms(content.readBytes()) }
            document.saveIncremental(output)
        }
        return output.toByteArray()
    }

    /**
     * First half of a signature whose value arrives later, for example after the signer approves the
     * hash at a remote provider. The returned PDF carries an empty signature placeholder; pass the
     * provider's signature over [PreparedSignature.dataToSign] to [finish].
     */
    fun prepare(pdf: ByteArray): PreparedSignature {
        val output = ByteArrayOutputStream()
        val dataToSign = PDDocument.load(pdf).use { document ->
            document.addSignature(signatureFor(commonName(certificateChain.first())))
            val external = document.saveIncrementalForExternalSigning(output)
            dataToSign(external.content.readBytes()).also { external.setSignature(ByteArray(0)) }
        }
        return PreparedSignature(output.toByteArray(), dataToSign)
    }

    private fun dataToSign(content: ByteArray): ByteArray {
        var captured: ByteArray? = null
        buildCms(content, delegating(algorithm) { captured = it; ByteArray(0) })
        return requireNotNull(captured)
    }

    /** Embeds [signatureValue], computed over [PreparedSignature.dataToSign], into the prepared PDF. */
    fun finish(prepared: PreparedSignature, signatureValue: ByteArray): ByteArray {
        val pdf = prepared.pdf
        val byteRange = PDDocument.load(pdf).use { it.lastSignatureDictionary.byteRange }
        require(byteRange.size == 4) { "prepared PDF has no signature byte range" }
        val content = pdf.copyOfRange(byteRange[0], byteRange[0] + byteRange[1]) +
            pdf.copyOfRange(byteRange[2], byteRange[2] + byteRange[3])
        require(dataToSign(content).contentEquals(prepared.dataToSign)) { "prepared signature does not belong to this certificate chain" }
        val cms = buildCms(content, delegating(algorithm) { signatureValue })
        val start = byteRange[1] + 1
        val placeholder = byteRange[2] - 1 - start
        val hex = Hex.toHexString(cms).uppercase().toByteArray(Charsets.US_ASCII)
        require(hex.size <= placeholder) { "CMS signature (${cms.size} bytes) does not fit the placeholder" }
        require((start until start + placeholder).all { pdf[it] == '0'.code.toByte() }) { "prepared PDF is already signed" }
        return pdf.copyOf().also { hex.copyInto(it, start) }
    }

    @Deprecated("The signer name comes from the signing certificate; the argument is ignored", ReplaceWith("sign(pdf)"))
    fun sign(pdf: ByteArray, @Suppress("UNUSED_PARAMETER") signerName: String): ByteArray = sign(pdf)

    private fun signatureFor(signerName: String) = PDSignature().apply {
        setFilter(PDSignature.FILTER_ADOBE_PPKLITE)
        setSubFilter(PDSignature.SUBFILTER_ETSI_CADES_DETACHED)
        name = signerName
        reason = "cmr-sign"
        signDate = Calendar.getInstance()
    }

    private fun commonName(certificate: X509Certificate): String =
        X500Name.getInstance(certificate.subjectX500Principal.encoded).getRDNs(BCStyle.CN).firstOrNull()
            ?.first?.value?.let { (it as? ASN1String)?.string ?: IETFUtils.valueToString(it) }
            ?: certificate.subjectX500Principal.name

    private fun buildCms(content: ByteArray, signer: ContentSigner = contentSigner()): ByteArray {
        try {
            val signerCertificate = certificateChain.first()
            val generator = CMSSignedDataGenerator()
            generator.addSignerInfoGenerator(
                JcaSignerInfoGeneratorBuilder(digestCalculatorProvider())
                    .setSignedAttributeGenerator(signingCertificateAttributes(signerCertificate))
                    .build(signer, signerCertificate)
            )
            generator.addCertificates(JcaCertStore(certificateChain))
            return generator.generate(CMSProcessableByteArray(content), false).encoded
        } catch (e: Exception) {
            throw IOException("failed to build CMS signature", e)
        }
    }

    private fun digestCalculatorProvider() =
        JcaDigestCalculatorProviderBuilder()
            .setProvider(BouncyCastleProvider.PROVIDER_NAME)
            .build()

    private fun signingCertificateAttributes(certificate: X509Certificate): CMSAttributeTableGenerator {
        val digestCalculator: DigestCalculator = digestCalculatorProvider()
            .get(AlgorithmIdentifier(NISTObjectIdentifiers.id_sha256))
        digestCalculator.outputStream.use { it.write(certificate.encoded) }

        val attribute = Attribute(
            PKCSObjectIdentifiers.id_aa_signingCertificateV2,
            DERSet(SigningCertificateV2(ESSCertIDv2(digestCalculator.digest))),
        )
        val vector = ASN1EncodableVector().apply { add(attribute) }
        val defaults = DefaultSignedAttributeTableGenerator(AttributeTable(vector))
        return CMSAttributeTableGenerator { parameters -> defaults.getAttributes(parameters).remove(CMSAttributes.signingTime) }
    }

    private val algorithm get() = SignatureAlgorithm.forCertificate(certificateChain.first())

    private class DelegatingContentSigner(
        private val algorithm: SignatureAlgorithm,
        private val sign: (ByteArray) -> ByteArray,
    ) : ContentSigner {
        private val buffer = ByteArrayOutputStream()

        override fun getOutputStream() = buffer

        override fun getAlgorithmIdentifier() = when (algorithm) {
            SignatureAlgorithm.RSA_SHA256 -> AlgorithmIdentifier(PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE)
            SignatureAlgorithm.ECDSA_SHA256 -> AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
        }

        override fun getSignature(): ByteArray = sign(buffer.toByteArray()).let {
            if (algorithm == SignatureAlgorithm.ECDSA_SHA256 && it.isNotEmpty()) EcdsaSignature.toDer(it) else it
        }
    }

    companion object {
        private fun delegating(algorithm: SignatureAlgorithm, sign: (ByteArray) -> ByteArray): ContentSigner =
            DelegatingContentSigner(algorithm, sign)

        @JvmStatic
        fun forProvider(provider: SigningProvider, session: String, identity: SignerIdentity): PadesSigner {
            require(identity.certificateChain.isNotEmpty()) { "signer identity must contain a certificate chain" }
            val algorithm = SignatureAlgorithm.forCertificate(identity.certificateChain.first())
            return PadesSigner(identity.certificateChain) { delegating(algorithm) { provider.sign(session, it) } }
        }

        /** A signer for [prepare] and [finish] only: the signature value comes from outside. */
        @JvmStatic
        fun deferred(certificateChain: List<X509Certificate>): PadesSigner =
            PadesSigner(certificateChain) { throw UnsupportedOperationException("a deferred signer only prepares and finishes signatures") }
    }
}

/** A PDF with an empty signature placeholder and the bytes the signer's key has to sign. */
class PreparedSignature(val pdf: ByteArray, val dataToSign: ByteArray)
