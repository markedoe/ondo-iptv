package com.markedoe.ondo.screenshots

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.R
import com.markedoe.ondo.appLabels
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.sync.SyncRows
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.ui.OndoNavigationFrame
import com.markedoe.ondo.ui.TopLevel
import com.markedoe.ondo.ui.UiMappers
import com.markedoe.ondo.ui.components.LocalCarouselAutoAdvance
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeScreen
import com.markedoe.ondo.ui.screens.RowOrderActions
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.TvRowOrderScreen
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import java.util.Locale
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * Reference screenshots of what Settings → Row order can hide, from the demo catalogue: Home without its carousel, and
 * with everything hidden (its message and its button), on a phone and on a TV; and the TV's Row order with the
 * carousel's switch focused and off, its word in line with the rows' under it. In English, French and Arabic (right to
 * left).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeHiddenScreenshots(private val locale: String) {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun parameters(): List<Array<Any>> = listOf("en-US", "fr-FR", "ar").map { arrayOf<Any>(it) }

        private const val PHONE = "w360dp-h640dp-xxhdpi"
        private const val TV = "w960dp-h540dp-land-television-xhdpi"
    }

    private val catalogue = ShowcaseCatalogue.load(locale.substringBefore('-'))
    private val defaultLocale: Locale = Locale.getDefault()
    private var scenario: ActivityScenario<ComponentActivity>? = null

    @Before
    fun pictures() = ShowcaseImages.install(ApplicationProvider.getApplicationContext())

    @After
    fun close() {
        scenario?.close()
        ShowcaseImages.reset()
        Locale.setDefault(defaultLocale)
    }

    /** The demo's state with [hidden] in Home's record. */
    private fun hiding(hidden: List<String>): OndoState = catalogue.state().let {
        it.copy(library = it.library.keepingRowOrder(SyncRows(SyncRows.HOME, hidden = hidden, updatedAt = 1)))
    }

    private val withoutCarousel get() = hiding(listOf(RowOrder.HOME_CAROUSEL))
    private val withNothing get() = hiding(UiMappers.rowOrder(catalogue.state()).home.map { it.key } + RowOrder.HOME_CAROUSEL)

    private fun home(state: OndoState) = ApplicationProvider.getApplicationContext<Context>().let { words ->
        val labels = appLabels(words.getString(R.string.kind_movie), words.getString(R.string.kind_series), words.getString(R.string.hero_new_episode), Locale.forLanguageTag(locale))
        UiMappers.home(state, labels, ShowcaseCatalogue.NOW, catalogue.kept(), day = catalogue.carouselDay)
    }

    /** [content] on a device of [qualifiers] in this language, the remote in use on a TV; still once drawn. */
    private fun show(qualifiers: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("${PlayStoreScreenshots.LOCALES.getValue(locale)}-$qualifiers")
        // The mappers' dates and numbers, as on a device set to this language.
        Locale.setDefault(Locale.forLanguageTag(locale))
        var inputModes: InputModeManager? = null
        scenario = ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity ->
            activity.setContent {
                inputModes = LocalInputModeManager.current
                OndoTheme { CompositionLocalProvider(LocalCarouselAutoAdvance provides false, content = content) }
            }
        }
        compose.waitForIdle()
        if (qualifiers == TV) compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        advance()
    }

    private fun advance() {
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }

    private fun capture(device: String, name: String) =
        compose.onRoot().captureRoboImage("$BASELINES/$device/$locale/$name.png", BaselineOptions)

    private fun phoneHome(state: () -> OndoState) = show(PHONE) {
        OndoNavigationFrame(TopLevel.HOME, onSelect = {}) { HomeScreen(remember { home(state()) }, HomeActions()) }
    }

    private fun tvHome(state: () -> OndoState) = show(TV) {
        TelevisionFrame {
            TvNavigationFrame(TopLevel.HOME, showBar = true, onSelect = {}, onSearch = {}, onSettings = {}) {
                CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory()) {
                    FocusEntry { TvHomeScreen(remember { home(state()) }, HomeActions()) }
                }
            }
        }
    }

    @Test
    fun homeWithoutItsCarouselOnAPhone() {
        phoneHome { withoutCarousel }
        capture("phone", "home-carousel-hidden")
    }

    @Test
    fun homeWithoutItsCarouselOnATv() {
        tvHome { withoutCarousel }
        capture("tv", "home-carousel-hidden")
    }

    @Test
    fun homeWithEverythingHiddenOnAPhone() {
        phoneHome { withNothing }
        capture("phone", "home-everything-hidden")
    }

    @Test
    fun homeWithEverythingHiddenOnATv() {
        tvHome { withNothing }
        compose.onNodeWithTag("openRowOrder").assertIsFocused()
        capture("tv", "home-everything-hidden")
    }

    @Test
    fun rowOrderOnATvWithTheCarouselFocusedAndOff() {
        show(TV) { TelevisionFrame { TvRowOrderScreen(UiMappers.rowOrder(withoutCarousel), RowOrderActions()) } }
        compose.onNodeWithTag("rowSwitch-home-${RowOrder.HOME_CAROUSEL}").requestFocus()
        advance()
        capture("tv", "row-order-carousel-off")
    }
}
