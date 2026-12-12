package io.github.areiljan.cmrsign.cades

import eu.europa.esig.dss.service.crl.OnlineCRLSource
import eu.europa.esig.dss.service.http.commons.CommonsDataLoader
import eu.europa.esig.dss.service.http.commons.OCSPDataLoader
import eu.europa.esig.dss.service.ocsp.OnlineOCSPSource
import eu.europa.esig.dss.spi.client.http.DataLoader
import eu.europa.esig.dss.spi.x509.aia.DefaultAIASource
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps successful revocation responses (CRLs over GET, OCSP over POST) for [ttl], so repeated
 * validations of signatures from the same issuer do not fetch the same response again. DSS still
 * checks a cached response like a fresh one (signature, thisUpdate/nextUpdate); the trade-off is
 * that a revocation published within [ttl] is seen up to [ttl] later. Failures are never cached.
 */
internal class CachingDataLoader(
    private val delegate: DataLoader,
    private val ttl: Duration,
    private val clock: () -> Instant = Instant::now,
) : DataLoader {
    private val cache = ConcurrentHashMap<String, Entry>()

    private class Entry(val data: ByteArray, val expires: Instant)

    override fun get(url: String): ByteArray? = cached("GET $url") { delegate.get(url) }

    override fun get(urlStrings: List<String>): DataLoader.DataAndUrl {
        urlStrings.firstNotNullOfOrNull { url -> fresh("GET $url")?.let { DataLoader.DataAndUrl(url, it) } }?.let { return it }
        return delegate.get(urlStrings).also { store("GET ${it.urlString}", it.data) }
    }

    override fun post(url: String, content: ByteArray): ByteArray? = cached("POST $url ${sha256(content)}") { delegate.post(url, content) }

    override fun setContentType(contentType: String) = delegate.setContentType(contentType)

    private fun cached(key: String, load: () -> ByteArray?): ByteArray? =
        fresh(key) ?: load().also { store(key, it) }

    private fun fresh(key: String): ByteArray? {
        val entry = cache[key] ?: return null
        if (clock().isBefore(entry.expires)) return entry.data
        cache.remove(key, entry)
        return null
    }

    private fun store(key: String, data: ByteArray?) {
        if (data == null || data.isEmpty() || ttl.isZero || ttl.isNegative) return
        val now = clock()
        cache.entries.removeIf { !now.isBefore(it.value.expires) }
        cache[key] = Entry(data, now.plus(ttl))
    }

    private fun sha256(data: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))

    companion object {
        val DEFAULT_TTL: Duration = Duration.ofMinutes(5)
    }
}

/** Online OCSP and CRL sources that share one [CachingDataLoader] cache per validator instance. */
internal class RevocationSources(ttl: Duration) {
    val ocsp = OnlineOCSPSource(CachingDataLoader(OCSPDataLoader(), ttl))
    val crl = OnlineCRLSource(CachingDataLoader(CommonsDataLoader(), ttl))
    val aia = DefaultAIASource(CachingDataLoader(CommonsDataLoader(), ttl))
}
