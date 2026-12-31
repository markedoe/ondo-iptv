package com.markedoe.ondo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.components.Segments
import com.markedoe.ondo.ui.screens.CategoryPill
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvFocusRing
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On a TV, every control the remote reaches shows it with a white outline, chosen or not: a lighter ground is not seen from the sofa. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvFocusEveryControlTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createComposeRule()

    private fun SemanticsNodeInteraction.ringed() = fetchSemanticsNode().config.getOrNull(TvFocusRing) == true

    @Test
    fun thePillsAndTheSegmentsAreRingedChosenOrNot() {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme {
                TelevisionFrame {
                    Column {
                        Row {
                            CategoryPill("Example News", onClick = {}, modifier = Modifier.testTag("pill"))
                            CategoryPill("Example Guide", onClick = {}, modifier = Modifier.testTag("pillWithIcon"), icon = Icons.Rounded.FilterList)
                        }
                        Segments(listOf(1 to "One", 2 to "Two", 3 to "Three"), 2, onChoose = {})
                    }
                }
            }
        }
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        val controls = mapOf(
            "a category" to compose.onNodeWithTag("pill"),
            "a category with an icon" to compose.onNodeWithTag("pillWithIcon"),
            "a segment" to compose.onNodeWithText("One"),
            "the chosen segment" to compose.onNodeWithText("Two"),
        )
        for ((name, control) in controls) {
            control.requestFocus()
            compose.waitForIdle()
            assertEquals("the outline is on $name alone", listOf(name), controls.filterValues { it.ringed() }.keys.toList())
        }
        val chosen = listOf("One", "Two", "Three").filter { compose.onNodeWithText(it).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true }
        assertEquals("the chosen segment stays so", listOf("Two"), chosen)
    }

    /**
     * Material's own controls only turn lighter under the remote. Each one on a page a TV shows has the outline
     * (`focusFrame`), or is not reached by itself (its row is). The pages and lines of a phone alone are listed here.
     */
    @Test
    fun everyMaterialControlOfAPageATvShowsHasTheOutline() {
        // A TV has its own page in place of these.
        val phonePages = setOf(
            "CategoriesScreen.kt", "DetailScreens.kt", "HomeScreen.kt", "HeroCarousel.kt", "RowOrderScreen.kt", "SearchScreen.kt",
            "SelectionScreen.kt", "SelectionsScreen.kt", "SettingsScreen.kt",
        )
        // Lines of a phone alone, on pages both show.
        val phoneLines = mapOf(
            "LiveScreen.kt" to listOf("actions.onSearch", "actions.onGuide", "actions.onCategories", "selected = selected"),
            "MyListScreen.kt" to listOf("actions.onSearch"),
            "VodScreens.kt" to listOf("actions.onCategories", "actions.onSearch", "onClick = onClick"),
            "Shelves.kt" to listOf("onClick = onSeeAll"),
            "Segments.kt" to listOf("selected = value == chosen"),
        )
        val control = Regex("""(?<![A-Za-z.])(IconButton|Button|TextButton|OutlinedButton|FilledTonalButton|FilledIconButton|FilledTonalIconButton|Switch|Checkbox|RadioButton|SegmentedButton|FilterChip|AssistChip)\(""")
        val plain = File("src/main/kotlin/com/markedoe/ondo/ui").walkTopDown()
            .filter { it.extension == "kt" && it.parentFile.name in setOf("screens", "components") && it.name !in phonePages }
            .flatMap { file ->
                val text = file.readText()
                control.findAll(text).map { it.value + arguments(text, it.range.last) }
                    .filter { "focusFrame(" !in it && "onCheckedChange = null" !in it && "onClick = null" !in it }
                    .filter { call -> phoneLines[file.name].orEmpty().none { it in call } }
                    .map { "${file.name}: $it" }
            }.toList()
        assertEquals("controls the remote reaches without an outline", emptyList<String>(), plain)
    }

    /** The arguments of the call whose bracket opens at [open] in [text]. */
    private fun arguments(text: String, open: Int): String {
        var depth = 0
        for (index in open until text.length) {
            if (text[index] == '(') depth++
            if (text[index] == ')' && --depth == 0) return text.substring(open + 1, index)
        }
        return text.substring(open + 1)
    }
}
