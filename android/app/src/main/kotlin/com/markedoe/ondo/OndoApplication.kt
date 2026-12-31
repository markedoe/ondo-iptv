package com.markedoe.ondo

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.markedoe.ondo.core.library.PlaceholderNames
import com.markedoe.ondo.core.library.VersionWords
import com.markedoe.ondo.core.model.StreamSpecs
import com.markedoe.ondo.core.net.OkHttpClientAdapter
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.AwardsDownload
import com.markedoe.ondo.data.CrashLog
import com.markedoe.ondo.data.TitleFiles
import com.markedoe.ondo.data.LaunchMarks
import com.markedoe.ondo.data.LocalSync
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.PlayTipBilling
import com.markedoe.ondo.data.PlayReviewRequester
import com.markedoe.ondo.data.PlayingNow
import com.markedoe.ondo.data.RatePrompter
import com.markedoe.ondo.data.ReviewRequester
import com.markedoe.ondo.data.SqliteMetadataStore
import com.markedoe.ondo.data.TipJar
import com.markedoe.ondo.data.WorkManagerReminderScheduler
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.map
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/** Owns the app-wide objects: one HTTP client, the repository, sync on the local network, the image loader. */
class OndoApplication : Application(), SingletonImageLoader.Factory {
    override fun onCreate() {
        super.onCreate()
        // The next start shows what stopped the app in Settings → About.
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).let { "${it.versionName} (${PackageInfoCompat.getLongVersionCode(it)})" }
        }.getOrDefault("")
        // What the device gives the app: a memory error reads against these figures.
        val activities = getSystemService(ActivityManager::class.java)
        val memory = "memory class ${activities?.memoryClass} MB, large ${activities?.largeMemoryClass} MB, " +
            "max heap ${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MB, low RAM ${activities?.isLowRamDevice}"
        val about = "Ondo $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n$memory"
        val crashFile = filesDir.resolve("ondo").resolve(CrashLog.FILE_NAME)
        // What played when the last run ended without the player stopping as it should (read once, then deleted).
        val playing = PlayingNow.take(playingNowFile)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) recordLastExit(crashFile, about, playing)
        // A restart of the whole device leaves no reason with Android: the record the player kept is the only trace.
        playing?.let {
            val now = System.currentTimeMillis()
            PlayingNow.recordRestart(crashFile, about, it, bootAt = now - SystemClock.elapsedRealtime(), bootCount = bootCount())
        }
        CrashLog.install(crashFile, about)
        // A catalogue's titles are read once, not at each start: what was found is kept next to the saved catalogue.
        com.markedoe.ondo.ui.CatalogueTitles.files = titleFiles
        // The launch's moments in the system log, counted from the process's start (durations only).
        LaunchMarks.sink = { android.util.Log.i(LaunchMarks.TAG, it) }
        // A build with Live diagnostics keeps its launch, its latest refreshes and the last minutes of playback for the session to come (docs/DIAGNOSTICS.md).
        if (BuildConfig.DIAGNOSTICS_RELAY.isNotEmpty()) {
            com.markedoe.ondo.diagnostics.Diag.keepEarly(SystemClock::elapsedRealtime)
            com.markedoe.ondo.diagnostics.Diag.secrets = { com.markedoe.ondo.diagnostics.secretsOf(repository.state.value) }
            val hosts = com.markedoe.ondo.diagnostics.CatalogueHosts()
            com.markedoe.ondo.diagnostics.Diag.hosts = { hosts.of(repository.state.value.content) }
            LaunchMarks.kept = com.markedoe.ondo.diagnostics.Diag::launchMark
        }
        LaunchMarks.begin(agoMs = SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis())
        // Ondo in the background: a title finished before is no longer a moment for the rating prompt (docs/RATING.md).
        // Nothing is made for it here: only a prompter that exists is told.
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event -> processEvent(event) })
    }

    private val titleFiles by lazy { TitleFiles(filesDir.resolve("ondo")) }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.markedoe.ondo.diagnostics.DeviceFacts.trimMemory(level)
    }

    /** Ondo's process came on screen or left it (every activity stopped: Home, another app, the TV asleep). */
    @VisibleForTesting
    internal fun processEvent(event: Lifecycle.Event) {
        if (event != Lifecycle.Event.ON_STOP) return
        if (ratePromptHolder.isInitialized()) ratePrompt.appBackgrounded()
        // Live diagnostics never sends while its indicator cannot be seen (docs/DIAGNOSTICS.md).
        if (liveDiagnosticsHolder.isInitialized()) liveDiagnostics.appLeft()
    }

    /**
     * Why Android ended the last run, when it was on screen and no Kotlin error was recorded: an app stopped for lack of
     * memory or for not responding leaves no stack trace of its own. With what played then, when the player was
     * still playing ([playing] written before the exit).
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun recordLastExit(file: java.io.File, about: String, playing: PlayingNow.Record?) {
        val exit = runCatching {
            getSystemService(ActivityManager::class.java)?.getHistoricalProcessExitReasons(packageName, 0, 1)?.firstOrNull()
        }.getOrNull() ?: return
        // In the background, Android ends apps to make room: not a crash.
        if (exit.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) return
        val reason = when (exit.reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY -> "out of memory (the device's)"
            ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in native code"
            ApplicationExitInfo.REASON_SIGNALED -> "signal ${exit.status}"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource use"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
            else -> return
        }
        val trace = if (exit.reason == ApplicationExitInfo.REASON_ANR) {
            runCatching { exit.traceInputStream?.bufferedReader()?.use { CrashLog.mainThread(it.readText()) } }.getOrNull()
        } else {
            null
        }
        val details = playing?.takeIf { it.at <= exit.timestamp }?.details
        CrashLog.recordExit(file, about, CrashLog.SystemExit(exit.timestamp, reason, exit.description, exit.pss, exit.rss, trace, details))
    }

    /** Playlists, guides and artwork share connections and the cache. */
    val okHttp: OkHttpClient by lazy { OkHttpClientAdapter.defaultClient() }

    /** Artwork's client ([artworkHttp]): its own queue, its own timeouts. */
    private val imageHttp: OkHttpClient by lazy { artworkHttp(okHttp) }

    /** The optional tips of Settings, through Google Play (they unlock nothing). */
    val tips: TipJar by lazy { TipJar(PlayTipBilling(this), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)) }

    /** The viewer's keys for the subtitle services searched from the player (synced with their other devices, as the TMDb token). */
    val subtitleServices: com.markedoe.ondo.data.SubtitleServices by lazy {
        com.markedoe.ondo.data.SubtitleServices(
            prefs = getSharedPreferences(com.markedoe.ondo.data.SubtitleServices.FILE, MODE_PRIVATE),
            http = OkHttpClientAdapter(okHttp),
            userAgent = "Ondo v${BuildConfig.VERSION_NAME}",
            folder = filesDir.resolve("subtitles"),
        )
    }

    /**
     * The rating prompt (docs/RATING.md): the titles watched to the end, counted on this device only; its preferences
     * file is opened the first time one is, never at launch.
     */
    private val ratePromptHolder = lazy {
        RatePrompter(
            preferences = { getSharedPreferences(RatePrompter.FILE, MODE_PRIVATE) },
            version = BuildConfig.VERSION_NAME,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        )
    }
    val ratePrompt: RatePrompter by ratePromptHolder

    /**
     * Live diagnostics (Settings → Diagnostics, docs/DIAGNOSTICS.md): off at each launch; made the first time Home or
     * Settings asks whether it runs, which reads nothing from the disk.
     */
    val liveDiagnostics: com.markedoe.ondo.diagnostics.LiveDiagnostics get() = liveDiagnosticsHolder.value

    /** Tests: Live diagnostics with a fake relay, before anything asks for it. */
    @VisibleForTesting
    internal var liveDiagnosticsForTests: com.markedoe.ondo.diagnostics.LiveDiagnostics? = null

    private val liveDiagnosticsHolder = lazy {
        liveDiagnosticsForTests ?: makeLiveDiagnostics()
    }

    private fun makeLiveDiagnostics(): com.markedoe.ondo.diagnostics.LiveDiagnostics {
        // The HTTP client only once the relay is asked: Home asking whether a session runs costs nothing.
        val relay by lazy { com.markedoe.ondo.diagnostics.RelayClient(okHttp, BuildConfig.VERSION_NAME) }
        return com.markedoe.ondo.diagnostics.LiveDiagnostics(
            address = BuildConfig.DIAGNOSTICS_RELAY,
            claim = { address, code -> relay.claim(address, code) },
            send = { address, token, session, batch -> relay.send(address, token, session, batch) },
            about = { com.markedoe.ondo.diagnostics.DeviceFacts.about(this) },
            memory = com.markedoe.ondo.diagnostics.DeviceFacts::memory,
            watchDevice = ::watchDevice,
            clock = SystemClock::elapsedRealtime,
            openSession = { address -> relay.report(address) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        )
    }

    /** What Live diagnostics watches while a session runs: the network, the heat, the main thread, the catalogue; what it returns stops it. */
    private fun watchDevice(sink: com.markedoe.ondo.diagnostics.DiagnosticsSink): () -> Unit {
        val stops = listOf(
            com.markedoe.ondo.diagnostics.DeviceFacts.watchNetwork(this, sink),
            com.markedoe.ondo.diagnostics.DeviceFacts.watchHeat(this, sink),
            com.markedoe.ondo.diagnostics.MainThreadWatch(sink).start(),
            com.markedoe.ondo.diagnostics.ContentReport.watch(sink, { repository.state }, { repository.keptPosterFacts() }),
        )
        return { stops.forEach { stop -> stop() } }
    }

    /** Google Play's own rating card (In-App Review), made at its first ask. */
    val reviews: ReviewRequester by lazy { PlayReviewRequester(this) }

    val repository: OndoRepository by lazy {
        OndoRepository(
            store = AppStore(filesDir.resolve("ondo"), titles = titleFiles),
            http = OkHttpClientAdapter(okHttp),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            awardsSource = { assets.open("awards.json").bufferedReader().use { it.readText() } },
            reminderScheduler = WorkManagerReminderScheduler(this),
            awardsDownload = AwardsDownload(AwardsDownload.URL, cacheDir.resolve("awards.json")),
            downloadFolder = cacheDir.resolve("downloads"),
            // A quarter of what the device gives the app: the catalogue, the screens and the images need the rest.
            guideBudgetBytes = Runtime.getRuntime().maxMemory() / 4,
            placeholderNames = resources.placeholderNames(),
            mainProfileName = getString(R.string.profile_main_name),
            metadata = SqliteMetadataStore(this),
            keyStore = subtitleServices,
        ).also { repository -> repository.onTitleFinished = { key, kids -> ratePrompt.titleFinished(key, kids) } }
    }

    /** Sync on the local network, while Ondo is in front (the player included) and the setting is on. */
    val localSync: LocalSync by lazy {
        LocalSync(this, repository, ProcessLifecycleOwner.get().lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) })
    }

    /**
     * Posters, thumbnails and logos stay on disk whatever the image server's cache headers say (Coil's default
     * strategy): one seen once comes back from the disk at the next launch, without a download. In memory, a fifth
     * of the app's share, a tenth on a low-memory device (an entry-level TV stick: Google's limits, TV-ME).
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader = context.artworkLoader(imageHttp)

    /** Fetches the picture at [url] unless it is already on the device, for a page that will show it later; not kept in memory. */
    fun keepPicture(url: String) {
        SingletonImageLoader.get(this).enqueue(ImageRequest.Builder(this).data(url).size(1).memoryCachePolicy(CachePolicy.DISABLED).build())
    }

}

