package app.ridesync

import android.app.Application
import app.ridesync.core.ImportResult
import app.ridesync.navigation.ShortLinkResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttp
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],application=Application::class)
class ShortLinkResolverTest {
    private val short="https://maps.app.goo.gl/example?g_st=ac"
    private val directions="https://www.google.com/maps/dir/?api=1&destination=27.04%2C88.26&waypoints=26%2C88"

    @Before fun initializeHttp() { OkHttp.initialize(RuntimeEnvironment.getApplication()) }

    @Test fun androidSharesAcceptStyledTextAndSingleClipWithoutReadingContentProviders() {
        val share = android.content.Intent(android.content.Intent.ACTION_SEND)
        share.clipData = android.content.ClipData.newPlainText("Maps", short)
        assertEquals(short, share.sharedLocation())
        share.putExtra(android.content.Intent.EXTRA_TEXT, android.text.SpannableString(directions) as CharSequence)
        assertEquals(directions, share.sharedLocation())
        share.removeExtra(android.content.Intent.EXTRA_TEXT)
        share.clipData = android.content.ClipData.newRawUri("Maps", android.net.Uri.parse(short))
        assertEquals(short, share.sharedLocation())
        share.clipData!!.addItem(android.content.ClipData.Item("second"))
        assertNull(share.sharedLocation())
    }

    @Test fun secureFirstFallsBackWhenUnavailable() = runBlocking {
        val attempts = mutableListOf<Boolean>()
        val result = ShortLinkResolver.resolve(short, secureFirst = true) { _, secure ->
            attempts += secure
            if (secure) throw UnknownHostException()
            directions
        }
        assertTrue(result is ImportResult.Ready)
        assertEquals(listOf(true, false), attempts)
    }

    @Test fun redirectImportsDestinationAndWaypoints() = runBlocking {
        var attempts=0
        val result=ShortLinkResolver.resolve(short) { _,secureDns ->
            attempts++
            assertFalse(secureDns)
            directions
        } as ImportResult.Ready
        assertEquals(27.04,result.route.destination.latitude!!,0.000001)
        assertEquals(1,result.route.waypoints.size)
        assertEquals(1,attempts)
    }

    @Test fun retriesWhenSystemDnsLeadsToAConnectionTimeout() = runBlocking {
        val attempts=mutableListOf<Boolean>()
        val result=ShortLinkResolver.resolve(short) { _,secureDns ->
            attempts+=secureDns
            if(!secureDns) throw SocketTimeoutException("Network DNS returned an unreachable address")
            directions
        }
        assertTrue(result is ImportResult.Ready)
        assertEquals(listOf(false,true),attempts)
    }

    @Test fun retriesFailedDnsLookupAndReportsNetworkFailureIfBothFail() = runBlocking {
        val attempts=mutableListOf<Boolean>()
        val result=ShortLinkResolver.resolve(short) { _,secureDns ->
            attempts+=secureDns
            throw UnknownHostException("Synthetic offline network")
        } as ImportResult.Unsupported
        assertEquals(listOf(false,true),attempts)
        assertTrue(result.reason.contains("internet connection"))
    }

    @Test fun validatesEveryRedirectBeforeFetching() = runBlocking {
        listOf("https://evil.example/maps?q=1,2","https://www.google.com.evil/maps?q=1,2","http://goo.gl/maps/example","https://user@goo.gl/maps/example","https://goo.gl:444/maps/example").forEach { target ->
            var attempts=0
            val result=ShortLinkResolver.resolve(short) { _,_ -> attempts++;target }
            assertTrue(target,result is ImportResult.Unsupported)
            assertEquals(1,attempts)
        }
    }

    @Test fun acceptsFiveRedirectsAndBoundsLoops() = runBlocking {
        var attempts=0
        val result=ShortLinkResolver.resolve(short) { _,_ ->
            attempts++
            if(attempts==5) directions else "https://maps.app.goo.gl/hop$attempts"
        }
        assertTrue(result is ImportResult.Ready)
        assertEquals(5,attempts)
        attempts=0
        val loop=ShortLinkResolver.resolve(short) { _,_ -> attempts++;short }
        assertTrue(loop is ImportResult.Unsupported)
        assertEquals(5,attempts)
    }

    @Test fun doesNotRetryInvalidResponsesOrCancellation() = runBlocking {
        var attempts=0
        assertTrue(ShortLinkResolver.resolve(short) { _,_ ->
            attempts++
            error("Missing redirect")
        } is ImportResult.Unsupported)
        assertEquals(1,attempts)
        try {
            ShortLinkResolver.resolve(short) { _,_ -> throw CancellationException("Cancelled") }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
    }

    @Test fun rejectsOversizedRedirectAndAcceptsRelativeShortLinkRedirect() = runBlocking {
        assertTrue(ShortLinkResolver.resolve(short) { _,_ -> "x".repeat(16_385) } is ImportResult.Unsupported)
        var attempts=0
        val result=ShortLinkResolver.resolve(short) { uri,_ ->
            attempts++
            if(attempts==1) "/next" else {
                assertEquals("https://maps.app.goo.gl/next",uri.toString())
                directions
            }
        }
        assertTrue(result is ImportResult.Ready)
    }

    @Test fun liveSharedLink() = runBlocking {
        val url=System.getenv("RIDESYNC_LIVE_MAPS_LINK")
        assumeTrue("Set RIDESYNC_LIVE_MAPS_LINK to explicitly enable the network check",!url.isNullOrBlank())
        val result=ShortLinkResolver.resolve(url!!)
        assertTrue("Live Maps short link must import: $result",result is ImportResult.Ready)
    }

    @Test fun stressMixedFailuresAndRetriesDoNotCorruptOtherImports() = runBlocking {
        val concurrency=Semaphore(8)
        (0 until 1000).map { index -> async {
            concurrency.withPermit {
                val attempts=mutableListOf<Boolean>()
                val latitude=20.0+index/1000.0
                val result=ShortLinkResolver.resolve(short) { _,secureDns ->
                    attempts+=secureDns
                    if(index%10==0 || index%3==0 && !secureDns) throw SocketTimeoutException("Synthetic network fault")
                    "https://www.google.com/maps/dir/?api=1&destination=$latitude%2C88.26"
                }
                if(index%10==0) {
                    assertTrue(result is ImportResult.Unsupported)
                    assertEquals(listOf(false,true),attempts)
                } else {
                    assertEquals(latitude,(result as ImportResult.Ready).route.destination.latitude!!,0.0000001)
                    assertEquals(if(index%3==0) listOf(false,true) else listOf(false),attempts)
                }
            }
        } }.awaitAll()
        println("Resolver stress: 1000 imports, maximum concurrency 8, mixed persistent failures, recovered timeouts and unique destinations")
    }
}
