package app.ridesync.tft

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException

internal const val DASHBOARD_RETRY_LIMIT = 3
private const val STABLE_STREAM_MS = 30_000L

internal class DashboardRecoveryExhausted(cause: Exception) : IOException("Could not restore dashboard connection", cause)

/** Retry losses after playback starts. A stable link earns a new retry budget. */
internal suspend fun keepDashboardConnected(
    onRetry: (Int, Exception) -> Unit,
    attempt: suspend (reconnecting: Boolean, onStreaming: () -> Unit) -> Nothing,
): Nothing {
    var streamed = false
    var retries = 0
    while (true) {
        var streamingSince: Long? = null
        try {
            attempt(retries > 0) { streamingSince = SystemClock.elapsedRealtime() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WifiUserCancelledException) {
            throw e
        } catch (e: Exception) {
            streamingSince?.let {
                streamed = true
                if (SystemClock.elapsedRealtime() - it >= STABLE_STREAM_MS) retries = 0
            }
            if (!streamed) throw e
            if (retries == DASHBOARD_RETRY_LIMIT) throw DashboardRecoveryExhausted(e)
            onRetry(++retries, e)
            delay(1_000L shl retries)
        }
    }
}