/** The player's record of what plays ([PlayingNow]): left out of backups, it belongs to this device's last run. */
internal val Context.playingNowFile: java.io.File get() = noBackupFilesDir.resolve(PlayingNow.FILE_NAME)

/** How many times the device has started, if the system counts them (`Settings.Global.BOOT_COUNT`). */
internal fun Context.bootCount(): Int? =
    runCatching { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrNull()?.takeIf { it >= 0 }

/**
 * Artwork's client, made from the app's [shared] one (its connections, its User-Agent): its own queue (the shared one
 * allows 5 requests per host), so posters and thumbnails never wait behind the provider's catalogue, details and guide
 * requests to the same server; and shorter timeouts, a whole picture included ([ARTWORK_CALL_TIMEOUT_S]): the shared
 * client's 10 minutes for a guide would let a stalled picture hold one of the host's places that long, the cards after
 * it waiting. Long enough for a slow server's large picture to arrive: one cut short is asked again from its start
 * ([com.markedoe.ondo.core.library.ArtworkAttempts]).
 */
internal fun artworkHttp(shared: OkHttpClient): OkHttpClient = shared.newBuilder()
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = ARTWORK_REQUESTS_PER_HOST })
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .callTimeout(ARTWORK_CALL_TIMEOUT_S, TimeUnit.SECONDS)
    .build()

