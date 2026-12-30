package com.markedoe.ondo

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A remote, a keyboard or a game controller that connects (a sleeping Bluetooth remote woken by a key) changes the
 * `keyboard` and `navigation` configuration. An activity that does not declare them is destroyed and made again: the
 * player released and built again (a live stream reconnects, a film rebuffers) with its sleep timer, its last channel
 * and the panel open lost; the main screen's focus and the key pressed lost too.
 */
class ConfigChangesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val manifest = File("src/main/AndroidManifest.xml").readText()

    /** The `android:configChanges` of the activity [name] (as written in the manifest), split on `|`. */
    private fun configChanges(name: String): Set<String> {
        val activity = Regex("""<activity\b[^>]*android:name="${Regex.escape(name)}"[^>]*>""").find(manifest)
        checkNotNull(activity) { "no activity $name in the manifest" }
        val value = Regex("""android:configChanges="([^"]*)"""").find(activity.value)?.groupValues?.get(1).orEmpty()
        return value.split('|').map(String::trim).filter(String::isNotEmpty).toSet()
    }

    @Test
    fun aRemoteOrAKeyboardConnectingRecreatesNoActivity() {
        val inputs = setOf("keyboard", "keyboardHidden", "navigation")
        for (activity in listOf(".player.PlayerActivity", ".MainActivity")) {
            val declared = configChanges(activity)
            assertTrue("$activity must handle ${inputs - declared} itself (declared: $declared)", declared.containsAll(inputs))
        }
    }

    @Test
    fun thePlayerIsNotMadeAgainWhenTheWindowChanges() {
        // Rotation, split screen, Picture-in-Picture and the TV's or the system's dark mode: the stream goes on.
        val window = setOf("screenSize", "smallestScreenSize", "screenLayout", "orientation", "uiMode")
        val declared = configChanges(".player.PlayerActivity")
        assertTrue("missing ${window - declared}", declared.containsAll(window))
    }
}
