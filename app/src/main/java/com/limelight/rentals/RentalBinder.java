package com.limelight.rentals;

import android.app.Activity;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.res.ResourcesCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.limelight.R;

import java.util.ArrayList;
import java.util.List;

/**
 * The equipment binder around Artemis' existing settings fragment.
 *
 * It never adds, removes or rewrites preferences: the fragment keeps every setting,
 * stored value, dependency and advanced option. The binder only builds a category
 * index from whatever categories the fragment ended up showing (after its own
 * device-specific pruning), scrolls the page to a category, and keeps the index
 * in sync with the page as you scroll.
 */
public final class RentalBinder {
    private final Activity activity;
    private final LinearLayout index;
    private final TextView pageTitle;
    private final List<PreferenceCategory> categories = new ArrayList<>();
    private final List<TextView> tabs = new ArrayList<>();
    private PreferenceFragmentCompat fragment;
    private int active = -1;

    public RentalBinder(Activity activity) {
        this.activity = activity;
        this.index = activity.findViewById(R.id.rentalBinderIndex);
        this.pageTitle = activity.findViewById(R.id.rentalBinderPageTitle);

        RentalUi.setStatusPill(activity, null, true);
        RentalUi.setHints(activity.findViewById(R.id.rentalHints), activity.getString(R.string.rental_hint_browse),
                "A", activity.getString(R.string.rental_hint_select), "B", activity.getString(R.string.rental_hint_back));

        TextView profile = activity.findViewById(R.id.rentalBinderProfile);
        String label = RentalUi.profileLabel(activity);
        if (profile != null) {
            profile.setText(label);
            profile.setVisibility(label != null ? View.VISIBLE : View.GONE);
        }
    }

