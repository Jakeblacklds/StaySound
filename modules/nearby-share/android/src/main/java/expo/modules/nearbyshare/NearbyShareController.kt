package expo.modules.nearbyshare

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.Executors

internal object NearbyPermissions {
    fun required(): Array<String> = when {
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.NEARBY_WIFI_DEVICES)
        Build.VERSION.SDK_INT >= 31 -> arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.ACCESS_FINE_LOCATION)
        Build.VERSION.SDK_INT >= 29 -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        else -> arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    fun granted(context: Context) = required().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
}

private const val LAN_PREFIX = "lan:"

internal data class SendBundle(
    val audioUri: String, val audioExtension: String, val artworkUri: String?, val manifest: String,
    val title: String, val artist: String, val sender: String, val accent: Int,
)

/**
 * Owns passing songs: Nearby Connections between phones, and the Wi‑Fi path (LanShare) that also
 * reaches a computer. One transfer at a time, in either direction, whichever way it travels; while
 * one runs this phone stops advertising on Nearby and answers Wi‑Fi knocks with «busy».
 */
internal class NearbyShareController(
    private val context: Context,
    private val activity: () -> Activity?,
    private val emitReceived: (Map<String, Any?>) -> Unit,
) {
    private val client by lazy { Nearby.getConnectionsClient(context) }
    private val lan by lazy { LanShare(context, main) { askLan(it) } }
    private val playServices by lazy {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }
    /** Nearby needs Play services and the Bluetooth/Wi‑Fi permissions; the Wi‑Fi path needs neither. */
    private fun nearbyUsable() = playServices && NearbyPermissions.granted(context)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val strategy = Strategy.P2P_POINT_TO_POINT

    private var receiveEnabled = false
    private var receiveName = Build.MODEL ?: "StaySound"
    private var foreground = true
    private var advertising = false
    private var darkTheme = expo.modules.playerchrome.staySystemIsDark(context)
    private var sheetSurface: Int? = null

    fun setAppearance(dark: Boolean, surface: String) {
        darkTheme = dark
        sheetSurface = runCatching { if (surface.isBlank()) null else android.graphics.Color.parseColor(surface) }.getOrNull()
    }

    /** One or more songs to one person, in order; each starts after the previous one's ack. */
    private class Outgoing(val bundles: List<SendBundle>, val sheet: ShareSheet, val finish: (String) -> Unit) {
        val peers = LinkedHashMap<String, ShareSheet.Peer>()
        val lanPeers = LinkedHashMap<String, LanPeer>()
        var lan: LanShare.Outgoing? = null
        var lanPeer: LanPeer? = null
        var nearbyHint: String? = null
        var lanOs: String? = null
        var endpoint: String? = null
        var peerName = ""
        val batchId: String = UUID.randomUUID().toString().replace("-", "").take(16)
        var index = 0
        val bundle get() = bundles[index]
        val count get() = bundles.size
        /** " 3 de 12" inside a batch, nothing for one song. */
        val place get() = if (count > 1) " ${index + 1} de $count" else ""
        fun overall(fraction: Float) = (index + fraction.coerceIn(0f, 1f)) / count
        // The song travelling now.
        val totals = HashMap<Long, Long>()
        val sent = HashMap<Long, Long>()
        val done = HashSet<Long>()
        val descriptors = mutableListOf<ParcelFileDescriptor>()
        var manifestFile: File? = null
        var delivered = false
    }

    /**
     * [endpoint] for a Nearby knock, [lan] for a Wi‑Fi one (the latest session, for a batch). A batch of
     * [ShareProtocol.Request.count] songs is accepted once; [index] is the song arriving now.
     */
    private class Incoming(val endpoint: String?, val request: ShareProtocol.Request, val sheet: ShareSheet,
                           var lan: LanIncoming? = null, val batchId: String? = null) {
        /** Per song: what the JS import answers to. */
        var id: String = UUID.randomUUID().toString()
        var accepted = false
        val count get() = request.count
        var index = 0
        var title = request.title
        var artist = request.artist
        /** Between two songs of a batch, waiting for the next one to start. */
        var waitingNext = false
        val place get() = if (count > 1) " ${index + 1} de $count" else ""
        fun overall(fraction: Float) = (index + fraction.coerceIn(0f, 1f)) / count
        var header: ShareProtocol.Header? = null
        val files = HashMap<Long, Payload>()
        val received = HashMap<Long, Long>()
        val complete = HashSet<Long>()
        var saving = false
    }

    private var outgoing: Outgoing? = null
    private var incoming: Incoming? = null

    // ---- Receiving visibility ------------------------------------------------------------------

    fun setReceiving(enabled: Boolean, name: String) {
        val renamed = name.isNotBlank() && name != receiveName
        receiveEnabled = enabled
        if (name.isNotBlank()) receiveName = name.take(40)
        if (renamed && advertising) { client.stopAdvertising(); advertising = false }
        refreshAdvertising()
    }

    fun setForeground(value: Boolean) { foreground = value; refreshAdvertising() }

    private fun refreshAdvertising() {
        // The Wi‑Fi listener stays up through a transfer and answers «busy»: NSD re-registration is slow.
        runCatching { lan.setAdvertising(receiveEnabled && foreground, receiveName) }
        val wanted = receiveEnabled && foreground && outgoing == null && incoming == null && nearbyUsable()
        if (wanted && !advertising) {
            advertising = true
            client.startAdvertising(receiveName, ShareProtocol.SERVICE_ID, lifecycle, AdvertisingOptions.Builder().setStrategy(strategy).build())
                .addOnFailureListener { error ->
                    // Already advertising from a previous session of this process is not a failure.
                    if ((error as? ApiException)?.statusCode != ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING) advertising = false
                }
        } else if (!wanted && advertising) {
            client.stopAdvertising(); advertising = false
        }
    }

    // ---- Sending -------------------------------------------------------------------------------

    fun send(bundles: List<SendBundle>, finish: (String) -> Unit) {
        if (bundles.isEmpty()) { finish("error"); return }
        if (outgoing != null || incoming != null) { finish("busy"); return }
        val host = activity() ?: run { finish("error"); return }
        lateinit var out: Outgoing
        val first = bundles.first()
        val sheet = ShareSheet(host, first.accent, darkTheme, sheetSurface) { if (outgoing === out) endOutgoing("cancelled", null) }
        out = Outgoing(bundles.take(ShareProtocol.MAX_BATCH), sheet, finish)
        outgoing = out
        refreshAdvertising()
        if (out.count > 1) sheet.showTrack("${out.count} canciones", "Empieza con «${first.title}»", first.artworkUri)
        else sheet.showTrack(first.title, first.artist, first.artworkUri)
        renderSearching(out)
        sheet.show()
        lan.startDiscovery { found -> if (outgoing === out && out.endpoint == null) onLanPeers(out, found) }
        if (nearbyUsable()) {
            client.startDiscovery(ShareProtocol.SERVICE_ID, discovery, DiscoveryOptions.Builder().setStrategy(strategy).build())
                .addOnFailureListener { error -> if (outgoing === out) { out.nearbyHint = radioMessage(error); renderSearching(out) } }
        } else if (playServices) {
            out.nearbyHint = "Sin permiso de dispositivos cercanos solo aparecen los de tu Wi‑Fi."
        }
    }

    private fun onLanPeers(out: Outgoing, found: List<LanPeer>) {
        out.peers.keys.filter { it.startsWith(LAN_PREFIX) }.forEach { out.peers.remove(it) }
        out.lanPeers.clear()
        // A phone visible both ways is listed once, over Nearby, which needs no shared network.
        for (peer in found) {
            val key = LAN_PREFIX + peer.id
            out.lanPeers[key] = peer
            out.peers[key] = ShareSheet.Peer(key, peer.name)
        }
        renderSearching(out)
    }

    private fun renderSearching(out: Outgoing) {
        val peers = out.peers.values.toList()
        out.sheet.setDisc("", null, searching = peers.isEmpty())
        if (peers.isEmpty()) out.sheet.setStage("Pasar a alguien cerca", "Buscando StaySounds…",
            out.nearbyHint ?: "Necesita StaySound abierto y «Recibir de cerca» activado. Una compu, además, en tu mismo Wi‑Fi.")
        else out.sheet.setStage("Pasar a alguien cerca", if (peers.size == 1) "¿A quién se la pasas?" else "Elige a quién",
            out.nearbyHint ?: "Teléfonos por Bluetooth y Wi‑Fi Direct; compus por tu red Wi‑Fi.")
        out.sheet.setPeers(peers) { pick(out, it) }
        out.sheet.setActions("Cancelar" to { endOutgoing("cancelled", 0) })
    }

    private fun pick(out: Outgoing, peer: ShareSheet.Peer) {
        if (out.endpoint != null) return
        out.endpoint = peer.id; out.peerName = peer.name
        out.lanPeers[peer.id]?.let { lanPeer -> lan.stopDiscovery(); stopNearbyDiscovery(); startLan(out, lanPeer); return }
        lan.stopDiscovery()
        client.stopDiscovery()
        out.sheet.setPeers(emptyList(), null)
        out.sheet.setDisc(initialOf(peer.name), 0f)
        out.sheet.setStage(peer.name, "Esperando a que acepte…", "Le ${offered(out)} en su teléfono.")
        val request = ShareProtocol.Request(out.bundle.sender, out.bundle.title, out.bundle.artist, out.bundle.accent, out.count)
        client.requestConnection(ShareProtocol.encodeRequest(request), peer.id, lifecycle)
            .addOnFailureListener { error -> if (outgoing === out) failOutgoing(out, radioMessage(error, "No se pudo conectar con ${peer.name}.")) }
    }

    private fun stopNearbyDiscovery() { if (playServices) runCatching { client.stopDiscovery() } }

    private fun offered(out: Outgoing) = if (out.count > 1) "aparecen ${out.count} canciones" else "aparece «${out.bundle.title}»"

    private fun startLan(out: Outgoing, peer: LanPeer) {
        out.lanOs = peer.os
        out.lanPeer = peer
        out.sheet.setPeers(emptyList(), null)
        out.sheet.setDisc(initialOf(peer.name), out.overall(0f))
        val device = if (peer.os == "android") "su teléfono" else "su compu"
        // Later songs of an accepted batch go straight through.
        if (out.index == 0) out.sheet.setStage(peer.name, "Esperando a que acepte…", "Le ${offered(out)} en $device.")
        else out.sheet.setStage(peer.name, "Pasando${out.place}…", out.bundle.title)
        io.execute {
            try {
                val resolver = context.contentResolver
                val audioUri = parseUri(out.bundle.audioUri)
                val audioLength = resolver.openFileDescriptor(audioUri, "r")?.use { it.statSize } ?: -1L
                if (audioLength <= 0) error("audio size")
                val artworkExt = out.bundle.artworkUri?.takeIf { isLocal(it) }
                    ?.let { ShareProtocol.extensionOf(displayName(it), "jpg") }?.takeIf { it in ShareProtocol.ARTWORK_EXTENSIONS } ?: "jpg"
                val artwork = out.bundle.artworkUri?.takeIf { isLocal(it) }?.let { uri ->
                    runCatching { resolver.openInputStream(parseUri(uri))?.use { it.readBytes() } }.getOrNull()
                }?.takeIf { it.isNotEmpty() && it.size <= ShareProtocol.MAX_ARTWORK_BYTES }
                val manifest = out.bundle.manifest.toByteArray(Charsets.UTF_8)
                val accent = String.format("#%06x", out.bundle.accent and 0xFFFFFF)
                val batch = if (out.count > 1) LanProtocol.Batch(out.batchId, out.index, out.count) else null
                val offer = LanProtocol.validate(LanProtocol.Offer(out.bundle.sender, out.bundle.title, out.bundle.artist, accent,
                    out.bundle.audioExtension, artwork?.let { artworkExt }, manifest.size.toLong(), artwork?.size?.toLong() ?: 0L, audioLength, batch))
                    ?: error("offer")
                main.post {
                    if (outgoing !== out) return@post
                    out.lan = lan.send(peer, offer, manifest, artwork, { resolver.openInputStream(audioUri) ?: error("audio") }, lanListener(out))
                }
            } catch (_: Exception) {
                main.post { if (outgoing === out) failOutgoing(out, "No se pudo abrir el archivo de la canción.") }
            }
        }
    }

    private fun lanListener(out: Outgoing) = object : LanShare.SendListener {
        override fun onAnswer(accepted: Boolean, reason: String?) {
            if (outgoing !== out) return
            if (accepted) { out.sheet.setStage(out.peerName, "Pasando${out.place}…", songDetail(out, "No cierres StaySound en ninguno de los dos.")); return }
            failOutgoing(out, when {
                out.index > 0 -> "${out.peerName} dejó de recibir."
                reason == "busy" -> "${out.peerName} está pasando otra canción. Intenta en un momento."
                reason == "noFolder" -> "${out.peerName} no tiene una carpeta de música elegida en StaySound."
                else -> "${out.peerName} dijo que ahora no."
            })
        }
        override fun onProgress(fraction: Float) {
            if (outgoing !== out) return
            out.sheet.setDisc(initialOf(out.peerName), out.overall(fraction))
            out.sheet.setStage(out.peerName, "Pasando${out.place} · ${(fraction.coerceIn(0f, 1f) * 100).toInt()}%",
                songDetail(out, "No cierres StaySound en ninguno de los dos."))
        }
        override fun onSent() {
            if (outgoing !== out) return
            out.sheet.setDisc(initialOf(out.peerName), out.overall(1f))
            out.sheet.setStage(out.peerName, "La está guardando…", songDetail(out, ""))
        }
        override fun onAck(ok: Boolean, message: String) { if (outgoing === out) onAck(out, ok) }
        override fun onError(message: String) { if (outgoing === out) failOutgoing(out, message) }
    }

    /** Inside a batch the song's title says which one is travelling; one song keeps the hint. */
    private fun songDetail(out: Outgoing, hint: String) = if (out.count > 1) out.bundle.title else hint

    private fun startPayloads(out: Outgoing, endpoint: String) {
        out.sheet.setStage(out.peerName, "Pasando${out.place}…", songDetail(out, "Mantén los teléfonos cerca."))
        io.execute {
            try {
                val resolver = context.contentResolver
                val audio = resolver.openFileDescriptor(parseUri(out.bundle.audioUri), "r") ?: error("audio")
                out.descriptors += audio
                val artwork = out.bundle.artworkUri?.takeIf { isLocal(it) }?.let { runCatching { resolver.openFileDescriptor(parseUri(it), "r") }.getOrNull() }
                artwork?.let { out.descriptors += it }
                val manifest = File(context.cacheDir, "nearby/manifest-${System.nanoTime()}.json").apply { parentFile?.mkdirs(); writeText(out.bundle.manifest) }
                out.manifestFile = manifest

                val audioPayload = Payload.fromFile(audio)
                val artworkPayload = artwork?.let { Payload.fromFile(it) }
                val manifestPayload = Payload.fromFile(manifest)
                out.totals[manifestPayload.id] = manifest.length()
                out.totals[audioPayload.id] = audio.statSize.coerceAtLeast(0)
                artworkPayload?.let { out.totals[it.id] = artwork.statSize.coerceAtLeast(0) }
                val artworkExtension = artworkPayload?.let { ShareProtocol.extensionOf(displayName(out.bundle.artworkUri!!), "jpg") }
                    ?.takeIf { it in ShareProtocol.ARTWORK_EXTENSIONS } ?: "jpg"
                val batch = out.count > 1
                val header = ShareProtocol.Header(manifestPayload.id, audioPayload.id, artworkPayload?.id,
                    out.bundle.audioExtension, artworkPayload?.let { artworkExtension }, out.totals.values.sum(),
                    out.index, out.bundle.title.takeIf { batch }, out.bundle.artist.takeIf { batch })
                main.post {
                    if (outgoing !== out) return@post
                    client.sendPayload(endpoint, Payload.fromBytes(ShareProtocol.encodeHeader(header)))
                    client.sendPayload(endpoint, manifestPayload)
                    artworkPayload?.let { client.sendPayload(endpoint, it) }
                    client.sendPayload(endpoint, audioPayload)
                }
            } catch (_: Exception) {
                main.post { if (outgoing === out) failOutgoing(out, "No se pudo abrir el archivo de la canción.") }
            }
        }
    }

    private fun onOutgoingUpdate(out: Outgoing, update: PayloadTransferUpdate) {
        if (update.payloadId !in out.totals) return
        when (update.status) {
            PayloadTransferUpdate.Status.IN_PROGRESS, PayloadTransferUpdate.Status.SUCCESS -> {
                if ((out.totals[update.payloadId] ?: 0L) <= 0L) out.totals[update.payloadId] = update.totalBytes
                out.sent[update.payloadId] = update.bytesTransferred
                if (update.status == PayloadTransferUpdate.Status.SUCCESS) out.done += update.payloadId
                val total = out.totals.values.sum().coerceAtLeast(1)
                val progress = (out.sent.values.sum().toFloat() / total).coerceIn(0f, 1f)
                if (out.done.size == out.totals.size) {
                    out.sheet.setDisc(initialOf(out.peerName), out.overall(1f))
                    out.sheet.setStage(out.peerName, "La está guardando…", songDetail(out, ""))
                } else {
                    out.sheet.setDisc(initialOf(out.peerName), out.overall(progress))
                    out.sheet.setStage(out.peerName, "Pasando${out.place} · ${(progress * 100).toInt()}%", songDetail(out, "Mantén los teléfonos cerca."))
                }
            }
            else -> failOutgoing(out, "Se cortó la transferencia. Intenta de nuevo con los teléfonos más cerca.")
        }
    }

    private fun onAck(out: Outgoing, ok: Boolean) {
        if (!ok) { failOutgoing(out, "${out.peerName} no pudo guardar «${out.bundle.title}»."); return }
        if (out.index + 1 < out.count) { nextSong(out); return }
        out.delivered = true
        out.sheet.setDisc(initialOf(out.peerName), 1f, done = true)
        // A computer finds its own lyrics; only another phone takes the cached ones.
        val computer = out.lanOs != null && out.lanOs != "android"
        if (out.count > 1) out.sheet.setStage(out.peerName, "Le llegaron las ${out.count}",
            "Ya están en su biblioteca, ${if (computer) "con sus portadas" else "con portadas y letras"}.")
        else out.sheet.setStage(out.peerName, "Le llegó",
            "«${out.bundle.title}» ya está en su biblioteca, ${if (computer) "con su portada" else "con portada y letras"}.")
        out.sheet.setActions("Listo" to { endOutgoing("sent", 0) }, primary = "Listo")
        main.postDelayed({ if (outgoing === out) endOutgoing("sent", 0) }, 2200)
    }

    /** The previous song is in their library: let go of its files and send the next one the same way. */
    private fun nextSong(out: Outgoing) {
        releaseSong(out)
        out.index++
        out.sheet.showTrack(out.bundle.title, out.bundle.artist, out.bundle.artworkUri)
        out.sheet.setDisc(initialOf(out.peerName), out.overall(0f))
        val peer = out.lanPeer
        val endpoint = out.endpoint
        when {
            peer != null -> startLan(out, peer)
            endpoint != null -> startPayloads(out, endpoint)
        }
    }

    private fun releaseSong(out: Outgoing) {
        out.lan = null
        out.totals.clear(); out.sent.clear(); out.done.clear()
        val descriptors = out.descriptors.toList(); out.descriptors.clear()
        val manifest = out.manifestFile; out.manifestFile = null
        main.postDelayed({ descriptors.forEach { runCatching { it.close() } }; manifest?.delete() }, 1000)
    }

    private fun failOutgoing(out: Outgoing, message: String) {
        out.sheet.setPeers(emptyList(), null)
        out.sheet.setDisc(initialOf(out.peerName), null)
        val partial = if (out.count > 1 && out.index > 0) " Le llegaron ${out.index} de ${out.count}." else ""
        out.sheet.setStage(out.peerName.ifEmpty { "Pasar a alguien cerca" }, "No se pudo pasar", message + partial)
        out.sheet.setActions("Cerrar" to { out.sheet.close() })
        endOutgoing("error", null)
    }

    /** [closeSheetAfter] null leaves the sheet up so the person can read why it ended. */
    private fun endOutgoing(result: String, closeSheetAfter: Long?) {
        val out = outgoing ?: return
        outgoing = null
        runCatching { lan.stopDiscovery() }
        stopNearbyDiscovery()
        out.lan?.let { if (!out.delivered) it.cancel() }
        out.totals.keys.filter { it !in out.done }.forEach { runCatching { client.cancelPayload(it) } }
        out.endpoint?.takeIf { out.lan == null && it !in out.lanPeers }
            ?.let { endpoint -> main.postDelayed({ client.disconnectFromEndpoint(endpoint) }, if (out.delivered) 400 else 0) }
        main.postDelayed({ out.descriptors.forEach { runCatching { it.close() } }; out.manifestFile?.delete() }, 1000)
        closeSheetAfter?.let { out.sheet.close(it) }
        out.finish(result)
        refreshAdvertising()
    }

    // ---- Receiving -----------------------------------------------------------------------------

    private fun ask(endpoint: String, info: ConnectionInfo) {
        val request = ShareProtocol.decodeRequest(info.endpointInfo)
        val host = activity()
        if (request == null || host == null || outgoing != null || incoming != null) { client.rejectConnection(endpoint); return }
        lateinit var inc: Incoming
        val sheet = ShareSheet(host, request.accent, darkTheme, sheetSurface) { if (incoming === inc) declineOrCancel(inc) }
        inc = Incoming(endpoint, request, sheet)
        incoming = inc
        refreshAdvertising()
        askStage(inc)
        sheet.show()
        // Nobody answered: let the sender know instead of leaving them waiting.
        main.postDelayed({ if (incoming === inc && !inc.accepted) declineOrCancel(inc) }, 60_000)
    }

    /** The question: one song by name, or a batch by its size and first song. */
    private fun askStage(inc: Incoming) {
        val request = inc.request
        inc.sheet.setDisc(initialOf(request.sender), null)
        if (inc.count > 1) inc.sheet.setStage("${request.sender} quiere pasarte", "${inc.count} canciones", "Empieza con «${request.title}»")
        else inc.sheet.setStage("${request.sender} quiere pasarte", request.title, request.artist)
        inc.sheet.setActions("Ahora no" to { declineOrCancel(inc) }, "Aceptar" to { accept(inc) }, primary = "Aceptar")
    }

    private fun askLan(knock: LanIncoming) {
        val offer = knock.offer
        val batch = offer.batch
        val current = incoming
        // The next song of the batch already accepted: straight in, no question.
        if (current != null && current.waitingNext && batch != null && current.batchId == batch.id && batch.index == current.index) {
            current.lan = knock; current.waitingNext = false
            current.title = offer.title; current.artist = offer.artist
            acceptLan(current, knock)
            return
        }
        // A later song of a batch nobody here accepted never asks on its own.
        if (batch != null && batch.index > 0) { knock.decline("declined"); return }
        val host = activity()
        if (host == null || outgoing != null || current != null) { knock.decline("busy"); return }
        val accent = runCatching { android.graphics.Color.parseColor(offer.accent) }.getOrDefault(0xff8b7cf6.toInt())
        val request = ShareProtocol.Request(offer.sender, offer.title, offer.artist, accent, batch?.count ?: 1)
        lateinit var inc: Incoming
        val sheet = ShareSheet(host, request.accent, darkTheme, sheetSurface) { if (incoming === inc) declineOrCancel(inc) }
        inc = Incoming(null, request, sheet, knock, batch?.id)
        incoming = inc
        refreshAdvertising()
        askStage(inc)
        sheet.show()
        main.postDelayed({ if (incoming === inc && !inc.accepted) declineOrCancel(inc) }, 55_000)
    }

    private fun acceptLan(inc: Incoming, knock: LanIncoming) {
        val offer = knock.offer
        inc.sheet.setDisc(initialOf(inc.request.sender), inc.overall(0f))
        inc.sheet.setStage(inc.request.sender, "Recibiendo${inc.place}…", inc.title)
        inc.sheet.setActions("Cancelar" to { declineOrCancel(inc) })
        val downloads = File(context.filesDir, "StaySound/Downloads").apply { mkdirs() }
        val audio = uniqueFile(downloads, ShareProtocol.fileName(offer.title, offer.artist, offer.audioExt))
        val artwork = offer.artworkExt?.let { File(context.filesDir, "StaySound/Artwork/shared-${inc.id}.$it").apply { parentFile?.mkdirs() } }
        knock.accept(audio, artwork,
            onProgress = { progress ->
                if (incoming === inc && !inc.saving) {
                    inc.sheet.setDisc(initialOf(inc.request.sender), inc.overall(progress))
                    inc.sheet.setStage(inc.request.sender, "Recibiendo${inc.place} · ${(progress.coerceIn(0f, 1f) * 100).toInt()}%", inc.title)
                }
            },
            onDone = { manifest ->
                if (incoming !== inc) { audio.delete(); artwork?.delete(); return@accept }
                inc.saving = true
                inc.sheet.setDisc(initialOf(inc.request.sender), inc.overall(1f))
                inc.sheet.setStage(inc.request.sender, "Guardando${inc.place} en tu biblioteca…", inc.title)
                inc.sheet.setActions()
                val song = inc.id
                emitReceived(mapOf(
                    "transferId" to song, "sender" to inc.request.sender, "manifest" to manifest,
                    "audioUri" to Uri.fromFile(audio).toString(), "artworkUri" to artwork?.takeIf { it.exists() }?.let { Uri.fromFile(it).toString() },
                ))
                main.postDelayed({ if (incoming === inc) finishReceive(song, false, "No se pudo añadir a la biblioteca.") }, 30_000)
            },
            onError = { if (incoming === inc) failIncoming(inc, "Se cortó la transferencia. Pídele que lo intente de nuevo.") },
        )
    }

    private fun accept(inc: Incoming) {
        if (inc.accepted) return
        inc.accepted = true
        inc.lan?.let { acceptLan(inc, it); return }
        val endpoint = inc.endpoint ?: return
        client.acceptConnection(endpoint, payloads)
            .addOnFailureListener { if (incoming === inc) failIncoming(inc, "Se perdió la conexión con ${inc.request.sender}.") }
        inc.sheet.setDisc(initialOf(inc.request.sender), 0f)
        inc.sheet.setStage(inc.request.sender, "Conectando…", inc.title)
        inc.sheet.setActions("Cancelar" to { declineOrCancel(inc) })
    }

    private fun declineOrCancel(inc: Incoming) {
        if (incoming !== inc) return
        val knock = inc.lan
        val endpoint = inc.endpoint
        when {
            knock != null -> if (inc.accepted) knock.cancel() else knock.decline("declined")
            endpoint != null -> if (inc.accepted) client.disconnectFromEndpoint(endpoint) else client.rejectConnection(endpoint)
        }
        endIncoming(inc, 0)
    }

    private fun onIncomingFile(inc: Incoming, payload: Payload) {
        val header = inc.header
        if (!inc.accepted || (header != null && payload.id !in header.ids) || inc.files.size >= 3) { client.cancelPayload(payload.id); return }
        inc.files[payload.id] = payload
    }

    private fun onIncomingUpdate(inc: Incoming, update: PayloadTransferUpdate) {
        if (update.payloadId !in inc.files) return
        when (update.status) {
            PayloadTransferUpdate.Status.IN_PROGRESS, PayloadTransferUpdate.Status.SUCCESS -> {
                inc.received[update.payloadId] = update.bytesTransferred
                if (inc.received.values.sum() > ShareProtocol.MAX_AUDIO_BYTES + ShareProtocol.MAX_MANIFEST_BYTES + ShareProtocol.MAX_ARTWORK_BYTES) {
                    inc.files.keys.forEach { client.cancelPayload(it) }
                    failIncoming(inc, "El archivo es demasiado grande."); return
                }
                if (update.status == PayloadTransferUpdate.Status.SUCCESS) inc.complete += update.payloadId
                val total = inc.header?.totalBytes?.takeIf { it > 0 } ?: update.totalBytes.coerceAtLeast(1)
                val progress = (inc.received.values.sum().toFloat() / total).coerceIn(0f, 1f)
                if (!inc.saving) {
                    inc.sheet.setDisc(initialOf(inc.request.sender), inc.overall(progress))
                    inc.sheet.setStage(inc.request.sender, "Recibiendo${inc.place} · ${(progress * 100).toInt()}%", inc.title)
                }
                maybeSave(inc)
            }
            else -> failIncoming(inc, "Se cortó la transferencia. Pídele que lo intente de nuevo.")
        }
    }

    private fun maybeSave(inc: Incoming) {
        val header = inc.header ?: return
        if (inc.saving || !header.ids.all { it in inc.complete && it in inc.files }) return
        inc.saving = true
        inc.sheet.setDisc(initialOf(inc.request.sender), inc.overall(1f))
        inc.sheet.setStage(inc.request.sender, "Guardando${inc.place} en tu biblioteca…", inc.title)
        inc.sheet.setActions()
        val song = inc.id
        val title = inc.title
        val artist = inc.artist
        io.execute {
            try {
                val manifest = File(context.cacheDir, "nearby/received-$song.json")
                moveReceived(inc.files.getValue(header.manifest), manifest, ShareProtocol.MAX_MANIFEST_BYTES)
                val manifestText = manifest.readText().also { manifest.delete() }
                val downloads = File(context.filesDir, "StaySound/Downloads").apply { mkdirs() }
                val audio = uniqueFile(downloads, ShareProtocol.fileName(title, artist, header.audioExtension))
                moveReceived(inc.files.getValue(header.audio), audio, ShareProtocol.MAX_AUDIO_BYTES)
                val artwork = header.artwork?.let { id ->
                    val target = File(context.filesDir, "StaySound/Artwork/shared-$song.${header.artworkExtension ?: "jpg"}").apply { parentFile?.mkdirs() }
                    runCatching { moveReceived(inc.files.getValue(id), target, ShareProtocol.MAX_ARTWORK_BYTES); target }.getOrNull()
                }
                main.post {
                    if (incoming !== inc || inc.id != song) { audio.delete(); artwork?.delete(); return@post }
                    emitReceived(mapOf(
                        "transferId" to song, "sender" to inc.request.sender, "manifest" to manifestText,
                        "audioUri" to Uri.fromFile(audio).toString(), "artworkUri" to artwork?.let { Uri.fromFile(it).toString() },
                    ))
                    // The library import runs in JS; if it never answers, do not hold the sender forever.
                    main.postDelayed({ if (incoming === inc) finishReceive(song, false, "No se pudo añadir a la biblioteca.") }, 30_000)
                }
            } catch (_: Exception) {
                main.post { if (incoming === inc) failIncoming(inc, "No se pudo guardar la canción.") }
            }
        }
    }

    fun finishReceive(transferId: String, ok: Boolean, message: String) {
        val inc = incoming?.takeIf { it.id == transferId && it.saving } ?: return
        val endpoint = inc.endpoint
        inc.lan?.ack(ok, message)
        endpoint?.let { client.sendPayload(it, Payload.fromBytes(ShareProtocol.encodeAck(ok))) }
        if (ok && inc.index + 1 < inc.count) { awaitNext(inc); return }
        endpoint?.let { main.postDelayed({ client.disconnectFromEndpoint(it) }, 900) }
        if (ok) {
            inc.sheet.setDisc(initialOf(inc.request.sender), 1f, done = true)
            if (inc.count > 1) inc.sheet.setStage(inc.request.sender, "Las ${inc.count} están en tu biblioteca", "Con sus portadas y sus letras.")
            else inc.sheet.setStage(inc.request.sender, "Lista en tu biblioteca", message.ifEmpty { "Con su portada y sus letras." })
            inc.sheet.setActions("Listo" to { inc.sheet.close() }, primary = "Listo")
            endIncoming(inc, 2600)
        } else {
            failIncoming(inc, message.ifEmpty { "No se pudo añadir a la biblioteca." })
        }
    }

    /** One song of the batch is in the library; clear the per-song state and wait for the next. */
    private fun awaitNext(inc: Incoming) {
        inc.index++
        inc.id = UUID.randomUUID().toString()
        inc.header = null; inc.files.clear(); inc.received.clear(); inc.complete.clear()
        inc.saving = false; inc.waitingNext = true
        inc.sheet.setDisc(initialOf(inc.request.sender), inc.overall(0f))
        inc.sheet.setStage(inc.request.sender, "Recibiendo${inc.place}…", "${inc.index} ya en tu biblioteca")
        inc.sheet.setActions("Cancelar" to { declineOrCancel(inc) })
        val song = inc.id
        main.postDelayed({ if (incoming === inc && inc.id == song && inc.waitingNext) failIncoming(inc, "Dejó de llegar la siguiente canción.") }, 60_000)
    }

    private fun failIncoming(inc: Incoming, message: String) {
        inc.sheet.setDisc(initialOf(inc.request.sender), null)
        val partial = if (inc.count > 1 && inc.index > 0) " Llegaron ${inc.index} de ${inc.count}." else ""
        inc.sheet.setStage(inc.request.sender, "No llegó", message + partial)
        inc.sheet.setActions("Cerrar" to { inc.sheet.close() })
        endIncoming(inc, null)
    }

    private fun endIncoming(inc: Incoming, closeSheetAfter: Long?) {
        if (incoming !== inc) return
        incoming = null
        if (!inc.saving && inc.accepted) inc.lan?.cancel()
        if (!inc.saving) inc.files.keys.filter { it !in inc.complete }.forEach { runCatching { client.cancelPayload(it) } }
        closeSheetAfter?.let { inc.sheet.close(it) }
        refreshAdvertising()
    }

    // ---- Nearby callbacks ----------------------------------------------------------------------

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val out = outgoing ?: return
            if (info.serviceId != ShareProtocol.SERVICE_ID || out.endpoint != null) return
            out.peers[endpointId] = ShareSheet.Peer(endpointId, info.endpointName.ifBlank { "StaySound" })
            renderSearching(out)
        }
        override fun onEndpointLost(endpointId: String) {
            val out = outgoing ?: return
            if (out.endpoint == null && out.peers.remove(endpointId) != null) renderSearching(out)
        }
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (info.isIncomingConnection) { ask(endpointId, info); return }
            if (outgoing?.endpoint == endpointId) client.acceptConnection(endpointId, payloads) else client.rejectConnection(endpointId)
        }
        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            val ok = resolution.status.statusCode == ConnectionsStatusCodes.STATUS_OK
            outgoing?.takeIf { it.endpoint == endpointId }?.let { out ->
                when {
                    ok -> startPayloads(out, endpointId)
                    resolution.status.statusCode == ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED ->
                        failOutgoing(out, "${out.peerName} dijo que ahora no.")
                    else -> failOutgoing(out, "No se pudo conectar con ${out.peerName}.")
                }
                return
            }
            incoming?.takeIf { it.endpoint == endpointId && it.accepted }?.let { inc ->
                if (ok) inc.sheet.setStage(inc.request.sender, "Recibiendo${inc.place}…", inc.title)
                else failIncoming(inc, "Se perdió la conexión con ${inc.request.sender}.")
            }
        }
        override fun onDisconnected(endpointId: String) {
            outgoing?.takeIf { it.endpoint == endpointId && !it.delivered }?.let { failOutgoing(it, "Se perdió la conexión con ${it.peerName}.") }
            incoming?.takeIf { it.endpoint == endpointId && !it.saving }?.let { failIncoming(it, "Se perdió la conexión con ${it.request.sender}.") }
        }
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val inc = incoming?.takeIf { it.endpoint == endpointId }
            when (payload.type) {
                Payload.Type.BYTES -> when (val message = ShareProtocol.decodeMessage(payload.asBytes())) {
                    is ShareProtocol.HeaderMessage -> inc?.takeIf { it.accepted && it.header == null }?.let {
                        if (message.header.index != it.index) {
                            client.disconnectFromEndpoint(endpointId)
                            failIncoming(it, "Las canciones llegaron desordenadas."); return
                        }
                        it.header = message.header
                        it.waitingNext = false
                        message.header.title?.let { title -> it.title = title }
                        message.header.artist?.let { artist -> it.artist = artist }
                        if (it.count > 1) it.sheet.setStage(it.request.sender, "Recibiendo${it.place}…", it.title)
                        // Files that started before the header must belong to it.
                        it.files.keys.filter { id -> id !in message.header.ids }.forEach { id -> client.cancelPayload(id); it.files.remove(id) }
                        maybeSave(it)
                    }
                    is ShareProtocol.AckMessage -> outgoing?.takeIf { it.endpoint == endpointId }?.let { onAck(it, message.ok) }
                    null -> inc?.takeIf { it.accepted && it.header == null }?.let {
                        client.disconnectFromEndpoint(endpointId)
                        failIncoming(it, "Llegó algo que no es una canción de StaySound.")
                    }
                }
                Payload.Type.FILE -> if (inc != null) onIncomingFile(inc, payload) else client.cancelPayload(payload.id)
                else -> client.cancelPayload(payload.id)
            }
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            outgoing?.takeIf { it.endpoint == endpointId }?.let { onOutgoingUpdate(it, update) }
            incoming?.takeIf { it.endpoint == endpointId }?.let { onIncomingUpdate(it, update) }
        }
    }

    // ---- Files ---------------------------------------------------------------------------------

    private fun moveReceived(payload: Payload, target: File, limit: Long) {
        val file = payload.asFile() ?: error("not a file")
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) file.asUri() else null
        if (uri != null) {
            context.contentResolver.openInputStream(uri)?.use { copyLimited(it, target, limit) } ?: error("unreadable")
            runCatching { context.contentResolver.delete(uri, null, null) }
        } else {
            @Suppress("DEPRECATION") val source = file.asJavaFile() ?: error("missing")
            source.inputStream().use { copyLimited(it, target, limit) }
            source.delete()
        }
    }

    private fun copyLimited(input: InputStream, target: File, limit: Long) {
        val partial = File(target.parentFile, "${target.name}.part")
        var written = 0L
        partial.outputStream().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                written += read
                if (written > limit) { partial.delete(); error("too large") }
                output.write(buffer, 0, read)
            }
        }
        if (written == 0L) { partial.delete(); error("empty") }
        if (!partial.renameTo(target)) { partial.delete(); error("rename") }
    }

    private fun uniqueFile(dir: File, name: String): File {
        val stem = name.substringBeforeLast('.'); val extension = name.substringAfterLast('.')
        var candidate = File(dir, name); var n = 2
        while (candidate.exists()) candidate = File(dir, "$stem ($n).$extension").also { n++ }
        return candidate
    }

    private fun parseUri(value: String): Uri = if (value.startsWith("/")) Uri.fromFile(File(value)) else Uri.parse(value)
    private fun isLocal(value: String) = value.startsWith("/") || value.startsWith("file:") || value.startsWith("content:")

    private fun displayName(value: String): String? {
        val uri = parseUri(value)
        if (uri.scheme != "content") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }

    /** The file's real extension when the provider knows it; the receiver rejects anything not audio. */
    fun audioExtension(uri: String, fallback: String): String =
        ShareProtocol.extensionOf(displayName(uri), fallback).takeIf { it in ShareProtocol.AUDIO_EXTENSIONS }
            ?: fallback.takeIf { it in ShareProtocol.AUDIO_EXTENSIONS } ?: "mp3"

    private fun radioMessage(error: Exception, fallback: String = "No se pudo buscar teléfonos cerca."): String =
        when ((error as? ApiException)?.statusCode) {
            ConnectionsStatusCodes.STATUS_BLUETOOTH_ERROR, ConnectionsStatusCodes.STATUS_RADIO_ERROR ->
                "Enciende Bluetooth y Wi‑Fi e intenta de nuevo."
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH, ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_FINE_LOCATION,
            ConnectionsStatusCodes.MISSING_PERMISSION_NEARBY_WIFI_DEVICES, ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_SCAN,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADVERTISE, ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_CONNECT ->
                "StaySound necesita permiso para encontrar dispositivos cercanos."
            else -> fallback
        }

    fun shutdown() {
        outgoing?.let { endOutgoing("cancelled", 0) }
        incoming?.let { declineOrCancel(it) }
        if (playServices) runCatching { client.stopAllEndpoints() }
        runCatching { lan.shutdown() }
        advertising = false
        io.shutdown()
    }
}
