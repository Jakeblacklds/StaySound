package expo.modules.nearbyshare

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class LanPeer(val id: String, val name: String, val os: String, val host: InetAddress, val port: Int)

/**
 * The Wi‑Fi transport (LanProtocol): NSD to be found and to find, a ServerSocket to take offers, a
 * Socket per song sent. Every callback lands on [main]; the controller owns the sheets and the
 * one-transfer-at-a-time rule.
 */
internal class LanShare(context: Context, private val main: Handler, private val onOffer: (LanIncoming) -> Unit) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val io = Executors.newCachedThreadPool()
    val deviceId: String = context.getSharedPreferences("staysound_lan_share", Context.MODE_PRIVATE).let { prefs ->
        prefs.getString("deviceId", null) ?: UUID.randomUUID().toString().replace("-", "").take(16).also {
            prefs.edit().putString("deviceId", it).apply()
        }
    }

    // ---- Being found ---------------------------------------------------------------------------

    private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var advertisedName: String? = null

    fun setAdvertising(enabled: Boolean, name: String) {
        if (!enabled || (advertisedName != null && advertisedName != name)) unregister()
        if (!enabled || registration != null) return
        val socket = server ?: runCatching { ServerSocket(0) }.getOrNull()?.also { server = it; acceptLoop(it) } ?: return
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) { main.post { if (registration === this) { registration = null; advertisedName = null } } }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
        }
        val info = NsdServiceInfo().apply {
            serviceName = name.ifBlank { "StaySound" }
            serviceType = LanProtocol.SERVICE_TYPE
            port = socket.localPort
            setAttribute("v", "1"); setAttribute("id", deviceId); setAttribute("name", name); setAttribute("os", "android")
        }
        registration = listener
        advertisedName = name
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { registration = null; advertisedName = null }
    }

    private fun unregister() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        advertisedName = null
    }

    private fun acceptLoop(socket: ServerSocket) = io.execute {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            io.execute { readOffer(client) }
        }
    }

    private fun readOffer(socket: Socket) {
        try {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            LanProtocol.readMagic(input)
            val offer = (LanProtocol.read(input) as? LanProtocol.OfferMessage)?.offer ?: run { socket.close(); return }
            val incoming = LanIncoming(socket, input, offer, main, io)
            main.post { if (server == null) incoming.decline("busy") else onOffer(incoming) }
        } catch (_: Exception) {
            runCatching { socket.close() }
        }
    }

    // ---- Finding -------------------------------------------------------------------------------

    private var discovery: NsdManager.DiscoveryListener? = null
    private val peers = LinkedHashMap<String, LanPeer>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var onPeers: ((List<LanPeer>) -> Unit)? = null

    fun startDiscovery(onPeers: (List<LanPeer>) -> Unit) {
        stopDiscovery()
        this.onPeers = onPeers
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { main.post { if (discovery === this) discovery = null } }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) { main.post { if (discovery === this) { resolveQueue += info; resolveNext() } } }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    if (discovery === this && peers.remove(info.serviceName) != null) emitPeers()
                }
            }
        }
        discovery = listener
        runCatching { nsd.discoverServices(LanProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { discovery = null }
    }

    /** NsdManager resolves one service at a time. */
    private fun resolveNext() {
        if (resolving || discovery == null) return
        val next = resolveQueue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION")
        nsd.resolveService(next, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { main.post { resolving = false; resolveNext() } }
            override fun onServiceResolved(info: NsdServiceInfo) {
                main.post {
                    resolving = false
                    val attributes = info.attributes.mapValues { (_, value) -> value?.toString(Charsets.UTF_8).orEmpty() }
                    val id = attributes["id"].orEmpty()
                    val host = info.host
                    if (discovery != null && host != null && id.isNotEmpty() && id != deviceId && attributes["v"] == "1") {
                        peers.entries.removeAll { it.value.id == id }
                        peers[info.serviceName] = LanPeer(id, attributes["name"].orEmpty().ifBlank { info.serviceName }, attributes["os"] ?: "android", host, info.port)
                        emitPeers()
                    }
                    resolveNext()
                }
            }
        })
    }

    private fun emitPeers() { onPeers?.invoke(peers.values.toList()) }

    fun stopDiscovery() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
        onPeers = null
        peers.clear()
        resolveQueue.clear()
    }

    // ---- Sending -------------------------------------------------------------------------------

    interface SendListener {
        fun onAnswer(accepted: Boolean, reason: String?)
        fun onProgress(fraction: Float)
        fun onSent()
        fun onAck(ok: Boolean, message: String)
        fun onError(message: String)
    }

    class Outgoing internal constructor() {
        @Volatile internal var socket: Socket? = null
        internal val cancelled = AtomicBoolean(false)
        fun cancel() { cancelled.set(true); runCatching { socket?.close() } }
    }

    fun send(peer: LanPeer, offer: LanProtocol.Offer, manifest: ByteArray, artwork: ByteArray?, openAudio: () -> InputStream,
             listener: SendListener): Outgoing {
        val outgoing = Outgoing()
        fun post(block: () -> Unit) = main.post { if (!outgoing.cancelled.get()) block() }
        io.execute {
            var answered = false
            try {
                val socket = Socket()
                outgoing.socket = socket
                socket.connect(InetSocketAddress(peer.host, peer.port), 4_000)
                socket.soTimeout = 75_000
                socket.tcpNoDelay = true
                val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
                val input = BufferedInputStream(socket.getInputStream())
                output.write(LanProtocol.MAGIC)
                LanProtocol.write(output, LanProtocol.OfferMessage(offer))
                val answer = LanProtocol.read(input) as? LanProtocol.Answer ?: throw IOException("answer")
                answered = true
                post { listener.onAnswer(answer.accepted, answer.reason) }
                if (!answer.accepted) { socket.close(); return@execute }
                socket.soTimeout = 30_000
                val total = offer.total.coerceAtLeast(1).toFloat()
                var sent = 0L
                var last = 0L
                val report = { n: Int ->
                    sent += n
                    val now = SystemClock.uptimeMillis()
                    if (now - last > 100) { last = now; val f = sent / total; post { listener.onProgress(f) } }
                }
                output.write(manifest); report(manifest.size)
                artwork?.let { output.write(it); report(it.size) }
                openAudio().use { audio -> LanProtocol.copyExact(audio, output, offer.audio, { outgoing.cancelled.get() }, report) }
                output.flush()
                post { listener.onProgress(1f); listener.onSent() }
                socket.soTimeout = 75_000
                val ack = LanProtocol.read(input) as? LanProtocol.Ack ?: throw IOException("ack")
                post { listener.onAck(ack.ok, ack.message) }
                runCatching { socket.close() }
            } catch (error: Exception) {
                runCatching { outgoing.socket?.close() }
                val message = when {
                    error is SocketTimeoutException && !answered -> "No respondió a tiempo."
                    error is SocketTimeoutException -> "Se quedó sin responder. Intenta de nuevo."
                    !answered -> "No se pudo conectar. ¿Están en la misma red Wi‑Fi?"
                    else -> "Se cortó la transferencia. Intenta de nuevo."
                }
                post { listener.onError(message) }
            }
        }
        return outgoing
    }

    fun shutdown() {
        stopDiscovery()
        unregister()
        runCatching { server?.close() }
        server = null
        io.shutdown()
    }
}

