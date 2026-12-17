package com.mushussubabylon.gitdropuploader

import android.os.Build
import android.view.View
import android.view.WindowInsets

/**
 * From Android 15 an app that targets Android 15 or later is drawn edge to edge: under the status bar, the
 * navigation bar and a camera cut-out. GitDrop's pages have their own top and bottom bars, so the whole content is
 * moved clear of the system bars (and above the keyboard) here. Before Android 15 the theme colours the bars and
 * the system keeps the content clear of them already, so nothing is done there.
 *
 * The icons of the bars are dark on the light theme and light on the dark one: windowLightStatusBar and
 * windowLightNavigationBar in the themes, both read from bools.xml.
 */
object SystemBars {

    /** API level of Android 15, the first version that draws an app that targets it edge to edge. */
    private const val ANDROID_15 = 35

    fun applyInsets(content: View) {
        if (Build.VERSION.SDK_INT < ANDROID_15) return
        content.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsets.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            WindowInsets.CONSUMED
        }
        content.requestApplyInsets()
    }
}
