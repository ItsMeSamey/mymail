package app.smallthings.email.legacy.view;


import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.os.Build;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.animation.AnimationUtils;
import android.widget.ImageView;

import app.smallthings.email.core.ui.theme.api.NativeThemeKt;
import app.smallthings.email.android.R;
import org.smallthingz.ui.NativeSemanticPalette;


public class StatusIndicator extends ToolableViewAnimator {

    public enum Status {
        IDLE, PROGRESS, OK, ERROR
    }

    public StatusIndicator(Context context) {
        super(context);

        LayoutInflater.from(context).inflate(R.layout.status_indicator, this, true);
        bindAppearance();
    }

    public StatusIndicator(Context context, AttributeSet attrs) {
        super(context, attrs);

        LayoutInflater.from(context).inflate(R.layout.status_indicator, this, true);
        bindAppearance();
    }

    @Override
    public void setDisplayedChild(int whichChild) {
        if (whichChild != getDisplayedChild()) {
            bindAppearance();
            super.setDisplayedChild(whichChild);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        bindAppearance();
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        bindAppearance();
    }

    private void bindAppearance() {
        // The XML preview can intentionally omit earlier states.
        if (getChildCount() != Status.values().length) return;
        NativeSemanticPalette colors = NativeThemeKt.nativeSemanticPalette(getContext());
        ((ImageView) getChildAt(Status.IDLE.ordinal())).setImageTintList(ColorStateList.valueOf(colors.getOnSurfaceVariant()));
        ((ImageView) getChildAt(Status.OK.ordinal())).setImageTintList(ColorStateList.valueOf(colors.getPrimary()));
        ((ImageView) getChildAt(Status.ERROR.ordinal())).setImageTintList(ColorStateList.valueOf(colors.getError()));
        boolean animate = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled();
        setInAnimation(animate ? AnimationUtils.loadAnimation(getContext(), R.anim.fade_in) : null);
        setOutAnimation(animate ? AnimationUtils.loadAnimation(getContext(), R.anim.fade_out) : null);
    }

    public void setDisplayedChild(Status status) {
        setDisplayedChild(status.ordinal());
    }

}
