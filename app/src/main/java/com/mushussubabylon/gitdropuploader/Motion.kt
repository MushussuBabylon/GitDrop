package com.mushussubabylon.gitdropuploader

import android.animation.LayoutTransition
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.ListView
import android.widget.ScrollView
import android.widget.ViewFlipper

/**
 * All the movement of the app in one place, so that it is the same everywhere: Material 3's "emphasized decelerate"
 * curve, short durations, nothing that waits for the animation (a tap is never swallowed, a screen is usable the
 * moment it appears). Framework animations only (ViewPropertyAnimator, LayoutTransition), so the app still has no
 * dependencies; they follow the system's "animator duration scale", and are skipped with it set to "off".
 *
 *  - [showScreen]    the next screen slides in from the end side of the reading direction (from the left in Arabic)
 *                    and its blocks come up one after the other
 *  - [pressable]     a button gives a little when it is pressed
 *  - [smoothLayout]  a block that gets bigger or smaller (a status line, a progress bar) does it smoothly
 *  - [appear]        a message that shows up fades in and rises a little
 *  - [playListEntrance] the rows of a list come in one after the other
 */
object Motion {

    /** Material 3 emphasized decelerate: fast start, long soft landing. */
    val DECELERATE = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    private const val SCREEN_MS = 340L
    private const val ITEM_MS = 380L
    private const val ITEM_STEP_MS = 55L
    private const val MAX_STAGGERED = 7
    private const val STAGGER_TAG = "stagger"

    private fun dp(view: View, value: Float): Float = value * view.resources.displayMetrics.density

    /**
     * Shows screen [index] of [flipper]. The new screen slides in 28 dp from the side the next step lies on (mirrored
     * in a right-to-left language) while it fades in, and the blocks of its body rise one after the other.
     * There is deliberately no animation for the screen that goes away: see the note in activity_main.xml.
     */
    fun showScreen(flipper: ViewFlipper, index: Int) {
        val from = flipper.displayedChild
        if (index == from) return
        for (i in 0 until flipper.childCount) reset(flipper.getChildAt(i))
        flipper.displayedChild = index
        val screen = flipper.getChildAt(index) ?: return
        val forward = index > from
        val rtl = flipper.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val side = (if (forward) 1f else -1f) * (if (rtl) -1f else 1f)
        screen.alpha = 0f
        screen.translationX = side * dp(screen, 28f)
        screen.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(SCREEN_MS)
            .setInterpolator(DECELERATE)
            .start()
        stagger(screen)
    }

    /** The first screen when the app starts: no slide, only its blocks coming up. */
    fun intro(flipper: ViewFlipper) {
        flipper.getChildAt(flipper.displayedChild)?.let { stagger(it) }
    }

    /** Puts [view] back in its resting state (an animation that was cut short must not leave it half faded). */
    private fun reset(view: View) {
        view.animate().cancel()
        view.alpha = 1f
        view.translationX = 0f
        view.translationY = 0f
    }

    /**
     * The blocks of a screen's body come up one after the other. The body is the first child of the screen's first
     * ScrollView; a container with android:tag="stagger" hands its children over to be animated one by one instead
     * of as a whole. A screen without a ScrollView (the review list) is left to its own list animation.
     */
    private fun stagger(screen: View) {
        val body = (firstScrollView(screen))?.getChildAt(0) ?: return
        val items = ArrayList<View>()
        collect(body, items)
        items.forEachIndexed { i, v ->
            v.animate().cancel()
            v.alpha = 0f
            v.translationY = dp(v, 18f)
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(minOf(i, MAX_STAGGERED) * ITEM_STEP_MS)
                .setDuration(ITEM_MS)
                .setInterpolator(DECELERATE)
                .start()
        }
    }

    private fun collect(view: View, out: MutableList<View>) {
        if (view is ViewGroup && view.tag == STAGGER_TAG) {
            for (i in 0 until view.childCount) collect(view.getChildAt(i), out)
        } else {
            out.add(view)
        }
    }

    private fun firstScrollView(view: View): ScrollView? {
        if (view is ScrollView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) firstScrollView(view.getChildAt(i))?.let { return it }
        return null
    }

    /**
     * A little give while a button is pressed (it shrinks to 97 %) and a soft spring back when it is let go.
     * The touch is never consumed, so the click, the ripple and TalkBack work exactly as before.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (v.isEnabled) {
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).setInterpolator(DECELERATE).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(240).setInterpolator(OvershootInterpolator(2.2f)).start()
                }
            }
            false
        }
    }

    /** [pressable] for every view in [views]. */
    fun pressables(vararg views: View) {
        for (v in views) pressable(v)
    }

    /**
     * Children that appear, disappear or change size inside [group] do it smoothly: the others make room for them
     * instead of jumping. Only this group animates (not the groups around it).
     */
    fun smoothLayout(group: ViewGroup) {
        val t = LayoutTransition()
        t.setDuration(220)
        t.setInterpolator(LayoutTransition.CHANGE_APPEARING, DECELERATE)
        t.setInterpolator(LayoutTransition.CHANGE_DISAPPEARING, DECELERATE)
        t.setInterpolator(LayoutTransition.APPEARING, DECELERATE)
        t.setInterpolator(LayoutTransition.DISAPPEARING, DECELERATE)
        t.enableTransitionType(LayoutTransition.CHANGING)
        t.setAnimateParentHierarchy(false)
        group.layoutTransition = t
    }

    /** A message that has just got its text: it fades in and rises 8 dp. */
    fun appear(view: View) {
        view.animate().cancel()
        view.alpha = 0f
        view.translationY = dp(view, 8f)
        view.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(DECELERATE).start()
    }

    /** The rows of [list] come in one after the other the next time it is drawn (see anim/layout_list_enter.xml). */
    fun playListEntrance(list: ListView) {
        list.scheduleLayoutAnimation()
    }
}
