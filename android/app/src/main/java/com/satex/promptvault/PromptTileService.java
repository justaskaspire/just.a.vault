package com.satex.promptvault;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

public class PromptTileService extends TileService {

    /**
     * onStartListening runs on the system UI thread every time the shade is
     * pulled down. It must never touch SQLite: the old code called
     * PromptStore.getPersonalCount() here, which opened the database and ran a
     * COUNT(*) on the UI thread. We now read an in-memory cached value and
     * refresh it asynchronously.
     */
    @Override
    public void onStartListening() {
        super.onStartListening();
        try {
            Tile tile = getQsTile();
            if (tile != null) {
                tile.setLabel("PromptVault");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    String subtitle = "Copy prompt";
                    if (!isLocked()) {
                        int savedCount = PromptStore.getInstance(this).getPersonalCountCached();
                        if (savedCount > 0) subtitle = savedCount + " saved";
                    }
                    tile.setSubtitle(subtitle);
                }
                tile.setState(Tile.STATE_ACTIVE);
                tile.updateTile();
            }
        } catch (Throwable t) {
            PromptStore.saveLastError(this, "PromptTileService.onStartListening", t);
        }

        // Warm the database and the cached counts off the main thread so the
        // next tap has nothing left to initialise.
        try {
            PromptStore.getInstance(this).warmUpAsync();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onClick() {
        super.onClick();
        try {
            if (isLocked()) {
                unlockAndRun(this::launchPicker);
            } else {
                launchPicker();
            }
        } catch (Throwable t) {
            handleLaunchError("PromptTileService.onClick", t);
        }
    }

    @SuppressWarnings("deprecation")
    private void launchPicker() {
        try {
            Context app = getApplicationContext();
            if (app == null) app = this;
            Intent intent = new Intent(app, PromptPickerActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                PendingIntent pendingIntent = PendingIntent.getActivity(
                        app,
                        0,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                );
                startActivityAndCollapse(pendingIntent);
            } else {
                startActivityAndCollapse(intent);
            }
        } catch (Throwable t) {
            handleLaunchError("PromptTileService.launchPicker", t);
        }
    }

    private void handleLaunchError(String source, Throwable t) {
        PromptStore.saveLastError(this, source, t);
        try {
            Toast.makeText(
                    getApplicationContext() != null ? getApplicationContext() : this,
                    "Tile error: " + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG
            ).show();
        } catch (Throwable ignored) {
        }
    }
}
