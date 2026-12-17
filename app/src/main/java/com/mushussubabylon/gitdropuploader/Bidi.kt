package com.mushussubabylon.gitdropuploader

/**
 * Right-to-left languages (Arabic, Persian) mixed with left-to-right data (repository and branch names, file paths,
 * sizes, URLs). Ported from RimpyDroid, where the same problem was solved first.
 *
 * The Unicode bidirectional algorithm lays out a line that mixes the two by the direction of the line, so a size such
 * as "7.5 MB" inside an Arabic sentence comes out as "MB 7.5" and a trailing "…" jumps to the other side. Three small
 * tools keep that from happening: [isolate] puts a value in an island that is laid out on its own, [anchorRtl] makes a
 * translation that starts with a Latin word (or with a value) still read from the right, and [firstStrong] tells which
 * way a text starts. Pure JVM, no Android, so it is unit-tested (see BidiTests).
 */
object Bidi {

    /** FIRST STRONG ISOLATE: starts an island whose direction is that of its first letter (digits alone read left to right). */
    const val FSI = '\u2068'

    /** POP DIRECTIONAL ISOLATE: ends the island that [FSI] started. */
    const val PDI = '\u2069'

    /** RIGHT-TO-LEFT MARK: an invisible letter that reads from the right. */
    const val RLM = '\u200F'

    enum class Direction { LTR, RTL }

    /** [text] as an island of its own: what is in it is laid out by itself, and what is around it cannot reorder it. */
    fun isolate(text: String): String = if (text.isEmpty()) text else "$FSI$text$PDI"

    /** The direction of the first strong letter of [text], not looking inside islands; null when there is no letter. */
    fun firstStrong(text: String): Direction? {
        var depth = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when (cp) {
                0x2066, 0x2067, 0x2068 -> depth++ // LRI, RLI, FSI
                0x2069 -> if (depth > 0) depth-- // PDI
                else -> if (depth == 0) {
                    when (Character.getDirectionality(cp)) {
                        Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return Direction.LTR
                        Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                        Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return Direction.RTL
                        else -> {}
                    }
                }
            }
        }
        return null
    }

    /** True when [text] has a letter that reads from the right. */
    fun hasRtl(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val d = Character.getDirectionality(cp)
            if (d == Character.DIRECTIONALITY_RIGHT_TO_LEFT || d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC) return true
        }
        return false
    }

    /** A printf placeholder such as %s, %d, %1$s or %.1f (but not the escape %%). */
    private val printfPlaceholder = Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[a-zA-Z]""")

    /**
     * True when a text of a right-to-left language is read from the right by its first letter: that letter reads from the
     * right and no value (%s, %d, {0}) comes before it (a value can be a Latin name, and a text is read by its first letter).
     */
    fun startsRtl(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '{' && i + 2 < text.length && text[i + 1].isDigit() && text[i + 2] == '}') return false
            if (c == '%') {
                if (i + 1 < text.length && text[i + 1] == '%') {
                    i += 2 // an escaped percent sign is no value
                    continue
                }
                if (printfPlaceholder.matchAt(text, i) != null) return false
            }
            val cp = text.codePointAt(i)
            when (Character.getDirectionality(cp)) {
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
                Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
                else -> {}
            }
            i += Character.charCount(cp)
        }
        return true // no letter at all: nothing to read wrongly
    }

    /**
     * A translation into a right-to-left language. A text is read by its first letter, so an Arabic sentence that starts
     * with a Latin word ("GitHub رفض المفتاح…") or with a value ("%s ملفات", the value may be a Latin name) would be laid out
     * from the left. Such a text gets an invisible right-to-left mark in front; every other text is returned as it is
     * (and a text that has the mark already does not get a second one).
     */
    fun anchorRtl(text: String): String = if (hasRtl(text) && !startsRtl(text)) RLM + text else text

    /** [text] without the invisible marks and isolates of this object (for comparing or searching). */
    fun strip(text: String): String = text.filter { it != RLM && it != FSI && it != PDI }
}