private object Discard : java.io.OutputStream() {
    override fun write(b: Int) {}
    override fun write(b: ByteArray, off: Int, len: Int) {}
}

/** One offer that knocked over the Wi‑Fi; the controller answers it. */
internal class LanIncoming(
    private val socket: Socket, private val input: InputStream, val offer: LanProtocol.Offer,
    private val main: Handler, private val io: java.util.concurrent.ExecutorService,
) {
    private val cancelled = AtomicBoolean(false)

    fun decline(reason: String) = io.execute {
        runCatching { LanProtocol.write(socket.getOutputStream(), LanProtocol.Answer(false, reason)) }
        runCatching { socket.close() }
    }

    /** Says yes and streams the parts into [audio] and [artwork]; the manifest text comes back in [onDone]. */
    fun accept(audio: File, artwork: File?, onProgress: (Float) -> Unit, onDone: (String) -> Unit, onError: () -> Unit) = io.execute {
        val written = mutableListOf<File>()
        try {
            socket.soTimeout = 30_000
            LanProtocol.write(socket.getOutputStream(), LanProtocol.Answer(true))
            val total = offer.total.coerceAtLeast(1).toFloat()
            var got = 0L
            var last = 0L
            val report = { n: Int ->
                got += n
                val now = SystemClock.uptimeMillis()
                if (now - last > 100) { last = now; val f = got / total; main.post { if (!cancelled.get()) onProgress(f) } }
            }
            val manifest = ByteArrayOutputStream(offer.manifest.toInt())
            LanProtocol.copyExact(input, manifest, offer.manifest, { cancelled.get() }, report)
            fun part(target: File?, length: Long) {
                if (length <= 0) return
                if (target == null) { LanProtocol.copyExact(input, Discard, length, { cancelled.get() }, report); return }
                val partial = File(target.parentFile, "${target.name}.part")
                written += partial
                partial.outputStream().buffered().use { LanProtocol.copyExact(input, it, length, { cancelled.get() }, report) }
                if (!partial.renameTo(target)) throw IOException("rename")
                written.remove(partial); written += target
            }
            part(artwork, offer.artwork)
            part(audio, offer.audio)
            val text = manifest.toString(Charsets.UTF_8.name())
            main.post { if (cancelled.get()) written.forEach { it.delete() } else onDone(text) }
        } catch (_: Exception) {
            written.forEach { it.delete() }
            runCatching { socket.close() }
            main.post { if (!cancelled.get()) onError() }
        }
    }

    fun ack(ok: Boolean, message: String) = io.execute {
        runCatching { LanProtocol.write(socket.getOutputStream(), LanProtocol.Ack(ok, message)) }
        runCatching { Thread.sleep(300); socket.close() }
    }

    fun cancel() { cancelled.set(true); runCatching { socket.close() } }
}
