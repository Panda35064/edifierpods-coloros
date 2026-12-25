package io.github.panda35064.edifierpods;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Resolves Edifier product artwork, control guide diagrams, and series metadata.
 * Priority: user custom PNG -> cached local file -> APK-bundled OSS WebP (instant offline!)
 * -> online {@code edifier-provider-oss.edifier.com} fallback.
 */
public final class EdifierModelImageManager {
    private static final String ALLOWED_HOST = "edifier-provider-oss.edifier.com";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final int MAX_BYTES = 6 * 1024 * 1024;

    private static volatile JSONArray sSeriesCatalog;

    private EdifierModelImageManager() {
    }

    public static final class SyncResult {
        public final boolean ok;
        public final int count;
        public final String message;

        public SyncResult(boolean ok, int count, String message) {
            this.ok = ok;
            this.count = count;
            this.message = message;
        }
    }

    public static File getArtworkDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "artwork");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static File getCustomOverrideFile(Context ctx) {
        return new File(getArtworkDir(ctx), "custom_override.png");
    }

    public static boolean hasCustomOverride(Context ctx) {
        File f = getCustomOverrideFile(ctx);
        return f.exists() && f.length() > 0;
    }

    public static int getCatalogCount(Context ctx) {
        return EdifierDeviceDetector.getCatalog().size();
    }

    public static int getSeriesCount() {
        JSONArray arr = getSeriesCatalog();
        return arr != null ? arr.length() : 0;
    }

    public static JSONArray getSeriesCatalog() {
        if (sSeriesCatalog != null) return sSeriesCatalog;
        synchronized (EdifierModelImageManager.class) {
            if (sSeriesCatalog != null) return sSeriesCatalog;
            try (InputStream is = EdifierModelImageManager.class.getResourceAsStream("/edifier_series_catalog.json")) {
                if (is != null) {
                    sSeriesCatalog = new JSONArray(new String(readStreamBytes(is), StandardCharsets.UTF_8));
                    return sSeriesCatalog;
                }
            } catch (Throwable ignored) {
            }
            sSeriesCatalog = new JSONArray();
            return sSeriesCatalog;
        }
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
        EdifierDeviceDetector.CatalogProduct p = EdifierDeviceDetector.findProductByName(modelName);
        if (p == null) {
            p = EdifierDeviceDetector.findProductByName("Fit900NB Turbo");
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

    public static SyncResult syncCatalogBlocking(Context ctx, String activeModelName, int activeColorCode) {
        int count = getCatalogCount(ctx);
        if (activeModelName != null && !activeModelName.trim().isEmpty()) {
            downloadOfficialModelBlocking(ctx, activeModelName, activeColorCode);
        }
        return new SyncResult(count > 0, count, count > 0 ? "Bundled " + count + " models" : "Empty catalog");
    }

    public static void ensureImageAsync(Context ctx, String modelName, int colorCode) {
        // Offline-bundled WebPs require no background network sync on cold start.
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
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 300) return null;
            return readStreamBytes(conn.getInputStream());
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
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
