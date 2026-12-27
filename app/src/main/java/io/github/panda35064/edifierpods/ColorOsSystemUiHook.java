package io.github.panda35064.edifierpods;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Hooks ColorOS SystemUI components:
 * <ul>
 *   <li>{@code OplusBluetoothTile}: displays 3-segment battery and active ANC mode.</li>
 *   <li>{@code EarphoneController}: connects volume-slider ANC controls with Sony headsets.</li>
 *   <li>{@code *OutputBluetoothDeviceIconProvider}: supplies transparent Sony artwork for media switcher.</li>
 * </ul>
 */
public final class ColorOsSystemUiHook {
    private static volatile Object sBluetoothTile;
    private static volatile Object sEarphoneController;
    private static volatile Object sNoiseReductionTile;
    private static volatile Object sSpatialAudioTile;
    private static volatile Object sSeedlingPluginManager;
    private static volatile Object sSeedlingPlugin;
    private static volatile Object sCustomRowManager;
    private static volatile String sInjectedEarMac = "";
    private static volatile boolean sInjectedSpeakSupport;
    private static volatile int sOptimisticAncMode = -1;
    private static volatile long sOptimisticAncUntilMs = 0L;
    private static volatile Boolean sOptimisticSpeakVal;
    private static volatile long sOptimisticSpeakUntilMs = 0L;
    private static final String SERVICE_ID_EARPHONE_FLUID = "268451845";
    private static final String CLASS_FLUID_CARD_VIEW = "com.oplus.systemui.plugins.seedling.card.ui.view.CardView";
    private static final String CLASS_FLUID_INSTANT_CONTAINER = "com.oplus.systemui.plugins.seedling.card.ui.view.InstantContainer";
    private static final String CLASS_SEEDLING_PLUGIN_MANAGER = "com.oplus.systemui.statusbar.seeding.SeedlingPluginManager";
    private static final String CLASS_CUSTOM_ROW_MANAGER = "com.oplus.systemui.statusbar.notification.customcard.OplusCustomRowControllerManager";
    private static final String CLASS_CUSTOM_ROW_CLICK = "com.oplus.systemui.statusbar.notification.customcard.OplusCustomRowControllerManager$setupDebounceClickListener$1";
    private static final String ACTION_COLOROS_DETAIL_PANEL = "com.oplus.mydevices.ACTION_DEVICE_DETAILED_PANEL";
    private static final String PKG_MYDEVICES = "com.heytap.mydevices";
    private static final Map<ClassLoader, Boolean> HOOKED_FLUID_LOADERS = new WeakHashMap<>();
    private static final Set<Method> HOOKED_PLUGIN_TOUCH_METHODS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Map<View, Boolean> TRACKED_FLUID_CARDS = new WeakHashMap<>();
    private static final Map<View, Boolean> OWNED_CLICK_VIEWS = new WeakHashMap<>();
    private static final Map<View, FluidTouchState> FLUID_TOUCH_STATES = new WeakHashMap<>();
    private static volatile long sLastFluidTapOpenMs;
    private static volatile long sLastFluidTouchDiagMs;
    private static volatile boolean sDispatchingSyntheticTouch;
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile ConfigStore.HookConfig sConfig;
    private static volatile boolean sReceiverHooked;

    private static final class FluidTouchState {
        float downX;
        float downY;
        long downMs;
        boolean moved;
        boolean downOnExpandedInstant;
    }

    private static final View.OnClickListener FLUID_CARD_CLICK_LISTENER = v -> {
        if (v == null) return;
        if (isInstantContainerView(v) && !isInstantContainerExpanded(v)) return;
        Context ctx = v.getContext();
        if (!canHandleFluidTap(ctx)) return;
        ConfigStore.HeadsetState hs = ConfigStore.readGlobalState(ctx);
        if (hs == null || !hs.connected || hs.mac == null || hs.mac.trim().isEmpty()) {
            return;
        }
        boolean matched = isTrackedFluidCard(v) || !matchEarphoneFluidText(v, hs).isEmpty();
        if (!matched) {
            return;
        }
        tryTriggerFluidTapOpen(ctx, hs, false, v, v.getClass().getSimpleName() + ".onClick");
    };

    private ColorOsSystemUiHook() {
    }

    public static void install(ClassLoader cl, ConfigStore.HookConfig cfg) {
        sConfig = cfg;
        hookBluetoothTile(cl, cfg);
        hookEarphoneController(cl, cfg);
        hookOutputDeviceIcons(cl, cfg);
        hookDeviceCardIcons(cl, cfg);
        hookFluidCloudClick(cl, cfg);
        XposedCompat.log("ColorOsSystemUiHook installed");
    }

    private static void hookFluidCloudClick(ClassLoader cl, ConfigStore.HookConfig cfg) {
        hookCustomRowClick(cl, cfg);
        hookSeedlingPluginConnect(cl, cfg);
    }

