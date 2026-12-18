// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
package com.mess1on.socfreqcap

import android.view.View
import android.widget.ScrollView

/** One scroll host per route. A fling cannot continue into another tab. */
internal class StableScroll(private val ui: MainActivity) : ScrollView(ui) {
    private val anchor = ScrollAnchor()
    val position get() = anchor.position(scrollY)

    init {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        clipToPadding = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setOnScrollChangeListener { _, _, _, _, _ -> ui.dock.changed() }
    }

    fun restoreAtLayout(y: Int) {
        anchor.request(y)
        requestLayout()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (childCount == 0 || height == 0) return
        val maxY = getChildAt(0).height - (height - paddingTop - paddingBottom)
        val y = anchor.consume(maxY)
        if (y != null && y != scrollY) scrollTo(0, y)
        // Matching coordinates for the lens before the first visible frame.
        if (ui.scroll === this) ui.dock.changed()
    }
}
