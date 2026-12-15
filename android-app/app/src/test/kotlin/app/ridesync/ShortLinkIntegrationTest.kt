package app.ridesync

import android.app.Application
import app.ridesync.core.ImportResult
import app.ridesync.navigation.ShortLinkResolver
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class)
class ShortLinkIntegrationTest {
    private val short="https://maps.app.goo.gl/example"
    private val directions="https://www.google.com/maps/dir/?api=1&destination=27.04%2C88.26&waypoints=26%2C88"
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient

    @Before fun startHttpsFixture() {
        OkHttp.initialize(RuntimeEnvironment.getApplication())
        val cert=HeldCertificate.Builder().addSubjectAlternativeName("maps.app.goo.gl").build()
        val serverTls=HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientTls=HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server=MockWebServer().apply { useHttps(serverTls.sslSocketFactory());start() }
        // Keep the production URL, host validation and TLS hostname checks. Only the test
        // socket's destination is redirected to a local HTTPS server on an ephemeral port.
        val sockets=object : SocketFactory() {
            override fun createSocket(): Socket = object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    super.connect(server.socketAddress,timeout)
                }
            }
            override fun createSocket(host: String, port: Int)=createSocket().apply { connect(InetSocketAddress(host,port)) }
            override fun createSocket(host: InetAddress, port: Int)=createSocket(host.hostAddress!!,port)
            override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int)=createSocket(host,port)
            override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int)=createSocket(host,port)
        }
        client=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .dns { listOf(InetAddress.getByName("127.0.0.1")) }.socketFactory(sockets)
            .sslSocketFactory(clientTls.sslSocketFactory(),clientTls.trustManager)
            .callTimeout(5,TimeUnit.SECONDS).build()
    }

    @After fun stopHttpsFixture() {
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
        server.close()
    }

    private suspend fun resolve(url: String = short) = ShortLinkResolver.resolve(url) { uri,_ -> ShortLinkResolver.redirect(uri,client) }
    private fun enqueue(location: String, code: Int = 302) { server.enqueue(MockResponse.Builder().code(code).addHeader("Location",location).build()) }

    @Test fun httpsRedirectChainPreservesStopsAndRequestHeaders() = runBlocking {
        enqueue("/next",307);enqueue(directions)
        val result=resolve() as ImportResult.Ready
        assertEquals(27.04,result.route.destination.latitude!!,0.000001)
        assertEquals(1,result.route.waypoints.size)
        assertEquals(2,server.requestCount)
        val request=server.takeRequest(1,TimeUnit.SECONDS)!!
        assertEquals("GET",request.method)
        assertEquals("RideSync/0.1",request.headers["User-Agent"])
    }

    @Test fun failedSystemDnsRetriesThroughTheAlternateTransport() = runBlocking {
        enqueue(directions)
        val failed=client.newBuilder().dns(Dns { throw UnknownHostException("Synthetic DNS failure") }).build()
        val attempts=mutableListOf<Boolean>()
        val result=ShortLinkResolver.resolve(short) { uri,secureDns ->
            attempts+=secureDns
            ShortLinkResolver.redirect(uri,if(secureDns) client else failed)
        }
        assertTrue(result is ImportResult.Ready)
        assertEquals(listOf(false,true),attempts)
        assertEquals(1,server.requestCount)
    }

    @Test fun untrustedRedirectIsRejectedBeforeAnotherNetworkRequest() = runBlocking {
        enqueue("https://evil.example/maps?q=1,2")
        assertTrue(resolve() is ImportResult.Unsupported)
        assertEquals(1,server.requestCount)
    }

    @Test fun certificateHostnameMismatchCannotImport() = runBlocking {
        // The fixture's trusted certificate is valid only for maps.app.goo.gl.
        assertTrue(resolve("https://goo.gl/maps/example") is ImportResult.Unsupported)
        assertEquals(0,server.requestCount)
    }

    @Test fun landingPageRetriesOnceWithoutParsingHtml() = runBlocking {
        server.enqueue(MockResponse(body = "<a href='https://evil.example'>Continue</a>"))
        enqueue(directions + "|25%2C87")
        val route = (resolve() as ImportResult.Ready).route
        assertEquals(2, route.waypoints.size)
        assertEquals(2, server.requestCount)
        repeat(2) { server.enqueue(MockResponse(body = "No redirect")) }
        assertTrue((resolve() as ImportResult.Unsupported).reason.contains("HTTP 200"))
        assertEquals(4, server.requestCount)
    }

    @Test fun missingRedirectIsRejected() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).build())
        assertTrue(resolve() is ImportResult.Unsupported)
        assertEquals(1,server.requestCount)
    }

    @Test fun expiredAndThrottledLinksDoNotRetry() = runBlocking {
        for (code in listOf(404, 410, 429)) {
            server.enqueue(MockResponse(code = code))
            assertTrue((resolve() as ImportResult.Unsupported).reason.contains("HTTP $code"))
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun stressConcurrentHttpsImportsCompleteWithoutLosingStops() = runBlocking {
        repeat(200) { enqueue(directions) }
        val concurrency=Semaphore(8)
        val results=(0 until 200).map { index -> async {
            concurrency.withPermit {
                val result=resolve("https://maps.app.goo.gl/stress$index") as ImportResult.Ready
                assertEquals(27.04,result.route.destination.latitude!!,0.000001)
                assertEquals(88.26,result.route.destination.longitude!!,0.000001)
                assertEquals(1,result.route.waypoints.size)
                result
            }
        } }.awaitAll()
        assertEquals(200,results.size)
        assertEquals(200,server.requestCount)
        println("HTTPS stress: 200 imports, maximum concurrency 8, all destinations and waypoints verified")
    }
}
