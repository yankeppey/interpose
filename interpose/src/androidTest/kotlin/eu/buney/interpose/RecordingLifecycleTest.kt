package eu.buney.interpose

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * How the recorded traffic is handed out — what a collector sees, what [InterposeProxy.clear]
 * forgets, and what neither may break.
 *
 * Separate from `ProxyFidelityTest` because this is about the recording lifecycle rather
 * than the transport: these would still be worth running on a proxy that only spoke
 * HTTP/1.1.
 */
@RunWith(AndroidJUnit4::class)
class RecordingLifecycleTest {

    private lateinit var origin: MockWebServer
    private lateinit var proxy: InterposeProxy
    private lateinit var client: OkHttpClient

    private val originCertificate = HeldCertificate.Builder()
        .addSubjectAlternativeName(LOOPBACK)
        .build()

    private val ca = CertificateAuthority.generate()

    @Before
    fun setUp() {
        origin = MockWebServer().apply {
            protocols = listOf(Protocol.HTTP_1_1)
            useHttps(
                HandshakeCertificates.Builder().heldCertificate(originCertificate).build()
                    .sslSocketFactory(),
                false,
            )
            start(InetAddress.getByName(LOOPBACK), 0)
        }
        proxy = interposeProxy {
            certificateAuthority(ca)
            intercept(LOOPBACK)
            upstreamClient {
                val originTrust = HandshakeCertificates.Builder()
                    .addTrustedCertificate(originCertificate.certificate)
                    .build()
                sslSocketFactory(originTrust.sslSocketFactory(), originTrust.trustManager)
            }
        }.apply { start() }
        client = clientTrustingTheProxy()
    }

    @After
    fun tearDown() {
        // Guarded on both: a tearDown that throws when setUp failed replaces the real
        // error with its own.
        if (::proxy.isInitialized) proxy.stop()
        if (::origin.isInitialized) origin.shutdown()
    }

    @Test
    fun clearForgetsBothLogsAndRecordingContinues() {
        get("/first")
        assertTrue(
            "nothing was recorded, so this proves nothing",
            proxy.exchanges().isNotEmpty(),
        )
        assertTrue(proxy.connections().isNotEmpty())

        proxy.clear()

        assertEquals(
            "exchanges should be forgotten",
            emptyList<CapturedExchange>(),
            proxy.exchanges(),
        )
        assertEquals(
            "connections should be forgotten",
            emptyList<CapturedConnection>(),
            proxy.connections(),
        )

        // The half that a `clear()` written as "stop recording" would get wrong.
        get("/second")
        assertEquals(listOf("/second"), proxy.exchanges().map { it.path })
    }

    /** A clear forgets history; it must not detach a collector already waiting. */
    @Test
    fun clearDoesNotStrandARunningCollector() {
        val waiting = Executors.newSingleThreadExecutor()
        try {
            val pending = waiting.submit<CapturedExchange?> {
                runBlocking {
                    withTimeout(TIMEOUT_SECONDS.seconds) { proxy.exchangeFlow.first { it.path == "/awaited" } }
                }
            }
            // Let the collector subscribe before the clear.
            Thread.sleep(SETTLE_MS)
            proxy.clear()

            get("/awaited")

            val hit = pending.get(TIMEOUT_SECONDS, SECONDS)
            assertNotNull("the collector was stranded by clear()", hit)
            assertEquals("/awaited", hit!!.path)
        } finally {
            waiting.shutdownNow()
        }
    }

    /** Joining mid-burst: history and live tail meet with no gap and no duplicate. */
    @Test
    fun aCollectorJoiningMidBurstSeesEachExchangeOnce() = runBlocking {
        val pool = Executors.newFixedThreadPool(BURST_THREADS)
        try {
            val requests = (0 until BURST).map { n -> pool.submit { get("/burst/$n") } }
            withTimeout(TIMEOUT_SECONDS.seconds) { proxy.exchangeFlow.take(BURST / 2).toList() }

            val seen = withTimeout(TIMEOUT_SECONDS.seconds) { proxy.exchangeFlow.take(BURST).toList() }

            assertEquals(
                "every request once",
                (0 until BURST).map { "/burst/$it" }.toSet(),
                seen.map { it.path }.toSet(),
            )
            assertEquals(BURST, seen.size)
            assertEquals("in the log's order", proxy.exchanges(), seen)
            requests.forEach { it.get(TIMEOUT_SECONDS, SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    /** A collector taking seconds per item only lags; the app's requests don't wait. */
    @Test
    fun aSlowCollectorDoesNotHoldUpTheApp() = runBlocking {
        val slow = async(Dispatchers.IO) {
            withTimeout((SLOW_REQUESTS * SLOW_COLLECTOR_MS).milliseconds + TIMEOUT_SECONDS.seconds) {
                proxy.exchangeFlow.take(SLOW_REQUESTS).onEach { Thread.sleep(SLOW_COLLECTOR_MS) }.toList()
            }
        }

        val startedMs = System.currentTimeMillis()
        repeat(SLOW_REQUESTS) { get("/slow/$it") }
        val tookMs = System.currentTimeMillis() - startedMs

        assertTrue(
            "$SLOW_REQUESTS requests took ${tookMs}ms behind a collector sleeping " +
                "${SLOW_COLLECTOR_MS}ms per exchange",
            tookMs < SLOW_COLLECTOR_MS,
        )
        assertEquals(SLOW_REQUESTS, slow.await().size)
    }

    private fun get(path: String) {
        origin.enqueue(MockResponse().setBody("ok"))
        client.newCall(Request.Builder().url("https://$LOOPBACK:${origin.port}$path").build())
            .execute().use { it.body!!.string() }
    }

    /** Trusts what the proxy signs, so the intercepted leg completes and is recorded. */
    private fun clientTrustingTheProxy(): OkHttpClient {
        val trust = HandshakeCertificates.Builder()
            .addTrustedCertificate(ca.certificate())
            .build()
        return OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(LOOPBACK, proxy.port)))
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .callTimeout(TIMEOUT_SECONDS, SECONDS)
            .build()
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val TIMEOUT_SECONDS = 20L
        const val SETTLE_MS = 500L
        const val BURST = 24
        const val BURST_THREADS = 6
        const val SLOW_REQUESTS = 4
        const val SLOW_COLLECTOR_MS = 2_000L
    }
}
