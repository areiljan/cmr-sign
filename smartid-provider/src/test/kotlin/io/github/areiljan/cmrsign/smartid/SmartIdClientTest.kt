package io.github.areiljan.cmrsign.smartid

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.asn1.x500.X500Name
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
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.time.Duration
import java.util.Base64
import java.util.Date
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SmartIdClientTest {
    private val sessionChoice = "11111111-1111-1111-1111-111111111111"
    private val sessionSign = "22222222-2222-2222-2222-222222222222"
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val certificate = JcaX509CertificateConverter().getCertificate(
        JcaX509v3CertificateBuilder(
            X500Name("CN=TEST\\,OK,serialNumber=PNOEE-40504040001"), BigInteger.ONE, Date(), Date(System.currentTimeMillis() + 86_400_000),
            X500Name("CN=TEST\\,OK,serialNumber=PNOEE-40504040001"), keyPair.public,
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private)),
    )
    private val encodedCertificate = Base64.getEncoder().encodeToString(certificate.encoded)
    private val requests = mutableMapOf<String, String>()
    private var choiceStates = ArrayDeque(listOf("RUNNING", "COMPLETE"))
    private var endResult = "OK"
    private var certificateLevel = "QUALIFIED"
    private var signingKey = keyPair
    private lateinit var server: HttpServer
    private lateinit var client: SmartIdClient

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress(0), 0).apply {
            createContext("/v3/signature/certificate-choice/notification/etsi/") {
                requests[it.requestURI.path] = it.requestBody.readAllBytes().decodeToString()
                respond(it, """{"sessionID": "$sessionChoice"}""")
            }
            createContext("/v3/signature/notification/document/") {
                requests[it.requestURI.path] = it.requestBody.readAllBytes().decodeToString()
                respond(it, """{"sessionID": "$sessionSign", "vc": {"type": "numeric4", "value": "4927"}}""")
            }
            createContext("/v3/session/") { exchange ->
                requests[exchange.requestURI.toString()] = ""
                if (exchange.requestURI.path.endsWith(sessionChoice)) {
                    val state = choiceStates.removeFirst()
                    respond(exchange, if (state == "RUNNING") """{"state": "RUNNING"}""" else complete(signature = """{"flowType": "Notification"}"""))
                } else {
                    val body = requests.entries.single { it.key.startsWith("/v3/signature/notification/document/") }.value
                    val digest = Base64.getDecoder().decode(
                        Json.parseToJsonElement(body).jsonObject["signatureProtocolParameters"]!!.jsonObject["digest"]!!.jsonPrimitive.content,
                    )
                    val value = Signature.getInstance("NONEwithRSA").run {
                        initSign(signingKey.private)
                        update(digestInfo(digest))
                        sign()
                    }
                    respond(
                        exchange,
                        complete(
                            signature = """{"value": "${Base64.getEncoder().encodeToString(value)}", "signatureAlgorithm": "sha256WithRSAEncryption", "flowType": "Notification"}""",
                            protocol = "RAW_DIGEST_SIGNATURE",
                        ),
                    )
                }
            }
            start()
        }
        client = SmartIdClient("http://localhost:${server.address.port}/v3", "rp-uuid", "DigiCMR")
    }

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `the chosen certificate signs the prepared data after the user confirms on the phone`() {
        val choice = client.startCertificateChoice("EE", "40504040001")
        assertEquals(sessionChoice, choice)
        assertNull(client.certificateChoice(choice, Duration.ofMillis(100)))
        val chosen = client.certificateChoice(choice)!!
        assertEquals("PNOEE-40504040001-DEM2-Q", chosen.documentNumber)
        assertContentEquals(certificate.encoded, chosen.identity.certificateChain.single().encoded)

        val data = "signed attributes".toByteArray()
        val signing = client.startSigning(chosen, data, "Allkirjasta CMR 42")
        assertEquals("4927", signing.verificationCode)
        val value = client.signature(signing.sessionId, chosen, data)!!

        assertEquals(true, Signature.getInstance("SHA256withRSA").run { initVerify(certificate); update(data); verify(value) })
        val request = Json.parseToJsonElement(requests.getValue("/v3/signature/notification/document/PNOEE-40504040001-DEM2-Q")).jsonObject
        assertEquals("rp-uuid", request["relyingPartyUUID"]!!.jsonPrimitive.content)
        assertEquals("RAW_DIGEST_SIGNATURE", request["signatureProtocol"]!!.jsonPrimitive.content)
        val interaction = Json.parseToJsonElement(Base64.getDecoder().decode(request["interactions"]!!.jsonPrimitive.content).decodeToString())
            .jsonArray.single().jsonObject
        assertEquals("displayTextAndPIN", interaction["type"]!!.jsonPrimitive.content)
        assertEquals("Allkirjasta CMR 42", interaction["displayText60"]!!.jsonPrimitive.content)
        assertEquals(setOf("/v3/signature/certificate-choice/notification/etsi/PNOEE-40504040001"), requests.keys.filter { "certificate-choice" in it }.toSet())
        assertEquals(true, requests.keys.any { it == "/v3/session/$sessionChoice?timeoutMs=100" })
    }

    @Test
    fun `a refusal on the phone ends the session with the end result`() {
        endResult = "USER_REFUSED"
        choiceStates = ArrayDeque(listOf("COMPLETE"))
        val error = assertThrows<SmartIdException> { client.certificateChoice(client.startCertificateChoice("EE", "30403039917")) }
        assertEquals("USER_REFUSED", error.endResult)
    }

    @Test
    fun `a certificate below the qualified level is refused`() {
        certificateLevel = "ADVANCED"
        choiceStates = ArrayDeque(listOf("COMPLETE"))
        assertThrows<IOException> { client.certificateChoice(client.startCertificateChoice("EE", "40504040001")) }
    }

    @Test
    fun `a signature that does not verify with the chosen certificate is refused`() {
        choiceStates = ArrayDeque(listOf("COMPLETE"))
        val chosen = client.certificateChoice(client.startCertificateChoice("EE", "40504040001"))!!
        signingKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val data = "signed attributes".toByteArray()
        val signing = client.startSigning(chosen, data, "Allkirjasta CMR")
        assertThrows<IOException> { client.signature(signing.sessionId, chosen, data) }
    }

    @Test
    fun `malformed input never reaches Smart-ID`() {
        assertThrows<IllegalArgumentException> { client.startCertificateChoice("ee", "40504040001") }
        assertThrows<IllegalArgumentException> { client.startCertificateChoice("EE", "../session") }
        assertThrows<IllegalArgumentException> { client.certificateChoice("../../x") }
        assertEquals(emptyMap(), requests)
    }

    private fun complete(signature: String, protocol: String? = null) = """
        {"state": "COMPLETE", "result": {"endResult": "$endResult", "documentNumber": "PNOEE-40504040001-DEM2-Q"},
         ${protocol?.let { "\"signatureProtocol\": \"$it\"," } ?: ""}
         "signature": $signature, "cert": {"value": "$encodedCertificate", "certificateLevel": "$certificateLevel"}}
    """.trimIndent()

    private fun digestInfo(digest: ByteArray): ByteArray {
        val prefix = byteArrayOf(0x30, 0x31, 0x30, 0x0d, 0x06, 0x09, 0x60, 0x86.toByte(), 0x48, 0x01, 0x65, 0x03, 0x04, 0x02, 0x01, 0x05, 0x00, 0x04, 0x20)
        require(digest.size == MessageDigest.getInstance("SHA-256").digestLength)
        return prefix + digest
    }

    private fun respond(exchange: HttpExchange, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
