package com.markedoe.ondo.player

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.playback.AlternateSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The source of a film or an episode stays in the viewer's hands (docs/PLAYBACK-RECOVERY.md): never changed without
 * their yes, the change said with both names, the way back to the previous one at the place the film is now, and every
 * change listed.
 */
class SourceSwitchingTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val started = PlaySource("fhd", "Full HD · French", listOf("http://example.com/fhd.mkv"))
    private val hd = PlaySource("hd", "HD · French", listOf("http://example.com/hd.mkv"), AlternateSource.Kind.QUALITY)
    private val english = PlaySource("en", "HD · English", listOf("http://example.com/en.mkv"), AlternateSource.Kind.LANGUAGE)

    private class Player : SourceSwitching.Host {
        var position = 0L
        val played = mutableListOf<Pair<PlaySource, Long>>()
        val notes = mutableListOf<String>()
        var kept = 0
        var again = 0

        override fun keptTrying() {
            kept++
        }

        override fun tryAgain() {
            again++
        }

        override fun positionMs() = position

        override fun play(source: PlaySource, positionMs: Long) {
            played += source to positionMs
        }

        override fun note(text: String) {
            notes += text
        }
    }

    private val player = Player()
    private val switching = SourceSwitching({ 1_700_000_000_000 }, player)

    @Test
    fun nothingChangesWithoutTheViewersYes() {
        switching.known(started, listOf(hd, english))
        switching.offer()
        assertEquals("the question, about the closest source first", hd, switching.prompt)
        assertFalse(switching.promptedSlow)
        assertTrue("asked, not done", player.played.isEmpty())
        assertEquals(started, switching.current)
        assertFalse(switching.switched)
        // No: the source playing stays, and this one is not asked about again; the next one is.
        switching.keepTrying()
        assertNull(switching.prompt)
        assertTrue(player.played.isEmpty())
        switching.offer()
        assertEquals(english, switching.prompt)
        switching.keepTrying()
        switching.offer()
        assertNull("every source refused: no more questions", switching.prompt)
        assertTrue(player.played.isEmpty())
        assertTrue(switching.history.isEmpty())
    }

    @Test
    fun aYesSwitchesWhereTheFilmIsAndSaysBothVersions() {
        switching.known(started, listOf(hd, english))
        switching.offer()
        player.position = 1_800_000
        switching.accept()
        assertEquals(listOf(hd to 1_800_000L), player.played)
        assertEquals(hd, switching.current)
        assertTrue(switching.switched)
        assertNull(switching.prompt)
        val notice = requireNotNull(switching.notice)
        assertEquals("Full HD · French", notice.from)
        assertEquals("HD · French", notice.to)
        assertEquals(SourceSwitch.Reason.NOT_RESPONDING, notice.reason)
        assertEquals(started, switching.previous)
        assertEquals(listOf(notice), switching.history.toList())
        assertTrue("in the problem report too", player.notes.single().contains("Full HD · French -> HD · French"))
    }

    @Test
    fun backReturnsToThePreviousVersionWhereTheFilmIsNow() {
        switching.known(started, listOf(hd, english))
        switching.offer()
        player.position = 1_800_000
        switching.accept()
        // Ten minutes later, not where the switch was made.
        player.position = 2_400_000
        switching.dismissNotice()
        switching.back()
        assertEquals(started to 2_400_000L, player.played.last())
        assertEquals(started, switching.current)
        assertFalse(switching.switched)
        assertEquals("and the way back again", hd, switching.previous)
        assertEquals(listOf(SourceSwitch.Reason.NOT_RESPONDING, SourceSwitch.Reason.WENT_BACK), switching.history.map { it.reason })
        assertEquals("HD · French", switching.notice?.from)
        assertEquals("Full HD · French", switching.notice?.to)
    }

    /** The source left for not responding is not offered again by itself; the one started is the way back, not a question. */
    @Test
    fun theSourceLeftIsNotAskedAboutAgain() {
        switching.known(started, listOf(hd, english))
        switching.offer()
        switching.accept()
        switching.dismissNotice()
        switching.offer()
        assertEquals(english, switching.prompt)
        switching.keepTrying()
        switching.offer()
        assertNull(switching.prompt)
    }

    /** Before the fix a slow source with nothing else to offer was never asked about: only the spinner showed. */
    @Test
    fun aSlowSourceIsAskedAboutWithNoOtherOneToOffer() {
        // The title has no other source, or they could not be looked up.
        switching.offer()
        assertFalse("another question needs another source", switching.asks)
        switching.offer(slow = true)
        assertTrue(switching.tooSlow)
        assertTrue(switching.asks)
        assertNull(switching.prompt)
        switching.keepTrying()
        assertFalse(switching.asks)
        assertEquals(1, player.kept)
        switching.offer(slow = true)
        switching.tryAgain()
        assertFalse(switching.asks)
        assertEquals(1, player.again)
        // Every other source refused: the same question.
        switching.known(started, listOf(hd))
        switching.offer(slow = true)
        assertEquals("another source comes first", hd, switching.prompt)
        assertFalse(switching.tooSlow)
        assertTrue("and the question says why: too slow, not silent", switching.promptedSlow)
        switching.keepTrying()
        switching.offer(slow = true)
        assertTrue(switching.tooSlow)
        switching.withdraw()
        assertFalse(switching.asks)
        assertTrue("nothing changed", player.played.isEmpty())
    }

    @Test
    fun noQuestionWhileTheNoticeOfAChangeShows() {
        switching.known(started, listOf(hd, english))
        switching.offer()
        switching.accept()
        switching.offer()
        assertNull("one thing at a time", switching.prompt)
    }

    @Test
    fun aSourceChosenOnTheErrorScreenPlaysAndAnotherTitleStartsFromNothing() {
        switching.known(started, listOf(hd, english))
        player.position = 60_000
        switching.choose(english)
        assertEquals(listOf(english to 60_000L), player.played)
        assertEquals(english, switching.current)
        switching.reset()
        assertNull(switching.current)
        assertNull(switching.previous)
        assertTrue(switching.history.isEmpty())
        assertTrue(switching.alternates.isEmpty())
    }
}
