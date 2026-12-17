package com.mushussubabylon.gitdropuploader

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * Arabic and Persian (ported from RimpyDroid): values inside a sentence are islands, a sentence that starts with a
 * Latin word or a value is still read from the right, and digits stay 0-9 whatever the phone's language is.
 */
class BidiTests {

    private val fsi = Bidi.FSI
    private val pdi = Bidi.PDI
    private val rlm = Bidi.RLM

    private var savedLocale: Locale = Locale.getDefault()

    @Before
    fun remember() {
        savedLocale = Locale.getDefault()
    }

    @After
    fun restore() {
        Locale.setDefault(savedLocale)
    }

    @Test
    fun anIslandIsMadeOfTheValueBetweenTwoMarks() {
        assertEquals("${fsi}7.5 MB$pdi", Bidi.isolate("7.5 MB"))
        assertEquals("", Bidi.isolate(""))
    }

    @Test
    fun theFirstStrongLetterTellsTheDirection() {
        assertEquals(Bidi.Direction.LTR, Bidi.firstStrong("7.5 MB"))
        assertEquals(Bidi.Direction.LTR, Bidi.firstStrong("main"))
        assertEquals(Bidi.Direction.RTL, Bidi.firstStrong("الفرع"))
        assertEquals(Bidi.Direction.RTL, Bidi.firstStrong("{0} فروع")) // {0} is no letter; a template with %s is judged by startsRtl, not by this
        assertEquals(Bidi.Direction.RTL, Bidi.firstStrong("39 ملفاً"))
        assertNull(Bidi.firstStrong("39"))
        assertNull(Bidi.firstStrong("{0}: {1}"))
    }

    @Test
    fun anIslandIsNotLookedInto() {
        // a Latin name in an island does not decide the direction of the sentence around it
        assertEquals(Bidi.Direction.RTL, Bidi.firstStrong("${fsi}main$pdi فرع"))
        assertNull(Bidi.firstStrong("${fsi}main$pdi"))
        // an island that is closed: what follows it counts again
        assertEquals(Bidi.Direction.LTR, Bidi.firstStrong("${fsi}مرحبا$pdi main"))
    }

    @Test
    fun aTranslationThatStartsWithALatinWordGetsAMark() {
        val text = "GitHub رفض الرمز المميز."
        val anchored = Bidi.anchorRtl(text)
        assertEquals(rlm + text, anchored)
        assertEquals(Bidi.Direction.RTL, Bidi.firstStrong(anchored))
        // done once is done: a second time changes nothing
        assertEquals(anchored, Bidi.anchorRtl(anchored))
    }

    @Test
    fun aTranslationThatStartsWithAValueGetsAMarkToo() {
        // the value can be a Latin name: without the mark the sentence would be read from the left
        assertEquals(rlm + "%1\$s (الافتراضي)", Bidi.anchorRtl("%1\$s (الافتراضي)"))
        assertEquals(rlm + "%s فروع", Bidi.anchorRtl("%s فروع"))
        assertEquals(rlm + "%1\$d من %2\$d ملفاً", Bidi.anchorRtl("%1\$d من %2\$d ملفاً"))
        assertEquals(rlm + "{0} فروع", Bidi.anchorRtl("{0} فروع"))
        // a value after the first Arabic letter is fine
        assertEquals("المشكلات (%d)", Bidi.anchorRtl("المشكلات (%d)"))
        assertTrue(Bidi.startsRtl("المشكلات (%d)"))
        assertFalse(Bidi.startsRtl("%s فروع"))
        assertFalse(Bidi.startsRtl("%.1f ميغابايت"))
        assertFalse(Bidi.startsRtl("GitHub رفض"))
    }

    @Test
    fun anEscapedPercentSignIsNotAValue() {
        assertTrue(Bidi.startsRtl("%% مكتمل"))
        assertEquals("100%% مكتمل", Bidi.anchorRtl("100%% مكتمل"))
    }

    @Test
    fun otherTextsAreLeftAlone() {
        assertEquals("إعادة الضبط إلى main وrelease", Bidi.anchorRtl("إعادة الضبط إلى main وrelease"))
        assertEquals("GitDrop", Bidi.anchorRtl("GitDrop")) // a Latin label with no Arabic in it reads left to right and sits at the right edge
        assertEquals("%s: %s", Bidi.anchorRtl("%s: %s"))
        assertEquals("", Bidi.anchorRtl(""))
    }

    @Test
    fun marksCanBeTakenOutAgain() {
        assertEquals("GitHub رفض", Bidi.strip(Bidi.anchorRtl("GitHub رفض")))
        assertEquals("7.5 MB", Bidi.strip(Bidi.isolate("7.5 MB")))
    }