    /** Call once the settings fragment has created its preferences and list. */
    public void attach(@NonNull PreferenceFragmentCompat fragment) {
        this.fragment = fragment;
        categories.clear();
        tabs.clear();
        index.removeAllViews();
        active = -1;

        PreferenceScreen screen = fragment.getPreferenceScreen();
        if (screen == null) {
            return;
        }
        for (int i = 0; i < screen.getPreferenceCount(); i++) {
            Preference p = screen.getPreference(i);
            if (p instanceof PreferenceCategory && p.isVisible() && p.getTitle() != null
                    && ((PreferenceGroup) p).getPreferenceCount() > 0) {
                addTab((PreferenceCategory) p);
            }
        }

        RecyclerView list = fragment.getListView();
        if (list != null) {
            list.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                    syncActiveWithPage();
                }
            });
            // Long values and small tablets: keep a little room under the last row
            list.setClipToPadding(false);
            list.setPadding(list.getPaddingLeft(), list.getPaddingTop(), list.getPaddingRight(),
                    RentalUi.dp(activity, 24));
        }
        setActive(categories.isEmpty() ? -1 : 0, false);
        if (!tabs.isEmpty()) {
            tabs.get(0).requestFocus();
        }
    }

    private void addTab(PreferenceCategory category) {
        final int position = categories.size();
        categories.add(category);

        TextView tab = new TextView(activity);
        tab.setText(category.getTitle());
        tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        tab.setTypeface(ResourcesCompat.getFont(activity, R.font.rental_slab_bold_italic));
        tab.setTextColor(activity.getResources().getColorStateList(R.color.rental_index_text));
        tab.setBackgroundResource(R.drawable.rental_index_item);
        tab.setFocusable(true);
        tab.setClickable(true);
        tab.setMaxLines(2);
        tab.setEllipsize(android.text.TextUtils.TruncateAt.END);
        int padH = RentalUi.dp(activity, 16), padV = RentalUi.dp(activity, 10);
        tab.setPadding(padH, padV, padH, padV);
        tab.setMinHeight(RentalUi.dp(activity, 52));
        tab.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tab.setOnClickListener(v -> open(position, !v.isInTouchMode()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = RentalUi.dp(activity, 4);
        index.addView(tab, lp);
        tabs.add(tab);
    }

    /** Opens a category: scrolls the page and, from a controller, moves focus onto it. */
    private void open(int position, boolean moveFocusToPage) {
        if (position < 0 || position >= categories.size() || fragment == null) {
            return;
        }
        PreferenceCategory category = categories.get(position);
        setActive(position, true);
        RecyclerView list = fragment.getListView();
        int adapterPos = adapterPositionOf(category);
        if (list != null && adapterPos >= 0 && list.getLayoutManager() instanceof LinearLayoutManager) {
            ((LinearLayoutManager) list.getLayoutManager()).scrollToPositionWithOffset(adapterPos, 0);
        } else {
            fragment.scrollToPreference(category);
        }
        if (moveFocusToPage && list != null) {
            list.post(() -> focusFirstRow(adapterPos));
        }
    }

    private void focusFirstRow(int categoryAdapterPos) {
        RecyclerView list = fragment.getListView();
        if (list == null) {
            return;
        }
        for (int p = Math.max(0, categoryAdapterPos + 1); p < categoryAdapterPos + 8; p++) {
            RecyclerView.ViewHolder vh = list.findViewHolderForAdapterPosition(p);
            if (vh != null && vh.itemView.isFocusable()) {
                vh.itemView.requestFocus();
                return;
            }
        }
        list.requestFocus();
    }

    private int adapterPositionOf(Preference pref) {
        RecyclerView list = fragment.getListView();
        if (list != null && list.getAdapter() instanceof PreferenceGroup.PreferencePositionCallback) {
            return ((PreferenceGroup.PreferencePositionCallback) list.getAdapter()).getPreferenceAdapterPosition(pref);
        }
        return RecyclerView.NO_POSITION;
    }

    private void syncActiveWithPage() {
        RecyclerView list = fragment.getListView();
        if (list == null || !(list.getLayoutManager() instanceof LinearLayoutManager)) {
            return;
        }
        int first = ((LinearLayoutManager) list.getLayoutManager()).findFirstVisibleItemPosition();
        if (first < 0) {
            return;
        }
        int best = -1;
        for (int i = 0; i < categories.size(); i++) {
            int pos = adapterPositionOf(categories.get(i));
            if (pos >= 0 && pos <= first + 1) {
                best = i;
            }
        }
        if (best >= 0 && best != active) {
            setActive(best, false);
        }
    }

    private void setActive(int position, boolean announce) {
        active = position;
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).setActivated(i == position);
        }
        if (position >= 0 && position < categories.size()) {
            CharSequence title = categories.get(position).getTitle();
            pageTitle.setText(title);
            TextView tab = tabs.get(position);
            ScrollView scroll = activity.findViewById(R.id.rentalBinderIndexScroll);
            if (scroll != null) {
                scroll.post(() -> scroll.requestChildRectangleOnScreen(tab,
                        new android.graphics.Rect(0, 0, tab.getWidth(), tab.getHeight()), false));
            }
        }
    }

    /**
     * Controller routing between the index and the page. Returns true when handled.
     * Right from the index enters the open page; left from a page row returns to the open
     * category tab (except on sliders, which use left/right to change their value).
     */
    public boolean handleKey(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || fragment == null) {
            return false;
        }
        View focus = activity.getCurrentFocus();
        if (focus == null) {
            return false;
        }
        boolean inIndex = isDescendant(focus, index);
        RecyclerView list = fragment.getListView();
        boolean inPage = list != null && isDescendant(focus, list);

        if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT && inIndex) {
            int pos = tabs.indexOf(focus);
            if (pos >= 0 && pos != active) {
                open(pos, true);
            } else if (active >= 0) {
                focusFirstRow(adapterPositionOf(categories.get(active)));
            }
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT && inPage && !containsSeekBar(focus)) {
            if (active >= 0 && active < tabs.size()) {
                tabs.get(active).requestFocus();
                return true;
            }
        }
        return false;
    }

    private static boolean containsSeekBar(View v) {
        if (v instanceof SeekBar) {
            return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsSeekBar(g.getChildAt(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isDescendant(View v, View ancestor) {
        while (v != null) {
            if (v == ancestor) {
                return true;
            }
            v = v.getParent() instanceof View ? (View) v.getParent() : null;
        }
        return false;
    }
}
