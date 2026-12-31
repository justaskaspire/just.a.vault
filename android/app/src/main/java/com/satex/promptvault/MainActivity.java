package com.satex.promptvault;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int PICK_FILE = 1001;
    private static final int SAVE_FILE = 1002;
    private static final String PENDING_BACKUP_FILE = "pending_backup.json";

    private ValueCallback<Uri[]> fileCallback;
    private WebView webView;
    private LinearLayout rootLayout;
    private PromptStore store;
    private boolean pageReady = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = PromptStore.getInstance(this);

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setOnApplyWindowInsetsListener((view, insets) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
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
            view.setPadding(left, top, right, bottom);
            return insets;
        });

        webView = new WebView(this);
        webView.setBackgroundColor(Color.TRANSPARENT);
        rootLayout.addView(webView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
        ));

        setContentView(rootLayout);
        applyNativeTheme(PromptStore.getSavedTheme(this));

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.setSafeBrowsingEnabled(true);
        }
        settings.setSupportMultipleWindows(false);

        webView.addJavascriptInterface(new AppBridge(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                if (store.isCommunityReady()) {
                    notifyCommunityReady();
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                        "application/json", "text/json", "application/octet-stream", "text/plain"
                });
                startActivityForResult(intent, PICK_FILE);
                return true;
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
        store.ensureCommunitySeededAsync(this::notifyCommunityReady);
        // Open the database and resolve the cached counts off the main thread so
        // the first Quick Settings tile tap has nothing left to initialise.
        store.warmUpAsync();
    }

    private void notifyCommunityReady() {
        if (!pageReady || webView == null) return;
        int count = store.getCommunityCount();
        webView.evaluateJavascript(
                "if(window.__onCommunityReady)window.__onCommunityReady(" + count + ");", null);
    }

    @SuppressWarnings("deprecation")
    private void applyNativeTheme(String theme) {
        boolean dark = "dark".equals(theme);
        int background = Color.parseColor(dark ? "#080d18" : "#f4f5f8");
        rootLayout.setBackgroundColor(background);

        Window window = getWindow();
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
    }

    private File pendingBackupFile() {
        return new File(getCacheDir(), PENDING_BACKUP_FILE);
    }

    private void writePendingBackup(String json) {
        try (FileOutputStream out = new FileOutputStream(pendingBackupFile())) {
            out.write((json == null ? "" : json).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private String readPendingBackup() {
        File file = pendingBackupFile();
        if (!file.exists()) return "";
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return "";
        }
    }

    private class AppBridge {
        @JavascriptInterface
        public String getTheme() {
            return PromptStore.getSavedTheme(MainActivity.this);
        }

        @JavascriptInterface
        public void setTheme(String theme) {
            PromptStore.saveTheme(MainActivity.this, theme);
            runOnUiThread(() -> applyNativeTheme(theme));
        }

        @JavascriptInterface
        public void copyText(String text) {
            runOnUiThread(() -> PromptStore.copyToClipboard(
                    MainActivity.this, text, "Copied to clipboard!"));
        }

        @JavascriptInterface
        public String getPersonalPrompts() {
            return store.getAllPersonalJson();
        }

        @JavascriptInterface
        public String savePrompt(String promptJson) {
            return store.upsertPersonalJson(promptJson);
        }

        @JavascriptInterface
        public boolean deletePrompt(String id) {
            return store.deletePersonal(id);
        }

        @JavascriptInterface
        public boolean toggleFavorite(String id) {
            return store.toggleFavorite(id);
        }

        @JavascriptInterface
        public String migrateLegacyPrompts(String json) {
            try {
                PromptStore.ImportResult res = store.importPromptsArray(json);
                return new JSONObject().put("ok", true).put("added", res.added).put("skipped", res.skipped).toString();
            } catch (Exception e) {
                return "{\"ok\":false,\"added\":0,\"skipped\":0}";
            }
        }

        @JavascriptInterface
        public String queryCommunity(String query, String typeFilter, boolean forDevsOnly,
                                     String sort, int limit, int offset) {
            return store.queryCommunityJson(query, typeFilter, forDevsOnly, sort, limit, offset);
        }

        @JavascriptInterface
        public String getCommunityPrompt(int id) {
            return store.getCommunityPromptJson(id);
        }

        @JavascriptInterface
        public String importCommunityIds(String idsJson) {
            try {
                JSONArray array = new JSONArray(idsJson);
                List<Integer> ids = new ArrayList<>(array.length());
                for (int i = 0; i < array.length(); i++) {
                    ids.add(array.getInt(i));
                }
                PromptStore.ImportResult res = store.importCommunityIds(ids);
                return new JSONObject().put("ok", true).put("added", res.added).put("skipped", res.skipped).toString();
            } catch (Exception e) {
                return "{\"ok\":false,\"added\":0,\"skipped\":0}";
            }
        }

        @JavascriptInterface
        public String importBackup(String rawJson) {
            try {
                PromptStore.ImportResult res = store.importPromptsArray(rawJson);
                return new JSONObject().put("ok", true).put("added", res.added).put("skipped", res.skipped).toString();
            } catch (Exception e) {
                return "{\"ok\":false,\"error\":\"That file is not a valid PromptVault backup.\"}";
            }
        }

        @JavascriptInterface
        public void exportBackup() {
            String backup = store.exportBackupJson();
            writePendingBackup(backup);
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("application/json");
                intent.putExtra(Intent.EXTRA_TITLE, "promptvault-backup.json");
                startActivityForResult(intent, SAVE_FILE);
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_FILE && fileCallback != null) {
            Uri[] result = resultCode == RESULT_OK && data != null && data.getData() != null
                    ? new Uri[]{data.getData()} : null;
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        } else if (requestCode == SAVE_FILE) {
            File file = pendingBackupFile();
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                String backup = readPendingBackup();
                try (OutputStream output = getContentResolver().openOutputStream(data.getData())) {
                    if (output != null) output.write(backup.getBytes(StandardCharsets.UTF_8));
                    Toast.makeText(this, "Backup saved", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "Could not save backup", Toast.LENGTH_LONG).show();
                }
            }
            if (file.exists()) file.delete();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pageReady && webView != null) {
            webView.evaluateJavascript("if(window.__refreshFromNative)window.__refreshFromNative();", null);
        }
        String lastError = PromptStore.consumeLastError(this);
        if (!lastError.isEmpty()) {
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Quick Settings Tile Error")
                    .setMessage(lastError)
                    .setPositiveButton("Copy", (d, w) ->
                            PromptStore.copyToClipboard(this, lastError, "Error copied"))
                    .setNegativeButton("Dismiss", null)
                    .show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        webView.evaluateJavascript(
                "window.__promptVaultHandleBack ? window.__promptVaultHandleBack() : false",
                value -> {
                    if ("true".equals(value)) return;
                    if (webView.canGoBack()) webView.goBack();
                    else MainActivity.super.onBackPressed();
                });
    }

    @Override
    protected void onDestroy() {
        if (fileCallback != null) {
            fileCallback.onReceiveValue(null);
            fileCallback = null;
        }
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
