package io.github.panda35064.edifierpods;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Resolves Edifier product artwork, control guide diagrams, and series metadata.
 * Priority: user custom PNG -> cached local file -> APK-bundled OSS WebP (instant offline!)
 * -> online {@code edifier-provider-oss.edifier.com} fallback.
 * Catalog metadata supports Plan A cloud hot-update from {@code Panda35064/edifier-protocol}
 * ({@code catalog/v1/}) via jsDelivr / Fastly / GitHub raw mirrors with SHA-256 verification.
 */
public final class EdifierModelImageManager {
    private static final String ALLOWED_HOST = "edifier-provider-oss.edifier.com";
    private static final String[] REMOTE_MANIFEST_URLS = {
            "https://cdn.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/manifest.json",
            "https://fastly.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/manifest.json",
            "https://raw.githubusercontent.com/Panda35064/edifier-protocol/main/catalog/v1/manifest.json"
    };
    private static final String[] REMOTE_CATALOG_URLS = {
            "https://cdn.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/products.json",
            "https://fastly.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/products.json",
            "https://raw.githubusercontent.com/Panda35064/edifier-protocol/main/catalog/v1/products.json"
    };
    private static final String[] REMOTE_SERIES_URLS = {
            "https://cdn.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/series.json",
            "https://fastly.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/series.json",
            "https://raw.githubusercontent.com/Panda35064/edifier-protocol/main/catalog/v1/series.json"
    };
    private static final String[] REMOTE_BLE_FILTERS_URLS = {
            "https://cdn.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/ble_filters.json",
            "https://fastly.jsdelivr.net/gh/Panda35064/edifier-protocol@main/catalog/v1/ble_filters.json",
            "https://raw.githubusercontent.com/Panda35064/edifier-protocol/main/catalog/v1/ble_filters.json"
    };
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int CATALOG_CONNECT_TIMEOUT_MS = 4_500;
    private static final int CATALOG_READ_TIMEOUT_MS = 8_000;
    private static final long CATALOG_RACE_TIMEOUT_MS = 12_500L;
    private static final int MAX_BYTES = 6 * 1024 * 1024;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "EdifierPods-ArtworkSync");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, Boolean> IN_FLIGHT = new ConcurrentHashMap<>();
    private static volatile JSONArray sSeriesCatalog;
    private static volatile boolean sSeriesOverlayChecked;

    private EdifierModelImageManager() {
    }

    public static final class SyncResult {
        public final boolean ok;
        public final int count;
        public final String message;
        public final boolean upToDate;

        public SyncResult(boolean ok, int count, String message) {
            this(ok, count, message, false);
        }

        public SyncResult(boolean ok, int count, String message, boolean upToDate) {
            this.ok = ok;
            this.count = count;
            this.message = message;
            this.upToDate = upToDate;
        }
    }

    public static File getArtworkDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "artwork");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getManifestFile(Context ctx) {
        return new File(getArtworkDir(ctx), "catalog_manifest.json");
    }

    public static File getCatalogFile(Context ctx) {
        return new File(getArtworkDir(ctx), "edifier_official_catalog.json");
    }

    public static File getSeriesCatalogFile(Context ctx) {
        return new File(getArtworkDir(ctx), "edifier_series_catalog.json");
    }

    public static File getBleFiltersFile(Context ctx) {
        return new File(getArtworkDir(ctx), "edifier_ble_filters.json");
    }

    public static File getCustomOverrideFile(Context ctx) {
        return new File(getArtworkDir(ctx), "custom_override.png");
    }

    public static boolean hasCustomOverride(Context ctx) {
        File f = getCustomOverrideFile(ctx);
        return f.exists() && f.length() > 0;
    }

    public static int getCatalogCount(Context ctx) {
        return EdifierDeviceDetector.getCatalog(ctx).size();
    }

    public static int getSeriesCount() {
        JSONArray arr = getSeriesCatalog();
        return arr != null ? arr.length() : 0;
    }

    public static JSONArray getSeriesCatalog() {
        return getSeriesCatalog(null);
    }

    public static JSONArray getSeriesCatalog(Context ctx) {
        if (ctx != null && !sSeriesOverlayChecked) {
            reloadSeriesCatalog(ctx);
            return sSeriesCatalog != null ? sSeriesCatalog : new JSONArray();
        }
        if (sSeriesCatalog != null) return sSeriesCatalog;
        synchronized (EdifierModelImageManager.class) {
            if (sSeriesCatalog != null) return sSeriesCatalog;
            sSeriesCatalog = loadSeriesCatalogFromSource(ctx);
            return sSeriesCatalog;
        }
    }

    public static void reloadSeriesCatalog(Context ctx) {
        JSONArray parsed = loadSeriesCatalogFromSource(ctx);
        synchronized (EdifierModelImageManager.class) {
            if (parsed != null && parsed.length() > 0) {
                sSeriesCatalog = parsed;
            } else if (sSeriesCatalog == null) {
                sSeriesCatalog = new JSONArray();
            }
            if (ctx != null) {
                sSeriesOverlayChecked = true;
            }
        }
    }

    private static JSONArray loadSeriesCatalogFromSource(Context ctx) {
        if (ctx != null) {
            if (ConfigStore.PKG_NAME.equals(ctx.getPackageName())) {
                try {
                    File f = getSeriesCatalogFile(ctx);
                    if (f.exists() && f.length() > 0) {
                        try (FileInputStream fis = new FileInputStream(f)) {
                            JSONArray arr = new JSONArray(new String(readStreamBytes(fis), StandardCharsets.UTF_8));
                            if (arr.length() > 0) return arr;
                        }
                    }
                } catch (Throwable ignored) {
                }
            } else {
                try (InputStream is = ctx.getContentResolver().openInputStream(
                        EdifierAssetProvider.buildCatalogUri("series"))) {
                    if (is != null) {
                        JSONArray arr = new JSONArray(new String(readStreamBytes(is), StandardCharsets.UTF_8));
                        if (arr.length() > 0) return arr;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        try (InputStream is = EdifierModelImageManager.class.getResourceAsStream("/edifier_series_catalog.json")) {
            if (is != null) {
                return new JSONArray(new String(readStreamBytes(is), StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
        return new JSONArray();
    }

    public static Bitmap loadBundledAssetBitmap(String bundledAssetPath, int targetSizePx) {
        if (bundledAssetPath == null || bundledAssetPath.trim().isEmpty()) {
            return null;
        }
        String resPath = bundledAssetPath.startsWith("/") ? bundledAssetPath : ("/" + bundledAssetPath);
        try (InputStream is = EdifierModelImageManager.class.getResourceAsStream(resPath)) {
            if (is == null) return null;
            Bitmap decoded = BitmapFactory.decodeStream(is);
            return scaleBitmapToTarget(decoded, targetSizePx);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Bitmap loadBundledModelBitmap(String modelName, int targetSizePx) {
        EdifierDeviceDetector.CatalogProduct p = null;
        if (modelName == null || modelName.trim().isEmpty()) {
            p = EdifierDeviceDetector.findProductByName("Fit900NB Turbo");
        } else {
            p = EdifierDeviceDetector.findProductByName(modelName);
        }
        if (p != null && !p.bundledAsset.isEmpty()) {
            return loadBundledAssetBitmap(p.bundledAsset, targetSizePx);
        }
        return null;
    }

    public static Bitmap loadControlGuideBitmap(String modelName, int targetSizePx) {
        EdifierDeviceDetector.CatalogProduct p = EdifierDeviceDetector.findProductByName(modelName);
        if (p == null) return null;
        if (!p.controlGuideAsset.isEmpty()) {
            Bitmap b = loadBundledAssetBitmap(p.controlGuideAsset, targetSizePx);
            if (b != null) return b;
        }
        if (!p.controlGuideUrl.isEmpty() && isAllowedImageUrl(p.controlGuideUrl)) {
            byte[] bytes = fetchUrlBytes(p.controlGuideUrl);
            if (bytes != null) {
                return scaleBitmapToTarget(BitmapFactory.decodeByteArray(bytes, 0, bytes.length), targetSizePx);
            }
        }
        return null;
    }

    public static File getCachedModelFile(Context ctx, String modelName, int colorCode) {
        String key = buildModelCacheKey(modelName, colorCode);
        return new File(getArtworkDir(ctx), key + ".png");
    }

    public static String resolveImageUrl(Context ctx, String modelName, int colorCode) {
        EdifierDeviceDetector.CatalogProduct p = EdifierDeviceDetector.findProductByName(modelName);
        return p != null ? p.imageUrl : null;
    }

    public static boolean downloadOfficialModelBlocking(Context ctx, String modelName, int colorCode) {
        // First try bundled asset extraction to cache for fast IPC provider access
        Bitmap bundled = loadBundledModelBitmap(modelName, 512);
        if (bundled != null) {
            File out = getCachedModelFile(ctx, modelName, colorCode);
            saveBitmapPng(out, bundled);
            bundled.recycle();
            return out.exists() && out.length() > 0;
        }
        String url = resolveImageUrl(ctx, modelName, colorCode);
        if (url == null || !isAllowedImageUrl(url)) return false;
        byte[] bytes = fetchUrlBytes(url);
        if (bytes == null || bytes.length == 0) return false;
        Bitmap check = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (check == null) return false;
        File out = getCachedModelFile(ctx, modelName, colorCode);
        saveBitmapPng(out, check);
        check.recycle();
        return out.exists() && out.length() > 0;
    }

    public static Bitmap downloadOfficialBitmapDirect(Context ctx, String modelName, int colorCode, int targetSizePx) {
        Bitmap bundled = loadBundledModelBitmap(modelName, targetSizePx);
        if (bundled != null) {
            return bundled;
        }
        String url = resolveImageUrl(ctx, modelName, colorCode);
        if (url == null || !isAllowedImageUrl(url)) return null;
        byte[] bytes = fetchUrlBytes(url);
        if (bytes == null || bytes.length == 0) return null;
        return scaleBitmapToTarget(BitmapFactory.decodeByteArray(bytes, 0, bytes.length), targetSizePx);
    }

    private interface JsonValidator {
        boolean isValid(String raw);
    }

    private static final class FetchOutcome {
        final String body;
        final String host;
        final String error;

        FetchOutcome(String body, String host, String error) {
            this.body = body;
            this.host = host;
            this.error = error;
        }
    }

    private static FetchOutcome fetchFirstValidParallel(String[] urls, JsonValidator validator) {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicReference<FetchOutcome> winner = new AtomicReference<>();
        final AtomicReference<String> lastErr = new AtomicReference<>("Network error");
        final AtomicInteger remaining = new AtomicInteger(urls.length);
        final List<HttpURLConnection> activeConns = Collections.synchronizedList(new ArrayList<>());

        for (final String url : urls) {
            Thread t = new Thread(() -> {
                HttpURLConnection conn = null;
                try {
                    if (done.getCount() == 0) return;
                    conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(CATALOG_CONNECT_TIMEOUT_MS);
                    conn.setReadTimeout(CATALOG_READ_TIMEOUT_MS);
                    conn.setRequestProperty("Accept", "application/json,*/*");
                    conn.setRequestProperty("User-Agent", "EdifierPods-CatalogSync/1.0");
                    activeConns.add(conn);
                    if (done.getCount() == 0) return;
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        lastErr.set("HTTP " + code);
                        return;
                    }
                    byte[] bytes = readStreamBytes(conn.getInputStream());
                    String candidate = new String(bytes, StandardCharsets.UTF_8);
                    if (validator.isValid(candidate)) {
                        String host = "";
                        try { host = new URL(url).getHost(); } catch (Throwable ignored) {}
                        if (winner.compareAndSet(null, new FetchOutcome(candidate, host, null))) {
                            done.countDown();
                        }
                    } else {
                        lastErr.set("Invalid catalog format");
                    }
                } catch (Throwable err) {
                    if (done.getCount() > 0) {
                        String msg = err.getMessage();
                        lastErr.set(msg != null && !msg.isEmpty() ? msg : err.getClass().getSimpleName());
                    }
                } finally {
                    if (conn != null) {
                        activeConns.remove(conn);
                        try { conn.disconnect(); } catch (Throwable ignored) {}
                    }
                    if (remaining.decrementAndGet() == 0) {
                        done.countDown();
                    }
                }
            }, "EdifierPods-CatalogRace");
            t.setDaemon(true);
            t.start();
        }

        try {
            done.await(CATALOG_RACE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

        // Disconnect any slower losing connections so sockets close promptly
        final List<HttpURLConnection> snapshot;
        synchronized (activeConns) {
            snapshot = new ArrayList<>(activeConns);
            activeConns.clear();
        }
        if (!snapshot.isEmpty()) {
            Thread cleanup = new Thread(() -> {
                for (HttpURLConnection c : snapshot) {
                    try { c.disconnect(); } catch (Throwable ignored) {}
                }
            }, "EdifierPods-CatalogCleanup");
            cleanup.setDaemon(true);
            cleanup.start();
        }

        FetchOutcome res = winner.get();
        if (res != null && res.body != null) {
            return res;
        }
        String err = lastErr.get();
        return new FetchOutcome(null, null, err != null ? err : "Timeout");
    }

    public static SyncResult syncCatalogBlocking(Context ctx, String activeModelName, int activeColorCode) {
        long startMs = System.currentTimeMillis();

        // 1. Race lightweight manifest.json first (<1 KB) for SHA-256 diff & integrity verification
        FetchOutcome manifestRes = fetchFirstValidParallel(REMOTE_MANIFEST_URLS, EdifierModelImageManager::isValidManifestJson);
        JSONObject remoteManifest = null;
        String expProductsSha = "";
        String expSeriesSha = "";
        String expBleSha = "";
        if (manifestRes.body != null) {
            try {
                remoteManifest = new JSONObject(manifestRes.body);
                expProductsSha = remoteManifest.optString("products_sha256", "").trim().toLowerCase(Locale.US);
                expSeriesSha = remoteManifest.optString("series_sha256", "").trim().toLowerCase(Locale.US);
                expBleSha = remoteManifest.optString("ble_filters_sha256", "").trim().toLowerCase(Locale.US);
            } catch (Throwable ignored) {
                remoteManifest = null;
            }
        }

        File localManifestFile = getManifestFile(ctx);
        File localProductsFile = getCatalogFile(ctx);
        File localSeriesFile = getSeriesCatalogFile(ctx);
        File localBleFile = getBleFiltersFile(ctx);

        if (remoteManifest != null
                && !expProductsSha.isEmpty()
                && localManifestFile.exists()
                && localProductsFile.exists()
                && localSeriesFile.exists()
                && localBleFile.exists()) {
            try {
                String localRaw = readFileUtf8(localManifestFile);
                JSONObject localManifest = new JSONObject(localRaw);
                boolean sameProducts = expProductsSha.equalsIgnoreCase(localManifest.optString("products_sha256", ""));
                boolean sameSeries = expSeriesSha.isEmpty()
                        || expSeriesSha.equalsIgnoreCase(localManifest.optString("series_sha256", ""));
                boolean sameBle = expBleSha.isEmpty()
                        || expBleSha.equalsIgnoreCase(localManifest.optString("ble_filters_sha256", ""));
                if (sameProducts && sameSeries && sameBle) {
                    int count = EdifierDeviceDetector.getCatalog(ctx).size();
                    long elapsed = System.currentTimeMillis() - startMs;
                    XposedCompat.log("Catalog already up-to-date (" + count + " models) via " + manifestRes.host + " in " + elapsed + "ms");
                    return new SyncResult(true, count, "UP_TO_DATE", true);
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Fetch products.json, series.json, and ble_filters.json in parallel
        final String fSeriesSha = expSeriesSha;
        final String fBleSha = expBleSha;
        final AtomicReference<FetchOutcome> seriesRef = new AtomicReference<>();
        final AtomicReference<FetchOutcome> bleRef = new AtomicReference<>();

        Thread seriesThread = new Thread(() -> seriesRef.set(
                fetchFirstValidParallel(REMOTE_SERIES_URLS,
                        raw -> isValidJsonArray(raw) && matchesExpectedSha(raw, fSeriesSha))),
                "EdifierPods-SeriesSync");
        seriesThread.setDaemon(true);
        seriesThread.start();

        Thread bleThread = new Thread(() -> bleRef.set(
                fetchFirstValidParallel(REMOTE_BLE_FILTERS_URLS,
                        raw -> isValidBleFiltersJson(raw) && matchesExpectedSha(raw, fBleSha))),
                "EdifierPods-BleFilterSync");
        bleThread.setDaemon(true);
        bleThread.start();

        final String fProductsSha = expProductsSha;
        FetchOutcome prodRes = fetchFirstValidParallel(REMOTE_CATALOG_URLS,
                raw -> isValidProductsCatalogJson(raw) && matchesExpectedSha(raw, fProductsSha));
        if (prodRes.body == null) {
            long elapsed = System.currentTimeMillis() - startMs;
            XposedCompat.log("Catalog sync failed in " + elapsed + "ms: " + prodRes.error);
            return new SyncResult(false, getCatalogCount(ctx), prodRes.error, false);
        }
        if (!writeStringAtomically(localProductsFile, prodRes.body)) {
            return new SyncResult(false, getCatalogCount(ctx), "Write failed", false);
        }

        try { seriesThread.join(2_500L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        FetchOutcome seriesRes = seriesRef.get();
        if (seriesRes != null && seriesRes.body != null) {
            writeStringAtomically(localSeriesFile, seriesRes.body);
        }

        try { bleThread.join(2_500L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        FetchOutcome bleRes = bleRef.get();
        if (bleRes != null && bleRes.body != null) {
            writeStringAtomically(localBleFile, bleRes.body);
        }

        if (manifestRes.body != null && remoteManifest != null) {
            writeStringAtomically(localManifestFile, manifestRes.body);
        }

        EdifierDeviceDetector.reloadCatalog(ctx);
        reloadSeriesCatalog(ctx);

        if (activeModelName != null && !activeModelName.trim().isEmpty()) {
            downloadOfficialModelBlocking(ctx, activeModelName, activeColorCode);
        }
        ConfigStore.sendReloadConfigBroadcast(ctx);
        int count = EdifierDeviceDetector.getCatalog(ctx).size();
        long elapsed = System.currentTimeMillis() - startMs;
        XposedCompat.log("Catalog sync ok: " + count + " models via " + prodRes.host + " in " + elapsed + "ms");
        return new SyncResult(count > 0, count, count > 0 ? "OK" : "Empty catalog", false);
    }

    private static boolean isValidManifestJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject(raw);
            return obj.optInt("schema_version", 0) == 1
                    && !obj.optString("products_sha256", "").trim().isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isValidBleFiltersJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject(raw);
            JSONArray ouis = obj.optJSONArray("edifier_ouis");
            return ouis != null && ouis.length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean matchesExpectedSha(String raw, String expectedHex) {
        if (expectedHex == null || expectedHex.isEmpty()) return true;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return expectedHex.equalsIgnoreCase(sb.toString());
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static String readFileUtf8(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            return new String(readStreamBytes(fis), StandardCharsets.UTF_8);
        }
    }

    private static boolean isValidJsonArray(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        try {
            return new JSONArray(raw).length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isValidProductsCatalogJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        try {
            JSONArray arr = new JSONArray(raw);
            if (arr.length() == 0) return false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && !o.optString("name", "").trim().isEmpty()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void ensureImageAsync(Context ctx, String modelName, int colorCode) {
        if (ctx == null || modelName == null || modelName.trim().isEmpty()) {
            return;
        }
        EdifierDeviceDetector.CatalogProduct p = EdifierDeviceDetector.findProductByName(modelName);
        if (p != null && !p.bundledAsset.isEmpty()) {
            return;
        }
        File target = getCachedModelFile(ctx, modelName, colorCode);
        if (target.exists() && target.length() > 0) {
            return;
        }
        String flightKey = target.getName();
        if (IN_FLIGHT.putIfAbsent(flightKey, Boolean.TRUE) != null) {
            return;
        }
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        EXECUTOR.execute(() -> {
            try {
                downloadOfficialModelBlocking(appCtx, modelName, colorCode);
            } finally {
                IN_FLIGHT.remove(flightKey);
            }
        });
    }

    public static boolean importCustomImage(Context ctx, Uri uri) {
        if (ctx == null || uri == null) return false;
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return false;
            Bitmap decoded = BitmapFactory.decodeStream(is);
            if (decoded == null) return false;
            Bitmap scaled = scaleBitmapToTarget(decoded, 768);
            File out = getCustomOverrideFile(ctx);
            saveBitmapPng(out, scaled);
            if (scaled != null) scaled.recycle();
            return out.exists() && out.length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void clearCustomImage(Context ctx) {
        if (ctx == null) return;
        File f = getCustomOverrideFile(ctx);
        if (f.exists()) f.delete();
    }

    public static String buildModelCacheKey(String modelName, int colorCode) {
        String norm = (modelName == null || modelName.trim().isEmpty())
                ? "edifier"
                : EdifierDeviceDetector.normalizeModelName(modelName);
        String safe = norm.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_");
        if (safe.isEmpty()) safe = "edifier";
        return colorCode >= 0 ? ("edifier_" + safe + "_c" + colorCode) : ("edifier_" + safe);
    }

    public static boolean isAllowedImageUrl(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        try {
            String host = new URL(url).getHost();
            return host != null && host.equalsIgnoreCase(ALLOWED_HOST);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Bitmap scaleBitmapToTarget(Bitmap decoded, int targetSizePx) {
        if (decoded == null) return null;
        int cap = Math.max(128, Math.min(768, targetSizePx));
        int maxDim = Math.max(decoded.getWidth(), decoded.getHeight());
        if (maxDim <= cap) return decoded;
        float scale = (float) cap / (float) maxDim;
        int w = Math.max(1, Math.round(decoded.getWidth() * scale));
        int h = Math.max(1, Math.round(decoded.getHeight() * scale));
        Bitmap scaled = Bitmap.createScaledBitmap(decoded, w, h, true);
        if (scaled != decoded) decoded.recycle();
        return scaled;
    }

    private static byte[] fetchUrlBytes(String url) {
        try {
            byte[] bytes = fetchUrlBytesStrict(url);
            return bytes.length > 0 ? bytes : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] fetchUrlBytesStrict(String url) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Accept", "application/json,*/*");
            conn.setRequestProperty("User-Agent", "EdifierPods-CatalogSync/1.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            return readStreamBytes(conn.getInputStream());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean writeStringAtomically(File out, String content) {
        if (out == null || content == null) return false;
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, out.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        } catch (Throwable ignored) {
            tmp.delete();
            return false;
        }
        if (tmp.renameTo(out)) {
            return true;
        }
        if (out.exists() && out.delete() && tmp.renameTo(out)) {
            return true;
        }
        tmp.delete();
        return false;
    }

    private static byte[] readStreamBytes(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > MAX_BYTES) break;
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static void saveBitmapPng(File out, Bitmap bmp) {
        if (out == null || bmp == null) return;
        File parent = out.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, out.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.flush();
            tmp.renameTo(out);
        } catch (Throwable ignored) {
            tmp.delete();
        }
    }
}
