package app.smallthings.email.legacy.view

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.ViewAnimator
import androidx.core.content.res.use
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette

class StatusIndicator @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    ToolableViewAnimator(context, attrs) {
    enum class Status { IDLE, PROGRESS, OK, ERROR }

    init {
        LayoutInflater.from(context).inflate(R.layout.status_indicator, this, true)
        bindAppearance()
    }

    fun setDisplayedChild(status: Status) = setDisplayedChild(status.ordinal)

    override fun setDisplayedChild(whichChild: Int) {
        if (whichChild == displayedChild) return
        bindAppearance()
        super.setDisplayedChild(whichChild)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        if (childCount != Status.entries.size) return
        val colors = context.nativeSemanticPalette()
        fun tint(state: Status, color: Int) {
            (getChildAt(state.ordinal) as ImageView).imageTintList = ColorStateList.valueOf(color)
        }
        tint(Status.IDLE, colors.onSurfaceVariant)
        tint(Status.OK, colors.primary)
        tint(Status.ERROR, colors.error)
        val animate = ValueAnimator.areAnimatorsEnabled()
        inAnimation = if (animate) AnimationUtils.loadAnimation(context, R.anim.fade_in) else null
        outAnimation = if (animate) AnimationUtils.loadAnimation(context, R.anim.fade_out) else null
    }
}

/*
 * Copyright (C) 2015 Vincent Breitmoser <look@my.amazin.horse>
 *
 * The MIT License (MIT)
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */

open class ToolableViewAnimator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewAnimator(context, attrs) {
    private var skip = if (isInEditMode) {
        context.obtainStyledAttributes(attrs, R.styleable.ToolableViewAnimator, defStyleAttr, 0).use {
            it.getInt(R.styleable.ToolableViewAnimator_previewInitialChild, -1)
        }
    } else -1

    override fun addView(child: View, index: Int, params: ViewGroup.LayoutParams?) {
        if (isInEditMode && skip-- > 0) return
        super.addView(child, index, params)
    }

    override fun setDisplayedChild(whichChild: Int) {
        if (whichChild != displayedChild) super.setDisplayedChild(whichChild)
    }

    var displayedChildId: Int
        get() = getChildAt(displayedChild).id
        set(id) {
            if (displayedChildId == id) return
            displayedChild = (0 until childCount).firstOrNull { getChildAt(it).id == id }
                ?: throw IllegalArgumentException("No view with ID ${resources.getResourceEntryName(id)}")
        }
}
