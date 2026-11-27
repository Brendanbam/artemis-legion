package com.limelight.rentals;

import android.database.DataSetObserver;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.limelight.AppView;
import com.limelight.R;
import com.limelight.grid.AppGridAdapter;

/**
 * Presents the existing AppGridAdapter data (the host's app list, hidden-app handling,
 * running state and sort order) as rental cases. Artwork comes from the same
 * CachedAppAssetLoader as the classic grid, so host-provided covers (including custom
 * Apollo / Vibepollo covers) and the disk cache are reused. The loader cancels a pending
 * load whenever an ImageView is rebound, so fast scrolling never leaves one game's cover
 * on another case.
 */
public class RentalShelfAdapter extends RecyclerView.Adapter<RentalShelfAdapter.CaseHolder> {

    public interface Listener {
        /** Tap or controller A on a case. */
        void onCaseClicked(int position, View caseBody);
        /** Long press / Y / Menu on a case. */
        void onCaseOptions(int position, View caseBody);
        /** Controller focus moved onto a case. */
        void onCaseFocused(int position, View caseBody);
        /** D-pad left/right on a case; return true if handled. */
        boolean onCaseStep(int position, int direction);
    }

    private final AppGridAdapter source;
    private final RentalShelfView shelf;
    private final Listener listener;
    private int selectedPosition = RecyclerView.NO_POSITION;

    public RentalShelfAdapter(AppGridAdapter source, RentalShelfView shelf, Listener listener) {
        this.source = source;
        this.shelf = shelf;
        this.listener = listener;
        setHasStableIds(true);
        source.registerDataSetObserver(new DataSetObserver() {
            @Override
            public void onChanged() {
                notifyDataSetChanged();
            }

            @Override
            public void onInvalidated() {
                notifyDataSetChanged();
            }
        });
    }

    public AppView.AppObject getApp(int position) {
        if (position < 0 || position >= source.getCount()) {
            return null;
        }
        return (AppView.AppObject) source.getItem(position);
    }

    public int findPositionForAppId(int appId) {
        for (int i = 0; i < source.getCount(); i++) {
            if (((AppView.AppObject) source.getItem(i)).app.getAppId() == appId) {
                return i;
            }
        }
        return RecyclerView.NO_POSITION;
    }

    public void setSelectedPosition(int position) {
        int old = selectedPosition;
        selectedPosition = position;
        // Update the "activated" corners on bound cases without rebinding artwork
        for (int p : new int[] { old, position }) {
            View body = shelf.findCaseBody(p);
            if (body != null) {
                body.setActivated(p == selectedPosition);
            }
        }
    }

    public int getSelectedPosition() {
        return selectedPosition;
    }

    @Override
    public int getItemCount() {
        return source.getCount();
    }

    @Override
    public long getItemId(int position) {
        return getApp(position).app.getAppId();
    }

    @NonNull
    @Override
    public CaseHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.rental_case_item, parent, false);
        return new CaseHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull CaseHolder h, int position) {
        AppView.AppObject obj = getApp(position);
        h.size(shelf.getSlotWidth(), shelf.getCaseWidth(), shelf.getCaseHeight());

        // Cover from the host via the shared asset loader; the paper insert carries the real name
        h.paper.setText(obj.app.getAppName());
        source.populateRentalCover(obj, h.cover, h.paper);

        h.running.setVisibility(obj.isRunning ? View.VISIBLE : View.GONE);
        h.body.setAlpha(obj.isHidden ? 0.45f : 1f);
        h.body.setActivated(position == selectedPosition);
        h.body.setContentDescription(h.body.getContext().getString(
                obj.isRunning ? R.string.rental_case_desc_running : R.string.rental_case_desc,
                obj.app.getAppName()));
    }

    class CaseHolder extends RecyclerView.ViewHolder {
        final FrameLayout body;
        final ImageView cover;
        final TextView paper;
        final TextView sticker;
        final TextView running;
        final View backing;

        CaseHolder(View slot) {
            super(slot);
            body = slot.findViewById(R.id.rentalCaseBody);
            cover = slot.findViewById(R.id.grid_image);
            paper = slot.findViewById(R.id.grid_text);
            sticker = slot.findViewById(R.id.rentalCaseSticker);
            running = slot.findViewById(R.id.rentalCaseRunning);
            backing = slot.findViewById(R.id.rentalCaseBacking);
            body.setCameraDistance(9000 * slot.getResources().getDisplayMetrics().density);

            body.setOnClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) listener.onCaseClicked(pos, body);
            });
            body.setOnLongClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) listener.onCaseOptions(pos, body);
                return true;
            });
            body.setOnFocusChangeListener((v, hasFocus) -> {
                int pos = getBindingAdapterPosition();
                if (hasFocus && pos != RecyclerView.NO_POSITION) listener.onCaseFocused(pos, body);
            });
            body.setOnKeyListener((v, keyCode, event) -> {
                int pos = getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) return false;
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return listener.onCaseStep(pos, -1);
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return listener.onCaseStep(pos, 1);
                } else if (event.getAction() == KeyEvent.ACTION_UP &&
                        (keyCode == KeyEvent.KEYCODE_BUTTON_Y || keyCode == KeyEvent.KEYCODE_MENU)) {
                    listener.onCaseOptions(pos, body);
                    return true;
                }
                return false;
            });
        }

        /** Sizes the slot and case, and fits cover and paper inside the case window. */
        void size(int slotW, int caseW, int caseH) {
            if (caseW <= 0 || caseH <= 0) {
                return;
            }
            ViewGroup.LayoutParams slp = itemView.getLayoutParams();
            if (slp.width != slotW) {
                slp.width = slotW;
                itemView.setLayoutParams(slp);
            }
            FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) body.getLayoutParams();
            if (blp.width != caseW || blp.height != caseH) {
                blp.width = caseW;
                blp.height = caseH;
                body.setLayoutParams(blp);
            }
            // rental_case_frame.png is 600x840 with its window at (62, 122)-(538, 782)
            int l = caseW * 62 / 600, r = caseW * 62 / 600;
            int t = caseH * 122 / 840, b = caseH * 58 / 840;
            for (View v : new View[] { cover, paper, backing }) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
                lp.setMargins(l, t, r, b);
                v.setLayoutParams(lp);
            }
            // Sticker rides on the case frame's top-right corner
            FrameLayout.LayoutParams stp = (FrameLayout.LayoutParams) sticker.getLayoutParams();
            stp.setMargins(0, t - caseH / 30, caseW / 28, 0);
            sticker.setLayoutParams(stp);
            float s = Math.max(7f, Math.min(12f, caseW / 26f / body.getResources().getDisplayMetrics().scaledDensity));
            sticker.setTextSize(s);
            paper.setTextSize(Math.max(14f, Math.min(30f, caseW / 9f / body.getResources().getDisplayMetrics().scaledDensity)));
            FrameLayout.LayoutParams rlp = (FrameLayout.LayoutParams) running.getLayoutParams();
            rlp.bottomMargin = b + caseH / 40;
            running.setLayoutParams(rlp);
        }
    }
}