/** Pictures asked of one server at once. */
internal const val ARTWORK_REQUESTS_PER_HOST = 10

/** Longest a picture may take, from its request to its last byte. */
internal const val ARTWORK_CALL_TIMEOUT_S = 120L

/** The app's image loader (posters, thumbnails, logos, cast photos), on [http]: see [OndoApplication.newImageLoader]. */
internal fun Context.artworkLoader(http: OkHttpClient): ImageLoader = ImageLoader.Builder(this)
    .components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }
    .memoryCache {
        val lowMemory = getSystemService(ActivityManager::class.java)?.isLowRamDevice == true
        MemoryCache.Builder().maxSizePercent(this, if (lowMemory) 0.1 else 0.2).build()
    }
    .diskCache { artworkCache() }
    .crossfade(true)
    // Counted while Live diagnostics runs; an ordinary build has no listener.
    .apply { if (com.markedoe.ondo.diagnostics.Diag.keeps) eventListenerFactory(com.markedoe.ondo.diagnostics.Diag.images.listeners) }
    .build()

/**
 * The images seen, kept until the app is uninstalled: in the app's own storage, not its cache folder, which Android (a
 * TV with little storage above all) empties to free space. Left out of backups. Up to a tenth of the free space,
 * between 256 MB and 2 GB; past that, the images seen longest ago go first. Images kept by an earlier version (in the
 * cache folder) are moved there once.
 */
