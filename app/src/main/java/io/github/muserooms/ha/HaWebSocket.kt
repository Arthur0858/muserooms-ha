package io.github.muserooms.ha

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** One decoded RFC 6455 WebSocket frame. */
data class HaWsFrame(
    val fin: Boolean,
    val opcode: Int,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HaWsFrame) return false
        return fin == other.fin && opcode == other.opcode && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = fin.hashCode()
        result = 31 * result + opcode
        result = 31 * result + payload.contentHashCode()
        return result
    }

    companion object {
        const val OP_CONT = 0
        const val OP_TEXT = 1
        const val OP_BINARY = 2
        const val OP_CLOSE = 8
        const val OP_PING = 9
        const val OP_PONG = 10
    }
}

/** Parsed WebSocket connection target. */
data class HaWsEndpoint(
    val secure: Boolean,
    val host: String,
    val port: Int,
    val path: String,
)

/** Minimal RFC 6455 handshake and frame codec (zero external dependencies). */
object HaWsCodec {
    private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    const val MAX_PAYLOAD_BYTES = 16 * 1024 * 1024

    /** Converts an http(s) Home Assistant base URL into its ws(s) /api/websocket URL, or null. */
    fun wsUrl(base: String): String? {
        val trimmed = base.trim()
        val (scheme, rest) = when {
            trimmed.startsWith("http://", ignoreCase = true) -> "ws://" to trimmed.substring(7)
            trimmed.startsWith("https://", ignoreCase = true) -> "wss://" to trimmed.substring(8)
            else -> return null
        }
        val cleaned = rest.trimEnd('/')
        if (cleaned.isEmpty() || cleaned.startsWith('/')) return null
        return "$scheme$cleaned/api/websocket"
    }

    /** Parses a ws:// or wss:// URL into a [HaWsEndpoint], or null when invalid. */
    fun endpoint(wsUrl: String): HaWsEndpoint? {
        val trimmed = wsUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        val secure = when (uri.scheme?.lowercase()) {
            "ws" -> false
            "wss" -> true
            else -> return null
        }
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val port = when (val rawPort = uri.port) {
            -1 -> if (secure) 443 else 80
            in 1..65535 -> rawPort
            else -> return null
        }
        val rawPath = uri.rawPath.orEmpty().ifEmpty { "/" }
        val path = if (!uri.rawQuery.isNullOrEmpty()) "$rawPath?${uri.rawQuery}" else rawPath
        return HaWsEndpoint(secure = secure, host = host, port = port, path = path)
    }

