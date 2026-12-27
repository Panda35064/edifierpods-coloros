package io.github.panda35064.edifierpods;

import android.app.ActivityManager;
import android.app.Application;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothCodecConfig;
import android.bluetooth.BluetoothCodecStatus;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.SparseArray;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hooks {@code com.android.bluetooth} to detect connected Edifier headsets (e.g. Fit900NB Turbo),
 * manage RFCOMM/BLE-GATT {@link EdifierSession} instances, bridge live battery/ANC/Spatial Audio
 * state into ColorOS native {@code AirPodsManager} via {@link ColorOsNativeAirPodsBridge},
 * decode BLE open-case advertisements, and handle cross-process commands with zero conflict
 * against {@code SonyPods-ColorOS} or Sony/Apple devices.
 */
public final class BluetoothHook {
    private static final String ACTION_A2DP_CODEC_CONFIG_CHANGED =
            "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED";
    private static final String ACTION_BATTERY_LEVEL_CHANGED =
            "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    private static final String EXTRA_BATTERY_LEVEL =
            "android.bluetooth.device.extra.BATTERY_LEVEL";
    private static final long POPUP_COOLDOWN_MS = 15_000L;
    private static final long DISMISS_COOLDOWN_MS = 60_000L;
    private static final long PER_MAC_UNBONDED_COOLDOWN_MS = 180_000L;
    private static final long PER_MAC_BONDED_COOLDOWN_MS = 30_000L;
    private static final long DISMISS_MAC_COOLDOWN_MS = 1_800_000L;
    private static final int OPEN_CASE_MIN_RSSI = -52;

    private static volatile boolean sInstalled;
    private static volatile Context sContext;
    private static volatile ConfigStore.HookConfig sCfg;
    private static volatile Object sAdapterService;
    private static volatile Object sA2dpService;
    private static volatile BluetoothA2dp sA2dpProxy;
    private static volatile boolean sProxyBinding;
    private static volatile boolean sHandoverActive;
    private static volatile Runnable sPendingHandoverResume;
    private static final long HANDOVER_RESUME_DEBOUNCE_MS = 1500L;
    private static volatile String sActiveMac = "";
    private static volatile String sLastLoggedCodecKey = "";
    private static volatile String sLastAutoSyncedCodecKey = "";
    private static volatile Runnable sPendingSampleRateSync;
    private static volatile long sLastPopupMs;
    private static volatile long sDismissSuppressUntilMs;
    private static volatile boolean sBleScanActive;
    private static volatile ScanCallback sBleCallback;

    private static final Map<String, Long> PER_MAC_LAST_POPUP_MS = new ConcurrentHashMap<>();
    private static final Map<String, Long> PER_MAC_DISMISS_UNTIL_MS = new ConcurrentHashMap<>();
    private static final Map<String, EdifierSession> SESSIONS = new ConcurrentHashMap<>();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile boolean sReceiversRegistered;

    private BluetoothHook() {
    }

    public static boolean isPairingScanActive() {
        return sBleScanActive;
    }

