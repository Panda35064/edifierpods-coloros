package io.github.panda35064.edifierpods;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.os.Build;
import android.os.ParcelUuid;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Edifier device detector, 359-model offline catalog index, BLE manufacturer MAC decoder,
 * and strict Sony-exclusion guard so {@code EdifierPods-ColorOS} and {@code SonyPods-ColorOS}
 * can run simultaneously with zero false positives.
 */
public final class EdifierDeviceDetector {
    public static final String SPP_UUID_STR = "EDF00000-EDFE-DFED-FEDF-EDFEDFEDFEDF";
    public static final UUID SPP_UUID = UUID.fromString(SPP_UUID_STR);
    public static final int DEFAULT_MANUFACTURER_ID = 0x07E0; // Edifier BT SIG / common fallback

    /** Default Edifier MAC OUI prefixes from EC v8.5.8 {@code ProductHelper.DEFAULT_MAC_SEGMENT}. */
    private static final String[] EDIFIER_OUIS = {
            "B4:E7:B3", "5C:C6:E9", "60:F4:3A", "FC:E8:06",
            "0C:AE:BD", "64:68:76", "CC:14:BC", "08:F0:B6",
            "C8:24:78", "6C:16:29", "58:F6:58"
    };

    private static volatile Set<String> sOuiSet = new HashSet<>(Arrays.asList(EDIFIER_OUIS));

    /**
     * Standard Bluetooth SIG / non-exclusive BLE UUIDs present in {@code edifier_official_catalog.json}
     * that collide with unrelated consumer BLE devices (phones, TVs, trackers, watches).
     */
    private static volatile Set<String> sAmbiguousBleUuids = new HashSet<>(Arrays.asList(
            "00001800-0000-1000-8000-00805f9b34fb", // Generic Access Profile (DreamPods)
            "00001801-0000-1000-8000-00805f9b34fb", // Generic Attribute
            "0000180a-0000-1000-8000-00805f9b34fb", // Device Information
            "0000180f-0000-1000-8000-00805f9b34fb", // Battery Service
            "0000fe00-0000-1000-8000-00805f9b34fb", // Comfo CC
            "0000fd00-0000-1000-8000-00805f9b34fb", // NeoDots
            "0000fc00-0000-1000-8000-00805f9b34fb", // Zero Air 2025版
            "0000f500-0000-1000-8000-00805f9b34fb", // Zero Clip
            "0000f700-0000-1000-8000-00805f9b34fb", // G2无线版
            "0000f800-0000-1000-8000-00805f9b34fb", // G2500 BAR
            "0000fb00-0000-1000-8000-00805f9b34fb"  // Halo Soundbar Max
    ));

    private static volatile Set<String> sGenericNonModelNames = new HashSet<>(Arrays.asList(
            "BLE", "BT", "BLUETOOTH", "HEADSET", "HEADPHONES", "EARBUDS", "EARPHONE",
            "AUDIO", "DEVICE", "UNKNOWN", "NULL", "EDIFIER", "漫步者"
    ));

    /** Known unambiguous Edifier brand/line prefixes (NEVER includes bare "WH", "X3", "X5", "ZERO ", "EVO "). */
    private static volatile String[] sSafeNamePrefixes = {
            "EDIFIER", "漫步者", "FIT900", "FIT800", "FIT700", "FITPODS", "FITCLIP",
            "NEOBUDS", "LOLIPODS", "LOLCLIP", "LOLI3", "COMFOBUDS", "COMFOCLIP",
            "COMFOQ", "COMFOFIT", "COMFORUN", "COMFOC", "AIRPULSE", "HECATE",
            "DREAMBUDS", "STAX SPIRIT", "EVOBUDS", "ATOMMAX", "W820NB", "W830NB",
            "W860NB", "W800BT", "W806BT", "W828NB", "W855BT", "W240TN", "W260NC",
            "W280NB", "W200T", "W210BT", "W220T", "W320TN", "W360NB", "W380NB",
            "W600BT", "W700NB", "W780NB", "W790NB", "WH500", "WH700", "WH950",
            "X3S", "X3 AIR", "X3 LITE", "X3 TO-U", "X5 PRO",
            "TWS1", "TWS2", "TWS3", "TWS5", "TWS NB", "TO-U",
            "花再", "ZERO AIR", "ZERO BUDS", "FREE PRO", "EVO PRO", "EVO SPACE"
    };

