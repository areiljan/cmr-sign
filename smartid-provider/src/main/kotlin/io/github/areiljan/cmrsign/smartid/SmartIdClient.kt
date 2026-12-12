package io.github.areiljan.cmrsign.smartid

import io.github.areiljan.cmrsign.SignatureAlgorithm
import io.github.areiljan.cmrsign.SignerIdentity
import io.github.areiljan.cmrsign.SignerKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers.ofString
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.Base64

/**
 * Client for the Smart-ID RP API v3 notification flow. Signing takes two sessions, because the
 * certificate must be in the signed attributes before the digest exists: a certificate choice
 * by national identity number, then a signature over the prepared data by document number. Both
 * are polled with [certificateChoice] and [signature], which return null while the user has not
 * answered yet. Defaults point at SK's public demo environment.
 */
class SmartIdClient @JvmOverloads constructor(
    private val apiUrl: String = DEMO_URL,
    private val relyingPartyUuid: String = DEMO_RELYING_PARTY_UUID,
    private val relyingPartyName: String = DEMO_RELYING_PARTY_NAME,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    private val certificateFactory = CertificateFactory.getInstance("X.509")

    /** Sends the user a notification to pick the signing certificate; returns the session ID. */
    fun startCertificateChoice(country: String, nationalIdentityNumber: String): String {
        require(country.matches(Regex("[A-Z]{2}"))) { "country must be a two-letter ISO code" }
        require(nationalIdentityNumber.matches(Regex("[0-9A-Za-z-]{4,30}"))) { "invalid national identity number" }
        val body = json.encodeToString(CertificateChoiceRequest(relyingPartyUuid, relyingPartyName))
        val path = "/signature/certificate-choice/notification/etsi/PNO$country-${encode(nationalIdentityNumber)}"
        return json.decodeFromString<SessionResponse>(post(path, body)).sessionID
    }

    @JvmOverloads
    fun certificateChoice(sessionId: String, timeout: Duration = DEFAULT_POLL): SmartIdCertificate? {
        val status = poll(sessionId, timeout) ?: return null
        val documentNumber = requireNotNull(status.result?.documentNumber) { "Smart-ID returned no document number" }
        val certificate = certificate(requireNotNull(status.cert) { "Smart-ID returned no certificate" })
        return SmartIdCertificate(
            documentNumber,
            SignerIdentity(certificate.subjectX500Principal.name, listOf(certificate), "smart-id", SignerKind.PERSON),
        )
    }

    /** Asks the user to confirm [displayText] and sign [dataToSign] with PIN2; show [SmartIdSigning.verificationCode]. */
    fun startSigning(certificate: SmartIdCertificate, dataToSign: ByteArray, displayText: String): SmartIdSigning {
        require(displayText.isNotBlank() && displayText.length <= 60) { "display text must be 1 to 60 characters" }
        val interactions = json.encodeToString(listOf(Interaction("displayTextAndPIN", displayText)))
        val body = json.encodeToString(
            SignatureRequest(
                relyingPartyUUID = relyingPartyUuid,
                relyingPartyName = relyingPartyName,
                signatureProtocolParameters = SignatureProtocolParameters(Base64.getEncoder().encodeToString(sha256(dataToSign))),
                interactions = Base64.getEncoder().encodeToString(interactions.toByteArray()),
            ),
        )
        val response = json.decodeFromString<SignatureResponse>(post("/signature/notification/document/${encode(certificate.documentNumber)}", body))
        return SmartIdSigning(response.sessionID, response.vc.value)
    }

    /** The raw signature value once the user has signed, checked against the chosen certificate. */
    @JvmOverloads
    fun signature(sessionId: String, certificate: SmartIdCertificate, dataToSign: ByteArray, timeout: Duration = DEFAULT_POLL): ByteArray? {
        val status = poll(sessionId, timeout) ?: return null
        if (status.result?.documentNumber != certificate.documentNumber) throw IOException("Smart-ID signed with another document")
        if (status.signatureProtocol != SIGNATURE_PROTOCOL) throw IOException("unexpected signature protocol ${status.signatureProtocol}")
        val signature = requireNotNull(status.signature?.value) { "Smart-ID returned no signature" }
        if (status.signature.signatureAlgorithm != SIGNATURE_ALGORITHM) throw IOException("unexpected signature algorithm ${status.signature.signatureAlgorithm}")
        val signer = certificate.identity.certificateChain.first()
        if (status.cert != null && !certificate(status.cert).encoded.contentEquals(signer.encoded)) {
            throw IOException("Smart-ID signed with another certificate")
        }
        val value = Base64.getDecoder().decode(signature)
        val valid = Signature.getInstance(SignatureAlgorithm.RSA_SHA256.jcaName).run {
            initVerify(signer.publicKey)
            update(dataToSign)
            verify(value)
        }
        if (!valid) throw IOException("Smart-ID signature does not verify with the chosen certificate")
        return value
    }

    private fun poll(sessionId: String, timeout: Duration): SessionStatus? {
        require(sessionId.matches(Regex("[0-9a-fA-F-]{36}"))) { "invalid session ID" }
        val request = HttpRequest.newBuilder(URI.create("$apiUrl/session/$sessionId?timeoutMs=${timeout.toMillis()}"))
            .timeout(timeout.plusSeconds(10))
            .GET()
            .build()
        val status = json.decodeFromString<SessionStatus>(send(request))
        if (status.state == "RUNNING") return null
        val endResult = status.result?.endResult
        if (endResult != "OK") throw SmartIdException(endResult ?: "UNKNOWN")
        return status
    }

    private fun certificate(cert: SessionCertificate): X509Certificate {
        if (cert.certificateLevel != CERTIFICATE_LEVEL) throw IOException("Smart-ID certificate level is ${cert.certificateLevel}")
        return certificateFactory.generateCertificate(Base64.getDecoder().decode(cert.value).inputStream()) as X509Certificate
    }

    private fun post(path: String, body: String): String = send(
        HttpRequest.newBuilder(URI.create("$apiUrl$path"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .POST(BodyPublishers.ofString(body))
            .build(),
    )

    private fun send(request: HttpRequest): String {
        val response = http.send(request, ofString())
        if (response.statusCode() !in 200..299) {
            throw IOException("Smart-ID call to ${request.uri().path} failed with HTTP ${response.statusCode()}: ${response.body()}")
        }
        return response.body()
    }

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    companion object {
        const val DEMO_URL = "https://sid.demo.sk.ee/smart-id-rp/v3"
        const val DEMO_RELYING_PARTY_UUID = "00000000-0000-4000-8000-000000000000"
        const val DEMO_RELYING_PARTY_NAME = "DEMO"
        private const val CERTIFICATE_LEVEL = "QUALIFIED"
        private const val SIGNATURE_PROTOCOL = "RAW_DIGEST_SIGNATURE"
        private const val SIGNATURE_ALGORITHM = "sha256WithRSAEncryption"
        private val DEFAULT_POLL: Duration = Duration.ofSeconds(5)
    }
}

/** The certificate the user picked, and the document number that later signature sessions address. */
class SmartIdCertificate(val documentNumber: String, val identity: SignerIdentity)

/** A running signature session; the verification code must be shown to the user. */
data class SmartIdSigning(val sessionId: String, val verificationCode: String)

/** The user or Smart-ID ended the session without a result, e.g. `USER_REFUSED` or `TIMEOUT`. */
class SmartIdException(val endResult: String) : IOException("Smart-ID session ended with $endResult")

@Serializable
private data class CertificateChoiceRequest(
    val relyingPartyUUID: String,
    val relyingPartyName: String,
    val certificateLevel: String = "QUALIFIED",
)

@Serializable
private data class SignatureRequest(
    val relyingPartyUUID: String,
    val relyingPartyName: String,
    val certificateLevel: String = "QUALIFIED",
    val signatureProtocol: String = "RAW_DIGEST_SIGNATURE",
    val signatureProtocolParameters: SignatureProtocolParameters,
    val interactions: String,
)

@Serializable
private data class SignatureProtocolParameters(val digest: String, val signatureAlgorithm: String = "sha256WithRSAEncryption")

@Serializable
private data class Interaction(val type: String, val displayText60: String)

@Serializable
private data class SessionResponse(val sessionID: String)

@Serializable
private data class SignatureResponse(val sessionID: String, val vc: VerificationCode)

@Serializable
private data class VerificationCode(val type: String, val value: String)

@Serializable
private data class SessionStatus(
    val state: String,
    val result: SessionResult? = null,
    val signatureProtocol: String? = null,
    val signature: SessionSignature? = null,
    val cert: SessionCertificate? = null,
)

@Serializable
private data class SessionResult(val endResult: String, val documentNumber: String? = null)

@Serializable
private data class SessionSignature(val value: String? = null, val signatureAlgorithm: String? = null)

@Serializable
private data class SessionCertificate(val value: String, val certificateLevel: String)