    public static void install(ClassLoader cl, final ConfigStore.HookConfig cfg) {
        if (sInstalled) {
            return;
        }
        sInstalled = true;
        sCfg = cfg;

        // Wire native ColorOS AirPodsManager bridge inside com.android.bluetooth
        ColorOsNativeAirPodsBridge.install(cl, cfg, new ColorOsNativeAirPodsBridge.NativeControlCallback() {
            @Override
            public void onNoiseModeRequested(BluetoothDevice device, int ancMode) {
                EdifierSession s = resolveSession(safeAddress(device));
                if (s != null) {
                    s.setSimpleAncMode(ancMode);
                }
            }

            @Override
            public void onSpeakToChatRequested(BluetoothDevice device, boolean enabled) {
                EdifierSession s = resolveSession(safeAddress(device));
                if (s != null) {
                    s.setSpatialAudio(enabled);
                }
            }
        });

        try {
            Class<?> adapterSvc = XposedCompat.findClassIfExists(
                    "com.android.bluetooth.btservice.AdapterService", cl);
            if (adapterSvc != null) {
                XposedCompat.hookAllMethods(adapterSvc, "onCreate", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        sAdapterService = param.thisObject;
                        if (param.thisObject instanceof Context) {
                            attachContext((Context) param.thisObject);
                        }
                        ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
                        scheduleProbeBurst(200L, 1500L, 4000L);
                    }
                });
                XposedCompat.hookAllMethods(adapterSvc, "onDestroy", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                        stopBlePopupScan();
                        closeAllSessions();
                        sAdapterService = null;
                    }
                });
            }

            Class<?> a2dpCls = XposedCompat.findClassIfExists("com.android.bluetooth.a2dp.A2dpService", cl);
            if (a2dpCls != null) {
                XposedCompat.hookAllConstructors(a2dpCls, new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        sA2dpService = param.thisObject;
                        if (param.thisObject instanceof Context) {
                            attachContext((Context) param.thisObject);
                        }
                        ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
                        scheduleProbeBurst(300L, 2000L);
                    }
                });
                XposedCompat.hookAllMethods(a2dpCls, "codecConfigUpdated", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof BluetoothDevice)) {
                            return;
                        }
                        BluetoothDevice dev = (BluetoothDevice) param.args[0];
                        if (SESSIONS.containsKey(safeAddress(dev)) || EdifierDeviceDetector.isEdifierDevice(dev)) {
                            BluetoothCodecStatus st = (param.args.length >= 2 && param.args[1] instanceof BluetoothCodecStatus)
                                    ? (BluetoothCodecStatus) param.args[1] : null;
                            publishCodecState(dev, st);
                        }
                    }
                });
                XposedCompat.hookAllMethods(a2dpCls, "connectionStateChanged", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        if (param.args != null && param.args.length >= 3 && param.args[0] instanceof BluetoothDevice) {
                            BluetoothDevice dev = (BluetoothDevice) param.args[0];
                            int newState = (param.args[2] instanceof Integer) ? (Integer) param.args[2] : -1;
                            if (newState == BluetoothProfile.STATE_CONNECTED) {
                                ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
                                MAIN_HANDLER.postDelayed(() -> maybeAttachDevice(dev), 600L);
                                MAIN_HANDLER.postDelayed(() -> maybeAttachDevice(dev), 2200L);
                            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                                detachDevice(dev);
                            }
                        }
                    }
                });
            }

            // Fallback early context hook (never blocks later AdapterService/A2dpService probing!)
            XposedCompat.hookAllMethods(Application.class, "onCreate", new XposedCompat.XC_MethodHook() {
                @Override
                protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject instanceof Context) {
                        attachContext((Context) param.thisObject);
                    }
                }
            });

            XposedCompat.log("BluetoothHook installed in com.android.bluetooth");
        } catch (Throwable t) {
            XposedCompat.log("BluetoothHook install error: " + t.getMessage());
        }
    }

    private static synchronized void attachContext(Context ctx) {
        if (ctx == null) return;
        sContext = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        XposedCompat.attachLogContext(sContext);
        if (!sReceiversRegistered) {
            sReceiversRegistered = true;
            registerReceivers(sContext);
            ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
            ensureA2dpProxy(sContext);
            scheduleProbeBurst(1500L, 4000L);
            MAIN_HANDLER.postDelayed(BluetoothHook::updateBleScanState, 4000L);
            final Context initCtx = sContext;
            Thread catInit = new Thread(() -> EdifierDeviceDetector.reloadCatalog(initCtx), "EdifierPods-CatalogInit");
            catInit.setDaemon(true);
            catInit.start();
        } else {
            // Re-try proxy binding if early Application.onCreate failed before AdapterService existed
            ensureA2dpProxy(sContext);
        }
    }

    private static void scheduleProbeBurst(long... delaysMs) {
        for (long d : delaysMs) {
            MAIN_HANDLER.postDelayed(BluetoothHook::probeAllConnectedDevices, d);
        }
    }

    private static void registerReceivers(Context ctx) {
        IntentFilter btFilter = new IntentFilter();
        btFilter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        btFilter.addAction(ACTION_A2DP_CODEC_CONFIG_CHANGED);
        btFilter.addAction(ACTION_BATTERY_LEVEL_CHANGED);
        btFilter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        btFilter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        btFilter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        btFilter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        btFilter.addAction(Intent.ACTION_SCREEN_ON);
        btFilter.addAction(Intent.ACTION_SCREEN_OFF);
        btFilter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(BT_RECEIVER, btFilter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(BT_RECEIVER, btFilter);
            }
        } catch (Throwable t) {
            XposedCompat.log("Register BT receiver failed: " + t.getMessage());
        }

        IntentFilter cmdFilter = new IntentFilter();
        cmdFilter.addAction(ConfigStore.ACTION_COMMAND);
        cmdFilter.addAction(ConfigStore.ACTION_HANDOVER);
        cmdFilter.addAction(ConfigStore.ACTION_CYCLE_ANC);
        cmdFilter.addAction(ConfigStore.ACTION_SET_ANC);
        cmdFilter.addAction(ConfigStore.ACTION_LOG_LINE);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(CMD_RECEIVER, cmdFilter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(CMD_RECEIVER, cmdFilter);
            }
        } catch (Throwable t) {
            XposedCompat.log("Register CMD receiver failed: " + t.getMessage());
        }
    }

    private static synchronized void ensureA2dpProxy(Context ctx) {
        if (ctx == null || sA2dpProxy != null || sProxyBinding) return;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return;
            sProxyBinding = true;
            boolean ok = adapter.getProfileProxy(ctx, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    sProxyBinding = false;
                    if (profile == BluetoothProfile.A2DP && proxy instanceof BluetoothA2dp) {
                        sA2dpProxy = (BluetoothA2dp) proxy;
                        probeAllConnectedDevices();
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    sProxyBinding = false;
                    if (profile == BluetoothProfile.A2DP) {
                        sA2dpProxy = null;
                    }
                }
            }, BluetoothProfile.A2DP);
            if (!ok) {
                sProxyBinding = false;
            }
        } catch (Throwable ignored) {
            sProxyBinding = false;
        }
    }

    /**
     * 3-tier connected headset prober:
     * Source A: direct {@code sA2dpService.getConnectedDevices()} reflection
     * Source B: {@code sA2dpProxy.getConnectedDevices()} (re-binds proxy lazily if null)
     * Source C: {@code BluetoothAdapter.getBondedDevices()} + {@code BluetoothDevice.isConnected()}
     */
    private static void probeAllConnectedDevices() {
        ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
        Context ctx = sContext;
        if (ctx != null && sA2dpProxy == null) {
            ensureA2dpProxy(ctx);
        }

        // Source A0: AdapterService.getActiveDevices(A2DP)
        Object adapterSvc = sAdapterService;
        if (adapterSvc != null) {
            try {
                Method m = adapterSvc.getClass().getMethod("getActiveDevices", int.class);
                Object res = m.invoke(adapterSvc, BluetoothProfile.A2DP);
                if (res instanceof List<?>) {
                    for (Object obj : (List<?>) res) {
                        if (obj instanceof BluetoothDevice) {
                            maybeAttachDevice((BluetoothDevice) obj);
                        }
                    }
                }
            } catch (Throwable t) {
                XposedCompat.debug("Source A0 AdapterService.getActiveDevices probe error: " + t.getMessage());
            }
        }

        // Source A: direct A2dpService instance
        Object a2dpSvc = sA2dpService;
        if (a2dpSvc != null) {
            try {
                Method m = a2dpSvc.getClass().getMethod("getConnectedDevices");
                Object res = m.invoke(a2dpSvc);
                if (res instanceof List<?>) {
                    for (Object obj : (List<?>) res) {
                        if (obj instanceof BluetoothDevice) {
                            maybeAttachDevice((BluetoothDevice) obj);
                        }
                    }
                }
            } catch (Throwable t) {
                XposedCompat.debug("Source A A2dpService probe error: " + t.getMessage());
            }
        }

        // Source B: A2DP ProfileProxy
        BluetoothA2dp proxy = sA2dpProxy;
        if (proxy != null) {
            try {
                List<BluetoothDevice> list = proxy.getConnectedDevices();
                if (list != null) {
                    for (BluetoothDevice dev : list) {
                        maybeAttachDevice(dev);
                    }
                }
            } catch (Throwable t) {
                XposedCompat.debug("Source B A2dpProxy probe error: " + t.getMessage());
            }
        }

        // Source C: bonded devices with reflective isConnected()
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && adapter.isEnabled()) {
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                if (bonded != null) {
                    for (BluetoothDevice dev : bonded) {
                        if (dev != null
                                && EdifierDeviceDetector.isDeviceConnectedReflect(dev)
                                && EdifierDeviceDetector.isEdifierDevice(dev)) {
                            maybeAttachDevice(dev);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            XposedCompat.debug("Source C bonded probe error: " + t.getMessage());
        }
    }

    private static void maybeAttachDevice(final BluetoothDevice dev) {
        if (dev == null) return;
        if (sCfg != null) sCfg.reload(false);
        if (sCfg != null && !sCfg.bridgeEnabled) return;
        if (!EdifierDeviceDetector.isEdifierDevice(dev)) {
            return;
        }
        final String mac = safeAddress(dev);
        if (mac.isEmpty()) return;
        sActiveMac = mac;
        EdifierDeviceDetector.markKnownEdifier(mac);
        publishCodecState(dev);
        MAIN_HANDLER.postDelayed(() -> {
            if (SESSIONS.containsKey(mac)) {
                publishCodecState(dev);
            }
        }, 2500L);

        EdifierSession existing = SESSIONS.get(mac);
        if (existing != null) {
            // Re-publish live snapshot so Settings.Global & AirPodsManager stay synchronized
            ConfigStore.HeadsetState snap = existing.getStateSnapshot();
            ColorOsNativeAirPodsBridge.updateDeviceState(dev, snap);
            ConfigStore.writeGlobalState(sContext, snap);
            return;
        }

        XposedCompat.log("Attaching EdifierSession for " + EdifierDeviceDetector.effectiveDeviceName(dev) + " (" + mac + ")");
        EdifierSession session = new EdifierSession(sContext, dev, sCfg, st -> {
            ColorOsNativeAirPodsBridge.updateDeviceState(dev, st);
            if (st.connected || mac.equalsIgnoreCase(sActiveMac)) {
                ConfigStore.writeGlobalState(sContext, st);
            }
            if (st.connected && (st.hdLhdcMode > 0 || st.lhdcMode > 0 || st.hdCodecMode > 0 || st.ldacMode > 0)) {
                scheduleAutoSyncA2dpSampleRate(dev, st);
            }
        });
        SESSIONS.put(mac, session);
        updateBleScanState();
        if (sHandoverActive) {
            session.setYielded(true);
        }
        session.start();
    }

    private static void cancelPendingSampleRateSync() {
        Runnable r = sPendingSampleRateSync;
        if (r != null) {
            MAIN_HANDLER.removeCallbacks(r);
            sPendingSampleRateSync = null;
        }
    }

    private static void detachDevice(BluetoothDevice dev) {
        if (dev == null) return;
        String mac = safeAddress(dev);
        cancelPendingSampleRateSync();
        if (sLastAutoSyncedCodecKey.startsWith(mac + "|")) {
            sLastAutoSyncedCodecKey = "";
        }
        ColorOsNativeAirPodsBridge.clearDevice(dev, mac);
        EdifierSession session = SESSIONS.remove(mac);
        if (session != null) {
            session.close();
        }
        if (mac.equalsIgnoreCase(sActiveMac)) {
            sActiveMac = "";
            if (!SESSIONS.isEmpty()) {
                Map.Entry<String, EdifierSession> next = SESSIONS.entrySet().iterator().next();
                sActiveMac = next.getKey();
                ConfigStore.writeGlobalState(sContext, next.getValue().getStateSnapshot());
            } else {
                sLastLoggedCodecKey = "";
                ConfigStore.HeadsetState off = new ConfigStore.HeadsetState();
                off.connected = false;
                ConfigStore.writeGlobalState(sContext, off);
                ConfigStore.writeGlobalCodecState(sContext, "", -1, false, false);
            }
        }
        updateBleScanState();
    }

    private static void closeAllSessions() {
        cancelPendingSampleRateSync();
        sLastAutoSyncedCodecKey = "";
        for (EdifierSession s : SESSIONS.values()) {
            s.close();
        }
        SESSIONS.clear();
        sActiveMac = "";
        updateBleScanState();
    }

    private static EdifierSession resolveSession(String requestedMac) {
        if (requestedMac != null && !requestedMac.trim().isEmpty()) {
            EdifierSession exact = SESSIONS.get(requestedMac.trim().toUpperCase(Locale.US));
            if (exact != null) return exact;
        }
        if (!sActiveMac.isEmpty()) {
            EdifierSession active = SESSIONS.get(sActiveMac);
            if (active != null) return active;
        }
        if (!SESSIONS.isEmpty()) {
            return SESSIONS.values().iterator().next();
        }
        return null;
    }

    // ==================== Lightweight BLE Open-Case / Pairing Scanner ====================

    private static void updateBleScanState() {
        Context ctx = sContext;
        ConfigStore.HookConfig cfg = sCfg;
        if (ctx == null || cfg == null) return;
        cfg.reload(false);
        boolean shouldScan = cfg.bridgeEnabled && cfg.openCasePopup && isScreenOn(ctx) && SESSIONS.isEmpty();
        if (shouldScan) {
            startBlePopupScan();
        } else {
            stopBlePopupScan();
        }
    }

    private static boolean isScreenOn(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static synchronized void startBlePopupScan() {
        if (sBleScanActive) return;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) return;
            BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) return;

            ScanCallback cb = new ScanCallback() {
                @Override
                public void onScanResult(int callbackType, ScanResult result) {
                    handleBleScanResult(result);
                }
            };
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                    .build();
            scanner.startScan(null, settings, cb);
            sBleCallback = cb;
            sBleScanActive = true;
            XposedCompat.debug("EdifierPods BLE open-case scanner started");
        } catch (Throwable t) {
            XposedCompat.debug("EdifierPods BLE scanner start skipped: " + t.getMessage());
        }
    }

    private static synchronized void stopBlePopupScan() {
        if (!sBleScanActive) return;
        sBleScanActive = false;
        ScanCallback cb = sBleCallback;
        sBleCallback = null;
        if (cb == null) return;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            BluetoothLeScanner scanner = adapter != null ? adapter.getBluetoothLeScanner() : null;
            if (scanner != null) {
                scanner.stopScan(cb);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void handleBleScanResult(ScanResult result) {
        if (result == null || sContext == null || !SESSIONS.isEmpty()) return;
        ConfigStore.HookConfig cfg = sCfg;
        if (cfg == null || !cfg.bridgeEnabled || !cfg.openCasePopup) return;
        if (result.getRssi() < OPEN_CASE_MIN_RSSI) return;
        long now = SystemClock.elapsedRealtime();
        if (now < sDismissSuppressUntilMs || (now - sLastPopupMs) < POPUP_COOLDOWN_MS) return;

        ScanRecord rec = result.getScanRecord();
        if (rec == null) return;

        String devName = rec.getDeviceName();
        String scanMac = result.getDevice() != null ? safeAddress(result.getDevice()) : "";

        java.util.ArrayList<String> uuidStrs = null;
        List<ParcelUuid> uuids = rec.getServiceUuids();
        if (uuids != null && !uuids.isEmpty()) {
            uuidStrs = new java.util.ArrayList<>(uuids.size());
            for (ParcelUuid pu : uuids) {
                if (pu != null && pu.getUuid() != null) {
                    uuidStrs.add(pu.getUuid().toString());
                }
            }
        }

        SparseArray<byte[]> mfg = rec.getManufacturerSpecificData();
        int[] companyIds = null;
        byte[][] mfgPayloads = null;
        if (mfg != null && mfg.size() > 0) {
            int n = mfg.size();
            companyIds = new int[n];
            mfgPayloads = new byte[n][];
            for (int i = 0; i < n; i++) {
                companyIds[i] = mfg.keyAt(i);
                mfgPayloads[i] = mfg.valueAt(i);
            }
        }

        EdifierDeviceDetector.BlePopupMatch match = EdifierDeviceDetector.matchEdifierBleAdvertisement(
                scanMac, devName, uuidStrs, companyIds, mfgPayloads, result.getRssi(), OPEN_CASE_MIN_RSSI);
        if (match == null) {
            return;
        }
        String classicMac = match.classicMac;
        if (classicMac.isEmpty() || SESSIONS.containsKey(classicMac)) {
            return;
        }

        Long dismissUntil = PER_MAC_DISMISS_UNTIL_MS.get(classicMac);
        if (dismissUntil != null && now < dismissUntil) {
            return;
        }

        boolean bonded = false;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && BluetoothAdapter.checkBluetoothAddress(classicMac)) {
                bonded = adapter.getRemoteDevice(classicMac).getBondState() == BluetoothDevice.BOND_BONDED;
            }
        } catch (Throwable ignored) {
        }
        long macCooldown = bonded ? PER_MAC_BONDED_COOLDOWN_MS : PER_MAC_UNBONDED_COOLDOWN_MS;
        Long lastForMac = PER_MAC_LAST_POPUP_MS.get(classicMac);
        if (lastForMac != null && (now - lastForMac) < macCooldown) {
            return;
        }

        sLastPopupMs = now;
        PER_MAC_LAST_POPUP_MS.put(classicMac, now);
        XposedCompat.log("BLE open-case match: model=" + match.modelName
                + " mac=" + classicMac
                + " rssi=" + result.getRssi()
                + " devName=" + devName
                + " uuid=" + match.matchedUuid
                + " bonded=" + bonded);
        try {
            Intent popup = new Intent(ConfigStore.ACTION_SHOW_OPEN_POPUP);
            popup.setPackage("com.heytap.mydevices");
            popup.putExtra(ConfigStore.EXTRA_MODEL, match.modelName);
            popup.putExtra(ConfigStore.EXTRA_MAC, classicMac);
            popup.putExtra(ConfigStore.EXTRA_IS_CONNECTED, false);
            popup.putExtra(ConfigStore.EXTRA_BOND_STATE,
                    bonded ? BluetoothDevice.BOND_BONDED : BluetoothDevice.BOND_NONE);
            sContext.sendBroadcast(popup);
        } catch (Throwable ignored) {
        }
    }

    private static void handlePairAndConnect(String mac, String model) {
        if (mac == null || mac.trim().isEmpty()) return;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return;
            BluetoothDevice dev = adapter.getRemoteDevice(mac.trim().toUpperCase(Locale.US));
            if (dev == null) return;
            ConfigStore.writeActivePairMarker(sContext, mac, model);
            if (dev.getBondState() != BluetoothDevice.BOND_BONDED) {
                dev.createBond();
            } else {
                maybeAttachDevice(dev);
            }
        } catch (Throwable t) {
            XposedCompat.debug("CMD_PAIR_AND_CONNECT failed: " + t.getMessage());
        }
    }

    // ==================== Codec Helpers ====================

    private static final String EXTRA_CODEC_STATUS_COMPAT = "android.bluetooth.extra.CODEC_STATUS";

    private static String extractCodecName(BluetoothCodecConfig cc) {
        if (cc == null) return "";
        try {
            Method m = cc.getClass().getMethod("getCodecName");
            Object res = m.invoke(cc);
            if (res instanceof String && !((String) res).trim().isEmpty()) {
                return ((String) res).replace('|', ' ').trim();
            }
        } catch (Throwable ignored) {
        }
        try {
            Method mExt = cc.getClass().getMethod("getExtendedCodecType");
            Object ext = mExt.invoke(cc);
            if (ext != null) {
                Method mName = ext.getClass().getMethod("getCodecName");
                Object res = mName.invoke(ext);
                if (res instanceof String && !((String) res).trim().isEmpty()) {
                    return ((String) res).replace('|', ' ').trim();
                }
            }
        } catch (Throwable ignored) {
        }
        return ConfigStore.codecDisplayName(cc.getCodecType());
    }

    private static boolean isLhdcCodecConfig(BluetoothCodecConfig cc) {
        if (cc == null) return false;
        String name = extractCodecName(cc);
        if (!name.isEmpty()) {
            String u = name.toUpperCase(Locale.US);
            if (u.contains("LHDC") || u.contains("LLAC")) return true;
        }
        try {
            String raw = cc.toString();
            if (raw != null) {
                String u = raw.toUpperCase(Locale.US);
                if (u.contains("LHDC") || u.contains("LLAC")) return true;
            }
        } catch (Throwable ignored) {
        }
        return ConfigStore.isLhdcCodecType(cc.getCodecType());
    }

    private static BluetoothCodecStatus fetchCodecStatus(BluetoothDevice dev) {
        Object provider = sA2dpProxy != null ? sA2dpProxy : sA2dpService;
        if (provider == null || dev == null) return null;
        try {
            Method getStatus = provider.getClass().getMethod("getCodecStatus", BluetoothDevice.class);
            return (BluetoothCodecStatus) getStatus.invoke(provider, dev);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void publishCodecState(BluetoothDevice dev) {
        publishCodecState(dev, null);
    }

    private static void publishCodecState(BluetoothDevice dev, BluetoothCodecStatus overrideStatus) {
        if (dev == null) return;
        try {
            BluetoothCodecStatus status = (overrideStatus != null && overrideStatus.getCodecConfig() != null)
                    ? overrideStatus : fetchCodecStatus(dev);
            if (status == null || status.getCodecConfig() == null) return;
            BluetoothCodecConfig cur = status.getCodecConfig();
            int active = cur.getCodecType();
            int sampleRate = cur.getSampleRate();
            int bits = cur.getBitsPerSample();
            String activeName = extractCodecName(cur);

            boolean ldac = active == ConfigStore.CODEC_LDAC;
            boolean aac = active == ConfigStore.CODEC_AAC;
            boolean lhdc = isLhdcCodecConfig(cur);
            int lhdcType = lhdc ? active : -1;
            String lhdcName = lhdc ? activeName : "";
            int activeSelectableRates = 0;
            int activeSelectableBits = 0;
            long activeSpec1 = 0L;
            try {
                activeSpec1 = cur.getCodecSpecific1();
            } catch (Throwable ignored) {
            }

            List<BluetoothCodecConfig> selectable = status.getCodecsSelectableCapabilities();
            if (selectable != null) {
                for (BluetoothCodecConfig cc : selectable) {
                    if (cc == null) continue;
                    int t = cc.getCodecType();
                    if (t == ConfigStore.CODEC_LDAC) ldac = true;
                    if (t == ConfigStore.CODEC_AAC) aac = true;
                    if (t == active || (lhdc && isLhdcCodecConfig(cc))) {
                        activeSelectableRates |= cc.getSampleRate();
                        activeSelectableBits |= cc.getBitsPerSample();
                    }
                    if (isLhdcCodecConfig(cc)) {
                        lhdc = true;
                        if (!isLhdcCodecConfig(cur)) {
                            if (t >= lhdcType) {
                                lhdcType = t;
                                String n = extractCodecName(cc);
                                if (!n.isEmpty()) lhdcName = n;
                            }
                        } else if (t == active) {
                            lhdcType = active;
                            if (lhdcName.isEmpty()) lhdcName = extractCodecName(cc);
                        }
                    }
                }
            }
            if (lhdc && lhdcName.isEmpty()) {
                lhdcName = ConfigStore.codecDisplayName(lhdcType);
                if (lhdcName.isEmpty()) lhdcName = "LHDC";
            }

            String mac = safeAddress(dev);
            ConfigStore.writeGlobalCodecState(sContext, mac, active, ldac, aac,
                    lhdc, lhdcType, sampleRate, bits, activeName, lhdcName);

            String logKey = mac + "|" + active + "|" + sampleRate + "|" + bits
                    + "|" + activeSelectableRates + "|" + ldac + "|" + lhdc + "|" + aac;
            if (!logKey.equals(sLastLoggedCodecKey)) {
                sLastLoggedCodecKey = logKey;
                String rateStr = ConfigStore.sampleRateDisplayName(sampleRate);
                String bitsStr = ConfigStore.bitsPerSampleDisplayName(bits);
                XposedCompat.log("A2DP codec status: "
                        + (activeName.isEmpty() ? ("type=" + active) : activeName)
                        + " (type=" + active + ")"
                        + " rate=" + (rateStr.isEmpty() ? "unknown" : rateStr)
                        + "(0x" + Integer.toHexString(sampleRate) + ")"
                        + " bits=" + (bitsStr.isEmpty() ? "unknown" : bitsStr)
                        + " availRates=0x" + Integer.toHexString(activeSelectableRates)
                        + " availBits=0x" + Integer.toHexString(activeSelectableBits)
                        + " spec1=0x" + Long.toHexString(activeSpec1)
                        + " [selectable: LDAC=" + ldac
                        + " LHDC=" + lhdc + "(" + lhdcType + "/" + lhdcName + ")"
                        + " AAC=" + aac + "]");
            }
        } catch (Throwable ignored) {
        }
    }

    static int computeDesiredA2dpSampleRate(
            ConfigStore.HeadsetState st, int activeCodecType, boolean activeIsLhdc) {
        if (st == null || !st.connected) return 0;
        if (activeIsLhdc) {
            int lhdcMode = (st.supportsHdCodec && st.hdLhdcMode > 0)
                    ? st.hdLhdcMode
                    : (st.lhdcMode > 0 ? st.lhdcMode : st.hdLhdcMode);
            if (lhdcMode <= 0) return 0;
            if (st.supportsHdCodec && st.hdCodecGroup > 0) {
                EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(st.hdCodecGroup);
                if (spec.lhdcLabels != null && spec.lhdcLabels.length <= 2) {
                    return 0;
                }
                if (spec.lhdcLabels != null && lhdcMode < spec.lhdcLabels.length) {
                    String lbl = spec.lhdcLabels[lhdcMode];
                    if (lbl != null) {
                        if (lbl.contains("192")) return 0x20;
                        if (lbl.contains("96")) return 0x08;
                        if (lbl.contains("48")) return 0x02;
                        return 0;
                    }
                }
            }
            if (lhdcMode == 3) return 0x20;
            if (lhdcMode == 2) return 0x08;
            if (lhdcMode == 1) return 0x02;
            return 0;
        }
        if (activeCodecType == ConfigStore.CODEC_LDAC) {
            if (st.supportsHdCodec && st.hdCodecMode > 0) {
                return st.hdCodecMode == 2 ? 0x08 : (st.hdCodecMode == 1 ? 0x02 : 0);
            }
            if (st.supportsLdac && st.ldacMode > 0) {
                return st.ldacMode == 1 ? 0x08 : (st.ldacMode == 2 ? 0x02 : 0);
            }
        }
        return 0;
    }

    private static void scheduleAutoSyncA2dpSampleRate(
            final BluetoothDevice dev, final ConfigStore.HeadsetState st) {
        if (dev == null || st == null || !st.connected) return;
        final String mac = safeAddress(dev);
        if (mac.isEmpty()) return;
        cancelPendingSampleRateSync();
        Runnable task = () -> {
            sPendingSampleRateSync = null;
            if (!SESSIONS.containsKey(mac) || sHandoverActive) return;
            BluetoothCodecStatus status = fetchCodecStatus(dev);
            if (status == null || status.getCodecConfig() == null) return;
            BluetoothCodecConfig cur = status.getCodecConfig();
            int desired = computeDesiredA2dpSampleRate(st, cur.getCodecType(), isLhdcCodecConfig(cur));
            if (desired <= 0 || cur.getSampleRate() == desired) return;
            String syncKey = mac + "|" + cur.getCodecType() + "|" + desired;
            if (syncKey.equals(sLastAutoSyncedCodecKey)) return;
            sLastAutoSyncedCodecKey = syncKey;
            XposedCompat.log("Auto-syncing A2DP sample rate for " + st.effectiveModelName()
                    + ": current=0x" + Integer.toHexString(cur.getSampleRate())
                    + " -> target=0x" + Integer.toHexString(desired));
            applyA2dpCodec(mac, cur.getCodecType(), desired);
        };
        sPendingSampleRateSync = task;
        MAIN_HANDLER.postDelayed(task, 1200L);
    }

    private static void applyA2dpCodec(String mac, int codecType, int sampleRate) {
        Object service = sA2dpService != null ? sA2dpService : sA2dpProxy;
        if (service == null) {
            XposedCompat.log("applyA2dpCodec skipped: A2DP service unavailable");
            return;
        }
        try {
            BluetoothDevice target = null;
            try {
                Method getConnected = service.getClass().getMethod("getConnectedDevices");
                Object listObj = getConnected.invoke(service);
                if (listObj instanceof List<?>) {
                    for (Object o : (List<?>) listObj) {
                        if (!(o instanceof BluetoothDevice)) continue;
                        BluetoothDevice d = (BluetoothDevice) o;
                        if (mac == null || mac.isEmpty() || mac.equalsIgnoreCase(safeAddress(d))) {
                            target = d;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (target == null) {
                EdifierSession s = resolveSession(mac);
                if (s != null) target = s.getDevice();
            }
            if (target == null || !EdifierDeviceDetector.isEdifierDevice(target)) {
                XposedCompat.log("applyA2dpCodec skipped: target device not found for mac=" + mac);
                return;
            }
            try {
                Method setOpt = service.getClass().getMethod(
                        "setOptionalCodecsEnabled", BluetoothDevice.class, int.class);
                setOpt.invoke(service, target, codecType == ConfigStore.CODEC_SBC ? 0 : 1);
            } catch (Throwable t) {
                XposedCompat.debug("setOptionalCodecsEnabled warning: " + t.getMessage());
            }
            BluetoothCodecStatus curStatus = fetchCodecStatus(target);
            BluetoothCodecConfig curCfg = (curStatus != null) ? curStatus.getCodecConfig() : null;
            BluetoothCodecConfig matchCap = null;
            if (curStatus != null && curStatus.getCodecsSelectableCapabilities() != null) {
                for (BluetoothCodecConfig cc : curStatus.getCodecsSelectableCapabilities()) {
                    if (cc == null) continue;
                    if (cc.getCodecType() == codecType) {
                        matchCap = cc;
                        break;
                    }
                }
                if (matchCap == null && ConfigStore.isLhdcCodecType(codecType)) {
                    for (BluetoothCodecConfig cc : curStatus.getCodecsSelectableCapabilities()) {
                        if (cc != null && isLhdcCodecConfig(cc)) {
                            matchCap = cc;
                            break;
                        }
                    }
                }
            }

            int availRates = matchCap != null ? matchCap.getSampleRate() : 0;
            int effectiveRate = sampleRate;
            if (effectiveRate > 0 && availRates != 0 && (availRates & effectiveRate) == 0) {
                if (effectiveRate == 0x20 && (availRates & 0x08) != 0) {
                    XposedCompat.log("Requested 192 kHz not in A2DP availRates=0x"
                            + Integer.toHexString(availRates) + "; falling back to 96 kHz");
                    effectiveRate = 0x08;
                } else if ((availRates & 0x02) != 0) {
                    XposedCompat.log("Requested sampleRate=0x" + Integer.toHexString(effectiveRate)
                            + " not in A2DP availRates=0x" + Integer.toHexString(availRates)
                            + "; falling back to 48 kHz");
                    effectiveRate = 0x02;
                }
            }

            BluetoothCodecConfig.Builder b = new BluetoothCodecConfig.Builder()
                    .setCodecType(codecType)
                    .setCodecPriority(1_000_000);
            try {
                BluetoothCodecConfig extSrc = matchCap != null ? matchCap
                        : (curCfg != null && curCfg.getCodecType() == codecType ? curCfg : null);
                if (extSrc != null) {
                    Method getExt = extSrc.getClass().getMethod("getExtendedCodecType");
                    Object extType = getExt.invoke(extSrc);
                    if (extType != null) {
                        Method setExt = b.getClass().getMethod("setExtendedCodecType", extType.getClass());
                        setExt.invoke(b, extType);
                    }
                }
            } catch (Throwable ignored) {
            }

            int bits = 0;
            if (curCfg != null && curCfg.getCodecType() == codecType && curCfg.getBitsPerSample() != 0) {
                bits = curCfg.getBitsPerSample();
            } else if (matchCap != null) {
                int capBits = matchCap.getBitsPerSample();
                if ((capBits & BluetoothCodecConfig.BITS_PER_SAMPLE_24) != 0) {
                    bits = BluetoothCodecConfig.BITS_PER_SAMPLE_24;
                } else if ((capBits & BluetoothCodecConfig.BITS_PER_SAMPLE_32) != 0) {
                    bits = BluetoothCodecConfig.BITS_PER_SAMPLE_32;
                } else if ((capBits & BluetoothCodecConfig.BITS_PER_SAMPLE_16) != 0) {
                    bits = BluetoothCodecConfig.BITS_PER_SAMPLE_16;
                }
            }
            if (bits > 0) {
                b.setBitsPerSample(bits);
            }

            int chMode = (curCfg != null && curCfg.getCodecType() == codecType && curCfg.getChannelMode() != 0)
                    ? curCfg.getChannelMode()
                    : BluetoothCodecConfig.CHANNEL_MODE_STEREO;
            b.setChannelMode(chMode);

            long s1 = 0L, s2 = 0L, s3 = 0L, s4 = 0L;
            BluetoothCodecConfig specSrc = (curCfg != null && curCfg.getCodecType() == codecType)
                    ? curCfg : matchCap;
            if (specSrc != null) {
                try { s1 = specSrc.getCodecSpecific1(); } catch (Throwable ignored) {}
                try { s2 = specSrc.getCodecSpecific2(); } catch (Throwable ignored) {}
                try { s3 = specSrc.getCodecSpecific3(); } catch (Throwable ignored) {}
                try { s4 = specSrc.getCodecSpecific4(); } catch (Throwable ignored) {}
            }
            if (s1 != 0L) b.setCodecSpecific1(s1);
            if (s2 != 0L) b.setCodecSpecific2(s2);
            if (s3 != 0L) b.setCodecSpecific3(s3);
            if (s4 != 0L) b.setCodecSpecific4(s4);

            if (effectiveRate > 0) {
                b.setSampleRate(effectiveRate);
            }
            BluetoothCodecConfig cfg = b.build();
            Method setCfg = service.getClass().getMethod(
                    "setCodecConfigPreference", BluetoothDevice.class, BluetoothCodecConfig.class);
            setCfg.invoke(service, target, cfg);
            XposedCompat.log("Applied A2DP codec=" + ConfigStore.codecDisplayName(codecType)
                    + " (type=" + codecType + ")"
                    + " reqRate=0x" + Integer.toHexString(sampleRate)
                    + " effRate=0x" + Integer.toHexString(effectiveRate)
                    + " availRates=0x" + Integer.toHexString(availRates)
                    + " bits=0x" + Integer.toHexString(bits)
                    + " ch=0x" + Integer.toHexString(chMode)
                    + " spec1=0x" + Long.toHexString(s1)
                    + " via " + service.getClass().getSimpleName());
            final BluetoothDevice finalTarget = target;
            MAIN_HANDLER.postDelayed(() -> publishCodecState(finalTarget), 600L);
            MAIN_HANDLER.postDelayed(() -> publishCodecState(finalTarget), 1600L);
            MAIN_HANDLER.postDelayed(() -> publishCodecState(finalTarget), 3000L);
        } catch (Throwable t) {
            XposedCompat.log("setCodecConfigPreference failed: " + t.getMessage());
        }
    }

    private static boolean isEdifierConnectInForeground(Context ctx) {
        if (ctx == null) return false;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null) return false;
            for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p != null && "com.edifier.edifierconnect".equals(p.processName)) {
                    return p.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void cancelPendingHandoverResume() {
        Runnable r = sPendingHandoverResume;
        if (r != null) {
            MAIN_HANDLER.removeCallbacks(r);
            sPendingHandoverResume = null;
        }
    }

    private static void setAllSessionsYielded(boolean yield) {
        sHandoverActive = yield;
        for (EdifierSession s : SESSIONS.values()) {
            s.setYielded(yield);
        }
    }

    // ==================== Receivers ====================

    private static final BroadcastReceiver BT_RECEIVER = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                int st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (st == BluetoothProfile.STATE_CONNECTED) {
                    ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
                    MAIN_HANDLER.postDelayed(() -> maybeAttachDevice(dev), 600L);
                    MAIN_HANDLER.postDelayed(() -> maybeAttachDevice(dev), 2200L);
                } else if (st == BluetoothProfile.STATE_DISCONNECTED) {
                    detachDevice(dev);
                }
            } else if (ACTION_A2DP_CODEC_CONFIG_CHANGED.equals(action)) {
                if (dev != null && (SESSIONS.containsKey(safeAddress(dev)) || EdifierDeviceDetector.isEdifierDevice(dev))) {
                    BluetoothCodecStatus intentStatus = null;
                    try {
                        intentStatus = intent.getParcelableExtra(EXTRA_CODEC_STATUS_COMPAT);
                    } catch (Throwable ignored) {
                    }
                    publishCodecState(dev, intentStatus);
                }
            } else if (ACTION_BATTERY_LEVEL_CHANGED.equals(action)) {
                if (dev != null && EdifierDeviceDetector.isEdifierDevice(dev)
                        && dev.getBondState() == BluetoothDevice.BOND_BONDED) {
                    int lvl = intent.getIntExtra(EXTRA_BATTERY_LEVEL, -1);
                    maybeAttachDevice(dev);
                    if (lvl >= 0 && lvl <= 100) {
                        EdifierSession s = SESSIONS.get(safeAddress(dev));
                        if (s != null) {
                            s.updateHfpFallbackBattery(lvl);
                        }
                    }
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
                if (dev != null && EdifierDeviceDetector.isEdifierDevice(dev)
                        && dev.getBondState() == BluetoothDevice.BOND_BONDED) {
                    MAIN_HANDLER.postDelayed(() -> maybeAttachDevice(dev), 500L);
                    MAIN_HANDLER.postDelayed(() -> maybeAttachDevice(dev), 2200L);
                }
            } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                detachDevice(dev);
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                int bond = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE);
                if (bond == BluetoothDevice.BOND_BONDED && dev != null
                        && EdifierDeviceDetector.isEdifierDevice(dev)) {
                    MAIN_HANDLER.postDelayed(() -> maybeAttachDevice(dev), 800L);
                }
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    stopBlePopupScan();
                    closeAllSessions();
                } else if (state == BluetoothAdapter.STATE_ON) {
                    ColorOsNativeAirPodsBridge.ensureExtHooksFromCache();
                    if (sContext != null) ensureA2dpProxy(sContext);
                    scheduleProbeBurst(1500L, 3500L);
                    MAIN_HANDLER.postDelayed(BluetoothHook::updateBleScanState, 2500L);
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                updateBleScanState();
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                stopBlePopupScan();
            }
        }
    };

    private static final BroadcastReceiver CMD_RECEIVER = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (ConfigStore.ACTION_LOG_LINE.equals(action)) {
                XposedCompat.appendExternalLog(intent.getStringExtra(ConfigStore.EXTRA_LOG_LINE));
                return;
            }
            if (ConfigStore.ACTION_HANDOVER.equals(action)) {
                boolean active = intent.getBooleanExtra(ConfigStore.EXTRA_HANDOVER_ACTIVE, false);
                cancelPendingHandoverResume();
                if (active) {
                    XposedCompat.log("Handover active=true (yielding to Edifier Connect)");
                    setAllSessionsYielded(true);
                } else {
                    XposedCompat.log("Handover active=false (scheduling resume in " + HANDOVER_RESUME_DEBOUNCE_MS + "ms)");
                    Runnable resume = () -> {
                        sPendingHandoverResume = null;
                        if (isEdifierConnectInForeground(sContext)) {
                            XposedCompat.log("Handover resume skipped: Edifier Connect still foreground");
                            return;
                        }
                        setAllSessionsYielded(false);
                    };
                    sPendingHandoverResume = resume;
                    MAIN_HANDLER.postDelayed(resume, HANDOVER_RESUME_DEBOUNCE_MS);
                }
                return;
            }
            if (ConfigStore.ACTION_CYCLE_ANC.equals(action)) {
                EdifierSession s = resolveSession(intent.getStringExtra(ConfigStore.EXTRA_MAC));
                if (s != null) s.cycleAncMode();
                return;
            }
            if (ConfigStore.ACTION_SET_ANC.equals(action)) {
                EdifierSession s = resolveSession(intent.getStringExtra(ConfigStore.EXTRA_MAC));
                if (s != null) {
                    s.setSimpleAncMode(intent.getIntExtra(ConfigStore.EXTRA_ANC_MODE, ConfigStore.ANC_OFF));
                }
                return;
            }
            if (!ConfigStore.ACTION_COMMAND.equals(action)) {
                return;
            }
            String cmd = intent.getStringExtra(ConfigStore.EXTRA_CMD);
            if (cmd == null) return;
            String mac = intent.getStringExtra(ConfigStore.EXTRA_MAC);
            if (ConfigStore.CMD_REFRESH.equals(cmd)) {
                // Always re-probe OS connected devices so refresh can recover missed early-boot events
                probeAllConnectedDevices();
                EdifierSession s = resolveSession(mac);
                if (s != null) {
                    s.refreshAll();
                    publishCodecState(s.getDevice());
                    ConfigStore.HeadsetState snap = s.getStateSnapshot();
                    ColorOsNativeAirPodsBridge.updateDeviceState(s.getDevice(), snap);
                    ConfigStore.writeGlobalState(sContext, snap);
                }
                return;
            }
            if (ConfigStore.CMD_PAIR_AND_CONNECT.equals(cmd)) {
                handlePairAndConnect(mac, intent.getStringExtra(ConfigStore.EXTRA_MODEL));
                return;
            }
            if (ConfigStore.CMD_DISMISS_PAIRING.equals(cmd)) {
                long now = SystemClock.elapsedRealtime();
                sDismissSuppressUntilMs = now + DISMISS_COOLDOWN_MS;
                if (mac != null && !mac.trim().isEmpty()) {
                    PER_MAC_DISMISS_UNTIL_MS.put(
                            mac.trim().toUpperCase(Locale.US), now + DISMISS_MAC_COOLDOWN_MS);
                }
                return;
            }
            if (ConfigStore.CMD_RELOAD_CONFIG.equals(cmd)) {
                if (sContext != null) {
                    final Context reloadCtx = sContext;
                    Thread catReload = new Thread(() -> EdifierDeviceDetector.reloadCatalog(reloadCtx), "EdifierPods-CatalogReload");
                    catReload.setDaemon(true);
                    catReload.start();
                }
                if (sCfg != null) {
                    sCfg.reload(true);
                    XposedCompat.log("Config reloaded: debug=" + sCfg.debugMode
                            + " cycleMode=" + sCfg.cycleMode
                            + " handover=" + sCfg.handover);
                }
                if (SESSIONS.isEmpty()) {
                    if (sContext != null) {
                        try {
                            Intent upd = new Intent(ConfigStore.ACTION_STATE_CHANGED);
                            upd.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                            sContext.sendBroadcast(upd);
                        } catch (Throwable ignored) {
                        }
                    }
                } else {
                    for (EdifierSession s : SESSIONS.values()) {
                        ConfigStore.HeadsetState snap = s.getStateSnapshot();
                        ColorOsNativeAirPodsBridge.updateDeviceState(s.getDevice(), snap);
                        if (sContext != null) {
                            try {
                                Intent upd = new Intent(ConfigStore.ACTION_STATE_CHANGED);
                                upd.addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
                                upd.putExtra(ConfigStore.EXTRA_STATE_SERIALIZED, snap.serialize());
                                sContext.sendBroadcast(upd);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                return;
            }
            if (ConfigStore.CMD_CLEAR_LOGS.equals(cmd)) {
                XposedCompat.clearLogs();
                return;
            }
            if (ConfigStore.CMD_SET_CODEC.equals(cmd)) {
                cancelPendingSampleRateSync();
                sLastAutoSyncedCodecKey = "";
                applyA2dpCodec(mac,
                        intent.getIntExtra(ConfigStore.EXTRA_CODEC_TYPE, ConfigStore.CODEC_AAC),
                        intent.getIntExtra(ConfigStore.EXTRA_SAMPLE_RATE, 0));
                return;
            }
            // Auto-recover if Edifier Connect was killed/swiped while handover was stuck
            if (sHandoverActive && !isEdifierConnectInForeground(sContext)) {
                XposedCompat.log("Auto-clearing stale handover flag before cmd=" + cmd);
                cancelPendingHandoverResume();
                setAllSessionsYielded(false);
            }
            EdifierSession s = resolveSession(mac);
            if (s == null) return;

            switch (cmd) {
                case ConfigStore.CMD_SET_ANC:
                    s.setSimpleAncMode(intent.getIntExtra(ConfigStore.EXTRA_ANC_MODE, ConfigStore.ANC_OFF));
                    break;
                case ConfigStore.CMD_SET_ANC_SUBMODE: {
                    int g = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0);
                    int idx = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL2, 1);
                    Integer gain = intent.hasExtra(ConfigStore.EXTRA_GAIN_DB)
                            ? intent.getIntExtra(ConfigStore.EXTRA_GAIN_DB, 0) : null;
                    s.setAncSubmode(g, idx, gain);
                    break;
                }
                case ConfigStore.CMD_CYCLE_ANC:
                    s.cycleAncMode();
                    break;
                case ConfigStore.CMD_SET_WIND_NOISE:
                    s.setWindNoise(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_SET_SPATIAL_AUDIO:
                    s.setSpatialAudio(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_SET_SCENE: {
                    int g = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0);
                    int idx = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL2, 0);
                    s.setScene(g, idx);
                    break;
                }
                case ConfigStore.CMD_SET_GAME_MODE:
                    s.setGameMode(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_SET_EQ:
                    s.setEqPreset(intent.getIntExtra(ConfigStore.EXTRA_EQ_PRESET, 0));
                    break;
                case ConfigStore.CMD_SET_CUSTOM_EQ: {
                    int bandIdx = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0);
                    int filterMode = intent.getIntExtra(ConfigStore.EXTRA_FILTER_MODE, 0);
                    int freqHz = intent.getIntExtra(ConfigStore.EXTRA_FREQ_HZ, 100);
                    float gainDb = intent.getIntExtra(ConfigStore.EXTRA_GAIN_X10, 0) / 10f;
                    float qFactor = intent.getIntExtra(ConfigStore.EXTRA_Q_X10, 7) / 10f;
                    s.setCustomEqBand(bandIdx, filterMode, freqHz, gainDb, qFactor);
                    break;
                }
                case ConfigStore.CMD_CUSTOM_EQ_RESET:
                    s.resetCustomEq();
                    break;
                case ConfigStore.CMD_CUSTOM_EQ_QUERY:
                    s.queryCustomEq();
                    break;
                case ConfigStore.CMD_SET_LDAC:
                    cancelPendingSampleRateSync();
                    sLastAutoSyncedCodecKey = "";
                    s.setLdacMode(intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0));
                    break;
                case ConfigStore.CMD_SET_LHDC:
                    cancelPendingSampleRateSync();
                    sLastAutoSyncedCodecKey = "";
                    s.setLhdcMode(intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0));
                    break;
                case ConfigStore.CMD_SET_LED:
                    s.setLedEnabled(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_SET_BEEP_SWITCH:
                    s.setBeepSwitchEnabled(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_SET_BEEP_LANGUAGE:
                    s.setBeepLanguage(intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0));
                    break;
                case ConfigStore.CMD_SET_IN_EAR_MODE:
                    s.setInEarMode(
                            intent.getIntExtra(ConfigStore.EXTRA_INT_VAL2, 0),
                            intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0));
                    break;
                case ConfigStore.CMD_SET_HD_CODEC: {
                    cancelPendingSampleRateSync();
                    sLastAutoSyncedCodecKey = "";
                    int group = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL2, 0);
                    int effGroup = group > 0 ? group : s.getStateSnapshot().hdCodecGroup;
                    EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(effGroup);
                    boolean dualArgs = intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false);
                    int ldacMode;
                    int lhdcMode;
                    if (dualArgs) {
                        ldacMode = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0);
                        lhdcMode = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL3, 0);
                        s.setHdCodecMode(group, ldacMode, lhdcMode);
                    } else {
                        int mode = intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0);
                        ldacMode = (spec.supportsLhdc && !spec.supportsLdac) ? 0 : mode;
                        lhdcMode = (spec.supportsLhdc && !spec.supportsLdac) ? mode : 0;
                        s.setHdCodecMode(group, mode);
                    }
                    // Only nudge Android A2DP codec on reconnect-only groups; never fight a headset
                    // that is rebooting into pairing mode (ProductRepair / ProductRepairAndCloseMultiConnection)
                    // and never force AAC when LHDC is being enabled.
                    if (!spec.requiresRepair()) {
                        if (spec.supportsLdac && ldacMode == 2) {
                            applyA2dpCodec(mac, ConfigStore.CODEC_LDAC, BluetoothCodecConfig.SAMPLE_RATE_96000);
                        } else if (spec.supportsLdac && ldacMode == 1) {
                            applyA2dpCodec(mac, ConfigStore.CODEC_LDAC, BluetoothCodecConfig.SAMPLE_RATE_48000);
                        } else if (spec.supportsLhdc && lhdcMode > 0) {
                            ConfigStore.CodecState cs = ConfigStore.readGlobalCodecState(sContext);
                            if (cs.supportsLhdc && cs.lhdcCodecType >= 0) {
                                int sr = lhdcMode == 3 ? 0x20 : (lhdcMode == 2 ? 0x08 : 0x02);
                                applyA2dpCodec(mac, cs.lhdcCodecType, sr);
                            }
                        } else if (ldacMode == 0 && lhdcMode == 0) {
                            applyA2dpCodec(mac, ConfigStore.CODEC_AAC, 0);
                        }
                    }
                    break;
                }
                case ConfigStore.CMD_SET_MULTIPOINT:
                    s.setMultipoint(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_MULTIPOINT_ACTION:
                    s.performMultipointAction(
                            intent.getStringExtra(ConfigStore.EXTRA_TARGET_MAC),
                            intent.getIntExtra(ConfigStore.EXTRA_MULTIPOINT_ACTION, EdifierProtocol.MP_ACTION_CONNECT)
                    );
                    break;
                case ConfigStore.CMD_SET_TAP:
                    s.setTapSetting(
                            intent.getIntExtra(ConfigStore.EXTRA_TOUCH_LEFT, 0),
                            intent.getIntExtra(ConfigStore.EXTRA_TOUCH_RIGHT, 0),
                            -1
                    );
                    break;
                case ConfigStore.CMD_SET_TAP_SENSITIVITY:
                    s.setTapSensitivity(intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 1));
                    break;
                case ConfigStore.CMD_SET_PROMPT_VOLUME:
                    s.setPromptVolume(intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 10));
                    break;
                case ConfigStore.CMD_SET_WEAR_DETECT:
                    s.setWearDetect(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_SET_AUTO_POWER_OFF:
                    s.setAutoPowerOff(intent.getIntExtra(ConfigStore.EXTRA_INT_VAL, 0));
                    break;
                case ConfigStore.CMD_SET_NO_AUDIO_AUTO_OFF:
                    s.setNoAudioAutoOff(intent.getBooleanExtra(ConfigStore.EXTRA_BOOL_VAL, false));
                    break;
                case ConfigStore.CMD_POWER_OFF:
                    s.powerOff();
                    break;
                case ConfigStore.CMD_ENTER_PAIRING:
                    s.enterPairingMode();
                    break;
                default:
                    break;
            }
        }
    };

    private static String safeAddress(BluetoothDevice dev) {
        try {
            String a = dev.getAddress();
            return a != null ? a.trim().toUpperCase(Locale.US) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