    /** Result of strict official-parity BLE advertisement matching. */
    public static final class BlePopupMatch {
        public final String classicMac;
        public final String modelName;
        public final CatalogProduct product;
        public final String matchedUuid;

        public BlePopupMatch(String classicMac, String modelName, CatalogProduct product, String matchedUuid) {
            this.classicMac = classicMac;
            this.modelName = modelName;
            this.product = product;
            this.matchedUuid = matchedUuid != null ? matchedUuid : "";
        }
    }

    /** Hard Sony / Apple / competitor exclusion prefixes for dual-module coexistence safety. */
    private static volatile String[] sExcludedCompetitorPrefixes = {
            "WH-", "WF-", "WI-", "LINKBUDS", "ULT WEAR", "SONY", "PULSE ELITE",
            "PULSE EXPLORE", "INZONE", "AIRPODS", "BEATS", "POWERBEATS", "ENC0",
            "OPPO ENCO", "ONEPLUS BUDS", "REALME BUDS"
    };

    public static final class CatalogProduct {
        public final int id;
        public final String name;
        public final String model;
        public final int headsetType; // 2 = Over-Ear, 1 = In-Ear/TWS, etc.
        public final boolean isTws;
        public final int[] series;
        public final int protocolVersion; // -1=AUTO, 1, 2
        public final int encryptionMethod; // -1=AUTO, 0=plain, 16=XOR 0xA5
        public final String sppUuid;
        public final String searchUuid;
        public final String serviceUuid;
        public final String readUuid;
        public final String writeUuid;
        public final String imageUrl;
        public final String bundledAsset;
        public final String controlGuideUrl;
        public final String controlGuideAsset;
        public final String manualUrl;
        public final String descZh;
        public final String highlightsZh;
        public final boolean isFind;
        public final boolean isDrainage;
        public final boolean isVoicePack;
        public final boolean isScreenSetting;
        public final boolean isCaseSetting;
        public final boolean isAiEq;

        public CatalogProduct(JSONObject o) {
            this.id = o.optInt("id", 0);
            this.name = o.optString("name", "").trim();
            this.model = o.optString("model", this.name).trim();
            this.headsetType = o.optInt("headset_type", 0);
            this.isTws = o.optBoolean("is_tws", false);
            JSONArray serArr = o.optJSONArray("series");
            if (serArr != null && serArr.length() > 0) {
                this.series = new int[serArr.length()];
                for (int i = 0; i < serArr.length(); i++) {
                    this.series[i] = serArr.optInt(i, 0);
                }
            } else {
                this.series = new int[0];
            }
            this.protocolVersion = o.optInt("protocol_version", -1);
            this.encryptionMethod = o.optInt("encryption_method", -1);
            this.sppUuid = o.optString("spp_uuid", "").trim();
            this.searchUuid = o.optString("search_uuid", "").trim().toLowerCase(Locale.US);
            this.serviceUuid = o.optString("service_uuid", "").trim().toLowerCase(Locale.US);
            this.readUuid = o.optString("read_uuid", "").trim().toLowerCase(Locale.US);
            this.writeUuid = o.optString("write_uuid", "").trim().toLowerCase(Locale.US);
            this.imageUrl = o.optString("image_url", "").trim();
            String rawBundled = o.optString("bundled_asset", "").trim();
            this.bundledAsset = !rawBundled.isEmpty() ? rawBundled : lookupBundledAsset(this.imageUrl);
            this.controlGuideUrl = o.optString("control_guide_url", "").trim();
            String rawGuideAsset = o.optString("control_guide_asset", "").trim();
            this.controlGuideAsset = !rawGuideAsset.isEmpty() ? rawGuideAsset : lookupBundledAsset(this.controlGuideUrl);
            this.manualUrl = o.optString("manual_url", "").trim();
            this.descZh = o.optString("desc_zh", "").trim();
            this.highlightsZh = o.optString("highlights_zh", "").trim();
            this.isFind = o.optInt("is_find", 0) == 1;
            this.isDrainage = o.optInt("is_drainage", 0) == 1;
            this.isVoicePack = o.optInt("is_voice_pack", 0) == 1;
            this.isScreenSetting = o.optInt("is_screen_setting", 0) == 1;
            this.isCaseSetting = o.optInt("is_case_setting", 0) == 1;
            this.isAiEq = o.optInt("is_ai_eq", 0) == 1;
        }

