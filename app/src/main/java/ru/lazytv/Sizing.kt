package ru.lazytv

import android.content.Context
import androidx.fragment.app.Fragment

/**
 * [value] design units in pixels on this screen: the one copy of the `px`/`dp` helpers every screen used to carry.
 * The size of the unit itself comes from [uiScale].
 */
fun Context.px(value: Int): Int = (value * uiScale()).toInt()

/** The same for a screen built by a fragment, which reaches the screen through [requireContext]. */
fun Fragment.px(value: Int): Int = requireContext().px(value)
