package com.satex.promptvault;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PromptStore extends SQLiteOpenHelper {
    private static final String DB_NAME = "promptvault.db";
    private static final int DB_VERSION = 1;

    static final String PREFS_NAME = "promptvault_native";
    private static final String KEY_THEME = "theme";
    private static final String KEY_LEGACY_PROMPTS = "prompts_json";
    private static final String KEY_LEGACY_PREFS_MIGRATED = "legacy_prefs_migrated_v2";
    private static final String KEY_COMMUNITY_VERSION = "community_pack_version";
    private static final String KEY_LAST_ERROR = "last_tile_error";
    private static final int COMMUNITY_PACK_VERSION = 1;

    private static final Set<String> VALID_CATEGORIES = new HashSet<>(Arrays.asList(
            "AI Instructions",
            "Writing",
            "Coding",
            "Research",
            "Learning",
            "Business",
            "Image Generation",
            "Other"
    ));

    private static final Object SEED_LOCK = new Object();
    private static final ExecutorService SEED_EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile PromptStore instance;
    private static volatile boolean seedingInProgress = false;

    /**
     * In-memory caches. Every picker open used to run a full COUNT(*) over the
     * 3,259-row community table (and isCommunityReady() called it again on each
     * call site). These make the hot path O(1) instead of a table scan.
     */
    private volatile int cachedCommunityCount = -1;
    private volatile boolean cachedCommunityReady = false;
    private volatile boolean communityReadyResolved = false;
    private volatile Map<String, Set<String>> cachedExistingByTitle = null;
    private volatile int cachedPersonalCount = -1;

    private final Context appContext;

    public static class PickerItem {
        public final String id;
        public final int communityId;
        public final boolean isCommunity;
        public final String title;
        public final String category;
        public final String content;
        public final String preview;
        public final String subtitle;
        public final boolean favorite;
        public final boolean alreadySaved;

        PickerItem(String id, int communityId, boolean isCommunity, String title, String category,
                   String content, String preview, String subtitle, boolean favorite, boolean alreadySaved) {
            this.id = id;
            this.communityId = communityId;
            this.isCommunity = isCommunity;
            this.title = title;
            this.category = category;
            this.content = content;
            this.preview = preview;
            this.subtitle = subtitle;
            this.favorite = favorite;
            this.alreadySaved = alreadySaved;
        }
    }

    public static class ImportResult {
        public final int added;
        public final int skipped;

        ImportResult(int added, int skipped) {
            this.added = added;
            this.skipped = skipped;
        }
    }

    public static PromptStore getInstance(Context context) {
        if (instance == null) {
            synchronized (PromptStore.class) {
                if (instance == null) {
                    Context app = context.getApplicationContext();
                    instance = new PromptStore(app != null ? app : context);
                }
            }
        }
        return instance;
    }

    /** Returns the already-created store without triggering initialization. */
    public static PromptStore getExistingInstance() {
        return instance;
    }

    /**
     * Cold-start entry point for the Quick Settings service. Store creation,
     * legacy migration, and SQLite opening all happen on the seed executor,
     * never on the System UI thread.
     */
    public static void warmUpForTile(Context context, Runnable onComplete) {
        SEED_EXECUTOR.execute(() -> {
            try {
                PromptStore store = getInstance(context);
                store.getReadableDatabase();
                store.resolveCommunityReady();
                store.getPersonalCount();
            } catch (Throwable ignored) {
            }
            if (onComplete != null) {
                new Handler(Looper.getMainLooper()).post(onComplete);
            }
        });
    }

    public static void saveLastError(Context context, String source, Throwable error) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append(source).append(": ").append(error.getClass().getName());
            if (error.getMessage() != null && !error.getMessage().isEmpty()) {
                sb.append(": ").append(error.getMessage());
            }
            sb.append('\n');
            StackTraceElement[] frames = error.getStackTrace();
            int max = Math.min(frames.length, 15);
            for (int i = 0; i < max; i++) {
                sb.append("  at ").append(frames[i]).append('\n');
            }
            Throwable cause = error.getCause();
            if (cause != null) {
                sb.append("Caused by: ").append(cause.getClass().getName())
                        .append(": ").append(cause.getMessage()).append('\n');
                StackTraceElement[] cFrames = cause.getStackTrace();
                int cMax = Math.min(cFrames.length, 8);
                for (int i = 0; i < cMax; i++) {
                    sb.append("  at ").append(cFrames[i]).append('\n');
                }
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LAST_ERROR, sb.toString())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static String consumeLastError(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String err = prefs.getString(KEY_LAST_ERROR, "");
            if (err != null && !err.isEmpty()) {
                prefs.edit().remove(KEY_LAST_ERROR).apply();
                return err;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private PromptStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
        this.appContext = context;
        migrateLegacySharedPrefsIfNeeded();
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        // WAL lets the picker read while the one-time community seed is writing.
        // Without it the seed transaction holds a write lock and the picker's
        // main-thread read blocks until the whole 3,259-row insert commits.
        try {
            db.enableWriteAheadLogging();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Opens the database off the main thread so the first picker open does not
     * pay for SQLite initialisation on the UI thread.
     */
    public void warmUpAsync() {
        warmUpAsync(null);
    }

    /**
     * Warms the database and cached counts away from the caller thread.
     * The optional callback always returns on the main thread.
     */
    public void warmUpAsync(Runnable onComplete) {
        SEED_EXECUTOR.execute(() -> {
            try {
                getReadableDatabase();
                resolveCommunityReady();
                getPersonalCount();
            } catch (Throwable ignored) {
            }
            if (onComplete != null) {
                new Handler(Looper.getMainLooper()).post(onComplete);
            }
        });
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE personal_prompts ("
                + "id TEXT PRIMARY KEY,"
                + "title TEXT NOT NULL,"
                + "category TEXT NOT NULL,"
                + "content TEXT NOT NULL,"
                + "tags_json TEXT NOT NULL,"
                + "favorite INTEGER NOT NULL DEFAULT 0,"
                + "created_at TEXT NOT NULL,"
                + "updated_at TEXT NOT NULL"
                + ")");
        db.execSQL("CREATE INDEX idx_personal_updated ON personal_prompts(updated_at)");

        db.execSQL("CREATE TABLE community_prompts ("
                + "id INTEGER PRIMARY KEY,"
                + "title TEXT NOT NULL,"
                + "content TEXT NOT NULL,"
                + "for_devs INTEGER NOT NULL DEFAULT 0,"
                + "type TEXT NOT NULL,"
                + "contributor TEXT NOT NULL,"
                + "search_blob TEXT NOT NULL"
                + ")");
        db.execSQL("CREATE INDEX idx_community_type ON community_prompts(type)");
        db.execSQL("CREATE INDEX idx_community_devs ON community_prompts(for_devs)");
        db.execSQL("CREATE INDEX idx_community_title ON community_prompts(title)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Schema version 1: future migrations will alter tables while preserving personal_prompts.
    }

    public static String getSavedTheme(Context context) {
        try {
            String theme = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_THEME, "dark");
            return "light".equals(theme) ? "light" : "dark";
        } catch (Throwable ignored) {
            return "dark";
        }
    }

    public static void saveTheme(Context context, String theme) {
        try {
            String normalized = "dark".equals(theme) ? "dark" : "light";
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_THEME, normalized)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static void copyToClipboard(Context context, String text, String toastMessage) {
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("PromptVault prompt", text == null ? "" : text));
        }
        // Android 13+ (API 33+) shows its own system clipboard confirmation overlay.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && toastMessage != null && !toastMessage.isEmpty()) {
            Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show();
        }
    }

    public boolean isCommunityReady() {
        if (communityReadyResolved) return cachedCommunityReady;
        return resolveCommunityReady();
    }

    /**
     * Resolves the ready flag once and caches it. The old implementation ran a
     * full COUNT(*) on every call, and the picker calls this several times per
     * open (tabs, list render, search, query).
     */
    private boolean resolveCommunityReady() {
        try {
            int storedVersion = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getInt(KEY_COMMUNITY_VERSION, 0);
            boolean ready = storedVersion == COMMUNITY_PACK_VERSION && getCommunityCount() > 0;
            cachedCommunityReady = ready;
            communityReadyResolved = true;
            return ready;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void invalidateCommunityCache() {
        communityReadyResolved = false;
        cachedCommunityCount = -1;
    }

    public boolean isSeedingInProgress() {
        return seedingInProgress;
    }

    public void ensureCommunitySeededAsync(Runnable onComplete) {
        if (isCommunityReady()) {
            if (onComplete != null) new Handler(Looper.getMainLooper()).post(onComplete);
            return;
        }
        SEED_EXECUTOR.execute(() -> {
            ensureCommunitySeededSync();
            if (onComplete != null) new Handler(Looper.getMainLooper()).post(onComplete);
        });
    }

    public void ensureCommunitySeededSync() {
        synchronized (SEED_LOCK) {
            if (isCommunityReady()) return;
            seedingInProgress = true;
            try {
                seedCommunityFromAssets();
            } catch (Exception ignored) {
                // Next call will retry if seeding did not complete.
            } finally {
                seedingInProgress = false;
            }
        }
    }

    private void seedCommunityFromAssets() throws Exception {
        AssetManager assets = appContext.getAssets();
        String[] files = assets.list("community");
        if (files == null || files.length == 0) return;
        Arrays.sort(files);

        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("community_prompts", null, null);
            ContentValues values = new ContentValues();
            for (String fileName : files) {
                if (!fileName.endsWith(".json")) continue;
                String json = readAssetText(assets, "community/" + fileName);
                JSONArray array = new JSONArray(json);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.optJSONObject(i);
                    if (obj == null) continue;
                    String content = obj.optString("content", "");
                    if (content.trim().isEmpty()) continue;
                    int id = obj.optInt("id", -1);
                    if (id < 0) continue;
                    String title = obj.optString("title", "").trim();
                    if (title.isEmpty()) title = "Community prompt " + id;
                    boolean forDevs = obj.optBoolean("forDevs", false);
                    String type = obj.optString("type", "TEXT").trim().toUpperCase(Locale.ROOT);
                    if (type.isEmpty()) type = "TEXT";
                    String contributor = obj.optString("contributor", "").trim();

                    String searchBlob = (title + " " + content + " " + type + " " + contributor + " "
                            + (forDevs ? "developer dev code" : "general")).toLowerCase(Locale.ROOT);

                    values.clear();
                    values.put("id", id);
                    values.put("title", title);
                    values.put("content", content);
                    values.put("for_devs", forDevs ? 1 : 0);
                    values.put("type", type);
                    values.put("contributor", contributor);
                    values.put("search_blob", searchBlob);
                    db.insertWithOnConflict("community_prompts", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }

        invalidateCommunityCache();
        int seeded = getCommunityCount();
        if (seeded > 0) {
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_COMMUNITY_VERSION, COMMUNITY_PACK_VERSION)
                    .apply();
            cachedCommunityCount = seeded;
            cachedCommunityReady = true;
            communityReadyResolved = true;
        }
    }

    private static String readAssetText(AssetManager assets, String path) throws Exception {
        try (InputStream in = assets.open(path);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void migrateLegacySharedPrefsIfNeeded() {
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_LEGACY_PREFS_MIGRATED, false)) return;

        String legacy = prefs.getString(KEY_LEGACY_PROMPTS, "");
        if (legacy == null || legacy.trim().isEmpty() || "[]".equals(legacy.trim())) {
            prefs.edit().putBoolean(KEY_LEGACY_PREFS_MIGRATED, true).apply();
            return;
        }

        try {
            // Mark migration complete only after a successful import. If parsing
            // or SQLite fails, the next app start gets another safe attempt.
            importPromptsArray(legacy);
            prefs.edit().putBoolean(KEY_LEGACY_PREFS_MIGRATED, true).apply();
        } catch (Exception ignored) {
            // Keep the original legacy value and leave the migration flag unset.
        }
    }

    public int getPersonalCount() {
        int cached = cachedPersonalCount;
        if (cached >= 0) return cached;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM personal_prompts", null)) {
            int count = c.moveToFirst() ? c.getInt(0) : 0;
            cachedPersonalCount = count;
            return count;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /**
     * Non-blocking count for the Quick Settings tile. Returns the last known
     * value (or -1 when unknown) without touching SQLite, so onStartListening
     * never blocks the system UI thread.
     */
    public int getPersonalCountCached() {
        return cachedPersonalCount;
    }

    public int getCommunityCount() {
        int cached = cachedCommunityCount;
        if (cached >= 0) return cached;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM community_prompts", null)) {
            int count = c.moveToFirst() ? c.getInt(0) : 0;
            cachedCommunityCount = count;
            return count;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public synchronized String getAllPersonalJson() {
        JSONArray result = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, title, category, content, tags_json, favorite, created_at, updated_at "
                        + "FROM personal_prompts ORDER BY updated_at DESC", null)) {
            while (c.moveToNext()) {
                JSONObject obj = new JSONObject();
                obj.put("id", c.getString(0));
                obj.put("title", c.getString(1));
                obj.put("category", c.getString(2));
                obj.put("content", c.getString(3));
                try {
                    obj.put("tags", new JSONArray(c.getString(4)));
                } catch (Exception e) {
                    obj.put("tags", new JSONArray());
                }
                obj.put("favorite", c.getInt(5) != 0);
                obj.put("createdAt", c.getString(6));
                obj.put("updatedAt", c.getString(7));
                result.put(obj);
            }
        } catch (Exception ignored) {
        }
        return result.toString();
    }

    public synchronized String upsertPersonalJson(String json) {
        try {
            JSONObject obj = new JSONObject(json);
            String title = obj.optString("title", "").trim();
            String content = obj.optString("content", "").trim();
            if (title.isEmpty() || content.isEmpty()) {
                return "{\"ok\":false,\"error\":\"Title and prompt text are required.\"}";
            }
            String now = nowIso();
            String id = obj.optString("id", "").trim();
            boolean isNew = id.isEmpty();
            if (isNew) id = UUID.randomUUID().toString();

            String category = normalizeCategory(obj.optString("category", "AI Instructions"));
            JSONArray tags = normalizeTags(obj.optJSONArray("tags"));
            boolean favorite = obj.optBoolean("favorite", false);
            String createdAt = obj.optString("createdAt", now);

            SQLiteDatabase db = getWritableDatabase();
            if (!isNew) {
                try (Cursor c = db.rawQuery(
                        "SELECT favorite, created_at FROM personal_prompts WHERE id = ?",
                        new String[]{id})) {
                    if (c.moveToFirst()) {
                        if (!obj.has("favorite")) favorite = c.getInt(0) != 0;
                        if (!obj.has("createdAt") || createdAt.isEmpty()) createdAt = c.getString(1);
                    }
                }
            }

            ContentValues values = new ContentValues();
            values.put("id", id);
            values.put("title", title);
            values.put("category", category);
            values.put("content", content);
            values.put("tags_json", tags.toString());
            values.put("favorite", favorite ? 1 : 0);
            values.put("created_at", createdAt.isEmpty() ? now : createdAt);
            values.put("updated_at", now);
            db.insertWithOnConflict("personal_prompts", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            invalidatePersonalCache();

            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("id", id);
            return resp.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"Could not save prompt.\"}";
        }
    }

    public synchronized boolean deletePersonal(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        int deleted = getWritableDatabase().delete("personal_prompts", "id = ?", new String[]{id});
        if (deleted > 0) invalidatePersonalCache();
        return deleted > 0;
    }

    public synchronized boolean toggleFavorite(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        SQLiteDatabase db = getWritableDatabase();
        int next = 0;
        boolean found = false;
        try (Cursor c = db.rawQuery("SELECT favorite FROM personal_prompts WHERE id = ?", new String[]{id})) {
            if (c.moveToFirst()) {
                next = c.getInt(0) == 0 ? 1 : 0;
                found = true;
            }
        }
        if (!found) return false;
        ContentValues values = new ContentValues();
        values.put("favorite", next);
        values.put("updated_at", nowIso());
        db.update("personal_prompts", values, "id = ?", new String[]{id});
        return next == 1;
    }

    public synchronized String exportBackupJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("app", "PromptVault");
            root.put("version", 2);
            root.put("exportedAt", nowIso());
            root.put("prompts", new JSONArray(getAllPersonalJson()));
            return root.toString(2);
        } catch (Exception e) {
            return "{\"app\":\"PromptVault\",\"version\":2,\"prompts\":[]}";
        }
    }

    public synchronized ImportResult importPromptsArray(String rawJson) throws Exception {
        String trimmed = rawJson == null ? "" : rawJson.trim();
        JSONArray incoming;
        if (trimmed.startsWith("[")) {
            incoming = new JSONArray(trimmed);
        } else {
            JSONObject root = new JSONObject(trimmed);
            incoming = root.optJSONArray("prompts");
        }
        if (incoming == null) {
            throw new IllegalArgumentException("Invalid backup format");
        }

        Set<String> existingIds = new HashSet<>();
        Map<String, Set<String>> existingByTitle = loadExistingTitleContentMap();
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.rawQuery("SELECT id FROM personal_prompts", null)) {
            while (c.moveToNext()) existingIds.add(c.getString(0));
        }

        int added = 0;
        int skipped = 0;
        String now = nowIso();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject obj = incoming.optJSONObject(i);
                if (obj == null) {
                    skipped++;
                    continue;
                }
                String title = obj.optString("title", "").trim();
                String content = obj.optString("content", "").trim();
                if (title.isEmpty() || content.isEmpty()) {
                    skipped++;
                    continue;
                }

                String titleKey = title.toLowerCase(Locale.ROOT);
                if (containsContent(existingByTitle, titleKey, content)) {
                    skipped++;
                    continue;
                }

                String id = obj.optString("id", "").trim();
                if (id.isEmpty() || existingIds.contains(id)) {
                    id = UUID.randomUUID().toString();
                }

                String category = normalizeCategory(obj.optString("category", "Other"));
                JSONArray tags = normalizeTags(obj.optJSONArray("tags"));
                boolean favorite = obj.optBoolean("favorite", false);
                String createdAt = obj.optString("createdAt", now);
                String updatedAt = obj.optString("updatedAt", now);
                if (createdAt.isEmpty()) createdAt = now;
                if (updatedAt.isEmpty()) updatedAt = now;

                values.clear();
                values.put("id", id);
                values.put("title", title);
                values.put("category", category);
                values.put("content", content);
                values.put("tags_json", tags.toString());
                values.put("favorite", favorite ? 1 : 0);
                values.put("created_at", createdAt);
                values.put("updated_at", updatedAt);
                db.insertWithOnConflict("personal_prompts", null, values, SQLiteDatabase.CONFLICT_REPLACE);

                existingIds.add(id);
                addContent(existingByTitle, titleKey, content);
                added++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        invalidatePersonalCache();
        return new ImportResult(added, skipped);
    }

    public synchronized ImportResult importCommunityIds(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) return new ImportResult(0, 0);
        Map<String, Set<String>> existingByTitle = loadExistingTitleContentMap();
        SQLiteDatabase db = getWritableDatabase();
        int added = 0;
        int skipped = 0;
        String now = nowIso();

        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            for (Integer communityId : ids) {
                if (communityId == null) continue;
                try (Cursor c = db.rawQuery(
                        "SELECT title, content, for_devs, type FROM community_prompts WHERE id = ?",
                        new String[]{String.valueOf(communityId)})) {
                    if (!c.moveToFirst()) {
                        skipped++;
                        continue;
                    }
                    String title = c.getString(0).trim();
                    String content = c.getString(1).trim();
                    boolean forDevs = c.getInt(2) != 0;
                    String type = c.getString(3);

                    String titleKey = title.toLowerCase(Locale.ROOT);
                    if (containsContent(existingByTitle, titleKey, content)) {
                        skipped++;
                        continue;
                    }

                    JSONArray tags = new JSONArray();
                    tags.put("community");
                    tags.put("prompts.chat");
                    tags.put(type.toLowerCase(Locale.ROOT));
                    if (forDevs) tags.put("for-developers");

                    values.clear();
                    values.put("id", "community-" + communityId + "-" + UUID.randomUUID().toString().substring(0, 8));
                    values.put("title", title);
                    values.put("category", forDevs ? "Coding" : ("IMAGE".equals(type) ? "Image Generation" : "AI Instructions"));
                    values.put("content", content);
                    values.put("tags_json", tags.toString());
                    values.put("favorite", 0);
                    values.put("created_at", now);
                    values.put("updated_at", now);
                    db.insertWithOnConflict("personal_prompts", null, values, SQLiteDatabase.CONFLICT_REPLACE);

                    addContent(existingByTitle, titleKey, content);
                    added++;
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        invalidatePersonalCache();
        return new ImportResult(added, skipped);
    }

    public String queryCommunityJson(String query, String typeFilter, boolean forDevsOnly,
                                     String sort, int limit, int offset) {
        try {
            JSONObject resp = new JSONObject();
            boolean ready = isCommunityReady();
            resp.put("ready", ready);
            resp.put("seeding", seedingInProgress);
            if (!ready) {
                resp.put("total", 0);
                resp.put("datasetTotal", 0);
                resp.put("items", new JSONArray());
                return resp.toString();
            }

            List<String> whereParts = new ArrayList<>();
            List<String> argsList = new ArrayList<>();

            String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
            if (!q.isEmpty()) {
                for (String token : q.split("\\s+")) {
                    if (token.isEmpty()) continue;
                    whereParts.add("search_blob LIKE ? ESCAPE '\\'");
                    argsList.add("%" + escapeLike(token) + "%");
                }
            }

            String tf = typeFilter == null ? "" : typeFilter.trim().toUpperCase(Locale.ROOT);
            if (!tf.isEmpty() && !"ALL".equals(tf)) {
                whereParts.add("type = ?");
                argsList.add(tf);
            }

            if (forDevsOnly) {
                whereParts.add("for_devs = 1");
            }

            String whereSql = whereParts.isEmpty() ? "" : (" WHERE " + String.join(" AND ", whereParts));
            String[] args = argsList.toArray(new String[0]);

            SQLiteDatabase db = getReadableDatabase();
            int total = 0;
            try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM community_prompts" + whereSql, args)) {
                if (c.moveToFirst()) total = c.getInt(0);
            }

            String orderBy;
            if ("az".equals(sort)) orderBy = " ORDER BY title COLLATE NOCASE ASC, id ASC";
            else if ("created".equals(sort)) orderBy = " ORDER BY id DESC";
            else orderBy = " ORDER BY id ASC";

            int safeLimit = Math.max(1, Math.min(limit, 100));
            int safeOffset = Math.max(0, offset);
            String[] pageArgs = Arrays.copyOf(args, args.length + 2);
            pageArgs[args.length] = String.valueOf(safeLimit);
            pageArgs[args.length + 1] = String.valueOf(safeOffset);

            Map<String, Set<String>> existingByTitle = loadExistingTitleContentMap();
            JSONArray items = new JSONArray();
            try (Cursor c = db.rawQuery(
                    "SELECT id, title, content, for_devs, type, contributor FROM community_prompts"
                            + whereSql + orderBy + " LIMIT ? OFFSET ?", pageArgs)) {
                while (c.moveToNext()) {
                    String title = c.getString(1);
                    String content = c.getString(2);
                    JSONObject item = new JSONObject();
                    item.put("id", c.getInt(0));
                    item.put("title", title);
                    item.put("preview", makePreview(content, 200));
                    item.put("forDevs", c.getInt(3) != 0);
                    item.put("type", c.getString(4));
                    item.put("contributor", c.getString(5));
                    item.put("saved", containsContent(existingByTitle, title.trim().toLowerCase(Locale.ROOT), content.trim()));
                    items.put(item);
                }
            }

            resp.put("total", total);
            resp.put("datasetTotal", getCommunityCount());
            resp.put("items", items);
            return resp.toString();
        } catch (Exception e) {
            return "{\"ready\":false,\"seeding\":false,\"total\":0,\"datasetTotal\":0,\"items\":[]}";
        }
    }

    public String getCommunityPromptJson(int id) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, title, content, for_devs, type, contributor FROM community_prompts WHERE id = ?",
                new String[]{String.valueOf(id)})) {
            if (!c.moveToFirst()) return "{}";
            JSONObject item = new JSONObject();
            item.put("id", c.getInt(0));
            item.put("title", c.getString(1));
            item.put("content", c.getString(2));
            item.put("forDevs", c.getInt(3) != 0);
            item.put("type", c.getString(4));
            item.put("contributor", c.getString(5));
            return item.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    public List<PickerItem> searchPersonalForPicker(String query) {
        List<PickerItem> out = new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String[] tokens = q.isEmpty() ? new String[0] : q.split("\\s+");

        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, title, category, content, tags_json, favorite "
                        + "FROM personal_prompts ORDER BY favorite DESC, updated_at DESC", null)) {
            while (c.moveToNext()) {
                String id = c.getString(0);
                String title = c.getString(1);
                String category = c.getString(2);
                String content = c.getString(3);
                String tagsJson = c.getString(4);
                boolean favorite = c.getInt(5) != 0;

                if (tokens.length > 0) {
                    String haystack = (title + " " + category + " " + content + " " + tagsJson)
                            .toLowerCase(Locale.ROOT);
                    boolean match = true;
                    for (String token : tokens) {
                        if (!token.isEmpty() && !haystack.contains(token)) {
                            match = false;
                            break;
                        }
                    }
                    if (!match) continue;
                }

                String preview = makePreview(content, 110);
                out.add(new PickerItem(
                        id, -1, false, title, category, content, preview,
                        category + " · " + preview, favorite, true
                ));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public List<PickerItem> searchCommunityForPicker(String query, int limit) {
        List<PickerItem> out = new ArrayList<>();
        if (!isCommunityReady()) return out;

        List<String> whereParts = new ArrayList<>();
        List<String> argsList = new ArrayList<>();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (!q.isEmpty()) {
            for (String token : q.split("\\s+")) {
                if (token.isEmpty()) continue;
                whereParts.add("search_blob LIKE ? ESCAPE '\\'");
                argsList.add("%" + escapeLike(token) + "%");
            }
        }

        String whereSql = whereParts.isEmpty() ? "" : (" WHERE " + String.join(" AND ", whereParts));
        String[] args = Arrays.copyOf(argsList.toArray(new String[0]), argsList.size() + 1);
        args[args.length - 1] = String.valueOf(Math.max(1, Math.min(limit, 100)));

        Map<String, Set<String>> existingByTitle = loadExistingTitleContentMap();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, title, content, for_devs, type FROM community_prompts"
                        + whereSql + " ORDER BY id ASC LIMIT ?", args)) {
            while (c.moveToNext()) {
                int id = c.getInt(0);
                String title = c.getString(1);
                String content = c.getString(2);
                boolean forDevs = c.getInt(3) != 0;
                String type = c.getString(4);
                String badge = type + (forDevs ? " · DEVS" : "");
                String preview = makePreview(content, 110);
                boolean saved = containsContent(existingByTitle, title.trim().toLowerCase(Locale.ROOT), content.trim());
                out.add(new PickerItem(
                        "community-" + id, id, true, title, badge, content, preview,
                        badge + " · " + preview, false, saved
                ));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private Map<String, Set<String>> loadExistingTitleContentMap() {
        Map<String, Set<String>> cached = cachedExistingByTitle;
        if (cached != null) return cached;
        Map<String, Set<String>> map = new HashMap<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT title, content FROM personal_prompts", null)) {
            while (c.moveToNext()) {
                String titleKey = c.getString(0).trim().toLowerCase(Locale.ROOT);
                String content = c.getString(1).trim();
                addContent(map, titleKey, content);
            }
        } catch (Exception ignored) {
        }
        cachedExistingByTitle = map;
        return map;
    }

    private void invalidatePersonalCache() {
        cachedExistingByTitle = null;
        cachedPersonalCount = -1;
    }

    private static void addContent(Map<String, Set<String>> map, String titleKey, String content) {
        Set<String> contents = map.get(titleKey);
        if (contents == null) {
            contents = new HashSet<>();
            map.put(titleKey, contents);
        }
        contents.add(content);
    }

    private static boolean containsContent(Map<String, Set<String>> map, String titleKey, String content) {
        Set<String> contents = map.get(titleKey);
        return contents != null && contents.contains(content);
    }

    private static String normalizeCategory(String raw) {
        String value = raw == null ? "" : raw.trim();
        return VALID_CATEGORIES.contains(value) ? value : "Other";
    }

    private static JSONArray normalizeTags(JSONArray raw) {
        JSONArray out = new JSONArray();
        if (raw == null) return out;
        int limit = Math.min(raw.length(), 10);
        for (int i = 0; i < limit; i++) {
            String tag = raw.optString(i, "").trim();
            if (!tag.isEmpty()) out.put(tag);
        }
        return out;
    }

    private static String escapeLike(String input) {
        return input
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    static String makePreview(String content, int maxLen) {
        if (content == null) return "";
        String slice = content.length() > maxLen * 2 ? content.substring(0, maxLen * 2) : content;
        String clean = slice.replaceAll("\\s+", " ").trim();
        return clean.length() > maxLen ? clean.substring(0, maxLen) + "…" : clean;
    }

    private static String nowIso() {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return fmt.format(new Date());
    }
}
