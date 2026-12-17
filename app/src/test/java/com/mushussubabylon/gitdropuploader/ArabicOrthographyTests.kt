package com.mushussubabylon.gitdropuploader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fathatan (ً) belongs on the LAST letter of a word: "تلقائياً", "أيضاً", "معاً" - on the alef that ends the word, never
 * on the letter before it ("تلقائيًا"). Same convention as RimpyDroid. These tests keep every Arabic text (and so every
 * future one) in that form.
 */
class ArabicOrthographyTests {

    private val fathatan = 'ً'

    private val arabic: Map<String, String> by lazy { TestResources.strings("ar") }

    /** A fathatan that is followed by another Arabic letter is not on the last letter of its word. */
    private val misplaced = Regex("ً[ء-ي]")

    @Test
    fun noFathatanIsFollowedByAnotherLetter() {
        val offenders = ArrayList<String>()
        for ((key, text) in arabic) {
            for (hit in misplaced.findAll(text)) {
                val start = (hit.range.first - 12).coerceAtLeast(0)
                val end = (hit.range.last + 4).coerceAtMost(text.length)
                offenders.add("$key: " + text.substring(start, end))
            }
        }
        assertTrue("fathatan not on the last letter in: $offenders", offenders.isEmpty())
    }

    @Test
    fun theFormsThatWereWrongAreNowRight() {
        val all = arabic.values.joinToString("\n")
        // none of the old "letter + ً + alef" endings is left
        assertFalse(all.contains("رمزًا"))
        assertFalse(all.contains("أولًا"))
        assertFalse(all.contains("مجلدًا"))
        assertTrue(all.contains("رمزاً"))
        assertTrue(all.contains("أولاً"))
        assertTrue(all.contains("مجلداً"))
    }

    @Test
    fun everyFathatanEndsItsWord() {
        for ((key, text) in arabic) {
            for (i in text.indices) {
                if (text[i] != fathatan) continue
                val next = text.getOrNull(i + 1)
                assertTrue(
                    "$key: fathatan in the middle of a word: " + text.substring((i - 8).coerceAtLeast(0), (i + 4).coerceAtMost(text.length)),
                    next == null || next !in 'ء'..'ي'
                )
            }
        }
    }

    @Test
    fun theArabicCommaIsUsedBetweenArabicWords() {
        // "،" (U+060C) is the comma of Arabic and Persian; a Latin comma between two Arabic words is a slip
        val latinComma = Regex("[ء-ي],\\s*[ء-ي]")
        for (code in listOf("ar", "fa")) {
            for ((key, text) in TestResources.strings(code)) {
                assertFalse("$code $key: Latin comma between Arabic letters", latinComma.containsMatchIn(text))
            }
        }
    }
}
