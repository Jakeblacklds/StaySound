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

internal data class SendBundle(
    val audioUri: String, val audioExtension: String, val artworkUri: String?, val manifest: String,
    val title: String, val artist: String, val sender: String, val accent: Int,
)

/**
 * Owns the Nearby Connections session. One transfer at a time, in either direction; while one
 * runs this phone stops advertising so nobody else can knock.
 */
internal class NearbyShareController(
    private val context: Context,
    private val activity: () -> Activity?,
    private val emitReceived: (Map<String, Any?>) -> Unit,
) {
    private val client by lazy { Nearby.getConnectionsClient(context) }
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val strategy = Strategy.P2P_POINT_TO_POINT

    private var receiveEnabled = false
    private var receiveName = Build.MODEL ?: "StaySound"
    private var foreground = true
    private var advertising = false

    private class Outgoing(val bundle: SendBundle, val sheet: ShareSheet, val finish: (String) -> Unit) {
        val peers = LinkedHashMap<String, ShareSheet.Peer>()
        var endpoint: String? = null
        var peerName = ""
        val totals = HashMap<Long, Long>()
        val sent = HashMap<Long, Long>()
        val done = HashSet<Long>()
        val descriptors = mutableListOf<ParcelFileDescriptor>()
        var manifestFile: File? = null
        var delivered = false
    }

    private class Incoming(val endpoint: String, val request: ShareProtocol.Request, val sheet: ShareSheet) {
        val id: String = UUID.randomUUID().toString()
        var accepted = false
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
        val wanted = receiveEnabled && foreground && outgoing == null && incoming == null && NearbyPermissions.granted(context)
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

    fun send(bundle: SendBundle, finish: (String) -> Unit) {
        if (outgoing != null || incoming != null) { finish("busy"); return }
        val host = activity() ?: run { finish("error"); return }
        lateinit var out: Outgoing
        val sheet = ShareSheet(host, bundle.accent) { if (outgoing === out) endOutgoing("cancelled", null) }
        out = Outgoing(bundle, sheet, finish)
        outgoing = out
        refreshAdvertising()
        sheet.showTrack(bundle.title, bundle.artist, bundle.artworkUri)
        renderSearching(out)
        sheet.show()
        client.startDiscovery(ShareProtocol.SERVICE_ID, discovery, DiscoveryOptions.Builder().setStrategy(strategy).build())
            .addOnFailureListener { error -> if (outgoing === out) failOutgoing(out, radioMessage(error)) }
    }

    private fun renderSearching(out: Outgoing) {
        val peers = out.peers.values.toList()
        out.sheet.setDisc("", null, searching = peers.isEmpty())
        if (peers.isEmpty()) out.sheet.setStage("Pasar a alguien cerca", "Buscando StaySounds…",
            "La otra persona necesita StaySound abierto y «Recibir de cerca» activado en Ajustes.")
        else out.sheet.setStage("Pasar a alguien cerca", if (peers.size == 1) "¿A quién se la pasas?" else "Elige a quién",
            "Bluetooth la encuentra, Wi‑Fi Direct la lleva.")
        out.sheet.setPeers(peers) { pick(out, it) }
        out.sheet.setActions("Cancelar" to { endOutgoing("cancelled", 0) })
    }

    private fun pick(out: Outgoing, peer: ShareSheet.Peer) {
        if (out.endpoint != null) return
        out.endpoint = peer.id; out.peerName = peer.name
        client.stopDiscovery()
        out.sheet.setPeers(emptyList(), null)
        out.sheet.setDisc(initialOf(peer.name), 0f)
        out.sheet.setStage(peer.name, "Esperando a que acepte…", "Le aparece «${out.bundle.title}» en su teléfono.")
        val request = ShareProtocol.Request(out.bundle.sender, out.bundle.title, out.bundle.artist, out.bundle.accent)
        client.requestConnection(ShareProtocol.encodeRequest(request), peer.id, lifecycle)
            .addOnFailureListener { error -> if (outgoing === out) failOutgoing(out, radioMessage(error, "No se pudo conectar con ${peer.name}.")) }
    }

    private fun startPayloads(out: Outgoing, endpoint: String) {
        out.sheet.setStage(out.peerName, "Pasando…", "Mantén los teléfonos cerca.")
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
                val header = ShareProtocol.Header(manifestPayload.id, audioPayload.id, artworkPayload?.id,
                    out.bundle.audioExtension, artworkPayload?.let { artworkExtension }, out.totals.values.sum())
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
                    out.sheet.setDisc(initialOf(out.peerName), 1f)
                    out.sheet.setStage(out.peerName, "La está guardando…", "")
                } else {
                    out.sheet.setDisc(initialOf(out.peerName), progress)
                    out.sheet.setStage(out.peerName, "Pasando · ${(progress * 100).toInt()}%", "Mantén los teléfonos cerca.")
                }
            }
            else -> failOutgoing(out, "Se cortó la transferencia. Intenta de nuevo con los teléfonos más cerca.")
        }
    }

    private fun onAck(out: Outgoing, ok: Boolean) {
        if (!ok) { failOutgoing(out, "${out.peerName} no pudo guardarla."); return }
        out.delivered = true
        out.sheet.setDisc(initialOf(out.peerName), 1f, done = true)
        out.sheet.setStage(out.peerName, "Le llegó", "«${out.bundle.title}» ya está en su biblioteca, con portada y letras.")
        out.sheet.setActions("Listo" to { endOutgoing("sent", 0) }, primary = "Listo")
        main.postDelayed({ if (outgoing === out) endOutgoing("sent", 0) }, 2200)
    }

    private fun failOutgoing(out: Outgoing, message: String) {
        out.sheet.setPeers(emptyList(), null)
        out.sheet.setDisc(initialOf(out.peerName), null)
        out.sheet.setStage(out.peerName.ifEmpty { "Pasar a alguien cerca" }, "No se pudo pasar", message)
        out.sheet.setActions("Cerrar" to { out.sheet.close() })
        endOutgoing("error", null)
    }

    /** [closeSheetAfter] null leaves the sheet up so the person can read why it ended. */
    private fun endOutgoing(result: String, closeSheetAfter: Long?) {
        val out = outgoing ?: return
        outgoing = null
        runCatching { client.stopDiscovery() }
        out.totals.keys.filter { it !in out.done }.forEach { runCatching { client.cancelPayload(it) } }
        out.endpoint?.let { endpoint -> main.postDelayed({ client.disconnectFromEndpoint(endpoint) }, if (out.delivered) 400 else 0) }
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
        val sheet = ShareSheet(host, request.accent) { if (incoming === inc) declineOrCancel(inc) }
        inc = Incoming(endpoint, request, sheet)
        incoming = inc
        refreshAdvertising()
        sheet.setDisc(initialOf(request.sender), null)
        sheet.setStage("${request.sender} quiere pasarte", request.title, request.artist)
        sheet.setActions("Ahora no" to { declineOrCancel(inc) }, "Aceptar" to { accept(inc) }, primary = "Aceptar")
        sheet.show()
        // Nobody answered: let the sender know instead of leaving them waiting.
        main.postDelayed({ if (incoming === inc && !inc.accepted) declineOrCancel(inc) }, 60_000)
    }

    private fun accept(inc: Incoming) {
        if (inc.accepted) return
        inc.accepted = true
        client.acceptConnection(inc.endpoint, payloads)
            .addOnFailureListener { if (incoming === inc) failIncoming(inc, "Se perdió la conexión con ${inc.request.sender}.") }
        inc.sheet.setDisc(initialOf(inc.request.sender), 0f)
        inc.sheet.setStage(inc.request.sender, "Conectando…", inc.request.title)
        inc.sheet.setActions("Cancelar" to { declineOrCancel(inc) })
    }

    private fun declineOrCancel(inc: Incoming) {
        if (incoming !== inc) return
        if (inc.accepted) client.disconnectFromEndpoint(inc.endpoint) else client.rejectConnection(inc.endpoint)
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
                    inc.sheet.setDisc(initialOf(inc.request.sender), progress)
                    inc.sheet.setStage(inc.request.sender, "Recibiendo · ${(progress * 100).toInt()}%", inc.request.title)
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
        inc.sheet.setDisc(initialOf(inc.request.sender), 1f)
        inc.sheet.setStage(inc.request.sender, "Guardando en tu biblioteca…", inc.request.title)
        inc.sheet.setActions()
        io.execute {
            try {
                val manifest = File(context.cacheDir, "nearby/received-${inc.id}.json")
                moveReceived(inc.files.getValue(header.manifest), manifest, ShareProtocol.MAX_MANIFEST_BYTES)
                val manifestText = manifest.readText().also { manifest.delete() }
                val downloads = File(context.filesDir, "StaySound/Downloads").apply { mkdirs() }
                val audio = uniqueFile(downloads, ShareProtocol.fileName(inc.request.title, inc.request.artist, header.audioExtension))
                moveReceived(inc.files.getValue(header.audio), audio, ShareProtocol.MAX_AUDIO_BYTES)
                val artwork = header.artwork?.let { id ->
                    val target = File(context.filesDir, "StaySound/Artwork/shared-${inc.id}.${header.artworkExtension ?: "jpg"}").apply { parentFile?.mkdirs() }
                    runCatching { moveReceived(inc.files.getValue(id), target, ShareProtocol.MAX_ARTWORK_BYTES); target }.getOrNull()
                }
                main.post {
                    if (incoming !== inc) { audio.delete(); artwork?.delete(); return@post }
                    emitReceived(mapOf(
                        "transferId" to inc.id, "sender" to inc.request.sender, "manifest" to manifestText,
                        "audioUri" to Uri.fromFile(audio).toString(), "artworkUri" to artwork?.let { Uri.fromFile(it).toString() },
                    ))
                    // The library import runs in JS; if it never answers, do not hold the sender forever.
                    main.postDelayed({ if (incoming === inc) finishReceive(inc.id, false, "No se pudo añadir a la biblioteca.") }, 30_000)
                }
            } catch (_: Exception) {
                main.post { if (incoming === inc) failIncoming(inc, "No se pudo guardar la canción.") }
            }
        }
    }

    fun finishReceive(transferId: String, ok: Boolean, message: String) {
        val inc = incoming?.takeIf { it.id == transferId } ?: return
        client.sendPayload(inc.endpoint, Payload.fromBytes(ShareProtocol.encodeAck(ok)))
        if (ok) {
            inc.sheet.setDisc(initialOf(inc.request.sender), 1f, done = true)
            inc.sheet.setStage(inc.request.sender, "Lista en tu biblioteca", message.ifEmpty { "Con su portada y sus letras." })
            inc.sheet.setActions("Listo" to { inc.sheet.close() }, primary = "Listo")
            main.postDelayed({ client.disconnectFromEndpoint(inc.endpoint) }, 900)
            endIncoming(inc, 2600)
        } else {
            main.postDelayed({ client.disconnectFromEndpoint(inc.endpoint) }, 900)
            failIncoming(inc, message.ifEmpty { "No se pudo añadir a la biblioteca." })
        }
    }

    private fun failIncoming(inc: Incoming, message: String) {
        inc.sheet.setDisc(initialOf(inc.request.sender), null)
        inc.sheet.setStage(inc.request.sender, "No llegó", message)
        inc.sheet.setActions("Cerrar" to { inc.sheet.close() })
        endIncoming(inc, null)
    }

    private fun endIncoming(inc: Incoming, closeSheetAfter: Long?) {
        if (incoming !== inc) return
        incoming = null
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
                if (ok) inc.sheet.setStage(inc.request.sender, "Recibiendo…", inc.request.title)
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
                        it.header = message.header
                        // Files that started before the header must belong to it.
                        it.files.keys.filter { id -> id !in message.header.ids }.forEach { id -> client.cancelPayload(id); it.files.remove(id) }
                        maybeSave(it)
                    }
                    is ShareProtocol.AckMessage -> outgoing?.takeIf { it.endpoint == endpointId }?.let { onAck(it, message.ok) }
                    null -> inc?.takeIf { it.accepted && it.header == null }?.let {
                        client.disconnectFromEndpoint(it.endpoint)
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
        runCatching { client.stopAllEndpoints() }
        advertising = false
        io.shutdown()
    }
}
