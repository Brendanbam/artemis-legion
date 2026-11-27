package com.limelight;

import java.io.IOException;
import java.io.StringReader;
import java.util.HashSet;
import java.util.List;

import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.limelight.computers.ComputerManagerListener;
import com.limelight.computers.ComputerManagerService;
import com.limelight.grid.AppGridAdapter;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.profiles.ProfilesManager;
import com.limelight.rentals.RentalShelfAdapter;
import com.limelight.rentals.RentalShelfView;
import com.limelight.rentals.RentalUi;
import com.limelight.ui.AdapterFragment;
import com.limelight.ui.AdapterFragmentCallbacks;
import com.limelight.utils.CacheHelper;
import com.limelight.utils.Dialog;
import com.limelight.utils.ServerHelper;
import com.limelight.utils.ShortcutHelper;
import com.limelight.utils.SpinnerDialog;
import com.limelight.utils.UiHelper;

import android.app.Activity;
import android.app.Service;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.view.ContextMenu;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ContextMenu.ContextMenuInfo;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.AdapterView.OnItemClickListener;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.AdapterView.AdapterContextMenuInfo;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import org.xmlpull.v1.XmlPullParserException;

public class AppView extends AppCompatActivity implements RentalShelfAdapter.Listener {
    private AppGridAdapter appGridAdapter;
    private String uuidString;
    private ShortcutHelper shortcutHelper;

    private ComputerDetails computer;
    private ComputerManagerService.ApplistPoller poller;
    private SpinnerDialog blockingLoadSpinner;
    private String lastRawApplist;
    private int lastRunningAppId;
    private boolean suspendGridUpdates;
    private boolean inForeground;
    private boolean showHiddenApps;
    private HashSet<Integer> hiddenAppIds = new HashSet<>();

    private PreferenceConfiguration prefConfig;

    private final static int START_OR_RESUME_ID = 1;
    private final static int QUIT_ID = 2;
    private final static int START_WITH_QUIT = 4;
    private final static int VIEW_DETAILS_ID = 5;
    private final static int CREATE_SHORTCUT_ID = 6;
    private final static int EXPORT_LAUNCHER_FILE_ID = 7;
    private final static int HIDE_APP_ID = 8;
    private final static int START_WITH_VDISPLAY = 20;
    private final static int START_WITH_QUIT_VDISPLAY = 21;

    public final static String HIDDEN_APPS_PREF_FILENAME = "HiddenApps";

    public final static String NAME_EXTRA = "Name";
    public final static String UUID_EXTRA = "UUID";
    public final static String NEW_PAIR_EXTRA = "NewPair";
    public final static String SHOW_HIDDEN_APPS_EXTRA = "ShowHiddenApps";