    @Test
    fun valuesAreIslandsOnlyInARightToLeftLanguage() {
        assertEquals("Size: 7.5 MB", Msg.format("Size: %s", arrayOf("7.5 MB"), rtl = false))
        assertEquals("Size: ${fsi}7.5 MB$pdi", Msg.format("Size: %s", arrayOf("7.5 MB"), rtl = true))
    }

    @Test
    fun onlyTextValuesAreIslandsNumbersStayNumbers() {
        assertEquals("${rlm}3 من 5 ملفاً", Msg.format("%1\$d من %2\$d ملفاً", arrayOf(3, 5), rtl = true))
        assertEquals("الفرع «${fsi}main$pdi» في ${fsi}owner/repo$pdi", Msg.format("الفرع «%1\$s» في %2\$s", arrayOf("main", "owner/repo"), rtl = true))
    }

    @Test
    fun aTextWithNoValuesIsOnlyAnchored() {
        assertEquals("Nothing", Msg.format("Nothing", emptyArray(), rtl = true))
        assertEquals("${rlm}GitHub رفض", Msg.format("GitHub رفض", emptyArray(), rtl = true))
        // without values the template is not run through the formatter: a literal percent sign stays as written
        assertEquals("100%", Msg.format("100%", emptyArray(), rtl = false))
    }

    @Test
    fun theSizeOfAFileInAnArabicSentenceKeepsItsOrder() {
        val line = Msg.format("الحجم: %s", arrayOf(FileSize.human(7_864_320L)), rtl = true)
        assertEquals("الحجم: ${fsi}7.5 MB$pdi", line)
        // the sentence is read from the right, and the size is one island that is read from the left
        assertEquals(Bidi.Direction.RTL, Bidi.firstStrong(line))
    }

    @Test
    fun digitsStayZeroToNineWhateverThePhonesLanguageIs() {
        for (tag in listOf("ar-SA", "ar-EG", "fa-IR", "ar-u-nu-arab", "fa-u-nu-arabext")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            assertEquals(tag, "12 من 34 ملفاً", Msg.format("%1\$d من %2\$d ملفاً", arrayOf(12, 34), rtl = false))
            assertEquals(tag, "1234567", Msg.format("%d", arrayOf(1234567), rtl = false))
            assertEquals(tag, "7.5 MB", FileSize.human(7_864_320L))
        }
    }

    @Test
    fun piecesOfALineAreIslandsInARightToLeftLanguageOnly() {
        val pieces = listOf("3 من 5 ملفاً", "2.1 MB من 4.0 MB")
        assertEquals("3 من 5 ملفاً  ·  2.1 MB من 4.0 MB", Msg.join(pieces, "  ·  ", rtl = false))
        assertEquals("${fsi}3 من 5 ملفاً$pdi  ·  ${fsi}2.1 MB من 4.0 MB$pdi", Msg.join(pieces, "  ·  ", rtl = true))
        assertEquals("", Msg.join(emptyList(), "  ·  ", rtl = true))
    }

    @Test
    fun aFolderPathAndASizeShareALine() {
        assertEquals("2.1 MB", Msg.pathAndMore("", "2.1 MB", "  ·  ", rtl = true))
        assertEquals("src/app/  ·  2.1 MB", Msg.pathAndMore("src/app", "2.1 MB", "  ·  ", rtl = false))
        assertEquals("${fsi}مجلد/ملفات/$pdi  ·  ${fsi}2.1 MB$pdi", Msg.pathAndMore("مجلد/ملفات", "2.1 MB", "  ·  ", rtl = true))
    }

    @Test
    fun theLanguagesThatReadFromTheRightAreTheOnesWrittenFromTheRight() {
        // the flag in LanguageSettings must agree with the letters of the language's own name
        for (l in LanguageSettings.all) {
            val written = Bidi.firstStrong(l.nativeName) == Bidi.Direction.RTL
            assertEquals("rtl flag of ${l.code}", written, l.rtl)
        }
        assertEquals(setOf("ar", "fa"), LanguageSettings.all.filter { it.rtl }.map { it.code }.toSet())
    }

    @Test
    fun noArabicOrPersianTextStartsWithALatinLetterOrAValueOnceAnchored() {
        for (code in LanguageSettings.all.filter { it.rtl }.map { it.code }) {
            var checked = 0
            for ((key, text) in TestResources.strings(code)) {
                if (!Bidi.hasRtl(text)) continue
                assertTrue("$code: $key", Bidi.startsRtl(Bidi.anchorRtl(text)))
                checked++
            }
            // guards the check above: it must have something to look at
            assertTrue("$code: only $checked texts with right-to-left letters", checked > 100)
        }
    }
}
