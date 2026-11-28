package com.cfv.camera;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

/** Keeps the visible camera viewport at an exact portrait 9:16 ratio. */
public final class PortraitPreviewFrame extends FrameLayout {
    public PortraitPreviewFrame(Context context) { super(context); }
    public PortraitPreviewFrame(Context context, AttributeSet attrs) { super(context, attrs); }
    public PortraitPreviewFrame(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int availableWidth = MeasureSpec.getSize(widthMeasureSpec);
        int availableHeight = MeasureSpec.getSize(heightMeasureSpec);
        int width = Math.max(1, availableWidth);
        int height = Math.max(1, Math.round(width * 16f / 9f));
        if (height > availableHeight) {
            height = Math.max(1, availableHeight);
            width = Math.max(1, Math.round(height * 9f / 16f));
        }
        setMeasuredDimension(width, height);
        int exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int exactHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            ViewGroup.LayoutParams raw = child.getLayoutParams();
            FrameLayout.LayoutParams lp = raw instanceof FrameLayout.LayoutParams
                    ? (FrameLayout.LayoutParams) raw
                    : new FrameLayout.LayoutParams(raw);
            int horizontal = getPaddingLeft() + getPaddingRight() + lp.leftMargin + lp.rightMargin;
            int vertical = getPaddingTop() + getPaddingBottom() + lp.topMargin + lp.bottomMargin;
            int childWidthSpec = getChildMeasureSpec(exactWidth, horizontal, lp.width);
            int childHeightSpec = getChildMeasureSpec(exactHeight, vertical, lp.height);
            child.measure(childWidthSpec, childHeightSpec);
        }
    }
}
