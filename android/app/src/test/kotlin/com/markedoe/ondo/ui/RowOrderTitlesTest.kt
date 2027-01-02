package com.markedoe.ondo.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasTextExactly
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.R
import com.markedoe.ondo.screenshots.ShowcaseCatalogue
import com.markedoe.ondo.ui.screens.RowOrderActions
import com.markedoe.ondo.ui.screens.RowOrderScreen
import com.markedoe.ondo.ui.theme.OndoTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** Settings → Row order on a small phone: each tab's name stays on one line beside or above its buttons, in every language. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RowOrderTitlesTest(private val language: String) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages() = listOf("en", "fr", "es", "pt", "zh-rCN", "ar", "hi")
    }

    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun eachTabsNameIsOnOneLine() {
        RuntimeEnvironment.setQualifiers("$language-w360dp-h640dp-xxhdpi")
        compose.activityRule.scenario.recreate()
        val state = ShowcaseCatalogue.load(french = false).state()
        compose.setContent { OndoTheme { RowOrderScreen(UiMappers.rowOrder(state), RowOrderActions()) } }
        for ((tab, name) in listOf("home" to R.string.home, "movies" to R.string.movies, "series" to R.string.series)) {
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasAnyDescendant(hasTestTag("newSelection-$tab")) or hasTestTag("newSelection-$tab"))
            val layouts = mutableListOf<TextLayoutResult>()
            val title = compose.onNode(hasTextExactly(compose.activity.getString(name)), useUnmergedTree = true).fetchSemanticsNode()
            compose.runOnIdle { title.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts) }
            assertEquals("lines of $tab's name", 1, layouts.single().lineCount)
        }
    }
}