    private ComputerManagerService.ComputerManagerBinder managerBinder;
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        public void onServiceConnected(ComponentName className, IBinder binder) {
            final ComputerManagerService.ComputerManagerBinder localBinder =
                    ((ComputerManagerService.ComputerManagerBinder)binder);

            // Wait in a separate thread to avoid stalling the UI
            new Thread() {
                @Override
                public void run() {
                    // Wait for the binder to be ready
                    localBinder.waitForReady();

                    // Get the computer object
                    computer = localBinder.getComputer(uuidString);
                    if (computer == null) {
                        finish();
                        return;
                    }

                    // Add a launcher shortcut for this PC (forced, since this is user interaction)
                    shortcutHelper.createAppViewShortcut(computer, true, getIntent().getBooleanExtra(NEW_PAIR_EXTRA, false));
                    shortcutHelper.reportComputerShortcutUsed(computer);

                    try {
                        appGridAdapter = new AppGridAdapter(AppView.this,
                                PreferenceConfiguration.readPreferences(AppView.this),
                                computer, localBinder.getUniqueId(),
                                showHiddenApps);
                    } catch (Exception e) {
                        e.printStackTrace();
                        finish();
                        return;
                    }

                    appGridAdapter.updateHiddenApps(hiddenAppIds, true);

                    // Now make the binder visible. We must do this after appGridAdapter
                    // is set to prevent us from reaching updateUiWithServerinfo() and
                    // touching the appGridAdapter prior to initialization.
                    managerBinder = localBinder;

                    // Load the app grid with cached data (if possible).
                    // This must be done _before_ startComputerUpdates()
                    // so the initial serverinfo response can update the running
                    // icon.
                    populateAppGridWithCache();

                    // Start updates
                    startComputerUpdates();

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing() || isChangingConfigurations()) {
                                return;
                            }

                            // Friday Night Rentals: the shelf replaces the classic app grid
                            bindShelf();
                        }
                    });
                }
            }.start();
        }

        public void onServiceDisconnected(ComponentName className) {
            managerBinder = null;
        }
    };

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);

        this.prefConfig = PreferenceConfiguration.readPreferences(this);

        // If appGridAdapter is initialized, let it know about the configuration change.
        // If not, it will pick it up when it initializes.
        if (appGridAdapter != null) {
            // Update the app grid adapter (recreates the art loader for the new density)
            appGridAdapter.updateLayoutWithPreferences(this, this.prefConfig);
        }
        applyShelfOrientation();
        refreshTicket();
        if (shelf != null) {
            // Re-centre the selected case once the shelf has its new size
            shelf.post(() -> {
                if (shelfAdapter != null) {
                    shelf.centerOn(shelfAdapter.getSelectedPosition(), false);
                }
            });
        }
    }

    private void startComputerUpdates() {
        // Don't start polling if we're not bound or in the foreground
        if (managerBinder == null || !inForeground) {
            return;
        }

        managerBinder.startPolling(new ComputerManagerListener() {
            @Override
            public void notifyComputerUpdated(final ComputerDetails details) {
                // Do nothing if updates are suspended
                if (suspendGridUpdates) {
                    return;
                }

                // Don't care about other computers
                if (!details.uuid.equalsIgnoreCase(uuidString)) {
                    return;
                }

                if (details.state == ComputerDetails.State.OFFLINE) {
                    // The PC is unreachable now
                    AppView.this.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            // Display a toast to the user and quit the activity
                            Toast.makeText(AppView.this, R.string.lost_connection, Toast.LENGTH_SHORT).show();
                            finish();
                        }
                    });

                    return;
                }

                // Close immediately if the PC is no longer paired
                if (details.state == ComputerDetails.State.ONLINE && details.pairState != PairingManager.PairState.PAIRED) {
                    AppView.this.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            // Disable shortcuts referencing this PC for now
                            shortcutHelper.disableComputerShortcut(details,
                                    getResources().getString(R.string.scut_not_paired));

                            // Display a toast to the user and quit the activity
                            Toast.makeText(AppView.this, R.string.scut_not_paired, Toast.LENGTH_SHORT).show();
                            finish();
                        }
                    });

                    return;
                }

                // App list is the same or empty
                if (details.rawAppList == null || details.rawAppList.equals(lastRawApplist)) {

                    // Let's check if the running app ID changed
                    if (details.runningGameId != lastRunningAppId) {
                        // Update the currently running game using the app ID
                        lastRunningAppId = details.runningGameId;
                        updateUiWithServerinfo(details);
                    }

                    return;
                }

                lastRunningAppId = details.runningGameId;
                lastRawApplist = details.rawAppList;

                try {
                    updateUiWithAppList(NvHTTP.getAppListByReader(new StringReader(details.rawAppList)));
                    updateUiWithServerinfo(details);

                    if (blockingLoadSpinner != null) {
                        blockingLoadSpinner.dismiss();
                        blockingLoadSpinner = null;
                    }
                } catch (XmlPullParserException | IOException e) {
                    e.printStackTrace();
                }
            }
        });

        if (poller == null) {
            poller = managerBinder.createAppListPoller(computer);
        }
        poller.start();
    }

    private void stopComputerUpdates() {
        if (poller != null) {
            poller.stop();
        }

        if (managerBinder != null) {
            managerBinder.stopPolling();
        }

        if (appGridAdapter != null) {
            appGridAdapter.cancelQueuedOperations();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // Assume we're in the foreground when created to avoid a race
        // between binding to CMS and onResume()
        inForeground = true;

        shortcutHelper = new ShortcutHelper(this);

        UiHelper.setLocale(this);

        setContentView(R.layout.activity_app_view);

        // Allow floating expanded PiP overlays while browsing apps
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setShouldDockBigOverlays(false);
        }

        UiHelper.notifyNewRootView(this);

        // Setup the profiles button
        findViewById(R.id.profilesButton)
            .setOnClickListener(v -> startActivity(new Intent(this, ProfilesActivity.class)));

        showHiddenApps = getIntent().getBooleanExtra(SHOW_HIDDEN_APPS_EXTRA, false);
        uuidString = getIntent().getStringExtra(UUID_EXTRA);

        SharedPreferences hiddenAppsPrefs = getSharedPreferences(HIDDEN_APPS_PREF_FILENAME, MODE_PRIVATE);
        for (String hiddenAppIdStr : hiddenAppsPrefs.getStringSet(uuidString, new HashSet<String>())) {
            hiddenAppIds.add(Integer.parseInt(hiddenAppIdStr));
        }

        String computerName = getIntent().getStringExtra(NAME_EXTRA);
        setTitle(computerName);

        this.prefConfig = PreferenceConfiguration.readPreferences(this);

        // Restore the shelf position for this host (survives streams and relaunches)
        selectedAppId = getSharedPreferences(RENTAL_SHELF_PREF_FILENAME, MODE_PRIVATE).getInt(uuidString, -1);
        setupRentalChrome(computerName);

        // Bind to the computer manager service
        bindService(new Intent(this, ComputerManagerService.class), serviceConnection,
                Service.BIND_AUTO_CREATE);
    }

    private void updateHiddenApps(boolean hideImmediately) {
        HashSet<String> hiddenAppIdStringSet = new HashSet<>();

        for (Integer hiddenAppId : hiddenAppIds) {
            hiddenAppIdStringSet.add(hiddenAppId.toString());
        }

        getSharedPreferences(HIDDEN_APPS_PREF_FILENAME, MODE_PRIVATE)
                .edit()
                .putStringSet(uuidString, hiddenAppIdStringSet)
                .apply();

        appGridAdapter.updateHiddenApps(hiddenAppIds, hideImmediately);
    }

    private void populateAppGridWithCache() {
        try {
            // Try to load from cache
            lastRawApplist = CacheHelper.readInputStreamToString(CacheHelper.openCacheFileForInput(getCacheDir(), "applist", uuidString));
            List<NvApp> applist = NvHTTP.getAppListByReader(new StringReader(lastRawApplist));
            updateUiWithAppList(applist);
            LimeLog.info("Loaded applist from cache");
        } catch (IOException | XmlPullParserException e) {
            if (lastRawApplist != null) {
                LimeLog.warning("Saved applist corrupted: "+lastRawApplist);
                e.printStackTrace();
            }
            LimeLog.info("Loading applist from the network");
            // We'll need to load from the network
            loadAppsBlocking();
        }
    }

    private void loadAppsBlocking() {
        blockingLoadSpinner = SpinnerDialog.displayDialog(this, getResources().getString(R.string.applist_refresh_title),
                getResources().getString(R.string.applist_refresh_msg), true);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();

        SpinnerDialog.closeDialogs(this);
        Dialog.closeDialogs();

        if (managerBinder != null) {
            unbindService(serviceConnection);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();

        // Display a decoder crash notification if we've returned after a crash
        UiHelper.showDecoderCrashDialog(this);

        inForeground = true;
        startComputerUpdates();

        ExtendedFloatingActionButton profilesButton = findViewById(R.id.profilesButton);
        // User report Samsung and Xiaomi devices have this problem
        // Why just these two brands have the most problems?
        if (profilesButton == null) {
            return;
        }
        // Friday Night Rentals: always show a labelled Profiles button
        String activeProfileName = ProfilesManager.getInstance().getActiveName();
        profilesButton.setText(activeProfileName.isEmpty() ? getString(R.string.rental_profiles) : activeProfileName);
        profilesButton.extend();
    }

    @Override
    protected void onPause() {
        super.onPause();

        inForeground = false;
        stopComputerUpdates();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == ShortcutHelper.REQUEST_CODE_EXPORT_ART_FILE) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                ShortcutHelper.writeArtFileToUri(this, uri);
            } else {
                // Clear the content if the user cancelled or if there was an error before this point
                ShortcutHelper.artFileContentToExport = null;
                // Show "File export cancelled." toast only if the user explicitly cancelled.
                if (resultCode == Activity.RESULT_CANCELED) {
                    Toast.makeText(this, R.string.file_export_cancelled, Toast.LENGTH_SHORT).show();
                }
            }
        }
    }

    @Override
    public void onCreateContextMenu(ContextMenu menu, View v, ContextMenuInfo menuInfo) {
        super.onCreateContextMenu(menu, v, menuInfo);

        AppObject selectedApp = contextApp;
        if (selectedApp == null) {
            return;
        }

        menu.setHeaderTitle(selectedApp.app.getAppName());

        if (lastRunningAppId == 0) {
            if (prefConfig.useVirtualDisplay) {
                menu.add(Menu.NONE, START_OR_RESUME_ID, 1, getResources().getString(R.string.applist_menu_start_primarydisplay));
            } else {
                menu.add(Menu.NONE, START_WITH_VDISPLAY, 1, getResources().getString(R.string.applist_menu_start_vdisplay));
            }
        } else {
            if (lastRunningAppId == selectedApp.app.getAppId()) {
                menu.add(Menu.NONE, START_OR_RESUME_ID, 1, getResources().getString(R.string.applist_menu_resume));
                menu.add(Menu.NONE, QUIT_ID, 2, getResources().getString(R.string.applist_menu_quit));
            }
            else {
                if (prefConfig.useVirtualDisplay) {
                    menu.add(Menu.NONE, START_WITH_QUIT_VDISPLAY, 1, getResources().getString(R.string.applist_menu_quit_and_start));
                    menu.add(Menu.NONE, START_WITH_QUIT, 2, getResources().getString(R.string.applist_menu_quit_and_start_primarydisplay));
                } else{
                    menu.add(Menu.NONE, START_WITH_QUIT, 1, getResources().getString(R.string.applist_menu_quit_and_start));
                    menu.add(Menu.NONE, START_WITH_QUIT_VDISPLAY, 2, getResources().getString(R.string.applist_menu_quit_and_start_vdisplay));
                }
            }
        }

        // Only show the hide checkbox if this is not the currently running app or it's already hidden
        if (lastRunningAppId != selectedApp.app.getAppId() || selectedApp.isHidden) {
            MenuItem hideAppItem = menu.add(Menu.NONE, HIDE_APP_ID, 3, getResources().getString(R.string.applist_menu_hide_app));
            hideAppItem.setCheckable(true);
            hideAppItem.setChecked(selectedApp.isHidden);
        }

        menu.add(Menu.NONE, VIEW_DETAILS_ID, 4, getResources().getString(R.string.applist_menu_details));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Only add an option to create shortcut if box art is loaded
            // and when we're in grid-mode (not list-mode).
            ImageView appImageView = (contextView != null && contextView.getId() == R.id.rentalCaseBody)
                    ? contextView.findViewById(R.id.grid_image) : null;
            if (appImageView != null && appImageView.getDrawable() instanceof BitmapDrawable) {
                // We have a cover ImageView with a loaded bitmap
                BitmapDrawable drawable = (BitmapDrawable)appImageView.getDrawable();
                if (drawable != null && drawable.getBitmap() != null) {
                    // We have a bitmap loaded too
                    menu.add(Menu.NONE, CREATE_SHORTCUT_ID, 5, getResources().getString(R.string.applist_menu_scut));
                }
            }
        }

        menu.add(Menu.NONE, EXPORT_LAUNCHER_FILE_ID, 6, getResources().getString(R.string.applist_menu_export_launcher));
    }

    @Override
    public void onContextMenuClosed(Menu menu) {
    }

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        final AppObject app = contextApp;
        if (app == null) {
            return super.onContextItemSelected(item);
        }
        int itemId = item.getItemId();
        switch (itemId) {
            case START_WITH_QUIT:
            case START_WITH_QUIT_VDISPLAY: {
                boolean withVDiaplay = itemId == START_WITH_QUIT_VDISPLAY;
                if (withVDiaplay && !(computer.vDisplaySupported && computer.vDisplayDriverReady)) {
                    UiHelper.displayVdisplayConfirmationDialog(
                        AppView.this,
                        computer,
                        () -> UiHelper.displayQuitConfirmationDialog(this, new Runnable() {
                            @Override
                            public void run() {
                                ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, true);
                            }
                        }, null),
                        null
                    );
                } else {
                    // Display a confirmation dialog first
                    UiHelper.displayQuitConfirmationDialog(this, new Runnable() {
                        @Override
                        public void run() {
                            ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, withVDiaplay);
                        }
                    }, null);
                }
                return true;
            }

            case START_OR_RESUME_ID:
            case START_WITH_VDISPLAY: {
                boolean withVDiaplay = itemId == START_WITH_VDISPLAY;
                if (withVDiaplay && !(computer.vDisplaySupported && computer.vDisplayDriverReady)) {
                    UiHelper.displayVdisplayConfirmationDialog(
                            AppView.this,
                            computer,
                            () -> ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, true),
                            null
                    );
                } else {
                    // Resume is the same as start for us
                    ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, withVDiaplay);
                }
                return true;
            }

            case QUIT_ID: {
                // Display a confirmation dialog first
                UiHelper.displayQuitConfirmationDialog(this, new Runnable() {
                    @Override
                    public void run() {
                        suspendGridUpdates = true;
                        ServerHelper.doQuit(AppView.this, computer,
                                app.app, managerBinder, new Runnable() {
                                    @Override
                                    public void run() {
                                        // Trigger a poll immediately
                                        suspendGridUpdates = false;
                                        if (poller != null) {
                                            poller.pollNow();
                                        }
                                    }
                                });
                    }
                }, null);
                return true;
            }

            case VIEW_DETAILS_ID: {
                Dialog.displayDialog(AppView.this, getResources().getString(R.string.title_details), app.app.toString(), false);
                return true;
            }

            case HIDE_APP_ID: {
                if (item.isChecked()) {
                    // Transitioning hidden to shown
                    hiddenAppIds.remove(app.app.getAppId());
                } else {
                    // Transitioning shown to hidden
                    hiddenAppIds.add(app.app.getAppId());
                }
                updateHiddenApps(false);
                return true;
            }

            case CREATE_SHORTCUT_ID: {
                ImageView appImageView = contextView.findViewById(R.id.grid_image);
                Bitmap appBits = ((BitmapDrawable) appImageView.getDrawable()).getBitmap();
                if (!shortcutHelper.createPinnedGameShortcut(computer, app.app, appBits)) {
                    Toast.makeText(AppView.this, getResources().getString(R.string.unable_to_pin_shortcut), Toast.LENGTH_LONG).show();
                }
                return true;
            }

            case EXPORT_LAUNCHER_FILE_ID: {
                if (app.app.getAppUUID() == null || (app.app.getAppUUID() != null && app.app.getAppUUID().isEmpty())) {
                    UiHelper.displayConfirmationDialog(
                            AppView.this,
                            getResources().getString(R.string.title_export_sunshine_launcher_file),
                            getResources().getString(R.string.message_export_sunshine_launcher_file),
                            getResources().getString(R.string.proceed),
                            getResources().getString(R.string.cancel),
                            () -> shortcutHelper.exportLauncherFile(computer, app.app),
                            null
                    );
                } else {
                    shortcutHelper.exportLauncherFile(computer, app.app);
                }
                return true;
            }

            default: {
                return super.onContextItemSelected(item);
            }
        }
    }

    private void updateUiWithServerinfo(final ComputerDetails details) {
        AppView.this.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                boolean updated = false;

                    // Look through our current app list to tag the running app
                for (int i = 0; i < appGridAdapter.getCount(); i++) {
                    AppObject existingApp = (AppObject) appGridAdapter.getItem(i);

                    // There can only be one or zero apps running.
                    if (existingApp.isRunning &&
                            existingApp.app.getAppId() == details.runningGameId) {
                        // This app was running and still is, so we're done now
                        return;
                    }
                    else if (existingApp.app.getAppId() == details.runningGameId) {
                        // This app wasn't running but now is
                        existingApp.isRunning = true;
                        updated = true;
                    }
                    else if (existingApp.isRunning) {
                        // This app was running but now isn't
                        existingApp.isRunning = false;
                        updated = true;
                    }
                    else {
                        // This app wasn't running and still isn't
                    }
                }

                if (updated) {
                    appGridAdapter.notifyDataSetChanged();
                }
            }
        });
    }

    private void updateUiWithAppList(final List<NvApp> appList) {
        AppView.this.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                boolean updated = false;

                // First handle app updates and additions
                for (NvApp app : appList) {
                    boolean foundExistingApp = false;

                    // Try to update an existing app in the list first
                    for (int i = 0; i < appGridAdapter.getCount(); i++) {
                        AppObject existingApp = (AppObject) appGridAdapter.getItem(i);
                        if (existingApp.app.getAppId() == app.getAppId()) {
                            // Found the app; update its properties
                            if (!existingApp.app.getAppName().equals(app.getAppName())) {
                                existingApp.app.setAppName(app.getAppName());
                                updated = true;
                            }

                            foundExistingApp = true;
                            break;
                        }
                    }

                    if (!foundExistingApp) {
                        // This app must be new
                        appGridAdapter.addApp(new AppObject(app));

                        // We could have a leftover shortcut from last time this PC was paired
                        // or if this app was removed then added again. Enable those shortcuts
                        // again if present.
                        shortcutHelper.enableAppShortcut(computer, app);

                        updated = true;
                    }
                }

                // Next handle app removals
                int i = 0;
                while (i < appGridAdapter.getCount()) {
                    boolean foundExistingApp = false;
                    AppObject existingApp = (AppObject) appGridAdapter.getItem(i);

                    // Check if this app is in the latest list
                    for (NvApp app : appList) {
                        if (existingApp.app.getAppId() == app.getAppId()) {
                            foundExistingApp = true;
                            break;
                        }
                    }

                    // This app was removed in the latest app list
                    if (!foundExistingApp) {
                        shortcutHelper.disableAppShortcut(computer, existingApp.app, getString(R.string.app_removed_from_pc));
                        appGridAdapter.removeApp(existingApp);
                        updated = true;

                        // Check this same index again because the item at i+1 is now at i after
                        // the removal
                        continue;
                    }

                    // Move on to the next item
                    i++;
                }

                if (updated) {
                    appGridAdapter.notifyDataSetChanged();
                }
            }
        });
    }

    // =========================================================================================
    // Friday Night Rentals shelf
    // =========================================================================================

    public final static String RENTAL_SHELF_PREF_FILENAME = "RentalShelf";

    private RentalShelfView shelf;
    private RentalShelfAdapter shelfAdapter;
    private int selectedAppId = -1;
    private boolean shelfPositioned;
    private AppObject contextApp;
    private View contextView;
    private androidx.activity.OnBackPressedCallback slipBackCallback;

    private void setupRentalChrome(String computerName) {
        RentalUi.setStatusPill(this, (computerName != null ? computerName : "") + "  •  " + RentalUi.displayLabel(this), true);
        RentalUi.setHints(findViewById(R.id.rentalHints), getString(R.string.rental_hint_browse_games),
                "A", getString(R.string.rental_play), "Y", getString(R.string.rental_hint_options));

        View play = findViewById(R.id.rentalPlayButton);
        play.setOnClickListener(v -> {
            AppObject app = selectedApp();
            if (app != null) {
                activateApp(app, shelf != null ? shelf.findCaseBody(shelfAdapter.getSelectedPosition()) : null);
            }
        });
        play.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.getAction() == KeyEvent.ACTION_DOWN) {
                return focusSelectedCase();
            }
            return false;
        });

        slipBackCallback = new androidx.activity.OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                hideSlip();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, slipBackCallback);
        findViewById(R.id.rentalSlipOverlay).setOnClickListener(v -> hideSlip());
        findViewById(R.id.rentalSlip).setClickable(true);

        applyShelfOrientation();
        refreshTicket();
    }

    /** Keeps the composition usable in portrait and on narrow windows. */
    private void applyShelfOrientation() {
        boolean portrait = RentalUi.isPortrait(this);
        int vis = portrait ? View.GONE : View.VISIBLE;
        View stamp = findViewById(R.id.rentalTicketStamp);
        if (stamp == null) {
            return;
        }
        stamp.setVisibility(vis);
        findViewById(R.id.rentalTicketStampDivider).setVisibility(vis);
        findViewById(R.id.rentalTicketHostColumn).setVisibility(vis);
        findViewById(R.id.rentalTicketHostDivider).setVisibility(vis);

        View slip = findViewById(R.id.rentalSlip);
        android.view.ViewGroup.LayoutParams lp = slip.getLayoutParams();
        int screenW = getResources().getDisplayMetrics().widthPixels;
        lp.width = Math.min(RentalUi.dp(this, 580), screenW - RentalUi.dp(this, 32));
        slip.setLayoutParams(lp);
    }

    private void bindShelf() {
        if (shelfAdapter != null || appGridAdapter == null) {
            return;
        }
        shelf = findViewById(R.id.rentalShelf);
        shelfAdapter = new RentalShelfAdapter(appGridAdapter, shelf, this);
        shelf.setAdapter(shelfAdapter);
        shelf.setOnCaseSizeChanged(() -> {
            shelfAdapter.notifyDataSetChanged();
            shelf.centerOn(shelfAdapter.getSelectedPosition(), false);
        });
        shelfAdapter.registerAdapterDataObserver(new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                onShelfDataChanged();
            }
        });
        shelf.addOnScrollListener(new androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@androidx.annotation.NonNull androidx.recyclerview.widget.RecyclerView rv, int newState) {
                // Swiping browses: when the shelf settles, the centred case becomes the selection.
                // A swipe never launches anything.
                if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE && rv.isInTouchMode()) {
                    int center = shelf.findCenterPosition();
                    if (center != androidx.recyclerview.widget.RecyclerView.NO_POSITION &&
                            center != shelfAdapter.getSelectedPosition()) {
                        selectPosition(center, false, false);
                    }
                }
            }
        });
        onShelfDataChanged();
    }

    private AppObject selectedApp() {
        return shelfAdapter == null ? null : shelfAdapter.getApp(shelfAdapter.getSelectedPosition());
    }

    private void onShelfDataChanged() {
        if (shelfAdapter == null) {
            return;
        }
        int count = shelfAdapter.getItemCount();
        findViewById(R.id.rentalEmptyLibrary).setVisibility(
                count == 0 && lastRawApplist != null && blockingLoadSpinner == null ? View.VISIBLE : View.GONE);
        if (count == 0) {
            shelfAdapter.setSelectedPosition(androidx.recyclerview.widget.RecyclerView.NO_POSITION);
            refreshTicket();
            return;
        }

        // Restore the selection by host + app ID across refreshes, streams and relaunches
        int pos = shelfAdapter.findPositionForAppId(selectedAppId);
        if (pos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
            int old = shelfAdapter.getSelectedPosition();
            pos = Math.max(0, Math.min(count - 1, old));
        }
        boolean moved = pos != shelfAdapter.getSelectedPosition();
        selectPosition(pos, moved || !shelfPositioned, false);
        shelfPositioned = true;

        View focus = getCurrentFocus();
        if (!isSlipShowing() && (focus == null || focus == shelf ||
                (moved && focus.getId() == R.id.rentalCaseBody))) {
            shelf.post(this::focusSelectedCase);
        }
    }

    private void selectPosition(int pos, boolean center, boolean smooth) {
        AppObject app = shelfAdapter.getApp(pos);
        if (app == null) {
            return;
        }
        shelfAdapter.setSelectedPosition(pos);
        if (selectedAppId != app.app.getAppId()) {
            selectedAppId = app.app.getAppId();
            getSharedPreferences(RENTAL_SHELF_PREF_FILENAME, MODE_PRIVATE)
                    .edit().putInt(uuidString, selectedAppId).apply();
        }
        if (center) {
            shelf.centerOn(pos, smooth);
        }
        refreshTicket();
    }

    private boolean focusSelectedCase() {
        if (shelf == null || shelfAdapter == null) {
            return false;
        }
        int pos = shelfAdapter.getSelectedPosition();
        View body = shelf.findCaseBody(pos);
        if (body != null) {
            return body.requestFocus();
        }
        shelf.centerOn(pos, false);
        shelf.post(() -> {
            View b = shelf.findCaseBody(pos);
            if (b != null) {
                b.requestFocus();
            }
        });
        return true;
    }

    /** Checkout ticket: selected title, host, active display and the correct Play / Resume action. */
    private void refreshTicket() {
        TextView title = findViewById(R.id.rentalTicketTitle);
        if (title == null) {
            return;
        }
        AppObject app = selectedApp();
        String hostName = computer != null ? computer.name : getIntent().getStringExtra(NAME_EXTRA);
        ((TextView) findViewById(R.id.rentalTicketHost)).setText(hostName);
        ((TextView) findViewById(R.id.rentalTicketDisplay)).setText(RentalUi.displayLabel(this));

        boolean running = app != null && lastRunningAppId != 0 && app.app.getAppId() == lastRunningAppId;
        title.setText(app != null ? app.app.getAppName() : "");
        findViewById(R.id.rentalTicketRunning).setVisibility(running ? View.VISIBLE : View.GONE);

        TextView play = findViewById(R.id.rentalPlayButton);
        play.setText(running ? R.string.rental_resume : R.string.rental_play);
        play.setEnabled(app != null);
        play.setAlpha(app != null ? 1f : 0.5f);
        if (app != null) {
            play.setContentDescription(getString(running ? R.string.rental_resume : R.string.rental_play) + " " + app.app.getAppName());
        }
        TextView hintPrimary = findViewById(R.id.rentalHintPrimary);
        if (hintPrimary != null) {
            hintPrimary.setText(running ? R.string.rental_resume : R.string.rental_play);
        }
    }

    // --- RentalShelfAdapter.Listener ---

    @Override
    public void onCaseClicked(int position, View caseBody) {
        if (caseBody.isInTouchMode()) {
            // Touch: a tap selects a case. Only the Play button launches.
            selectPosition(position, true, true);
        } else {
            // Controller A activates the focused game
            selectPosition(position, true, true);
            AppObject app = shelfAdapter.getApp(position);
            if (app != null) {
                activateApp(app, caseBody);
            }
        }
    }

    @Override
    public void onCaseOptions(int position, View caseBody) {
        selectPosition(position, true, true);
        AppObject app = shelfAdapter.getApp(position);
        if (app != null) {
            showAppOptions(app, caseBody);
        }
    }

    @Override
    public void onCaseFocused(int position, View caseBody) {
        selectPosition(position, true, true);
    }

    @Override
    public boolean onCaseStep(int position, int direction) {
        final int target = position + direction;
        if (target < 0 || target >= shelfAdapter.getItemCount()) {
            return true; // stay on the end of the shelf
        }
        View body = shelf.findCaseBody(target);
        if (body != null) {
            body.requestFocus();
        } else {
            shelf.centerOn(target, false);
            shelf.post(() -> {
                View b = shelf.findCaseBody(target);
                if (b != null) {
                    b.requestFocus();
                }
            });
        }
        return true;
    }

    /** Existing context actions (start on display, hide, details, shortcut, export...). */
    private void showAppOptions(AppObject app, View view) {
        contextApp = app;
        if (view == null && shelf != null) {
            view = shelf.findCaseBody(shelfAdapter.getSelectedPosition());
        }
        contextView = view != null ? view : shelf;
        if (contextView == null) {
            return;
        }
        registerForContextMenu(contextView);
        openContextMenu(contextView);
    }

    /** Same decisions as the classic grid's item click, with the checkout slip as the running-session choice. */
    private void activateApp(AppObject app, View view) {
        if (computer == null || managerBinder == null) {
            return;
        }
        contextApp = app;
        contextView = view;
        if (lastRunningAppId != 0) {
            if (prefConfig.resumeWithoutConfirm && lastRunningAppId == app.app.getAppId()) {
                ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, prefConfig.useVirtualDisplay);
            } else {
                showSlip(app);
            }
        } else {
            if (prefConfig.useVirtualDisplay && !(computer.vDisplaySupported && computer.vDisplayDriverReady)) {
                UiHelper.displayVdisplayConfirmationDialog(
                        AppView.this,
                        computer,
                        () -> ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, true),
                        null
                );
            } else {
                ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, prefConfig.useVirtualDisplay);
            }
        }
    }

    // --- shared start / resume / quit actions (used by the slip and the context menu) ---

    private void startWithQuit(AppObject app, boolean withVDisplay) {
        if (withVDisplay && !(computer.vDisplaySupported && computer.vDisplayDriverReady)) {
            UiHelper.displayVdisplayConfirmationDialog(
                    AppView.this,
                    computer,
                    () -> UiHelper.displayQuitConfirmationDialog(this,
                            () -> ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, true), null),
                    null
            );
        } else {
            // Display a confirmation dialog first
            UiHelper.displayQuitConfirmationDialog(this,
                    () -> ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, withVDisplay), null);
        }
    }

    private void startOrResume(AppObject app, boolean withVDisplay) {
        if (withVDisplay && !(computer.vDisplaySupported && computer.vDisplayDriverReady)) {
            UiHelper.displayVdisplayConfirmationDialog(
                    AppView.this,
                    computer,
                    () -> ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, true),
                    null
            );
        } else {
            // Resume is the same as start for us
            ServerHelper.doStart(AppView.this, app.app, computer, managerBinder, withVDisplay);
        }
    }

    private void quitApp(AppObject app) {
        // Display a confirmation dialog first (existing behaviour)
        UiHelper.displayQuitConfirmationDialog(this, () -> {
            suspendGridUpdates = true;
            ServerHelper.doQuit(AppView.this, computer, app.app, managerBinder, () -> {
                // Trigger a poll immediately
                suspendGridUpdates = false;
                if (poller != null) {
                    poller.pollNow();
                }
            });
        }, null);
    }

    // --- checkout slip ---

    private boolean isSlipShowing() {
        View overlay = findViewById(R.id.rentalSlipOverlay);
        return overlay != null && overlay.getVisibility() == View.VISIBLE;
    }

    private AppObject findRunningApp() {
        for (int i = 0; i < appGridAdapter.getCount(); i++) {
            AppObject o = (AppObject) appGridAdapter.getItem(i);
            if (o.app.getAppId() == lastRunningAppId) {
                return o;
            }
        }
        return null;
    }

    private void showSlip(final AppObject selected) {
        AppObject running = findRunningApp();
        String runningName = running != null ? running.app.getAppName() : getString(R.string.rental_a_game);
        ((TextView) findViewById(R.id.rentalSlipTitle)).setText(getString(R.string.rental_is_running, runningName));
        ((TextView) findViewById(R.id.rentalSlipHost)).setText(computer.name);

        android.widget.LinearLayout buttons = findViewById(R.id.rentalSlipButtons);
        buttons.removeAllViews();
        View first;
        if (selected.app.getAppId() == lastRunningAppId) {
            // Selected the game that is already running
            first = addSlipButton(buttons, getString(R.string.rental_resume_game), R.drawable.rental_ic_play, () -> {
                hideSlip();
                startOrResume(selected, false);
            });
            addSlipButton(buttons, getString(R.string.rental_back_to_library), R.drawable.rental_ic_back, this::hideSlip);
            addSlipButton(buttons, getString(R.string.rental_quit_game), R.drawable.rental_ic_power, () -> {
                hideSlip();
                quitApp(selected);
            });
        } else {
            // A different game is running: starting this one quits the running game (with confirmation)
            boolean vd = prefConfig.useVirtualDisplay;
            first = addSlipButton(buttons, getString(R.string.rental_quit_and_play, selected.app.getAppName()),
                    R.drawable.rental_ic_play, () -> {
                        hideSlip();
                        startWithQuit(selected, vd);
                    });
            addSlipButton(buttons, getString(vd ? R.string.applist_menu_quit_and_start_primarydisplay
                            : R.string.applist_menu_quit_and_start_vdisplay),
                    R.drawable.rental_ic_monitor, () -> {
                        hideSlip();
                        startWithQuit(selected, !vd);
                    });
            addSlipButton(buttons, getString(R.string.rental_back_to_library), R.drawable.rental_ic_back, this::hideSlip);
            addSlipButton(buttons, getString(R.string.rental_more_options), 0, () -> {
                hideSlip();
                showAppOptions(selected, contextView);
            });
        }

        View content = findViewById(R.id.rentalShelfContent);
        if (content instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) content).setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        View overlay = findViewById(R.id.rentalSlipOverlay);
        overlay.setAlpha(0f);
        overlay.setVisibility(View.VISIBLE);
        overlay.animate().alpha(1f).setDuration(150).start();
        slipBackCallback.setEnabled(true);
        first.requestFocus();
    }

    private View addSlipButton(android.widget.LinearLayout parent, String text, int iconRes, Runnable action) {
        TextView b = new TextView(this, null, 0, R.style.RentalButton_Slip);
        b.setText(text);
        b.setContentDescription(text);
        b.setFocusable(true);
        b.setClickable(true);
        int pad = RentalUi.dp(this, 18);
        b.setPadding(pad, RentalUi.dp(this, 8), pad, RentalUi.dp(this, 8));
        if (iconRes != 0) {
            b.setCompoundDrawablesWithIntrinsicBounds(iconRes, 0, 0, 0);
            b.setCompoundDrawablePadding(RentalUi.dp(this, 14));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                b.setCompoundDrawableTintList(getResources().getColorStateList(R.color.rental_slip_button_text, getTheme()));
            }
        }
        b.setOnClickListener(v -> action.run());
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = RentalUi.dp(this, 10);
        parent.addView(b, lp);
        return b;
    }

    private void hideSlip() {
        View overlay = findViewById(R.id.rentalSlipOverlay);
        if (overlay == null || overlay.getVisibility() != View.VISIBLE) {
            return;
        }
        overlay.setVisibility(View.GONE);
        slipBackCallback.setEnabled(false);
        View content = findViewById(R.id.rentalShelfContent);
        if (content instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) content).setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
            content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
        // Back to library: same shelf position, same case focused
        focusSelectedCase();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // Controller B closes the slip like Back
        if (event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B && isSlipShowing()) {
            if (event.getAction() == KeyEvent.ACTION_UP) {
                hideSlip();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    public static class AppObject {
        public final NvApp app;
        public boolean isRunning;
        public boolean isHidden;

        public AppObject(NvApp app) {
            if (app == null) {
                throw new IllegalArgumentException("app must not be null");
            }
            this.app = app;
        }

        @Override
        public String toString() {
            return app.getAppName();
        }
    }
}
