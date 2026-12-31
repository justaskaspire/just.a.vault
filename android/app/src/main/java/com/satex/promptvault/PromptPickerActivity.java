package com.satex.promptvault;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PromptPickerActivity extends Activity {
    private static final int COMMUNITY_SEARCH_LIMIT = 50;

    /**
     * All SQLite work runs here. The old picker called the store synchronously
     * from onCreate/onResume on the main thread, so the first frame could not be
     * drawn until the database opened, the community pack was checked and the
     * list was queried — the bulk of the ~4 second delay.
     */
    private static final ExecutorService DB_EXECUTOR = Executors.newSingleThreadExecutor();

    private PromptStore store;
    private LinearLayout listContainer;
    private EditText searchInput;
    private TextView tabVault;
    private TextView tabCommunity;
    private TextView statusLabel;
    private TextView emptyLabel;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingSearch;
    private boolean showingCommunity = false;
    private boolean dark;
    private int background, surface, surfaceAlt, softAccent, text, muted, accent, border;

    /** Guards against a stale background result landing after a newer request. */
    private int renderToken = 0;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            store = PromptStore.getInstance(this);
            dark = "dark".equals(PromptStore.getSavedTheme(this));
            configureColors();
            buildScreen();
            configureSystemBars();

            // Paint the shell immediately: tabs and an empty list are already
            // on screen before any database call happens.
            styleTabs();
            statusLabel.setText("Loading…");

            // Then load data off the main thread.
            loadInitialData();
        } catch (Throwable t) {
            PromptStore.saveLastError(this, "PromptPickerActivity.onCreate", t);
            showFatalErrorScreen(t);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (store == null || listContainer == null || tabVault == null || tabCommunity == null) return;
        try {
            if (showingCommunity) {
                renderCurrentList();
            } else {
                refreshCountsAsync();
            }
        } catch (Throwable t) {
            PromptStore.saveLastError(this, "PromptPickerActivity.onResume", t);
        }
    }

    @Override
    protected void onDestroy() {
        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        super.onDestroy();
    }

    private void loadInitialData() {
        DB_EXECUTOR.execute(() -> {
            try {
                store.ensureCommunitySeededSync();
            } catch (Throwable ignored) {
            }
            final int personal = store.getPersonalCount();
            final int community = store.getCommunityCount();
            final boolean ready = store.isCommunityReady();
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                try {
                    applyCounts(personal, community, ready);
                    renderCurrentList();
                } catch (Throwable t) {
                    PromptStore.saveLastError(this, "PromptPickerActivity.loadInitialData", t);
                }
            });
        });
    }

    private void refreshCountsAsync() {
        DB_EXECUTOR.execute(() -> {
            final int personal = store.getPersonalCount();
            final int community = store.getCommunityCount();
            final boolean ready = store.isCommunityReady();
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                applyCounts(personal, community, ready);
            });
        });
    }

    private void applyCounts(int personal, int community, boolean ready) {
        tabVault.setText("My Vault (" + personal + ")");
        tabCommunity.setText(community > 0 ? "Community (" + community + ")" : "Community");
        styleTabs();
    }

    private void showFatalErrorScreen(Throwable t) {
        StringBuilder sb = new StringBuilder();
        sb.append(t.getClass().getName());
        if (t.getMessage() != null && !t.getMessage().isEmpty()) {
            sb.append(": ").append(t.getMessage());
        }
        sb.append("\n\n");
        StackTraceElement[] frames = t.getStackTrace();
        int max = Math.min(frames.length, 15);
        for (int i = 0; i < max; i++) {
            sb.append("at ").append(frames[i]).append('\n');
        }
        String details = sb.toString();

        LinearLayout errRoot = new LinearLayout(this);
        errRoot.setOrientation(LinearLayout.VERTICAL);
        errRoot.setBackgroundColor(Color.parseColor("#080d18"));
        errRoot.setPadding(dp(20), dp(48), dp(20), dp(24));

        TextView heading = new TextView(this);
        heading.setText("just.a.vault could not open");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(22);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        errRoot.addView(heading);

        ScrollView scroller = new ScrollView(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 1);
        sp.topMargin = dp(12);
        sp.bottomMargin = dp(12);
        TextView body = new TextView(this);
        body.setText("The quick copy window could not start. Your saved prompts remain on this device. Open just.a.vault and try again.\n\nIf the problem continues, copy the diagnostics below.");
        body.setTextColor(Color.parseColor("#f4f3ef"));
        body.setTextSize(14);
        body.setTypeface(Typeface.DEFAULT);
        scroller.addView(body);
        errRoot.addView(scroller, sp);

        TextView copyBtn = new TextView(this);
        copyBtn.setText("Copy diagnostics & close");
        copyBtn.setGravity(Gravity.CENTER);
        copyBtn.setTextColor(Color.parseColor("#101827"));
        copyBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        copyBtn.setMinHeight(dp(48));
        copyBtn.setBackground(roundRect(Color.parseColor("#d6b77a"), Color.parseColor("#d6b77a"), 16));
        copyBtn.setOnClickListener(v -> {
            PromptStore.copyToClipboard(this, details, "Error copied");
            finish();
        });
        errRoot.addView(copyBtn, new LinearLayout.LayoutParams(-1, -2));

        setContentView(errRoot);
    }

    private void configureColors() {
        background = Color.parseColor(dark ? "#080d18" : "#f4f5f8");
        surface = Color.parseColor(dark ? "#101827" : "#ffffff");
        surfaceAlt = Color.parseColor(dark ? "#172235" : "#edf0f5");
        softAccent = Color.parseColor(dark ? "#332b1d" : "#f3ebd9");
        text = Color.parseColor(dark ? "#f4f3ef" : "#182235");
        muted = Color.parseColor(dark ? "#a5adbc" : "#5e6a7d");
        accent = Color.parseColor(dark ? "#d6b77a" : "#94723b");
        border = Color.parseColor(dark ? "#29364b" : "#dce2eb");
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        try {
            Window window = getWindow();
            if (window == null) return;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                window.setStatusBarColor(background);
                window.setNavigationBarColor(background);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
                }
            } else {
                View decor = window.getDecorView();
                int flags = decor.getSystemUiVisibility();
                if (dark) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                } else {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    }
                }
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
        }
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(background);

        int baseH = dp(18);
        int baseTop = dp(14);
        int baseBottom = dp(12);
        root.setPadding(baseH, baseTop, baseH, baseBottom);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                top = bars.top;
                bottom = bars.bottom;
                left = bars.left;
                right = bars.right;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
            }
            view.setPadding(baseH + left, baseTop + top, baseH + right, baseBottom + bottom);
            return insets;
        });

        // Header row
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("just.a.vault");
        title.setTextColor(text);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setLetterSpacing(-0.02f);
        titleWrap.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Tap to copy · Hold to preview");
        subtitle.setTextColor(muted);
        subtitle.setTextSize(12);
        titleWrap.addView(subtitle);

        header.addView(titleWrap, new LinearLayout.LayoutParams(0, -2, 1));

        TextView openAppBtn = new TextView(this);
        openAppBtn.setText("Open app");
        openAppBtn.setTextColor(accent);
        openAppBtn.setTextSize(12);
        openAppBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        openAppBtn.setGravity(Gravity.CENTER);
        openAppBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        openAppBtn.setBackground(roundRect(softAccent, softAccent, 12));
        openAppBtn.setOnClickListener(v -> {
            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(intent);
            finish();
        });
        header.addView(openAppBtn);

        root.addView(header);

        // Tab switcher
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tabsParams = new LinearLayout.LayoutParams(-1, -2);
        tabsParams.topMargin = dp(16);
        tabsParams.bottomMargin = dp(12);

        tabVault = makeTabButton("My Vault", () -> {
            if (!showingCommunity) return;
            showingCommunity = false;
            searchInput.setHint("Search your saved prompts");
            styleTabs();
            renderCurrentList();
        });
        LinearLayout.LayoutParams t1Params = new LinearLayout.LayoutParams(0, dp(48), 1);
        t1Params.rightMargin = dp(6);
        tabs.addView(tabVault, t1Params);

        tabCommunity = makeTabButton("Community", () -> {
            if (showingCommunity) return;
            showingCommunity = true;
            searchInput.setHint("Search 3,259 community prompts");
            styleTabs();
            renderCurrentList();
        });
        LinearLayout.LayoutParams t2Params = new LinearLayout.LayoutParams(0, dp(48), 1);
        t2Params.leftMargin = dp(6);
        tabs.addView(tabCommunity, t2Params);

        root.addView(tabs, tabsParams);

        // Search input
        searchInput = new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(15);
        searchInput.setHint("Search your saved prompts");
        searchInput.setHintTextColor(muted);
        searchInput.setTextColor(text);
        searchInput.setPadding(dp(16), 0, dp(16), 0);
        searchInput.setBackground(roundRect(surface, border, 14));
        root.addView(searchInput, new LinearLayout.LayoutParams(-1, dp(52)));

        statusLabel = new TextView(this);
        statusLabel.setTextColor(muted);
        statusLabel.setTextSize(12);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2);
        statusParams.topMargin = dp(12);
        statusParams.bottomMargin = dp(6);
        root.addView(statusLabel, statusParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(-1, 0, 1);
        root.addView(scroll, scrollParams);

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable e) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
                if (!showingCommunity) {
                    renderCurrentList();
                } else {
                    pendingSearch = PromptPickerActivity.this::renderCurrentList;
                    handler.postDelayed(pendingSearch, 120);
                }
            }
        });

        setContentView(root);
    }

    private TextView makeTabButton(String label, Runnable onClick) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setGravity(Gravity.CENTER);
        btn.setTextSize(14);
        btn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void styleTabs() {
        styleTab(tabVault, !showingCommunity);
        styleTab(tabCommunity, showingCommunity);
    }

    private void styleTab(TextView tab, boolean active) {
        tab.setTextColor(active ? (dark ? Color.parseColor("#101827") : Color.WHITE) : muted);
        tab.setBackground(roundRect(active ? accent : surface, active ? accent : border, 12));
    }

    private void renderCurrentList() {
        final int token = ++renderToken;
        final String query = searchInput.getText() == null ? "" : searchInput.getText().toString();
        final boolean community = showingCommunity;

        // Keep every SQLite access off the main thread, including the
        // community-pack readiness check. The old pre-check below ran before
        // the executor and could still block the first frame while SQLite opened.
        DB_EXECUTOR.execute(() -> {
            if (community && !store.isCommunityReady()) {
                handler.post(() -> {
                    if (isFinishing() || isDestroyed() || token != renderToken) return;
                    statusLabel.setText("Preparing offline community pack…");
                    listContainer.removeAllViews();
                    addEmptyMessage("Indexing 3,259 community prompts for instant offline search. One moment…");
                });
                return;
            }

            final List<PromptStore.PickerItem> items = community
                    ? store.searchCommunityForPicker(query, COMMUNITY_SEARCH_LIMIT)
                    : store.searchPersonalForPicker(query);
            final int total = community ? store.getCommunityCount() : 0;
            final int personalCount = community ? 0 : store.getPersonalCount();

            handler.post(() -> {
                if (isFinishing() || isDestroyed() || token != renderToken) return;
                try {
                    applyList(items, query, community, total, personalCount);
                } catch (Throwable t) {
                    PromptStore.saveLastError(this, "PromptPickerActivity.applyList", t);
                }
            });
        });
    }

    private void applyList(List<PromptStore.PickerItem> items, String query,
                           boolean community, int total, int personalCount) {
        listContainer.removeAllViews();

        if (community) {
            statusLabel.setText(query.trim().isEmpty()
                    ? "Showing first " + items.size() + " of " + total + " · type to search all"
                    : "Showing " + items.size() + (items.size() >= COMMUNITY_SEARCH_LIMIT ? " top" : "") + " matches");
        } else {
            statusLabel.setText(items.size() + (items.size() == 1 ? " prompt" : " prompts"));
        }

        if (items.isEmpty()) {
            if (community) {
                addEmptyMessage("No community prompts match your search.");
            } else if (personalCount == 0) {
                addEmptyMessage("No saved prompts yet. Tap Community to copy or save prompts, or tap Open app to create one.");
            } else {
                addEmptyMessage("No saved prompts match your search.");
            }
            return;
        }

        for (final PromptStore.PickerItem item : items) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(17), dp(15), dp(17), dp(15));
            card.setBackground(roundRect(surface, border, 18));
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> copyAndFinish(item));
            card.setOnLongClickListener(v -> {
                showPreviewDialog(item);
                return true;
            });

            LinearLayout topRow = new LinearLayout(this);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView name = new TextView(this);
            String prefix = (!item.isCommunity && item.favorite) ? "★  " : "";
            name.setText(prefix + item.title);
            name.setTextColor(text);
            name.setTextSize(14);
            name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            name.setMaxLines(1);
            name.setEllipsize(TextUtils.TruncateAt.END);
            topRow.addView(name, new LinearLayout.LayoutParams(0, -2, 1));

            if (item.isCommunity && item.alreadySaved) {
                TextView badge = new TextView(this);
                badge.setText("Saved");
                badge.setTextColor(accent);
                badge.setTextSize(10);
                badge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                badge.setPadding(dp(8), dp(3), dp(8), dp(3));
                badge.setBackground(roundRect(softAccent, softAccent, 8));
                topRow.addView(badge);
            }
            card.addView(topRow);

            TextView detail = new TextView(this);
            detail.setText(item.subtitle);
            detail.setTextColor(muted);
            detail.setTextSize(12);
            detail.setMaxLines(2);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams detailParams = new LinearLayout.LayoutParams(-1, -2);
            detailParams.topMargin = dp(6);
            card.addView(detail, detailParams);

            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
            cardParams.bottomMargin = dp(10);
            listContainer.addView(card, cardParams);
        }
    }

    private void addEmptyMessage(String message) {
        TextView empty = new TextView(this);
        empty.setText(message);
        empty.setTextColor(muted);
        empty.setTextSize(14);
        empty.setPadding(dp(8), dp(28), dp(8), dp(28));
        empty.setGravity(Gravity.CENTER);
        listContainer.addView(empty);
    }

    private void copyAndFinish(PromptStore.PickerItem item) {
        PromptStore.copyToClipboard(this, item.content, "Copied: " + item.title);
        finish();
    }

    private void showPreviewDialog(PromptStore.PickerItem item) {
        String shownContent = item.content.length() > 8000
                ? item.content.substring(0, 8000) + "\n\n…(truncated in preview; full prompt will be copied)"
                : item.content;

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(item.title)
                .setMessage(shownContent)
                .setPositiveButton("Copy & Close", (d, w) -> copyAndFinish(item))
                .setNegativeButton("Close", null);

        if (item.isCommunity && !item.alreadySaved) {
            builder.setNeutralButton("Save to Vault", (d, w) -> {
                PromptStore.ImportResult res = store.importCommunityIds(
                        Collections.singletonList(item.communityId));
                Toast.makeText(this, res.added > 0 ? "Saved to My Vault" : "Already in My Vault",
                        Toast.LENGTH_SHORT).show();
                refreshCountsAsync();
                renderCurrentList();
            });
        }
        builder.show();
    }

    private GradientDrawable roundRect(int color, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        drawable.setStroke(dp(1), stroke);
        return drawable;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
