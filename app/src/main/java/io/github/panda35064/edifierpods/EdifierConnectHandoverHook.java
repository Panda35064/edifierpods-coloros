package io.github.panda35064.edifierpods;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hooks official {@code com.edifier.edifierconnect} Activity lifecycle to notify
 * {@code com.android.bluetooth} to yield the RFCOMM SPP channel while the official
 * Edifier Connect app is in the foreground, and automatically release any background
 * SPP/BLE socket when the user leaves it so EdifierPods can connect cleanly.
 */
public final class EdifierConnectHandoverHook {
    private static final AtomicInteger sActiveActivities = new AtomicInteger(0);
    private static volatile boolean sInstalled;
    private static volatile boolean sForegroundSent;
    private static volatile Context sAppContext;
    private static volatile ClassLoader sClassLoader;

    private EdifierConnectHandoverHook() {
    }

    public static void install(ClassLoader cl, final ConfigStore.HookConfig cfg) {
        if (sInstalled) {
            return;
        }
        String procName = safeProcessName();
        if (procName.contains(":unimp")) {
            return;
        }
        sInstalled = true;
        sClassLoader = cl;

        try {
            XposedCompat.findAndHookMethod(
                    Activity.class,
                    "onStart",
                    new XposedCompat.XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                            cfg.reload(false);
                            if (!cfg.bridgeEnabled || !cfg.handover) return;
                            if (param.thisObject instanceof Context) {
                                rememberContext((Context) param.thisObject);
                                onActivityEnteredForeground(cfg.debugMode);
                            }
                        }
                    }
            );
            XposedCompat.findAndHookMethod(
                    Activity.class,
                    "onResume",
                    new XposedCompat.XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                            cfg.reload(false);
                            if (!cfg.bridgeEnabled || !cfg.handover) return;
                            if (param.thisObject instanceof Context) {
                                rememberContext((Context) param.thisObject);
                                if (!sForegroundSent) {
                                    sForegroundSent = true;
                                    sendHandover(sAppContext, true, cfg.debugMode);
                                }
                            }
                        }
                    }
            );
            XposedCompat.findAndHookMethod(
                    Activity.class,
                    "onStop",
                    new XposedCompat.XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                            cfg.reload(false);
                            if (!cfg.bridgeEnabled || !cfg.handover) return;
                            if (param.thisObject instanceof Context) {
                                rememberContext((Context) param.thisObject);
                                onActivityLeftForeground(cfg);
                            }
                        }
                    }
            );
            XposedCompat.log("EdifierConnect handover hook installed in " + procName);
        } catch (Throwable t) {
            XposedCompat.log("EdifierConnect handover hook error: " + t.getMessage());
        }
    }

    private static void rememberContext(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        sAppContext = app != null ? app : ctx;
    }

    private static void onActivityEnteredForeground(boolean debug) {
        int count = sActiveActivities.incrementAndGet();
        if (count == 1 && !sForegroundSent) {
            sForegroundSent = true;
            sendHandover(sAppContext, true, debug);
        }
    }

    private static void onActivityLeftForeground(final ConfigStore.HookConfig cfg) {
        int remaining = sActiveActivities.updateAndGet(v -> Math.max(0, v - 1));
        if (remaining > 0) {
            return;
        }
        // Send immediately without a delay inside Edifier Connect so swiping away
        // the app from Recents cannot kill the process before active=false is sent!
        // Resume debouncing lives inside com.android.bluetooth (BluetoothHook).
        sForegroundSent = false;
        boolean released = tryDisconnectOfficialManagers(sClassLoader);
        if (cfg.debugMode) {
            XposedCompat.forwardLogToBt(sAppContext, "EC",
                    "Left foreground, releasedSocket=" + released);
        }
        sendHandover(sAppContext, false, cfg.debugMode);
    }

    private static boolean tryDisconnectOfficialManagers(ClassLoader cl) {
        if (cl == null) return false;
        boolean any = false;
        String[] candidates = {
                "com.edifier.product_connect.connect.spp.SPPManager",
                "com.edifier.product_connect.connect.ble.BLEManager",
                "com.edifier.lib_edifier_device.manager.SPPManager",
                "com.edifier.lib_edifier_device.manager.BLEManager"
        };
        for (String clsName : candidates) {
            try {
                Class<?> cls = Class.forName(clsName, false, cl);
                Object instance = findSingletonInstance(cls);
                if (instance == null) continue;
                for (String methodName : new String[]{"disConnect", "disconnect", "close", "release"}) {
                    try {
                        Method m = cls.getMethod(methodName);
                        if (m.getParameterCount() == 0) {
                            m.invoke(instance);
                            any = true;
                            String msg = "Released background Edifier Connect socket via " + clsName + "." + methodName;
                            XposedCompat.log(msg);
                            XposedCompat.forwardLogToBt(sAppContext, "EC", msg);
                            break;
                        }
                    } catch (NoSuchMethodException ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return any;
    }

    private static Object findSingletonInstance(Class<?> cls) {
        // Kotlin Companion.getGetInstance() pattern used by EC v8.5.8 SPPManager & BLEManager
        try {
            Field cf = cls.getDeclaredField("Companion");
            cf.setAccessible(true);
            Object companion = cf.get(null);
            if (companion != null) {
                for (String mName : new String[]{"getGetInstance", "getInstance"}) {
                    try {
                        Method m = companion.getClass().getMethod(mName);
                        Object inst = m.invoke(companion);
                        if (inst != null) return inst;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        for (String fieldName : new String[]{"INSTANCE", "instance", "sInstance"}) {
            try {
                Field f = cls.getDeclaredField(fieldName);
                f.setAccessible(true);
                Object obj = f.get(null);
                if (obj != null) return obj;
            } catch (Throwable ignored) {
            }
        }
        try {
            Method m = cls.getMethod("getInstance");
            return m.invoke(null);
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void sendHandover(Context ctx, boolean active, boolean debug) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ConfigStore.ACTION_HANDOVER);
            i.setPackage("com.android.bluetooth");
            i.putExtra(ConfigStore.EXTRA_HANDOVER_ACTIVE, active);
            ctx.sendBroadcast(i);
            if (debug) {
                XposedCompat.forwardLogToBt(ctx, "EC", "Sent handover active=" + active);
            }
            XposedCompat.debug("Sent EdifierConnect handover active=" + active);
        } catch (Throwable ignored) {
        }
    }

    private static String safeProcessName() {
        try {
            String p = Application.getProcessName();
            return p != null ? p : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
