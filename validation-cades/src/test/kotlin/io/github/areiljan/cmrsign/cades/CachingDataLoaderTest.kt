package io.github.areiljan.cmrsign.cades

import ch.tutteli.atrium.api.fluent.en_GB.toEqual
import ch.tutteli.atrium.api.verbs.expect
import eu.europa.esig.dss.spi.client.http.DataLoader
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class CachingDataLoaderTest {
    private var now = Instant.parse("2026-12-01T12:00:00Z")
    private val delegate = CountingLoader()
    private val loader = CachingDataLoader(delegate, Duration.ofMinutes(5)) { now }

    @Test
    fun `a CRL is fetched once while it is fresh`() {
        loader.get("http://crl.example/ca.crl")
        loader.get("http://crl.example/ca.crl")

        expect(delegate.calls).toEqual(1)
    }

    @Test
    fun `an expired entry is fetched again`() {
        loader.get("http://crl.example/ca.crl")
        now = now.plus(Duration.ofMinutes(5))
        loader.get("http://crl.example/ca.crl")

        expect(delegate.calls).toEqual(2)
    }

    @Test
    fun `OCSP responses are cached per request body`() {
        loader.post("http://ocsp.example", byteArrayOf(1))
        loader.post("http://ocsp.example", byteArrayOf(1))
        loader.post("http://ocsp.example", byteArrayOf(2))

        expect(delegate.calls).toEqual(2)
    }

    @Test
    fun `a failed fetch is not cached`() {
        delegate.fail = true
        loader.get("http://crl.example/ca.crl")
        delegate.fail = false
        loader.get("http://crl.example/ca.crl")

        expect(delegate.calls).toEqual(2)
    }

    @Test
    fun `a zero ttl disables the cache`() {
        val uncached = CachingDataLoader(delegate, Duration.ZERO) { now }
        uncached.get("http://crl.example/ca.crl")
        uncached.get("http://crl.example/ca.crl")

        expect(delegate.calls).toEqual(2)
    }

    @Test
    fun `the url list form reuses an entry cached for any of the urls`() {
        loader.get("http://crl.example/b.crl")
        val result = loader.get(listOf("http://crl.example/a.crl", "http://crl.example/b.crl"))

        expect(result.urlString).toEqual("http://crl.example/b.crl")
        expect(delegate.calls).toEqual(1)
    }

    private class CountingLoader : DataLoader {
        var calls = 0
        var fail = false

        private fun load(): ByteArray? {
            calls++
            return if (fail) null else byteArrayOf(42)
        }

        override fun get(url: String) = load()
        override fun get(urlStrings: List<String>) = DataLoader.DataAndUrl(urlStrings.first(), load())
        override fun post(url: String, content: ByteArray) = load()
        override fun setContentType(contentType: String) {}
    }
}
