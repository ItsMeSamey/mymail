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


package app.smallthings.email.legacy.view;

import android.content.Context;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.View;
import android.widget.ScrollView;

import org.smallthingz.blitz.MessageBodyView;

import java.util.ArrayList;

/** The native message body participates in standard Android scrolling and text selection. */
public class NonLockingScrollView extends ScrollView {
    private int focusEdge;

    @Override public boolean fullScroll(int direction) {
        int previous = focusEdge;
        focusEdge = direction;
        try {
            return super.fullScroll(direction);
        } finally {
            focusEdge = previous;
        }
    }

    @Override public ArrayList<View> getFocusables(int direction) {
        ArrayList<View> candidates = super.getFocusables(direction);
        if (direction != FOCUS_FORWARD || (focusEdge != FOCUS_UP && focusEdge != FOCUS_DOWN) ||
                getChildCount() == 0 || getHeight() == 0) {
            return candidates;
        }
        int bottom = focusEdge == FOCUS_UP ? getHeight() : getChildAt(0).getBottom() + getPaddingBottom();
        int top = bottom - getHeight();
        Rect bounds = new Rect();
        for (int i = candidates.size() - 1; i >= 0; i--) {
            View candidate = candidates.get(i);
            if (!MessageBodyView.isWindowedTableRowChild(candidate)) continue;
            // ScrollView compares nested row-local top/bottom against its own destination viewport.
            candidate.getDrawingRect(bounds);
            offsetDescendantRectToMyCoords(candidate, bounds);
            if (bounds.top >= bottom || bounds.bottom <= top) candidates.remove(i);
        }
        return candidates;
    }

    public NonLockingScrollView(Context context) { super(context); }
    public NonLockingScrollView(Context context, AttributeSet attrs) { super(context, attrs); }
    public NonLockingScrollView(Context context, AttributeSet attrs, int defStyle) { super(context, attrs, defStyle); }
}
