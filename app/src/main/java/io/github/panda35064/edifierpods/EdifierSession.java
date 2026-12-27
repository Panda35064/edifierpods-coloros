package io.github.panda35064.edifierpods;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelUuid;
import android.os.SystemClock;
import android.util.SparseArray;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Manages the Edifier Connect Classic RFCOMM/SPP control session inside
 * {@code com.android.bluetooth}, supporting V2 plain (Fit900NB Turbo), V2 XOR (0xA5),
 * V1 (0x2019), 150ms init query pacing, 250ms post-SET readback, and official app handover.
 */
public final class EdifierSession {
    public interface Listener {
        void onStateUpdated(ConfigStore.HeadsetState state);
    }

    private static final long INIT_QUERY_PACING_MS = 150L;
    private static final long POST_SET_READBACK_MS = 250L;
    private static final long RECONNECT_BACKOFF_MIN_MS = 1800L;
    private static final long RECONNECT_BACKOFF_MAX_MS = 12000L;
    private static final long POWER_OFF_GRACE_MS = 3000L;
    private static final long BLE_SCAN_COMPANION_MS = 3500L;

    private static final String EDIFIER_GATT_SUFFIX = "-1a48-11e9-ab14-d663bd873d93";
    private static final UUID DEFAULT_READ_UUID = UUID.fromString("48090001-1a48-11e9-ab14-d663bd873d93");
    private static final UUID DEFAULT_WRITE_UUID = UUID.fromString("48090002-1a48-11e9-ab14-d663bd873d93");
    private static final UUID CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context ctx;
    private final BluetoothDevice device;
    private final ConfigStore.HookConfig cfg;
    private final Listener listener;
    private final EdifierDeviceDetector.CatalogProduct productMeta;

    private final HandlerThread workThread;
    private final Handler workHandler;
    private final Object socketLock = new Object();

    private volatile boolean closed;
    private volatile boolean yielded;
    private volatile boolean disconnectExpected;
    private volatile long expectedDisconnectUntilMs;
    private volatile String disconnectReason = "";
    private volatile BluetoothSocket socket;
    private volatile BluetoothSocket connectingSocket;
    private volatile OutputStream outStream;
    private volatile BluetoothGatt activeGatt;
    private volatile BluetoothGattCharacteristic activeWriteChar;
    private volatile boolean gattConnecting;
    private volatile boolean gattCompanionScanTried;
    private volatile ScanCallback companionScanCallback;
    private volatile Thread readerThread;
    private volatile long reconnectDelayMs = RECONNECT_BACKOFF_MIN_MS;
    private volatile int lastNcSubmodeIndex = -1;
    private volatile int lastNcGain = Integer.MIN_VALUE;
    private volatile int lastAmbientGain = 2; // 1=突出人声, 2=平衡, 3=突出背景声
    private volatile int customEqIndex = 0;
    private volatile boolean pendingPowerOffAfterConnect;
    private String lastLoggedHdCodecKey = "";
    private String lastLoggedMultipointKey = "";

    private final EdifierFraming.StreamParser parser;
    private volatile int protoVersion;
    private volatile int xorMask;
    private volatile EdifierProtocol.DeviceCapabilities caps;
    private volatile byte[] lastRawAncPayload;

    private final ConfigStore.HeadsetState state = new ConfigStore.HeadsetState();

    public EdifierSession(
            Context ctx,
            BluetoothDevice device,
            ConfigStore.HookConfig cfg,
            Listener listener
    ) {
        this.ctx = ctx;
        this.device = device;
        this.cfg = cfg;
        this.listener = listener;

        String rawName = safeGetName(device);
        String mac = safeGetAddress(device);
        String model = EdifierDeviceDetector.normalizeModelName(rawName);
        this.productMeta = EdifierDeviceDetector.findProductByName(rawName);

        if (this.productMeta != null) {
            this.protoVersion = this.productMeta.effectiveProtocolVersion();
            this.xorMask = this.productMeta.effectiveXorMask();
        } else {
            this.protoVersion = EdifierFraming.PROTO_V2;
            this.xorMask = EdifierFraming.MASK_PLAIN;
        }
        this.parser = new EdifierFraming.StreamParser(this.protoVersion, this.xorMask);

        synchronized (state) {
            state.connected = true;
            state.mac = mac;
            state.name = rawName;
            state.modelName = this.productMeta != null ? this.productMeta.name : model;
            state.protocolVersion = this.protoVersion == EdifierFraming.PROTO_V1 ? 1 : 2;
            state.xorMask = this.xorMask;
            state.supportsNcAsm = true;
            state.supportsRepair = true;
            state.supportsShutdown = true;
            state.lastEvent = "Connecting";
            int hfpBat = readHfpBatteryLevel(device);
            if (hfpBat >= 0 && hfpBat <= 100) {
                state.singleBattery = hfpBat;
            }
            state.updatedAtMs = System.currentTimeMillis();
        }

        this.workThread = new HandlerThread("EdifierPods-Session");
        this.workThread.start();
        this.workHandler = new Handler(this.workThread.getLooper());
    }

    public BluetoothDevice getDevice() {
        return device;
    }

