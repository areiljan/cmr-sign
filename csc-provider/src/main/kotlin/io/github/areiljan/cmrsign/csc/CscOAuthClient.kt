package io.github.areiljan.cmrsign.csc

import io.github.areiljan.cmrsign.SignatureAlgorithm
import io.github.areiljan.cmrsign.SignerIdentity
import io.github.areiljan.cmrsign.SignerKind
import kotlinx.serialization.SerialName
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
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Clock
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Client for a CSC API v2 server whose credentials are authorized with `oauth2code`: the signer is
 * redirected to the provider twice. The first redirect (`scope=service`) logs the signer in and
 * yields the certificate; the second (`scope=credential`) shows the hash to sign and yields the
 * signature activation data. The platform keeps [AuthorizationRequest.codeVerifier] between the
 * redirect and its callback. With [accountId] set, every redirect carries SIGN8's `account_token`.
 */
class CscOAuthClient @JvmOverloads constructor(
    private val apiUrl: String,
    private val oauthUrl: String,
    private val clientId: String,
    private val clientSecret: String,
    private val redirectUri: String,
    private val accountId: String? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private val http = HttpClient.newHttpClient()
    private val random = SecureRandom()
    private val certificateFactory = CertificateFactory.getInstance("X.509")

    /** First redirect: the signer logs in (and registers or identifies on first use). */
    fun serviceAuthorization(state: String): AuthorizationRequest = authorization(state, mapOf("scope" to "service"))

    /** Second redirect: the signer approves exactly one signature over [dataToSign]. */
    fun credentialAuthorization(state: String, credentialId: String, dataToSign: ByteArray): AuthorizationRequest =
        authorization(
            state,
            mapOf(
                "scope" to "credential",
                "credentialID" to credentialId,
                "numSignatures" to "1",
                "hashes" to Base64.getUrlEncoder().encodeToString(sha256(dataToSign)),
                "hashAlgorithmOID" to SignatureAlgorithm.SHA256_OID,
            ),
        )

    /** Exchanges the code from the redirect callback for an access token. */
    fun accessToken(code: String, codeVerifier: String): String {
        require(code.isNotBlank()) { "authorization code must not be blank" }
        val form = form(
            "grant_type" to "authorization_code",
            "code" to code,
            "client_id" to clientId,
            "client_secret" to clientSecret,
            "redirect_uri" to redirectUri,
            "code_verifier" to codeVerifier,
        )
        return json.decodeFromString<OAuthTokenResponse>(send(formRequest("$oauthUrl/oauth2/token", form).build())).accessToken
    }

    /** The signer's first valid credential, read with the service token. */
    @JvmOverloads
    fun credential(serviceToken: String, kind: SignerKind = SignerKind.PERSON): CscCredential {
        val body = json.encodeToString(CredentialsListRequest())
        val response = json.decodeFromString<CredentialsListResponse>(post("/credentials/list", body, serviceToken))
        val info = response.credentialInfos.firstOrNull { it.cert?.certificates?.isNotEmpty() == true }
            ?: throw IOException("CSC server returned no credential with a certificate")
        val chain = info.cert!!.certificates.map { encoded ->
            certificateFactory.generateCertificate(Base64.getDecoder().decode(encoded).inputStream()) as X509Certificate
        }
        return CscCredential(info.credentialID, SignerIdentity(chain.first().subjectX500Principal.name, chain, "csc-oauth2", kind))
    }

    /** Signs [dataToSign] with the credential token from the second redirect; returns the raw signature value. */
    fun signHash(credentialToken: String, credential: CscCredential, dataToSign: ByteArray): ByteArray {
        val algorithm = SignatureAlgorithm.forCertificate(credential.identity.certificateChain.first())
        val body = json.encodeToString(
            SignHashesRequest(
                credentialID = credential.id,
                SAD = credentialToken,
                hashes = listOf(Base64.getEncoder().encodeToString(sha256(dataToSign))),
                signAlgo = algorithm.oid,
            ),
        )
        val response = json.decodeFromString<SignHashesResponse>(post("/signatures/signHash", body, credentialToken))
        require(response.signatures.size == 1) { "CSC server returned ${response.signatures.size} signatures for one hash" }
        return Base64.getDecoder().decode(response.signatures.single())
    }

    fun revoke(token: String) {
        val form = form("token" to token, "token_type_hint" to "access_token", "client_id" to clientId, "client_secret" to clientSecret)
        send(formRequest("$oauthUrl/oauth2/revoke", form).header("Authorization", "Bearer $token").build())
    }

    private fun authorization(state: String, scoped: Map<String, String>): AuthorizationRequest {
        require(state.isNotBlank()) { "state must not be blank" }
        val verifier = base64Url(ByteArray(32).also(random::nextBytes))
        val parameters = linkedMapOf(
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "code_challenge" to base64Url(sha256(verifier.toByteArray(Charsets.US_ASCII))),
            "code_challenge_method" to "S256",
            "state" to state,
        )
        parameters += scoped
        accountId?.let { parameters["account_token"] = accountToken(it) }
        return AuthorizationRequest("$oauthUrl/oauth2/authorize?${form(*parameters.toList().toTypedArray())}", verifier)
    }

    private fun accountToken(accountId: String): String {
        val header = base64Url("""{"typ":"JWT","alg":"HS256"}""".toByteArray())
        val claims = json.encodeToString(AccountTokenClaims(accountId, clientId, clock.instant().epochSecond, UUID.randomUUID().toString()))
        val unsigned = "$header.${base64Url(claims.toByteArray())}"
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(sha256(clientSecret.toByteArray()), "HmacSHA256")) }
        return "$unsigned.${base64Url(mac.doFinal(unsigned.toByteArray()))}"
    }

    private fun post(path: String, body: String, token: String): String = send(
        HttpRequest.newBuilder(URI.create("$apiUrl$path"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $token")
            .POST(BodyPublishers.ofString(body))
            .build(),
    )

    private fun formRequest(url: String, form: String) = HttpRequest.newBuilder(URI.create(url))
        .header("Content-Type", "application/x-www-form-urlencoded")
        .POST(BodyPublishers.ofString(form))

    private fun send(request: HttpRequest): String {
        val response = http.send(request, ofString())
        if (response.statusCode() !in 200..299) {
            throw IOException("CSC call to ${request.uri().path} failed with HTTP ${response.statusCode()}: ${response.body()}")
        }
        return response.body()
    }

    private fun form(vararg pairs: Pair<String, String>) =
        pairs.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, Charsets.UTF_8)}" }

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    private fun base64Url(data: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
}

