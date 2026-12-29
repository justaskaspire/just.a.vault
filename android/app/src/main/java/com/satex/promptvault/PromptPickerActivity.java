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

public class PromptPickerActivity extends Activity {
    private static final int COMMUNITY_SEARCH_LIMIT = 50;

    private PromptStore store;
    private LinearLayout listContainer;
    private EditText searchInput;
    private TextView tabVault;
    private TextView tabCommunity;
    private TextView statusLabel;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingSearch;
    private boolean showingCommunity = false;
    private boolean dark;
    private int background, surface, softAccent, text, muted, accent, border;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            store = PromptStore.getInstance(this);
            dark = "dark".equals(PromptStore.getSavedTheme(this));
            configureColors();
            buildScreen();
            configureSystemBars();
            refreshTabs();
            renderCurrentList();

            store.ensureCommunitySeededAsync(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    try {
                        refreshTabs();
                        if (showingCommunity) renderCurrentList();
                    } catch (Throwable t) {
                        PromptStore.saveLastError(this, "PromptPickerActivity.seededCallback", t);
                    }
                }
            });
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
            refreshTabs();
            if (!showingCommunity) renderCurrentList();
        } catch (Throwable t) {
            PromptStore.saveLastError(this, "PromptPickerActivity.onResume", t);
        }
    }

    @Override
    protected void onDestroy() {
        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        super.onDestroy();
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
        errRoot.setBackgroundColor(Color.parseColor("#0b1120"));
        errRoot.setPadding(dp(20), dp(48), dp(20), dp(24));

        TextView heading = new TextView(this);
        heading.setText("PromptVault Picker Error");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(20);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        errRoot.addView(heading);

        ScrollView scroller = new ScrollView(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, 0, 1);
        sp.topMargin = dp(12);
        sp.bottomMargin = dp(12);
        TextView body = new TextView(this);
        body.setText(details);
        body.setTextColor(Color.parseColor("#edf2fa"));
        body.setTextSize(12);
        body.setTypeface(Typeface.MONOSPACE);
        scroller.addView(body);
        errRoot.addView(scroller, sp);

        TextView copyBtn = new TextView(this);
        copyBtn.setText("Copy Error & Close");
        copyBtn.setGravity(Gravity.CENTER);
        copyBtn.setTextColor(Color.WHITE);
        copyBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        copyBtn.setBackgroundColor(Color.parseColor("#635bdb"));
        copyBtn.setOnClickListener(v -> {
            PromptStore.copyToClipboard(this, details, "Error copied");
            finish();
        });
        errRoot.addView(copyBtn, new LinearLayout.LayoutParams(-1, -2));

        setContentView(errRoot);
    }

    private void configureColors() {
        background = Color.parseColor(dark ? "#0b1120" : "#f6f7fb");
        surface = Color.parseColor(dark ? "#121c2d" : "#ffffff");
        softAccent = Color.parseColor(dark ? "#282747" : "#f0efff");
        text = Color.parseColor(dark ? "#edf2fa" : "#182230");
        muted = Color.parseColor(dark ? "#9aa8bd" : "#778294");
        accent = Color.parseColor(dark ? "#aaa4ff" : "#635bdb");
        border = Color.parseColor(dark ? "#26344a" : "#e8ebf1");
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
        title.setText("PromptVault");
        title.setTextColor(text);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleWrap.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Tap to copy & return · Hold to preview");
        subtitle.setTextColor(muted);
        subtitle.setTextSize(12);
        titleWrap.addView(subtitle);

        header.addView(titleWrap, new LinearLayout.LayoutParams(0, -2, 1));

        TextView openAppBtn = new TextView(this);
        openAppBtn.setText("Open app");
        openAppBtn.setTextColor(accent);
        openAppBtn.setTextSize(12);
        openAppBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        openAppBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        openAppBtn.setBackground(roundRect(softAccent, border, 9));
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
        tabsParams.topMargin = dp(14);
        tabsParams.bottomMargin = dp(12);

        tabVault = makeTabButton("My Vault", () -> {
            if (!showingCommunity) return;
            showingCommunity = false;
            searchInput.setHint("Search your saved prompts");
            refreshTabs();
            renderCurrentList();
        });
        LinearLayout.LayoutParams t1Params = new LinearLayout.LayoutParams(0, dp(40), 1);
        t1Params.rightMargin = dp(6);
        tabs.addView(tabVault, t1Params);

        tabCommunity = makeTabButton("Community", () -> {
            if (showingCommunity) return;
            showingCommunity = true;
            searchInput.setHint("Search 3,259 community prompts");
            refreshTabs();
            renderCurrentList();
        });
        LinearLayout.LayoutParams t2Params = new LinearLayout.LayoutParams(0, dp(40), 1);
        t2Params.leftMargin = dp(6);
        tabs.addView(tabCommunity, t2Params);

        root.addView(tabs, tabsParams);

        // Search input
        searchInput = new EditText(this);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(14);
        searchInput.setHint("Search your saved prompts");
        searchInput.setHintTextColor(muted);
        searchInput.setTextColor(text);
        searchInput.setPadding(dp(14), 0, dp(14), 0);
        searchInput.setBackground(roundRect(surface, border, 10));
        root.addView(searchInput, new LinearLayout.LayoutParams(-1, dp(46)));

        statusLabel = new TextView(this);
        statusLabel.setTextColor(muted);
        statusLabel.setTextSize(11);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2);
        statusParams.topMargin = dp(10);
        statusParams.bottomMargin = dp(6);
        root.addView(statusLabel, statusParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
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
        btn.setTextSize(13);
        btn.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setOnClickListener(v -> onClick.run());
        return btn;
    }

    private void refreshTabs() {
        int personalCount = store.getPersonalCount();
        int communityCount = store.isCommunityReady() ? store.getCommunityCount() : 0;
        tabVault.setText("My Vault (" + personalCount + ")");
        tabCommunity.setText(communityCount > 0 ? "Community (" + communityCount + ")" : "Community");

        styleTab(tabVault, !showingCommunity);
        styleTab(tabCommunity, showingCommunity);
    }

    private void styleTab(TextView tab, boolean active) {
        tab.setTextColor(active ? Color.WHITE : muted);
        tab.setBackground(roundRect(active ? accent : surface, active ? accent : border, 10));
    }

    private void renderCurrentList() {
        listContainer.removeAllViews();
        String query = searchInput.getText() == null ? "" : searchInput.getText().toString();

        if (showingCommunity && !store.isCommunityReady()) {
            statusLabel.setText("Preparing offline community pack…");
            addEmptyMessage("Indexing 3,259 community prompts for instant offline search. One moment…");
            return;
        }

        List<PromptStore.PickerItem> items = showingCommunity
                ? store.searchCommunityForPicker(query, COMMUNITY_SEARCH_LIMIT)
                : store.searchPersonalForPicker(query);

        if (showingCommunity) {
            int total = store.getCommunityCount();
            statusLabel.setText(query.trim().isEmpty()
                    ? "Showing first " + items.size() + " of " + total + " · type to search all"
                    : "Showing " + items.size() + (items.size() >= COMMUNITY_SEARCH_LIMIT ? " top" : "") + " matches");
        } else {
            statusLabel.setText(items.size() + (items.size() == 1 ? " prompt" : " prompts"));
        }

        if (items.isEmpty()) {
            if (showingCommunity) {
                addEmptyMessage("No community prompts match your search.");
            } else if (store.getPersonalCount() == 0) {
                addEmptyMessage("No saved prompts yet. Tap Community to copy or save prompts, or tap Open app to create one.");
            } else {
                addEmptyMessage("No saved prompts match your search.");
            }
            return;
        }

        for (final PromptStore.PickerItem item : items) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            card.setBackground(roundRect(surface, border, 11));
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
                badge.setPadding(dp(7), dp(2), dp(7), dp(2));
                badge.setBackground(roundRect(softAccent, border, 6));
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
            detailParams.topMargin = dp(5);
            card.addView(detail, detailParams);

            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
            cardParams.bottomMargin = dp(8);
            listContainer.addView(card, cardParams);
        }
    }

    private void addEmptyMessage(String message) {
        TextView empty = new TextView(this);
        empty.setText(message);
        empty.setTextColor(muted);
        empty.setTextSize(14);
        empty.setPadding(dp(8), dp(24), dp(8), dp(24));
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
                refreshTabs();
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