internal fun Context.artworkCache(): DiskCache {
    val folder = noBackupFilesDir.resolve("artwork")
    val earlier = cacheDir.resolve("artwork")
    if (!folder.exists() && earlier.isDirectory) earlier.renameTo(folder)
    return DiskCache.Builder()
        .directory(folder)
        .maxSizePercent(0.1)
        .minimumMaxSizeBytes(256L * 1024 * 1024)
        .maximumMaxSizeBytes(2L * 1024 * 1024 * 1024)
        .build()
}

/** What a film version's chip says, in the app's language (FilmVersions.labels). */
fun Resources.versionWords(): VersionWords = VersionWords(
    standard = getString(R.string.version_standard),
    numbered = getString(R.string.version_number),
    fullHd = getString(R.string.version_full_hd),
    hd = getString(R.string.version_hd),
    sd = getString(R.string.version_sd),
    multilingual = getString(R.string.version_multilingual),
    french = getString(R.string.version_french),
    frenchFrance = getString(R.string.version_french_france),
    frenchQuebec = getString(R.string.version_french_quebec),
    frenchInternational = getString(R.string.version_french_international),
    original = getString(R.string.version_original),
    english = getString(R.string.version_english),
    spanish = getString(R.string.version_spanish),
    german = getString(R.string.version_german),
    italian = getString(R.string.version_italian),
    portuguese = getString(R.string.version_portuguese),
    arabic = getString(R.string.version_arabic),
    frenchSubtitles = getString(R.string.version_french_subtitles),
    subtitled = getString(R.string.version_subtitled),
    cinemaCopy = getString(R.string.version_cinema_copy),
)

/** What a screen reader says of a version's sound, in the app's language (StreamSpecs.description). */
fun Resources.specWords(): StreamSpecs.Words = StreamSpecs.Words(
    surround = getString(R.string.spec_surround),
    stereo = getString(R.string.spec_stereo),
    mono = getString(R.string.spec_mono),
    atmos = getString(R.string.spec_atmos),
)

/** The app's words for the names the core gives in English where the provider gives none ("Uncategorized", "Channel 12"…). */
fun Resources.placeholderNames(): PlaceholderNames = PlaceholderNames(
    uncategorized = getString(R.string.placeholder_uncategorized),
    other = getString(R.string.placeholder_other),
    otherNumbered = getString(R.string.placeholder_other_number),
    channel = getString(R.string.placeholder_channel),
    movie = getString(R.string.placeholder_movie),
    series = getString(R.string.placeholder_series),
    episode = getString(R.string.placeholder_episode),
    locale = configuration.locales[0],
)
