package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.TextNormalizer

/**
 * A title's words whatever its apostrophes: providers write one as ', ’, ʼ or `, drop it ("Dont", "LAmour") or put a space
 * in its place ("Don t", "L Amour"), and all are one title. English contractions and possessives become one word ("dont",
 * "keepers"); French elisions two ("l amour", "d or"). A form without its apostrophe is only read as one where it is no
 * other word: "Well" is not "We'll", nor "Lion" "L'Ion". Part of the titles' rules ([TitleKeys.RULES]), the same as the
 * Swift `Apostrophes`.
 */
object Apostrophes {
    private const val MARKS = "'’‘‛ʼʻʹ`´′＇ꞌ"

    fun isMark(c: Char): Boolean = if (c.code < 0x80) c == '\'' || c == '`' else c in MARKS

    /** What stands before "n't" and "'t". */
    private val NEGATED = setOf(
        "don", "isn", "aren", "wasn", "weren", "can", "won", "couldn", "wouldn", "shouldn", "didn", "doesn", "hasn", "haven",
        "hadn", "ain", "mustn", "needn", "mightn", "shan", "daren",
    )

    /** Contractions that are no other word without their apostrophe ("hell", "shell", "well", "were", "ill" are). */
    private val CONTRACTIONS = setOf(
        "youre", "theyre", "youve", "theyve", "weve", "ive", "im", "youll", "theyll", "itll", "thatll", "youd", "theyd", "itd",
    )
    private val ENDINGS = setOf("re", "ve", "m", "ll", "d")

    /** French elisions written without their apostrophe, where that makes no other word, as their two words. */
    private val ELIDED = mapOf(
        "cest" to "c est", "cetait" to "c etait", "aujourdhui" to "aujourd hui", "quelquun" to "quelqu un",
        "jusquau" to "jusqu au", "jusquaux" to "jusqu aux", "jusqua" to "jusqu a", "lhomme" to "l homme",
        "lhistoire" to "l histoire", "lheure" to "l heure", "lhiver" to "l hiver", "lamour" to "l amour", "lenfant" to "l enfant",
        "lenfer" to "l enfer", "lecole" to "l ecole", "letranger" to "l etranger", "lete" to "l ete", "lombre" to "l ombre",
        "loiseau" to "l oiseau", "lespoir" to "l espoir", "lempire" to "l empire", "linconnu" to "l inconnu",
        "laffaire" to "l affaire", "laventure" to "l aventure", "lattaque" to "l attaque", "lodyssee" to "l odyssee",
        "lautre" to "l autre", "lile" to "l ile", "dartagnan" to "d artagnan",
    )
    private val ELIDED_LENGTHS = ELIDED.keys.minOf { it.length }..ELIDED.keys.maxOf { it.length }

    /** The key of a title shown as [shown]: [TextNormalizer.normalize], its apostrophes in any form as one. */
    fun key(shown: String): String = joined(TextNormalizer.normalize(spaced(shown)))

    /**
     * [shown] with a space for each apostrophe, none for a possessive's ("Keeper's" is "Keepers"), and one where a capital
     * shows a French elision or an Irish name without its own ("LAmour", "OBrien"). The same text when there is none.
     */
    private fun spaced(shown: String): String {
        var result: StringBuilder? = null
        for (i in shown.indices) {
            val c = shown[i]
            if (isMark(c)) {
                val out = result ?: StringBuilder(shown.length + 4).append(shown, 0, i).also { result = it }
                if (!isPossessive(shown, i)) out.append(' ')
                continue
            }
            if (isElidedCapital(shown, i)) (result ?: StringBuilder(shown.length + 4).append(shown, 0, i).also { result = it }).append(' ')
            result?.append(c)
        }
        return result?.toString() ?: shown
    }

    /** "'s" at the end of a word of two letters or more. */
    private fun isPossessive(text: String, mark: Int): Boolean =
        mark >= 2 && text[mark - 1].isLetterOrDigit() && text[mark - 2].isLetterOrDigit() && mark + 1 < text.length &&
            (text[mark + 1] == 's' || text[mark + 1] == 'S') && (mark + 2 == text.length || !text[mark + 2].isLetterOrDigit())

    /** The capital of a word whose elision lost its apostrophe: "LAmour", "dAurélie", "LHomme", "OBrien". */
    private fun isElidedCapital(text: String, i: Int): Boolean {
        val c = text[i]
        if (c in 'a'..'z' || c == ' ' || i == 0 || text[i - 1] == ' ' || i + 2 >= text.length || !c.isUpperCase()) return false
        if (i >= 2 && text[i - 2].isLetterOrDigit()) return false
        if (!text[i + 1].isLowerCase() || !text[i + 2].isLowerCase()) return false
        val before = text[i - 1]
        return when (c) {
            'H' -> before in "LlDd"
            in VOWELS -> before in "LlDdJjCcMmNnSsTt"
            else -> before == 'O' && c in 'B'..'Z'
        }
    }

    private const val VOWELS = "AEIOUYÀÂÄÉÈÊËÎÏÔÖÙÛÜŒÆ"

    /** A normalised [text] with its contractions as one word and its elisions as two. The same text when it has none. */
    private fun joined(text: String): String {
        var result: StringBuilder? = null
        var start = 0
        // The word before, in [text]: its start (-1 for none), and its end.
        var previous = -1
        var previousEnd = 0
        while (start < text.length) {
            val end = text.indexOf(' ', start).let { if (it < 0) text.length else it }
            val length = end - start
            val glued = previous >= 0 && length <= 2 && isEnding(text, previous, previousEnd, start, end)
            val elided = if (!glued && length in ELIDED_LENGTHS && text[start] in "acdjlq") ELIDED[text.substring(start, end)] else null
            if (result == null && (glued || elided != null)) result = StringBuilder(text.length + 4).append(text, 0, maxOf(0, start - 1))
            result?.let { out ->
                if (!glued && start > 0) out.append(' ')
                if (elided != null) out.append(elided) else out.append(text, start, end)
            }
            previous = if (glued) -1 else start
            previousEnd = end
            start = end + 1
        }
        return result?.toString() ?: text
    }

    /** Whether the word from [start] to [end] is the end of the one before: "don t", "keeper s", "you re". */
    private fun isEnding(text: String, previous: Int, previousEnd: Int, start: Int, end: Int): Boolean {
        if (previousEnd - previous > 6 && !(end - start == 1 && text[start] == 's')) return false
        if (end - start == 1) {
            when (text[start]) {
                // Before another word only ("Plan S" is no "Plans"), and no initials ("Agents of S H I E L D").
                's' -> return previousEnd - previous >= 2 && end < text.length && text[previousEnd - 1] in 'a'..'z' &&
                    (end + 2 < text.length && text[end + 2] != ' ' || text[end + 1] == 'a')
                't' -> return text.substring(previous, previousEnd) in NEGATED
                'm', 'd' -> Unit
                else -> return false
            }
        }
        val word = text.substring(start, end)
        return word in ENDINGS && text.substring(previous, previousEnd) + word in CONTRACTIONS
    }
}
