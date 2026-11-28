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
        int childWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int childHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            measureChild(child, childWidth, childHeight);
        }
    }

    @Override protected void measureChild(View child, int parentWidthMeasureSpec, int parentHeightMeasureSpec) {
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        int width = lp.width >= 0 ? lp.width : getMeasuredWidth();
        int height = lp.height >= 0 ? lp.height : getMeasuredHeight();
        child.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }
}