    /** Builds the HTTP/1.1 WebSocket Upgrade request with CRLF line endings and trailing blank line. */
    fun handshakeRequest(ep: HaWsEndpoint, key: String): String {
        val defaultPort = (!ep.secure && ep.port == 80) || (ep.secure && ep.port == 443)
        val hostHeader = if (defaultPort) ep.host else "${ep.host}:${ep.port}"
        return buildString {
            append("GET ").append(ep.path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("\r\n")
        }
    }

    /** Computes the RFC 6455 Sec-WebSocket-Accept header value for [key]. */
    fun acceptKey(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((key + WS_GUID).toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(digest)
    }

    /** Validates the server's HTTP 101 Switching Protocols handshake response. */
    fun validateHandshake(statusLine: String, headers: Map<String, String>, key: String): Boolean {
        val parts = statusLine.trim().split(Regex("\\s+"))
        if (parts.size < 2) return false
        if (!parts[0].startsWith("HTTP/", ignoreCase = true)) return false
        if (parts[1] != "101") return false

        val upgrade = headers.entries.firstOrNull { it.key.equals("Upgrade", ignoreCase = true) }?.value?.trim()
        if (!upgrade.equals("websocket", ignoreCase = true)) return false

        val accept = headers.entries.firstOrNull { it.key.equals("Sec-WebSocket-Accept", ignoreCase = true) }?.value?.trim()
        return accept == acceptKey(key)
    }

    /** Encodes a masked client-to-server WebSocket frame (FIN=1). */
    fun encode(opcode: Int, payload: ByteArray, mask: ByteArray): ByteArray {
        require(mask.size == 4) { "WebSocket mask must be 4 bytes" }
        val len = payload.size
        val headerLen = when {
            len < 126 -> 2
            len <= 0xFFFF -> 4
            else -> 10
        }
        val out = ByteArray(headerLen + 4 + len)
        var pos = 0
        out[pos++] = (0x80 or (opcode and 0x0F)).toByte()
        when {
            len < 126 -> {
                out[pos++] = (0x80 or len).toByte()
            }
            len <= 0xFFFF -> {
                out[pos++] = (0x80 or 126).toByte()
                out[pos++] = ((len ushr 8) and 0xFF).toByte()
                out[pos++] = (len and 0xFF).toByte()
            }
            else -> {
                out[pos++] = (0x80 or 127).toByte()
                val l = len.toLong()
                for (shift in 56 downTo 0 step 8) {
                    out[pos++] = ((l ushr shift) and 0xFFL).toByte()
                }
            }
        }
        System.arraycopy(mask, 0, out, pos, 4)
        pos += 4
        for (i in 0 until len) {
            out[pos + i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        return out
    }

    /** Encodes a UTF-8 text frame masked with [mask]. */
    fun encodeText(text: String, mask: ByteArray): ByteArray =
        encode(HaWsFrame.OP_TEXT, text.toByteArray(Charsets.UTF_8), mask)

    /**
     * Decodes one frame starting at [offset] within [length] bytes of [buf].
     * Returns `(frame, bytesConsumed)`, or `null` when more bytes are needed.
     * Throws [IllegalStateException] if the declared payload length exceeds [MAX_PAYLOAD_BYTES].
     */
    fun decode(buf: ByteArray, offset: Int, length: Int): Pair<HaWsFrame, Int>? {
        if (offset < 0 || length < 2 || offset + length > buf.size) return null
        val end = offset + length
        var pos = offset

        val b0 = buf[pos++].toInt() and 0xFF
        val b1 = buf[pos++].toInt() and 0xFF
        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        val lenIndicator = b1 and 0x7F

        val payloadLen: Long = when {
            lenIndicator < 126 -> lenIndicator.toLong()
            lenIndicator == 126 -> {
                if (pos + 2 > end) return null
                val l = (((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)).toLong()
                pos += 2
                l
            }
            else -> {
                if (pos + 8 > end) return null
                if ((buf[pos].toInt() and 0x80) != 0) {
                    throw IllegalStateException("Invalid 64-bit WebSocket payload length")
                }
                var l = 0L
                for (i in 0 until 8) {
                    l = (l shl 8) or (buf[pos + i].toInt() and 0xFF).toLong()
                }
                pos += 8
                l
            }
        }

        if (payloadLen > MAX_PAYLOAD_BYTES) {
            throw IllegalStateException("WebSocket payload exceeds $MAX_PAYLOAD_BYTES bytes: $payloadLen")
        }

        val maskOffset = if (masked) {
            if (pos + 4 > end) return null
            val m = pos
            pos += 4
            m
        } else {
            -1
        }

        val pLen = payloadLen.toInt()
        if (pos + pLen > end) return null

        val payload = ByteArray(pLen)
        if (masked) {
            for (i in 0 until pLen) {
                payload[i] = (buf[pos + i].toInt() xor buf[maskOffset + (i and 3)].toInt()).toByte()
            }
        } else {
            System.arraycopy(buf, pos, payload, 0, pLen)
        }
        pos += pLen

        return HaWsFrame(fin = fin, opcode = opcode, payload = payload) to (pos - offset)
    }
}

/** Reassembles fragmented RFC 6455 text frames (OP_TEXT + OP_CONT) into complete UTF-8 strings. */
class HaWsMessageAssembler {
    private val buffer = ByteArrayOutputStream()
    private var inProgress = false

    fun accept(frame: HaWsFrame): String? {
        return when (frame.opcode) {
            HaWsFrame.OP_TEXT -> {
                buffer.reset()
                if (frame.fin) {
                    inProgress = false
                    String(frame.payload, Charsets.UTF_8)
                } else {
                    if (frame.payload.size > HaWsCodec.MAX_PAYLOAD_BYTES) {
                        throw IllegalStateException("WebSocket message exceeds ${HaWsCodec.MAX_PAYLOAD_BYTES} bytes")
                    }
                    buffer.write(frame.payload)
                    inProgress = true
                    null
                }
            }
            HaWsFrame.OP_CONT -> {
                if (!inProgress) return null
                if (buffer.size() + frame.payload.size > HaWsCodec.MAX_PAYLOAD_BYTES) {
                    buffer.reset()
                    inProgress = false
                    throw IllegalStateException("WebSocket message exceeds ${HaWsCodec.MAX_PAYLOAD_BYTES} bytes")
                }
                buffer.write(frame.payload)
                if (frame.fin) {
                    val text = String(buffer.toByteArray(), Charsets.UTF_8)
                    buffer.reset()
                    inProgress = false
                    text
                } else {
                    null
                }
            }
            else -> null
        }
    }
}

/**
 * Minimal Home Assistant WebSocket client running on a single background daemon thread.
 * Uses system default TLS verification and [HttpsURLConnection.getDefaultHostnameVerifier] for wss://.
 * Never logs or exposes [token].
 */
class HaWsClient(
    private val wsUrl: String,
    private val token: String,
    private val listener: Listener,
    private val connectTimeoutMs: Int = 10_000,
) {
    interface Listener {
        fun onConnected()
        fun onEvent(entity: HaEntity?, entityId: String)
        fun onClosed(reason: String)
    }

    @Volatile
    var isConnected: Boolean = false
        private set

    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)
    private val closedNotified = AtomicBoolean(false)
    private val writeLock = Any()
    private val random = SecureRandom()
    private val nextMsgId = AtomicInteger(2)

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val thread = Thread({ runLoop() }, "ha-ws-client")
        thread.isDaemon = true
        thread.start()
    }

    fun stop() {
        stopped.set(true)
        isConnected = false
        val s = socket
        socket = null
        output = null
        if (s != null) {
            try {
                s.close()
            } catch (_: IOException) {
                notifyClosed("stopped")
            }
        } else if (!started.get()) {
            notifyClosed("stopped")
        }
    }

    private fun notifyClosed(reason: String) {
        isConnected = false
        if (closedNotified.compareAndSet(false, true)) {
            listener.onClosed(reason)
        }
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val mask = ByteArray(4)
        random.nextBytes(mask)
        val encoded = HaWsCodec.encode(opcode, payload, mask)
        synchronized(writeLock) {
            val out = output ?: throw IOException("WebSocket output stream closed")
            out.write(encoded)
            out.flush()
        }
    }

    private fun sendText(text: String) {
        sendFrame(HaWsFrame.OP_TEXT, text.toByteArray(Charsets.UTF_8))
    }

    private fun runLoop() {
        var activeSocket: Socket? = null
        try {
            val ep = HaWsCodec.endpoint(wsUrl)
            if (ep == null) {
                notifyClosed(HaApi.MSG_BAD_URL)
                return
            }
            if (stopped.get()) {
                notifyClosed("stopped")
                return
            }

            activeSocket = if (ep.secure) {
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = sslFactory.createSocket() as SSLSocket
                socket = ssl
                if (stopped.get()) {
                    notifyClosed("stopped")
                    return
                }
                ssl.connect(InetSocketAddress(ep.host, ep.port), connectTimeoutMs)
                ssl.soTimeout = READ_TIMEOUT_MS
                ssl.startHandshake()
                val verified = HttpsURLConnection.getDefaultHostnameVerifier().verify(ep.host, ssl.session)
                if (!verified) {
                    notifyClosed("tls_hostname")
                    return
                }
                ssl
            } else {
                val plain = Socket()
                socket = plain
                if (stopped.get()) {
                    notifyClosed("stopped")
                    return
                }
                plain.connect(InetSocketAddress(ep.host, ep.port), connectTimeoutMs)
                plain.soTimeout = READ_TIMEOUT_MS
                plain
            }

            val input = activeSocket.getInputStream()
            val out = activeSocket.getOutputStream()
            output = out

            val keyBytes = ByteArray(16)
            random.nextBytes(keyBytes)
            val key = Base64.getEncoder().encodeToString(keyBytes)
            val reqBytes = HaWsCodec.handshakeRequest(ep, key).toByteArray(Charsets.US_ASCII)
            synchronized(writeLock) {
                out.write(reqBytes)
                out.flush()
            }

            val (statusLine, headers) = readHandshakeResponse(input) ?: run {
                notifyClosed(if (stopped.get()) "stopped" else HaApi.MSG_PROTOCOL)
                return
            }
            if (!HaWsCodec.validateHandshake(statusLine, headers, key)) {
                notifyClosed(HaApi.MSG_PROTOCOL)
                return
            }

            var buf = ByteArray(8192)
            var bufLen = 0
            var pingPending = false
            val assembler = HaWsMessageAssembler()

            while (!stopped.get()) {
                val decoded = HaWsCodec.decode(buf, 0, bufLen)
                if (decoded != null) {
                    val (frame, consumed) = decoded
                    val remaining = bufLen - consumed
                    if (remaining > 0) {
                        System.arraycopy(buf, consumed, buf, 0, remaining)
                    }
                    bufLen = remaining
                    pingPending = false

                    when (frame.opcode) {
                        HaWsFrame.OP_PING -> {
                            sendFrame(HaWsFrame.OP_PONG, frame.payload)
                        }
                        HaWsFrame.OP_PONG -> {
                            // Server pong acknowledged
                        }
                        HaWsFrame.OP_CLOSE -> {
                            try {
                                sendFrame(HaWsFrame.OP_CLOSE, ByteArray(0))
                            } catch (_: IOException) {
                                // Peer already closing
                            }
                            notifyClosed("closed")
                            return
                        }
                        HaWsFrame.OP_TEXT, HaWsFrame.OP_CONT -> {
                            val text = assembler.accept(frame)
                            if (text != null) {
                                when (val msg = HaWsProtocol.parse(text)) {
                                    is HaWsMessage.AuthRequired -> {
                                        sendText(HaWsProtocol.authMessage(token))
                                    }
                                    is HaWsMessage.AuthOk -> {
                                        sendText(HaWsProtocol.subscribeMessage(SUBSCRIBE_ID))
                                    }
                                    is HaWsMessage.AuthInvalid -> {
                                        notifyClosed("auth_invalid")
                                        return
                                    }
                                    is HaWsMessage.Result -> {
                                        if (msg.id == SUBSCRIBE_ID) {
                                            if (msg.success) {
                                                if (!stopped.get() && !isConnected) {
                                                    isConnected = true
                                                    listener.onConnected()
                                                }
                                            } else {
                                                notifyClosed("subscribe_failed")
                                                return
                                            }
                                        }
                                    }
                                    is HaWsMessage.StateChanged -> {
                                        if (!stopped.get()) {
                                            listener.onEvent(msg.newState, msg.entityId)
                                        }
                                    }
                                    is HaWsMessage.Pong -> {
                                        pingPending = false
                                    }
                                    is HaWsMessage.Other -> {
                                        // Unhandled HA message type
                                    }
                                }
                            }
                        }
                    }
                    continue
                }

                if (bufLen == buf.size) {
                    val newSize = (buf.size * 2).coerceAtMost(HaWsCodec.MAX_PAYLOAD_BYTES + 16)
                    if (newSize <= buf.size) {
                        notifyClosed(HaApi.MSG_PROTOCOL)
                        return
                    }
                    buf = buf.copyOf(newSize)
                }

                val read = try {
                    input.read(buf, bufLen, buf.size - bufLen)
                } catch (_: SocketTimeoutException) {
                    if (stopped.get()) {
                        notifyClosed("stopped")
                        return
                    }
                    if (!pingPending) {
                        pingPending = true
                        sendText(HaWsProtocol.pingMessage(nextMsgId.getAndIncrement()))
                        continue
                    } else {
                        notifyClosed(HaApi.MSG_TIMEOUT)
                        return
                    }
                }

                if (read == -1) {
                    notifyClosed(if (stopped.get()) "stopped" else HaApi.MSG_OFFLINE)
                    return
                }
                bufLen += read
            }

            notifyClosed("stopped")
        } catch (e: Exception) {
            if (stopped.get()) {
                notifyClosed("stopped")
            } else {
                notifyClosed(HaErrorClassifier.classify(e))
            }
        } finally {
            isConnected = false
            output = null
            socket = null
            if (activeSocket != null) {
                try {
                    activeSocket.close()
                } catch (e: IOException) {
                    if (!closedNotified.get()) {
                        notifyClosed(if (stopped.get()) "stopped" else HaErrorClassifier.classify(e))
                    }
                }
            }
            if (!closedNotified.get()) {
                notifyClosed(if (stopped.get()) "stopped" else HaApi.MSG_OFFLINE)
            }
        }
    }

    private fun readHandshakeResponse(input: InputStream): Pair<String, Map<String, String>>? {
        val raw = ByteArrayOutputStream()
        var matched = 0
        while (raw.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            raw.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        if (matched != 4) return null

        val text = String(raw.toByteArray(), Charsets.ISO_8859_1)
        val lines = text.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val statusLine = lines.first()
        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val colon = lines[i].indexOf(':')
            if (colon > 0) {
                val name = lines[i].substring(0, colon).trim()
                val value = lines[i].substring(colon + 1).trim()
                headers[name] = value
            }
        }
        return statusLine to headers
    }

    companion object {
        const val READ_TIMEOUT_MS = 90_000
        private const val SUBSCRIBE_ID = 1
        private const val MAX_HEADER_BYTES = 16 * 1024
    }
}