/** Where to send the signer, and the PKCE verifier to keep until the callback brings the code back. */
data class AuthorizationRequest(val url: String, val codeVerifier: String)

/** A signer's CSC credential: its ID and the certificate chain that names the signer. */
class CscCredential(val id: String, val identity: SignerIdentity)

@Serializable
private data class AccountTokenClaims(val sub: String, val azp: String, val iat: Long, val jti: String)

@Serializable
private data class OAuthTokenResponse(@SerialName("access_token") val accessToken: String)

@Serializable
private data class CredentialsListRequest(
    val credentialInfo: Boolean = true,
    val certificates: String = "chain",
    val certInfo: Boolean = true,
    val authInfo: Boolean = true,
    val onlyValid: Boolean = true,
)

@Serializable
private data class CredentialsListResponse(val credentialInfos: List<CredentialInfo> = emptyList())

@Serializable
private data class CredentialInfo(val credentialID: String, val cert: CredentialCertificates? = null)

@Serializable
private data class CredentialCertificates(val certificates: List<String> = emptyList())

@Serializable
private data class SignHashesRequest(
    val credentialID: String,
    val SAD: String,
    val hashes: List<String>,
    val hashAlgorithmOID: String = SignatureAlgorithm.SHA256_OID,
    val signAlgo: String,
    val operationMode: String = "S",
)

@Serializable
private data class SignHashesResponse(val signatures: List<String>)
