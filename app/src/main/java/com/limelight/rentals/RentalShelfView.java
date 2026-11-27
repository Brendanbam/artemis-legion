package com.limelight.rentals;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.limelight.R;

/**
 * The Friday Night Rentals shelf: a horizontal, recycling row of rental cases.
 *
 * The case nearest the centre faces forward at full size; neighbours shrink and angle
 * inward (rotationY) so their covers stay recognisable. Only transforms are animated,
 * so scrolling stays cheap and off-screen cases are recycled by RecyclerView.
 */
public class RentalShelfView extends RecyclerView {
    /** Height of a case relative to the shelf area. */
    private static final float CASE_HEIGHT_FRACTION = 0.94f;
    /** Slot width relative to the case width; < 1 lets the neighbours tuck in a little. */
    private static final float SLOT_FRACTION = 0.92f;
    private static final float NEIGHBOR_SCALE = 0.80f;
    private static final float MAX_ANGLE = 24f;

    private final LinearLayoutManager layoutManager;
    private int caseWidth, caseHeight, slotWidth;
    private Runnable onSizeChanged;

    public RentalShelfView(@NonNull Context context) {
        this(context, null);
    }

    public RentalShelfView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        layoutManager = new LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false);
        setLayoutManager(layoutManager);
        setClipToPadding(false);
        setClipChildren(false);
        setHasFixedSize(true);
        setItemAnimator(null);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setItemViewCacheSize(4);
        // Keep the focused case on top while neighbours overlap it
        setChildDrawingOrderCallback((childCount, i) -> drawOrder(childCount, i));
        new LinearSnapHelper().attachToRecyclerView(this);
        addOnScrollListener(new OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                applyTransforms();
            }
        });
    }

    public LinearLayoutManager getShelfLayoutManager() {
        return layoutManager;
    }

    public void setOnCaseSizeChanged(Runnable r) {
        onSizeChanged = r;
    }

    public int getCaseWidth() { return caseWidth; }
    public int getCaseHeight() { return caseHeight; }
    public int getSlotWidth() { return slotWidth; }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int usableH = h - getPaddingTop() - getPaddingBottom();
        // Rental cases are 600x840; never let a case exceed ~45% of the width (portrait phones)
        caseHeight = (int) (usableH * CASE_HEIGHT_FRACTION);
        caseWidth = caseHeight * 600 / 840;
        int maxW = (int) (w * 0.48f);
        if (caseWidth > maxW) {
            caseWidth = maxW;
            caseHeight = caseWidth * 840 / 600;
        }
        slotWidth = (int) (caseWidth * SLOT_FRACTION);
        int side = Math.max(0, (w - slotWidth) / 2);
        setPadding(side, getPaddingTop(), side, getPaddingBottom());
        if (onSizeChanged != null) {
            post(onSizeChanged);
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        applyTransforms();
    }

    /** Position whose slot is closest to the centre of the shelf. */
    public int findCenterPosition() {
        int center = getWidth() / 2;
        int best = NO_POSITION;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int c = (child.getLeft() + child.getRight()) / 2;
            int d = Math.abs(c - center);
            if (d < bestDist) {
                bestDist = d;
                best = getChildAdapterPosition(child);
            }
        }
        return best;
    }

    /** Brings a case to the centre of the shelf. */
    public void centerOn(int position, boolean smooth) {
        if (position == NO_POSITION) {
            return;
        }
        View child = layoutManager.findViewByPosition(position);
        if (smooth && child != null) {
            int dx = (child.getLeft() + child.getRight()) / 2 - getWidth() / 2;
            if (dx != 0) {
                smoothScrollBy(dx, 0);
            }
        } else {
            // Offset is measured from the start padding, which already centres a slot
            layoutManager.scrollToPositionWithOffset(position, 0);
        }
    }

    public View findCaseBody(int position) {
        View slot = layoutManager.findViewByPosition(position);
        return slot == null ? null : slot.findViewById(R.id.rentalCaseBody);
    }

    void applyTransforms() {
        int center = getWidth() / 2;
        if (slotWidth == 0) {
            return;
        }
        for (int i = 0; i < getChildCount(); i++) {
            View slot = getChildAt(i);
            View body = slot.findViewById(R.id.rentalCaseBody);
            if (body == null) {
                continue;
            }
            float d = (((slot.getLeft() + slot.getRight()) / 2f) - center) / slotWidth;
            float ad = Math.min(1f, Math.abs(d));
            float scale = 1f - (1f - NEIGHBOR_SCALE) * ad;
            body.setPivotX(body.getWidth() / 2f);
            body.setPivotY(body.getHeight());
            body.setScaleX(scale);
            body.setScaleY(scale);
            // Neighbours angle inward toward the selected case: the far edge recedes
            float angle = Math.max(-1.5f, Math.min(1.5f, d)) * MAX_ANGLE;
            body.setRotationY(angle);
            slot.setTranslationZ((1f - ad) * 20f);
        }
    }

    private int drawOrder(int childCount, int i) {
        // Draw from the edges toward the centre so the centre case is drawn last
        int center = getWidth() / 2;
        Integer[] order = new Integer[childCount];
        for (int k = 0; k < childCount; k++) order[k] = k;
        java.util.Arrays.sort(order, (a, b) -> {
            View va = getChildAt(a), vb = getChildAt(b);
            int da = Math.abs((va.getLeft() + va.getRight()) / 2 - center);
            int db = Math.abs((vb.getLeft() + vb.getRight()) / 2 - center);
            return Integer.compare(db, da);
        });
        return order[i];
    }
}
