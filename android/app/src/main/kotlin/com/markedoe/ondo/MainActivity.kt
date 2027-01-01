package com.markedoe.ondo

import android.annotation.SuppressLint
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.data.LaunchMarks
import com.markedoe.ondo.diagnostics.UiRecorder
import com.markedoe.ondo.ui.components.LiveDiagnosticsIndicator
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.ui.Labels
import com.markedoe.ondo.ui.OndoApp
import com.markedoe.ondo.ui.OndoViewModel
import com.markedoe.ondo.ui.UiMappers
import com.markedoe.ondo.player.PictureSupportProbe
import com.markedoe.ondo.ui.components.LocalCarouselAutoAdvance
import com.markedoe.ondo.ui.theme.OndoTheme

class MainActivity : ComponentActivity() {
    /**
     * When Ondo was last opened from the TV's home screen while running ([TvLauncherActivity]; the device's uptime, 0:
     * not since this screen was made): each time, Home again, at its top.
     */
    private var launch by mutableLongStateOf(0L)

    /** Times the frames and the remote's keys while Live diagnostics runs; null otherwise. */
    private var uiRecorder: UiRecorder? = null

    /** As [com.markedoe.ondo.player.PlayerActivity]'s: public Android API, marked internal by AndroidX's own override. */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val recorder = uiRecorder ?: return super.dispatchKeyEvent(event)
        return recorder.key(event) { super.dispatchKeyEvent(event) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (opensHome(intent)) launch = SystemClock.uptimeMillis()
    }

