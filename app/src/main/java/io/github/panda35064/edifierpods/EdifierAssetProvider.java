package io.github.panda35064.edifierpods;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Isolated read-only ContentProvider ({@code io.github.panda35064.edifierpods.assets})
 * serving APK-bundled Edifier OSS WebP artwork, custom PNG overrides, and popup themes
 * across SELinux boundaries to ColorOS system packages.
 */
public final class EdifierAssetProvider extends ContentProvider {
    public static final String AUTHORITY = ConfigStore.PKG_NAME + ".assets";
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService DIRECT_FETCH_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "EdifierPods-DirectArt");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, Boolean> IN_FLIGHT = new ConcurrentHashMap<>();
    private static final LruCache<String, Bitmap> MEM_CACHE = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value != null ? value.getAllocationByteCount() : 1;
        }
    };

    public static Uri buildArtworkUri(String modelName, int colorCode) {
        String safe = (modelName == null || modelName.trim().isEmpty())
                ? "Fit900NB Turbo"
                : EdifierDeviceDetector.normalizeModelName(modelName);
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("artwork")
                .appendPath(safe)
                .appendQueryParameter("color", String.valueOf(colorCode))
                .build();
    }

    public static Uri buildCustomUri() {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("custom")
                .build();
    }

    public static Uri buildThemeSlotUri(String slot) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("theme")
                .appendPath(slot != null ? slot : "meta")
                .build();
    }

    public static Uri buildCatalogUri(String kind) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath("catalog")
                .appendPath(kind != null ? kind : "products")
                .build();
    }

    public static Bitmap loadBitmap(Context ctx, String modelName, int colorCode, String customUriStr, int targetSizePx) {
        return loadBitmap(ctx, modelName, colorCode, customUriStr, targetSizePx, null);
    }

    public static Bitmap loadBitmap(
            Context ctx,
            String modelName,
            int colorCode,
            String customUriStr,
            int targetSizePx,
            Runnable onLoaded
    ) {
        if (ctx != null) {
            boolean onMainThread = Looper.myLooper() == Looper.getMainLooper();
            if (customUriStr != null && !customUriStr.trim().isEmpty()) {
                String customKey = "custom:" + targetSizePx;
                Bitmap memCustom = getMemCached(customKey);
                if (memCustom != null) return memCustom;
                File customCache = getCallerCacheFile(ctx, modelName, colorCode, true);
                Bitmap cachedCustom = decodeCallerCacheFile(customCache);
                if (cachedCustom != null) {
                    putMemCached(customKey, cachedCustom);
                    return cachedCustom;
                }
                if (!onMainThread) {
                    Bitmap ipcCustom = decodeFromProviderUri(ctx, buildCustomUri(), targetSizePx);
                    if (ipcCustom != null) {
                        writeCallerCacheBitmap(customCache, ipcCustom);
                        putMemCached(customKey, ipcCustom);
                        return ipcCustom;
                    }
                }
            }

            String safeKey = buildSafeModelKey(modelName);
            String memKey = "art:" + safeKey + ":" + colorCode + ":" + targetSizePx;
            Bitmap mem = getMemCached(memKey);
            if (mem != null) return mem;

            File localCache = getCallerCacheFile(ctx, modelName, colorCode, false);
            Bitmap cached = decodeCallerCacheFile(localCache);
            if (cached != null) {
                putMemCached(memKey, cached);
                return cached;
            }

            // Instant zero-network offline bundled WebP directly from APK resources!
            Bitmap bundled = EdifierModelImageManager.loadBundledModelBitmap(modelName, targetSizePx);
            if (bundled != null) {
                putMemCached(memKey, bundled);
                return bundled;
            }

            if (onMainThread) {
                scheduleAsyncFetch(ctx, modelName, colorCode, targetSizePx, localCache, memKey, onLoaded);
            } else {
                Bitmap ipc = decodeFromProviderUri(ctx, buildArtworkUri(modelName, colorCode), targetSizePx);
                if (ipc != null) {
                    writeCallerCacheBitmap(localCache, ipc);
                    putMemCached(memKey, ipc);
                    return ipc;
                }
                Bitmap direct = EdifierModelImageManager.downloadOfficialBitmapDirect(ctx, modelName, colorCode, targetSizePx);
                if (direct != null) {
                    writeCallerCacheBitmap(localCache, direct);
                    putMemCached(memKey, direct);
                    return direct;
                }
            }
        }
        return EdifierArtworkFallback.createFallbackBitmap(modelName, colorCode, targetSizePx);
    }

    private static Bitmap getMemCached(String key) {
        Bitmap b = MEM_CACHE.get(key);
        if (b != null && b.isRecycled()) {
            MEM_CACHE.remove(key);
            return null;
        }
        return b;
    }

    private static void putMemCached(String key, Bitmap bmp) {
        if (key != null && bmp != null && !bmp.isRecycled()) {
            MEM_CACHE.put(key, bmp);
        }
    }

    private static void scheduleAsyncFetch(
            Context ctx, String modelName, int colorCode, int targetSizePx,
            File cacheFile, String memKey, Runnable onLoaded
    ) {
        if (cacheFile == null) return;
        String key = cacheFile.getAbsolutePath();
        if (IN_FLIGHT.putIfAbsent(key, Boolean.TRUE) != null) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        DIRECT_FETCH_EXEC.execute(() -> {
            try {
                Bitmap bmp = decodeFromProviderUri(appCtx, buildArtworkUri(modelName, colorCode), targetSizePx);
                if (bmp == null) {
                    bmp = EdifierModelImageManager.downloadOfficialBitmapDirect(appCtx, modelName, colorCode, targetSizePx);
                }
                if (bmp != null) {
                    writeCallerCacheBitmap(cacheFile, bmp);
                    putMemCached(memKey, bmp);
                    if (onLoaded != null) MAIN_HANDLER.post(onLoaded);
                }
            } finally {
                IN_FLIGHT.remove(key);
            }
        });
    }

    private static String buildSafeModelKey(String modelName) {
        String norm = (modelName == null || modelName.trim().isEmpty())
                ? "edifier"
                : EdifierDeviceDetector.normalizeModelName(modelName);
        String safe = norm.toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_");
        return safe.isEmpty() ? "edifier" : safe;
    }

    private static File getCallerCacheFile(Context ctx, String modelName, int colorCode, boolean isCustom) {
        try {
            File dir = new File(ctx.getCacheDir(), "edifierpods_art");
            if (isCustom) return new File(dir, "custom.png");
            return new File(dir, "art_" + buildSafeModelKey(modelName) + "_" + colorCode + ".png");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeCallerCacheBitmap(File file, Bitmap bmp) {
        if (file == null || bmp == null) return;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(parent, file.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.flush();
            }
            if (!tmp.renameTo(file)) tmp.delete();
        } catch (Throwable ignored) {
        }
    }

    private static Bitmap decodeCallerCacheFile(File file) {
        if (file == null || !file.exists() || file.length() <= 0) return null;
        try {
            return BitmapFactory.decodeFile(file.getAbsolutePath());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeFromProviderUri(Context ctx, Uri uri, int targetSizePx) {
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) return null;
            return EdifierModelImageManager.scaleBitmapToTarget(BitmapFactory.decodeStream(is), targetSizePx);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (uri == null || (mode != null && !"r".equals(mode))) {
            throw new FileNotFoundException("Read-only provider");
        }
        Context ctx = getContext();
        if (ctx == null) throw new FileNotFoundException("No context");
        List<String> segs = uri.getPathSegments();
        if (segs.isEmpty()) throw new FileNotFoundException("Empty path");
        String kind = segs.get(0);
        if ("custom".equals(kind)) {
            File f = EdifierModelImageManager.getCustomOverrideFile(ctx);
            if (f.exists() && f.length() > 0) {
                return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            throw new FileNotFoundException("No custom image");
        }
        if ("theme".equals(kind) && segs.size() >= 2) {
            File f = PopupThemeManager.getActiveSlotFile(ctx, segs.get(1));
            if (f != null && f.exists() && f.length() > 0) {
                return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            throw new FileNotFoundException("Theme slot unavailable");
        }
        if ("catalog".equals(kind) && segs.size() >= 2) {
            String sub = segs.get(1);
            File f = null;
            if ("products".equals(sub)) {
                f = EdifierModelImageManager.getCatalogFile(ctx);
            } else if ("series".equals(sub)) {
                f = EdifierModelImageManager.getSeriesCatalogFile(ctx);
            } else if ("ble_filters".equals(sub)) {
                f = EdifierModelImageManager.getBleFiltersFile(ctx);
            }
            if (f != null && f.exists() && f.length() > 0) {
                return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            throw new FileNotFoundException("Catalog overlay unavailable");
        }
        if ("artwork".equals(kind) && segs.size() >= 2) {
            String model = segs.get(1);
            int color = -1;
            String rawColor = uri.getQueryParameter("color");
            if (rawColor != null) {
                try {
                    color = Integer.parseInt(rawColor);
                } catch (NumberFormatException ignored) {
                }
            }
            File f = EdifierModelImageManager.getCachedModelFile(ctx, model, color);
            if (f.exists() && f.length() > 0) {
                return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
            }
            if (EdifierModelImageManager.downloadOfficialModelBlocking(ctx, model, color)) {
                f = EdifierModelImageManager.getCachedModelFile(ctx, model, color);
                if (f.exists() && f.length() > 0) {
                    return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                }
            }
            throw new FileNotFoundException("Artwork unavailable");
        }
        throw new FileNotFoundException("Unsupported path: " + uri);
    }

    @Override
    public String getType(Uri uri) {
        if (uri != null) {
            List<String> segs = uri.getPathSegments();
            if (segs.size() >= 1 && "catalog".equals(segs.get(0))) {
                return "application/json";
            }
            if (segs.size() >= 2 && "theme".equals(segs.get(0))) {
                String slot = segs.get(1);
                if ("meta".equals(slot)) return "application/json";
                Context ctx = getContext();
                File f = ctx != null ? PopupThemeManager.getActiveSlotFile(ctx, slot) : null;
                if (f != null) {
                    String n = f.getName().toLowerCase(Locale.US);
                    if (n.endsWith(".mp4")) return "video/mp4";
                    if (n.endsWith(".mp3")) return "audio/mpeg";
                    if (n.endsWith(".json")) return "application/json";
                    if (n.endsWith(".webp")) return "image/webp";
                    if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
                }
            }
        }
        return "image/png";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        if (uri == null) return null;
        List<String> segs = uri.getPathSegments();
        Context ctx = getContext();
        if (ctx != null && segs.size() >= 2 && "theme".equals(segs.get(0)) && "status".equals(segs.get(1))) {
            PopupThemeManager.PopupThemeMeta meta = PopupThemeManager.readActiveMeta(ctx);
            ConfigStore.SettingsData sd = ConfigStore.loadFromPrefs(ConfigStore.openAppPrefs(ctx).prefs);
            MatrixCursor mc = new MatrixCursor(new String[]{"themeId", "title", "versionTs", "renderMode", "sound"});
            mc.addRow(new Object[]{
                    (meta != null && meta.themeId != null) ? meta.themeId : "",
                    (meta != null && meta.title != null) ? meta.title : "",
                    meta != null ? meta.versionTs : sd.popupThemeVersion,
                    ConfigStore.normalizePopupThemeRenderMode(sd.popupThemeRenderMode),
                    sd.popupThemeSound ? 1 : 0
            });
            return mc;
        }
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