        public boolean isOverEar() {
            return headsetType == 2 && !isTws;
        }

        public int effectiveProtocolVersion() {
            if (protocolVersion == 1) return EdifierFraming.PROTO_V1;
            if (protocolVersion == 2) return EdifierFraming.PROTO_V2;
            return EdifierFraming.PROTO_AUTO;
        }

        public int effectiveXorMask() {
            return EdifierFraming.xorMaskFromConfig(encryptionMethod);
        }
    }

    private static volatile List<CatalogProduct> sCatalog;
    private static volatile Map<String, CatalogProduct> sByCompactName;
    private static volatile Map<String, CatalogProduct> sBySearchUuid;
    private static volatile Map<String, CatalogProduct> sByServiceUuid;
    private static volatile Map<String, String> sBundledUrlToAsset;
    private static volatile boolean sOverlayChecked;
    private static final Set<String> KNOWN_EDIFIER_MACS = ConcurrentHashMap.newKeySet();
    private static final Object CATALOG_LOCK = new Object();

    private static String lookupBundledAsset(String url) {
        if (url == null || url.isEmpty()) return "";
        Map<String, String> map = getBundledUrlToAssetMap();
        String v = map.get(url);
        return v != null ? v : "";
    }

    private static Map<String, String> getBundledUrlToAssetMap() {
        Map<String, String> map = sBundledUrlToAsset;
        if (map != null) return map;
        synchronized (CATALOG_LOCK) {
            if (sBundledUrlToAsset != null) return sBundledUrlToAsset;
            Map<String, String> built = new HashMap<>();
            try (InputStream is = EdifierDeviceDetector.class.getResourceAsStream("/edifier_official_catalog.json")) {
                if (is != null) {
                    JSONArray arr = new JSONArray(readStreamUtf8(is));
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String imgUrl = o.optString("image_url", "").trim();
                        String imgAsset = o.optString("bundled_asset", "").trim();
                        if (!imgUrl.isEmpty() && !imgAsset.isEmpty()) {
                            built.put(imgUrl, imgAsset);
                        }
                        String gUrl = o.optString("control_guide_url", "").trim();
                        String gAsset = o.optString("control_guide_asset", "").trim();
                        if (!gUrl.isEmpty() && !gAsset.isEmpty()) {
                            built.put(gUrl, gAsset);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            sBundledUrlToAsset = built;
            return built;
        }
    }

    public static void reloadBleFilters(Context ctx) {
        String raw = readBleFiltersJson(ctx);
        if (raw == null || raw.isEmpty()) return;
        try {
            JSONObject obj = new JSONObject(raw);
            Set<String> ouis = readStringSetUpper(obj.optJSONArray("edifier_ouis"));
            Set<String> amb = readStringSetLower(obj.optJSONArray("ambiguous_ble_uuids"));
            Set<String> generic = readStringSetUpper(obj.optJSONArray("generic_non_model_names"));
            String[] safe = readStringArrayUpper(obj.optJSONArray("safe_name_prefixes"));
            String[] excluded = readStringArrayUpper(obj.optJSONArray("excluded_competitor_prefixes"));
            if (!ouis.isEmpty()) sOuiSet = ouis;
            if (!amb.isEmpty()) sAmbiguousBleUuids = amb;
            if (!generic.isEmpty()) sGenericNonModelNames = generic;
            if (safe.length > 0) sSafeNamePrefixes = safe;
            if (excluded.length > 0) sExcludedCompetitorPrefixes = excluded;
            XposedCompat.debug("BLE filters reloaded: ouis=" + sOuiSet.size()
                    + " ambUuids=" + sAmbiguousBleUuids.size()
                    + " safePrefixes=" + sSafeNamePrefixes.length);
        } catch (Throwable ignored) {
        }
    }

    private static String readBleFiltersJson(Context ctx) {
        if (ctx == null) return null;
        if (ConfigStore.PKG_NAME.equals(ctx.getPackageName())) {
            try {
                File f = EdifierModelImageManager.getBleFiltersFile(ctx);
                if (f != null && f.exists() && f.length() > 0) {
                    try (FileInputStream fis = new FileInputStream(f)) {
                        return readStreamUtf8(fis);
                    }
                }
            } catch (Throwable ignored) {
            }
        } else {
            try (InputStream is = ctx.getContentResolver().openInputStream(
                    EdifierAssetProvider.buildCatalogUri("ble_filters"))) {
                if (is != null) {
                    return readStreamUtf8(is);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Set<String> readStringSetUpper(JSONArray arr) {
        Set<String> out = new HashSet<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim().toUpperCase(Locale.US);
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static Set<String> readStringSetLower(JSONArray arr) {
        Set<String> out = new HashSet<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim().toLowerCase(Locale.US);
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static String[] readStringArrayUpper(JSONArray arr) {
        if (arr == null) return new String[0];
        List<String> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim().toUpperCase(Locale.US);
            if (!s.isEmpty()) list.add(s);
        }
        return list.toArray(new String[0]);
    }

    private EdifierDeviceDetector() {
    }

    public static void markKnownEdifier(String mac) {
        if (mac != null && !mac.trim().isEmpty()) {
            KNOWN_EDIFIER_MACS.add(mac.trim().toUpperCase(Locale.US));
        }
    }

    public static boolean isKnownEdifierMac(String mac) {
        return mac != null && !mac.trim().isEmpty()
                && KNOWN_EDIFIER_MACS.contains(mac.trim().toUpperCase(Locale.US));
    }

    public static boolean isEdifierName(String rawName) {
        return isEdifierModelName(rawName);
    }

    public static BluetoothDevice findBondedEdifierDeviceByMac(String mac) {
        if (mac == null || mac.trim().isEmpty()) {
            return null;
        }
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                return null;
            }
            String upper = mac.trim().toUpperCase(Locale.US);
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d != null && upper.equalsIgnoreCase(d.getAddress()) && isEdifierDevice(d)) {
                        return d;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static List<CatalogProduct> getCatalog() {
        ensureCatalogLoaded();
        return sCatalog != null ? sCatalog : Collections.emptyList();
    }

    public static List<CatalogProduct> getCatalog(Context ctx) {
        if (ctx != null && !sOverlayChecked) {
            reloadCatalog(ctx);
        } else {
            ensureCatalogLoaded();
        }
        return sCatalog != null ? sCatalog : Collections.emptyList();
    }

    public static void reloadCatalog(Context ctx) {
        reloadBleFilters(ctx);
        String raw = readCatalogJson(ctx);
        if (raw == null || raw.isEmpty()) {
            ensureCatalogLoaded();
            return;
        }
        // Ensure bundled URL -> asset map is initialized BEFORE parsing pure remote products.json
        getBundledUrlToAssetMap();
        List<CatalogProduct> list = new ArrayList<>();
        Map<String, CatalogProduct> byName = new HashMap<>();
        Map<String, CatalogProduct> bySearch = new HashMap<>();
        Map<String, CatalogProduct> byService = new HashMap<>();
        if (!parseCatalogInto(raw, list, byName, bySearch, byService) || list.isEmpty()) {
            ensureCatalogLoaded();
            return;
        }
        synchronized (CATALOG_LOCK) {
            sCatalog = list;
            sByCompactName = byName;
            sBySearchUuid = bySearch;
            sByServiceUuid = byService;
            if (ctx != null) {
                sOverlayChecked = true;
            }
        }
        XposedCompat.debug("Catalog loaded: " + list.size() + " models (ctx="
                + (ctx != null ? ctx.getPackageName() : "none") + ")");
    }

    private static String readCatalogJson(Context ctx) {
        if (ctx != null) {
            if (ConfigStore.PKG_NAME.equals(ctx.getPackageName())) {
                try {
                    File f = EdifierModelImageManager.getCatalogFile(ctx);
                    if (f != null && f.exists() && f.length() > 0) {
                        try (FileInputStream fis = new FileInputStream(f)) {
                            String s = readStreamUtf8(fis);
                            if (!s.isEmpty()) return s;
                        }
                    }
                } catch (Throwable ignored) {
                }
            } else {
                try (InputStream is = ctx.getContentResolver().openInputStream(
                        EdifierAssetProvider.buildCatalogUri("products"))) {
                    if (is != null) {
                        String s = readStreamUtf8(is);
                        if (!s.isEmpty()) return s;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        try (InputStream is = EdifierDeviceDetector.class.getResourceAsStream("/edifier_official_catalog.json")) {
            if (is != null) {
                return readStreamUtf8(is);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readStreamUtf8(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] tmp = new byte[8192];
        int n;
        while ((n = is.read(tmp)) != -1) {
            baos.write(tmp, 0, n);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static boolean parseCatalogInto(
            String raw,
            List<CatalogProduct> list,
            Map<String, CatalogProduct> byName,
            Map<String, CatalogProduct> bySearch,
            Map<String, CatalogProduct> byService
    ) {
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                CatalogProduct p = new CatalogProduct(o);
                list.add(p);
                String cn = compactName(p.name);
                if (!cn.isEmpty() && !byName.containsKey(cn)) {
                    byName.put(cn, p);
                }
                String cm = compactName(p.model);
                if (!cm.isEmpty() && !byName.containsKey(cm)) {
                    byName.put(cm, p);
                }
                if (!p.searchUuid.isEmpty() && !bySearch.containsKey(p.searchUuid)) {
                    bySearch.put(p.searchUuid, p);
                }
                if (!p.serviceUuid.isEmpty() && !byService.containsKey(p.serviceUuid)) {
                    byService.put(p.serviceUuid, p);
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void ensureCatalogLoaded() {
        if (sCatalog != null) {
            return;
        }
        synchronized (CATALOG_LOCK) {
            if (sCatalog != null) {
                return;
            }
            List<CatalogProduct> list = new ArrayList<>();
            Map<String, CatalogProduct> byName = new HashMap<>();
            Map<String, CatalogProduct> bySearch = new HashMap<>();
            Map<String, CatalogProduct> byService = new HashMap<>();
            try (InputStream is = EdifierDeviceDetector.class.getResourceAsStream("/edifier_official_catalog.json")) {
                if (is != null) {
                    parseCatalogInto(readStreamUtf8(is), list, byName, bySearch, byService);
                }
            } catch (Throwable ignored) {
            }
            sCatalog = list;
            sByCompactName = byName;
            sBySearchUuid = bySearch;
            sByServiceUuid = byService;
        }
    }

    /** Strips Bluetooth branding prefixes/suffixes without mutating model numbers. */
    public static String normalizeModelName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        s = s.replaceFirst("(?i)^(?:LE[-_\\s]+|EDIFIER\\s+)", "").trim();
        s = s.replaceFirst("(?i)\\s+(?:Hands[- ]Free|Audio|AG|Stereo)$", "").trim();
        return s;
    }

    public static String compactName(String raw) {
        if (raw == null) return "";
        return normalizeModelName(raw)
                .toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9\\u4e00-\\u9fa5]+", "");
    }

    public static boolean isExcludedCompetitorName(String rawName) {
        if (rawName == null) return false;
        String up = rawName.trim().toUpperCase(Locale.US);
        if (up.isEmpty()) return false;
        for (String pfx : sExcludedCompetitorPrefixes) {
            if (up.startsWith(pfx)) {
                return true;
            }
        }
        // Extra safety for Sony models with "WH" followed by digits+XM or hyphen
        if (up.matches("^WH-?\\d{3,4}XM\\d.*")) {
            return true;
        }
        if (up.matches("^WF-?\\d{3,4}XM\\d.*")) {
            return true;
        }
        return false;
    }

    public static boolean isEdifierOui(String mac) {
        if (mac == null || mac.length() < 8) {
            return false;
        }
        String pfx = mac.trim().toUpperCase(Locale.US).substring(0, 8);
        return sOuiSet.contains(pfx);
    }

    public static boolean isAmbiguousBleUuid(String uuidStr) {
        if (uuidStr == null || uuidStr.trim().isEmpty()) {
            return true;
        }
        return sAmbiguousBleUuids.contains(uuidStr.trim().toLowerCase(Locale.US));
    }

    public static boolean isGenericNonModelName(String raw) {
        if (raw == null) {
            return true;
        }
        String s = raw.trim();
        if (s.length() < 3) {
            return true;
        }
        String up = s.toUpperCase(Locale.US);
        return sGenericNonModelNames.contains(up);
    }

    /**
     * Strict BLE advertisement matcher mirroring EC v8.5.8 {@code PorchDeviceScanner.handleBleDeviceFound}:
     * <ol>
     *   <li>Enforces close-proximity RSSI threshold.</li>
     *   <li>Excludes competitor devices (Sony/Apple/etc.).</li>
     *   <li>Requires an Edifier OUI MAC (either decoded from Manufacturer Specific Data or from scan address).</li>
     *   <li>Matches catalog {@code search_uuid} (never trusting ambiguous SIG UUIDs alone) or valid Edifier model name.</li>
     * </ol>
     */
    public static BlePopupMatch matchEdifierBleAdvertisement(
            String scanDeviceMac,
            String devName,
            List<String> serviceUuids,
            int[] companyIds,
            byte[][] mfgPayloads,
            int rssi,
            int minRssi
    ) {
        if (rssi < minRssi) {
            return null;
        }
        if (isExcludedCompetitorName(devName)) {
            return null;
        }

        // 1) Decode Classic MAC from Manufacturer Specific Data first (handles rotating BLE random addresses)
        String advertisedMac = "";
        boolean macFromMfg = false;
        if (companyIds != null && mfgPayloads != null) {
            int len = Math.min(companyIds.length, mfgPayloads.length);
            for (int i = 0; i < len; i++) {
                String decoded = extractClassicMacFromMfgData(companyIds[i], mfgPayloads[i], DEFAULT_MANUFACTURER_ID);
                if (decoded != null && isEdifierOui(decoded)) {
                    advertisedMac = decoded;
                    macFromMfg = true;
                    break;
                }
            }
        }

        // 2) HARD GATE matching EC v8.5.8 PorchDeviceScanner: reject non-Edifier OUI immediately
        String verifiedMac = advertisedMac;
        if (verifiedMac.isEmpty() && scanDeviceMac != null && isEdifierOui(scanDeviceMac)) {
            verifiedMac = scanDeviceMac.trim().toUpperCase(Locale.US);
        }
        if (verifiedMac.isEmpty()) {
            return null;
        }

        // 3) Resolve product via search_uuid (prefer non-ambiguous UUIDs; ambiguous requires mfg MAC or valid Edifier name)
        boolean validEdifierName = devName != null && isEdifierModelName(devName);
        CatalogProduct matched = null;
        String matchedUuid = "";
        CatalogProduct ambiguousCandidate = null;
        String ambiguousUuid = "";

        if (serviceUuids != null) {
            for (String rawUuid : serviceUuids) {
                if (rawUuid == null || rawUuid.trim().isEmpty()) continue;
                String u = rawUuid.trim().toLowerCase(Locale.US);
                CatalogProduct p = findProductBySearchUuid(u);
                if (p == null) continue;
                if (!isAmbiguousBleUuid(u)) {
                    matched = p;
                    matchedUuid = u;
                    break;
                } else if (ambiguousCandidate == null) {
                    ambiguousCandidate = p;
                    ambiguousUuid = u;
                }
            }
        }
        if (matched == null && ambiguousCandidate != null && (macFromMfg || validEdifierName)) {
            matched = ambiguousCandidate;
            matchedUuid = ambiguousUuid;
        }

        // 4) Fallback to valid Edifier model name
        if (matched == null && validEdifierName) {
            matched = findProductByName(devName);
        }
        if (matched == null && !validEdifierName) {
            return null;
        }

        String modelName = matched != null ? matched.name : normalizeModelName(devName);
        if (isGenericNonModelName(modelName)) {
            return null;
        }
        return new BlePopupMatch(verifiedMac, modelName, matched, matchedUuid);
    }

    public static String effectiveDeviceName(BluetoothDevice device) {
        if (device == null) {
            return "";
        }
        String name = "";
        try {
            String raw = device.getName();
            if (raw != null) {
                name = raw.trim();
            }
        } catch (Throwable ignored) {
        }
        String alias = "";
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                String rawAlias = device.getAlias();
                if (rawAlias != null) {
                    alias = rawAlias.trim();
                }
            } catch (Throwable ignored) {
            }
        }
        if (name.isEmpty()) {
            return alias;
        }
        if (!isEdifierModelName(name) && !alias.isEmpty() && isEdifierModelName(alias)) {
            return alias;
        }
        return name;
    }

    public static boolean isDeviceConnectedReflect(BluetoothDevice dev) {
        if (dev == null) {
            return false;
        }
        try {
            Object res = dev.getClass().getMethod("isConnected").invoke(dev);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean hasEdifierSppUuid(BluetoothDevice device) {
        if (device == null) return false;
        try {
            ParcelUuid[] uuids = device.getUuids();
            if (uuids == null) return false;
            for (ParcelUuid pu : uuids) {
                if (pu == null || pu.getUuid() == null) continue;
                String u = pu.getUuid().toString().toUpperCase(Locale.US);
                String uLow = u.toLowerCase(Locale.US);
                if (SPP_UUID_STR.equals(u)
                        || "DFEFEDFE-DFED-FEDF-EDFE-DFEF0000F0ED".equals(u)
                        || u.startsWith("EDF00000-")
                        || (uLow.startsWith("4809") && uLow.endsWith("-1a48-11e9-ab14-d663bd873d93"))
                        || findProductBySearchUuid(uLow) != null
                        || findProductByServiceUuid(uLow) != null) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** Finds a catalog entry by exact model name, normalized name, or safe substring (>=4 chars). */
    public static CatalogProduct findProductByName(String rawName) {
        if (rawName == null || rawName.trim().isEmpty()) {
            return null;
        }
        if (isExcludedCompetitorName(rawName)) {
            return null;
        }
        ensureCatalogLoaded();
        String c = compactName(rawName);
        if (c.isEmpty()) {
            return null;
        }
        CatalogProduct exact = sByCompactName != null ? sByCompactName.get(c) : null;
        if (exact != null) {
            return exact;
        }
        // Safe longest-match substring (require >= 4 chars so "V3", "B1", "M0" never false-match)
        CatalogProduct best = null;
        int bestLen = 0;
        if (sCatalog != null) {
            for (CatalogProduct p : sCatalog) {
                String pc = compactName(p.name);
                if (pc.length() < 4) {
                    continue;
                }
                if (c.contains(pc) && pc.length() > bestLen) {
                    best = p;
                    bestLen = pc.length();
                }
            }
        }
        return best;
    }

    public static CatalogProduct findProductBySearchUuid(String uuidStr) {
        if (uuidStr == null || uuidStr.trim().isEmpty()) return null;
        ensureCatalogLoaded();
        return sBySearchUuid != null ? sBySearchUuid.get(uuidStr.trim().toLowerCase(Locale.US)) : null;
    }

    public static CatalogProduct findProductByServiceUuid(String uuidStr) {
        if (uuidStr == null || uuidStr.trim().isEmpty()) return null;
        ensureCatalogLoaded();
        return sByServiceUuid != null ? sByServiceUuid.get(uuidStr.trim().toLowerCase(Locale.US)) : null;
    }

    public static boolean isEdifierDevice(BluetoothDevice device) {
        if (device == null) return false;
        String name = null;
        String alias = null;
        String mac = null;
        try {
            name = device.getName();
            mac = device.getAddress();
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                alias = device.getAlias();
            } catch (Throwable ignored) {
            }
        }
        if (isExcludedCompetitorName(name) || isExcludedCompetitorName(alias)) {
            return false;
        }
        if (isKnownEdifierMac(mac)) {
            return true;
        }
        if (hasEdifierSppUuid(device) || isEdifierOui(mac)
                || isEdifierModelName(name) || isEdifierModelName(alias)) {
            markKnownEdifier(mac);
            return true;
        }
        return false;
    }

    public static boolean isEdifierMacOrBonded(BluetoothDevice device) {
        return isEdifierDevice(device);
    }

    /**
     * Pure name-based matcher safe for unit testing and ColorOS UI hooks.
     * Strictly excludes Sony (WH-*, WF-*, WI-*, LinkBuds, ULT WEAR), AirPods, etc.
     * Never matches bare 2-char codes like "V3", "B1", "B2", "M0" without an "EDIFIER" prefix.
     */
    public static boolean isEdifierModelName(String rawName) {
        if (rawName == null) return false;
        String trimmed = rawName.trim();
        if (trimmed.isEmpty()) return false;
        if (isExcludedCompetitorName(trimmed)) {
            return false;
        }
        String normalized = normalizeModelName(trimmed);
        if (isGenericNonModelName(normalized)) {
            return false;
        }
        String up = trimmed.toUpperCase(Locale.US);
        for (String pfx : sSafeNamePrefixes) {
            if (up.startsWith(pfx)) {
                return true;
            }
        }
        CatalogProduct p = findProductByName(trimmed);
        return p != null && compactName(p.name).length() >= 4;
    }

    /**
     * Determines whether a device model is an Edifier over-ear headphone (e.g. Fit900NB Turbo,
     * Fit900NB, WH950NB, W820NB, W830NB, STAX SPIRIT S3/S5). Returns {@code false} for all
     * Sony, Apple, and other non-Edifier models.
     */
    public static boolean isEdifierOverEarModel(String modelName) {
        if (modelName == null || modelName.trim().isEmpty()) {
            return false;
        }
        if (isExcludedCompetitorName(modelName)) {
            return false;
        }
        CatalogProduct p = findProductByName(modelName);
        if (p != null) {
            return p.isOverEar();
        }
        String up = normalizeModelName(modelName).toUpperCase(Locale.US);
        return up.startsWith("FIT900")
                || up.startsWith("FIT800")
                || up.startsWith("FIT700")
                || up.startsWith("W820NB")
                || up.startsWith("W830NB")
                || up.startsWith("W860NB")
                || up.startsWith("W800BT")
                || up.startsWith("W700NB")
                || up.startsWith("W780NB")
                || up.startsWith("W790NB")
                || up.startsWith("WH500")
                || up.startsWith("WH700")
                || up.startsWith("WH950")
                || up.startsWith("STAX SPIRIT")
                || up.startsWith("ATOMMAX");
    }

    /**
     * Decodes a 6-byte Classic Bluetooth MAC address from Edifier BLE Manufacturer Specific Data,
     * matching {@code BLEManager.getManufacturerDeviceMac} in EC v8.5.8:
     * if {@code companyId != edifierManufacturerID}, prepends {@code [companyLo, companyHi]} + {@code data[0..3]}.
     */
    public static String extractClassicMacFromMfgData(int companyId, byte[] data, int edifierMfgId) {
        if (data == null || data.length < 4) {
            return null;
        }
        byte[] mac = new byte[6];
        if (companyId != edifierMfgId && companyId >= 0) {
            mac[0] = (byte) (companyId & 0xFF);
            mac[1] = (byte) ((companyId >> 8) & 0xFF);
            System.arraycopy(data, 0, mac, 2, 4);
        } else if (data.length >= 6) {
            System.arraycopy(data, 0, mac, 0, 6);
        } else {
            return null;
        }
        // Reject all-zero or broadcast MAC
        boolean anyNonZero = false;
        boolean allFf = true;
        for (byte b : mac) {
            int v = b & 0xFF;
            if (v != 0) anyNonZero = true;
            if (v != 0xFF) allFf = false;
        }
        if (!anyNonZero || allFf) {
            return null;
        }
        return String.format(Locale.US, "%02X:%02X:%02X:%02X:%02X:%02X",
                mac[0] & 0xFF, mac[1] & 0xFF, mac[2] & 0xFF,
                mac[3] & 0xFF, mac[4] & 0xFF, mac[5] & 0xFF);
    }

    public static String formatMac(byte[] b, int offset) {
        if (b == null || offset < 0 || offset + 6 > b.length) {
            return "";
        }
        return String.format(Locale.US, "%02X:%02X:%02X:%02X:%02X:%02X",
                b[offset] & 0xFF, b[offset + 1] & 0xFF, b[offset + 2] & 0xFF,
                b[offset + 3] & 0xFF, b[offset + 4] & 0xFF, b[offset + 5] & 0xFF);
    }

    public static byte[] parseMacBytes(String mac) {
        if (mac == null) return null;
        String clean = mac.trim().replace(":", "").replace("-", "");
        if (clean.length() != 12) return null;
        byte[] out = new byte[6];
        try {
            for (int i = 0; i < 6; i++) {
                out[i] = (byte) Integer.parseInt(clean.substring(i * 2, i * 2 + 2), 16);
            }
            return out;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