    override fun onStart() {
        super.onStart()
        // Back in front: a playlist older than the viewer's choice is downloaded again.
        (application as OndoApplication).repository.refreshIfStale()
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displays, Handler(Looper.getMainLooper()))
        // Another screen may have been plugged in meanwhile; the first time, `onCreate` just read it.
        if (left) readScreen()
    }

    /** Whether the activity was in the background since it was made. */
    private var left = false

    /** What the screen shows, for the version a title plays first ([UiMappers.pictureSupport]). */
    private fun readScreen() {
        UiMappers.pictureSupport = PictureSupportProbe.of(this) { UiMappers.pictureSupport = it.pictureSupport() }.pictureSupport()
    }

    /**
     * Another screen plugged in, or its mode changed, while the app shows: read again. Only this activity's display, and
     * only when its sizes or its HDR types changed: a screen with an adaptive refresh rate says it changed all the time.
     */
    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = changed(displayId)
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) = changed(displayId)

        private fun changed(displayId: Int) {
            if (PictureSupportProbe.hasChanged(this@MainActivity, displayId)) readScreen()
        }
    }

    override fun onStop() {
        super.onStop()
        left = true
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displays)
        uiRecorder?.left()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val repository = (application as OndoApplication).repository
        // Another app language (Settings, App language) recreates the activity, not the repository.
        repository.setPlaceholderNames(resources.placeholderNames())
        // The saved playlists, settings and catalogue are read from here on, off the main thread, while the first screen
        // is put together (the view model, made with it, asks again: once only).
        repository.bootstrap()
        // The version of a film shown first suits this screen (4K by its largest mode, HDR, Dolby Vision the screen shows);
        // the decoders are read in the background.
        readScreen()
        (application as OndoApplication).localSync.start()
        // The splash screen stays until the saved playlists are read (no welcome screen flash), and the saved
        // catalogue too for a moment (Home appears with its content, see keepsSplash).
        val start = SystemClock.uptimeMillis()
        // Home kept from the last start, drawn under the splash screen while the catalogue is read: shown at once.
        var model: OndoViewModel? = null
        splash.setKeepOnScreenCondition {
            keepsSplash(repository.state.value, SystemClock.uptimeMillis() - start, model?.homeShown == true).also { kept -> if (!kept) LaunchMarks.keep("first screen") }
        }
        enableEdgeToEdge()
        setContent {
            val viewModel: OndoViewModel = viewModel {
                OndoViewModel(
                    repository,
                    appLabels(
                        getString(R.string.kind_movie), getString(R.string.kind_series), getString(R.string.hero_new_episode),
                        resources.configuration.locales[0], resources.versionWords(),
                    ),
                    keepPicture = (application as OndoApplication)::keepPicture,
                    elapsed = SystemClock::elapsedRealtime,
                )
            }
            SideEffect { model = viewModel }
            // Another app language (Settings, App language) recreates the activity, not the view model.
            val movie = stringResource(R.string.kind_movie)
            val series = stringResource(R.string.kind_series)
            val newEpisode = stringResource(R.string.hero_new_episode)
            val locale = LocalConfiguration.current.locales[0]
            // Read once per configuration, not at each recomposition (equal by value all the same).
            val res = LocalContext.current.resources
            val configuration = LocalConfiguration.current
            val versionWords = remember(res, configuration) { res.versionWords() }
            LaunchedEffect(movie, series, newEpisode, locale, versionWords) {
                viewModel.setLabels(appLabels(movie, series, newEpisode, locale, versionWords))
            }
            // Always dark: light icons on the transparent system bars.
            DisposableEffect(Unit) {
                val style = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            // No automatic carousel when the user turned animations off (read again when the app comes back).
            var animations by remember { mutableStateOf(animationsOn()) }
            LifecycleResumeEffect(Unit) {
                animations = animationsOn()
                onPauseOrDispose {}
            }
            OndoTheme {
                CompositionLocalProvider(LocalCarouselAutoAdvance provides animations) {
                    Box(Modifier.fillMaxSize()) {
                        // The app's pages laid out as without the box: the whole window, to its edges.
                        Box(Modifier.fillMaxSize(), propagateMinConstraints = true) { OndoApp(viewModel, launch = launch) }
                        // Live diagnostics is on (Settings → Diagnostics): said over Home and every page, never hidden.
                        val diagnostics = remember { (application as? OndoApplication)?.liveDiagnostics }
                        val diagnosing = diagnostics?.session?.collectAsState()?.value
                        DisposableEffect(diagnosing) {
                            val recorder = diagnosing?.let { UiRecorder(window, it) }
                            uiRecorder = recorder
                            onDispose {
                                uiRecorder = null
                                recorder?.stop()
                            }
                        }
                        if (diagnosing != null) {
                            LiveDiagnosticsIndicator(Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp))
                        }
                    }
                }
            }
        }
    }

    private fun animationsOn(): Boolean = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    companion object {
        /** Set by [TvLauncherActivity]: Home, at its top, whatever page was left open. */
        const val EXTRA_OPEN_HOME = "com.markedoe.ondo.OPEN_HOME"

        /** Whether [intent] asks for Home ([EXTRA_OPEN_HOME]): the TV's home screen. */
        fun opensHome(intent: Intent?): Boolean = intent?.getBooleanExtra(EXTRA_OPEN_HOME, false) == true

        /** Longest wait for the saved catalogue behind the splash screen: Home then appears without it (never as empty). */
        const val SPLASH_RESTORE_LIMIT_MS = 2_000L

        /**
         * Whether the splash screen stays, [elapsedMs] after the app started: until the saved playlists are read, then
         * while the saved catalogue is read, [SPLASH_RESTORE_LIMIT_MS] at most, unless Home can be drawn with its carousel
         * meanwhile ([homeShown]: Home kept from the last start).
         */
        fun keepsSplash(state: OndoState, elapsedMs: Long, homeShown: Boolean = false): Boolean =
            !state.isReady || (state.isRestoring && !homeShown && elapsedMs < SPLASH_RESTORE_LIMIT_MS)
    }
}

/** The mappers' words in the app's language, with a day and a month as the viewer's language writes them ("3 Nov", "Nov 3"). */
internal fun appLabels(
    movie: String,
    series: String,
    newEpisode: String,
    locale: java.util.Locale,
    versionWords: com.markedoe.ondo.core.library.VersionWords = com.markedoe.ondo.core.library.VersionWords(),
) = Labels(
    movie, series, locale, versionWords = versionWords, newEpisode = newEpisode,
    dayMonth = android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMM"),
)
