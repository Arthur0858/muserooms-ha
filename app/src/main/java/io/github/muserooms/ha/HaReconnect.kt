package io.github.muserooms.ha

import java.io.IOException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException

/**
 * Turns a network exception from an HA request into a specific message key, so the screen can say
 * *why* HA is unreachable: timed out, host not found, connection refused, TLS problem, cleartext
 * blocked, bad address. Walks the cause chain (at most a few levels). Never includes the token.
 */
object HaErrorClassifier {
    fun classify(e: Throwable?): String {
        var t: Throwable? = e
        var depth = 0
        var sawIo = false
        while (t != null && depth < 6) {
            if (t is IOException) sawIo = true
            when (t) {
                is SSLException -> return HaApi.MSG_SSL
                is SocketTimeoutException -> return HaApi.MSG_TIMEOUT
                is UnknownHostException -> return HaApi.MSG_HOST_NOT_FOUND
                is ConnectException, is NoRouteToHostException -> return HaApi.MSG_REFUSED
                is MalformedURLException -> return HaApi.MSG_BAD_URL
            }
            val m = t.message.orEmpty()
            if (m.contains("CLEARTEXT", ignoreCase = true)) return HaApi.MSG_CLEARTEXT
            if (m.contains("unexpected end of stream", ignoreCase = true) ||
                m.contains("\n not found", ignoreCase = true)
            ) return HaApi.MSG_PROTOCOL
            val next = t.cause
            t = if (next === t) null else next
            depth++
        }
        return if (sawIo) HaApi.MSG_OFFLINE else HaApi.MSG_FAILED
    }

    /** Failures that a later retry may fix by itself (as opposed to a wrong token or address). */
    fun isTransient(message: String): Boolean = message in TRANSIENT

    private val TRANSIENT = setOf(
        HaApi.MSG_OFFLINE, HaApi.MSG_TIMEOUT, HaApi.MSG_HOST_NOT_FOUND, HaApi.MSG_REFUSED,
        HaApi.MSG_SSL, HaApi.MSG_PROTOCOL, HaApi.MSG_HTTP,
    )
}

/**
 * Poll delay with exponential backoff while HA is unreachable: after the first failure the next
 * poll comes sooner ([initialMs]), then doubles each consecutive failure up to [maxMs]. A success
 * returns to the normal [baseMs] interval. A non-transient failure (e.g. invalid token) keeps the
 * normal interval, since retrying faster cannot help.
 */
class HaReconnectBackoff(
    val baseMs: Long = 60_000L,
    val initialMs: Long = 5_000L,
    val maxMs: Long = 60_000L,
    val factor: Int = 2,
) {
    var consecutiveFailures: Int = 0
        private set

    /** True while the last poll failed with a transient error. */
    val reconnecting: Boolean get() = consecutiveFailures > 0

    fun onSuccess() {
        consecutiveFailures = 0
    }

    fun onFailure(transient: Boolean = true) {
        consecutiveFailures = if (transient) (consecutiveFailures + 1).coerceAtMost(30) else 0
    }

    /** Delay until the next poll, in milliseconds. */
    fun nextDelayMs(): Long {
        if (consecutiveFailures <= 0) return baseMs
        var d = initialMs.coerceAtLeast(1L)
        repeat(consecutiveFailures - 1) {
            if (d >= maxMs) return maxMs
            d *= factor.coerceAtLeast(1)
        }
        return d.coerceAtMost(maxMs)
    }

    fun reset() {
        consecutiveFailures = 0
    }
}

/** Pure formatting helpers for disconnect countdown and last successful poll time. */
object HaReconnectDisplay {
    private val HM_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** Whole seconds remaining until [nextRetryAtMs], rounded up and clamped to >= 0. */
    fun remainingSeconds(nextRetryAtMs: Long, nowMs: Long): Int {
        if (nextRetryAtMs <= 0L) return 0
        val diff = nextRetryAtMs - nowMs
        if (diff <= 0L) return 0
        return ((diff + 999L) / 1000L).toInt()
    }

    /** Formats [epochMs] as HH:mm in [zone], or empty string when [epochMs] <= 0. */
    fun formatTimeHm(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs <= 0L) return ""
        return Instant.ofEpochMilli(epochMs).atZone(zone).format(HM_FORMAT)
    }

    /**
     * Composes a one-line disconnect status combining the error reason, optional retry countdown,
     * and optional last successful update timestamp.
     */
    fun formatDisconnectStatus(
        errorText: String,
        retryInSec: Int?,
        lastSuccessHm: String?,
        retryLabel: (Int) -> String,
        lastSuccessLabel: (String) -> String,
    ): String {
        val parts = mutableListOf<String>()
        if (errorText.isNotBlank()) parts += errorText.trim()
        if (retryInSec != null) parts += retryLabel(retryInSec.coerceAtLeast(0))
        if (!lastSuccessHm.isNullOrBlank()) parts += lastSuccessLabel(lastSuccessHm.trim())
        return parts.joinToString(" · ")
    }
}
