package com.markedoe.ondo.screenshots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeUp
import com.github.takahirom.roborazzi.captureRoboImage
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.library.Selections
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.core.playback.TrackDefaults
import com.markedoe.ondo.data.SyncDevice
import com.markedoe.ondo.data.Tip
import com.markedoe.ondo.data.TipOffer
import com.markedoe.ondo.data.TipsState
import com.markedoe.ondo.ui.CategoriesUiState
import com.markedoe.ondo.ui.CategoryToggle
import com.markedoe.ondo.ui.SelectionRows
import com.markedoe.ondo.ui.StyleRow
import com.markedoe.ondo.ui.TagRow
import com.markedoe.ondo.ui.WordRow
import com.markedoe.ondo.ui.screens.CategoriesActions
import com.markedoe.ondo.ui.screens.CategoriesScreen
import com.markedoe.ondo.ui.screens.PlaylistSummary
import com.markedoe.ondo.ui.screens.ProfilesActions
import com.markedoe.ondo.ui.screens.ProfilesScreen
import com.markedoe.ondo.ui.screens.SelectionActions
import com.markedoe.ondo.ui.screens.SelectionScreen
import com.markedoe.ondo.ui.screens.SelectionUiState
import com.markedoe.ondo.ui.screens.SettingsActions
import com.markedoe.ondo.ui.screens.SettingsScreen
import com.markedoe.ondo.ui.screens.SettingsUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvCategoriesScreen
import com.markedoe.ondo.ui.tv.TvSettingsScreen
import com.markedoe.ondo.ui.tv.TvSettingsSection
import java.time.Duration
import java.util.Locale
import java.util.TimeZone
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
 * The pictures of the user guide (README.md and README.fr.md show these files): the settings screens in English
 * and in French, with made up categories and devices. Compared like the other reference screenshots, so that the guide
 * never shows a screen the app no longer has.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuideScreenshots(private val locale: String, private val qualifier: String) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages() = listOf(arrayOf("en-US", "en-rUS"), arrayOf("fr-FR", "fr-rFR"))

        private const val PHONE = "w411dp-h891dp-xxhdpi"
        private const val TV = "w960dp-h540dp-land-television-xhdpi"

        /** 8:30 pm, 1 January 2027 (UTC). */
        private const val EVENING = 1_798_835_400_000L
    }

    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val french = locale == "fr-FR"
    private val zone: TimeZone = TimeZone.getDefault()

    @Before
    fun fixedZone() = TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun name(english: String, inFrench: String) = if (french) inFrench else english

    private val settings = SettingsUiState(
        playlists = listOf(
            PlaylistSummary("1", name("My provider", "Mon fournisseur"), "Xtream Codes", active = true, xtream = true),
            PlaylistSummary("2", name("Holiday home", "Maison de vacances"), name("M3U playlist", "Playlist M3U"), active = false),
        ),
        syncOnLocalNetwork = true,
        syncDevices = listOf(
            SyncDevice("a", name("Living room TV", "TV du salon"), EVENING, unreachable = false),
            SyncDevice("b", name("Sam’s phone", "Téléphone de Sam"), EVENING, unreachable = false),
        ),
        trackDefaults = TrackDefaults(audio = if (french) "fr" else "en", subtitles = if (french) "fr" else "en"),
        hasTmdbToken = true,
        tips = TipsState(listOf(TipOffer(Tip.SMALL, "€1.99"), TipOffer(Tip.MEDIUM, "€4.99"), TipOffer(Tip.LARGE, "€9.99"))),
    )

    private fun language(code: String) = "$code · " + Locale.forLanguageTag(code.lowercase()).getDisplayLanguage(if (french) Locale.FRENCH else Locale.ENGLISH).replaceFirstChar(Char::uppercase)

    private val categories = CategoriesUiState(
        tags = listOf(TagRow("EN", language("EN"), 24, hidden = false), TagRow("FR", language("FR"), 31, hidden = false), TagRow("DE", language("DE"), 18, hidden = true)),
        styles = listOf(StyleRow("manga", 4, hidden = true), StyleRow("kids", 6, hidden = false), StyleRow("documentary", 5, hidden = false)),
        words = listOf(WordRow("bollywood", 3)),
        categories = listOf(
            CategoryToggle("1", "EN | Movies", 420, hidden = false, hiddenWith = null),
            CategoryToggle("2", "FR | Films", 510, hidden = false, hiddenWith = null),
            CategoryToggle("3", "DE | Filme", 260, hidden = true, hiddenWith = "DE"),
        ),
    )

    private fun settle() = repeat(20) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        compose.mainClock.advanceTimeBy(20)
        compose.waitForIdle()
    }

    private fun show(device: String, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers("$qualifier-$device")
        compose.activityRule.scenario.recreate()
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme { if (device == TV) TelevisionFrame { content() } else Surface(Modifier.fillMaxSize()) { content() } }
        }
        compose.waitForIdle()
        if (device == TV) compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        settle()
    }

    private fun take(name: String) = compose.onRoot().captureRoboImage("$BASELINES/guide/$locale/$name.png", BaselineOptions)

    @Test
    fun categoriesOnAPhone() {
        show(PHONE) { CategoriesScreen(categories, ContentType.MOVIE, "", CategoriesActions()) }
        take("categories-phone")
    }

    @Test
    fun syncOnAPhone() {
        show(PHONE) { SettingsScreen(settings, SettingsActions()) }
        compose.onNodeWithTag("settingsList").performTouchInput { swipeUp(startY = height * 0.5f, endY = height * 0.2f, durationMillis = 1_000) }
        settle()
        take("sync-phone")
    }

    @Test
    fun languagesOnAPhone() {
        show(PHONE) { SettingsScreen(settings, SettingsActions()) }
        compose.onNodeWithTag("settingsList").performScrollToNode(hasTestTag("subtitleLanguageRow"))
        settle()
        take("languages-phone")
    }

    @Test
    fun selectionOnAPhone() {
        val choices = SelectionRows.choices(ShowcaseCatalogue.load(french).state(), emptyMap())
        val tags = listOfNotNull(choices.genres.firstOrNull()?.first, choices.decades.firstOrNull()?.let(Selections::decade))
        show(PHONE) { SelectionScreen(SelectionUiState(null, name("Weekend", "Week-end"), tags, false, listOf(RowOrder.HOME), choices), SelectionActions()) }
        take("selection-phone")
    }

    @Test
    fun profilesOnAPhone() {
        val me = Profile.main(name("Me", "Moi"))
        val sam = Profile(id = "11111111-1111-1111-1111-111111111111", name = "Sam", colorIndex = 3, symbol = "star.fill", pinHash = Profile.hashPin("2468"))
        val kids = Profile(id = "22222222-2222-2222-2222-222222222222", name = name("Kids", "Enfants"), colorIndex = 4, symbol = "pawprint.fill", isKids = true)
        show(PHONE) { ProfilesScreen(listOf(me, sam, kids), me, launchProfileId = null, whoIsWatching = false, actions = ProfilesActions()) }
        take("profiles-phone")
    }

    @Test
    fun categoriesOnATv() {
        show(TV) { TvCategoriesScreen(categories, ContentType.MOVIE, "", CategoriesActions()) }
        take("categories-tv")
    }

    @Test
    fun catalogueSettingsOnATv() = tvSettings(TvSettingsSection.CATALOGUE, "catalogue-tv")

    @Test
    fun syncOnATv() = tvSettings(TvSettingsSection.SYNC, "sync-tv")

    private fun tvSettings(section: TvSettingsSection, name: String) {
        show(TV) { TvSettingsScreen(settings, SettingsActions()) }
        compose.onNodeWithTag(section.tag).requestFocus()
        settle()
        take(name)
    }
}
