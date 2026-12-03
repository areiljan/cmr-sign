package io.github.areiljan.cmrsign.csc

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.areiljan.cmrsign.SignerKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.DigestInfo
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CscOAuthClientTest {
    private lateinit var server: HttpServer
    private val requests = mutableMapOf<String, Pair<String, String?>>()
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val certificate = JcaX509CertificateConverter().getCertificate(
        JcaX509v3CertificateBuilder(
            X500Name("CN=Mari Maasikas"), BigInteger.ONE, Date(), Date(System.currentTimeMillis() + 86_400_000),
            X500Name("CN=Mari Maasikas"), keyPair.public,
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)),
    )
    private val clock = Clock.fixed(Instant.parse("2026-12-03T10:00:00Z"), ZoneOffset.UTC)
    private var signHashStatus = 200
    private lateinit var client: CscOAuthClient

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress(0), 0).apply {
            createContext("/oauth2/token") { respond(it, """{"access_token": "token-1", "token_type": "Bearer", "expires_in": 3600}""") }
            createContext("/oauth2/revoke") { respond(it, "", 204) }
            createContext("/csc/v2/credentials/list") {
                val chain = Base64.getEncoder().encodeToString(certificate.encoded)
                respond(it, """{"credentialIDs": ["cred-1"], "credentialInfos": [{"credentialID": "cred-1", "key": {"status": "enabled"}, "cert": {"certificates": ["$chain"]}, "multisign": 1}]}""")
            }
            createContext("/csc/v2/signatures/signHash") { exchange ->
                val body = respondLater(exchange)
                val hash = Base64.getDecoder().decode(Json.parseToJsonElement(body).jsonObject["hashes"]!!.jsonArray.single().jsonPrimitive.content)
                val digestInfo = DigestInfo(AlgorithmIdentifier(NISTObjectIdentifiers.id_sha256, DERNull.INSTANCE), hash).encoded
                val value = Signature.getInstance("NONEwithRSA").run { initSign(keyPair.private); update(digestInfo); sign() }
                reply(exchange, """{"signatures": ["${Base64.getEncoder().encodeToString(value)}"]}""", signHashStatus)
            }
            start()
        }
        val base = "http://localhost:${server.address.port}"
        client = CscOAuthClient("$base/csc/v2", base, "client-1", "client-secret", "https://cmr.example/qes", "account-1", clock)
    }

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `service redirect carries the client, PKCE challenge, state and account token`() {
        val request = client.serviceAuthorization("state-1")
        val query = query(request.url)

        assertTrue(request.url.startsWith("http://localhost:${server.address.port}/oauth2/authorize?"))
        assertEquals("service", query["scope"])
        assertEquals("code", query["response_type"])
        assertEquals("client-1", query["client_id"])
        assertEquals("https://cmr.example/qes", query["redirect_uri"])
        assertEquals("state-1", query["state"])
        assertEquals("S256", query["code_challenge_method"])
        assertEquals(base64Url(sha256(request.codeVerifier.toByteArray())), query["code_challenge"])
    }

    @Test
    fun `account token is an HS256 JWT keyed with the SHA-256 of the client secret`() {
        val (header, claims, signature) = query(client.serviceAuthorization("state-1").url)["account_token"]!!.split(".")

        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(sha256("client-secret".toByteArray()), "HmacSHA256")) }
        assertEquals(base64Url(mac.doFinal("$header.$claims".toByteArray())), signature)
        val payload = Json.parseToJsonElement(Base64.getUrlDecoder().decode(claims).decodeToString()).jsonObject
        assertEquals("account-1", payload["sub"]!!.jsonPrimitive.content)
        assertEquals("client-1", payload["azp"]!!.jsonPrimitive.content)
        assertEquals(clock.instant().epochSecond.toString(), payload["iat"]!!.jsonPrimitive.content)
    }

    @Test
    fun `credential redirect names the hash of the data to sign for one signature`() {
        val query = query(client.credentialAuthorization("state-2", "cred-1", "attributes".toByteArray()).url)

        assertEquals("credential", query["scope"])
        assertEquals("cred-1", query["credentialID"])
        assertEquals("1", query["numSignatures"])
        assertEquals("2.16.840.1.101.3.4.2.1", query["hashAlgorithmOID"])
        assertEquals(Base64.getUrlEncoder().encodeToString(sha256("attributes".toByteArray())), query["hashes"])
    }

    @Test
    fun `token exchange sends the code and its PKCE verifier`() {
        assertEquals("token-1", client.accessToken("code-1", "verifier-1"))

        val form = formOf(requests.getValue("/oauth2/token").first)
        assertEquals("authorization_code", form["grant_type"])
        assertEquals("code-1", form["code"])
        assertEquals("verifier-1", form["code_verifier"])
        assertEquals("https://cmr.example/qes", form["redirect_uri"])
    }

    @Test
    fun `credential carries the certificate chain that names the signer`() {
        val credential = client.credential("service-token")

        assertEquals("cred-1", credential.id)
        assertEquals(certificate, credential.identity.certificateChain.single())
        assertEquals(SignerKind.PERSON, credential.identity.kind)
        assertTrue(credential.identity.isBoundTo("Mari Maasikas"))
        assertEquals("Bearer service-token", requests.getValue("/csc/v2/credentials/list").second)
    }

    @Test
    fun `signHash returns a signature over the data to sign`() {
        val credential = client.credential("service-token")

        val value = client.signHash("credential-token", credential, "attributes".toByteArray())

        val verifier = Signature.getInstance("SHA256withRSA").apply { initVerify(certificate); update("attributes".toByteArray()) }
        assertTrue(verifier.verify(value))
        val body = Json.parseToJsonElement(requests.getValue("/csc/v2/signatures/signHash").first).jsonObject
        assertEquals("1.2.840.113549.1.1.11", body["signAlgo"]!!.jsonPrimitive.content)
        assertEquals("credential-token", body["SAD"]!!.jsonPrimitive.content)
        assertEquals("Bearer credential-token", requests.getValue("/csc/v2/signatures/signHash").second)
    }

    @Test
    fun `a refused signature is an error, not an empty signature`() {
        signHashStatus = 401
        val credential = client.credential("service-token")

        assertThrows<IOException> { client.signHash("credential-token", credential, "attributes".toByteArray()) }
    }

    @Test
    fun `revoke sends the token to the revocation endpoint`() {
        client.revoke("credential-token")

        assertEquals("credential-token", formOf(requests.getValue("/oauth2/revoke").first)["token"])
    }

    private fun respond(exchange: HttpExchange, body: String, status: Int = 200) {
        respondLater(exchange)
        reply(exchange, body, status)
    }

    private fun respondLater(exchange: HttpExchange): String {
        val body = exchange.requestBody.readBytes().decodeToString()
        requests[exchange.requestURI.path] = body to exchange.requestHeaders.getFirst("Authorization")
        return body
    }

    private fun reply(exchange: HttpExchange, body: String, status: Int) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.use { it.write(bytes) }
        exchange.close()
    }

    private fun query(url: String) = formOf(URI.create(url).rawQuery)

    private fun formOf(encoded: String) = encoded.split("&").associate {
        val (key, value) = it.split("=", limit = 2)
        key to URLDecoder.decode(value, Charsets.UTF_8)
    }

    private fun sha256(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data)

    private fun base64Url(data: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
}
