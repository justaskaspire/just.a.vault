package com.satex.promptvault;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

public class PromptTileService extends TileService {
    private volatile boolean listening;

    @Override
    public void onStartListening() {
        super.onStartListening();
        listening = true;

        // First paint uses memory only. Never open SQLite from the System UI thread.
        refreshTile();

        // Refresh the subtitle once the database and cached count are ready.
        try {
            PromptStore.warmUpForTile(this, () -> {
                if (listening) refreshTile();
            });
        } catch (Throwable t) {
            PromptStore.saveLastError(this, "PromptTileService.warmUp", t);
        }
    }

    @Override
    public void onStopListening() {
        listening = false;
        super.onStopListening();
    }

    private void refreshTile() {
        try {
            Tile tile = getQsTile();
            if (tile == null) return;

            tile.setLabel("just.a.vault");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                String subtitle = isLocked() ? "Unlock to copy" : "Copy a prompt";
                if (!isLocked()) {
                    PromptStore store = PromptStore.getExistingInstance();
                    int savedCount = store == null ? -1 : store.getPersonalCountCached();
                    if (savedCount > 0) subtitle = savedCount + " saved · Tap to open";
                }
                tile.setSubtitle(subtitle);
            }
            tile.setState(Tile.STATE_ACTIVE);
            tile.updateTile();
        } catch (Throwable t) {
            PromptStore.saveLastError(this, "PromptTileService.refreshTile", t);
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
                    "Could not open just.a.vault",
                    Toast.LENGTH_LONG
            ).show();
        } catch (Throwable ignored) {
        }
    }
}
