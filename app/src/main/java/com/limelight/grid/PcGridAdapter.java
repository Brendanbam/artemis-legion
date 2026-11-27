package com.limelight.grid;

import android.content.Context;
import android.view.View;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.TextView;

import com.limelight.PcView;
import com.limelight.R;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.preferences.PreferenceConfiguration;

import java.util.Collections;
import java.util.Comparator;

public class PcGridAdapter extends GenericGridAdapter<PcView.ComputerObject> {

    public PcGridAdapter(Context context, PreferenceConfiguration prefs) {
        super(context, getLayoutIdForPreferences(prefs));
    }

    private static int getLayoutIdForPreferences(PreferenceConfiguration prefs) {
        return R.layout.pc_grid_item;
    }

    public void updateLayoutWithPreferences(Context context, PreferenceConfiguration prefs) {
        // This will trigger the view to reload with the new layout
        setLayoutId(getLayoutIdForPreferences(prefs));
    }

    public void addComputer(PcView.ComputerObject computer) {
        itemList.add(computer);
        sortList();
    }

    private void sortList() {
        Collections.sort(itemList, new Comparator<PcView.ComputerObject>() {
            @Override
            public int compare(PcView.ComputerObject lhs, PcView.ComputerObject rhs) {
                return lhs.details.name.toLowerCase().compareTo(rhs.details.name.toLowerCase());
            }
        });
    }

    public boolean removeComputer(PcView.ComputerObject computer) {
        return itemList.remove(computer);
    }

    @Override
    public void populateView(View parentView, ImageView imgView, RelativeLayout gridMask, ProgressBar prgView, TextView txtView, ImageView overlayView, PcView.ComputerObject obj) {
        // Friday Night Rentals: an equipment card per host, showing its real name and state
        imgView.setImageResource(R.drawable.rental_pc_sketch);
        boolean online = obj.details.state == ComputerDetails.State.ONLINE;
        imgView.setAlpha(online ? 1.0f : 0.45f);

        prgView.setVisibility(obj.details.state == ComputerDetails.State.UNKNOWN ? View.VISIBLE : View.INVISIBLE);

        txtView.setText(obj.details.name);
        txtView.setAlpha(online ? 1.0f : 0.7f);

        String status;
        if (obj.details.state == ComputerDetails.State.UNKNOWN) {
            status = context.getString(R.string.rental_pc_checking);
        } else if (!online) {
            status = context.getString(R.string.rental_pc_offline);
        } else if (obj.details.pairState == PairingManager.PairState.NOT_PAIRED) {
            status = context.getString(R.string.rental_pc_locked);
        } else if (obj.details.runningGameId != 0) {
            status = context.getString(R.string.rental_pc_in_game);
        } else {
            status = context.getString(R.string.rental_pc_online);
        }

        TextView statusView = parentView.findViewById(R.id.rentalPcStatus);
        if (statusView != null) {
            statusView.setText(status);
            int dotColor = !online ? R.color.rental_offline
                    : obj.details.pairState == PairingManager.PairState.NOT_PAIRED ? R.color.rental_amber
                    : R.color.rental_online;
            statusView.setCompoundDrawablesWithIntrinsicBounds(
                    com.limelight.rentals.RentalUi.statusDot(context, dotColor), null, null, null);
        }
        parentView.setContentDescription(context.getString(R.string.rental_pc_card_desc, obj.details.name, status));

        // The status line (with its coloured dot) already says offline / not paired,
        // so no icon is stamped over the sketch.
        overlayView.setVisibility(View.GONE);
    }
}
