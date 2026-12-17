package com.mushussubabylon.gitdropuploader

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView

/**
 * The Android side of the right-to-left support: the same rules as RimpyDroid (a text reads from its first letter and
 * sits at the START edge, values inside a sentence are islands, digits stay 0-9), for views instead of Compose.
 */

/** True while the app reads from the right (Arabic, Persian): the layout direction of the language in use. */
fun Context.isRtl(): Boolean = resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL

/**
 * A text of the app with its values put in, ready for a right-to-left language (see [Msg.format]).
 * Use it for everything that is shown; getString(id) stays for the one text that is sent to GitHub (the commit message).
 */
fun Context.tr(id: Int, vararg args: Any?): String = Msg.format(getString(id), args, isRtl())

object Rtl {

    /**
     * Makes every text view under [root] read from its first letter and sit at the start edge, which is the right
     * edge in a right-to-left language. Most views get this from the styles in styles.xml; this is for the views the
     * system builds (dialogs) and as a safety net.
     *
     * With [anchor] the fixed texts and hints that come from the layout are anchored too (see [Bidi.anchorRtl]);
     * the text of an input field is never touched, it belongs to the person (the commit message is sent to GitHub).
     */
    fun prepare(root: View, anchor: Boolean) {
        if (root is TextView) prepareText(root, anchor)
        if (root is ViewGroup) for (i in 0 until root.childCount) prepare(root.getChildAt(i), anchor)
    }

    private fun prepareText(tv: TextView, anchor: Boolean) {
        tv.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        val centred = tv.textAlignment == View.TEXT_ALIGNMENT_CENTER ||
            (tv.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL
        if (!centred) tv.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        if (!anchor) return
        val hint = tv.hint
        if (hint is String && hint.isNotEmpty()) tv.hint = Bidi.anchorRtl(hint)
        if (tv is EditText) return
        val text = tv.text
        if (text is String && text.isNotEmpty()) tv.text = Bidi.anchorRtl(text)
    }
}