    private static void hookCustomRowClick(ClassLoader cl, ConfigStore.HookConfig cfg) {
        try {
            Class<?> clickCls = XposedCompat.findClassIfExists(CLASS_CUSTOM_ROW_CLICK, cl);
            if (clickCls != null) {
                XposedCompat.hookAllMethods(clickCls, "onClick", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                        if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof View)) {
                            return;
                        }
                        View rowView = (View) param.args[0];
                        Object entry = invokeNoArgIfExists(rowView, "getEntry");
                        String sid = extractCustomRowServiceId(entry);
                        if (!isEarphoneFluidServiceId(sid)) {
                            return;
                        }
                        Context ctx = rowView.getContext();
                        if (!canHandleFluidTap(ctx)) {
                            return;
                        }
                        ConfigStore.HeadsetState hs = ConfigStore.readGlobalState(ctx);
                        if (hs == null || !hs.connected || hs.mac == null || hs.mac.trim().isEmpty()) {
                            return;
                        }
                        if (tryTriggerFluidTapOpen(ctx, hs, true, null, "OplusCustomRow.onClick(sid=" + sid + ")")) {
                            XposedCompat.log("Fluid Cloud OplusCustomRow clicked -> opening Level-1 panel (serviceId=" + sid + ")");
                            param.setResult(null);
                        }
                    }
                });
                XposedCompat.log("ColorOsSystemUiHook: Fluid Cloud OplusCustomRow click hook installed");
            }
        } catch (Throwable t) {
            XposedCompat.log("ColorOsSystemUiHook: OplusCustomRow click hook skipped: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }

        try {
            Class<?> mgrCls = XposedCompat.findClassIfExists(CLASS_CUSTOM_ROW_MANAGER, cl);
            if (mgrCls != null) {
                XposedCompat.hookAllMethods(mgrCls, "callPluginStartActivity", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                        if (param.thisObject != null) {
                            sCustomRowManager = param.thisObject;
                        }
                        if (param.args == null || param.args.length < 1 || !(param.args[0] instanceof String)) {
                            return;
                        }
                        String serviceKey = (String) param.args[0];
                        String matchedSid = isEarphoneFluidServiceId(serviceKey)
                                ? serviceKey
                                : findCustomRowServiceIdByKey(param.thisObject, serviceKey);
                        if (!isEarphoneFluidServiceId(matchedSid)) {
                            return;
                        }
                        Context hostCtx = resolveSystemUiHostContext(null);
                        if (!canHandleFluidTap(hostCtx)) {
                            return;
                        }
                        ConfigStore.HeadsetState hs = ConfigStore.readGlobalState(hostCtx);
                        if (hs == null || !hs.connected || hs.mac == null || hs.mac.trim().isEmpty()) {
                            return;
                        }
                        if (tryTriggerFluidTapOpen(hostCtx, hs, true, null, "callPluginStartActivity(sid=" + matchedSid + ")")) {
                            param.setResult(null);
                        }
                    }
                });
                XposedCompat.log("ColorOsSystemUiHook: Fluid Cloud OplusCustomRowControllerManager fallback hook installed");
            }
        } catch (Throwable t) {
            XposedCompat.log("ColorOsSystemUiHook: OplusCustomRowControllerManager fallback hook skipped: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static void hookSeedlingPluginConnect(ClassLoader cl, ConfigStore.HookConfig cfg) {
        try {
            Class<?> mgrCls = XposedCompat.findClassIfExists(CLASS_SEEDLING_PLUGIN_MANAGER, cl);
            if (mgrCls != null) {
                XposedCompat.hookAllMethods(mgrCls, "onPluginConnected", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        if (param.thisObject != null) {
                            sSeedlingPluginManager = param.thisObject;
                        }
                        if (param.args == null || param.args.length < 1) {
                            return;
                        }
                        ConfigStore.HookConfig effectiveCfg = sConfig != null ? sConfig : cfg;
                        if (param.args[0] != null) {
                            sSeedlingPlugin = param.args[0];
                            hookFluidCloudPluginClasses(
                                    param.args[0].getClass().getClassLoader(),
                                    effectiveCfg,
                                    "SeedlingPluginManager.onPluginConnected");
                        }
                        if (param.args.length >= 2 && param.args[1] instanceof Context) {
                            hookFluidCloudPluginClasses(
                                    ((Context) param.args[1]).getClassLoader(),
                                    effectiveCfg,
                                    "SeedlingPluginManager.pluginContext");
                        }
                    }
                });
                XposedCompat.log("ColorOsSystemUiHook: Fluid Cloud SeedlingPluginManager hook installed");
            }
        } catch (Throwable t) {
            XposedCompat.log("ColorOsSystemUiHook: SeedlingPluginManager hook skipped: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }

        try {
            Class<?> mgrCls = XposedCompat.findClassIfExists(CLASS_CUSTOM_ROW_MANAGER, cl);
            if (mgrCls != null) {
                XposedCompat.hookAllMethods(mgrCls, "initPlugin", new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        if (param.thisObject != null) {
                            sCustomRowManager = param.thisObject;
                        }
                        if (param.args == null || param.args.length < 1 || param.args[0] == null) {
                            return;
                        }
                        if (sSeedlingPlugin == null) {
                            sSeedlingPlugin = param.args[0];
                        }
                        ConfigStore.HookConfig effectiveCfg = sConfig != null ? sConfig : cfg;
                        hookFluidCloudPluginClasses(
                                param.args[0].getClass().getClassLoader(),
                                effectiveCfg,
                                "OplusCustomRowControllerManager.initPlugin");
                    }
                });
                XposedCompat.log("ColorOsSystemUiHook: Fluid Cloud OplusCustomRowControllerManager.initPlugin hook installed");
            }
        } catch (Throwable t) {
            XposedCompat.log("ColorOsSystemUiHook: OplusCustomRowControllerManager.initPlugin hook skipped: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static void hookFluidCloudPluginClasses(
            ClassLoader pluginCl, ConfigStore.HookConfig cfg, String source) {
        if (pluginCl == null) return;
        try {
            synchronized (HOOKED_FLUID_LOADERS) {
                if (Boolean.TRUE.equals(HOOKED_FLUID_LOADERS.get(pluginCl))) {
                    return;
                }
                Class<?> cardCls = XposedCompat.findClassIfExists(CLASS_FLUID_CARD_VIEW, pluginCl);
                Class<?> instantCls = XposedCompat.findClassIfExists(CLASS_FLUID_INSTANT_CONTAINER, pluginCl);
                if (cardCls == null && instantCls == null) {
                    return;
                }
                HOOKED_FLUID_LOADERS.put(pluginCl, Boolean.TRUE);
                if (cardCls != null) {
                    hookPluginCardView(cardCls, source);
                }
                if (instantCls != null) {
                    hookPluginInstantContainer(instantCls, source);
                }
            }
        } catch (Throwable t) {
            XposedCompat.log("ColorOsSystemUiHook: hookFluidCloudPluginClasses error (" + source + "): "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static void hookPluginCardView(Class<?> cardCls, String source) {
        Method bindMethod = resolveCardViewBindMethod(cardCls);
        String bindInfo = "none";
        if (bindMethod != null) {
            final Method bm = bindMethod;
            try {
                XposedCompat.deoptimizePluginMethod(bm);
                XposedCompat.hookMethod(bm, new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        if (!(param.thisObject instanceof View)
                                || param.args == null || param.args.length < 1 || param.args[0] == null) {
                            return;
                        }
                        View cardView = (View) param.thisObject;
                        String sid = extractViewItemServiceId(param.args[0]);
                        if (isEarphoneFluidServiceId(sid)) {
                            trackFluidCardView(cardView, true);
                            attachFluidClickListenerIfSafe(cardView);
                            XposedCompat.log("Fluid Cloud CardView bound earphone card: method="
                                    + bm.getName() + " param=" + param.args[0].getClass().getSimpleName()
                                    + " serviceId=" + sid + " bg=" + describeCardBackground(cardView));
                        } else if (!sid.isEmpty()) {
                            trackFluidCardView(cardView, false);
                            detachOwnedFluidClickListener(cardView);
                        }
                    }
                });
                bindInfo = formatMethodSig(bm);
            } catch (Throwable t) {
                XposedCompat.log("ColorOsSystemUiHook: CardView bind hook failed (" + formatMethodSig(bm) + "): "
                        + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
        String touchInfo = hookPluginClassTouchOnly(cardCls, "CardView", false);
        XposedCompat.log("ColorOsSystemUiHook: Fluid Cloud CardView hook installed (src=" + source
                + ", bind=" + bindInfo + ", touch=" + touchInfo + ")");
        XposedCompat.log("ColorOsSystemUiHook: CardView methods=[" + collectCompactMethodSigs(cardCls, 500) + "]");
    }

    private static void hookPluginInstantContainer(Class<?> instantCls, String source) {
        XposedCompat.log("ColorOsSystemUiHook: InstantContainer methods=[" + collectCompactMethodSigs(instantCls, 500) + "]");
        String touchInfo = hookPluginClassTouchOnly(instantCls, "InstantContainer", true);
        Set<Method> candidates = new LinkedHashSet<>();
        try {
            for (Method m : instantCls.getDeclaredMethods()) {
                int mods = m.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isAbstract(mods) || Modifier.isNative(mods)
                        || m.isBridge() || m.isSynthetic()) {
                    continue;
                }
                String mName = m.getName();
                if (mName.startsWith("set") || mName.startsWith("get") || mName.startsWith("on")) {
                    continue;
                }
                Class<?> ret = m.getReturnType();
                if (ret != void.class && ret.isPrimitive()) {
                    continue;
                }
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length < 1 || pt.length > 2) continue;
                for (Class<?> p : pt) {
                    String pn = p.getName();
                    if (pn.startsWith("com.oplus.systemui.plugins.")
                            && !View.class.isAssignableFrom(p)
                            && !Context.class.isAssignableFrom(p)
                            && !MotionEvent.class.isAssignableFrom(p)
                            && !p.isEnum()) {
                        candidates.add(m);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        StringBuilder bindNames = new StringBuilder();
        for (Method m : candidates) {
            final Method bm = m;
            try {
                XposedCompat.deoptimizePluginMethod(bm);
                XposedCompat.hookMethod(bm, new XposedCompat.XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                        if (!(param.thisObject instanceof View) || param.args == null) {
                            return;
                        }
                        View container = (View) param.thisObject;
                        String matched = "";
                        String otherSid = "";
                        for (Object arg : param.args) {
                            if (arg == null) continue;
                            String sid = extractViewItemServiceId(arg);
                            if (isEarphoneFluidServiceId(sid)) {
                                matched = "serviceId:" + sid;
                                break;
                            }
                            if (!sid.isEmpty() && otherSid.isEmpty()) {
                                otherSid = sid;
                            }
                        }
                        if (matched.isEmpty()) {
                            Context ctx = container.getContext();
                            ConfigStore.HeadsetState hs = ctx != null ? ConfigStore.readGlobalState(ctx) : null;
                            if (hs != null && hs.connected) {
                                matched = matchEarphoneFluidText(container, hs);
                            }
                        }
                        if (!matched.isEmpty()) {
                            trackFluidCardView(container, true);
                            XposedCompat.log("Fluid Cloud InstantContainer bound earphone card: method="
                                    + bm.getName() + " match=" + matched + " bg=" + describeCardBackground(container));
                        } else if (!otherSid.isEmpty()) {
                            trackFluidCardView(container, false);
                        }
                    }
                });
                if (bindNames.length() > 0) bindNames.append(';');
                bindNames.append(formatMethodSig(bm));
            } catch (Throwable t) {
                XposedCompat.log("ColorOsSystemUiHook: skip InstantContainer bind " + formatMethodSig(bm) + ": "
                        + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
        XposedCompat.log("ColorOsSystemUiHook: Fluid Cloud InstantContainer hook installed (src=" + source
                + ", binds=" + (bindNames.length() > 0 ? bindNames.toString() : "none")
                + ", touch=" + touchInfo + ")");
    }

    private static Method resolveCardViewBindMethod(Class<?> cardCls) {
        Method firstMatch = null;
        Method[] methods;
        try {
            methods = cardCls.getDeclaredMethods();
        } catch (Throwable ignored) {
            return null;
        }
        for (Method m : methods) {
            int mods = m.getModifiers();
            if (Modifier.isStatic(mods) || Modifier.isAbstract(mods) || Modifier.isNative(mods)
                    || m.isBridge() || m.isSynthetic()) {
                continue;
            }
            if (m.getReturnType() != void.class) continue;
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length != 1) continue;
            Class<?> p = pt[0];
            if (!isColorOs17CardViewItemClass(p)) continue;
            if (classHasNonStaticFieldOfType(cardCls, p)) {
                return m;
            }
            if (firstMatch == null) {
                firstMatch = m;
            }
        }
        return firstMatch;
    }

    private static boolean isColorOs17CardViewItemClass(Class<?> cls) {
        if (cls == null || cls.isPrimitive() || cls.isArray()) {
            return false;
        }
        if (!cls.getName().startsWith("com.oplus.systemui.plugins.")) {
            return false;
        }
        if (!Modifier.isFinal(cls.getModifiers()) || cls.getSuperclass() != Object.class) {
            return false;
        }
        try {
            Field fa = cls.getDeclaredField("a");
            Field fb = cls.getDeclaredField("b");
            Field fc = cls.getDeclaredField("c");
            return !Modifier.isStatic(fa.getModifiers())
                    && !Modifier.isStatic(fb.getModifiers())
                    && !Modifier.isStatic(fc.getModifiers())
                    && fb.getType() == String.class;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean classHasNonStaticFieldOfType(Class<?> owner, Class<?> fieldType) {
        try {
            for (Field f : owner.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && f.getType() == fieldType) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String hookPluginClassTouchOnly(Class<?> viewCls, String label, boolean allowTextMatch) {
        for (Class<?> c = viewCls;
             c != null && c.getName().startsWith("com.oplus.systemui.plugins.");
             c = c.getSuperclass()) {
            for (String mName : new String[]{"dispatchTouchEvent", "onInterceptTouchEvent"}) {
                try {
                    Method m = c.getDeclaredMethod(mName, MotionEvent.class);
                    int mods = m.getModifiers();
                    if (Modifier.isStatic(mods) || Modifier.isAbstract(mods) || Modifier.isNative(mods)) {
                        continue;
                    }
                    synchronized (HOOKED_PLUGIN_TOUCH_METHODS) {
                        if (HOOKED_PLUGIN_TOUCH_METHODS.add(m)) {
                            final boolean isDispatch = "dispatchTouchEvent".equals(mName);
                            XposedCompat.hookMethod(m, new XposedCompat.XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                                    handlePluginTouchBefore(param, label, allowTextMatch);
                                }

                                @Override
                                protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                                    if (isDispatch) {
                                        handlePluginDispatchTouchAfter(param, allowTextMatch);
                                    }
                                }
                            });
                        }
                    }
                    return c.getSimpleName() + "." + mName;
                } catch (NoSuchMethodException ignored) {
                } catch (Throwable t) {
                    XposedCompat.log("ColorOsSystemUiHook: " + label + " touch hook skipped (" + mName + "): "
                            + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
            }
        }
        return "click-listener-only";
    }

    private static void handlePluginTouchBefore(
            XposedCompat.MethodHookParam param, String label, boolean allowTextMatch) {
        if (sDispatchingSyntheticTouch) {
            return;
        }
        if (!(param.thisObject instanceof View)
                || param.args == null || param.args.length < 1
                || !(param.args[0] instanceof MotionEvent)) {
            return;
        }
        View v = (View) param.thisObject;
        MotionEvent ev = (MotionEvent) param.args[0];
        int action = ev.getActionMasked();
        final boolean isInstant = isInstantContainerView(v);
        FluidTouchState ts;
        synchronized (FLUID_TOUCH_STATES) {
            ts = FLUID_TOUCH_STATES.get(v);
            if (action == MotionEvent.ACTION_DOWN) {
                if (isInstant) {
                    boolean expanded = isInstantContainerExpanded(v);
                    View contentView = expanded ? getInstantCardContentView(v) : null;
                    boolean inCard = expanded && (contentView == null || isTouchInsideView(contentView, ev.getRawX(), ev.getRawY()));
                    if (!inCard) {
                        FLUID_TOUCH_STATES.remove(v);
                        return;
                    }
                }
                if (ts == null) {
                    ts = new FluidTouchState();
                    FLUID_TOUCH_STATES.put(v, ts);
                }
                ts.downX = ev.getRawX();
                ts.downY = ev.getRawY();
                ts.downMs = SystemClock.elapsedRealtime();
                ts.moved = false;
                ts.downOnExpandedInstant = isInstant;
                return;
            }
            if (ts == null) return;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL) {
            ts.moved = true;
            return;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (!ts.moved) {
                Context ctx = v.getContext();
                int slop = ctx != null ? ViewConfiguration.get(ctx).getScaledTouchSlop() : 24;
                if (Math.hypot(ev.getRawX() - ts.downX, ev.getRawY() - ts.downY) > slop) {
                    ts.moved = true;
                }
            }
            return;
        }
        if (action == MotionEvent.ACTION_UP) {
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - ts.downMs;
            Context ctx = v.getContext();
            if (!canHandleFluidTap(ctx)) return;
            ConfigStore.HeadsetState hs = ConfigStore.readGlobalState(ctx);
            if (hs == null || !hs.connected || hs.mac == null || hs.mac.trim().isEmpty()) {
                return;
            }
            if (isInstant) {
                if (!ts.downOnExpandedInstant) {
                    return;
                }
                boolean expandedNow = isInstantContainerExpanded(v);
                View contentView = expandedNow ? getInstantCardContentView(v) : null;
                boolean inCard = expandedNow && (contentView == null || isTouchInsideView(contentView, ev.getRawX(), ev.getRawY()));
                View hitRoot = contentView != null ? contentView : v;
                boolean matched = isTrackedFluidCard(v)
                        || (allowTextMatch && !matchEarphoneFluidText(hitRoot, hs).isEmpty());
                boolean hitBtn = matched && isTouchOnActionButton(hitRoot, ev.getRawX(), ev.getRawY());
                if ((now - sLastFluidTouchDiagMs) >= 1000L) {
                    sLastFluidTouchDiagMs = now;
                    XposedCompat.log("Fluid Cloud UP on " + label + ": expanded=" + expandedNow
                            + " inCard=" + inCard + " matched=" + matched
                            + " hitBtn=" + hitBtn + " moved=" + ts.moved + " dt=" + elapsed + "ms"
                            + " bg=" + describeCardBackground(v));
                }
                if (!expandedNow || !inCard || !matched || hitBtn || ts.moved || elapsed > 450L) {
                    return;
                }
                tryTriggerFluidTapOpen(ctx, hs, false, v, label + ".touch");
                return;
            }
            boolean matched = isTrackedFluidCard(v)
                    || (allowTextMatch && !matchEarphoneFluidText(v, hs).isEmpty());
            boolean hitBtn = matched && isTouchOnActionButton(v, ev.getRawX(), ev.getRawY());
            if ((now - sLastFluidTouchDiagMs) >= 1000L) {
                sLastFluidTouchDiagMs = now;
                XposedCompat.log("Fluid Cloud UP on " + label + ": matched=" + matched
                        + " hitBtn=" + hitBtn + " moved=" + ts.moved + " dt=" + elapsed + "ms"
                        + " bg=" + describeCardBackground(v));
            }
            if (!matched || hitBtn || ts.moved || elapsed > 450L) {
                return;
            }
            tryTriggerFluidTapOpen(ctx, hs, false, v, label + ".touch");
        }
    }

    private static void handlePluginDispatchTouchAfter(
            XposedCompat.MethodHookParam param, boolean allowTextMatch) {
        if (sDispatchingSyntheticTouch) {
            return;
        }
        if (!(param.thisObject instanceof View)
                || param.args == null || param.args.length < 1
                || !(param.args[0] instanceof MotionEvent)) {
            return;
        }
        if (!Boolean.FALSE.equals(param.getResult())) {
            return;
        }
        MotionEvent ev = (MotionEvent) param.args[0];
        if (ev.getActionMasked() != MotionEvent.ACTION_DOWN) {
            return;
        }
        View v = (View) param.thisObject;
        View hitRoot = v;
        if (isInstantContainerView(v)) {
            if (!isInstantContainerExpanded(v)) {
                return;
            }
            View contentView = getInstantCardContentView(v);
            if (contentView != null && !isTouchInsideView(contentView, ev.getRawX(), ev.getRawY())) {
                return;
            }
            if (contentView != null) {
                hitRoot = contentView;
            }
        }
        Context ctx = v.getContext();
        if (!canHandleFluidTap(ctx)) return;
        ConfigStore.HeadsetState hs = ConfigStore.readGlobalState(ctx);
        if (hs == null || !hs.connected || hs.mac == null || hs.mac.trim().isEmpty()) {
            return;
        }
        boolean matched = isTrackedFluidCard(v)
                || (allowTextMatch && !matchEarphoneFluidText(hitRoot, hs).isEmpty());
        if (matched && !isTouchOnActionButton(hitRoot, ev.getRawX(), ev.getRawY())) {
            param.setResult(Boolean.TRUE);
        }
    }

    private static void attachFluidClickListenerIfSafe(View v) {
        if (v == null) return;
        Runnable task = () -> {
            try {
                if (!v.hasOnClickListeners()) {
                    v.setClickable(true);
                    v.setOnClickListener(FLUID_CARD_CLICK_LISTENER);
                    synchronized (OWNED_CLICK_VIEWS) {
                        OWNED_CLICK_VIEWS.put(v, Boolean.TRUE);
                    }
                }
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            v.post(task);
        }
    }

    private static void detachOwnedFluidClickListener(View v) {
        if (v == null) return;
        boolean owned;
        synchronized (OWNED_CLICK_VIEWS) {
            owned = Boolean.TRUE.equals(OWNED_CLICK_VIEWS.remove(v));
        }
        if (!owned) return;
        Runnable task = () -> {
            try {
                v.setOnClickListener(null);
                v.setClickable(false);
            } catch (Throwable ignored) {
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            v.post(task);
        }
    }

    private static boolean canHandleFluidTap(Context ctx) {
        if (ctx == null) return false;
        ConfigStore.HookConfig cfg = sConfig;
        if (cfg != null) {
            cfg.reload(false);
            return cfg.bridgeEnabled && cfg.fluidCloudCapsule;
        }
        return true;
    }

    private static boolean isEarphoneFluidServiceId(String sid) {
        return sid != null && (SERVICE_ID_EARPHONE_FLUID.equals(sid)
                || sid.contains(SERVICE_ID_EARPHONE_FLUID)
                || sid.contains("HEADSET_CONNECTION"));
    }

    private static void trackFluidCardView(View v, boolean isEarphone) {
        if (v == null) return;
        synchronized (TRACKED_FLUID_CARDS) {
            if (isEarphone) {
                TRACKED_FLUID_CARDS.put(v, Boolean.TRUE);
            } else {
                TRACKED_FLUID_CARDS.remove(v);
            }
        }
    }

    private static boolean isTrackedFluidCard(View v) {
        if (v == null) return false;
        synchronized (TRACKED_FLUID_CARDS) {
            return Boolean.TRUE.equals(TRACKED_FLUID_CARDS.get(v));
        }
    }

    private static boolean isInstantContainerView(View v) {
        return v != null && CLASS_FLUID_INSTANT_CONTAINER.equals(v.getClass().getName());
    }

    private static View getInstantCardContentView(View container) {
        if (container == null) return null;
        Object iv = invokeNoArgIfExists(container, "getInstantView");
        return (iv instanceof View) ? (View) iv : null;
    }

    private static boolean isInstantContainerExpanded(View container) {
        if (!isInstantContainerView(container)) {
            return false;
        }
        Object uiState = invokeNoArgIfExists(container, "getUiState");
        if (uiState != null) {
            String s = uiState.toString();
            if (s != null) {
                if (s.contains("expanded=true")) return true;
                if (s.contains("expanded=false")) return false;
            }
        }
        View iv = getInstantCardContentView(container);
        if (iv == null || !iv.isShown() || iv.getBackground() == null) {
            return false;
        }
        float density = iv.getResources() != null ? iv.getResources().getDisplayMetrics().density : 3f;
        return iv.getHeight() > Math.round(64f * density);
    }

    private static boolean isTouchInsideView(View target, float rawX, float rawY) {
        if (target == null || !target.isShown()) {
            return false;
        }
        int w = target.getWidth();
        int h = target.getHeight();
        if (w <= 0 || h <= 0) {
            return false;
        }
        int[] loc = new int[2];
        target.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + w
                && rawY >= loc[1] && rawY <= loc[1] + h;
    }

    private static Object invokeNoArgIfExists(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractCustomRowServiceId(Object entry) {
        if (entry == null) return "";
        Object v = invokeNoArgIfExists(entry, "getServiceId");
        if (v instanceof String) {
            return (String) v;
        }
        for (Class<?> c = entry.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField("serviceId");
                if (f.getType() == String.class && !Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    Object fv = f.get(entry);
                    if (fv instanceof String) return (String) fv;
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    private static String findCustomRowServiceIdByKey(Object mgr, String serviceKey) {
        if (mgr == null || serviceKey == null || serviceKey.isEmpty()) return "";
        Object listObj = null;
        try {
            Method getter = mgr.getClass().getDeclaredMethod("access$getCustomRowEntryList$p", mgr.getClass());
            getter.setAccessible(true);
            listObj = getter.invoke(null, mgr);
        } catch (Throwable ignored) {
        }
        if (!(listObj instanceof List)) {
            try {
                Field f = mgr.getClass().getDeclaredField("customRowEntryList");
                f.setAccessible(true);
                listObj = f.get(mgr);
            } catch (Throwable ignored) {
            }
        }
        if (!(listObj instanceof List)) return "";
        for (Object item : (List<?>) listObj) {
            if (item == null) continue;
            Object keyObj = invokeNoArgIfExists(item, "getKey");
            if (serviceKey.equals(keyObj)) {
                return extractCustomRowServiceId(item);
            }
        }
        return "";
    }

    private static String extractViewItemServiceId(Object item) {
        if (item == null) return "";
        String pkgCandidate = "";
        String candidate = "";
        try {
            Field f = item.getClass().getDeclaredField("b");
            if (f.getType() == String.class && !Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                Object v = f.get(item);
                if (v instanceof String && !((String) v).isEmpty()) {
                    String s = (String) v;
                    if (isEarphoneFluidServiceId(s)) return s;
                    if (s.contains("com.heytap.mydevices")) pkgCandidate = s;
                    else candidate = s;
                }
            }
        } catch (Throwable ignored) {
        }
        // SC17 2.2.6 OIOI.lO path: d -> a -> a
        try {
            Object dObj = readObjectField(item, "d");
            Object aObj = dObj != null ? readObjectField(dObj, "a") : null;
            Object leaf = aObj != null ? readObjectField(aObj, "a") : null;
            if (leaf != null) {
                Object sid = invokeNoArgIfExists(leaf, "getServiceId");
                if (sid instanceof String && isEarphoneFluidServiceId((String) sid)) {
                    return (String) sid;
                }
                String nested = extractStringFromObjectFields(leaf, true);
                if (isEarphoneFluidServiceId(nested)) return nested;
                if (pkgCandidate.isEmpty() && nested.contains("com.heytap.mydevices")) pkgCandidate = nested;
            }
        } catch (Throwable ignored) {
        }
        String direct = extractStringFromObjectFields(item, true);
        if (isEarphoneFluidServiceId(direct)) return direct;
        if (pkgCandidate.isEmpty() && direct.contains("com.heytap.mydevices")) pkgCandidate = direct;
        else if (candidate.isEmpty()) candidate = direct;
        return !pkgCandidate.isEmpty() ? pkgCandidate : candidate;
    }

    private static Object readObjectField(Object obj, String fieldName) {
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                if (!Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    return f.get(obj);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String extractStringFromObjectFields(Object obj, boolean allowCandidate) {
        if (obj == null) return "";
        String pkgCandidate = "";
        String candidate = "";
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fields;
            try {
                fields = c.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : fields) {
                if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) continue;
                try {
                    f.setAccessible(true);
                    Object v = f.get(obj);
                    if (!(v instanceof String)) continue;
                    String s = (String) v;
                    if (s.isEmpty()) continue;
                    if (isEarphoneFluidServiceId(s)) return s;
                    if (pkgCandidate.isEmpty() && s.contains("com.heytap.mydevices")) pkgCandidate = s;
                    if (allowCandidate && candidate.isEmpty()) {
                        String fn = f.getName();
                        if ("serviceId".equals(fn) || "b".equals(fn) || s.matches("\\d{6,12}")) {
                            candidate = s;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            String ts = obj.toString();
            if (ts != null && (ts.contains(SERVICE_ID_EARPHONE_FLUID) || ts.contains("HEADSET_CONNECTION"))) {
                return SERVICE_ID_EARPHONE_FLUID;
            }
        } catch (Throwable ignored) {
        }
        return !pkgCandidate.isEmpty() ? pkgCandidate : candidate;
    }

    private static String matchEarphoneFluidText(View root, ConfigStore.HeadsetState hs) {
        if (root == null || hs == null || !hs.connected) return "";
        String rawName = hs.name != null ? hs.name.trim() : "";
        String rawModel = hs.effectiveModelName() != null ? hs.effectiveModelName().trim() : "";
        String nameLower = rawName.length() >= 3 ? rawName.toLowerCase(Locale.US) : "";
        String modelLower = rawModel.length() >= 3 ? rawModel.toLowerCase(Locale.US) : "";
        String modelCompact = rawModel.toLowerCase(Locale.US).replace(" ", "");
        if (modelCompact.length() < 4) modelCompact = "";
        try {
            Queue<View> q = new ArrayDeque<>();
            q.add(root);
            int visited = 0;
            while (!q.isEmpty() && visited < 120) {
                View cur = q.poll();
                visited++;
                if (cur.getVisibility() != View.VISIBLE) continue;
                CharSequence txt = cur instanceof TextView ? ((TextView) cur).getText() : null;
                if (textMatchesEdifierHeadset(txt, nameLower, modelLower, modelCompact)) {
                    return "text:" + txt;
                }
                CharSequence cd = cur.getContentDescription();
                if (textMatchesEdifierHeadset(cd, nameLower, modelLower, modelCompact)) {
                    return "desc:" + cd;
                }
                if (cur instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) cur;
                    for (int i = 0; i < vg.getChildCount(); i++) {
                        View ch = vg.getChildAt(i);
                        if (ch != null && ch.getVisibility() == View.VISIBLE) {
                            q.add(ch);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static boolean textMatchesEdifierHeadset(
            CharSequence cs, String nameLower, String modelLower, String modelCompact) {
        if (cs == null || cs.length() == 0) return false;
        String lower = cs.toString().toLowerCase(Locale.US);
        if (lower.contains("edifier")) return true;
        if (!nameLower.isEmpty() && lower.contains(nameLower)) return true;
        if (!modelLower.isEmpty() && lower.contains(modelLower)) return true;
        if (!modelCompact.isEmpty() && lower.replace(" ", "").contains(modelCompact)) return true;
        return false;
    }

    private static boolean isActionButtonLabel(CharSequence cs) {
        if (cs == null) return false;
        String s = cs.toString().trim();
        return "连接".equals(s) || "切换".equals(s) || "配对".equals(s)
                || "取消".equals(s) || "关闭".equals(s);
    }

    private static boolean isTouchOnActionButton(View root, float rawX, float rawY) {
        try {
            int[] loc = new int[2];
            Queue<View> q = new ArrayDeque<>();
            q.add(root);
            int visited = 0;
            while (!q.isEmpty() && visited < 120) {
                View cur = q.poll();
                visited++;
                if (cur.getVisibility() != View.VISIBLE) continue;
                if (cur instanceof Button
                        || (cur instanceof TextView && cur.isClickable()
                        && isActionButtonLabel(((TextView) cur).getText()))) {
                    int w = cur.getWidth();
                    int h = cur.getHeight();
                    if (w > 0 && h > 0) {
                        cur.getLocationOnScreen(loc);
                        if (rawX >= loc[0] && rawX <= loc[0] + w
                                && rawY >= loc[1] && rawY <= loc[1] + h) {
                            return true;
                        }
                    }
                }
                if (cur instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) cur;
                    for (int i = 0; i < vg.getChildCount(); i++) {
                        View ch = vg.getChildAt(i);
                        if (ch != null && ch.getVisibility() == View.VISIBLE) {
                            q.add(ch);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String describeCardBackground(View root) {
        if (root == null) return "null";
        try {
            Queue<View> q = new ArrayDeque<>();
            q.add(root);
            int visited = 0;
            while (!q.isEmpty() && visited < 80) {
                View cur = q.poll();
                visited++;
                if ("CardBackgroundView".equals(cur.getClass().getSimpleName())) {
                    Drawable bg = cur.getBackground();
                    return "CardBackgroundView(vis=" + cur.getVisibility()
                            + ",a=" + cur.getAlpha() + ",bg="
                            + (bg == null ? "null" : bg.getClass().getSimpleName()) + ")";
                }
                if (cur instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) cur;
                    for (int i = 0; i < vg.getChildCount(); i++) {
                        View ch = vg.getChildAt(i);
                        if (ch != null) q.add(ch);
                    }
                }
            }
            Drawable rbg = root.getBackground();
            StringBuilder sb = new StringBuilder();
            sb.append("noCardBg(rootBg=").append(rbg == null ? "null" : rbg.getClass().getSimpleName());
            if (root instanceof ViewGroup) {
                sb.append(",ch=[");
                ViewGroup vg = (ViewGroup) root;
                int count = Math.min(vg.getChildCount(), 6);
                for (int i = 0; i < count; i++) {
                    View ch = vg.getChildAt(i);
                    if (ch == null || ch.getVisibility() != View.VISIBLE) continue;
                    if (sb.charAt(sb.length() - 1) != '[') sb.append(',');
                    Drawable cbg = ch.getBackground();
                    sb.append(ch.getClass().getSimpleName()).append(':')
                            .append(cbg == null ? "null" : cbg.getClass().getSimpleName());
                    if (ch instanceof ViewGroup && sb.length() < 120) {
                        ViewGroup cg = (ViewGroup) ch;
                        int scount = Math.min(cg.getChildCount(), 3);
                        for (int j = 0; j < scount; j++) {
                            View gch = cg.getChildAt(j);
                            if (gch == null || gch.getVisibility() != View.VISIBLE) continue;
                            Drawable gbg = gch.getBackground();
                            if (gbg != null) {
                                sb.append('(').append(gch.getClass().getSimpleName()).append(':')
                                        .append(gbg.getClass().getSimpleName()).append(')');
                            }
                            if (sb.length() >= 150) break;
                        }
                    }
                    if (sb.length() >= 150) break;
                }
                sb.append(']');
            }
            sb.append(')');
            return sb.length() > 160 ? sb.substring(0, 160) : sb.toString();
        } catch (Throwable t) {
            return "err:" + t.getClass().getSimpleName();
        }
    }

    private static String formatMethodSig(Method m) {
        StringBuilder sb = new StringBuilder();
        sb.append(m.getName()).append('(');
        Class<?>[] pt = m.getParameterTypes();
        for (int i = 0; i < pt.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(pt[i].getSimpleName());
        }
        sb.append(')');
        return sb.toString();
    }

    private static String collectCompactMethodSigs(Class<?> cls, int maxLen) {
        StringBuilder sb = new StringBuilder();
        try {
            for (Method m : cls.getDeclaredMethods()) {
                int mods = m.getModifiers();
                if (Modifier.isStatic(mods) || Modifier.isAbstract(mods) || m.isBridge() || m.isSynthetic()) {
                    continue;
                }
                if (sb.length() > 0) sb.append(';');
                sb.append(formatMethodSig(m));
                if (sb.length() >= maxLen) {
                    return sb.substring(0, maxLen) + "...";
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static boolean tryTriggerFluidTapOpen(
            Context ctx, ConfigStore.HeadsetState hs, boolean collapseShade, View sourceView, String source) {
        long now = SystemClock.elapsedRealtime();
        if ((now - sLastFluidTapOpenMs) < 800L) {
            return false;
        }
        sLastFluidTapOpenMs = now;
        final Context launchCtx = resolveSystemUiHostContext(ctx);
        final WeakReference<View> viewRef = sourceView != null ? new WeakReference<>(sourceView) : null;
        MAIN_HANDLER.post(() -> openEdifierLevel1PanelFromSystemUi(
                launchCtx, hs, collapseShade, viewRef != null ? viewRef.get() : null, source));
        return true;
    }

    private static Context resolveSystemUiHostContext(Context fallback) {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Method currentApp = atCls.getDeclaredMethod("currentApplication");
            Object app = currentApp.invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        if (fallback != null && fallback.getApplicationContext() != null) {
            return fallback.getApplicationContext();
        }
        return fallback;
    }

    private static void shrinkFloatingFluidCloudToCapsule(View sourceView, String source) {
        Object plugin = sSeedlingPlugin;
        if (plugin != null) {
            try {
                Bundle state = new Bundle();
                state.putString("state", "onFrontAppSwitched");
                state.putString("app_switch_exit_pkg", "com.android.launcher");
                state.putString("app_switch_resume_pkg", PKG_MYDEVICES);
                state.putInt("app_switch_resume_pkg_user_id", 0);
                state.putString("app_switch_resume_activity", "com.oplus.mydevices.bluetooth.PluginPanelHostActivity");
                state.putBoolean("isTransientHide", false);
                Method onStateChange = plugin.getClass().getMethod("onStateChange", Bundle.class);
                onStateChange.invoke(plugin, state);
                XposedCompat.log("Fluid Cloud onFrontAppSwitched sent to SeedlingPlugin (" + source + ")");
            } catch (Throwable t) {
                XposedCompat.log("Fluid Cloud onFrontAppSwitched failed: "
                        + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            if (source != null && source.startsWith("CardView")) {
                try {
                    Bundle call = new Bundle();
                    call.putString("method", "resetMiniCard");
                    Method callMethod = plugin.getClass().getMethod("call", Bundle.class);
                    callMethod.invoke(plugin, call);
                    XposedCompat.log("Fluid Cloud resetMiniCard sent to SeedlingPlugin (" + source + ")");
                } catch (Throwable t) {
                    XposedCompat.log("Fluid Cloud resetMiniCard failed: "
                            + t.getClass().getSimpleName() + ": " + t.getMessage());
                }
            }
        }
        if (sourceView == null) {
            return;
        }
        final WeakReference<View> ref = new WeakReference<>(sourceView);
        final boolean[] outsideHandled = new boolean[1];
        MAIN_HANDLER.postDelayed(() -> {
            View v = ref.get();
            if (v == null || !v.isAttachedToWindow() || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
                return;
            }
            if (isInstantContainerView(v) && !isInstantContainerExpanded(v)) {
                return;
            }
            View root = v.getRootView();
            if (root == null) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            MotionEvent ev = MotionEvent.obtain(now, now, MotionEvent.ACTION_OUTSIDE, -10f, -10f, 0);
            boolean handled = false;
            sDispatchingSyntheticTouch = true;
            try {
                handled = root.dispatchTouchEvent(ev);
            } catch (Throwable t) {
                XposedCompat.log("Fluid Cloud shrink ACTION_OUTSIDE error: "
                        + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                sDispatchingSyntheticTouch = false;
                ev.recycle();
            }
            outsideHandled[0] = handled;
            XposedCompat.log("Fluid Cloud shrink ACTION_OUTSIDE handled=" + handled + " (" + source + ")");
        }, 60L);
        MAIN_HANDLER.postDelayed(() -> {
            View v = ref.get();
            if (v == null || !v.isAttachedToWindow() || !v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) {
                return;
            }
            if (isInstantContainerView(v) && !isInstantContainerExpanded(v)) {
                return;
            }
            boolean stillVisible = v.getVisibility() == View.VISIBLE && v.getAlpha() > 0.2f;
            if (outsideHandled[0] && !stillVisible) {
                return;
            }
            View root = v.getRootView();
            if (root == null) {
                return;
            }
            View target = isInstantContainerView(v) ? getInstantCardContentView(v) : v;
            if (target == null || !target.isShown() || target.getWidth() <= 0 || target.getHeight() <= 0) {
                target = v;
            }
            int[] loc = new int[2];
            target.getLocationInWindow(loc);
            int tw = target.getWidth();
            int th = target.getHeight();
            float density = target.getResources() != null ? target.getResources().getDisplayMetrics().density : 3f;
            final float startX = loc[0] + tw * 0.5f;
            final float startY = loc[1] + Math.min(Math.max(th * 0.65f, 32f), Math.max(th - 8f, 32f));
            final float dyPerStep = Math.max(36f * density, th * 0.28f);
            final long downTime = SystemClock.uptimeMillis();
            final int[] actions = {
                    MotionEvent.ACTION_DOWN,
                    MotionEvent.ACTION_MOVE,
                    MotionEvent.ACTION_MOVE,
                    MotionEvent.ACTION_MOVE,
                    MotionEvent.ACTION_MOVE,
                    MotionEvent.ACTION_UP
            };
            final long[] delays = {0L, 16L, 32L, 48L, 64L, 80L};
            final float[] yOffsets = {0f, -dyPerStep, -dyPerStep * 2f, -dyPerStep * 3f, -dyPerStep * 4f, -dyPerStep * 4f};
            for (int i = 0; i < actions.length; i++) {
                final int action = actions[i];
                final float y = startY + yOffsets[i];
                final long delay = delays[i];
                MAIN_HANDLER.postDelayed(() -> {
                    View cur = ref.get();
                    if (cur == null || !cur.isAttachedToWindow() || !cur.isShown()) {
                        return;
                    }
                    if (isInstantContainerView(cur) && !isInstantContainerExpanded(cur)) {
                        return;
                    }
                    View curRoot = cur.getRootView();
                    if (curRoot == null) {
                        return;
                    }
                    long evTime = Math.max(downTime + delay, SystemClock.uptimeMillis());
                    MotionEvent ev = MotionEvent.obtain(downTime, evTime, action, startX, y, 0);
                    sDispatchingSyntheticTouch = true;
                    try {
                        curRoot.dispatchTouchEvent(ev);
                    } catch (Throwable ignored) {
                    } finally {
                        sDispatchingSyntheticTouch = false;
                        ev.recycle();
                    }
                }, delay);
            }
            XposedCompat.log("Fluid Cloud shrink upward-swipe dispatched (" + source + ", startY=" + Math.round(startY) + ")");
        }, 200L);
    }

    private static boolean collapseNotificationShadeNatively(Context launchCtx) {
        boolean collapsed = false;
        Object mgr = sCustomRowManager;
        if (mgr != null) {
            try {
                Object lazyObj = readObjectField(mgr, "shadeController");
                Object shadeCtrl = lazyObj != null ? invokeNoArgIfExists(lazyObj, "get") : null;
                if (shadeCtrl != null) {
                    try {
                        Method anim = shadeCtrl.getClass().getMethod("animateCollapseShade");
                        anim.invoke(shadeCtrl);
                        collapsed = true;
                    } catch (NoSuchMethodException ignored) {
                        Method instant = shadeCtrl.getClass().getMethod("instantCollapseShade");
                        instant.invoke(shadeCtrl);
                        collapsed = true;
                    }
                    if (collapsed) {
                        XposedCompat.log("Fluid Cloud collapsed shade via ShadeController");
                    }
                }
            } catch (Throwable t) {
                XposedCompat.log("ShadeController collapse failed: "
                        + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
        if (!collapsed && launchCtx != null) {
            try {
                Object sbm = launchCtx.getSystemService("statusbar");
                if (sbm != null) {
                    Method collapse = sbm.getClass().getMethod("collapsePanels");
                    collapse.invoke(sbm);
                    collapsed = true;
                }
            } catch (Throwable ignored) {
            }
        }
        return collapsed;
    }

    private static boolean tryStartActivityViaActivityStarter(Intent intent) {
        Object mgr = sSeedlingPluginManager;
        if (mgr == null || intent == null) return false;
        try {
            Object starter = readObjectField(mgr, "activityStarter");
            if (starter == null) return false;
            try {
                Method post = starter.getClass().getMethod("postStartActivityDismissingKeyguard", Intent.class, int.class);
                post.invoke(starter, intent, 0);
                XposedCompat.log("Fluid Cloud started Level-1 panel via ActivityStarter.postStartActivityDismissingKeyguard");
                return true;
            } catch (NoSuchMethodException ignored) {
            }
            try {
                Method start = starter.getClass().getMethod("startActivity", Intent.class, boolean.class);
                start.invoke(starter, intent, Boolean.TRUE);
                XposedCompat.log("Fluid Cloud started Level-1 panel via ActivityStarter.startActivity(dismissShade=true)");
                return true;
            } catch (NoSuchMethodException ignored) {
            }
        } catch (Throwable t) {
            XposedCompat.log("ActivityStarter launch failed: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return false;
    }

    private static void openEdifierLevel1PanelFromSystemUi(
            Context ctx, ConfigStore.HeadsetState st, boolean collapseShade, View sourceView, String source) {
        if (ctx == null || st == null || st.mac == null || st.mac.trim().isEmpty()) return;
        Context launchCtx = resolveSystemUiHostContext(ctx);
        String mac = st.mac.trim().toUpperCase(Locale.US);
        String name = st.effectiveModelName();
        BluetoothDevice btDev = null;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null && BluetoothAdapter.checkBluetoothAddress(mac)) {
                btDev = adapter.getRemoteDevice(mac);
            }
        } catch (Throwable ignored) {
        }
        if (collapseShade) {
            collapseNotificationShadeNatively(launchCtx);
        } else {
            shrinkFloatingFluidCloudToCapsule(sourceView, source);
        }
        try {
            Intent intent = new Intent(ACTION_COLOROS_DETAIL_PANEL);
            intent.setPackage(PKG_MYDEVICES);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            intent.putExtra("device_mac_info", mac);
            intent.putExtra("device_id", mac);
            intent.putExtra("device_address", mac);
            intent.putExtra("device_name", name);
            intent.putExtra("device_connect_state", 2);
            if (btDev != null) {
                intent.putExtra(BluetoothDevice.EXTRA_DEVICE, btDev);
            }
            boolean launched = collapseShade && tryStartActivityViaActivityStarter(intent);
            if (!launched) {
                launchCtx.startActivity(intent);
            }
            String logMsg = "Fluid Cloud tapped [" + source + "] -> opened Level-1 panel for " + name + " (" + mac + ")";
            XposedCompat.log(logMsg);
            XposedCompat.forwardLogToBt(launchCtx, "SYSUI", logMsg);
        } catch (Throwable t) {
            XposedCompat.log("openEdifierLevel1PanelFromSystemUi failed [" + source + "]: "
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
            try {
                Intent fallback = new Intent("com.oplus.mydevices.AIRPODS_SETTING");
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (btDev != null) {
                    fallback.putExtra("device", btDev);
                }
                boolean launchedFb = collapseShade && tryStartActivityViaActivityStarter(fallback);
                if (!launchedFb) {
                    launchCtx.startActivity(fallback);
                }
                String fbMsg = "Fluid Cloud tapped [" + source + "] -> opened fallback AIRPODS_SETTING for " + name + " (" + mac + ")";
                XposedCompat.log(fbMsg);
                XposedCompat.forwardLogToBt(launchCtx, "SYSUI", fbMsg);
            } catch (Throwable t2) {
                XposedCompat.log("openEdifierLevel1PanelFromSystemUi fallback failed [" + source + "]: "
                        + t2.getClass().getSimpleName() + ": " + t2.getMessage());
            }
        }
    }

    private static void hookBluetoothTile(ClassLoader cl, ConfigStore.HookConfig cfg) {
        Class<?> tileCls = XposedCompat.findClassIfExists("com.oplus.systemui.qs.tiles.OplusBluetoothTile", cl);
        if (tileCls == null) {
            XposedCompat.log("ColorOsSystemUiHook: OplusBluetoothTile not found");
            return;
        }

        XposedCompat.hookAllMethods(tileCls, "handleUpdateState", new XposedCompat.XC_MethodHook() {
            @Override
            protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                cfg.reload(false);
                if (!cfg.qsTile || param.args == null || param.args.length == 0 || param.args[0] == null) {
                    return;
                }
                sBluetoothTile = param.thisObject;
                Context ctx = resolveTileContext(param.thisObject);
                if (ctx == null) {
                    return;
                }
                ensureReceiver(ctx);

                Object stateObj = param.args[0];
                try {
                    Field valF = stateObj.getClass().getField("value");
                    boolean enabled = valF.getBoolean(stateObj);
                    if (!enabled) {
                        return;
                    }
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (!st.connected) {
                        return;
                    }
                    Field secField = stateObj.getClass().getField("secondaryLabel");
                    Object curSec = secField.get(stateObj);
                    String curStr = curSec != null ? curSec.toString() : "";

                    // Only rewrite when tile is showing connected headset (or matching Sony name)
                    if (!curStr.isEmpty() && (EdifierDeviceDetector.isEdifierName(curStr) || curStr.contains(st.name) || st.name.contains(curStr))) {
                        String summary = formatCompactTileText(ctx, st);
                        if (!summary.isEmpty()) {
                            secField.set(stateObj, summary);
                            try {
                                Field descField = stateObj.getClass().getField("contentDescription");
                                descField.set(stateObj, st.name + " " + summary);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void hookEarphoneController(ClassLoader cl, ConfigStore.HookConfig cfg) {
        Class<?> ctrlCls = XposedCompat.findClassIfExists(
                "com.oplus.systemui.qs.slider.detail.data.EarphoneController", cl);
        if (ctrlCls == null) {
            XposedCompat.log("ColorOsSystemUiHook: EarphoneController not found");
            return;
        }

        XposedCompat.hookAllConstructors(ctrlCls, new XposedCompat.XC_MethodHook() {
            @Override
            protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                sEarphoneController = param.thisObject;
                Context ctx = resolveFieldContext(param.thisObject, "context");
                if (ctx != null) {
                    ensureReceiver(ctx);
                }
            }
        });

        XposedCompat.hookAllMethods(ctrlCls, "refreshActiveDevice", new XposedCompat.XC_MethodHook() {
            @Override
            protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                sEarphoneController = param.thisObject;
                Context ctx = resolveFieldContext(param.thisObject, "context");
                if (ctx != null) {
                    ensureReceiver(ctx);
                }
                cfg.reload(false);
                if (cfg.melodyChannel && ctx != null) {
                    syncEarphoneControllerForSony(param.thisObject, cl, ctx);
                }
            }
        });

        XposedCompat.hookAllMethods(ctrlCls, "refreshSupportType", new XposedCompat.XC_MethodHook() {
            @Override
            protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                sEarphoneController = param.thisObject;
                Context ctx = resolveFieldContext(param.thisObject, "context");
                cfg.reload(false);
                if (cfg.melodyChannel && ctx != null) {
                    syncEarphoneControllerForSony(param.thisObject, cl, ctx);
                }
            }
        });

        Class<?> noiseTileCls = XposedCompat.findClassIfExists(
                "com.oplus.systemui.qs.slider.detail.tile.volume.NoiseReductionDetailTile", cl);
        if (noiseTileCls != null) {
            XposedCompat.hookAllMethods(noiseTileCls, "isAvailable", new XposedCompat.XC_MethodHook() {
                @Override
                protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject != null) {
                        sNoiseReductionTile = param.thisObject;
                    }
                    if (Boolean.TRUE.equals(param.getResult())) {
                        return;
                    }
                    cfg.reload(false);
                    if (!cfg.melodyChannel || param.thisObject == null) {
                        return;
                    }
                    try {
                        Field ecF = param.thisObject.getClass().getDeclaredField("earphoneController");
                        ecF.setAccessible(true);
                        Object ctrl = ecF.get(param.thisObject);
                        if (ctrl != null) {
                            sEarphoneController = ctrl;
                        }
                        Context ctx = resolveFieldContext(param.thisObject, "mContext");
                        if (ctx == null && ctrl != null) {
                            ctx = resolveFieldContext(ctrl, "context");
                        }
                        if (ctx == null) {
                            return;
                        }
                        ensureReceiver(ctx);
                        ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                        if (st.connected && st.supportsNcAsm && st.mac != null && !st.mac.isEmpty()
                                && isActiveSonyDeviceForCtrl(ctrl, st)) {
                            if (ctrl != null) {
                                syncEarphoneControllerForSony(ctrl, cl, ctx);
                            }
                            param.setResult(Boolean.TRUE);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        XposedCompat.hookAllMethods(ctrlCls, "getNoiseReductionMode", new XposedCompat.XC_MethodHook() {
            @Override
            protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                sEarphoneController = param.thisObject;
                cfg.reload(false);
                if (!cfg.melodyChannel || param.args == null || param.args.length < 1
                        || !(param.args[0] instanceof String)) {
                    return;
                }
                Context ctx = resolveFieldContext(param.thisObject, "context");
                if (ctx == null) return;
                ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                String addr = (String) param.args[0];
                if (!st.connected || !st.supportsNcAsm || !addr.equalsIgnoreCase(st.mac)) {
                    return;
                }
                try {
                    Method getActive = param.thisObject.getClass().getMethod("getActiveDevice");
                    Object activeDev = getActive.invoke(param.thisObject);
                    if (activeDev != null) {
                        Method getSupport = activeDev.getClass().getMethod("getSupportType");
                        Object mapObj = getSupport.invoke(activeDev);
                        if (mapObj instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, List<Integer>> supportMap = (Map<String, List<Integer>>) mapObj;
                            List<Integer> noiseList = (cfg.cycleMode == ConfigStore.CYCLE_2WAY)
                                    ? Arrays.asList(5, 2)
                                    : Arrays.asList(5, 2, 1);
                            supportMap.put("noise", noiseList);
                        }
                    }
                } catch (Throwable ignored) {
                }
                int effectiveAnc = (sOptimisticAncMode >= 0
                        && SystemClock.elapsedRealtime() < sOptimisticAncUntilMs)
                        ? sOptimisticAncMode
                        : st.ancMode;
                param.setResult(ColorOsMelodyHook.ancToMelody(effectiveAnc));
            }
        });

        XposedCompat.hookAllMethods(ctrlCls, "setNoiseReductionMode", new XposedCompat.XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                sEarphoneController = param.thisObject;
                cfg.reload(false);
                if (!cfg.melodyChannel || param.args == null || param.args.length < 2
                        || param.args[0] == null || !(param.args[1] instanceof Integer)) {
                    return;
                }
                Context ctx = resolveFieldContext(param.thisObject, "context");
                if (ctx == null) return;
                try {
                    Method getAddr = param.args[0].getClass().getMethod("getAddress");
                    Object addrObj = getAddr.invoke(param.args[0]);
                    String addr = addrObj instanceof String ? (String) addrObj : "";
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (st.connected && !addr.isEmpty() && addr.equalsIgnoreCase(st.mac)) {
                        int melodyType = (Integer) param.args[1];
                        int targetAnc = ColorOsMelodyHook.melodyToAnc(melodyType);
                        sOptimisticAncMode = targetAnc;
                        sOptimisticAncUntilMs = SystemClock.elapsedRealtime() + 1200L;
                        ConfigStore.sendCommandBroadcast(
                                ctx,
                                ConfigStore.CMD_SET_ANC,
                                st.mac,
                                targetAnc,
                                st.asmLevel,
                                st.voiceFocus,
                                false);
                        notifyNoiseReductionChanged(param.thisObject);
                        param.setResult(null);
                    }
                } catch (Throwable t) {
                    XposedCompat.debug("EarphoneController.setNoiseReductionMode failed: " + t.getMessage());
                }
            }
        });

        XposedCompat.hookAllMethods(ctrlCls, "getSpatialAudioType", new XposedCompat.XC_MethodHook() {
            @Override
            protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                sEarphoneController = param.thisObject;
                cfg.reload(false);
                if (!cfg.melodyChannel || param.args == null || param.args.length < 1
                        || !(param.args[0] instanceof String)) {
                    return;
                }
                Context ctx = resolveFieldContext(param.thisObject, "context");
                if (ctx == null) return;
                ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                String addr = (String) param.args[0];
                if (!st.connected || !st.hasEffectiveSpatialAudio() || !addr.equalsIgnoreCase(st.mac)) {
                    return;
                }
                ensureSpatialSupportInActiveDevice(param.thisObject, true);
                param.setResult(effectiveSpeakOn(st) ? 1 : 0);
            }
        });

        Class<?> spatialTileCls = XposedCompat.findClassIfExists(
                "com.oplus.systemui.qs.slider.detail.tile.volume.SpatialAudioDetailTile", cl);
        if (spatialTileCls != null) {
            XposedCompat.hookAllMethods(spatialTileCls, "isAvailable", new XposedCompat.XC_MethodHook() {
                @Override
                protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject != null) {
                        sSpatialAudioTile = param.thisObject;
                    }
                    cfg.reload(false);
                    if (!cfg.melodyChannel || param.thisObject == null) {
                        return;
                    }
                    Object ctrl = resolveSpatialEarphoneController(param.thisObject);
                    Context ctx = resolveTileOrCtrlContext(param.thisObject, ctrl);
                    if (ctx == null) return;
                    ensureReceiver(ctx);
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (isActiveSonyDeviceForCtrl(ctrl, st)) {
                        if (st.hasEffectiveSpatialAudio()) {
                            if (ctrl != null) {
                                syncEarphoneControllerForSony(ctrl, cl, ctx);
                            }
                            param.setResult(Boolean.TRUE);
                        } else {
                            param.setResult(Boolean.FALSE);
                        }
                    }
                }
            });

            XposedCompat.hookAllMethods(spatialTileCls, "getTileLabel", new XposedCompat.XC_MethodHook() {
                @Override
                protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject == null) return;
                    cfg.reload(false);
                    if (!cfg.melodyChannel) return;
                    Object ctrl = resolveSpatialEarphoneController(param.thisObject);
                    Context ctx = resolveTileOrCtrlContext(param.thisObject, ctrl);
                    if (ctx == null) return;
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (isActiveSonySpeakDevice(ctrl, st)) {
                        param.setResult(locSys(ctx, "空間音效", "空间音效", "Spatial Audio"));
                    }
                }
            });

            XposedCompat.hookAllMethods(spatialTileCls, "getSecondaryLabel", new XposedCompat.XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject == null) return;
                    cfg.reload(false);
                    if (!cfg.melodyChannel) return;
                    Object ctrl = resolveSpatialEarphoneController(param.thisObject);
                    Context ctx = resolveTileOrCtrlContext(param.thisObject, ctrl);
                    if (ctx == null) return;
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (isActiveSonySpeakDevice(ctrl, st)) {
                        boolean on = effectiveSpeakOn(st);
                        param.setResult(on
                                ? locSys(ctx, "已開啟", "已开启", "On")
                                : locSys(ctx, "已關閉", "已关闭", "Off"));
                    }
                }
            });

            XposedCompat.hookAllMethods(spatialTileCls, "handleUpdateState", new XposedCompat.XC_MethodHook() {
                @Override
                protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject == null || param.args == null || param.args.length < 1
                            || param.args[0] == null) {
                        return;
                    }
                    if (param.method instanceof Method && ((Method) param.method).isSynthetic()) {
                        return;
                    }
                    sSpatialAudioTile = param.thisObject;
                    cfg.reload(false);
                    if (!cfg.melodyChannel) return;
                    Object ctrl = resolveSpatialEarphoneController(param.thisObject);
                    Context ctx = resolveTileOrCtrlContext(param.thisObject, ctrl);
                    if (ctx == null) return;
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (!isActiveSonySpeakDevice(ctrl, st)) {
                        return;
                    }
                    boolean speakOn = effectiveSpeakOn(st);
                    Object stateObj = param.args[0];
                    String label = locSys(ctx, "空間音效", "空间音效", "Spatial Audio");
                    String secLabel = speakOn
                            ? locSys(ctx, "已開啟", "已开启", "On")
                            : locSys(ctx, "已關閉", "已关闭", "Off");
                    try {
                        setStateField(stateObj, "label", label);
                        setStateField(stateObj, "secondaryLabel", secLabel);
                        setStateField(stateObj, "contentDescription", label + " " + secLabel);
                        setStateField(stateObj, "value", Boolean.valueOf(speakOn));
                        setStateField(stateObj, "state", Integer.valueOf(speakOn ? 2 : 1));
                        setStateField(stateObj, "threeStageMode", Integer.valueOf(speakOn ? 1 : 0));
                        Object icon = createSpeakToChatTileIcon(cl, ctx);
                        if (icon != null) {
                            setStateField(stateObj, "icon", icon);
                        }
                    } catch (Throwable t) {
                        XposedCompat.debug("SpatialAudioDetailTile.handleUpdateState override failed: " + t.getMessage());
                    }
                }
            });

            XposedCompat.hookAllMethods(spatialTileCls, "handleClick", new XposedCompat.XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject == null) return;
                    sSpatialAudioTile = param.thisObject;
                    cfg.reload(false);
                    if (!cfg.melodyChannel) return;
                    Object ctrl = resolveSpatialEarphoneController(param.thisObject);
                    Context ctx = resolveTileOrCtrlContext(param.thisObject, ctrl);
                    if (ctx == null) return;
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (!isActiveSonySpeakDevice(ctrl, st)) {
                        return;
                    }
                    boolean next = !effectiveSpeakOn(st);
                    sOptimisticSpeakVal = Boolean.valueOf(next);
                    sOptimisticSpeakUntilMs = SystemClock.elapsedRealtime() + 1500L;
                    ConfigStore.sendCommandBroadcast(
                            ctx,
                            ConfigStore.CMD_SET_SPEAK_TO_CHAT,
                            st.mac,
                            st.ancMode,
                            st.asmLevel,
                            st.voiceFocus,
                            next);
                    notifySpatialAudioChanged(ctrl);
                    param.setResult(null);
                }
            });

            XposedCompat.hookAllMethods(spatialTileCls, "getLongClickIntent", new XposedCompat.XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.thisObject == null) return;
                    cfg.reload(false);
                    if (!cfg.melodyChannel) return;
                    Object ctrl = resolveSpatialEarphoneController(param.thisObject);
                    Context ctx = resolveTileOrCtrlContext(param.thisObject, ctrl);
                    if (ctx == null) return;
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (isActiveSonySpeakDevice(ctrl, st)) {
                        param.setResult(null);
                    }
                }
            });
        }
    }

    private static void notifyEarphoneCallbacks(Object ctrl, String callbackMethod) {
        if (ctrl == null) return;
        try {
            Field cbField = ctrl.getClass().getDeclaredField("callbacks");
            cbField.setAccessible(true);
            Object cbObj = cbField.get(ctrl);
            if (cbObj instanceof Iterable) {
                List<Object> snapshot = new ArrayList<>();
                synchronized (cbObj) {
                    for (Object item : (Iterable<?>) cbObj) {
                        if (item != null) {
                            snapshot.add(item);
                        }
                    }
                }
                for (Object cb : snapshot) {
                    try {
                        cb.getClass().getMethod(callbackMethod).invoke(cb);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void notifyNoiseReductionChanged(Object ctrl) {
        MAIN_HANDLER.post(() -> {
            notifyEarphoneCallbacks(ctrl, "onNoiseReductionTypeChanged");
            Object noiseTile = sNoiseReductionTile;
            if (noiseTile != null) {
                try {
                    Method refreshM = noiseTile.getClass().getMethod("refreshState", Object.class);
                    refreshM.invoke(noiseTile, (Object) null);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static void notifySpatialAudioChanged(Object ctrl) {
        MAIN_HANDLER.post(() -> {
            notifyEarphoneCallbacks(ctrl, "onSpatialAudioTypeChanged");
            Object spatialTile = sSpatialAudioTile;
            if (spatialTile != null) {
                try {
                    Method refreshM = spatialTile.getClass().getMethod("refreshState", Object.class);
                    refreshM.invoke(spatialTile, (Object) null);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private static Object createActiveDevice(ClassLoader cl, ConfigStore.HeadsetState st) {
        try {
            Class<?> activeCls = XposedCompat.findClassIfExists(
                    "com.oplus.systemui.qs.slider.detail.data.EarphoneController$ActiveDevice", cl);
            if (activeCls == null) return null;
            Constructor<?> ctor = activeCls.getConstructor(String.class, String.class, Map.class);
            Map<String, List<Integer>> support = new LinkedHashMap<>();
            if (st.supportsNcAsm) {
                boolean twoWay = sConfig != null && sConfig.cycleMode == ConfigStore.CYCLE_2WAY;
                support.put("noise", twoWay ? Arrays.asList(5, 2) : Arrays.asList(5, 2, 1));
            }
            if (st.hasEffectiveSpatialAudio()) {
                support.put("spatial", Arrays.asList(1, 0));
            }
            // Exact constructor order: (name, address, supportType)
            return ctor.newInstance(st.name, st.mac, support);
        } catch (Throwable t) {
            XposedCompat.debug("createActiveDevice failed: " + t.getMessage());
            return null;
        }
    }

    private static void syncEarphoneControllerForSony(Object ctrl, ClassLoader cl, Context ctx) {
        if (ctrl == null || ctx == null) return;
        try {
            ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
            Method getActive = ctrl.getClass().getMethod("getActiveDevice");
            Object activeDev = getActive.invoke(ctrl);

            boolean hasSpatial = st.hasEffectiveSpatialAudio();
            if (st.connected && (st.supportsNcAsm || hasSpatial)
                    && st.mac != null && !st.mac.isEmpty()) {
                if (activeDev == null) {
                    activeDev = createActiveDevice(cl, st);
                    if (activeDev != null) {
                        Method setActive = ctrl.getClass().getDeclaredMethod("setActiveDevice", activeDev.getClass());
                        setActive.setAccessible(true);
                        setActive.invoke(ctrl, activeDev);
                    }
                }
                if (activeDev != null) {
                    String activeAddr = invokeStringGetter(activeDev, "getAddress");
                    if (activeAddr.isEmpty() || activeAddr.equalsIgnoreCase(st.mac)) {
                        sInjectedEarMac = st.mac;
                        Method getSupport = activeDev.getClass().getMethod("getSupportType");
                        Object mapObj = getSupport.invoke(activeDev);
                        if (mapObj instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<String, List<Integer>> supportMap = (Map<String, List<Integer>>) mapObj;
                            if (st.supportsNcAsm) {
                                boolean twoWay = sConfig != null && sConfig.cycleMode == ConfigStore.CYCLE_2WAY;
                                supportMap.put("noise", twoWay ? Arrays.asList(5, 2) : Arrays.asList(5, 2, 1));
                            } else {
                                supportMap.remove("noise");
                            }
                            if (hasSpatial) {
                                if (!supportMap.containsKey("spatial") || supportMap.get("spatial") == null
                                        || supportMap.get("spatial").size() <= 1) {
                                    supportMap.put("spatial", Arrays.asList(1, 0));
                                }
                            } else {
                                supportMap.remove("spatial");
                            }
                        }
                        setEarStateFlowValue(ctrl, 1);
                        if (sInjectedSpeakSupport != hasSpatial) {
                            sInjectedSpeakSupport = hasSpatial;
                            notifyEarphoneCallbacks(ctrl, "onActiveDeviceChanged");
                        }
                    }
                }
            } else if (!sInjectedEarMac.isEmpty()) {
                String activeAddr = activeDev != null ? invokeStringGetter(activeDev, "getAddress") : "";
                if (activeAddr.isEmpty() || activeAddr.equalsIgnoreCase(sInjectedEarMac)) {
                    setEarStateFlowValue(ctrl, 0);
                    sInjectedEarMac = "";
                    if (sInjectedSpeakSupport) {
                        sInjectedSpeakSupport = false;
                        notifyEarphoneCallbacks(ctrl, "onActiveDeviceChanged");
                    }
                }
            }
        } catch (Throwable t) {
            XposedCompat.debug("syncEarphoneControllerForSony failed: " + t.getMessage());
        }
    }

    private static void setEarStateFlowValue(Object ctrl, int value) {
        try {
            Field earStateField = ctrl.getClass().getDeclaredField("_earState");
            earStateField.setAccessible(true);
            Object flow = earStateField.get(ctrl);
            if (flow != null) {
                Method setVal = flow.getClass().getMethod("setValue", Object.class);
                setVal.invoke(flow, Integer.valueOf(value));
            }
        } catch (Throwable t) {
            XposedCompat.debug("setEarStateFlowValue failed: " + t.getMessage());
        }
    }

    private static void hookOutputDeviceIcons(ClassLoader cl, ConfigStore.HookConfig cfg) {
        XposedCompat.XC_MethodHook iconHook = new XposedCompat.XC_MethodHook() {
            @Override
            protected void afterHookedMethod(XposedCompat.MethodHookParam param) {
                cfg.reload(false);
                if (!cfg.nativeArtwork || param.getResult() != null
                        || param.args == null || param.args.length < 2
                        || !(param.args[0] instanceof Context) || param.args[1] == null) {
                    return;
                }
                Context ctx = (Context) param.args[0];
                try {
                    Method getDev = param.args[1].getClass().getMethod("getDevice");
                    Object devObj = getDev.invoke(param.args[1]);
                    if (!(devObj instanceof BluetoothDevice)) {
                        return;
                    }
                    BluetoothDevice dev = (BluetoothDevice) devObj;
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    boolean matchesState = st.connected && st.mac != null
                            && st.mac.equalsIgnoreCase(dev.getAddress());
                    if (!matchesState && !EdifierDeviceDetector.isEdifierMacOrBonded(dev)) {
                        return;
                    }
                    String model;
                    int color = -1;
                    if (matchesState) {
                        model = st.effectiveModelName();
                        color = st.colorCode;
                    } else {
                        String rawName = null;
                        try {
                            rawName = dev.getName();
                        } catch (Throwable ignored) {
                        }
                        model = EdifierDeviceDetector.normalizeModelName(rawName);
                    }
                    String customUri = cfg.customArtworkUri;
                    Bitmap bmp = EdifierAssetProvider.loadBitmap(ctx, model, color, customUri, 128);
                    if (bmp != null) {
                        param.setResult(new BitmapDrawable(ctx.getResources(), bmp));
                    }
                } catch (Throwable ignored) {
                }
            }
        };

        String[] providers = {
                "com.oplus.systemui.media.output.data.OplusOutputBluetoothDeviceIconProvider",
                "com.oplus.systemui.media.output.data.AppleOutputBluetoothDeviceIconProvider"
        };
        for (String name : providers) {
            Class<?> cls = XposedCompat.findClassIfExists(name, cl);
            if (cls != null) {
                XposedCompat.hookAllMethods(cls, "getDeviceIcon", iconHook);
            }
        }
    }

    private static volatile boolean sCardIconsResolved;
    private static volatile int sBoxResId;
    private static volatile int sEarbudResId;
    private static volatile int sEarbudOfflineResId;
    private static volatile int sOverEarResId;
    private static volatile int sOverEarOfflineResId;
    private static final Map<View, Object> sCardPanelDevices =
            Collections.synchronizedMap(new WeakHashMap<>());

    private static void hookDeviceCardIcons(ClassLoader cl, ConfigStore.HookConfig cfg) {
        Class<?> remoteLoaderCls = XposedCompat.findClassIfExists(
                "com.oplus.deviceplugin.sdk.utils.RemoteDeviceIconLoaderKt", cl);
        int remoteHookCount = 0;
        if (remoteLoaderCls != null) {
            XposedCompat.XC_MethodHook remoteSkipHook = new XposedCompat.XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                    if (param.args == null || param.args.length < 2
                            || !(param.args[0] instanceof View)
                            || param.args[1] == null) {
                        return;
                    }
                    View progLayout = (View) param.args[0];
                    Object panelDev = param.args[1];
                    sCardPanelDevices.put(progLayout, panelDev);

                    cfg.reload(false);
                    if (!cfg.nativeArtwork) {
                        return;
                    }
                    Context ctx = progLayout.getContext();
                    if (ctx == null) {
                        return;
                    }
                    ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                    if (isSonyPanelDevice(ctx, progLayout, panelDev, st)) {
                        XposedCompat.debug("QS remote icon skipped for Sony: dev="
                                + readPanelDeviceName(ctx, progLayout, panelDev)
                                + ", method=" + (param.method != null ? param.method.getName() : "?"));
                        param.setResult(Boolean.FALSE);
                    }
                }
            };
            remoteHookCount += XposedCompat.hookAllMethods(
                    remoteLoaderCls, "tryBindRemoteDeviceIcon", remoteSkipHook).size();
            remoteHookCount += XposedCompat.hookAllMethods(
                    remoteLoaderCls, "tryBindRemoteDeviceIconBlurDisable", remoteSkipHook).size();
            remoteHookCount += XposedCompat.hookAllMethods(
                    remoteLoaderCls, "tryBindRemoteDeviceIconTheme", remoteSkipHook).size();
        }

        Class<?> progCls = XposedCompat.findClassIfExists(
                "com.oplus.deviceplugin.sdk.ui.view.progressbar.BatteryCircularProgressLayout", cl);
        if (progCls == null) {
            XposedCompat.log("QS card icon hook skipped (no BatteryCircularProgressLayout), remote=" + remoteHookCount);
            return;
        }
        XposedCompat.XC_MethodHook iconReplaceHook = new XposedCompat.XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(XposedCompat.MethodHookParam param) {
                if (param.args == null || param.args.length < 1
                        || !(param.args[0] instanceof Integer)
                        || !(param.thisObject instanceof View)) {
                    return;
                }
                cfg.reload(false);
                if (!cfg.nativeArtwork) {
                    return;
                }
                View progLayout = (View) param.thisObject;
                Context ctx = progLayout.getContext();
                if (ctx == null) {
                    return;
                }
                int resId = (Integer) param.args[0];
                if (resId == 0) {
                    return;
                }
                ensureCardIconIds(ctx);
                String entryName = "";
                try {
                    entryName = ctx.getResources().getResourceEntryName(resId);
                } catch (Resources.NotFoundException ignored) {
                }
                String lowerEntry = entryName != null ? entryName.toLowerCase(Locale.ROOT) : "";
                boolean isWithoutBox = lowerEntry.contains("without_box");
                boolean isBoxIcon = !isWithoutBox && ((sBoxResId != 0 && resId == sBoxResId)
                        || lowerEntry.contains("box")
                        || lowerEntry.contains("case"));
                boolean isOfflineDrawable = lowerEntry.contains("unusable")
                        || lowerEntry.contains("not_in_use")
                        || lowerEntry.contains("disable");

                Object panelDev = sCardPanelDevices.get(progLayout);
                if (panelDev == null) {
                    panelDev = findParentPanelDevice(progLayout);
                }
                ConfigStore.HeadsetState st = ConfigStore.readGlobalState(ctx);
                if (!isSonyPanelDevice(ctx, progLayout, panelDev, st)) {
                    return;
                }

                String effectiveModel = resolveEffectiveSonyModel(ctx, progLayout, panelDev, st);
                boolean overEar = EdifierDeviceDetector.isEdifierOverEarModel(effectiveModel);
                boolean shouldReplace = isBoxIcon
                        || (overEar && (isWithoutBox
                                || (sEarbudResId != 0 && resId == sEarbudResId)
                                || (sEarbudOfflineResId != 0 && resId == sEarbudOfflineResId)));
                if (!shouldReplace) {
                    return;
                }

                int replacement;
                if (overEar) {
                    replacement = isOfflineDrawable
                            ? (sOverEarOfflineResId != 0 ? sOverEarOfflineResId : sOverEarResId)
                            : (sOverEarResId != 0 ? sOverEarResId : sEarbudResId);
                } else {
                    replacement = isOfflineDrawable
                            ? (sEarbudOfflineResId != 0 ? sEarbudOfflineResId : sEarbudResId)
                            : sEarbudResId;
                }
                if (replacement != 0 && replacement != resId) {
                    param.args[0] = replacement;
                    String repEntry;
                    try {
                        repEntry = ctx.getResources().getResourceEntryName(replacement);
                    } catch (Resources.NotFoundException ignored) {
                        repEntry = "0x" + Integer.toHexString(replacement);
                    }
                    XposedCompat.debug("QS card icon replaced: " + entryName
                            + " -> " + repEntry
                            + ", dev=" + readPanelDeviceName(ctx, progLayout, panelDev)
                            + ", overEar=" + overEar
                            + ", offline=" + isOfflineDrawable
                            + ", method=" + (param.method != null ? param.method.getName() : "?"));
                }
            }
        };

        int hookCount = 0;
        hookCount += XposedCompat.hookAllMethods(progCls, "a", iconReplaceHook).size();
        hookCount += XposedCompat.hookAllMethods(progCls, "b", iconReplaceHook).size();
        hookCount += XposedCompat.hookAllMethods(progCls, "setDeviceIcon", iconReplaceHook).size();
        hookCount += XposedCompat.hookAllMethods(progCls, "setDeviceIconWithAnimation", iconReplaceHook).size();
        XposedCompat.log("QS card icon hook installed: remote=" + remoteHookCount + ", layout=" + hookCount);
    }

    private static void ensureCardIconIds(Context ctx) {
        if (sCardIconsResolved || ctx == null) {
            return;
        }
        Resources res = ctx.getResources();
        String pkg = ctx.getPackageName();
        sBoxResId = resolveDrawableId(res, pkg, "icon_headset_box");
        int earbud = resolveDrawableId(res, pkg, "icon_headset_without_box");
        if (earbud == 0) {
            earbud = resolveDrawableId(res, pkg, "icon_separate_default_ear");
        }
        sEarbudResId = earbud;
        int earbudOffline = resolveDrawableId(res, pkg, "icon_headset_without_box_unusable_blur");
        if (earbudOffline == 0) {
            earbudOffline = resolveDrawableId(res, pkg, "icon_separate_default_ear");
        }
        if (earbudOffline == 0) {
            earbudOffline = earbud;
        }
        sEarbudOfflineResId = earbudOffline;

        int overEar = resolveDrawableId(res, pkg, "blur_icon_bt_headset_in_use");
        if (overEar == 0) {
            overEar = resolveDrawableId(res, pkg, "icon_fixed_default_headphones");
        }
        if (overEar == 0) {
            overEar = resolveDrawableId(res, pkg, "qs_media_output_headband_headset");
        }
        if (overEar == 0) {
            overEar = earbud;
        }
        sOverEarResId = overEar;

        int overEarOffline = resolveDrawableId(res, pkg, "blur_icon_bt_headset_not_in_use");
        if (overEarOffline == 0) {
            overEarOffline = resolveDrawableId(res, pkg, "icon_fixed_default_headphones");
        }
        if (overEarOffline == 0) {
            overEarOffline = overEar;
        }
        sOverEarOfflineResId = overEarOffline;
        sCardIconsResolved = true;
    }

    private static String readPanelDeviceName(Context ctx, View progLayout, Object panelDev) {
        String devName = panelDev != null ? invokeStringGetter(panelDev, "getName") : "";
        if (devName.isEmpty() && progLayout != null && ctx != null) {
            devName = findParentCardTitle(progLayout, ctx);
        }
        return devName;
    }

    private static boolean isSonyPanelDevice(Context ctx, View progLayout, Object panelDev,
            ConfigStore.HeadsetState st) {
        String devName = readPanelDeviceName(ctx, progLayout, panelDev);
        String devId = panelDev != null ? invokeStringGetter(panelDev, "getDeviceId") : "";
        boolean matchesConnectedSony = st.connected && (
                (!devName.isEmpty() && st.name != null && devName.equalsIgnoreCase(st.name))
                || (!devId.isEmpty() && st.mac != null && devId.equalsIgnoreCase(st.mac))
                || (panelDev == null && devName.isEmpty() && st.name != null && !st.name.isEmpty()));
        return EdifierDeviceDetector.isEdifierName(devName) || matchesConnectedSony;
    }

    private static String resolveEffectiveSonyModel(Context ctx, View progLayout, Object panelDev,
            ConfigStore.HeadsetState st) {
        String devName = readPanelDeviceName(ctx, progLayout, panelDev);
        String candidate = !devName.isEmpty() ? devName : st.effectiveModelName();
        return EdifierDeviceDetector.normalizeModelName(candidate);
    }

    private static int resolveDrawableId(Resources res, String pkg, String name) {
        if (res == null || name == null) return 0;
        int id = 0;
        if (pkg != null && !pkg.isEmpty()) {
            id = res.getIdentifier(name, "drawable", pkg);
        }
        if (id == 0 && !"com.android.systemui".equals(pkg)) {
            id = res.getIdentifier(name, "drawable", "com.android.systemui");
        }
        return id;
    }

    private static Object findParentPanelDevice(View child) {
        ViewParent cur = child != null ? child.getParent() : null;
        for (int depth = 0; depth < 10 && cur != null; depth++) {
            String clsName = cur.getClass().getName();
            if (clsName.endsWith(".RectangleDeviceCardView")) {
                Object dev = readPanelDeviceField(cur, "B");
                if (dev != null) return dev;
            } else if (clsName.endsWith(".SquareDeviceCardView")) {
                Object dev = readPanelDeviceField(cur, "w");
                if (dev != null) return dev;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static Object readPanelDeviceField(Object target, String preferredName) {
        Class<?> cls = target.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField(preferredName);
                f.setAccessible(true);
                Object v = f.get(target);
                if (v != null && v.getClass().getName().endsWith(".PanelDevice")) {
                    return v;
                }
            } catch (Throwable ignored) {
            }
            for (Field f : cls.getDeclaredFields()) {
                if (f.getType().getName().endsWith(".PanelDevice")) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(target);
                        if (v != null) {
                            return v;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    private static String findParentCardTitle(View child, Context ctx) {
        ViewParent cur = child != null ? child.getParent() : null;
        for (int depth = 0; depth < 10 && cur != null; depth++) {
            String clsName = cur.getClass().getName();
            if ((clsName.endsWith(".RectangleDeviceCardView") || clsName.endsWith(".SquareDeviceCardView"))
                    && cur instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) cur;
                String[] titleNames = new String[]{"rectangle_panel_title", "square_panel_title"};
                for (String tName : titleNames) {
                    int id = ctx.getResources().getIdentifier(tName, "id", ctx.getPackageName());
                    if (id == 0) {
                        id = ctx.getResources().getIdentifier(tName, "id", "com.android.systemui");
                    }
                    if (id != 0) {
                        View tv = vg.findViewById(id);
                        if (tv instanceof TextView && ((TextView) tv).getText() != null) {
                            String txt = ((TextView) tv).getText().toString().trim();
                            if (!txt.isEmpty()) return txt;
                        }
                    }
                }
            }
            cur = cur.getParent();
        }
        return "";
    }

    private static String invokeStringGetter(Object target, String methodName) {
        if (target == null) return "";
        try {
            Object v = target.getClass().getMethod(methodName).invoke(target);
            return v instanceof String ? ((String) v).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String formatCompactTileText(Context ctx, ConfigStore.HeadsetState st) {
        StringBuilder sb = new StringBuilder();
        if (st.leftBattery >= 0 && st.rightBattery >= 0) {
            sb.append("左").append(st.leftBattery).append("% 右").append(st.rightBattery).append("%");
            if (st.caseBattery >= 0) {
                sb.append(" 盒").append(st.caseBattery).append("%");
            }
        } else if (st.singleBattery >= 0) {
            sb.append(st.singleBattery).append("%");
        }
        if (st.supportsNcAsm) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(st.formatModeLabel(ctx));
        }
        return sb.toString();
    }

    private static synchronized void ensureReceiver(Context ctx) {
        if (sReceiverHooked || ctx == null) {
            return;
        }
        sReceiverHooked = true;
        Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            IntentFilter filter = new IntentFilter(ConfigStore.ACTION_STATE_CHANGED);
            BroadcastReceiver rec = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (sConfig != null) {
                        sConfig.reload(true);
                    }
                    Object tile = sBluetoothTile;
                    if (tile != null) {
                        try {
                            Method refreshM = tile.getClass().getMethod("refreshState", Object.class);
                            refreshM.invoke(tile, (Object) null);
                        } catch (Throwable ignored) {
                        }
                    }
                    sOptimisticAncUntilMs = 0L;
                    sOptimisticAncMode = -1;
                    sOptimisticSpeakVal = null;
                    sOptimisticSpeakUntilMs = 0L;
                    Object ctrl = sEarphoneController;
                    if (ctrl != null) {
                        try {
                            ctrl.getClass().getMethod("refreshActiveDevice").invoke(ctrl);
                            ctrl.getClass().getMethod("refreshSupportType").invoke(ctrl);
                        } catch (Throwable ignored) {
                        }
                        if (sConfig == null || sConfig.melodyChannel) {
                            syncEarphoneControllerForSony(ctrl, ctrl.getClass().getClassLoader(), appCtx);
                        }
                        notifyNoiseReductionChanged(ctrl);
                        notifySpatialAudioChanged(ctrl);
                    } else {
                        if (sNoiseReductionTile != null) {
                            notifyNoiseReductionChanged(null);
                        }
                        if (sSpatialAudioTile != null) {
                            notifySpatialAudioChanged(null);
                        }
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(rec, filter, Context.RECEIVER_EXPORTED);
            } else {
                appCtx.registerReceiver(rec, filter);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Context resolveTileContext(Object tile) {
        return resolveFieldContext(tile, "mContext");
    }

    private static Context resolveFieldContext(Object target, String fieldName) {
        if (target == null) return null;
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                Object v = f.get(target);
                if (v instanceof Context) {
                    return (Context) v;
                }
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Object resolveSpatialEarphoneController(Object tile) {
        if (tile == null) return sEarphoneController;
        try {
            Field f = tile.getClass().getDeclaredField("earphoneController");
            f.setAccessible(true);
            Object v = f.get(tile);
            if (v != null) {
                sEarphoneController = v;
                return v;
            }
        } catch (Throwable ignored) {
        }
        return sEarphoneController;
    }

    private static Context resolveTileOrCtrlContext(Object tile, Object ctrl) {
        Context ctx = resolveFieldContext(tile, "mContext");
        if (ctx == null && ctrl != null) {
            ctx = resolveFieldContext(ctrl, "context");
        }
        return ctx;
    }

    private static boolean isActiveSonyDeviceForCtrl(Object ctrl, ConfigStore.HeadsetState st) {
        if (st == null || !st.connected || st.mac == null || st.mac.isEmpty()) {
            return false;
        }
        if (ctrl == null) {
            return true;
        }
        try {
            Object activeDev = ctrl.getClass().getMethod("getActiveDevice").invoke(ctrl);
            if (activeDev == null) {
                return true;
            }
            String activeAddr = invokeStringGetter(activeDev, "getAddress");
            if (!activeAddr.isEmpty()) {
                return activeAddr.equalsIgnoreCase(st.mac);
            }
            String activeName = invokeStringGetter(activeDev, "getName");
            return activeName.isEmpty() || EdifierDeviceDetector.isEdifierName(activeName)
                    || (st.name != null && activeName.equalsIgnoreCase(st.name));
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isActiveSonySpeakDevice(Object ctrl, ConfigStore.HeadsetState st) {
        return st != null && st.hasEffectiveSpatialAudio() && isActiveSonyDeviceForCtrl(ctrl, st);
    }

    private static boolean effectiveSpeakOn(ConfigStore.HeadsetState st) {
        Boolean opt = sOptimisticSpeakVal;
        if (opt != null && SystemClock.elapsedRealtime() < sOptimisticSpeakUntilMs) {
            return opt.booleanValue();
        }
        return st != null && st.isEffectiveSpatialAudioOn();
    }

    private static void ensureSpatialSupportInActiveDevice(Object ctrl, boolean supported) {
        if (ctrl == null) return;
        try {
            Object activeDev = ctrl.getClass().getMethod("getActiveDevice").invoke(ctrl);
            if (activeDev == null) return;
            Object mapObj = activeDev.getClass().getMethod("getSupportType").invoke(activeDev);
            if (mapObj instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, List<Integer>> supportMap = (Map<String, List<Integer>>) mapObj;
                if (supported) {
                    if (!supportMap.containsKey("spatial") || supportMap.get("spatial") == null
                            || supportMap.get("spatial").size() <= 1) {
                        supportMap.put("spatial", Arrays.asList(1, 0));
                    }
                } else {
                    supportMap.remove("spatial");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void setStateField(Object target, String fieldName, Object value) {
        if (target == null) return;
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return;
            }
        }
    }

    private static String locSys(Context ctx, String zhTw, String zhCn, String en) {
        Locale locale = (ctx != null && ctx.getResources() != null)
                ? ctx.getResources().getConfiguration().getLocales().get(0)
                : Locale.getDefault();
        if (locale != null && "zh".equals(locale.getLanguage())) {
            String country = locale.getCountry();
            String script = locale.getScript();
            if ("CN".equalsIgnoreCase(country) || "SG".equalsIgnoreCase(country) || "Hans".equalsIgnoreCase(script)) {
                return zhCn;
            }
            return zhTw;
        }
        return en;
    }

    private static Object createSpeakToChatTileIcon(ClassLoader cl, Context ctx) {
        try {
            Class<?> iconCls = XposedCompat.findClassIfExists(
                    "com.android.systemui.qs.tileimpl.QSTileImpl$DrawableIcon", cl);
            if (iconCls == null) return null;
            Constructor<?> ctor = iconCls.getConstructor(Drawable.class);
            float d = (ctx != null && ctx.getResources() != null)
                    ? ctx.getResources().getDisplayMetrics().density
                    : 3f;
            int sizePx = Math.max(24, Math.round(24f * d));
            return ctor.newInstance(new SpeakToChatTileDrawable(sizePx));
        } catch (Throwable t) {
            XposedCompat.debug("createSpeakToChatTileIcon failed: " + t.getMessage());
            return null;
        }
    }

    /**
     * 24dp monochrome vector-style drawable depicting a speaker profile + dual sound waves
     * for the ColorOS volume panel Speak-to-Chat quick tile.
     */
    private static final class SpeakToChatTileDrawable extends Drawable {
        private final int sizePx;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shoulderPath = new Path();
        private final RectF innerArcRect = new RectF();
        private final RectF outerArcRect = new RectF();
        private final ConstantState constantState;
        private ColorStateList tintList;
        private ColorFilter colorFilter;
        private int alpha = 255;

        SpeakToChatTileDrawable(int sizePx) {
            this.sizePx = sizePx;
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            syncPaintColor(getState());
            this.constantState = new ConstantState() {
                @Override
                public Drawable newDrawable() {
                    SpeakToChatTileDrawable copy = new SpeakToChatTileDrawable(sizePx);
                    copy.tintList = tintList;
                    copy.colorFilter = colorFilter;
                    copy.alpha = alpha;
                    copy.syncPaintColor(copy.getState());
                    return copy;
                }

                @Override
                public int getChangingConfigurations() {
                    return 0;
                }
            };
        }

        private void syncPaintColor(int[] state) {
            int baseColor = Color.WHITE;
            if (tintList != null) {
                baseColor = tintList.getColorForState(state, tintList.getDefaultColor());
            }
            int finalAlpha = Math.round((Color.alpha(baseColor) * alpha) / 255f);
            int rgb = baseColor & 0x00FFFFFF;
            int combined = (finalAlpha << 24) | rgb;
            fillPaint.setColor(combined);
            strokePaint.setColor(combined);
            fillPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float bw = b.width();
            float bh = b.height();
            if (bw <= 0f || bh <= 0f) return;

            float scale = Math.min(bw, bh) / 24f;
            float ox = b.left + (bw - 24f * scale) * 0.5f;
            float oy = b.top + (bh - 24f * scale) * 0.5f;

            int sc = canvas.save();
            canvas.translate(ox, oy);
            canvas.scale(scale, scale);

            // Person head + shoulders on left half
            canvas.drawCircle(8.5f, 7.2f, 3.2f, fillPaint);

            shoulderPath.reset();
            shoulderPath.moveTo(2.8f, 19.6f);
            shoulderPath.cubicTo(2.8f, 15.6f, 5.4f, 13.6f, 8.5f, 13.6f);
            shoulderPath.cubicTo(11.6f, 13.6f, 14.2f, 15.6f, 14.2f, 19.6f);
            shoulderPath.close();
            canvas.drawPath(shoulderPath, fillPaint);

            // Dual voice waves radiating to the right
            strokePaint.setStrokeWidth(1.9f);
            innerArcRect.set(11.4f, 6.2f, 17.6f, 13.8f);
            canvas.drawArc(innerArcRect, -44f, 88f, false, strokePaint);

            outerArcRect.set(12.2f, 3.6f, 21.0f, 16.4f);
            canvas.drawArc(outerArcRect, -48f, 96f, false, strokePaint);

            canvas.restoreToCount(sc);
        }

        @Override
        public int getIntrinsicWidth() {
            return sizePx;
        }

        @Override
        public int getIntrinsicHeight() {
            return sizePx;
        }

        @Override
        public void setAlpha(int alpha) {
            if (this.alpha != alpha) {
                this.alpha = Math.max(0, Math.min(255, alpha));
                syncPaintColor(getState());
                invalidateSelf();
            }
        }

        @Override
        public int getAlpha() {
            return alpha;
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            this.colorFilter = cf;
            syncPaintColor(getState());
            invalidateSelf();
        }

        @Override
        public void setTintList(ColorStateList tint) {
            this.tintList = tint;
            syncPaintColor(getState());
            invalidateSelf();
        }

        @Override
        public boolean isStateful() {
            return tintList != null && tintList.isStateful();
        }

        @Override
        protected boolean onStateChange(int[] state) {
            int beforeFill = fillPaint.getColor();
            syncPaintColor(state);
            return beforeFill != fillPaint.getColor() || super.onStateChange(state);
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public ConstantState getConstantState() {
            return constantState;
        }
    }
}
