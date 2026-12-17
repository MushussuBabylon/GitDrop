package com.mushussubabylon.gitdropuploader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every language has every text, with the same values in it (a missing %s would show as a blank or crash the formatter). */
class TranslationsTest {

    private val placeholder = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z]""")

    /** "%1$s", "%2$d" ...: which values a text takes, in which position and of which kind (the order in the text does not matter). */
    private fun values(text: String): List<String> =
        placeholder.findAll(text).map { it.value }.filter { it != "%%" }.sorted().toList()

    @Test
    fun everyLanguageHasExactlyTheTextsOfEnglish() {
        val english = TestResources.strings(null).keys
        assertTrue(english.size > 100)
        for (code in TestResources.codes()) {
            val own = TestResources.strings(code).keys
            assertEquals("$code is missing", emptySet<String>(), english - own)
            assertEquals("$code has too many", emptySet<String>(), own - english)
        }
    }

    @Test
    fun everyTranslationTakesTheSameValuesAsTheEnglishText() {
        val english = TestResources.strings(null)
        for (code in TestResources.codes()) {
            for ((key, text) in TestResources.strings(code)) {
                assertEquals("$code $key", values(english.getValue(key)), values(text))
            }
        }
    }

    @Test
    fun noTranslationIsEmpty() {
        for (code in TestResources.codes()) {
            for ((key, text) in TestResources.strings(code)) assertTrue("$code $key is empty", text.isNotBlank())
        }
    }

    @Test
    fun theSizeUnitsAreWrittenTheSameInEveryLanguage() {
        // sizes come from FileSize.human ("7.5 MB"): a translation must not spell a unit differently next to it
        assertEquals("512 B", FileSize.human(512))
        assertEquals("1.0 KB", FileSize.human(1024))
        assertEquals("7.5 MB", FileSize.human(7_864_320L))
        assertEquals("1.5 GB", FileSize.human(1_610_612_736L))
        assertEquals("?", FileSize.human(-1))
    }
}
