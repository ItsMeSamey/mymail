/*
 * Copyright (C) 2011 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */


package app.smallthings.email.legacy.view

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.widget.ScrollView
import org.smallthingz.blitz.MessageBodyView

open class NonLockingScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = android.R.attr.scrollViewStyle,
) : ScrollView(context, attrs, defStyle) {
    private var focusEdge = 0

    override fun fullScroll(direction: Int): Boolean {
        val previous = focusEdge
        focusEdge = direction
        return try {
            super.fullScroll(direction)
        } finally {
            focusEdge = previous
        }
    }

    override fun getFocusables(direction: Int): ArrayList<View> {
        val candidates = super.getFocusables(direction)
        if (direction != FOCUS_FORWARD || (focusEdge != FOCUS_UP && focusEdge != FOCUS_DOWN) ||
            childCount == 0 || height == 0
        ) return candidates
        // Table rows report local coordinates. Compare them in the destination viewport.
        val bottom = if (focusEdge == FOCUS_UP) height else getChildAt(0).bottom + paddingBottom
        val top = bottom - height
        val bounds = Rect()
        candidates.removeAll { child ->
            if (!MessageBodyView.isWindowedTableRowChild(child)) return@removeAll false
            child.getDrawingRect(bounds)
            offsetDescendantRectToMyCoords(child, bounds)
            bounds.top >= bottom || bounds.bottom <= top
        }
        return candidates
    }
}