    private static int readHfpBatteryLevel(BluetoothDevice dev) {
        if (dev == null) return -1;
        try {
            Object res = dev.getClass().getMethod("getBatteryLevel").invoke(dev);
            if (res instanceof Integer) {
                int v = (Integer) res;
                return (v >= 0 && v <= 100) ? v : -1;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    public void updateHfpFallbackBattery(int level) {
        if (closed || level < 0 || level > 100) {
            return;
        }
        boolean changed = false;
        synchronized (state) {
            if (!state.hasMultiBattery()) {
                if (state.singleBattery != level) {
                    state.singleBattery = level;
                    state.updatedAtMs = System.currentTimeMillis();
                    changed = true;
                }
            }
        }
        if (changed) {
            emitState();
        }
    }

    public String getMac() {
        return state.mac;
    }

    public ConfigStore.HeadsetState getStateSnapshot() {
        synchronized (state) {
            return state.copy();
        }
    }

    public void start() {
        if (closed) return;
        emitState();
        workHandler.post(this::connectLoop);
    }

    public void setYielded(boolean yield) {
        this.yielded = yield;
        if (yield) {
            XposedCompat.log("Yielding RFCOMM session to Edifier Connect for " + state.mac);
            closeSocketQuietly();
        } else if (!closed) {
            XposedCompat.log("Resuming RFCOMM session for " + state.mac);
            reconnectDelayMs = RECONNECT_BACKOFF_MIN_MS;
            workHandler.removeCallbacksAndMessages(null);
            workHandler.postDelayed(this::connectLoop, 600L);
        }
    }

    public void close() {
        closed = true;
        workHandler.removeCallbacksAndMessages(null);
        closeSocketQuietly();
        try {
            workThread.quitSafely();
        } catch (Throwable ignored) {
        }
        synchronized (state) {
            state.connected = false;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
    }

    private void connectLoop() {
        if (closed || yielded) {
            return;
        }
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && adapter.isDiscovering()) {
                adapter.cancelDiscovery();
            }
        } catch (Throwable ignored) {
        }

        UUID uuid = EdifierDeviceDetector.SPP_UUID;
        if (productMeta != null && !productMeta.sppUuid.isEmpty()) {
            try {
                uuid = UUID.fromString(productMeta.sppUuid);
            } catch (Throwable ignored) {
            }
        }

        BluetoothSocket s = openSocketWithFallbacks(uuid);
        if (s == null) {
            if (!closed && !yielded) {
                XposedCompat.log("Edifier RFCOMM unavailable for " + state.modelName
                        + " (" + state.mac + "), trying BLE GATT fallback");
                tryConnectBleGatt(device, false);
            }
            return;
        }
        if (closed || yielded) {
            try {
                s.close();
            } catch (Throwable ignored) {
            }
            return;
        }

        reconnectDelayMs = RECONNECT_BACKOFF_MIN_MS;
        parser.reset();
        synchronized (socketLock) {
            this.socket = s;
            try {
                this.outStream = s.getOutputStream();
            } catch (Throwable t) {
                closeSocketQuietly();
                scheduleReconnect();
                return;
            }
        }

        synchronized (state) {
            state.lastEvent = "SPP";
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();

        XposedCompat.log("Edifier RFCOMM connected to " + state.modelName + " (" + state.mac
                + ") proto=" + (protoVersion == EdifierFraming.PROTO_V1 ? "V1" : "V2")
                + " mask=0x" + String.format(Locale.US, "%02X", xorMask));

        startReader(s);
        if (pendingPowerOffAfterConnect) {
            pendingPowerOffAfterConnect = false;
            disconnectExpected = true;
            expectedDisconnectUntilMs = SystemClock.uptimeMillis() + POWER_OFF_GRACE_MS;
            workHandler.postDelayed(() -> {
                boolean ok = sendFrame(EdifierProtocol.CMD_POWER_OFF, EdifierProtocol.buildEmpty());
                XposedCompat.log("TX deferred PowerOff (0xEC 0xCE) ok=" + ok);
            }, 150L);
            return;
        }
        scheduleInitialQueries();
    }

    private BluetoothSocket openSocketWithFallbacks(UUID uuid) {
        // Official EC v8.5.8 SPPManager order: UUID primary -> Ch 1 fallback -> insecure variants -> Ch 5
        BluetoothSocket s = tryConnect(() -> device.createRfcommSocketToServiceRecord(uuid), "secure-UUID");
        if (s != null) return s;

        s = tryConnect(() -> createReflectionSocket(1, false), "rfcomm-ch1");
        if (s != null) return s;

        s = tryConnect(() -> device.createInsecureRfcommSocketToServiceRecord(uuid), "insecure-UUID");
        if (s != null) return s;

        s = tryConnect(() -> createReflectionSocket(1, true), "insecure-ch1");
        if (s != null) return s;

        s = tryConnect(() -> createReflectionSocket(5, false), "rfcomm-ch5");
        if (s != null) return s;

        return tryConnect(() -> createReflectionSocket(5, true), "insecure-ch5");
    }

    // ==================== BLE GATT Fallback (EC v8.5.8 BLEManager parity) ====================

    private void tryConnectBleGatt(final BluetoothDevice target, final boolean isCompanion) {
        if (closed || yielded || target == null) return;
        synchronized (socketLock) {
            if (activeGatt != null || gattConnecting) return;
            gattConnecting = true;
        }
        try {
            XposedCompat.log("Trying BLE GATT connect to " + safeGetAddress(target)
                    + (isCompanion ? " (companion)" : " (direct)"));
            BluetoothGatt gatt = target.connectGatt(ctx, false, new BluetoothGattCallback() {
                @Override
                public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                    if (closed || yielded) {
                        closeGattQuietly(g);
                        return;
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        XposedCompat.log("BLE GATT connected status=" + status + " addr=" + safeGetAddress(target));
                        try {
                            if (!g.requestMtu(247)) {
                                g.discoverServices();
                            }
                        } catch (Throwable t) {
                            try {
                                g.discoverServices();
                            } catch (Throwable ignored) {
                            }
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        XposedCompat.debug("BLE GATT disconnected status=" + status + " addr=" + safeGetAddress(target));
                        boolean hadReady = (activeGatt == g && activeWriteChar != null);
                        closeGattQuietly(g);
                        if (disconnectExpected && SystemClock.uptimeMillis() <= expectedDisconnectUntilMs) {
                            disconnectExpected = false;
                            return;
                        }
                        if (!isCompanion && !hadReady && !gattCompanionScanTried && !closed && !yielded) {
                            gattCompanionScanTried = true;
                            scanCompanionBleAndConnect();
                        } else {
                            scheduleReconnect();
                        }
                    }
                }

                @Override
                public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
                    if (closed || yielded) return;
                    XposedCompat.debug("BLE GATT MTU=" + mtu + " status=" + status);
                    try {
                        g.discoverServices();
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onServicesDiscovered(BluetoothGatt g, int status) {
                    if (closed || yielded || status != BluetoothGatt.GATT_SUCCESS) {
                        closeGattQuietly(g);
                        if (!isCompanion && !gattCompanionScanTried) {
                            gattCompanionScanTried = true;
                            scanCompanionBleAndConnect();
                        } else {
                            scheduleReconnect();
                        }
                        return;
                    }
                    BluetoothGattService svc = findEdifierGattService(g);
                    if (svc == null) {
                        XposedCompat.debug("No Edifier GATT service on " + safeGetAddress(target));
                        closeGattQuietly(g);
                        if (!isCompanion && !gattCompanionScanTried) {
                            gattCompanionScanTried = true;
                            scanCompanionBleAndConnect();
                        } else {
                            scheduleReconnect();
                        }
                        return;
                    }
                    BluetoothGattCharacteristic readChar = findCharacteristic(svc,
                            productMeta != null ? productMeta.readUuid : "", DEFAULT_READ_UUID);
                    BluetoothGattCharacteristic writeChar = findCharacteristic(svc,
                            productMeta != null ? productMeta.writeUuid : "", DEFAULT_WRITE_UUID);
                    if (readChar == null || writeChar == null) {
                        XposedCompat.debug("Edifier GATT read/write characteristic missing");
                        closeGattQuietly(g);
                        scheduleReconnect();
                        return;
                    }
                    try {
                        g.setCharacteristicNotification(readChar, true);
                        BluetoothGattDescriptor cccd = readChar.getDescriptor(CCCD_UUID);
                        if (cccd != null) {
                            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                            g.writeDescriptor(cccd);
                        }
                    } catch (Throwable t) {
                        XposedCompat.debug("BLE CCCD enable warning: " + t.getMessage());
                    }

                    parser.reset();
                    reconnectDelayMs = RECONNECT_BACKOFF_MIN_MS;
                    synchronized (socketLock) {
                        gattConnecting = false;
                        activeGatt = g;
                        activeWriteChar = writeChar;
                    }
                    synchronized (state) {
                        state.lastEvent = "BLE-GATT";
                        state.updatedAtMs = System.currentTimeMillis();
                    }
                    emitState();
                    XposedCompat.log("Edifier BLE GATT ready on " + safeGetAddress(target));
                    workHandler.postDelayed(EdifierSession.this::scheduleInitialQueries, 300L);
                }

                @Override
                public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic) {
                    byte[] value = characteristic != null ? characteristic.getValue() : null;
                    if (value != null && value.length > 0) {
                        List<EdifierFraming.Frame> frames = parser.feed(value, 0, value.length);
                        for (EdifierFraming.Frame f : frames) {
                            handleFrame(f);
                        }
                    }
                }

                @Override
                public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic characteristic, byte[] value) {
                    if (value != null && value.length > 0) {
                        List<EdifierFraming.Frame> frames = parser.feed(value, 0, value.length);
                        for (EdifierFraming.Frame f : frames) {
                            handleFrame(f);
                        }
                    }
                }
            }, BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) {
                synchronized (socketLock) {
                    gattConnecting = false;
                }
                scheduleReconnect();
            } else {
                synchronized (socketLock) {
                    activeGatt = gatt;
                }
            }
        } catch (Throwable t) {
            XposedCompat.log("BLE GATT connect failed for " + safeGetAddress(target) + ": " + t.getMessage());
            synchronized (socketLock) {
                gattConnecting = false;
            }
            scheduleReconnect();
        }
    }

    private void scanCompanionBleAndConnect() {
        if (closed || yielded) return;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            BluetoothLeScanner scanner = adapter != null ? adapter.getBluetoothLeScanner() : null;
            if (scanner == null) {
                scheduleReconnect();
                return;
            }
            final boolean[] found = new boolean[1];
            final ScanCallback cb = new ScanCallback() {
                @Override
                public void onScanResult(int callbackType, ScanResult result) {
                    if (closed || yielded || found[0] || result == null || result.getDevice() == null) return;
                    ScanRecord rec = result.getScanRecord();
                    if (rec == null) return;
                    boolean match = false;
                    if (productMeta != null) {
                        List<ParcelUuid> uuids = rec.getServiceUuids();
                        if (uuids != null) {
                            for (ParcelUuid pu : uuids) {
                                if (pu == null || pu.getUuid() == null) continue;
                                String u = pu.getUuid().toString().toLowerCase(Locale.US);
                                if ((!productMeta.searchUuid.isEmpty() && productMeta.searchUuid.equals(u))
                                        || (!productMeta.serviceUuid.isEmpty() && productMeta.serviceUuid.equals(u))) {
                                    match = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (!match) {
                        SparseArray<byte[]> mfg = rec.getManufacturerSpecificData();
                        if (mfg != null) {
                            for (int i = 0; i < mfg.size(); i++) {
                                String decoded = EdifierDeviceDetector.extractClassicMacFromMfgData(
                                        mfg.keyAt(i), mfg.valueAt(i), EdifierDeviceDetector.DEFAULT_MANUFACTURER_ID);
                                if (decoded != null && decoded.equalsIgnoreCase(state.mac)) {
                                    match = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (match) {
                        found[0] = true;
                        stopCompanionScan();
                        tryConnectBleGatt(result.getDevice(), true);
                    }
                }
            };
            companionScanCallback = cb;
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            scanner.startScan(null, settings, cb);
            workHandler.postDelayed(() -> {
                stopCompanionScan();
                if (!found[0] && !closed && !yielded) {
                    scheduleReconnect();
                }
            }, BLE_SCAN_COMPANION_MS);
        } catch (Throwable t) {
            XposedCompat.debug("Companion BLE scan failed: " + t.getMessage());
            scheduleReconnect();
        }
    }

    private void stopCompanionScan() {
        ScanCallback cb = companionScanCallback;
        companionScanCallback = null;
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

    private BluetoothGattService findEdifierGattService(BluetoothGatt g) {
        if (g == null || g.getServices() == null) return null;
        String wanted = productMeta != null ? productMeta.serviceUuid : "";
        if (!wanted.isEmpty()) {
            try {
                BluetoothGattService exact = g.getService(UUID.fromString(wanted));
                if (exact != null) return exact;
            } catch (Throwable ignored) {
            }
        }
        for (BluetoothGattService svc : g.getServices()) {
            if (svc == null || svc.getUuid() == null) continue;
            String u = svc.getUuid().toString().toLowerCase(Locale.US);
            if (u.startsWith("4809") && u.endsWith(EDIFIER_GATT_SUFFIX)) {
                return svc;
            }
        }
        return null;
    }

    private static BluetoothGattCharacteristic findCharacteristic(
            BluetoothGattService svc, String preferredUuidStr, UUID fallbackUuid) {
        if (preferredUuidStr != null && !preferredUuidStr.isEmpty()) {
            try {
                BluetoothGattCharacteristic c = svc.getCharacteristic(UUID.fromString(preferredUuidStr));
                if (c != null) return c;
            } catch (Throwable ignored) {
            }
        }
        return svc.getCharacteristic(fallbackUuid);
    }

    private void closeGattQuietly(BluetoothGatt g) {
        synchronized (socketLock) {
            if (g == activeGatt) {
                activeGatt = null;
                activeWriteChar = null;
                gattConnecting = false;
            }
        }
        if (g != null) {
            try {
                g.disconnect();
            } catch (Throwable ignored) {
            }
            try {
                g.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private interface SocketFactory {
        BluetoothSocket create() throws Exception;
    }

    private BluetoothSocket tryConnect(SocketFactory factory, String label) {
        if (closed || yielded) return null;
        BluetoothSocket candidate = null;
        try {
            candidate = factory.create();
            if (candidate == null) return null;
            if (closed || yielded) {
                try {
                    candidate.close();
                } catch (Throwable ignored) {
                }
                return null;
            }
            connectingSocket = candidate;
            candidate.connect();
            if (closed || yielded) {
                try {
                    candidate.close();
                } catch (Throwable ignored) {
                }
                return null;
            }
            return candidate;
        } catch (Throwable t) {
            XposedCompat.log("RFCOMM " + label + " failed for " + state.mac + ": " + t.getMessage());
            if (candidate != null) {
                try {
                    candidate.close();
                } catch (Throwable ignored) {
                }
            }
            return null;
        } finally {
            if (connectingSocket == candidate) {
                connectingSocket = null;
            }
        }
    }

    private BluetoothSocket createReflectionSocket(int channel, boolean insecure) throws Exception {
        String name = insecure ? "createInsecureRfcommSocket" : "createRfcommSocket";
        Method m = device.getClass().getMethod(name, int.class);
        return (BluetoothSocket) m.invoke(device, channel);
    }

    private void startReader(final BluetoothSocket s) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[1024];
            try {
                InputStream is = s.getInputStream();
                while (!closed && !yielded && s == socket) {
                    int n = is.read(buf);
                    if (n < 0) {
                        break;
                    }
                    if (n > 0) {
                        List<EdifierFraming.Frame> frames = parser.feed(buf, 0, n);
                        for (EdifierFraming.Frame f : frames) {
                            handleFrame(f);
                        }
                    }
                }
            } catch (Throwable e) {
                if (disconnectExpected && SystemClock.uptimeMillis() <= expectedDisconnectUntilMs) {
                    String why = (disconnectReason != null && !disconnectReason.isEmpty())
                            ? disconnectReason : "power-off/repair command";
                    XposedCompat.log("Expected disconnect after " + why);
                } else if (!closed && !yielded) {
                    XposedCompat.debug("RFCOMM read ended: " + e.getMessage());
                }
            } finally {
                if (s == socket) {
                    closeSocketQuietly();
                    if (!closed && !yielded) {
                        if (disconnectExpected && SystemClock.uptimeMillis() <= expectedDisconnectUntilMs) {
                            disconnectExpected = false;
                            disconnectReason = "";
                        } else {
                            scheduleReconnect();
                        }
                    }
                }
            }
        }, "EdifierPods-RX-" + (state.mac.length() >= 5 ? state.mac.substring(state.mac.length() - 5) : "bt"));
        t.setDaemon(true);
        this.readerThread = t;
        t.start();
    }

    private void scheduleReconnect() {
        if (closed || yielded) return;
        long delay = reconnectDelayMs;
        reconnectDelayMs = Math.min(RECONNECT_BACKOFF_MAX_MS, (long) (reconnectDelayMs * 1.6));
        workHandler.postDelayed(this::connectLoop, delay);
    }

    private void closeSocketQuietly() {
        stopCompanionScan();
        BluetoothGatt g;
        BluetoothSocket pending = connectingSocket;
        connectingSocket = null;
        if (pending != null) {
            try {
                pending.close();
            } catch (Throwable ignored) {
            }
        }
        synchronized (socketLock) {
            outStream = null;
            BluetoothSocket s = socket;
            socket = null;
            g = activeGatt;
            activeGatt = null;
            activeWriteChar = null;
            gattConnecting = false;
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (g != null) {
            try {
                g.disconnect();
            } catch (Throwable ignored) {
            }
            try {
                g.close();
            } catch (Throwable ignored) {
            }
        }
    }

    // ==================== Paced Init Queries ====================

    private void scheduleInitialQueries() {
        // Priority sequence: 0xD8 capability bitmap -> 0xD0 battery -> 0xF2 device state -> 0xCC ANC -> 0xC6 FW version
        long d = 100L;
        postSend(EdifierProtocol.CMD_CAPABILITY_QUERY, EdifierProtocol.buildEmpty(), d);
        d += INIT_QUERY_PACING_MS;
        postSend(EdifierProtocol.CMD_BATTERY_QUERY, EdifierProtocol.buildEmpty(), d);
        d += INIT_QUERY_PACING_MS;
        postSend(EdifierProtocol.CMD_DEVICE_STATE_QUERY_F2, EdifierProtocol.buildEmpty(), d);
        d += INIT_QUERY_PACING_MS;
        postSend(EdifierProtocol.CMD_ANC_QUERY, EdifierProtocol.buildEmpty(), d);
        d += INIT_QUERY_PACING_MS;
        postSend(EdifierProtocol.CMD_FW_VERSION_QUERY, EdifierProtocol.buildEmpty(), d);
    }

    private void scheduleCapabilityGatedQueries(EdifierProtocol.DeviceCapabilities c) {
        long d = INIT_QUERY_PACING_MS;
        if (c.deviceStateQueryByCmdF2) {
            postSend(EdifierProtocol.CMD_DEVICE_STATE_QUERY_F2, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsWindNoise) {
            postSend(EdifierProtocol.CMD_WIND_NOISE_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsSpatialAudio) {
            postSend(EdifierProtocol.CMD_SPATIAL_AUDIO_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsScene) {
            postSend(EdifierProtocol.CMD_SCENE_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.eqGroupIndex > 0) {
            postSend(EdifierProtocol.CMD_EQ_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
            if (EdifierProtocolGroups.findCustomEqItem(c.eqGroupIndex) != null) {
                postSend(EdifierProtocol.CMD_CUSTOM_EQ_QUERY, EdifierProtocol.buildEmpty(), d);
                d += INIT_QUERY_PACING_MS;
            }
        }
        if (c.supportsLdac) {
            postSend(EdifierProtocol.CMD_LDAC_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsLhdc) {
            postSend(EdifierProtocol.CMD_LHDC_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsHdAudioCodec) {
            postSend(EdifierProtocol.CMD_HD_CODEC_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsMultipoint) {
            postSend(EdifierProtocol.CMD_MULTIPOINT_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsBtPairRecord) {
            postSend(EdifierProtocol.CMD_PAIR_RECORD_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsInEarDetect) {
            postSend(EdifierProtocol.CMD_IN_EAR_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsLed) {
            postSend(EdifierProtocol.CMD_LED_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsBeepSwitch) {
            postSend(EdifierProtocol.CMD_BEEP_SWITCH_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsBeepLanguage) {
            postSend(EdifierProtocol.CMD_PROMPT_LANG_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsTapSensitive) {
            postSend(EdifierProtocol.CMD_TAP_SENSITIVITY_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsBeepVolume) {
            postSend(EdifierProtocol.CMD_PROMPT_VOL_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsTimerShutdown) {
            postSend(EdifierProtocol.CMD_AUTO_OFF_QUERY, EdifierProtocol.buildEmpty(), d);
            d += INIT_QUERY_PACING_MS;
        }
        if (c.supportsNoAudioAutoOff) {
            postSend(EdifierProtocol.CMD_NO_AUDIO_OFF_QUERY, EdifierProtocol.buildEmpty(), d);
        }
    }

    private void postSend(final int cmd, final byte[] payload, long delayMs) {
        workHandler.postDelayed(() -> sendFrame(cmd, payload), Math.max(0L, delayMs));
    }

    private boolean sendFrame(int cmd, byte[] payload) {
        if (closed || yielded) return false;
        OutputStream os;
        BluetoothGatt gatt;
        BluetoothGattCharacteristic writeChar;
        synchronized (socketLock) {
            os = outStream;
            gatt = activeGatt;
            writeChar = activeWriteChar;
        }
        int pVer = protoVersion == EdifierFraming.PROTO_AUTO ? parser.getDetectedProtocol() : protoVersion;
        if (pVer <= 0) pVer = EdifierFraming.PROTO_V2;
        int mask = xorMask;
        byte[] wire = EdifierFraming.buildTxFrame(pVer, mask, cmd, payload);

        if (os != null) {
            try {
                synchronized (socketLock) {
                    os.write(wire);
                    os.flush();
                }
                XposedCompat.debug("TX(SPP) cmd=0x" + String.format(Locale.US, "%02X", cmd) + " [" + EdifierFraming.bytesToHex(wire) + "]");
                return true;
            } catch (Throwable t) {
                XposedCompat.debug("TX(SPP) failed cmd=0x" + String.format(Locale.US, "%02X", cmd) + ": " + t.getMessage());
                return false;
            }
        }
        if (gatt != null && writeChar != null) {
            try {
                int props = writeChar.getProperties();
                int writeType = (props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                        ? BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        : BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT;
                boolean ok;
                if (Build.VERSION.SDK_INT >= 33) {
                    ok = gatt.writeCharacteristic(writeChar, wire, writeType) == 0;
                } else {
                    writeChar.setWriteType(writeType);
                    writeChar.setValue(wire);
                    ok = gatt.writeCharacteristic(writeChar);
                }
                XposedCompat.debug("TX(BLE) cmd=0x" + String.format(Locale.US, "%02X", cmd) + " ok=" + ok);
                return ok;
            } catch (Throwable t) {
                XposedCompat.debug("TX(BLE) failed cmd=0x" + String.format(Locale.US, "%02X", cmd) + ": " + t.getMessage());
                return false;
            }
        }
        return false;
    }

    // ==================== Frame Dispatch ====================

    private void handleFrame(EdifierFraming.Frame f) {
        XposedCompat.debug("RX " + f.toHex());
        if (protoVersion == EdifierFraming.PROTO_AUTO && f.protocolVersion > 0) {
            protoVersion = f.protocolVersion;
            xorMask = f.xorMask;
            synchronized (state) {
                state.protocolVersion = protoVersion == EdifierFraming.PROTO_V1 ? 1 : 2;
                state.xorMask = xorMask;
            }
        }

        byte[] p = f.payload;
        boolean dirty = false;

        switch (f.cmd) {
            case EdifierProtocol.CMD_BATTERY_QUERY: {
                EdifierProtocol.BatteryReading br = EdifierProtocol.parseBattery(p);
                if (br != null) {
                    synchronized (state) {
                        if (br.isTws) {
                            if (br.left >= 0) state.leftBattery = br.left;
                            if (br.right >= 0) state.rightBattery = br.right;
                            if (br.box >= 0) state.caseBattery = br.box;
                        } else if (br.single >= 0) {
                            state.singleBattery = br.single;
                        }
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_DEVICE_STATE_QUERY_F2: {
                EdifierProtocol.DeviceStateReading ds = EdifierProtocol.parseDeviceStateF2(p);
                if (ds != null) {
                    synchronized (state) {
                        if (ds.isTws) {
                            if (ds.left >= 0) state.leftBattery = ds.left;
                            if (ds.right >= 0) state.rightBattery = ds.right;
                            if (ds.box >= 0) state.caseBattery = ds.box;
                            if (ds.caseStateKnown) state.caseCharging = ds.caseCharging;
                            if (ds.single >= 0 && state.leftBattery < 0 && state.rightBattery < 0) {
                                state.singleBattery = ds.single;
                            }
                        } else {
                            if (ds.single >= 0) state.singleBattery = ds.single;
                            if (ds.singleChargingKnown) state.singleCharging = ds.singleCharging;
                            if (ds.left >= 0) state.leftBattery = ds.left;
                            if (ds.right >= 0) state.rightBattery = ds.right;
                        }
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_CAPABILITY_QUERY: {
                EdifierProtocol.DeviceCapabilities parsed = EdifierProtocol.DeviceCapabilities.parse(p);
                this.caps = parsed;
                synchronized (state) {
                    state.capabilitiesLoaded = true;
                    state.ancGroupIndex = parsed.ncGroupIndex;
                    state.supportsNcAsm = parsed.ncGroupIndex > 0 || state.supportsNcAsm;
                    state.supportsWindNoise = parsed.supportsWindNoise;
                    state.supportsDsee = parsed.supportsWindNoise;
                    state.supportsSpatialAudio = parsed.supportsSpatialAudio;
                    state.supportsSpeakToChat = parsed.supportsSpatialAudio;
                    state.supportsScene = parsed.supportsScene;
                    state.eqGroupIndex = parsed.eqGroupIndex;
                    state.supportsEq = parsed.eqGroupIndex > 0;
                    state.tapGroupIndex = parsed.tapGroupIndex;
                    state.supportsTouchSensor = parsed.tapGroupIndex > 0;
                    state.supportsTapSensitive = parsed.supportsTapSensitive;
                    state.supportsLed = parsed.supportsLed;
                    state.supportsBeepSwitch = parsed.supportsBeepSwitch;
                    state.supportsBeepLanguage = parsed.supportsBeepLanguage;
                    state.supportsPromptVolume = parsed.supportsBeepVolume;
                    state.supportsWearDetect = parsed.supportsInEarDetect;
                    state.supportsMultipoint = parsed.supportsMultipoint;
                    state.supportsPairingRecord = parsed.supportsBtPairRecord;
                    state.supportsLdac = parsed.supportsLdac;
                    state.supportsLhdc = parsed.supportsLhdc;
                    state.supportsHdCodec = parsed.supportsHdAudioCodec;
                    state.supportsConnectionMode = parsed.supportsLdac || parsed.supportsLhdc || parsed.supportsHdAudioCodec;
                    state.supportsAutoPowerOff = parsed.supportsTimerShutdown;
                    state.supportsNoAudioAutoOff = parsed.supportsNoAudioAutoOff;
                    state.supportsShutdown = parsed.supportsShutdown;
                    state.supportsRepair = parsed.supportsRepair;
                    dirty = true;
                }
                // Re-decode cached ANC response if 0xCC arrived before 0xD8
                if (lastRawAncPayload != null) {
                    applyAncPayload(lastRawAncPayload);
                }
                scheduleCapabilityGatedQueries(parsed);
                break;
            }
            case EdifierProtocol.CMD_ANC_QUERY: {
                lastRawAncPayload = p.clone();
                dirty = applyAncPayload(p);
                break;
            }
            case EdifierProtocol.CMD_ANC_SET: {
                if (p.length >= 2) {
                    lastRawAncPayload = p.clone();
                    dirty = applyAncPayload(p);
                } else {
                    XposedCompat.debug("RX ANC_SET ACK: " + f.toHex());
                }
                break;
            }
            case EdifierProtocol.CMD_FW_VERSION_QUERY: {
                String fw = EdifierProtocol.parseFirmwareVersion(p);
                if (!fw.isEmpty()) {
                    synchronized (state) {
                        state.firmwareVersion = fw;
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_WIND_NOISE_QUERY:
            case EdifierProtocol.CMD_WIND_NOISE_SET: {
                boolean on = EdifierProtocol.parseBool(p);
                synchronized (state) {
                    state.windNoiseReduction = on;
                    state.dsee = on;
                    dirty = true;
                }
                break;
            }
            case EdifierProtocol.CMD_SPATIAL_AUDIO_QUERY:
            case EdifierProtocol.CMD_SPATIAL_AUDIO_SET: {
                boolean on = EdifierProtocol.parseBool(p);
                synchronized (state) {
                    state.spatialAudio = on;
                    state.supportsSpeakToChat = state.hasEffectiveSpatialAudio();
                    state.speakToChat = state.isEffectiveSpatialAudioOn();
                    dirty = true;
                }
                break;
            }
            case EdifierProtocol.CMD_SCENE_QUERY: {
                EdifierProtocol.SceneState ss = EdifierProtocol.parseSceneResponse(p);
                if (ss != null) {
                    synchronized (state) {
                        state.sceneIndex = ss.sceneIndex;
                        if (ss.groupIndex > 0) {
                            state.sceneGroupIndex = ss.groupIndex;
                        }
                        EdifierProtocolGroups.SceneItem si = EdifierProtocolGroups.findSceneItem(
                                state.sceneGroupIndex, ss.sceneIndex);
                        state.gameMode = si != null ? si.isGameMode() : (ss.sceneIndex == 1);
                        state.supportsSpeakToChat = state.hasEffectiveSpatialAudio();
                        state.speakToChat = state.isEffectiveSpatialAudioOn();
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_SCENE_SET: {
                XposedCompat.debug("RX SCENE_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_EQ_QUERY: {
                int eqIdx = EdifierProtocol.parseU8(p, -1);
                if (eqIdx >= 0) {
                    synchronized (state) {
                        state.eqPresetId = eqIdx;
                        EdifierProtocolGroups.EqItem item = EdifierProtocolGroups.findEqItem(state.eqGroupIndex, eqIdx);
                        if (item != null) {
                            state.eqPresetName = item.labelZh;
                        }
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_EQ_SET: {
                XposedCompat.debug("RX EQ_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_CUSTOM_EQ_QUERY: {
                EdifierProtocol.CustomEqState ceq = EdifierProtocol.parseCustomEqResponse(p);
                if (ceq != null) {
                    customEqIndex = ceq.eqIndex;
                    synchronized (state) {
                        state.customEqGroup = ceq.groupIndex;
                        state.eqBandCount = ceq.bands.size();
                        state.customEqData = EdifierProtocol.serializeCustomEqBands(ceq.bands);
                        dirty = true;
                    }
                    XposedCompat.debug("Parsed CustomEQ G" + ceq.groupIndex + " bands=" + ceq.bands.size()
                            + " data=" + state.customEqData);
                }
                break;
            }
            case EdifierProtocol.CMD_CUSTOM_EQ_SET: {
                XposedCompat.debug("RX CUSTOM_EQ_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_CUSTOM_EQ_RESET: {
                XposedCompat.debug("RX CUSTOM_EQ_RESET ACK: " + f.toHex());
                if (p.length >= 2) {
                    EdifierProtocol.CustomEqState ceq = EdifierProtocol.parseCustomEqResponse(p);
                    if (ceq != null) {
                        customEqIndex = ceq.eqIndex;
                        synchronized (state) {
                            state.customEqGroup = ceq.groupIndex;
                            state.eqBandCount = ceq.bands.size();
                            state.customEqData = EdifierProtocol.serializeCustomEqBands(ceq.bands);
                            dirty = true;
                        }
                        XposedCompat.debug("Parsed CustomEQ after reset G" + ceq.groupIndex
                                + " bands=" + ceq.bands.size() + " data=" + state.customEqData);
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_LDAC_QUERY:
            case EdifierProtocol.CMD_LDAC_SET: {
                int mode = EdifierProtocol.parseU8(p, -1);
                if (mode >= 0) {
                    synchronized (state) {
                        state.ldacMode = mode;
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_LHDC_QUERY: {
                int mode = EdifierProtocol.parseU8(p, -1);
                if (mode >= 0) {
                    synchronized (state) {
                        state.lhdcMode = mode;
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_LHDC_SET: {
                XposedCompat.debug("RX LHDC_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_LED_QUERY: {
                synchronized (state) {
                    state.ledEnabled = EdifierProtocol.parseBool(p);
                    dirty = true;
                }
                break;
            }
            case EdifierProtocol.CMD_LED_SET: {
                XposedCompat.debug("RX LED_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_BEEP_SWITCH_QUERY: {
                synchronized (state) {
                    state.beepSwitchEnabled = EdifierProtocol.parseBool(p);
                    dirty = true;
                }
                break;
            }
            case EdifierProtocol.CMD_BEEP_SWITCH_SET: {
                XposedCompat.debug("RX BEEP_SWITCH_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_PROMPT_LANG_QUERY: {
                int lang = EdifierProtocol.parseU8(p, -1);
                if (lang >= 0) {
                    synchronized (state) {
                        state.beepLanguage = lang;
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_PROMPT_LANG_SET: {
                XposedCompat.debug("RX PROMPT_LANG_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_TAP_SENSITIVITY_QUERY: {
                int sens = p.length >= 2 ? (p[1] & 0xFF) : EdifierProtocol.parseU8(p, -1);
                if (sens >= 0 && sens <= 2) {
                    synchronized (state) {
                        state.tapSensitivity = sens;
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_TAP_SENSITIVITY_SET: {
                XposedCompat.debug("RX TAP_SENSITIVITY_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_HD_CODEC_QUERY: {
                EdifierProtocol.HdCodecState hc = EdifierProtocol.parseHdCodecResponse(p);
                if (hc != null) {
                    synchronized (state) {
                        if (hc.groupIndex > 0) {
                            state.hdCodecGroup = hc.groupIndex;
                        }
                        state.hdCodecMode = hc.ldacMode;
                        state.hdLhdcMode = hc.lhdcMode;
                        dirty = true;
                    }
                    String key = hc.groupIndex + ":" + hc.ldacMode + ":" + hc.lhdcMode;
                    String msg = "RX HD_CODEC_QUERY G" + hc.groupIndex
                            + " ldac=" + hc.ldacMode + " lhdc=" + hc.lhdcMode
                            + " raw=" + f.toHex();
                    if (!key.equals(lastLoggedHdCodecKey)) {
                        lastLoggedHdCodecKey = key;
                        XposedCompat.log(msg);
                    } else {
                        XposedCompat.debug(msg);
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_HD_CODEC_SET: {
                XposedCompat.debug("RX HD_CODEC_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_DEVICE_EXCEPTION: {
                int code = EdifierProtocol.parseDeviceExceptionCode(p);
                if (code >= 0) {
                    String desc = EdifierProtocol.describeDeviceException(code);
                    XposedCompat.log("RX DEVICE_EXCEPTION (0x16) code=" + code + " (" + desc + ") raw=" + f.toHex());
                    synchronized (state) {
                        state.lastEvent = "ex:" + code + ":" + System.currentTimeMillis();
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_POWER_OFF: {
                XposedCompat.log("RX PowerOff ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_MULTIPOINT_QUERY:
            case EdifierProtocol.CMD_MULTIPOINT_SET: {
                EdifierProtocol.MultipointState mp = EdifierProtocol.parseMultipointState(p);
                if (mp != null) {
                    synchronized (state) {
                        state.multipointEnabled = mp.enabled;
                        state.multipointIndex = mp.isIndexed ? mp.index : -1;
                        dirty = true;
                    }
                    String key = mp.isIndexed + ":" + mp.index + ":" + mp.enabled;
                    String msg = "RX MULTIPOINT indexed=" + mp.isIndexed
                            + " idx=" + mp.index + " enabled=" + mp.enabled
                            + " restart=" + mp.restartRequired + " mutexHd=" + mp.mutuallyExclusiveWithHd;
                    if (!key.equals(lastLoggedMultipointKey)) {
                        lastLoggedMultipointKey = key;
                        XposedCompat.log(msg);
                    } else {
                        XposedCompat.debug(msg);
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_PAIR_RECORD_QUERY: {
                EdifierProtocol.PairingRecordList list = EdifierProtocol.parsePairingRecords(p);
                synchronized (state) {
                    state.multipointDevices = list.serializeCompact();
                    dirty = true;
                }
                break;
            }
            case EdifierProtocol.CMD_PROMPT_VOL_QUERY:
            case EdifierProtocol.CMD_PROMPT_VOL_SET: {
                int vol = EdifierProtocol.parseU8(p, -1);
                if (vol >= 0) {
                    synchronized (state) {
                        state.promptToneVolume = Math.max(0, Math.min(15, vol));
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_IN_EAR_QUERY: {
                if (p.length >= 2) {
                    synchronized (state) {
                        int g = p[0] & 0xFF;
                        int m = p[1] & 0xFF;
                        if (g > 0) state.inEarGroupIndex = g;
                        state.inEarMode = m;
                        state.wearAutoPause = m != 0;
                        dirty = true;
                    }
                } else if (p.length == 1) {
                    synchronized (state) {
                        int m = p[0] & 0xFF;
                        state.inEarMode = m;
                        state.wearAutoPause = m != 0;
                        dirty = true;
                    }
                }
                break;
            }
            case EdifierProtocol.CMD_IN_EAR_SET: {
                XposedCompat.debug("RX IN_EAR_SET ACK: " + f.toHex());
                break;
            }
            case EdifierProtocol.CMD_AUTO_OFF_QUERY:
            case EdifierProtocol.CMD_AUTO_OFF_SET: {
                int mins = EdifierProtocol.parseAutoOffMinutes(p);
                synchronized (state) {
                    state.autoPowerOffMinutes = mins;
                    dirty = true;
                }
                break;
            }
            case EdifierProtocol.CMD_NO_AUDIO_OFF_QUERY:
            case EdifierProtocol.CMD_NO_AUDIO_OFF_SET: {
                synchronized (state) {
                    state.noAudioAutoOff = EdifierProtocol.parseBool(p);
                    dirty = true;
                }
                break;
            }
            default:
                break;
        }

        if (dirty) {
            synchronized (state) {
                state.updatedAtMs = System.currentTimeMillis();
            }
            emitState();
        }
    }

    private boolean applyAncPayload(byte[] p) {
        EdifierProtocol.AncState anc = EdifierProtocol.parseAncResponse(p);
        if (anc == null) return false;
        synchronized (state) {
            int g = anc.groupIndex > 0 ? anc.groupIndex : state.ancGroupIndex;
            if (g > 0) state.ancGroupIndex = g;
            state.ancConfigIndex = anc.ancConfigIndex;
            EdifierProtocolGroups.AncItem item = EdifierProtocolGroups.findAncItem(state.ancGroupIndex, anc.ancConfigIndex);
            if (item != null) {
                state.ancMode = item.toSimpleAncMode();
                if (item.toSimpleAncMode() == ConfigStore.ANC_NC) {
                    lastNcSubmodeIndex = item.wireIndex;
                }
            } else {
                // Safe fallback when group is unknown (common Edifier convention: 1=Off, 2=ANC, 3=Ambient)
                if (anc.ancConfigIndex == 1) state.ancMode = ConfigStore.ANC_OFF;
                else if (anc.ancConfigIndex == 2) state.ancMode = ConfigStore.ANC_NC;
                else state.ancMode = ConfigStore.ANC_AMBIENT;
            }
            if (anc.hasGain()) {
                if (item != null && item.adjustableGain) {
                    int clamped = item.clampGain(anc.gainDb);
                    state.ancGainDb = clamped;
                    if (item.toSimpleAncMode() == ConfigStore.ANC_NC) {
                        lastNcGain = clamped;
                        state.asmLevel = Math.max(1, Math.min(20, clamped));
                    } else if (item.hasDiscreteGainStops()) {
                        lastAmbientGain = clamped;
                        state.asmLevel = clamped;
                    } else {
                        lastAmbientGain = clamped;
                        state.asmLevel = Math.max(1, Math.min(20, clamped + 10));
                    }
                } else {
                    state.ancGainDb = anc.gainDb;
                    state.asmLevel = Math.max(1, Math.min(20, anc.gainDb + 10));
                }
            }
            state.updatedAtMs = System.currentTimeMillis();
        }
        return true;
    }

    private void emitState() {
        if (listener != null) {
            listener.onStateUpdated(getStateSnapshot());
        }
    }

    // ==================== Command API ====================

    public void setSimpleAncMode(int mode) {
        int group = state.ancGroupIndex;
        int targetIdx = 1;
        if (mode == ConfigStore.ANC_NC && lastNcSubmodeIndex > 0
                && EdifierProtocolGroups.findAncItem(group, lastNcSubmodeIndex) != null) {
            targetIdx = lastNcSubmodeIndex;
        } else if (mode == ConfigStore.ANC_AMBIENT) {
            EdifierProtocolGroups.AncItem amb = EdifierProtocolGroups.findAmbientItem(group);
            targetIdx = amb != null ? amb.wireIndex : 3;
        } else if (mode == ConfigStore.ANC_OFF) {
            EdifierProtocolGroups.AncItem off = EdifierProtocolGroups.findOffItem(group);
            targetIdx = off != null ? off.wireIndex : 1;
        } else {
            EdifierProtocolGroups.AncItem nc = EdifierProtocolGroups.findPrimaryNcItem(group);
            targetIdx = nc != null ? nc.wireIndex : 2;
        }
        // Always pass null gain when switching top-level mode so 0xC1 sends 2 bytes
        // [groupIndex, targetIdx], preserving voice prompts (e.g. "环境音") and headset's saved stop.
        setAncSubmode(group, targetIdx, null);
    }

    public void setAncSubmode(int groupIndex, int ancConfigIndex, Integer gainDb) {
        int g = groupIndex > 0 ? groupIndex : Math.max(1, state.ancGroupIndex);
        EdifierProtocolGroups.AncItem item = EdifierProtocolGroups.findAncItem(g, ancConfigIndex);
        Integer effectiveGain = null;
        if (gainDb != null && item != null && item.adjustableGain) {
            effectiveGain = item.clampGain(gainDb);
            if (item.toSimpleAncMode() == ConfigStore.ANC_NC) {
                lastNcGain = effectiveGain;
            } else {
                lastAmbientGain = effectiveGain;
            }
        } else if (gainDb != null) {
            effectiveGain = gainDb;
        }
        synchronized (state) {
            state.ancGroupIndex = g;
            state.ancConfigIndex = ancConfigIndex;
            if (item != null) {
                state.ancMode = item.toSimpleAncMode();
                if (item.toSimpleAncMode() == ConfigStore.ANC_NC) {
                    lastNcSubmodeIndex = item.wireIndex;
                }
            }
            if (effectiveGain != null) {
                state.ancGainDb = effectiveGain;
                if (item != null && item.hasDiscreteGainStops()) {
                    state.asmLevel = effectiveGain;
                } else {
                    state.asmLevel = Math.max(1, Math.min(20, effectiveGain + 10));
                }
            }
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        sendAndReadback(
                EdifierProtocol.CMD_ANC_SET,
                EdifierProtocol.buildAncSet(g, ancConfigIndex, effectiveGain),
                EdifierProtocol.CMD_ANC_QUERY
        );
    }

    public void cycleAncMode() {
        if (cfg != null) cfg.reload(false);
        int cur = state.ancMode;
        int next;
        if (cfg != null && cfg.cycleMode == ConfigStore.CYCLE_2WAY) {
            next = (cur == ConfigStore.ANC_NC) ? ConfigStore.ANC_AMBIENT : ConfigStore.ANC_NC;
        } else {
            if (cur == ConfigStore.ANC_NC) next = ConfigStore.ANC_AMBIENT;
            else if (cur == ConfigStore.ANC_AMBIENT) next = ConfigStore.ANC_OFF;
            else next = ConfigStore.ANC_NC;
        }
        setSimpleAncMode(next);
    }

    public void setWindNoise(boolean enabled) {
        sendAndReadback(EdifierProtocol.CMD_WIND_NOISE_SET,
                EdifierProtocol.buildWindNoiseSet(enabled),
                EdifierProtocol.CMD_WIND_NOISE_QUERY);
    }

    public void setSpatialAudio(boolean enabled) {
        if (state.supportsSpatialAudio) {
            synchronized (state) {
                state.spatialAudio = enabled;
                state.speakToChat = enabled;
                state.updatedAtMs = System.currentTimeMillis();
            }
            emitState();
            sendAndReadback(EdifierProtocol.CMD_SPATIAL_AUDIO_SET,
                    EdifierProtocol.buildSpatialAudioSet(enabled),
                    EdifierProtocol.CMD_SPATIAL_AUDIO_QUERY);
            return;
        }
        EdifierProtocolGroups.SceneItem spatialItem = EdifierProtocolGroups.findSpatialSceneItem(state.sceneGroupIndex);
        if (spatialItem != null) {
            EdifierProtocolGroups.SceneItem musicItem = EdifierProtocolGroups.findMusicSceneItem(state.sceneGroupIndex);
            int targetIdx = enabled ? spatialItem.wireIndex : (musicItem != null ? musicItem.wireIndex : 0);
            setScene(0, targetIdx);
        }
    }

    public void setScene(int groupIndex, int sceneIndex) {
        synchronized (state) {
            state.sceneIndex = sceneIndex;
            EdifierProtocolGroups.SceneItem si = EdifierProtocolGroups.findSceneItem(state.sceneGroupIndex, sceneIndex);
            state.gameMode = si != null ? si.isGameMode() : (sceneIndex == 1);
            state.supportsSpeakToChat = state.hasEffectiveSpatialAudio();
            state.speakToChat = state.isEffectiveSpatialAudioOn();
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        boolean includeGroup = groupIndex > 0;
        sendAndReadback(EdifierProtocol.CMD_SCENE_SET,
                EdifierProtocol.buildSceneSet(groupIndex, sceneIndex, includeGroup),
                EdifierProtocol.CMD_SCENE_QUERY);
    }

    public void setGameMode(boolean enabled) {
        int g = state.sceneGroupIndex;
        EdifierProtocolGroups.SceneItem[] items = EdifierProtocolGroups.getSceneGroup(g);
        int target = enabled ? 1 : 0;
        for (EdifierProtocolGroups.SceneItem it : items) {
            if (enabled && it.isGameMode()) {
                target = it.wireIndex;
                break;
            }
            if (!enabled && !it.isGameMode()) {
                target = it.wireIndex;
                break;
            }
        }
        setScene(0, target);
    }

    public void setEqPreset(int eqConfigIndex) {
        final EdifierProtocolGroups.EqItem item;
        synchronized (state) {
            state.eqPresetId = eqConfigIndex;
            item = EdifierProtocolGroups.findEqItem(state.eqGroupIndex, eqConfigIndex);
            if (item != null) {
                state.eqPresetName = item.labelZh;
            }
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        sendAndReadback(EdifierProtocol.CMD_EQ_SET,
                EdifierProtocol.buildEqSet(eqConfigIndex),
                EdifierProtocol.CMD_EQ_QUERY);
        if (item != null && item.isCustomEq()) {
            workHandler.postDelayed(() -> sendFrame(EdifierProtocol.CMD_CUSTOM_EQ_QUERY,
                    EdifierProtocol.buildEmpty()), 350L);
        }
    }

    public void queryCustomEq() {
        workHandler.post(() -> sendFrame(EdifierProtocol.CMD_CUSTOM_EQ_QUERY, EdifierProtocol.buildEmpty()));
    }

    public void setCustomEqBand(int bandIdx, int filterMode, int freqHz, float gainDb, float qFactor) {
        final int cg;
        synchronized (state) {
            cg = state.customEqGroup > 0 ? state.customEqGroup : 1;
            List<EdifierProtocol.CustomEqBand> bands =
                    EdifierProtocol.parseCustomEqBandsCompact(state.customEqData, cg);
            boolean updated = false;
            for (EdifierProtocol.CustomEqBand b : bands) {
                if (b.index == bandIdx) {
                    b.filterMode = filterMode;
                    b.freqHz = freqHz;
                    b.gainDb = gainDb;
                    b.qFactor = qFactor;
                    updated = true;
                    break;
                }
            }
            if (!updated) {
                bands.add(new EdifierProtocol.CustomEqBand(bandIdx, filterMode, freqHz, gainDb, qFactor));
            }
            state.customEqGroup = cg;
            state.customEqData = EdifierProtocol.serializeCustomEqBands(bands);
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        workHandler.post(() -> {
            byte[] payload = EdifierProtocol.buildCustomEqSetBand(
                    cg, customEqIndex, bandIdx, filterMode, freqHz, gainDb, qFactor);
            boolean ok = sendFrame(EdifierProtocol.CMD_CUSTOM_EQ_SET, payload);
            XposedCompat.debug("TX CustomEqSet G" + cg + " band=" + bandIdx
                    + " freq=" + freqHz + " gain=" + gainDb + " Q=" + qFactor + " ok=" + ok);
            if (ok) {
                workHandler.postDelayed(() -> sendFrame(EdifierProtocol.CMD_CUSTOM_EQ_QUERY,
                        EdifierProtocol.buildEmpty()), POST_SET_READBACK_MS);
            }
        });
    }

    public void resetCustomEq() {
        sendAndReadback(EdifierProtocol.CMD_CUSTOM_EQ_RESET,
                EdifierProtocol.buildEmpty(),
                EdifierProtocol.CMD_CUSTOM_EQ_QUERY);
    }

    public void setLdacMode(int mode) {
        synchronized (state) {
            state.ldacMode = mode;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        sendAndReadback(EdifierProtocol.CMD_LDAC_SET,
                EdifierProtocol.buildLdacSet(mode),
                EdifierProtocol.CMD_LDAC_QUERY);
    }

    public void setHdCodecMode(int mode) {
        setHdCodecMode(0, mode);
    }

    public void setHdCodecMode(int groupOverride, int mode) {
        final int g = groupOverride > 0 ? groupOverride : (state.hdCodecGroup > 0 ? state.hdCodecGroup : 0x11);
        EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(g);
        if (spec.supportsLhdc && !spec.supportsLdac) {
            setHdCodecMode(g, 0, mode);
        } else {
            setHdCodecMode(g, mode, 0);
        }
    }

    public void setHdCodecMode(int groupOverride, int ldacMode, int lhdcMode) {
        final int g = groupOverride > 0 ? groupOverride : (state.hdCodecGroup > 0 ? state.hdCodecGroup : 0x11);
        final EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(g);
        final int effLdac = spec.supportsLdac ? Math.max(0, ldacMode) : 0;
        final int effLhdc = spec.supportsLhdc ? Math.max(0, lhdcMode) : 0;
        synchronized (state) {
            state.hdCodecGroup = g;
            state.hdCodecMode = effLdac;
            state.hdLhdcMode = effLhdc;
            if (spec.closesMultipoint() && (effLdac > 0 || effLhdc > 0)) {
                state.multipointEnabled = false;
            }
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        disconnectExpected = true;
        disconnectReason = spec.requiresRepair()
                ? "HD codec switch (headset entering pairing mode)"
                : "HD codec switch (headset reconnecting)";
        expectedDisconnectUntilMs = SystemClock.uptimeMillis() + 5000L;
        workHandler.post(() -> {
            byte[] payload = EdifierProtocol.buildHdCodecSet(g, effLdac, effLhdc);
            boolean ok = sendFrame(EdifierProtocol.CMD_HD_CODEC_SET, payload);
            XposedCompat.log("TX HD_CODEC_SET G" + g + " ldac=" + effLdac + " lhdc=" + effLhdc
                    + " len=" + payload.length + " ok=" + ok);
            if (ok && !spec.requiresRepair()) {
                workHandler.postDelayed(() -> sendFrame(EdifierProtocol.CMD_HD_CODEC_QUERY,
                        EdifierProtocol.buildEmpty()), POST_SET_READBACK_MS);
            }
        });
    }

    public void setMultipoint(boolean enabled) {
        final int mpIndex;
        synchronized (state) {
            mpIndex = state.multipointIndex;
            state.multipointEnabled = enabled;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        final boolean indexed = mpIndex >= 0;
        final boolean restart = !indexed || mpIndex == 0 || mpIndex == 2 || mpIndex == 0xFF;
        if (restart) {
            disconnectExpected = true;
            disconnectReason = "multipoint switch";
            expectedDisconnectUntilMs = SystemClock.uptimeMillis() + 5000L;
        }
        byte[] payload = EdifierProtocol.buildMultipointSet(indexed, mpIndex, enabled);
        XposedCompat.log("TX MULTIPOINT_SET indexed=" + indexed + " idx=" + mpIndex
                + " enabled=" + enabled + " len=" + payload.length);
        sendAndReadback(EdifierProtocol.CMD_MULTIPOINT_SET,
                payload,
                EdifierProtocol.CMD_MULTIPOINT_QUERY);
    }

    public void performMultipointAction(String targetMac, int actionType) {
        byte[] payload = EdifierProtocol.buildPairRecordAction(targetMac);
        if (payload.length != 6) return;
        int cmd = EdifierProtocol.CMD_PAIR_RECORD_CONNECT;
        if (actionType == EdifierProtocol.MP_ACTION_DISCONNECT) cmd = EdifierProtocol.CMD_PAIR_RECORD_DISCONNECT;
        else if (actionType == EdifierProtocol.MP_ACTION_DELETE) cmd = EdifierProtocol.CMD_PAIR_RECORD_DELETE;
        sendAndReadback(cmd, payload, EdifierProtocol.CMD_PAIR_RECORD_QUERY);
    }

    public void setPromptVolume(int volume) {
        sendAndReadback(EdifierProtocol.CMD_PROMPT_VOL_SET,
                EdifierProtocol.buildPromptVolumeSet(volume),
                EdifierProtocol.CMD_PROMPT_VOL_QUERY);
    }

    public void setTapSetting(int optionType, int funcIndex, int childIndex) {
        workHandler.post(() -> sendFrame(EdifierProtocol.CMD_TAP_SET,
                EdifierProtocol.buildTapSet(optionType, funcIndex, childIndex)));
    }

    public void setTapSensitivity(int index) {
        sendAndReadback(EdifierProtocol.CMD_TAP_SENSITIVITY_SET,
                EdifierProtocol.buildTapSensitivitySet(index),
                EdifierProtocol.CMD_TAP_SENSITIVITY_QUERY);
    }

    public void setWearDetect(boolean enabled) {
        setInEarMode(state.inEarGroupIndex, enabled ? 1 : 0);
    }

    public void setInEarMode(int groupIndex, int modeIndex) {
        int g = groupIndex > 0 ? groupIndex : Math.max(1, state.inEarGroupIndex);
        synchronized (state) {
            state.inEarGroupIndex = g;
            state.inEarMode = modeIndex;
            state.wearAutoPause = modeIndex != 0;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        sendAndReadback(EdifierProtocol.CMD_IN_EAR_SET,
                EdifierProtocol.buildInEarSet(g, modeIndex),
                EdifierProtocol.CMD_IN_EAR_QUERY);
    }

    public void setLedEnabled(boolean enabled) {
        synchronized (state) {
            state.ledEnabled = enabled;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        sendAndReadback(EdifierProtocol.CMD_LED_SET,
                EdifierProtocol.buildLedSet(enabled),
                EdifierProtocol.CMD_LED_QUERY);
    }

    public void setBeepSwitchEnabled(boolean enabled) {
        synchronized (state) {
            state.beepSwitchEnabled = enabled;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        sendAndReadback(EdifierProtocol.CMD_BEEP_SWITCH_SET,
                EdifierProtocol.buildBeepSwitchSet(enabled),
                EdifierProtocol.CMD_BEEP_SWITCH_QUERY);
    }

    public void setBeepLanguage(int langIndex) {
        synchronized (state) {
            state.beepLanguage = langIndex;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        sendAndReadback(EdifierProtocol.CMD_PROMPT_LANG_SET,
                EdifierProtocol.buildPromptLangSet(langIndex),
                EdifierProtocol.CMD_PROMPT_LANG_QUERY);
    }

    public void setLhdcMode(int mode) {
        synchronized (state) {
            state.lhdcMode = mode;
            state.updatedAtMs = System.currentTimeMillis();
        }
        emitState();
        disconnectExpected = true;
        disconnectReason = "LHDC switch (headset entering pairing mode)";
        expectedDisconnectUntilMs = SystemClock.uptimeMillis() + 5000L;
        sendAndReadback(EdifierProtocol.CMD_LHDC_SET,
                EdifierProtocol.buildLhdcSet(mode),
                EdifierProtocol.CMD_LHDC_QUERY);
    }

    public void setAutoPowerOff(int minutes) {
        if (minutes <= 0) {
            sendAndReadback(EdifierProtocol.CMD_AUTO_OFF_CANCEL,
                    EdifierProtocol.buildEmpty(),
                    EdifierProtocol.CMD_AUTO_OFF_QUERY);
        } else {
            sendAndReadback(EdifierProtocol.CMD_AUTO_OFF_SET,
                    EdifierProtocol.buildAutoOffSet(minutes),
                    EdifierProtocol.CMD_AUTO_OFF_QUERY);
        }
    }

    public void setNoAudioAutoOff(boolean enabled) {
        sendAndReadback(EdifierProtocol.CMD_NO_AUDIO_OFF_SET,
                EdifierProtocol.buildNoAudioAutoOffSet(enabled),
                EdifierProtocol.CMD_NO_AUDIO_OFF_QUERY);
    }

    public void powerOff() {
        // Explicit user power-off must never be dropped by stale handover state
        yielded = false;
        disconnectExpected = true;
        disconnectReason = "power-off command";
        expectedDisconnectUntilMs = SystemClock.uptimeMillis() + POWER_OFF_GRACE_MS;
        workHandler.post(() -> {
            boolean hasLink;
            synchronized (socketLock) {
                hasLink = (outStream != null) || (activeGatt != null && activeWriteChar != null);
            }
            if (!hasLink) {
                XposedCompat.log("powerOff: socket closed for " + state.mac + ", attempting quick reconnect");
                pendingPowerOffAfterConnect = true;
                connectLoop();
                return;
            }
            boolean ok = sendFrame(EdifierProtocol.CMD_POWER_OFF, EdifierProtocol.buildEmpty());
            XposedCompat.log("TX PowerOff (0xEC 0xCE) ok=" + ok + " mac=" + state.mac);
        });
    }

    public void enterPairingMode() {
        disconnectExpected = true;
        disconnectReason = "enter-pairing command";
        expectedDisconnectUntilMs = SystemClock.uptimeMillis() + POWER_OFF_GRACE_MS;
        workHandler.post(() -> sendFrame(EdifierProtocol.CMD_REPAIR, EdifierProtocol.buildEmpty()));
    }

    public void refreshAll() {
        if (closed || yielded) return;
        scheduleInitialQueries();
    }

    private void sendAndReadback(final int setCmd, final byte[] setPayload, final int queryCmd) {
        workHandler.post(() -> {
            if (sendFrame(setCmd, setPayload) && queryCmd > 0) {
                workHandler.postDelayed(() -> sendFrame(queryCmd, EdifierProtocol.buildEmpty()), POST_SET_READBACK_MS);
            }
        });
    }

    private static String safeGetName(BluetoothDevice dev) {
        return EdifierDeviceDetector.effectiveDeviceName(dev);
    }

    private static String safeGetAddress(BluetoothDevice dev) {
        try {
            String a = dev.getAddress();
            return a != null ? a.trim().toUpperCase(Locale.US) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
