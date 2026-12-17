package com.mushussubabylon.gitdropuploader

import java.util.Locale

/**
 * Puts values into the texts of the app (the strings.xml templates), the way a right-to-left language needs it.
 * Pure JVM, so it is unit-tested; MainActivity reaches it through Context.tr (see Rtl.kt).
 *
 *  - Digits stay 0-9 in every language: the formatting uses [Locale.ROOT]. (Android's own getString(id, args) formats
 *    with the language of the app, which writes the Arabic-Indic digits in some Arabic locales and mixes them with the
 *    Latin digits of sizes and counts that the same sentence carries.)
 *  - In a right-to-left language every text value (a repository, a branch, a path, a size) is put in as an island, so
 *    that it is laid out by itself and cannot be reordered by the Arabic around it (see [Bidi.isolate]).
 *  - A translation that would be read from the left because it starts with a Latin word or a value is anchored
 *    (see [Bidi.anchorRtl]).
 */
object Msg {

    /**
     * [template] (a strings.xml text with %s, %d, %1$s ...) with [args] put in. Without arguments the template is
     * returned as it is (like Resources.getString(id)), only anchored in a right-to-left language.
     */
    fun format(template: String, args: Array<out Any?>, rtl: Boolean): String {
        val text = if (rtl) Bidi.anchorRtl(template) else template
        if (args.isEmpty()) return text
        val shown = Array<Any?>(args.size) { i ->
            val a = args[i]
            if (rtl && a is CharSequence) Bidi.isolate(a.toString()) else a
        }
        return String.format(Locale.ROOT, text, *shown)
    }

    /**
     * Pieces of one line joined by [separator] (the dot between "3 files", "2.1 MB", "1.4 MB/s"). In a right-to-left
     * language each piece is an island, so the separator stays between the pieces whatever they contain.
     */
    fun join(pieces: List<String>, separator: String, rtl: Boolean): String =
        pieces.joinToString(separator) { if (rtl) Bidi.isolate(it) else it }

    /** A folder path followed by something else on the same line ("src/app/  ·  2.1 MB"). */
    fun pathAndMore(path: String, more: String, separator: String, rtl: Boolean): String =
        if (path.isEmpty()) more else join(listOf("$path/", more), separator, rtl)
}

/** Sizes the way RimpyDroid shows them: "512 B", "7.5 MB", always with the digits 0-9. */
object FileSize {

    fun human(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes.toDouble() / 1024.0
        var i = 0
        while (v >= 1024.0 && i < units.size - 1) {
            v /= 1024.0
            i++
        }
        return String.format(Locale.US, "%.1f %s", v, units[i])
    }
}
