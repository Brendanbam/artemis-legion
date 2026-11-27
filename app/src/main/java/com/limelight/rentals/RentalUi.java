package com.limelight.rentals;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.TextView;

import com.limelight.Game;
import com.limelight.R;
import com.limelight.legion.LegionScreen;
import com.limelight.profiles.ProfilesManager;

/**
 * Shared pieces of the Friday Night Rentals launcher UI: the masthead status pill,
 * controller hint bar, active display / profile labels.
 *
 * Everything here is launcher-only. Game (the streaming activity) never touches it,
 * so none of the shop visuals or effects run during gameplay.
 */
public final class RentalUi {
    private RentalUi() {}

    /** Shows "● name • display" in the masthead pill. Pass null to hide the pill. */
    public static void setStatusPill(Activity activity, CharSequence text, boolean online) {
        TextView pill = activity.findViewById(R.id.rentalStatusPill);
        if (pill == null) {
            return;
        }
        if (text == null) {
            pill.setVisibility(View.GONE);
            return;
        }
        pill.setText(text);
        pill.setContentDescription(text);
        Drawable dot = statusDot(activity, online);
        pill.setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null);
        pill.setVisibility(View.VISIBLE);
    }

    public static Drawable statusDot(Context context, boolean online) {
        return statusDot(context, online ? R.color.rental_online : R.color.rental_offline);
    }

    public static Drawable statusDot(Context context, int colorRes) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        int size = Math.round(12 * context.getResources().getDisplayMetrics().density);
        dot.setSize(size, size);
        dot.setColor(context.getResources().getColor(colorRes));
        return dot;
    }

    /**
     * Sets the controller hint bar. A null secondary label hides the secondary hint.
     */
    public static void setHints(View root, CharSequence browse, String primaryGlyph, CharSequence primary,
                                String secondaryGlyph, CharSequence secondary) {
        if (root == null) {
            return;
        }
        TextView b = root.findViewById(R.id.rentalHintBrowse);
        TextView pg = root.findViewById(R.id.rentalHintPrimaryGlyph);
        TextView p = root.findViewById(R.id.rentalHintPrimary);
        TextView sg = root.findViewById(R.id.rentalHintSecondaryGlyph);
        TextView s = root.findViewById(R.id.rentalHintSecondary);
        View sd = root.findViewById(R.id.rentalHintSecondaryDivider);
        if (b != null) b.setText(browse);
        if (pg != null) pg.setText(primaryGlyph);
        if (p != null) p.setText(primary);
        int secVis = secondary == null ? View.GONE : View.VISIBLE;
        if (sg != null) { sg.setText(secondaryGlyph); sg.setVisibility(secVis); }
        if (s != null) { s.setText(secondary); s.setVisibility(secVis); }
        if (sd != null) sd.setVisibility(secVis);
    }

    /** The screen this launcher is showing on: built-in tablet, a TV, or XR glasses. */
    public static LegionScreen.Type displayType(Activity activity) {
        try {
            return LegionScreen.classify(LegionScreen.resolveDisplay(activity, activity.getIntent(), Game.EXTRA_DISPLAY_ID));
        } catch (RuntimeException e) {
            return LegionScreen.Type.TABLET;
        }
    }

    public static String displayLabel(Activity activity) {
        switch (displayType(activity)) {
            case TV:
                return activity.getString(R.string.rental_display_tv);
            case GLASSES:
                return activity.getString(R.string.rental_display_glasses);
            default:
                return activity.getString(R.string.rental_display_tablet);
        }
    }

    /**
     * "TV profile" when an Artemis profile exists for the current screen (that is the profile the
     * stream will switch to), otherwise the manually chosen profile, otherwise null.
     */
    public static String profileLabel(Activity activity) {
        ProfilesManager pm = ProfilesManager.getInstance();
        LegionScreen.Type type = displayType(activity);
        try {
            if (pm.findByName(type.profileName) != null) {
                return activity.getString(R.string.rental_profile_suffix, type.profileName);
            }
        } catch (RuntimeException ignored) {
        }
        String active = pm.getActiveName();
        if (active != null && !active.isEmpty()) {
            return activity.getString(R.string.rental_profile_suffix, active);
        }
        return null;
    }

    public static boolean isPortrait(Context context) {
        return context.getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    public static int dp(Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }
}
