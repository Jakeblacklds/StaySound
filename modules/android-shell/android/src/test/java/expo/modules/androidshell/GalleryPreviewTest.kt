package expo.modules.androidshell

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import expo.modules.detailview.DetailView
import expo.modules.equalizerview.EqualizerView
import expo.modules.homeview.HomeView
import expo.modules.kotlin.AppContext
import expo.modules.libraryview.LibraryView
import expo.modules.onboardingview.OnboardingView
import expo.modules.playlistview.PlaylistView
import expo.modules.searchview.SearchView
import expo.modules.settingsview.SettingsView
import expo.modules.tidaldetailview.TidalDetailView
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * Every native screen and the sheets it opens, drawn to build/gallery without a phone. It asserts
 * nothing beyond "this renders"; its job is to let someone look at the whole app at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w840dp-h940dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryPreviewTest {
    private lateinit var activity: Activity
    private lateinit var appContext: AppContext
    private lateinit var host: FrameLayout
    private lateinit var context: android.content.Context
    private var keep: Any? = null
    private val directory = File("build/gallery").apply { mkdirs() }

    private val night = mapOf("background" to "#0B0B0C", "onBackground" to "#FFFFFF", "surface" to "#151517", "surfaceVariant" to "#232326",
        "primary" to "#FFFFFF", "onPrimary" to "#0B0B0C", "secondary" to "#C8C8CC", "onSurface" to "#FFFFFF", "onSurfaceVariant" to "#B4B4BA",
        "text" to "#FFFFFF", "subtle" to "#B4B4BA", "muted" to "#B4B4BA", "outline" to "#5A5A60", "outlineVariant" to "#2C2C30", "error" to "#FFB4AB", "dark" to "true", "motion" to "on", "lightweight" to "false")
    private val day = mapOf("background" to "#FFFFFF", "onBackground" to "#0B0B0C", "surface" to "#FFFFFF", "surfaceVariant" to "#F2F2F3",
        "primary" to "#111113", "onPrimary" to "#FFFFFF", "secondary" to "#45454A", "onSurface" to "#0B0B0C", "onSurfaceVariant" to "#5E5E64",
        "text" to "#0B0B0C", "subtle" to "#5E5E64", "muted" to "#5E5E64", "outline" to "#C7C7CC", "outlineVariant" to "#E6E6E8", "error" to "#C62828", "dark" to "false", "motion" to "on", "lightweight" to "false")
    private val amber = night + mapOf("background" to "#0E0C12", "surface" to "#1A1720", "surfaceVariant" to "#2A2532", "primary" to "#F2B36B", "onPrimary" to "#1B1205", "onSurfaceVariant" to "#B9B3C4", "subtle" to "#B9B3C4")

    @Before fun standIns() {
        // Same stand-ins as player-chrome's FoldLayoutPreviewTest: React's JNI and event plumbing never run here.
        com.facebook.soloader.SoLoader.setInTestMode()
        com.facebook.soloader.nativeloader.NativeLoader.initIfUninitialized(object : com.facebook.soloader.nativeloader.NativeLoaderDelegate {
            override fun loadLibrary(name: String, flags: Int) = true
            override fun getLibraryPath(name: String): String? = null
            override fun getSoSourcesVersion() = 0
        })
        val flags = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlags")
        val local = Class.forName("com.facebook.react.internal.featureflags.ReactNativeFeatureFlagsLocalAccessor").getDeclaredConstructor().apply { isAccessible = true }
        runCatching { flags.declaredMethods.first { it.name.startsWith("setAccessorProvider") }.invoke(flags.getField("INSTANCE").get(null), { local.newInstance() }) }
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        appContext = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, AppContext::class.java) as AppContext
        // Endless animations (records, spinners) otherwise post frames without moving the clock.
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(32))
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        // Events reach a React context with no catalyst instance and go nowhere.
        val react = object : com.facebook.react.bridge.BridgeReactContext(activity.application) {
            private val none = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader,
                arrayOf(com.facebook.react.bridge.CatalystInstance::class.java)) { _, _, _ -> null } as com.facebook.react.bridge.CatalystInstance
            @Suppress("DEPRECATION") override fun getCatalystInstance() = none
        }
        context = com.facebook.react.uimanager.ThemedReactContext(react, activity, null, -1)
        val runtime = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, expo.modules.kotlin.RuntimeContext::class.java)
        fun put(target: Any, field: String, value: Any) = target.javaClass.getDeclaredField(field).apply { isAccessible = true }.set(target, value)
        put(runtime, "reactContextHolder", java.lang.ref.WeakReference(react)); put(appContext, "hostingRuntimeContext", runtime)
        keep = react
        loadFont()
        host = FrameLayout(activity); activity.setContentView(host)
    }

    /** The app registers its typeface at launch; the renders must use the same one. */
    private fun loadFont() {
        val assets = File("../../../assets/fonts")
        fun font(name: String, weight: Int) = android.graphics.fonts.Font.Builder(File(assets, name)).setWeight(weight).build()
        val family = android.graphics.fonts.FontFamily.Builder(font("apple/SFPRODISPLAYREGULAR.ttf", 400))
            .addFont(font("apple/SFPRODISPLAYMEDIUM.ttf", 500)).addFont(font("apple/SFPRODISPLAYBOLD.ttf", 700)).build()
        val manager = com.facebook.react.common.assets.ReactFontManager.getInstance()
        manager.addCustomFont("StaySound", android.graphics.Typeface.CustomFallbackBuilder(family).build())
        manager.addCustomFont("SpaceMono", android.graphics.Typeface.createFromFile(File(assets, "SpaceMono-Regular.ttf")))
    }

    private val density get() = activity.resources.displayMetrics.density
    private fun <T : View> mount(view: T, w: Int = 411, h: Int = 900): T {
        host.removeAllViews(); host.addView(view, FrameLayout.LayoutParams((w * density).toInt(), (h * density).toInt())); return view
    }
    private fun lay(view: View) {
        val p = view.layoutParams
        view.measure(View.MeasureSpec.makeMeasureSpec(p.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(p.height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, p.width, p.height)
    }
    /** Lists diff on worker threads and rows animate in; give both time to land. */
    private fun settle(view: View) = repeat(9) { Thread.sleep(50); ShadowLooper.idleMainLooper(480, TimeUnit.MILLISECONDS); lay(view) }
    private fun texts(root: View, out: MutableList<TextView> = mutableListOf()): List<TextView> {
        if (root is TextView) out.add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) texts(root.getChildAt(i), out)
        return out
    }
    private fun press(root: View, label: String) {
        fun find(view: View): View? {
            if ((view is TextView && view.text.toString() == label) || view.contentDescription?.toString()?.startsWith(label) == true) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        var target: View? = find(root) ?: error("No “$label” on screen: ${texts(root).map { it.text }}")
        while (target != null && !target.hasOnClickListeners()) target = target.parent as? View
        target!!.performClick()
    }
    private fun shoot(view: View, name: String) {
        // Single-line text scrolls horizontally in Robolectric's layout; pin it so it draws.
        texts(view).forEach { if (it !is android.widget.EditText) it.setHorizontallyScrolling(false) }
        lay(view)
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image); view.draw(canvas)
        save(image, name)
    }
    /** The open sheet over the screen it came from. */
    private fun shootSheet(view: View, name: String) {
        ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS)
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing } ?: error("No sheet for $name")
        val decor = dialog.window!!.decorView
        val w = view.width; val h = view.height
        fun measure() { decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)); decor.layout(0, 0, w, h) }
        measure(); texts(decor).forEach { if (it !is android.widget.EditText) it.setHorizontallyScrolling(false) }
        ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS)
        // A dialog's window never draws here, so its arrival stays on the first frame; finish it by hand.
        fun land(v: View) { if (v.alpha == .3f || v.alpha == .4f) { v.animate().cancel(); v.alpha = 1f; v.translationX = 0f; v.translationY = 0f }; if (v is ViewGroup) for (i in 0 until v.childCount) land(v.getChildAt(i)) }
        land(decor); measure()
        val image = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image); view.draw(canvas); canvas.drawColor(0x80000000.toInt()); decor.draw(canvas)
        save(image, name)
        dialog.dismiss(); ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
    }
    private fun save(image: Bitmap, name: String) {
        val small = Bitmap.createScaledBitmap(image, image.width * 3 / 4, image.height * 3 / 4, true)
        File(directory, "$name.png").outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle(); small.recycle()
    }

    // ---- Fixtures -------------------------------------------------------------------------------

    private val titles = listOf("Hasta la Raíz", "Nunca Es Suficiente", "Lo Que Construimos", "Mi Tierra Veracruzana", "Tú Sí Sabes Quererme",
        "Soledad y el Mar", "Mexicana Hermosa", "Danza de Gardenias", "Alma Mía", "Rocío de Todos los Campos", "Ya No Vivo por Vivir", "Derecho de Nacimiento", "Partir de Mí", "Un Lugar Renacido")
    private val people = listOf("Natalia Lafourcade", "Silvana Estrada", "Jorge Drexler", "Café Tacvba", "Mon Laferte")
    private fun obj(vararg pairs: Pair<String, Any>) = JSONObject().apply { pairs.forEach { put(it.first, it.second) } }
    private fun <T> array(items: Iterable<T>, map: (T) -> Any) = JSONArray(items.map(map))

    private val libraryLabels = mapOf("title" to "Biblioteca", "search" to "Buscar en tu biblioteca", "songs" to "Canciones", "albums" to "Álbumes", "artists" to "Artistas",
        "scan" to "Escanear", "scanning" to "Escaneando…", "scanWhere" to "¿Dónde buscar?", "cancel" to "Cancelar", "create" to "Crear", "options" to "Opciones", "queue" to "Agregar a cola",
        "playlist" to "Agregar a playlist", "newPlaylist" to "Nueva playlist", "playlistName" to "Nombre de la playlist", "remove" to "Quitar de la biblioteca", "deleteFile" to "Borrar del dispositivo",
        "removeMessage" to "Se quitará “{title}” de tu biblioteca. El archivo permanecerá en tu dispositivo.", "deleteFileMessage" to "Se borrará “{title}” permanentemente del dispositivo. Esta acción no se puede deshacer.",
        "downloads" to "Descargas", "music" to "Música", "allFolders" to "Todas las carpetas", "pickFolder" to "Elegir carpeta…", "pass" to "Pasar", "selectedOne" to "1 canción", "selectedMany" to "{n} canciones",
        "selectAll" to "Todas", "selectNone" to "Ninguna", "cancelSelection" to "Dejar de elegir", "play" to "Reproducir", "shuffle" to "Aleatorio", "picked" to "Elegida", "locale" to "es-MX", "album" to "álbum", "albumPlural" to "álbumes",
        "emptyTitle" to "Tu biblioteca está vacía", "emptyDescription" to "Escanea tu dispositivo para encontrar música", "noResults" to "Sin resultados", "emptySongs" to "Tu biblioteca está vacía", "retry" to "Reintentar")
    private fun library() = obj(
        "songs" to array(0..47) { i -> obj("id" to "s$i", "title" to titles[i % 14] + listOf("", " (En Vivo)", " II", " (Demo)")[i / 14], "artist" to people[i % 5], "uri" to "file:///$i.flac", "subtitle" to "${people[i % 5]} · Álbum ${i % 4}", "duration" to 214_000 + i * 7000, "favorite" to (i == 2)) },
        "albums" to array(0..7) { i -> obj("id" to "a$i", "title" to titles[i], "subtitle" to people[i % 5]) },
        "artists" to array(0..9) { i -> obj("id" to "p$i", "title" to (people + listOf("Carla Morrison", "Rubén Blades", "Lila Downs", "Zoé", "Ximena Sariñana"))[i], "count" to (i * 3) % 7 + 1) },
        "playlists" to array(0..2) { i -> obj("id" to "l$i", "name" to listOf("Para manejar", "Domingo", "Gym")[i]) })

    private fun settingsSnapshot() = obj("language" to "es", "mode" to "system", "dynamicColors" to false, "lightweightMode" to false, "accentColor" to "#FFFFFF", "spectrumTheme" to "refractionVeil",
        "spectrumDelayMs" to 380, "userName" to "Jake", "avatar" to "", "soulseekUser" to "jake_fm", "quality" to "LOSSLESS", "mirror" to "auto", "mirrorLabel" to "Automático",
        "mirrors" to JSONArray().put(obj("url" to "https://a", "label" to "Triton")).put(obj("url" to "https://b", "label" to "Europa")), "equalizerSummary" to "StaySound", "missingMetadataCount" to 12, "trackCount" to 248, "busy" to false,
        "artworkStatus" to "", "scanFolder" to "/storage/emulated/0/Download/", "scanFolderName" to "", "nearbyAvailable" to true, "nearbyReceive" to true, "lyricsFont" to "serif",
        "lyricsSources" to JSONArray().put(obj("id" to "apple", "label" to "Apple Music", "enabled" to true)).put(obj("id" to "lrclib", "label" to "LRCLIB", "enabled" to true)).put(obj("id" to "genius", "label" to "Genius", "enabled" to false)),
        "lyricsFonts" to JSONArray().put(obj("id" to "apple", "label" to "StaySound")).put(obj("id" to "serif", "label" to "Serif")),
        "update" to obj("enabled" to true, "status" to "idle", "otaReady" to false, "binaryVersion" to "", "error" to "", "installedVersion" to "1.1.2 (6)"))

    private fun tracks(n: Int) = array(0 until n) { i -> obj("id" to "t$i", "title" to titles[i % titles.size], "artist" to people[i % 5], "durationMs" to 201_000 + i * 9000, "artistId" to "p${i % 5}") }

    // ---- Screens --------------------------------------------------------------------------------

    @Test fun settings() {
        for ((name, colors) in listOf("dark" to night, "light" to day)) {
            val view = mount(SettingsView(context, appContext), h = if (name == "dark") 2300 else 940)
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setAppearance(colors); view.setSnapshot(settingsSnapshot().toString())
            settle(view); shoot(view, "settings-$name")
        }
        val view = mount(SettingsView(context, appContext))
        view.setTopInset(32.0); view.setBottomInset(110.0); view.setAppearance(night); view.setSnapshot(settingsSnapshot().toString()); settle(view)
        for ((name, row) in SETTINGS_SHEETS) { press(view, row); shootSheet(view, "settings-sheet-$name") }
        val inner = mount(SettingsView(context, appContext), 744, 940)
        inner.setTopInset(32.0); inner.setBottomInset(110.0); inner.setAppearance(amber); inner.setSnapshot(settingsSnapshot().toString()); settle(inner); shoot(inner, "settings-inner")
    }

    @Test fun library_() {
        for ((name, colors) in listOf("dark" to night, "light" to day)) {
            val view = mount(LibraryView(context, appContext))
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setLabels(libraryLabels); view.setAppearance(colors); view.setCatalog(library().toString()); view.setCurrentTrack("s0")
            settle(view); shoot(view, "library-$name")
            if (name == "dark") {
                press(view, "Opciones"); shootSheet(view, "library-sheet-track")
                view.requestTab("artists"); settle(view); shoot(view, "library-artists")
                view.requestTab("albums"); settle(view); shoot(view, "library-albums")
            }
        }
        val fold = mount(LibraryView(context, appContext), 744, 940)
        fold.setTopInset(32.0); fold.setBottomInset(24.0); fold.setLabels(libraryLabels); fold.setAppearance(amber); fold.setCatalog(library().toString()); fold.setCurrentTrack("s0")
        settle(fold); shoot(fold, "library-fold-songs"); fold.requestTab("artists"); settle(fold); shoot(fold, "library-fold-artists"); fold.requestTab("albums"); settle(fold); shoot(fold, "library-fold-albums")
        val few = mount(LibraryView(context, appContext)); few.setTopInset(32.0); few.setBottomInset(110.0); few.setLabels(libraryLabels); few.setAppearance(amber)
        few.setCatalog(library().apply { put("songs", JSONArray((0..8).map { getJSONArray("songs").get(it) })) }.toString()); few.setCurrentTrack("s1"); settle(few); shoot(few, "library-few")
        val empty = mount(LibraryView(context, appContext))
        empty.setTopInset(32.0); empty.setLabels(libraryLabels + ("songs.none.title" to "Aún no hay canciones")); empty.setAppearance(night); empty.setCatalog("{}"); settle(empty); shoot(empty, "library-empty")
    }

    @Test fun home() {
        val labels = libraryLabels + mapOf("appName" to "StaySound", "morning" to "Buenos días", "afternoon" to "Buenas tardes", "night" to "Buenas noches", "play" to "Reproducir", "picks" to "Para ti",
            "recentlyPlayed" to "Escuchado recientemente", "recentDownloads" to "Descargas recientes", "recentlyAdded" to "Agregado recientemente", "albumsSection" to "Álbumes", "seeAll" to "Ver todo",
            "emptyTitle" to "Aún no hay música", "emptyDescription" to "Escanea tu dispositivo para empezar", "settings" to "Ajustes")
        val catalog = obj("songs" to array(0..13) { i -> obj("id" to "s$i", "title" to titles[i], "artist" to people[i % 5], "codec" to "flac", "sampleRate" to 96000, "bitDepth" to 24, "dateAdded" to i) },
            "albums" to array(0..5) { i -> obj("id" to "a$i", "title" to titles[i], "artist" to people[i % 5], "trackIds" to JSONArray().put("s$i")) })
        for ((name, colors) in listOf("dark" to night, "light" to day, "empty" to night)) {
            val view = mount(HomeView(context, appContext), h = if (name == "empty") 900 else 1400)
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setLabels(labels); view.setUserName("Jake"); view.setAppearance(colors); view.setCurrentTrackId("s7"); view.setPlaying(true)
            view.setCatalog(if (name == "empty") "{}" else catalog.toString())
            view.setRecentlyPlayed(if (name == "empty") "[]" else array(6..9) { i -> obj("id" to "s$i", "title" to titles[i], "artist" to people[i % 5]) }.toString())
            settle(view); shoot(view, "home-$name")
        }
    }

    @Test fun search() {
        val settings = obj("quality" to "LOSSLESS", "mirror" to "auto", "authRevision" to 0, "mirrors" to JSONArray().put(obj("id" to "a", "title" to "Triton", "description" to "Principal", "enabled" to true, "legacy" to false)).put(obj("id" to "b", "title" to "Europa", "description" to "Respaldo", "enabled" to true, "legacy" to true)))
        for ((name, colors) in listOf("dark" to night, "light" to day)) {
            val view = mount(SearchView(context, appContext))
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setAppearance(colors); view.setSettings(settings.toString())
            view.setTransfers(obj("activeId" to "t0", "playing" to true, "tracks" to JSONArray().put(obj("id" to "t1", "status" to "downloading", "progress" to 42, "step" to 3, "text" to "Descargando · 42%")).put(obj("id" to "t2", "status" to "done", "fresh" to true)).put(obj("id" to "t3", "status" to "error", "text" to "Nadie la tiene ahora"))).toString())
            view.setRecommendations(obj("loading" to false, "tracks" to tracks(4), "sections" to JSONArray().put(obj("key" to "today", "title" to "Para hoy", "tracks" to tracks(5)))
                .put(obj("key" to "mix", "title" to "Mezclas", "entities" to array(0..3) { i -> obj("kind" to "mix", "id" to "m$i", "title" to "Mezcla $i", "subtitle" to people[i]) })), "mixes" to JSONArray()).toString())
            settle(view); shoot(view, "search-$name")
            if (name == "dark") {
                press(view, "Ajustes de descarga"); shootSheet(view, "search-sheet-settings"); view.setCredentials(mapOf("username" to "jake_fm"))
                view.requestAuth(1); shootSheet(view, "search-sheet-auth")
            }
        }
        for (best in listOf("track", "artist")) {
            val view = mount(SearchView(context, appContext))
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setAppearance(night); view.setSettings(settings.toString())
            view.setTransfers(obj("activeId" to "", "playing" to false, "tracks" to JSONArray().put(obj("id" to "t0", "status" to "downloading", "progress" to 60, "step" to 4, "text" to "Descargando · 60%"))).toString())
            val field = generateSequence(listOf<View>(view)) { level -> level.flatMap { v -> (v as? ViewGroup)?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty() }.takeIf { it.isNotEmpty() } }.flatten().filterIsInstance<android.widget.EditText>().first()
            field.setText("natalia"); settle(view)
            val top = if (best == "track") obj("kind" to "track", "id" to "t0", "title" to titles[0], "subtitle" to people[0], "track" to obj("id" to "t0", "title" to titles[0], "artist" to people[0], "durationMs" to 200000))
                else obj("kind" to "artist", "id" to "p0", "title" to people[0], "subtitle" to "")
            view.setResult(obj("requestId" to 1, "query" to "natalia", "status" to "ready", "tracks" to tracks(6), "top" to top,
                "artists" to array(0..3) { i -> obj("id" to "p$i", "title" to people[i]) }, "albums" to array(0..3) { i -> obj("id" to "a$i", "title" to titles[i], "subtitle" to people[i]) }).toString())
            settle(view); shoot(view, "search-results-$best")
        }
        val empty = mount(SearchView(context, appContext))
        empty.setTopInset(32.0); empty.setAppearance(night); empty.setSettings(settings.toString()); empty.setRecommendations(obj("loading" to false).toString()); settle(empty); shoot(empty, "search-empty")
    }

    @Test fun detail() {
        val labels = mapOf("song" to "canción", "songs" to "canciones", "album" to "Álbum", "albums" to "Álbumes", "topSongs" to "Canciones", "play" to "Reproducir", "back" to "Volver",
            "queue" to "Agregar a cola", "cancel" to "Cerrar", "about" to "Biografía", "more" to "Leer más", "less" to "Leer menos", "pass" to "Pasar a alguien cerca", "favorite" to "Favorita", "nowPlaying" to "Reproduciéndose ahora", "shuffle" to "Aleatorio")
        val catalog = obj("songs" to array(0..8) { i -> obj("id" to "s$i", "title" to titles[i], "artist" to people[0], "artistId" to "p0", "album" to "Hasta la Raíz", "duration" to 214_000 + i * 9000, "favorite" to (i == 3)) },
            "albums" to array(0..3) { i -> obj("id" to "a$i", "title" to titles[i], "artist" to people[0], "trackIds" to JSONArray((0..8).map { "s$it" })) },
            "artists" to JSONArray().put(obj("id" to "p0", "name" to people[0], "albumIds" to JSONArray((0..3).map { "a$it" }))))
        for ((name, kind, colors) in listOf(Triple("album-dark", "album", amber), Triple("album-light", "album", day), Triple("artist-dark", "artist", night))) {
            val view = mount(DetailView(context, appContext))
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setLabels(labels); view.setAppearance(colors); view.setCurrentTrackId("s1")
            view.setArtistInfo(mapOf("biography" to "Cantautora mexicana nacida en 1984. Su música cruza el pop, el son jarocho y la canción de autor."))
            view.setSelection(obj("kind" to kind, "id" to if (kind == "album") "a0" else "p0").toString()); view.setCatalog(catalog.toString())
            settle(view); shoot(view, "detail-$name")
        }
        for (kind in listOf("album", "artist")) {
            val view = mount(DetailView(context, appContext), 744, 940)
            view.setTopInset(32.0); view.setBottomInset(24.0); view.setLabels(labels); view.setAppearance(amber + ("paletteBackground" to "#3A2340")); view.setCurrentTrackId("s1")
            view.setSelection(obj("kind" to kind, "id" to if (kind == "album") "a0" else "p0").toString()); view.setCatalog(catalog.toString())
            settle(view); shoot(view, "detail-fold-$kind")
        }
    }

    /** Frames of the two motions that matter most, side by side: a page arriving and a song being pressed. */
    @Test fun motion() {
        fun strip(name: String, frames: List<Bitmap>) {
            val w = frames.sumOf { it.width + 16 }; val out = Bitmap.createBitmap(w, frames.maxOf { it.height }, Bitmap.Config.ARGB_8888); val canvas = Canvas(out); canvas.drawColor(0xFF555577.toInt())
            var x = 0f; frames.forEach { canvas.drawBitmap(it, x, 0f, null); x += it.width + 16 }; save(out, name)
        }
        val catalog = obj("songs" to array(0..8) { i -> obj("id" to "s$i", "title" to titles[i], "artist" to people[0], "artistId" to "p0", "album" to "Hasta la Raíz", "duration" to 214_000) },
            "albums" to array(0..3) { i -> obj("id" to "a$i", "title" to titles[i], "artist" to people[0], "trackIds" to JSONArray((0..8).map { "s$it" })) },
            "artists" to JSONArray().put(obj("id" to "p0", "name" to people[0], "albumIds" to JSONArray((0..3).map { "a$it" }))))
        for (kind in listOf("artist", "album")) {
            val view = mount(DetailView(context, appContext)); view.setTopInset(32.0); view.setBottomInset(110.0); view.setAppearance(night)
            view.setSelection(obj("kind" to kind, "id" to if (kind == "album") "a0" else "p0").toString()); view.setCatalog(catalog.toString())
            repeat(12) { Thread.sleep(25); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); lay(view) }
            val frames = (0..6).map { ShadowLooper.idleMainLooper(if (it == 0) 40 else 110, TimeUnit.MILLISECONDS); lay(view)
                Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { image -> view.draw(Canvas(image)) } .let { image -> Bitmap.createScaledBitmap(image, image.width * 2 / 5, image.height * 2 / 5, true) } }
            strip("motion-enter-$kind", frames)
        }
        // A cover tapped on a shelf flies to the head of the page it opens.
        val stage = mount(android.widget.FrameLayout(context)); stage.setBackgroundColor(0xFF0B0B0C.toInt())
        val shelf = expo.modules.playerchrome.StaySleeveView(context).apply { rest = .8f; bind("a0", "", "", expo.modules.playerchrome.StayCover.seed(titles[0], people[0])) }
        stage.addView(shelf, android.widget.FrameLayout.LayoutParams(150, 124).apply { leftMargin = 210; topMargin = 560 }); settle(stage)
        fun frame(): Bitmap { lay(stage); val root = stage.rootView; return Bitmap.createBitmap(stage.width, stage.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }.let { Bitmap.createScaledBitmap(it, it.width * 2 / 5, it.height * 2 / 5, true) } }
        val before = frame(); expo.modules.playerchrome.StayFlight.take(shelf); expo.modules.playerchrome.StayFlight.hold(stage)
        val page = DetailView(context, appContext).apply { setTopInset(32.0); setBottomInset(110.0); setAppearance(night); setSelection(obj("kind" to "album", "id" to "a0").toString()); setCatalog(catalog.toString()) }
        stage.addView(page, android.widget.FrameLayout.LayoutParams(-1, -1)); val held = frame()
        repeat(10) { Thread.sleep(20); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); lay(stage) }
        strip("motion-flight", listOf(before, held) + (0..6).map { ShadowLooper.idleMainLooper(80, TimeUnit.MILLISECONDS); frame() })
        val poses = listOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(.35f, 0f, 0f), floatArrayOf(.7f, .02f, 0f), floatArrayOf(1f, .1f, 0f), floatArrayOf(1f, .35f, 0f), floatArrayOf(1f, .7f, 0f), floatArrayOf(1f, 1f, 0f), floatArrayOf(.5f, 1f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 1f, 1f))
        strip("motion-press", poses.mapIndexed { i, (pressed, cut, out) ->
            val view = mount(expo.modules.playerchrome.StaySleeveView(context).apply { accent = 0xFFF2B36B.toInt(); bind("x", "", "", "Hasta la RaízNatalia Lafourcade") }, 170, 130); lay(view); ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
            view.pose(pressed, cut, out, i * 47f)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { image -> Canvas(image).apply { drawColor(0xFF0B0B0C.toInt()); view.draw(this) } }
        })
    }

    @Test fun tidal() {
        fun model(kind: String) = obj("version" to 1, "kind" to kind, "screenKey" to kind, "id" to "42", "title" to if (kind == "artist") people[0] else titles[0], "kicker" to if (kind == "artist") "ARTISTA" else "ÁLBUM",
            "subtitle" to if (kind == "artist") "" else people[0], "meta" to "2015 · 12 canciones · 47 min", "quality" to "HI-RES",
            "tracks" to array(0..9) { i -> obj("id" to "$i", "title" to titles[i], "artist" to people[0], "durationMs" to 214_000 + i * 5000, "status" to listOf("idle", "done", "downloading", "error")[if (i < 4) i else 0], "progress" to .4, "active" to (i == 1), "playing" to true) },
            "sections" to JSONArray().put(obj("title" to "Álbumes", "kicker" to "DISCOGRAFÍA", "size" to 150, "items" to array(0..5) { i -> obj("kind" to "album", "id" to "a$i", "title" to titles[i], "subtitle" to "2019", "artwork" to "") })))
        for ((name, kind, colors) in listOf(Triple("album-dark", "album", amber), Triple("album-light", "album", day), Triple("artist-dark", "artist", night))) {
            val view = mount(TidalDetailView(context, appContext), h = if (kind == "artist") 1300 else 900)
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setAppearance(colors); view.setModel(model(kind).toString())
            settle(view); shoot(view, "tidal-$name")
            if (name == "album-dark") { press(view, "Opciones de canción"); shootSheet(view, "tidal-sheet-track") }
        }
        for (kind in listOf("playlist", "genre", "loading")) {
            val view = mount(TidalDetailView(context, appContext)); view.setTopInset(32.0); view.setBottomInset(110.0); view.setAppearance(night)
            view.setModel(model(if (kind == "loading") "album" else kind).apply { if (kind == "loading") { put("loading", true); put("title", ""); put("subtitle", ""); put("meta", ""); put("quality", "") }
                if (kind == "genre") put("grid", array(0..7) { i -> obj("kind" to if (i == 3) "artist" else "album", "id" to "g$i", "title" to titles[i], "subtitle" to people[i % 5]) }) }.toString())
            settle(view); shoot(view, "tidal-$kind")
        }
    }

    /** Every page on the unfolded inner screen. */
    @Test fun wide() {
        val wideTracks = tracks(6)
        val home = mount(HomeView(context, appContext), 744, 940)
        home.setTopInset(32.0); home.setBottomInset(24.0); home.setLabels(libraryLabels + mapOf("night" to "Buenas noches", "morning" to "Buenos días", "afternoon" to "Buenas tardes", "picks" to "Para ti", "recentlyAdded" to "Agregado recientemente", "seeAll" to "Ver todo", "albumsSection" to "Álbumes")); home.setUserName("Jake"); home.setAppearance(night)
        home.setCatalog(obj("songs" to array(0..13) { i -> obj("id" to "s$i", "title" to titles[i], "artist" to people[i % 5], "dateAdded" to i) }).toString()); settle(home); shoot(home, "wide-home")
        val entries = array(0..8) { i -> obj("memberId" to "m$i", "song" to obj("id" to "s$i", "title" to titles[i], "artist" to people[i % 5], "duration" to 214_000, "playable" to true, "remote" to (i > 5), "tidalId" to "$i")) }
        val lists = obj("library" to JSONArray(), "playlists" to array(0..4) { i -> obj("id" to "l$i", "name" to listOf("Para manejar", "Domingo", "Gym", "Sobremesa", "Lluvia")[i], "updatedAt" to 9 - i, "readonly" to false, "count" to 9, "entries" to if (i == 0) entries else JSONArray()) })
        for (screen in listOf("list", "detail")) {
            val view = mount(PlaylistView(context, appContext), 744, 940)
            view.setTopInset(32.0); view.setBottomInset(24.0); view.setLabels(mapOf("title" to "Playlists")); view.setAppearance(night); view.setSelection(obj("screen" to screen, "id" to "l0").toString()); view.setCatalog(lists.toString())
            settle(view); shoot(view, "wide-playlist-$screen")
        }
        val page = mount(TidalDetailView(context, appContext), 744, 940); page.setTopInset(32.0); page.setBottomInset(24.0); page.setAppearance(amber)
        page.setModel(obj("version" to 1, "kind" to "album", "screenKey" to "w", "id" to "4", "title" to titles[0], "subtitle" to people[0], "meta" to "2015 · 12 canciones", "tracks" to wideTracks).toString()); settle(page); shoot(page, "wide-tidal")
    }

    @Test fun playlists() {
        val songs = array(0..8) { i -> obj("memberId" to "m$i", "song" to obj("id" to "s$i", "title" to titles[i], "artist" to people[i % 5], "duration" to 214_000, "playable" to true, "remote" to (i > 5), "tidalId" to "$i")) }
        val catalog = obj("library" to JSONArray(), "playlists" to array(0..4) { i -> obj("id" to "l$i", "name" to listOf("Para manejar", "Domingo", "Gym", "Sobremesa", "Lluvia")[i], "description" to "", "artwork" to "", "updatedAt" to 9 - i, "readonly" to false, "count" to 9 + i * 7, "entries" to if (i == 0) songs else JSONArray()) })
        val labels = mapOf("title" to "Playlists", "create" to "Crear playlist", "emptyTitle" to "Aún no hay playlists", "emptyDescription" to "Crea tu primera playlist")
        for ((name, screen, colors) in listOf(Triple("list-dark", "list", night), Triple("list-light", "list", day), Triple("detail-dark", "detail", amber), Triple("detail-light", "detail", day), Triple("create", "create", night), Triple("empty", "list", night))) {
            val view = mount(PlaylistView(context, appContext))
            view.setTopInset(32.0); view.setBottomInset(110.0); view.setLabels(labels); view.setAppearance(colors)
            view.setSelection(obj("screen" to screen, "id" to "l0").toString()); view.setCatalog(if (name == "empty") "{}" else catalog.toString()); view.setPlayback(obj("id" to "s1", "playing" to true).toString())
            settle(view); shoot(view, "playlist-$name")
            if (name == "detail-dark") for ((sheet, row) in PLAYLIST_SHEETS) { press(view, row); shootSheet(view, "playlist-sheet-$sheet") }
        }
    }

    @Test fun equalizer() {
        val bands = array(listOf(60, 230, 910, 3600, 14000).withIndex()) { (i, hz) -> obj("index" to i, "centerHz" to hz, "minLevel" to -1500, "maxLevel" to 1500, "level" to listOf(500, 250, -150, 200, 450)[i]) }
        for ((name, colors) in listOf("dark" to night, "light" to day, "off" to amber)) {
            val view = mount(EqualizerView(context, appContext))
            view.setTopInset(32.0); view.setBottomInset(24.0); view.setAppearance(colors)
            view.setSnapshot(obj("language" to "es", "mode" to if (name == "off") "off" else "app", "enabled" to true, "attached" to true, "available" to true, "bands" to bands, "presetId" to "rock", "canOpenSystemPanel" to true,
                "presets" to JSONArray().put(obj("id" to "flat", "label" to "Plano")).put(obj("id" to "rock", "label" to "Rock")).put(obj("id" to "pop", "label" to "Pop")).put(obj("id" to "jazz", "label" to "Jazz"))).toString())
            settle(view); shoot(view, "equalizer-$name")
        }
    }

    @Test fun onboarding() {
        for (step in listOf("welcome", "music", "account", "tryIt", "ready")) for ((name, colors) in if (step == "account") listOf("dark" to night, "light" to day) else listOf("dark" to night)) {
            val view = mount(OnboardingView(context, appContext))
            view.topInset(32.0); view.bottomInset(24.0); view.appearance(colors)
            view.initialize(obj("step" to step, "name" to "Jake", "granted" to true, "connected" to (step != "account"), "username" to "jake_fm").toString())
            settle(view); shoot(view, "onboarding-$step-$name")
        }
    }

    @Test fun shell() {
        val colors = JSONObject(night.filterKeys { it !in setOf("dark", "motion") })
        val view = mount(OverlayHostView(context, appContext)); view.setBackgroundColor(Color.parseColor("#0B0B0C"))
        fun show(vararg pairs: Pair<String, Any>) { view.setSnapshot(obj("colors" to colors, "dark" to true, "bottomInset" to 0, *pairs).toString()); settle(view) }
        show("confirmation" to obj("id" to "c", "title" to "¿Eliminar playlist?", "message" to "Las canciones se quedan en tu biblioteca.", "confirmLabel" to "Eliminar", "cancelLabel" to "Cancelar", "isDestructive" to true)); shootSheet(view, "shell-confirm")
        show("sheet" to obj("id" to "s", "title" to titles[0], "subtitle" to people[0], "actions" to JSONArray().put(obj("label" to "Agregar a cola")).put(obj("label" to "Eliminar", "destructive" to true)))); shootSheet(view, "shell-sheet")
        show("soulseek" to obj("id" to "k", "busy" to "", "error" to "")); shootSheet(view, "shell-soulseek")
        show("notifications" to JSONArray().put(obj("id" to "n", "message" to "Agregada a la cola", "type" to "success"))); shoot(view, "shell-toast")
    }

    private companion object {
        val SETTINGS_SHEETS = listOf("name" to "Jake", "accent" to "Otro color", "folder" to "Carpeta de música", "quality" to "Calidad", "spectrum" to "Espectro", "soulseek" to "Soulseek")
        val PLAYLIST_SHEETS = listOf("menu" to "Opciones de la playlist", "track" to "Opciones de Hasta")
    }
}
