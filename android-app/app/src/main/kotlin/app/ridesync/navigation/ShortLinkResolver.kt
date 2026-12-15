package app.ridesync.navigation

import app.ridesync.core.ImportResult
import app.ridesync.core.MapsImport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

object ShortLinkResolver {
    private val client by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(4,TimeUnit.SECONDS).readTimeout(8,TimeUnit.SECONDS)
            .callTimeout(12,TimeUnit.SECONDS).build()
    }
    private val secureDnsClient by lazy {
        // The same broken system resolver can also prevent lookup of dns.google.
        val dns=DnsOverHttps.Builder().client(client).url("https://dns.google/dns-query".toHttpUrl())
            .bootstrapDnsHosts(listOf("8.8.8.8", "2001:4860:4860::8888", "8.8.4.4", "2001:4860:4860::8844")
                .map { InetAddress.getByName(it) })
            .build()
        client.newBuilder().dns(dns).build()
    }

    /** No arbitrary fetches, cross-host redirects, cookies, JS or private-network targets. */
    suspend fun resolve(url: String, record: (String) -> Unit = {}): ImportResult =
        resolve(url) { uri, secureDns ->
            record(if (secureDns) "secure_dns" else "system_dns")
            try {
                redirect(uri, secureDns)
            } catch (e: NoRedirect) {
                record("http_${e.code}")
                throw e
            } catch (e: IOException) {
                record(e.javaClass.simpleName)
                throw e
            }
        }

    internal suspend fun resolve(url: String, request: (URI, Boolean) -> String): ImportResult = withContext(Dispatchers.IO) {
        try {
            var current=URI(url)
            repeat(6) { hop ->
                ensureActive()
                require(current.scheme == "https" && MapsImport.permittedHost(current.host) && current.rawUserInfo == null && (current.port == -1 || current.port == 443))
                val parsed=MapsImport.parse(current.toString())
                if(parsed !is ImportResult.Expand) return@withContext parsed
                if(hop==5) return@withContext ImportResult.Unsupported("Too many redirects; share the full link or enter coordinates")
                val location=try { request(current,false) }
                catch (_: IOException) {
                    ensureActive()
                    // Some networks return an unreachable address for Maps short-link hosts.
                    // Retry DNS over HTTPS without changing the URL, SNI or certificate checks.
                    request(current,true)
                }
                catch (e: NoRedirect) {
                    // Retry a landing page once. Never retry throttling or an expired link.
                    if (e.code != 200) throw e
                    ensureActive()
                    request(current,true)
                }
                require(location.length<=16_384)
                current=current.resolve(location.replace("|", "%7C"))
            }
            ImportResult.Unsupported("Too many redirects; share the full link or enter coordinates")
        } catch(e: CancellationException) { throw e }
        catch (e: NoRedirect) { ImportResult.Unsupported("Google Maps returned HTTP ${e.code} without a destination. Share a fresh place link or enter coordinates.") }
        catch (_: IOException) { ImportResult.Unsupported("Could not reach Google Maps. Check your internet connection or try another network, then retry the shared link.") }
        catch (_: Exception) { ImportResult.Unsupported("Could not resolve this Google Maps short link. Share a full directions link or enter coordinates.") }
    }

    private class NoRedirect(val code: Int) : Exception()

    private fun redirect(uri: URI, secureDns: Boolean): String {
        return redirect(uri,if(secureDns) secureDnsClient else client)
    }

    internal fun redirect(uri: URI, http: OkHttpClient): String {
        val request=Request.Builder().url(uri.toString()).header("User-Agent","RideSync/0.1").build()
        return http.newCall(request).execute().use { response ->
            if (response.code !in setOf(301,302,303,307,308)) throw NoRedirect(response.code)
            response.header("Location") ?: throw NoRedirect(response.code)
        }
    }
}
