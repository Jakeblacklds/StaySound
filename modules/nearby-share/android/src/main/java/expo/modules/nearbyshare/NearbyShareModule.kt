package expo.modules.nearbyshare

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import expo.modules.interfaces.permissions.PermissionsStatus
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

/** Pass a song, with its cover and lyrics, to another StaySound nearby (Nearby Connections) or on the same Wi‑Fi (LanShare). */
class NearbyShareModule : Module() {
    private var controller: NearbyShareController? = null

    private fun controller(): NearbyShareController {
        controller?.let { return it }
        val context = appContext.reactContext?.applicationContext ?: throw IllegalStateException("React context is not available.")
        return NearbyShareController(context, { appContext.currentActivity }) { sendEvent("onReceived", it) }.also { controller = it }
    }

    override fun definition() = ModuleDefinition {
        Name("NearbyShare")
        Events("onReceived")

        // The Wi‑Fi path works on any phone; Nearby (phone to phone off-network) also needs Play services.
        Function("isAvailable") { appContext.reactContext != null }

        Function("hasNearbyRadio") {
            val context = appContext.reactContext ?: return@Function false
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
        }

        Function("hasPermissions") {
            appContext.reactContext?.let { NearbyPermissions.granted(it) } ?: false
        }

        AsyncFunction("requestPermissions") { promise: Promise ->
            val permissions = appContext.permissions ?: return@AsyncFunction promise.resolve(false)
            permissions.askForPermissions({ result ->
                promise.resolve(result.values.all { it.status == PermissionsStatus.GRANTED })
            }, *NearbyPermissions.required())
        }

        AsyncFunction("setReceiving") { enabled: Boolean, name: String ->
            controller().setReceiving(enabled, name)
        }.runOnQueue(Queues.MAIN)

        Function("setAppearance") { dark: Boolean, surface: String ->
            controller().setAppearance(dark, surface)
        }

        AsyncFunction("send") { bundle: Map<String, Any?>, promise: Promise ->
            val share = controller()
            val parsed = parse(share, bundle) ?: return@AsyncFunction promise.resolve("error")
            share.send(listOf(parsed)) { promise.resolve(it) }
        }.runOnQueue(Queues.MAIN)

        // Several songs to one person: picked once, accepted once, sent one after another.
        AsyncFunction("sendMany") { bundles: List<Map<String, Any?>>, promise: Promise ->
            val share = controller()
            val parsed = bundles.mapNotNull { parse(share, it) }
            if (parsed.isEmpty()) return@AsyncFunction promise.resolve("error")
            share.send(parsed) { promise.resolve(it) }
        }.runOnQueue(Queues.MAIN)

        AsyncFunction("finishReceive") { transferId: String, ok: Boolean, message: String ->
            controller?.finishReceive(transferId, ok, message)
        }.runOnQueue(Queues.MAIN)

        OnActivityEntersForeground { controller?.setForeground(true) }
        OnActivityEntersBackground { controller?.setForeground(false) }
        OnDestroy {
            val ending = controller ?: return@OnDestroy
            controller = null
            Handler(Looper.getMainLooper()).post { ending.shutdown() }
        }
    }

    private fun parse(share: NearbyShareController, bundle: Map<String, Any?>): SendBundle? {
        val audioUri = bundle["audioUri"] as? String
        val manifest = bundle["manifest"] as? String
        val title = (bundle["title"] as? String).orEmpty()
        if (audioUri.isNullOrBlank() || manifest.isNullOrBlank() || title.isBlank()) return null
        val accent = runCatching { Color.parseColor(bundle["accent"] as? String) }.getOrDefault(0xff8b7cf6.toInt())
        return SendBundle(
            audioUri = audioUri,
            audioExtension = share.audioExtension(audioUri, (bundle["audioExtension"] as? String)?.lowercase() ?: "mp3"),
            artworkUri = (bundle["artworkUri"] as? String)?.ifBlank { null },
            manifest = manifest, title = title, artist = (bundle["artist"] as? String).orEmpty(),
            sender = (bundle["sender"] as? String)?.ifBlank { null } ?: android.os.Build.MODEL, accent = accent,
        )
    }
}
