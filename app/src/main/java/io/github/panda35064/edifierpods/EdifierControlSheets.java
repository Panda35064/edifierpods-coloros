package io.github.panda35064.edifierpods;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * ColorOS 17 Living Flow same-layer secondary/tertiary control pages and floating quick sheets
 * for Edifier headsets (Fit900NB Turbo + full 359-model catalog), dynamically driven by the
 * {@code 0xEC 0xD8} capability bitmap and {@link EdifierProtocolGroups}.
 */
public final class EdifierControlSheets {
    private static final PathInterpolator PUSH_EASE = new PathInterpolator(0.30f, 0.0f, 0.10f, 1.0f);
    private static final PathInterpolator POP_EASE = new PathInterpolator(0.30f, 0.0f, 0.15f, 1.0f);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final WeakHashMap<FrameLayout, StageState> STAGE_STATES = new WeakHashMap<>();
    private static volatile long sSuppressRefreshUntilMs;

    public interface BoolListener {
        void onChanged(boolean value);
    }

    public interface OnStateDispatched {
        void onUpdated();
    }

    private interface ValueFormatter {
        String format(int val);
    }

    private interface IntListener {
        void onChanged(int val);
    }

    private interface FloatListener {
        void onChanged(float val);
    }

    public static final class HostStage {
        public final FrameLayout container;
        public final View level1Content;
        public final Dialog hostDialog;
        public final Activity hostActivity;
        public final boolean embeddedPanel;

        private HostStage(FrameLayout container, View level1Content, Dialog hostDialog,
                          Activity hostActivity, boolean embeddedPanel) {
            this.container = container;
            this.level1Content = level1Content;
            this.hostDialog = hostDialog;
            this.hostActivity = hostActivity;
            this.embeddedPanel = embeddedPanel;
        }

        public static HostStage forEmbeddedPanel(FrameLayout panelRoot, View level1ScrollView,
                                                 Dialog hostBottomSheetDialog, Context uiCtx) {
            if (panelRoot == null) return fromContext(uiCtx);
            return new HostStage(panelRoot, level1ScrollView, hostBottomSheetDialog,
                    unwrapActivity(uiCtx), true);
        }

        public static HostStage fromContext(Context uiCtx) {
            Activity act = unwrapActivity(uiCtx);
            if (act != null && act.getWindow() != null) {
                View content = act.findViewById(android.R.id.content);
                if (content instanceof FrameLayout) {
                    FrameLayout fl = (FrameLayout) content;
                    View level1 = fl.getChildCount() > 0 ? fl.getChildAt(0) : null;
                    return new HostStage(fl, level1, null, act, false);
                }
            }
            return null;
        }
    }

    private static final class PageRef {
        final View pageView;
        final Runnable rebuilder;
        Object backCallback;

        PageRef(View pageView, Runnable rebuilder) {
            this.pageView = pageView;
            this.rebuilder = rebuilder;
        }
    }

    private static final class StageState {
        final List<PageRef> stack = new ArrayList<>();
    }

    private static final class RadioRowHolder {
        final TextView title;
        final CouiDonutRadioView radio;

        RadioRowHolder(TextView title, CouiDonutRadioView radio) {
            this.title = title;
            this.radio = radio;
        }
    }

    private static final class RadioGroupController {
        private final List<RadioRowHolder> rows = new ArrayList<>();
        private final List<Integer> values = new ArrayList<>();
        private final CouiBottomSheet.Palette pal;

        RadioGroupController(CouiBottomSheet.Palette pal) {
            this.pal = pal;
        }

        void register(int value, RadioRowHolder holder) {
            values.add(value);
            rows.add(holder);
        }

        void select(int activeValue) {
            for (int i = 0; i < rows.size(); i++) {
                boolean checked = values.get(i) == activeValue;
                RadioRowHolder h = rows.get(i);
                // COUI-Kit RadioButton rows keep ItemTitle color consistent onSurface
                h.title.setTextColor(pal.textPrimary);
                h.title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                h.radio.setChecked(checked);
            }
        }
    }

    private EdifierControlSheets() {
    }

    private static void pauseRefreshBriefly(long ms) {
        sSuppressRefreshUntilMs = SystemClock.elapsedRealtime() + ms;
    }

    public static void refreshActivePages(Context cmdCtx) {
        if (SystemClock.elapsedRealtime() < sSuppressRefreshUntilMs) {
            return;
        }
        final List<Runnable> tasks = new ArrayList<>();
        synchronized (STAGE_STATES) {
            for (StageState ss : STAGE_STATES.values()) {
                if (ss != null && !ss.stack.isEmpty()) {
                    PageRef top = ss.stack.get(ss.stack.size() - 1);
                    if (top != null && top.rebuilder != null) {
                        tasks.add(top.rebuilder);
                    }
                }
            }
        }
        if (tasks.isEmpty()) return;
        MAIN_HANDLER.post(() -> {
            if (SystemClock.elapsedRealtime() < sSuppressRefreshUntilMs) {
                return;
            }
            for (Runnable r : tasks) {
                try {
                    r.run();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    // ==================== Category Availability & Summaries ====================

    private static boolean isSystemSpatializerAvailable(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 33) return false;
        try {
            Object am = ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            Object sp = am.getClass().getMethod("getSpatializer").invoke(am);
            if (sp == null) return false;
            return Boolean.TRUE.equals(sp.getClass().getMethod("isAvailable").invoke(sp));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String readSystemSpatializerLabel(Context ctx, ConfigStore.HeadsetState st) {
        if (ctx == null) return "";
        boolean avail = false;
        boolean enabled = false;
        boolean htEnabled = false;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                Object am = ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    Object sp = am.getClass().getMethod("getSpatializer").invoke(am);
                    if (sp != null) {
                        avail = Boolean.TRUE.equals(sp.getClass().getMethod("isAvailable").invoke(sp));
                        if (avail) {
                            enabled = Boolean.TRUE.equals(sp.getClass().getMethod("isEnabled").invoke(sp));
                            if (enabled) {
                                boolean htAvail = false;
                                try {
                                    htAvail = Boolean.TRUE.equals(sp.getClass().getMethod("isHeadTrackerAvailable").invoke(sp));
                                } catch (Throwable ignored) {
                                }
                                try {
                                    htEnabled = Boolean.TRUE.equals(sp.getClass().getMethod("isHeadTrackerEnabled").invoke(sp));
                                } catch (Throwable ignored) {
                                }
                                if (htAvail && !htEnabled) {
                                    try {
                                        String val = ((android.media.AudioManager) am)
                                                .getParameters("OPLUS_AUDIO_GET_SPATIALIZER_AUDIO;getDesiredHeadTrackingMode");
                                        if (val != null && "1".equals(val.trim())) {
                                            htEnabled = true;
                                        }
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (avail && enabled) {
            return htEnabled
                    ? loc(ctx, "已開啟 · 頭部追蹤", "已开启 · 头部追踪", "On · Head Track")
                    : loc(ctx, "已開啟 · 固定", "已开启 · 固定", "On · Fixed");
        }
        if (st != null && st.hasEffectiveSpatialAudio() && st.isEffectiveSpatialAudioOn()) {
            return loc(ctx, "已開啟（耳機）", "已开启（耳机）", "On (Headset)");
        }
        if (avail || (st != null && st.hasEffectiveSpatialAudio())) {
            return loc(ctx, "已關閉", "已关闭", "Off");
        }
        return "";
    }

    public static boolean hasSoundFeatures(ConfigStore.HeadsetState st) {
        return st != null && st.connected && (st.supportsNcAsm || st.supportsEq
                || st.supportsWindNoise || st.hasEffectiveSpatialAudio() || st.supportsScene
                || Build.VERSION.SDK_INT >= 33);
    }

    public static boolean hasInteractionFeatures(ConfigStore.HeadsetState st) {
        return st != null && st.connected && (st.supportsTouchSensor || st.supportsTapSensitive
                || st.supportsWearDetect || st.supportsPromptVolume || st.supportsBeepSwitch
                || st.supportsBeepLanguage || st.supportsLed || st.hasEffectiveSpatialAudio()
                || !st.effectiveModelName().isEmpty());
    }

    public static boolean hasConnectionFeatures(ConfigStore.HeadsetState st, ConfigStore.CodecState cs, String mac) {
        return st != null && st.connected && (st.supportsMultipoint || st.supportsPairingRecord
                || st.supportsLdac || st.supportsLhdc || st.supportsHdCodec || st.supportsRepair
                || isCodecAvailable(st, cs, mac));
    }

    public static boolean hasPowerFeatures(ConfigStore.HeadsetState st) {
        return st != null && st.connected;
    }

    public static boolean isCodecAvailable(ConfigStore.HeadsetState st, ConfigStore.CodecState cs, String mac) {
        if (cs == null || cs.activeCodec < 0) return false;
        return mac == null || mac.isEmpty() || cs.mac == null || cs.mac.isEmpty()
                || mac.equalsIgnoreCase(cs.mac);
    }

    public static boolean hasQuickAncSubmodeOptions(ConfigStore.HeadsetState st) {
        if (st == null || !st.connected || !st.supportsNcAsm) return false;
        if (st.ancMode == ConfigStore.ANC_NC) {
            List<EdifierProtocolGroups.AncItem> ncList = EdifierProtocolGroups.getNcSubmodes(st.ancGroupIndex);
            if (ncList.size() > 1) return true;
            return ncList.size() == 1 && ncList.get(0).adjustableGain;
        }
        if (st.ancMode == ConfigStore.ANC_AMBIENT) {
            List<EdifierProtocolGroups.AncItem> ambList = EdifierProtocolGroups.getAmbientSubmodes(st.ancGroupIndex);
            if (ambList.size() > 1) return true;
            EdifierProtocolGroups.AncItem amb = EdifierProtocolGroups.findAmbientItem(st.ancGroupIndex);
            return amb != null && amb.adjustableGain;
        }
        return false;
    }

    public static String formatQuickAncSubmodeSummary(Context ctx, ConfigStore.HeadsetState st) {
        if (st == null || !st.connected) return loc(ctx, "未連線", "未连接", "Disconnected");
        EdifierProtocolGroups.AncItem cur = EdifierProtocolGroups.findAncItem(st.ancGroupIndex, st.ancConfigIndex);
        if (st.ancMode == ConfigStore.ANC_AMBIENT) {
            EdifierProtocolGroups.AncItem amb = (cur != null && cur.toSimpleAncMode() == ConfigStore.ANC_AMBIENT)
                    ? cur : EdifierProtocolGroups.findAmbientItem(st.ancGroupIndex);
            if (amb == null) return loc(ctx, "環境聲", "环境声", "Ambient");
            return amb.adjustableGain ? amb.formatGainValue(st.ancGainDb) : amb.labelZh;
        }
        if (st.ancMode == ConfigStore.ANC_NC) {
            EdifierProtocolGroups.AncItem nc = (cur != null && cur.toSimpleAncMode() == ConfigStore.ANC_NC)
                    ? cur : EdifierProtocolGroups.findPrimaryNcItem(st.ancGroupIndex);
            if (nc == null) return loc(ctx, "降噪", "降噪", "ANC");
            if (nc.adjustableGain) {
                return nc.labelZh + " · " + nc.formatGainValue(st.ancGainDb);
            }
            return nc.labelZh;
        }
        return loc(ctx, "關閉", "关闭", "Off");
    }

    public static String formatSoundSummary(Context ctx, ConfigStore.HeadsetState st) {
        if (st == null || !st.connected) return loc(ctx, "未連線", "未连接", "Disconnected");
        List<String> parts = new ArrayList<>();
        if (st.supportsNcAsm) {
            EdifierProtocolGroups.AncItem item = EdifierProtocolGroups.findAncItem(st.ancGroupIndex, st.ancConfigIndex);
            parts.add(item != null ? item.labelZh : st.formatModeLabel(ctx));
        }
        if (st.supportsEq && !st.eqPresetName.isEmpty()) {
            parts.add(st.eqPresetName);
        }
        if (st.hasEffectiveSpatialAudio() && st.isEffectiveSpatialAudioOn()) {
            parts.add(loc(ctx, "空間音效", "空间音效", "Spatial"));
        }
        if (st.supportsWindNoise && st.windNoiseReduction) {
            parts.add(loc(ctx, "防風噪", "防风噪", "Wind"));
        }
        if (parts.isEmpty()) return loc(ctx, "標準音質", "标准音质", "Standard");
        return TextUtils.join(" · ", parts);
    }

    public static String formatInteractionSummary(Context ctx, ConfigStore.HeadsetState st) {
        if (st == null || !st.connected) return loc(ctx, "未連線", "未连接", "Disconnected");
        List<String> parts = new ArrayList<>();
        if (st.hasEffectiveSpatialAudio()) {
            parts.add(st.isEffectiveSpatialAudioOn()
                    ? loc(ctx, "空間音效開", "空间音效开", "Spatial On")
                    : loc(ctx, "空間音效關", "空间音效关", "Spatial Off"));
        }
        if (st.supportsPromptVolume) {
            parts.add(loc(ctx, "提示音 ", "提示音 ", "Tone ") + st.promptToneVolume + "/15");
        }
        if (st.supportsWearDetect) {
            parts.add(st.wearAutoPause
                    ? loc(ctx, "佩戴檢測開", "佩戴检测开", "Wear On")
                    : loc(ctx, "佩戴檢測關", "佩戴检测关", "Wear Off"));
        }
        if (parts.isEmpty()) return loc(ctx, "操控圖示與設定", "操控图示与设置", "Controls & Guide");
        return TextUtils.join(" · ", parts);
    }

    public static String formatConnectionSummary(Context ctx, ConfigStore.HeadsetState st, ConfigStore.CodecState cs) {
        if (st == null || !st.connected) return loc(ctx, "未連線", "未连接", "Disconnected");
        List<String> parts = new ArrayList<>();
        boolean codecAvailable = cs != null && cs.activeCodec >= 0 && isCodecAvailable(st, cs, st.mac);
        EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(st.hdCodecGroup);
        boolean mpMutexBlock = st.supportsMultipoint && st.multipointEnabled
                && (spec.closesMultipoint() || st.multipointIndex < 0 || st.multipointIndex == 0 || st.multipointIndex == 1);

        if (codecAvailable) {
            String cname = cs.effectiveActiveCodecName();
            String sr = ConfigStore.sampleRateDisplayName(cs.activeSampleRate);
            boolean isHdA2dp = cs.activeCodec == ConfigStore.CODEC_LDAC || cs.isActiveLhdc();
            if (!cname.isEmpty()) {
                parts.add((isHdA2dp && !sr.isEmpty()) ? (cname + " " + sr) : cname);
            }
        }
        if (parts.isEmpty() && !mpMutexBlock) {
            if (st.supportsHdCodec) {
                if (spec.supportsLdac && st.hdCodecMode == 2) {
                    parts.add("LDAC 96k");
                } else if (spec.supportsLdac && st.hdCodecMode == 1) {
                    parts.add("LDAC 48k");
                } else if (spec.supportsLhdc && st.hdLhdcMode > 0 && st.hdLhdcMode < spec.lhdcLabels.length) {
                    parts.add("LHDC " + spec.lhdcLabels[st.hdLhdcMode]);
                }
            } else if (st.supportsLhdc && st.lhdcMode > 0) {
                parts.add("LHDC");
            }
        }
        if (st.supportsMultipoint) {
            parts.add(st.multipointEnabled ? loc(ctx, "雙設備開", "双设备开", "Dual On") : loc(ctx, "雙設備關", "双设备关", "Dual Off"));
        }
        if (parts.isEmpty()) return loc(ctx, "連線與音訊編碼", "连接与音频编码", "Link & Codec");
        return TextUtils.join(" · ", parts);
    }

    public static String formatPowerSummary(Context ctx, ConfigStore.HeadsetState st) {
        if (st == null || !st.connected) return loc(ctx, "未連線", "未连接", "Disconnected");
        if (st.supportsAutoPowerOff && st.autoPowerOffMinutes > 0) {
            return st.autoPowerOffMinutes + loc(ctx, " 分鐘後關機", " 分钟后关机", " min timer");
        }
        if (!st.firmwareVersion.isEmpty()) return st.firmwareVersion;
        return "Edifier V" + st.protocolVersion;
    }

    // ==================== Floating Living Flow Quick Sheets & Dialogs ====================

    /**
     * COUI-Kit style anchored popup menu for discrete ANC/Ambient submodes (e.g. 深度降噪/舒适降噪,
     * 环境突出/均衡模式/人声突出). Falls back cleanly to {@link #showQuickAncSubmodeSheet} for
     * continuous numeric sliders or when no attached anchor view is available.
     */
    public static void showQuickAncSubmodePopupOrSheet(
            Context uiCtx, Context cmdCtx, View anchor, CouiBottomSheet.Palette pal,
            ConfigStore.HeadsetState st, OnStateDispatched cb) {
        if (uiCtx == null || st == null) return;
        final String mac = st.mac;
        if (anchor != null && anchor.isAttachedToWindow()) {
            if (st.ancMode == ConfigStore.ANC_NC) {
                List<EdifierProtocolGroups.AncItem> ncList = EdifierProtocolGroups.getNcSubmodes(st.ancGroupIndex);
                if (ncList.size() > 1) {
                    String[] labels = new String[ncList.size()];
                    int checked = 0;
                    for (int i = 0; i < ncList.size(); i++) {
                        EdifierProtocolGroups.AncItem it = ncList.get(i);
                        labels[i] = it.labelZh;
                        if (st.ancConfigIndex == it.wireIndex) checked = i;
                    }
                    final int groupIdx = st.ancGroupIndex;
                    CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                            loc(uiCtx, "請選擇降噪模式", "请选择降噪模式", "Select ANC Mode"),
                            labels, checked, false, idx -> {
                                EdifierProtocolGroups.AncItem chosen = ncList.get(idx);
                                hapticTick(anchor);
                                pauseRefreshBriefly(450L);
                                ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, groupIdx, chosen.wireIndex, null);
                                if (cb != null) cb.onUpdated();
                            });
                    return;
                }
            } else if (st.ancMode == ConfigStore.ANC_AMBIENT) {
                List<EdifierProtocolGroups.AncItem> ambList = EdifierProtocolGroups.getAmbientSubmodes(st.ancGroupIndex);
                if (ambList.size() > 1) {
                    String[] labels = new String[ambList.size()];
                    int checked = 0;
                    for (int i = 0; i < ambList.size(); i++) {
                        EdifierProtocolGroups.AncItem it = ambList.get(i);
                        labels[i] = it.labelZh;
                        if (st.ancConfigIndex == it.wireIndex) checked = i;
                    }
                    final int groupIdx = st.ancGroupIndex;
                    CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                            loc(uiCtx, "請選擇環境聲模式", "请选择环境声模式", "Select Ambient Mode"),
                            labels, checked, false, idx -> {
                                EdifierProtocolGroups.AncItem chosen = ambList.get(idx);
                                hapticTick(anchor);
                                pauseRefreshBriefly(450L);
                                ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, groupIdx, chosen.wireIndex, null);
                                if (cb != null) cb.onUpdated();
                            });
                    return;
                }
                EdifierProtocolGroups.AncItem amb = EdifierProtocolGroups.findAmbientItem(st.ancGroupIndex);
                if (amb != null && amb.hasDiscreteGainStops()) {
                    String[] labels = amb.getDiscreteGainLabels();
                    int[] wireVals = amb.getDiscreteGainWireValues();
                    int checked = 0;
                    for (int i = 0; i < wireVals.length; i++) {
                        if (wireVals[i] == st.ancGainDb) {
                            checked = i;
                            break;
                        }
                    }
                    final int groupIdx = st.ancGroupIndex;
                    CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                            loc(uiCtx, "請選擇環境聲模式", "请选择环境声模式", "Select Ambient Mode"),
                            labels, checked, false, idx -> {
                                int wVal = wireVals[Math.max(0, Math.min(wireVals.length - 1, idx))];
                                hapticTick(anchor);
                                pauseRefreshBriefly(450L);
                                ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, groupIdx, amb.wireIndex, wVal);
                                if (cb != null) cb.onUpdated();
                            });
                    return;
                }
            }
        }
        showQuickAncSubmodeSheet(uiCtx, cmdCtx, pal, st, cb);
    }

    public static void showQuickAncSubmodeSheet(
            Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            ConfigStore.HeadsetState st, OnStateDispatched cb) {
        if (uiCtx == null || st == null) return;
        final String mac = st.mac;
        CouiBottomSheet.SheetHandle sheet = CouiBottomSheet.createCouiDialog(uiCtx, pal);
        boolean isNc = st.ancMode == ConfigStore.ANC_NC;
        String title = isNc
                ? loc(uiCtx, "降噪檔位", "降噪档位", "ANC Level")
                : loc(uiCtx, "環境聲模式", "环境声模式", "Ambient Mode");
        addCouiDialogHeader(sheet.card, uiCtx, pal, title, null);

        LinearLayout innerCard = createSheetGroupCard(uiCtx, pal);
        if (isNc) {
            List<EdifierProtocolGroups.AncItem> ncList = EdifierProtocolGroups.getNcSubmodes(st.ancGroupIndex);
            EdifierProtocolGroups.AncItem activeGainItem = null;
            if (!ncList.isEmpty()) {
                RadioGroupController rg = new RadioGroupController(pal);
                for (int i = 0; i < ncList.size(); i++) {
                    final EdifierProtocolGroups.AncItem it = ncList.get(i);
                    boolean sel = (st.ancConfigIndex == it.wireIndex);
                    if (sel && it.adjustableGain) activeGainItem = it;
                    addRadioRow(innerCard, uiCtx, pal, rg, it.wireIndex, it.labelZh,
                            it.adjustableGain ? it.formatGainValue(st.ancGainDb) : null,
                            sel, i > 0, () -> {
                                rg.select(it.wireIndex);
                                hapticTick(innerCard);
                                pauseRefreshBriefly(450L);
                                ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, st.ancGroupIndex, it.wireIndex, null);
                                if (cb != null) cb.onUpdated();
                                if (!it.adjustableGain) sheet.dialog.dismiss();
                            });
                }
            }
            if (activeGainItem != null) {
                addDivider(innerCard, uiCtx, pal);
                addDynamicGainControl(innerCard, uiCtx, pal, cmdCtx, mac, st.ancGroupIndex, activeGainItem, st.ancGainDb, cb);
            }
        } else {
            EdifierProtocolGroups.AncItem amb = EdifierProtocolGroups.findAmbientItem(st.ancGroupIndex);
            if (amb != null && amb.adjustableGain) {
                addDynamicGainControl(innerCard, uiCtx, pal, cmdCtx, mac, st.ancGroupIndex, amb, st.ancGainDb, cb);
            } else {
                addInfoRow(innerCard, uiCtx, pal, loc(uiCtx, "目前機型不支援環境聲強度微調", "当前机型不支持环境声强度微调", "Ambient adjustment unavailable"));
            }
        }
        sheet.card.addView(innerCard);
        addSheetSingleCloseButton(sheet.card, uiCtx, pal, sheet.dialog);
        sheet.dialog.show();
    }

    public static void showConfirmSheet(
            Context uiCtx, CouiBottomSheet.Palette pal,
            String title, String message, String confirmText, boolean destructive, Runnable onConfirm) {
        showConfirmSheet(uiCtx, pal, title, message, confirmText, destructive, onConfirm, null);
    }

    public static void showConfirmSheet(
            Context uiCtx, CouiBottomSheet.Palette pal,
            String title, String message, String confirmText, boolean destructive,
            Runnable onConfirm, Runnable onCancel) {
        if (uiCtx == null) return;
        CouiBottomSheet.SheetHandle sheet = CouiBottomSheet.createCouiDialog(uiCtx, pal);
        addCouiDialogHeader(sheet.card, uiCtx, pal, title, message);
        final boolean[] confirmed = new boolean[]{false};

        LinearLayout btnRow = new LinearLayout(uiCtx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(dp(uiCtx, 16), dp(uiCtx, 4), dp(uiCtx, 16), dp(uiCtx, 16));

        TextView btnCancel = buildCouiDialogButton(uiCtx, pal,
                loc(uiCtx, "取消", "取消", "Cancel"), 0);
        btnCancel.setOnClickListener(v -> sheet.dialog.dismiss());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(uiCtx, 44), 1f);
        cLp.setMarginEnd(dp(uiCtx, 4));
        btnRow.addView(btnCancel, cLp);

        TextView btnOk = buildCouiDialogButton(uiCtx, pal, confirmText, destructive ? 2 : 1);
        btnOk.setOnClickListener(v -> {
            confirmed[0] = true;
            hapticConfirm(v);
            sheet.dialog.dismiss();
            if (onConfirm != null) onConfirm.run();
        });
        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(0, dp(uiCtx, 44), 1f);
        oLp.setMarginStart(dp(uiCtx, 4));
        btnRow.addView(btnOk, oLp);

        sheet.card.addView(btnRow, rowLp);
        if (onCancel != null) {
            sheet.dialog.setOnDismissListener(d -> {
                if (!confirmed[0]) onCancel.run();
            });
        }
        sheet.dialog.show();
    }

    private static void showActionListSheet(
            Context uiCtx, CouiBottomSheet.Palette pal,
            String title, String[] items, boolean[] destructiveFlags, IntListener onSelect) {
        if (uiCtx == null || items == null) return;
        CouiBottomSheet.SheetHandle sheet = CouiBottomSheet.createCouiDialog(uiCtx, pal);
        addCouiDialogHeader(sheet.card, uiCtx, pal, title, null);

        LinearLayout card = createSheetGroupCard(uiCtx, pal);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            if (i > 0) addDivider(card, uiCtx, pal);
            boolean destr = destructiveFlags != null && i < destructiveFlags.length && destructiveFlags[i];
            LinearLayout row = new LinearLayout(uiCtx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(uiCtx, 18), dp(uiCtx, 15), dp(uiCtx, 18), dp(uiCtx, 15));
            row.setBackground(makeRipple(pal.ripple));
            TextView tv = new TextView(uiCtx);
            tv.setText(items[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setTextColor(destr ? pal.destructive : pal.textPrimary);
            row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(v -> {
                hapticTap(v);
                sheet.dialog.dismiss();
                if (onSelect != null) onSelect.onChanged(idx);
            });
            card.addView(row);
        }
        sheet.card.addView(card);
        addSheetSingleCloseButton(sheet.card, uiCtx, pal, sheet.dialog);
        sheet.dialog.show();
    }

    // ==================== Sheet 1: 声音与降噪 ====================

    public static void showSoundAndEqSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                           OnStateDispatched cb) {
        showSoundAndEqSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), HostStage.fromContext(uiCtx), cb);
    }

    public static void showSoundAndEqSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                           HostStage stage, OnStateDispatched cb) {
        showSoundAndEqSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), stage, cb);
    }

    public static void showSoundAndEqSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                           ConfigStore.HeadsetState initialSt, OnStateDispatched cb) {
        showSoundAndEqSheet(uiCtx, cmdCtx, pal, initialSt, HostStage.fromContext(uiCtx), cb);
    }

    public static void showSoundAndEqSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                           ConfigStore.HeadsetState initialSt, HostStage stage, OnStateDispatched cb) {
        LinearLayout body = createPageContainer(uiCtx);
        final int[] optimisticEq = new int[]{-1};
        final long[] optimisticEqUntil = new long[]{0L};
        final Runnable[] rebuildRef = new Runnable[1];
        rebuildRef[0] = () -> {
            ConfigStore.HeadsetState st = ConfigStore.readGlobalState(cmdCtx);
            if (!st.connected && initialSt != null) st = initialSt;
            populateSoundAndEqBody(body, uiCtx, cmdCtx, pal, st, stage, cb, rebuildRef[0],
                    optimisticEq, optimisticEqUntil);
        };
        rebuildRef[0].run();
        pushStagePage(stage, uiCtx, pal, loc(uiCtx, "聲音與降噪", "声音与降噪", "Sound & ANC"), body, rebuildRef[0]);
    }

    private static void populateSoundAndEqBody(
            LinearLayout body, Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            ConfigStore.HeadsetState st, HostStage stage, OnStateDispatched cb, Runnable rebuild,
            int[] optimisticEq, long[] optimisticEqUntil) {
        body.removeAllViews();
        final String mac = st != null ? st.mac : "";

        // 1) Dynamic ANC Submodes (0xC1) using COUI-Kit anchored dropdown selector + slider for numeric gains
        if (st != null && st.supportsNcAsm) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "降噪與環境聲", "降噪与环境声", "Noise Cancellation"));
            LinearLayout card = createCard(uiCtx, pal);
            EdifierProtocolGroups.AncItem[] ancItems = EdifierProtocolGroups.getAncGroup(st.ancGroupIndex);
            EdifierProtocolGroups.AncItem selectedAdjustable = null;

            if (ancItems.length > 0) {
                String[] modeLabels = new String[ancItems.length];
                int activeIdx = 0;
                for (int i = 0; i < ancItems.length; i++) {
                    EdifierProtocolGroups.AncItem it = ancItems[i];
                    modeLabels[i] = it.labelZh;
                    if (st.ancConfigIndex == it.wireIndex) {
                        activeIdx = i;
                        if (it.adjustableGain) {
                            selectedAdjustable = it;
                        }
                    }
                }
                final int groupIdx = st.ancGroupIndex;
                final int checkedModeIdx = activeIdx;
                addDropdownSelectorRow(card, uiCtx, pal,
                        loc(uiCtx, "降噪控制", "降噪控制", "Noise Control"),
                        loc(uiCtx, "切換降噪、環境聲或關閉模式", "切换降噪、环境声或关闭模式", "Switch ANC, Ambient, or Off"),
                        modeLabels[activeIdx], false, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇降噪模式", "请选择降噪模式", "Select ANC Mode"),
                                        modeLabels, checkedModeIdx, false, idx -> {
                                            EdifierProtocolGroups.AncItem chosen = ancItems[idx];
                                            hapticTap(anchor);
                                            pauseRefreshBriefly(450L);
                                            ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, groupIdx, chosen.wireIndex, null);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.postDelayed(rebuild, 150L);
                                        }));
            } else {
                String[] modeLabels = new String[]{
                        loc(uiCtx, "深度降噪", "深度降噪", "Noise Cancellation"),
                        loc(uiCtx, "環境聲", "环境声", "Ambient Sound"),
                        loc(uiCtx, "關閉", "关闭", "Off")
                };
                int[] modeVals = new int[]{ConfigStore.ANC_NC, ConfigStore.ANC_AMBIENT, ConfigStore.ANC_OFF};
                int checkedIdx = st.ancMode == ConfigStore.ANC_NC ? 0 : (st.ancMode == ConfigStore.ANC_AMBIENT ? 1 : 2);
                addDropdownSelectorRow(card, uiCtx, pal,
                        loc(uiCtx, "降噪控制", "降噪控制", "Noise Control"),
                        null, modeLabels[checkedIdx], false, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇降噪模式", "请选择降噪模式", "Select ANC Mode"),
                                        modeLabels, checkedIdx, false, idx -> {
                                            hapticTap(anchor);
                                            ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_ANC, mac,
                                                    modeVals[idx], st.asmLevel, false, false);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.postDelayed(rebuild, 150L);
                                        }));
            }

            if (selectedAdjustable != null) {
                final EdifierProtocolGroups.AncItem adjItem = selectedAdjustable;
                if (adjItem.hasDiscreteGainStops()) {
                    String[] stopLabels = adjItem.getDiscreteGainLabels();
                    int[] wireVals = adjItem.getDiscreteGainWireValues();
                    int activeStop = 0;
                    for (int i = 0; i < wireVals.length; i++) {
                        if (wireVals[i] == st.ancGainDb) {
                            activeStop = i;
                            break;
                        }
                    }
                    final int groupIdx = st.ancGroupIndex;
                    final int checkedStop = activeStop;
                    String rowTitle = (adjItem.toSimpleAncMode() == ConfigStore.ANC_NC)
                            ? loc(uiCtx, "降噪檔位", "降噪档位", "ANC Level")
                            : loc(uiCtx, "環境聲模式", "环境声模式", "Ambient Mode");
                    String menuTitle = (adjItem.toSimpleAncMode() == ConfigStore.ANC_NC)
                            ? loc(uiCtx, "請選擇降噪檔位", "请选择降噪档位", "Select ANC Level")
                            : loc(uiCtx, "請選擇環境聲模式", "请选择环境声模式", "Select Ambient Mode");
                    addDropdownSelectorRow(card, uiCtx, pal, rowTitle, null, stopLabels[activeStop], true, anchor ->
                            CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal, menuTitle,
                                    stopLabels, checkedStop, false, idx -> {
                                        int wVal = wireVals[Math.max(0, Math.min(wireVals.length - 1, idx))];
                                        hapticTap(anchor);
                                        pauseRefreshBriefly(500L);
                                        ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, groupIdx, adjItem.wireIndex, wVal);
                                        if (cb != null) cb.onUpdated();
                                        MAIN_HANDLER.postDelayed(rebuild, 150L);
                                    }));
                } else {
                    addDivider(card, uiCtx, pal);
                    addDynamicGainControl(card, uiCtx, pal, cmdCtx, mac, st.ancGroupIndex,
                            adjItem, st.ancGainDb, cb);
                }
            }
            finalizeCard(card, uiCtx);
            body.addView(card);
        }

        // 2) System-level OPPO 欢律 Spatial Audio + Wind Noise + Scene Mode unified into one COUI-Kit Group
        final EdifierProtocolGroups.SceneItem[] scenes = (st != null && st.supportsScene)
                ? EdifierProtocolGroups.getSceneGroup(st.sceneGroupIndex)
                : new EdifierProtocolGroups.SceneItem[0];
        final boolean showSysSpatial = isSystemSpatializerAvailable(uiCtx)
                || (st != null && st.hasEffectiveSpatialAudio());
        if (st != null && (showSysSpatial || st.supportsWindNoise || scenes.length > 0)) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "音效與場景", "音效与场景", "Effects & Scene"));
            LinearLayout card = createCard(uiCtx, pal);
            boolean needDiv = false;
            if (showSysSpatial) {
                String spState = readSystemSpatializerLabel(uiCtx, st);
                String modelName = st.effectiveModelName();
                addJumpValueRow(card, uiCtx, pal,
                        loc(uiCtx, "空間音效", "空间音效", "Spatial Audio"),
                        loc(uiCtx, "前往 ColorOS 歡律系統空間音訊設定",
                                "前往 ColorOS 欢律系统空间音频设置",
                                "Open ColorOS Melody Spatial Audio"),
                        spState, needDiv, () -> {
                            ConfigStore.sendOpenMelodySpatialBroadcast(cmdCtx, mac, modelName);
                            if (cb != null) cb.onUpdated();
                        });
                needDiv = true;
            }
            if (st.supportsWindNoise) {
                addSwitchRow(card, uiCtx, pal,
                        loc(uiCtx, "防風噪", "防风噪", "Wind Noise Reduction"),
                        loc(uiCtx, "抑制戶外風聲干擾", "抑制户外风声干扰", "Reduce outdoor wind noise"),
                        st.windNoiseReduction, needDiv, checked -> {
                            pauseRefreshBriefly(500L);
                            ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_WIND_NOISE, mac, 0, 0, false, checked);
                            if (cb != null) cb.onUpdated();
                        });
                needDiv = true;
            }
            if (scenes.length > 0) {
                String[] sceneLabels = new String[scenes.length];
                int activeScene = 0;
                for (int i = 0; i < scenes.length; i++) {
                    sceneLabels[i] = scenes[i].labelZh;
                    if (st.sceneIndex == scenes[i].wireIndex) activeScene = i;
                }
                final int checkedScene = activeScene;
                addDropdownSelectorRow(card, uiCtx, pal,
                        loc(uiCtx, "場景模式", "场景模式", "Scene Mode"),
                        null, sceneLabels[activeScene], needDiv, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇場景模式", "请选择场景模式", "Select Scene Mode"),
                                        sceneLabels, checkedScene, false, idx -> {
                                            EdifierProtocolGroups.SceneItem si = scenes[idx];
                                            hapticTap(anchor);
                                            pauseRefreshBriefly(450L);
                                            ConfigStore.sendSpeakDetailCommandBroadcast(cmdCtx, mac, 0, si.wireIndex);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.postDelayed(rebuild, 150L);
                                        }));
            }
            finalizeCard(card, uiCtx);
            body.addView(card);
        }

        // 3) EQ Presets (COUI-Kit dropdown) + Level-3 Custom Parametric EQ unified in one Group
        if (st != null && st.supportsEq) {
            EdifierProtocolGroups.EqItem[] eqs = EdifierProtocolGroups.getEqGroup(st.eqGroupIndex);
            if (eqs.length > 0) {
                addSectionHeader(body, uiCtx, pal, loc(uiCtx, "均衡器", "均衡器", "Equalizer"));
                LinearLayout card = createCard(uiCtx, pal);
                long nowMs = SystemClock.elapsedRealtime();
                if (optimisticEq[0] >= 0 && (st.eqPresetId == optimisticEq[0] || nowMs > optimisticEqUntil[0])) {
                    optimisticEq[0] = -1;
                }
                int effectiveEqId = optimisticEq[0] >= 0 ? optimisticEq[0] : st.eqPresetId;

                String[] eqLabels = new String[eqs.length];
                int activeEq = 0;
                EdifierProtocolGroups.EqItem customItem = null;
                for (int i = 0; i < eqs.length; i++) {
                    eqLabels[i] = eqs[i].labelZh;
                    if (effectiveEqId == eqs[i].wireIndex) activeEq = i;
                    if (eqs[i].isCustomEq()) customItem = eqs[i];
                }
                final int checkedEq = activeEq;
                addDropdownSelectorRow(card, uiCtx, pal,
                        loc(uiCtx, "EQ 預設音效", "EQ 预设音效", "EQ Preset"),
                        null, eqLabels[activeEq], false, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇 EQ 預設", "请选择 EQ 预设", "Select EQ Preset"),
                                        eqLabels, checkedEq, false, idx -> {
                                            EdifierProtocolGroups.EqItem eq = eqs[idx];
                                            optimisticEq[0] = eq.wireIndex;
                                            optimisticEqUntil[0] = SystemClock.elapsedRealtime() + 2000L;
                                            hapticTap(anchor);
                                            pauseRefreshBriefly(450L);
                                            ConfigStore.sendEqCommandBroadcast(cmdCtx, mac, eq.wireIndex, null);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.post(rebuild);
                                            MAIN_HANDLER.postDelayed(rebuild, 480L);
                                        }));

                if (customItem != null && effectiveEqId == customItem.wireIndex) {
                    final EdifierProtocolGroups.EqItem cItem = customItem;
                    addActionRow(card, uiCtx, pal,
                            loc(uiCtx, "自訂均衡器（" + cItem.labelZh + "）",
                                    "自定义均衡器（" + cItem.labelZh + "）",
                                    "Custom EQ (" + cItem.labelZh + ")"),
                            loc(uiCtx, "調整參量增益、Q 值與頻點",
                                    "调整参量增益、Q 值与频点",
                                    "Tune Gain, Q Factor, and Frequency"),
                            true, () -> {
                                ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_CUSTOM_EQ_QUERY,
                                        mac, 0, 0, false, false);
                                showCustomEqSheet(uiCtx, cmdCtx, pal, stage, cItem.labelZh, cb);
                            });
                }
                finalizeCard(card, uiCtx);
                body.addView(card);
            }
        }
    }

    private static void addDynamicGainControl(
            LinearLayout card, Context uiCtx, CouiBottomSheet.Palette pal,
            Context cmdCtx, String mac, int groupIndex,
            EdifierProtocolGroups.AncItem item, int currentRawVal, OnStateDispatched cb) {
        if (item.hasDiscreteGainStops()) {
            String[] labels = item.getDiscreteGainLabels();
            int[] wireVals = item.getDiscreteGainWireValues();
            int activeIdx = 0;
            for (int i = 0; i < wireVals.length; i++) {
                if (wireVals[i] == currentRawVal) {
                    activeIdx = i;
                    break;
                }
            }
            addDiscreteStopsSlider(card, uiCtx, pal, labels, activeIdx, idx -> {
                int wVal = wireVals[Math.max(0, Math.min(wireVals.length - 1, idx))];
                pauseRefreshBriefly(600L);
                ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, groupIndex, item.wireIndex, wVal);
                if (cb != null) cb.onUpdated();
            });
        } else {
            int minV = item.getRangeMin();
            int maxV = item.getRangeMax();
            int clamped = item.clampGain(currentRawVal);
            String title = (item.toSimpleAncMode() == ConfigStore.ANC_NC)
                    ? loc(uiCtx, "降噪深度", "降噪深度", "ANC Depth")
                    : loc(uiCtx, "環境聲增益", "环境声增益", "Ambient Gain");
            addSliderRow(card, uiCtx, pal, title, minV, maxV, clamped, item::formatGainValue, val -> {
                pauseRefreshBriefly(600L);
                ConfigStore.sendAncSubmodeBroadcast(cmdCtx, mac, groupIndex, item.wireIndex, val);
                if (cb != null) cb.onUpdated();
            });
        }
    }

    // ==================== Level-3 Sheet: 发烧友 Custom Parametric EQ ====================

    public static void showCustomEqSheet(
            Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            HostStage stage, String titleName, OnStateDispatched cb) {
        LinearLayout body = createPageContainer(uiCtx);
        final Runnable[] rebuildRef = new Runnable[1];
        rebuildRef[0] = () -> {
            ConfigStore.HeadsetState st = ConfigStore.readGlobalState(cmdCtx);
            populateCustomEqBody(body, uiCtx, cmdCtx, pal, st, cb);
        };
        rebuildRef[0].run();
        String title = (titleName != null && !titleName.isEmpty())
                ? titleName
                : loc(uiCtx, "發燒友", "发烧友", "Custom EQ");
        pushStagePage(stage, uiCtx, pal, title, body, rebuildRef[0]);
    }

    private static void populateCustomEqBody(
            LinearLayout body, Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            ConfigStore.HeadsetState st, OnStateDispatched cb) {
        body.removeAllViews();
        final String mac = st != null ? st.mac : "";
        final int cg = (st != null && st.customEqGroup > 0) ? st.customEqGroup : 1;
        final List<EdifierProtocol.CustomEqBand> bands =
                EdifierProtocol.parseCustomEqBandsCompact(st != null ? st.customEqData : "", cg);
        final EdifierProtocolGroups.CustomEqGroupSpec spec =
                EdifierProtocolGroups.getCustomEqSpec(cg, bands.size());

        LinearLayout topActionRow = new LinearLayout(uiCtx);
        topActionRow.setOrientation(LinearLayout.HORIZONTAL);
        topActionRow.setGravity(Gravity.CENTER_VERTICAL);
        topActionRow.setPadding(dp(uiCtx, 6), dp(uiCtx, 4), dp(uiCtx, 6), dp(uiCtx, 6));
        TextView hintTv = new TextView(uiCtx);
        hintTv.setText(loc(uiCtx, "即時生效 · 調整後自動寫入耳機", "实时生效 · 调整后自动写入耳机", "Live sync to headset"));
        hintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        hintTv.setTextColor(pal.textSecondary);
        topActionRow.addView(hintTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView resetBtn = buildPillButton(uiCtx, pal,
                loc(uiCtx, "重設", "重置", "Reset"),
                pal.tonal, pal.accent, pal.ripple);
        resetBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        resetBtn.setPadding(dp(uiCtx, 14), dp(uiCtx, 6), dp(uiCtx, 14), dp(uiCtx, 6));
        resetBtn.setOnClickListener(v -> {
            hapticConfirm(v);
            pauseRefreshBriefly(600L);
            ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_CUSTOM_EQ_RESET, mac, 0, 0, false, false);
            Toast.makeText(uiCtx, loc(uiCtx, "已重設發燒友均衡器", "已重置发烧友均衡器", "Custom EQ reset"), Toast.LENGTH_SHORT).show();
            if (cb != null) cb.onUpdated();
            MAIN_HANDLER.postDelayed(() -> populateCustomEqBody(body, uiCtx, cmdCtx, pal,
                    ConfigStore.readGlobalState(cmdCtx), cb), 450L);
        });
        topActionRow.addView(resetBtn);
        body.addView(topActionRow);

        // Card 1: Gain (hollow ring vertical faders aligned with Living Flow EQ style)
        addSectionHeader(body, uiCtx, pal, loc(uiCtx, "增益 (Gain)", "增益(Gain)", "Gain"));
        LinearLayout gainCard = createCard(uiCtx, pal);
        gainCard.setPadding(dp(uiCtx, 10), dp(uiCtx, 16), dp(uiCtx, 10), dp(uiCtx, 14));
        LinearLayout faderRow = new LinearLayout(uiCtx);
        faderRow.setOrientation(LinearLayout.HORIZONTAL);
        faderRow.setGravity(Gravity.CENTER);
        for (int i = 0; i < bands.size(); i++) {
            final EdifierProtocol.CustomEqBand band = bands.get(i);
            VerticalGainFader fader = new VerticalGainFader(uiCtx, pal,
                    spec.minGain, spec.maxGain, spec.gainStep, band.gainDb,
                    newGain -> {
                        band.gainDb = newGain;
                        pauseRefreshBriefly(800L);
                        ConfigStore.sendCustomEqBandBroadcast(cmdCtx, mac,
                                band.index, band.filterMode, band.freqHz, band.gainDb, band.qFactor);
                        if (cb != null) cb.onUpdated();
                    });
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, dp(uiCtx, 214), 1f);
            faderRow.addView(fader, fp);
        }
        gainCard.addView(faderRow);
        body.addView(gainCard);

        // Card 2: Q Factor dials
        if (spec.hasQ) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "Q值 (Q Factor)", "Q值(Q Factor)", "Q Factor"));
            LinearLayout qCard = createCard(uiCtx, pal);
            qCard.setPadding(dp(uiCtx, 10), dp(uiCtx, 14), dp(uiCtx, 10), dp(uiCtx, 14));
            LinearLayout qRow = new LinearLayout(uiCtx);
            qRow.setOrientation(LinearLayout.HORIZONTAL);
            qRow.setGravity(Gravity.CENTER);
            for (int i = 0; i < bands.size(); i++) {
                final EdifierProtocol.CustomEqBand band = bands.get(i);
                final QDialView dial = new QDialView(uiCtx, pal, spec.qMin, spec.qMax, band.qFactor);
                dial.setOnClickListener(v -> showQFactorSheet(uiCtx, cmdCtx, pal, mac, band, spec, dial, cb));
                LinearLayout.LayoutParams qp = new LinearLayout.LayoutParams(0, dp(uiCtx, 74), 1f);
                qp.setMargins(dp(uiCtx, 3), 0, dp(uiCtx, 3), 0);
                qRow.addView(dial, qp);
            }
            qCard.addView(qRow);
            body.addView(qCard);
        }

        // Card 3: Frequency tiles
        addSectionHeader(body, uiCtx, pal, loc(uiCtx, "頻點 (Frequency)", "频点(Frequency)", "Frequency"));
        LinearLayout freqCard = createCard(uiCtx, pal);
        freqCard.setPadding(dp(uiCtx, 10), dp(uiCtx, 12), dp(uiCtx, 10), dp(uiCtx, 12));
        LinearLayout freqRow = new LinearLayout(uiCtx);
        freqRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < bands.size(); i++) {
            final EdifierProtocol.CustomEqBand band = bands.get(i);
            final int minF = spec.minFreq(band.index);
            final int maxF = spec.maxFreq(band.index);
            final TextView tile = new TextView(uiCtx);
            tile.setText(band.freqHz + " Hz");
            tile.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tile.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            tile.setTextColor(pal.textPrimary);
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(uiCtx, 4), dp(uiCtx, 16), dp(uiCtx, 4), dp(uiCtx, 16));
            GradientDrawable tBg = new GradientDrawable();
            tBg.setCornerRadius(dp(uiCtx, 16));
            tBg.setColor(pal.subcardBg);
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf(pal.ripple), tBg, tBg));
            tile.setOnClickListener(v -> showFreqPickerSheet(uiCtx, cmdCtx, pal, mac, band, minF, maxF, tile, cb));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tp.setMargins(dp(uiCtx, 4), 0, dp(uiCtx, 4), 0);
            freqRow.addView(tile, tp);
        }
        freqCard.addView(freqRow);
        body.addView(freqCard);
    }

    private static void showQFactorSheet(
            Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal, String mac,
            EdifierProtocol.CustomEqBand band, EdifierProtocolGroups.CustomEqGroupSpec spec,
            QDialView dial, OnStateDispatched cb) {
        CouiBottomSheet.SheetHandle sheet = CouiBottomSheet.createCouiDialog(uiCtx, pal);
        addCouiDialogHeader(sheet.card, uiCtx, pal,
                loc(uiCtx, "調整 Q 值（頻段 ", "调整 Q 值（频段 ", "Q Factor (Band ") + (band.index + 1) + ")",
                null);
        int steps = Math.max(1, Math.round((spec.qMax - spec.qMin) * 10f));
        LinearLayout card = createSheetGroupCard(uiCtx, pal);
        final int[] curProgress = {Math.max(0, Math.min(steps, Math.round((band.qFactor - spec.qMin) * 10f)))};
        addSliderRow(card, uiCtx, pal, "Q Factor", 0, steps, curProgress[0],
                p -> String.format(Locale.US, "%.1f", spec.qMin + p * 0.1f),
                p -> curProgress[0] = p);
        sheet.card.addView(card);
        addSheetCancelApplyButtons(sheet.card, uiCtx, pal, sheet.dialog, () -> {
            float q = Math.round((spec.qMin + curProgress[0] * 0.1f) * 10f) / 10f;
            band.qFactor = q;
            dial.setValue(q);
            pauseRefreshBriefly(600L);
            ConfigStore.sendCustomEqBandBroadcast(cmdCtx, mac,
                    band.index, band.filterMode, band.freqHz, band.gainDb, band.qFactor);
            if (cb != null) cb.onUpdated();
        });
        sheet.dialog.show();
    }

    private static void showFreqPickerSheet(
            Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal, String mac,
            EdifierProtocol.CustomEqBand band, int minF, int maxF,
            TextView tile, OnStateDispatched cb) {
        CouiBottomSheet.SheetHandle sheet = CouiBottomSheet.createCouiDialog(uiCtx, pal);
        addCouiDialogHeader(sheet.card, uiCtx, pal,
                loc(uiCtx, "調整頻點（頻段 ", "调整频点（频段 ", "Frequency (Band ") + (band.index + 1) + ")",
                minF + " ~ " + maxF + " Hz");
        final int span = Math.max(1, maxF - minF);
        final int[] curOffset = {Math.max(0, Math.min(span, band.freqHz - minF))};
        LinearLayout card = createSheetGroupCard(uiCtx, pal);
        addSliderRow(card, uiCtx, pal, loc(uiCtx, "中心頻率", "中心频率", "Center Freq"),
                0, span, curOffset[0],
                p -> (minF + p) + " Hz",
                p -> curOffset[0] = p);
        sheet.card.addView(card);
        addSheetCancelApplyButtons(sheet.card, uiCtx, pal, sheet.dialog, () -> {
            int freq = minF + curOffset[0];
            band.freqHz = freq;
            tile.setText(freq + " Hz");
            pauseRefreshBriefly(600L);
            ConfigStore.sendCustomEqBandBroadcast(cmdCtx, mac,
                    band.index, band.filterMode, band.freqHz, band.gainDb, band.qFactor);
            if (cb != null) cb.onUpdated();
        });
        sheet.dialog.show();
    }

    // ==================== Sheet 2: 操控与智能交互 ====================

    public static void showTouchAndSmartSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                              OnStateDispatched cb) {
        showTouchAndSmartSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), HostStage.fromContext(uiCtx), cb);
    }

    public static void showTouchAndSmartSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                              HostStage stage, OnStateDispatched cb) {
        showTouchAndSmartSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), stage, cb);
    }

    public static void showTouchAndSmartSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                              ConfigStore.HeadsetState initialSt, OnStateDispatched cb) {
        showTouchAndSmartSheet(uiCtx, cmdCtx, pal, initialSt, HostStage.fromContext(uiCtx), cb);
    }

    public static void showTouchAndSmartSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                              ConfigStore.HeadsetState initialSt, HostStage stage, OnStateDispatched cb) {
        LinearLayout body = createPageContainer(uiCtx);
        final Runnable[] rebuildRef = new Runnable[1];
        rebuildRef[0] = () -> {
            ConfigStore.HeadsetState st = ConfigStore.readGlobalState(cmdCtx);
            if (!st.connected && initialSt != null) st = initialSt;
            populateTouchAndSmartBody(body, uiCtx, cmdCtx, pal, st, cb, rebuildRef[0]);
        };
        rebuildRef[0].run();
        pushStagePage(stage, uiCtx, pal, loc(uiCtx, "操控與智慧互動", "操控与智能交互", "Controls & Interaction"), body, rebuildRef[0]);
    }

    private static void populateTouchAndSmartBody(
            LinearLayout body, Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            ConfigStore.HeadsetState st, OnStateDispatched cb, Runnable rebuild) {
        body.removeAllViews();
        final String mac = st != null ? st.mac : "";
        final String model = st != null ? st.effectiveModelName() : "Fit900NB Turbo";

        Bitmap guide = EdifierModelImageManager.loadControlGuideBitmap(model, 720);
        if (guide != null) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "官方操控圖示", "官方操控图示", "Official Control Guide"));
            LinearLayout card = createCard(uiCtx, pal);
            // Official Edifier OSS guide WebPs use dark ink/callout text on a transparent background;
            // place them inside a soft light showcase container so text stays crisp in dark mode.
            FrameLayout plate = new FrameLayout(uiCtx);
            GradientDrawable plateBg = new GradientDrawable();
            plateBg.setCornerRadius(dp(uiCtx, 16));
            plateBg.setColor(pal.dark ? 0xFFE8EAEE : 0xFFF5F6F8);
            plate.setBackground(plateBg);
            plate.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            plate.setClipToOutline(true);
            plate.setPadding(dp(uiCtx, 12), dp(uiCtx, 12), dp(uiCtx, 12), dp(uiCtx, 12));

            ImageView iv = new ImageView(uiCtx);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(guide);
            plate.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(uiCtx, 12), dp(uiCtx, 12), dp(uiCtx, 12), dp(uiCtx, 12));
            card.addView(plate, lp);
            body.addView(card);
        }

        // Prompt / LED switches (Spatial Audio lives exclusively in 声音与降噪 via Melody system page)
        LinearLayout switchCard = createCard(uiCtx, pal);
        boolean needDiv = false;
        if (st != null && st.supportsBeepSwitch) {
            addSwitchRow(switchCard, uiCtx, pal,
                    loc(uiCtx, "提示音開關", "提示音开关", "Prompt Tone"),
                    loc(uiCtx, "開啟或關閉耳機操作提示音", "开启或关闭耳机操作提示音", "Toggle headset prompt tones"),
                    st.beepSwitchEnabled, needDiv, checked -> {
                        pauseRefreshBriefly(500L);
                        ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_BEEP_SWITCH, mac, 0, 0, false, checked);
                        if (cb != null) cb.onUpdated();
                    });
            needDiv = true;
        }
        if (st != null && st.supportsLed) {
            addSwitchRow(switchCard, uiCtx, pal,
                    loc(uiCtx, "指示燈開關", "指示灯开关", "LED Indicator"),
                    loc(uiCtx, "控制耳機工作指示燈", "控制耳机工作指示灯", "Toggle headset LED light"),
                    st.ledEnabled, needDiv, checked -> {
                        pauseRefreshBriefly(500L);
                        ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_LED, mac, 0, 0, false, checked);
                        if (cb != null) cb.onUpdated();
                    });
            needDiv = true;
        }
        if (st != null && st.supportsPromptVolume) {
            if (needDiv) addDivider(switchCard, uiCtx, pal);
            addSliderRow(switchCard, uiCtx, pal,
                    loc(uiCtx, "提示音音量", "提示音音量", "Prompt Tone Volume"),
                    0, 15, st.promptToneVolume,
                    val -> val + " / 15",
                    val -> {
                        pauseRefreshBriefly(600L);
                        ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_PROMPT_VOLUME, mac, val);
                        if (cb != null) cb.onUpdated();
                    });
        }
        if (switchCard.getChildCount() > 0) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "互動與提示", "交互与提示", "Interaction & Alerts"));
            finalizeCard(switchCard, uiCtx);
            body.addView(switchCard);
        }

        // Unified COUI-Kit dropdown card for Wear Detection, Prompt Language & Tap Sensitivity
        if (st != null && (st.supportsWearDetect || st.supportsBeepLanguage || st.supportsTapSensitive)) {
            LinearLayout prefCard = createCard(uiCtx, pal);
            boolean pDiv = false;

            if (st.supportsWearDetect) {
                EdifierProtocolGroups.InEarOption[] opts = EdifierProtocolGroups.getInEarOptions(st.inEarGroupIndex);
                String[] optLabels = new String[opts.length];
                int activeOpt = 0;
                for (int i = 0; i < opts.length; i++) {
                    optLabels[i] = opts[i].labelZh;
                    if (st.inEarMode == opts[i].wireIndex) activeOpt = i;
                }
                final int checkedOpt = activeOpt;
                final int inEarGroup = st.inEarGroupIndex;
                addDropdownSelectorRow(prefCard, uiCtx, pal,
                        loc(uiCtx, "入耳 / 佩戴檢測", "入耳 / 佩戴检测", "Wear Detection"),
                        null, optLabels[activeOpt], pDiv, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇佩戴檢測", "请选择佩戴检测", "Select Wear Detection"),
                                        optLabels, checkedOpt, false, idx -> {
                                            hapticTap(anchor);
                                            pauseRefreshBriefly(450L);
                                            android.content.Intent it = new android.content.Intent(ConfigStore.ACTION_COMMAND);
                                            it.setPackage("com.android.bluetooth");
                                            it.putExtra(ConfigStore.EXTRA_CMD, ConfigStore.CMD_SET_IN_EAR_MODE);
                                            it.putExtra(ConfigStore.EXTRA_MAC, mac);
                                            it.putExtra(ConfigStore.EXTRA_INT_VAL, opts[idx].wireIndex);
                                            it.putExtra(ConfigStore.EXTRA_INT_VAL2, inEarGroup);
                                            cmdCtx.sendBroadcast(it);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.postDelayed(rebuild, 150L);
                                        }));
                pDiv = true;
            }

            if (st.supportsBeepLanguage) {
                String[] langLabels = new String[]{
                        loc(uiCtx, "中文", "中文", "Chinese"),
                        loc(uiCtx, "英文", "英文", "English"),
                        loc(uiCtx, "日語", "日语", "Japanese")
                };
                int activeLang = Math.max(0, Math.min(langLabels.length - 1, st.beepLanguage));
                addDropdownSelectorRow(prefCard, uiCtx, pal,
                        loc(uiCtx, "提示音語言", "提示音语言", "Prompt Language"),
                        null, langLabels[activeLang], pDiv, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇提示音語言", "请选择提示音语言", "Select Prompt Language"),
                                        langLabels, activeLang, false, idx -> {
                                            hapticTap(anchor);
                                            pauseRefreshBriefly(450L);
                                            ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_BEEP_LANGUAGE, mac, idx);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.postDelayed(rebuild, 150L);
                                        }));
                pDiv = true;
            }

            if (st.supportsTapSensitive) {
                String[] sensLabels = new String[]{
                        loc(uiCtx, "低", "低", "Low"),
                        loc(uiCtx, "中", "中", "Medium"),
                        loc(uiCtx, "高", "高", "High")
                };
                int activeSens = Math.max(0, Math.min(sensLabels.length - 1, st.tapSensitivity));
                addDropdownSelectorRow(prefCard, uiCtx, pal,
                        loc(uiCtx, "敲擊靈敏度", "敲击灵敏度", "Tap Sensitivity"),
                        null, sensLabels[activeSens], pDiv, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇敲擊靈敏度", "请选择敲击灵敏度", "Select Tap Sensitivity"),
                                        sensLabels, activeSens, false, idx -> {
                                            hapticTap(anchor);
                                            pauseRefreshBriefly(450L);
                                            ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_TAP_SENSITIVITY, mac, idx);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.postDelayed(rebuild, 150L);
                                        }));
            }

            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "佩戴與觸控", "佩戴与触控", "Wear & Touch"));
            finalizeCard(prefCard, uiCtx);
            body.addView(prefCard);
        }

        if (body.getChildCount() == 0) {
            addInfoRow(body, uiCtx, pal, loc(uiCtx, "目前裝置未上報進階觸控項", "当前设备未上报进阶触控项", "No advanced touch settings reported"));
        }
    }

    // ==================== Sheet 3: 连接与音质 ====================

    public static void showConnectionAndMultipointSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                                        OnStateDispatched cb) {
        showConnectionAndMultipointSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), HostStage.fromContext(uiCtx), cb);
    }

    public static void showConnectionAndMultipointSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                                        HostStage stage, OnStateDispatched cb) {
        showConnectionAndMultipointSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), stage, cb);
    }

    public static void showConnectionAndMultipointSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                                        ConfigStore.HeadsetState initialSt, OnStateDispatched cb) {
        showConnectionAndMultipointSheet(uiCtx, cmdCtx, pal, initialSt, HostStage.fromContext(uiCtx), cb);
    }

    private static int sLastLdacRateMode = -1;
    private static int sLastLhdcRateMode = -1;
    private static String sLastShownExceptionEvent = "";

    private static String lhdcRateSubtitle(Context uiCtx, String label) {
        if (label == null) return null;
        if (label.contains("192")) {
            return loc(uiCtx, "最高解析規格（需設備與音源支援）", "最高解析规格（需设备与音源支持）", "Highest resolution (requires host & source support)");
        }
        if (label.contains("96")) {
            return loc(uiCtx, "兼顧高解析與連線穩定性", "兼顾高解析与连接稳定性", "Balances high resolution and link stability");
        }
        if (label.contains("48") || label.contains("44.1")) {
            return loc(uiCtx, "優先連線穩定性與低功耗", "优先连接稳定性与低功耗", "Prioritizes link stability and lower power");
        }
        return null;
    }

    private static void maybeNotifyDeviceException(Context uiCtx, ConfigStore.HeadsetState st) {
        if (uiCtx == null || st == null || st.lastEvent == null) return;
        String ev = st.lastEvent;
        if (!ev.startsWith("ex:") || ev.equals(sLastShownExceptionEvent)) return;
        String[] parts = ev.split(":", -1);
        if (parts.length < 3) return;
        try {
            int code = Integer.parseInt(parts[1]);
            long ts = Long.parseLong(parts[2]);
            if (Math.abs(System.currentTimeMillis() - ts) > 12_000L) return;
            sLastShownExceptionEvent = ev;
            String msg = EdifierProtocol.describeDeviceException(code);
            MAIN_HANDLER.post(() -> android.widget.Toast.makeText(uiCtx, msg, android.widget.Toast.LENGTH_LONG).show());
        } catch (Throwable ignored) {
        }
    }

    public static void showConnectionAndMultipointSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                                        ConfigStore.HeadsetState initialSt, HostStage stage, OnStateDispatched cb) {
        LinearLayout body = createPageContainer(uiCtx);
        final int[] optimisticCodec = new int[]{-1};
        final int[] optimisticLdacMode = new int[]{-1};
        final int[] optimisticLhdcMode = new int[]{-1};
        final Boolean[] optimisticMultipoint = new Boolean[]{null};
        final Runnable[] rebuildRef = new Runnable[1];
        rebuildRef[0] = () -> {
            ConfigStore.HeadsetState st = ConfigStore.readGlobalState(cmdCtx);
            if (!st.connected && initialSt != null) st = initialSt;
            maybeNotifyDeviceException(uiCtx, st);
            populateConnectionBody(body, uiCtx, cmdCtx, pal, st, stage, cb,
                    optimisticCodec, optimisticLdacMode, optimisticLhdcMode, optimisticMultipoint, rebuildRef[0]);
        };
        rebuildRef[0].run();
        pushStagePage(stage, uiCtx, pal, loc(uiCtx, "連線與音質", "连接与音质", "Connection & Audio"), body, rebuildRef[0]);
    }

    private static void populateConnectionBody(
            LinearLayout body, Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            ConfigStore.HeadsetState st, HostStage stage, OnStateDispatched cb,
            int[] optimisticCodec, int[] optimisticLdacMode, int[] optimisticLhdcMode,
            Boolean[] optimisticMultipoint, Runnable rebuild) {
        body.removeAllViews();
        final String mac = st != null ? st.mac : "";
        ConfigStore.CodecState cs = ConfigStore.readGlobalCodecState(uiCtx);
        boolean codecCardShown = isCodecAvailable(st, cs, mac);
        int effectiveActiveCodec = optimisticCodec[0] >= 0 ? optimisticCodec[0] : cs.activeCodec;

        // Shared HD codec & multipoint mutex computation (needed for A2DP target sample rate as well)
        final int hdGroup = (st != null && st.hdCodecGroup > 0) ? st.hdCodecGroup : 0x11;
        final EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(hdGroup);
        final boolean showLdac = st != null && (st.supportsLdac || (st.supportsHdCodec && spec.supportsLdac));
        final boolean showLhdc = st != null && (st.supportsLhdc || (st.supportsHdCodec && spec.supportsLhdc));
        final boolean useHdForLdac = st != null && st.supportsHdCodec;
        final boolean useLegacyLhdc = st != null && st.supportsLhdc && !st.supportsHdCodec;
        final int mpIdx = st != null ? st.multipointIndex : -1;
        final boolean mpRestart = (mpIdx < 0 || mpIdx == 0 || mpIdx == 2 || mpIdx == 0xFF);
        final boolean mpMutexHd = st != null && st.supportsMultipoint
                && (spec.closesMultipoint() || mpIdx < 0 || mpIdx == 0 || mpIdx == 1);
        final boolean effectiveMultipointOn = st != null
                && (optimisticMultipoint[0] != null ? optimisticMultipoint[0] : st.multipointEnabled);
        final boolean blockedByMultipoint = mpMutexHd && effectiveMultipointOn
                && optimisticLdacMode[0] <= 0 && optimisticLhdcMode[0] <= 0;

        final int rawLdacMode = st == null ? 0 : (useHdForLdac ? st.hdCodecMode : st.ldacMode);
        final int rawLhdcMode = st == null ? 0 : (useLegacyLhdc ? st.lhdcMode : st.hdLhdcMode);
        int curLdacMode = blockedByMultipoint ? 0 : (optimisticLdacMode[0] >= 0 ? optimisticLdacMode[0] : rawLdacMode);
        int curLhdcMode = blockedByMultipoint ? 0 : (optimisticLhdcMode[0] >= 0 ? optimisticLhdcMode[0] : rawLhdcMode);
        if (showLdac && showLhdc && curLdacMode > 0 && curLhdcMode > 0) {
            curLdacMode = 0;
        }
        final int effLdacMode = curLdacMode;
        final int effLhdcMode = curLhdcMode;

        int tmpDesiredLhdcSr = 0;
        if (effLhdcMode > 0) {
            if (spec.lhdcLabels != null && spec.lhdcLabels.length > 2 && effLhdcMode < spec.lhdcLabels.length) {
                String lbl = spec.lhdcLabels[effLhdcMode];
                if (lbl != null) {
                    if (lbl.contains("192")) tmpDesiredLhdcSr = 0x20;
                    else if (lbl.contains("96")) tmpDesiredLhdcSr = 0x08;
                    else if (lbl.contains("48")) tmpDesiredLhdcSr = 0x02;
                }
            } else if (spec.lhdcLabels == null || spec.lhdcLabels.length > 2) {
                tmpDesiredLhdcSr = effLhdcMode == 3 ? 0x20 : (effLhdcMode == 2 ? 0x08 : (effLhdcMode == 1 ? 0x02 : 0));
            }
        }
        final int desiredLhdcSr = tmpDesiredLhdcSr;
        final int desiredLdacSr = effLdacMode > 0
                ? (useHdForLdac
                        ? (effLdacMode == 2 ? 0x08 : (effLdacMode == 1 ? 0x02 : 0))
                        : (effLdacMode == 1 ? 0x08 : (effLdacMode == 2 ? 0x02 : 0)))
                : 0;

        // 1) Android A2DP Codec selector + live negotiated codec/sample-rate readout
        if (codecCardShown) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "藍牙音訊編碼", "蓝牙音频编码", "Bluetooth Audio Codec"));
            LinearLayout card = createCard(uiCtx, pal);
            RadioGroupController codecGroup = new RadioGroupController(pal);
            boolean div = false;
            boolean showLhdcA2dp = cs.supportsLhdc || cs.isActiveLhdc() || ConfigStore.isLhdcCodecType(effectiveActiveCodec);
            if (showLhdcA2dp) {
                final int lhdcA2dpType = cs.lhdcCodecType >= 0
                        ? cs.lhdcCodecType
                        : (ConfigStore.isLhdcCodecType(effectiveActiveCodec) ? effectiveActiveCodec : 9);
                final String lhdcTitle = cs.effectiveLhdcName();
                addRadioRow(card, uiCtx, pal, codecGroup, lhdcA2dpType,
                        lhdcTitle, loc(uiCtx, "高解析低延遲藍牙音訊", "高解析低延迟蓝牙音频", "High-res low-latency Bluetooth audio"),
                        effectiveActiveCodec == lhdcA2dpType || ConfigStore.isLhdcCodecType(effectiveActiveCodec), div, () -> {
                            codecGroup.select(lhdcA2dpType);
                            optimisticCodec[0] = lhdcA2dpType;
                            hapticTap(card);
                            pauseRefreshBriefly(900L);
                            ConfigStore.sendCodecCommandBroadcast(cmdCtx, mac, lhdcA2dpType, desiredLhdcSr);
                            if (cb != null) cb.onUpdated();
                            MAIN_HANDLER.post(rebuild);
                        });
                div = true;
            }
            if (cs.supportsLdac) {
                addRadioRow(card, uiCtx, pal, codecGroup, ConfigStore.CODEC_LDAC,
                        "LDAC", loc(uiCtx, "高清無損藍牙音訊", "高清无损蓝牙音频", "High-res Bluetooth audio"),
                        effectiveActiveCodec == ConfigStore.CODEC_LDAC, div, () -> {
                            codecGroup.select(ConfigStore.CODEC_LDAC);
                            optimisticCodec[0] = ConfigStore.CODEC_LDAC;
                            hapticTap(card);
                            pauseRefreshBriefly(900L);
                            ConfigStore.sendCodecCommandBroadcast(cmdCtx, mac, ConfigStore.CODEC_LDAC, desiredLdacSr);
                            if (cb != null) cb.onUpdated();
                            MAIN_HANDLER.post(rebuild);
                        });
                div = true;
            }
            if (cs.supportsAac) {
                addRadioRow(card, uiCtx, pal, codecGroup, ConfigStore.CODEC_AAC,
                        "AAC", loc(uiCtx, "穩定均衡音質", "稳定均衡音质", "Balanced quality & stability"),
                        effectiveActiveCodec == ConfigStore.CODEC_AAC, div, () -> {
                            codecGroup.select(ConfigStore.CODEC_AAC);
                            optimisticCodec[0] = ConfigStore.CODEC_AAC;
                            hapticTap(card);
                            pauseRefreshBriefly(900L);
                            ConfigStore.sendCodecCommandBroadcast(cmdCtx, mac, ConfigStore.CODEC_AAC);
                            if (cb != null) cb.onUpdated();
                            MAIN_HANDLER.post(rebuild);
                        });
                div = true;
            }
            addRadioRow(card, uiCtx, pal, codecGroup, ConfigStore.CODEC_SBC,
                    "SBC", loc(uiCtx, "標準相容編碼", "标准兼容编码", "Standard compatibility codec"),
                    effectiveActiveCodec == ConfigStore.CODEC_SBC, div, () -> {
                        codecGroup.select(ConfigStore.CODEC_SBC);
                        optimisticCodec[0] = ConfigStore.CODEC_SBC;
                        hapticTap(card);
                        pauseRefreshBriefly(900L);
                        ConfigStore.sendCodecCommandBroadcast(cmdCtx, mac, ConfigStore.CODEC_SBC);
                        if (cb != null) cb.onUpdated();
                        MAIN_HANDLER.post(rebuild);
                    });
            finalizeCard(card, uiCtx);
            body.addView(card);

            String a2dpFooter;
            if (optimisticCodec[0] >= 0 && optimisticCodec[0] != cs.activeCodec) {
                a2dpFooter = loc(uiCtx,
                        "正在向系統請求切換藍牙音訊編碼…",
                        "正在向系统请求切换蓝牙音频编码…",
                        "Requesting Bluetooth audio codec switch…");
            } else {
                String activeLabel = cs.effectiveActiveCodecName();
                if (activeLabel.isEmpty()) activeLabel = "type=" + cs.activeCodec;
                String rateLabel = ConfigStore.sampleRateDisplayName(cs.activeSampleRate);
                String bitsLabel = ConfigStore.bitsPerSampleDisplayName(cs.activeBitsPerSample);
                StringBuilder sb = new StringBuilder();
                sb.append(loc(uiCtx, "當前系統實際協商：", "当前系统实际协商：", "Active A2DP stream: "));
                sb.append(activeLabel);
                if (!rateLabel.isEmpty()) {
                    sb.append(" · ").append(rateLabel);
                } else {
                    sb.append(loc(uiCtx, "（取樣率待系統上報）", "（采样率待系统上报）", " (sample rate pending)"));
                }
                if (!bitsLabel.isEmpty()) {
                    sb.append(" · ").append(bitsLabel);
                }
                a2dpFooter = sb.toString();
            }
            addGroupFooter(body, uiCtx, pal, a2dpFooter);
        }

        // 2) Unified HD Audio Protocol card + at most ONE conditional sample-rate card
        if (st != null && (showLdac || showLhdc)) {
            final String[] lhdcLabels = spec.lhdcLabels.length > 1
                    ? spec.lhdcLabels
                    : new String[]{"关闭 LHDC", "48 kHz", "96 kHz", "192 kHz"};
            final int maxLhdcIdx = Math.max(1, lhdcLabels.length - 1);
            final int defaultLdacRate = useHdForLdac ? 1 : 2;
            final int defaultLhdcRate = (sLastLhdcRateMode > 0 && sLastLhdcRateMode <= maxLhdcIdx)
                    ? sLastLhdcRateMode
                    : Math.min(2, maxLhdcIdx);

            if (effLdacMode > 0) sLastLdacRateMode = effLdacMode;
            if (effLhdcMode > 0) sLastLhdcRateMode = effLhdcMode;

            final boolean ldacProtoOn = showLdac && effLdacMode > 0;
            final boolean lhdcProtoOn = showLhdc && effLhdcMode > 0 && !ldacProtoOn;

            final String hdApplyFooter;
            final String hdConfirmMsg;
            if (spec.closesMultipoint() || useLegacyLhdc) {
                hdApplyFooter = loc(uiCtx,
                        "切換高清音訊編碼後耳機將進入藍牙配對模式，並暫時關閉雙設備連線，請前往系統藍牙重新選擇連線。",
                        "切换高清音频编码后耳机将进入蓝牙配对模式，并暂时关闭双设备连接，请前往系统蓝牙重新选择连接。",
                        "Headset will enter Bluetooth pairing mode and temporarily disable dual-device connection.");
                hdConfirmMsg = loc(uiCtx,
                        "套用後耳機將會進入藍牙配對狀態，並暫時關閉雙設備連線功能。如需恢復使用，請在系統藍牙頁面重新連線，是否繼續？",
                        "应用后耳机将会进入蓝牙配对状态，并暂时关闭双设备连接功能。如需恢复使用，请在系统蓝牙页面重新连接，是否继续？",
                        "Applying will put the headset into Bluetooth pairing mode and temporarily disable dual-device connection. Continue?");
            } else if (spec.requiresRepair()) {
                hdApplyFooter = loc(uiCtx,
                        "切換高清音訊編碼後耳機將進入藍牙配對模式，請前往系統藍牙重新選擇連線。",
                        "切换高清音频编码后耳机将进入蓝牙配对模式，请前往系统蓝牙重新选择连接。",
                        "Headset will enter Bluetooth pairing mode after applying; reconnect from system Bluetooth settings.");
                hdConfirmMsg = loc(uiCtx,
                        "套用後耳機將會進入藍牙配對狀態，請在系統藍牙頁面重新連線，是否繼續？",
                        "应用后耳机将会进入蓝牙配对状态，请在系统蓝牙页面重新连接，是否继续？",
                        "Applying will put the headset into Bluetooth pairing mode. Continue?");
            } else {
                hdApplyFooter = loc(uiCtx,
                        "控制耳機端是否啟用高清音訊協定，開關或切換後耳機將短暫重連以生效。",
                        "控制耳机端是否启用高清音频协议，开关或切换后耳机将短暂重连以生效。",
                        "Controls headset HD audio protocol; briefly reconnects to apply.");
                hdConfirmMsg = null;
            }

            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "耳機高清協定", "耳机高清协议", "Headset HD Protocol"));
            LinearLayout protoCard = createCard(uiCtx, pal);
            boolean protoDiv = false;

            if (showLdac) {
                String ldacSub = (mpMutexHd && effectiveMultipointOn)
                        ? loc(uiCtx, "與雙設備連線互斥，開啟後將關閉雙設備", "与双设备连接互斥，开启后将关闭双设备", "Disables dual connection while enabled")
                        : (showLhdc
                        ? loc(uiCtx, "開啟後將自動關閉 LHDC 協定", "开启后将自动关闭 LHDC 协议", "Automatically disables LHDC")
                        : null);
                addSwitchRow(protoCard, uiCtx, pal,
                        loc(uiCtx, "開啟耳機 LDAC 協定", "开启耳机 LDAC 协议", "Enable Headset LDAC Protocol"),
                        ldacSub,
                        ldacProtoOn, protoDiv, checked -> {
                            final int targetLdac = checked
                                    ? (sLastLdacRateMode > 0 ? sLastLdacRateMode : defaultLdacRate)
                                    : 0;
                            Runnable applyAction = () -> {
                                optimisticLdacMode[0] = targetLdac;
                                if (checked) {
                                    optimisticLhdcMode[0] = 0;
                                    if (mpMutexHd) optimisticMultipoint[0] = false;
                                }
                                if (!spec.requiresRepair()) {
                                    if (checked && cs.supportsLdac) {
                                        optimisticCodec[0] = ConfigStore.CODEC_LDAC;
                                    } else if (!checked && cs.supportsAac) {
                                        optimisticCodec[0] = ConfigStore.CODEC_AAC;
                                    }
                                }
                                pauseRefreshBriefly(1200L);
                                if (useHdForLdac) {
                                    ConfigStore.sendHdCodecCommandBroadcast(cmdCtx, mac, hdGroup, targetLdac, 0);
                                } else {
                                    ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_LDAC, mac, targetLdac);
                                }
                                if (cb != null) cb.onUpdated();
                                MAIN_HANDLER.post(rebuild);
                            };
                            if (useHdForLdac && hdConfirmMsg != null) {
                                showConfirmSheet(uiCtx, pal,
                                        loc(uiCtx, "切換高清音訊編碼", "切换高清音频编码", "Switch HD Audio Codec"),
                                        hdConfirmMsg,
                                        loc(uiCtx, "確定切換", "确定切换", "Continue"),
                                        false, applyAction, rebuild);
                            } else {
                                applyAction.run();
                            }
                        });
                protoDiv = true;
            }

            if (showLhdc) {
                String lhdcSub = (mpMutexHd && effectiveMultipointOn)
                        ? loc(uiCtx, "與雙設備連線互斥，開啟後將關閉雙設備", "与双设备连接互斥，开启后将关闭双设备", "Disables dual connection while enabled")
                        : (showLdac
                        ? loc(uiCtx, "開啟後將自動關閉 LDAC 協定", "开启后将自动关闭 LDAC 协议", "Automatically disables LDAC")
                        : null);
                addSwitchRow(protoCard, uiCtx, pal,
                        loc(uiCtx, "開啟耳機 LHDC 協定", "开启耳机 LHDC 协议", "Enable Headset LHDC Protocol"),
                        lhdcSub,
                        lhdcProtoOn, protoDiv, checked -> {
                            final int targetLhdc = checked ? defaultLhdcRate : 0;
                            Runnable applyAction = () -> {
                                optimisticLhdcMode[0] = targetLhdc;
                                if (checked) {
                                    optimisticLdacMode[0] = 0;
                                    if (mpMutexHd) optimisticMultipoint[0] = false;
                                }
                                pauseRefreshBriefly(1200L);
                                if (useLegacyLhdc) {
                                    ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_LHDC, mac, targetLhdc);
                                } else {
                                    ConfigStore.sendHdCodecCommandBroadcast(cmdCtx, mac, hdGroup, 0, targetLhdc);
                                }
                                if (cb != null) cb.onUpdated();
                                MAIN_HANDLER.post(rebuild);
                            };
                            if (hdConfirmMsg != null) {
                                showConfirmSheet(uiCtx, pal,
                                        loc(uiCtx, "切換高清音訊編碼", "切换高清音频编码", "Switch HD Audio Codec"),
                                        hdConfirmMsg,
                                        loc(uiCtx, "確定切換", "确定切换", "Continue"),
                                        false, applyAction, rebuild);
                            } else {
                                applyAction.run();
                            }
                        });
            }
            finalizeCard(protoCard, uiCtx);
            body.addView(protoCard);
            addGroupFooter(body, uiCtx, pal, hdApplyFooter);

            // Conditional sample-rate card: shown only when the corresponding protocol switch is ON
            if (!blockedByMultipoint && ldacProtoOn && !lhdcProtoOn) {
                addSectionHeader(body, uiCtx, pal, loc(uiCtx, "LDAC 取樣率", "LDAC 采样率", "LDAC Sample Rate"));
                LinearLayout card = createCard(uiCtx, pal);
                RadioGroupController rateGroup = new RadioGroupController(pal);
                int[] vals = useHdForLdac ? new int[]{2, 1} : new int[]{1, 2};
                String[] titles = new String[]{
                        loc(uiCtx, "96 kHz 取樣率", "96 kHz 采样率", "96 kHz Sample Rate"),
                        loc(uiCtx, "44.1 / 48 kHz 取樣率", "44.1 / 48 kHz 采样率", "44.1 / 48 kHz Sample Rate")
                };
                String[] subs = new String[]{
                        loc(uiCtx, "側重音訊解析與音質表現", "侧重音频解析与音质表现", "Prioritize resolution and audio quality"),
                        loc(uiCtx, "兼顧音訊品質與連線穩定性", "兼顾音频质量与连接稳定性", "Balance quality and link stability")
                };
                final int selectedRate = effLdacMode > 0 ? effLdacMode : defaultLdacRate;
                for (int i = 0; i < vals.length; i++) {
                    final int modeVal = vals[i];
                    addRadioRow(card, uiCtx, pal, rateGroup, modeVal, titles[i], subs[i],
                            selectedRate == modeVal, i > 0, () -> {
                                if (selectedRate == modeVal) return;
                                Runnable applyAction = () -> {
                                    rateGroup.select(modeVal);
                                    sLastLdacRateMode = modeVal;
                                    optimisticLdacMode[0] = modeVal;
                                    optimisticLhdcMode[0] = 0;
                                    hapticTap(card);
                                    pauseRefreshBriefly(1200L);
                                    if (useHdForLdac) {
                                        ConfigStore.sendHdCodecCommandBroadcast(cmdCtx, mac, hdGroup, modeVal, 0);
                                    } else {
                                        ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_LDAC, mac, modeVal);
                                    }
                                    if (cb != null) cb.onUpdated();
                                    MAIN_HANDLER.post(rebuild);
                                };
                                if (useHdForLdac && hdConfirmMsg != null) {
                                    showConfirmSheet(uiCtx, pal,
                                            loc(uiCtx, "切換 LDAC 取樣率", "切换 LDAC 采样率", "Change LDAC Sample Rate"),
                                            hdConfirmMsg,
                                            loc(uiCtx, "確定切換", "确定切换", "Continue"),
                                            false, applyAction, rebuild);
                                } else {
                                    applyAction.run();
                                }
                            });
                }
                finalizeCard(card, uiCtx);
                body.addView(card);
            } else if (!blockedByMultipoint && lhdcProtoOn && lhdcLabels.length > 2) {
                addSectionHeader(body, uiCtx, pal, loc(uiCtx, "LHDC 取樣率", "LHDC 采样率", "LHDC Sample Rate"));
                LinearLayout card = createCard(uiCtx, pal);
                RadioGroupController lhdcGroup = new RadioGroupController(pal);
                final int selectedLhdc = effLhdcMode > 0 ? effLhdcMode : defaultLhdcRate;
                boolean rowDiv = false;
                for (int i = lhdcLabels.length - 1; i >= 1; i--) {
                    final int modeVal = i;
                    addRadioRow(card, uiCtx, pal, lhdcGroup, modeVal,
                            lhdcLabels[i], lhdcRateSubtitle(uiCtx, lhdcLabels[i]),
                            selectedLhdc == modeVal, rowDiv, () -> {
                                if (selectedLhdc == modeVal) return;
                                Runnable applyAction = () -> {
                                    lhdcGroup.select(modeVal);
                                    sLastLhdcRateMode = modeVal;
                                    optimisticLhdcMode[0] = modeVal;
                                    optimisticLdacMode[0] = 0;
                                    hapticTap(card);
                                    pauseRefreshBriefly(1200L);
                                    if (useLegacyLhdc) {
                                        ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_LHDC, mac, modeVal);
                                    } else {
                                        ConfigStore.sendHdCodecCommandBroadcast(cmdCtx, mac, hdGroup, 0, modeVal);
                                    }
                                    if (cb != null) cb.onUpdated();
                                    MAIN_HANDLER.post(rebuild);
                                };
                                if (hdConfirmMsg != null) {
                                    showConfirmSheet(uiCtx, pal,
                                            loc(uiCtx, "切換 LHDC 取樣率", "切换 LHDC 采样率", "Change LHDC Sample Rate"),
                                            hdConfirmMsg,
                                            loc(uiCtx, "確定切換", "确定切换", "Continue"),
                                            false, applyAction, rebuild);
                                } else {
                                    applyAction.run();
                                }
                            });
                    rowDiv = true;
                }
                finalizeCard(card, uiCtx);
                body.addView(card);
            }
        }

        // 3) Multipoint (0x7D)
        if (st != null && st.supportsMultipoint) {
            final boolean anyHdActiveNow = effLdacMode > 0 || effLhdcMode > 0
                    || (!blockedByMultipoint && (st.hdCodecMode > 0 || st.hdLhdcMode > 0 || st.ldacMode > 0 || st.lhdcMode > 0));
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "雙設備連線", "双设备连接", "Dual Connection"));
            LinearLayout card = createCard(uiCtx, pal);
            addSwitchRow(card, uiCtx, pal,
                    loc(uiCtx, "同時連接兩台設備", "同时连接两台设备", "Connect two devices"),
                    loc(uiCtx, "無縫切換手機與電腦音訊", "无缝切换手机与电脑音频", "Switch seamlessly between hosts"),
                    effectiveMultipointOn, false, checked -> {
                        if (checked && mpMutexHd && anyHdActiveNow) {
                            showConfirmSheet(uiCtx, pal,
                                    loc(uiCtx, "開啟雙設備連線", "开启双设备连接", "Enable Dual Connection"),
                                    loc(uiCtx,
                                            "受限於藍牙頻寬，開啟雙設備連線前需先關閉 LDAC / LHDC 高清協定（關閉後耳機將重啟或進入配對，重連後即可開啟雙設備）。是否現在關閉高清協定？",
                                            "受限于蓝牙带宽，开启双设备连接前需先关闭 LDAC / LHDC 高清协议（关闭后耳机将重启或进入配对，重连后即可开启双设备）。是否现在关闭高清协议？",
                                            "Enabling dual connection requires turning off LDAC/LHDC first (headset will restart or enter pairing mode). Turn off HD codec now?"),
                                    loc(uiCtx, "關閉高清協定", "关闭高清协议", "Turn Off HD Codec"),
                                    false, () -> {
                                        optimisticLdacMode[0] = 0;
                                        optimisticLhdcMode[0] = 0;
                                        optimisticMultipoint[0] = false;
                                        pauseRefreshBriefly(1200L);
                                        if (st.supportsHdCodec) {
                                            ConfigStore.sendHdCodecCommandBroadcast(cmdCtx, mac, hdGroup, 0, 0);
                                        } else if (st.supportsLdac && st.ldacMode > 0) {
                                            ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_LDAC, mac, 0);
                                        } else if (st.supportsLhdc && st.lhdcMode > 0) {
                                            ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_LHDC, mac, 0);
                                        }
                                        if (cb != null) cb.onUpdated();
                                        MAIN_HANDLER.post(rebuild);
                                    }, rebuild);
                            return;
                        }
                        Runnable applyAction = () -> {
                            optimisticMultipoint[0] = checked;
                            if (checked && mpMutexHd) {
                                optimisticLdacMode[0] = 0;
                                optimisticLhdcMode[0] = 0;
                            }
                            pauseRefreshBriefly(800L);
                            ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_MULTIPOINT, mac, 0, 0, false, checked);
                            if (cb != null) cb.onUpdated();
                            MAIN_HANDLER.post(rebuild);
                        };
                        if (mpRestart) {
                            showConfirmSheet(uiCtx, pal,
                                    checked ? loc(uiCtx, "開啟雙設備連線", "开启双设备连接", "Enable Dual Connection")
                                            : loc(uiCtx, "關閉雙設備連線", "关闭双设备连接", "Disable Dual Connection"),
                                    loc(uiCtx,
                                            "開關雙設備連線後耳機將即刻重啟並可能進入藍牙配對模式，請在系統藍牙頁面重新連線，是否繼續？",
                                            "开关双设备连接后耳机将即刻重启并可能进入蓝牙配对模式，请在系统蓝牙页面重新连接，是否继续？",
                                            "Toggling dual connection restarts the headset and may enter pairing mode. Continue?"),
                                    loc(uiCtx, "確定", "确定", "Continue"),
                                    false, applyAction, rebuild);
                        } else {
                            applyAction.run();
                        }
                    });
            finalizeCard(card, uiCtx);
            body.addView(card);
            addGroupFooter(body, uiCtx, pal, mpMutexHd
                    ? loc(uiCtx,
                            "開啟時可同時連接兩台設備，但受藍牙頻寬限制高清音訊編碼（LDAC / LHDC）將無法使用；切換後耳機將重啟或重連。",
                            "开启时可同时连接两台设备，但受蓝牙带宽限制高清音频编码（LDAC / LHDC）将无法使用；切换后耳机将重启或重连。",
                            "Connects two devices simultaneously; LDAC/LHDC is unavailable while enabled.")
                    : loc(uiCtx,
                            "開啟後可同時連接兩台設備；切換後耳機將短暫重連或重啟以生效。",
                            "开启后可同时连接两台设备；切换后耳机将短暂重连或重启以生效。",
                            "Connects two devices simultaneously; briefly reconnects or restarts to apply."));
        }

        // 4) Pairing Records (0xAD / 0xAE / 0xAF / 0xB0)
        if (st != null && st.multipointDevices != null && !st.multipointDevices.trim().isEmpty()) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "已配對設備記錄", "已配对设备记录", "Pairing Records"));
            LinearLayout card = createCard(uiCtx, pal);
            String[] recs = st.multipointDevices.split(";");
            boolean div = false;
            for (String rec : recs) {
                String[] parts = rec.split("~", -1);
                if (parts.length < 3) continue;
                final String rMac = parts[0].trim();
                final String rName = parts[1].trim().isEmpty() ? rMac : parts[1].trim();
                final boolean rConn = "1".equals(parts[2].trim());
                if (rMac.isEmpty()) continue;
                addActionRow(card, uiCtx, pal,
                        rName,
                        rConn ? loc(uiCtx, "已連線 · 點擊管理", "已连接 · 点击管理", "Connected · Tap to manage")
                                : loc(uiCtx, "未連線 · 點擊管理", "未连接 · 点击管理", "Disconnected · Tap to manage"),
                        div, () -> showPairingRecordSheet(uiCtx, cmdCtx, pal, mac, rMac, rName, rConn, cb));
                div = true;
            }
            if (card.getChildCount() > 0) body.addView(card);
        }

        // 5) Re-enter Pairing Mode (0xCF)
        if (st != null && st.supportsRepair) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "配對操作", "配对操作", "Pairing Actions"));
            LinearLayout card = createCard(uiCtx, pal);
            addActionRow(card, uiCtx, pal,
                    loc(uiCtx, "重新進入配對模式", "重新进入配对模式", "Enter Pairing Mode"),
                    loc(uiCtx, "將斷開目前連線以便連接新裝置", "将断开当前连接以便连接新设备", "Disconnects to pair a new device"),
                    false, () -> showConfirmSheet(
                            uiCtx, pal,
                            loc(uiCtx, "重新進入配對模式", "重新进入配对模式", "Enter Pairing Mode"),
                            loc(uiCtx, "確定讓耳機斷開並進入配對模式嗎？", "确定让耳机断开并进入配对模式吗？", "Disconnect headset and enter pairing mode?"),
                            loc(uiCtx, "確定", "确定", "Confirm"),
                            false,
                            () -> {
                                ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_ENTER_PAIRING, mac, 0, 0, false, false);
                                if (cb != null) cb.onUpdated();
                                popStagePage(stage);
                            }));
            body.addView(card);
        }
    }

    private static void showPairingRecordSheet(
            Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            String hostMac, String targetMac, String name, boolean connected, OnStateDispatched cb) {
        String[] opts = connected
                ? new String[]{loc(uiCtx, "斷開連線", "断开连接", "Disconnect"), loc(uiCtx, "刪除記錄", "删除记录", "Delete Record")}
                : new String[]{loc(uiCtx, "立即連線", "立即连接", "Connect"), loc(uiCtx, "刪除記錄", "删除记录", "Delete Record")};
        boolean[] destr = new boolean[]{false, true};
        showActionListSheet(uiCtx, pal, name + " (" + targetMac + ")", opts, destr, which -> {
            int action = (which == 1) ? EdifierProtocol.MP_ACTION_DELETE
                    : (connected ? EdifierProtocol.MP_ACTION_DISCONNECT : EdifierProtocol.MP_ACTION_CONNECT);
            ConfigStore.sendMultipointActionBroadcast(cmdCtx, hostMac, targetMac, action);
            if (cb != null) cb.onUpdated();
        });
    }

    // ==================== Sheet 4: 电源与设备 ====================

    public static void showPowerAndSystemSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                               OnStateDispatched cb) {
        showPowerAndSystemSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), HostStage.fromContext(uiCtx), cb);
    }

    public static void showPowerAndSystemSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                               HostStage stage, OnStateDispatched cb) {
        showPowerAndSystemSheet(uiCtx, cmdCtx, pal, ConfigStore.readGlobalState(cmdCtx), stage, cb);
    }

    public static void showPowerAndSystemSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                               ConfigStore.HeadsetState initialSt, OnStateDispatched cb) {
        showPowerAndSystemSheet(uiCtx, cmdCtx, pal, initialSt, HostStage.fromContext(uiCtx), cb);
    }

    public static void showPowerAndSystemSheet(Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
                                               ConfigStore.HeadsetState initialSt, HostStage stage, OnStateDispatched cb) {
        LinearLayout body = createPageContainer(uiCtx);
        final Runnable[] rebuildRef = new Runnable[1];
        rebuildRef[0] = () -> {
            ConfigStore.HeadsetState st = ConfigStore.readGlobalState(cmdCtx);
            if (!st.connected && initialSt != null) st = initialSt;
            populatePowerBody(body, uiCtx, cmdCtx, pal, st, stage, cb, rebuildRef[0]);
        };
        rebuildRef[0].run();
        pushStagePage(stage, uiCtx, pal, loc(uiCtx, "電源與裝置", "电源与设备", "Power & Device"), body, rebuildRef[0]);
    }

    private static void populatePowerBody(
            LinearLayout body, Context uiCtx, Context cmdCtx, CouiBottomSheet.Palette pal,
            ConfigStore.HeadsetState st, HostStage stage, OnStateDispatched cb, Runnable rebuild) {
        body.removeAllViews();
        final String mac = st != null ? st.mac : "";

        // Unified COUI-Kit Power Management Group (dropdown timer + idle switch)
        if (st != null && (st.supportsAutoPowerOff || st.supportsNoAudioAutoOff)) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "電源管理", "电源管理", "Power Management"));
            LinearLayout card = createCard(uiCtx, pal);
            boolean pDiv = false;

            if (st.supportsAutoPowerOff) {
                int[] mins = new int[]{0, 15, 30, 60, 120, 180};
                String[] labels = new String[]{
                        loc(uiCtx, "關閉", "关闭", "Off"),
                        loc(uiCtx, "15 分鐘", "15 分钟", "15 min"),
                        loc(uiCtx, "30 分鐘", "30 分钟", "30 min"),
                        loc(uiCtx, "1 小時", "1 小时", "1 hour"),
                        loc(uiCtx, "2 小時", "2 小时", "2 hours"),
                        loc(uiCtx, "3 小時", "3 小时", "3 hours")
                };
                int activeIdx = 0;
                for (int i = 0; i < mins.length; i++) {
                    if (st.autoPowerOffMinutes == mins[i]) {
                        activeIdx = i;
                        break;
                    }
                }
                final int checkedTimer = activeIdx;
                addDropdownSelectorRow(card, uiCtx, pal,
                        loc(uiCtx, "定時關機", "定时关机", "Auto Power Off"),
                        null, labels[activeIdx], pDiv, anchor ->
                                CouiBottomSheet.showPopupMenu(uiCtx, anchor, pal,
                                        loc(uiCtx, "請選擇定時關機", "请选择定时关机", "Select Auto Power Off"),
                                        labels, checkedTimer, false, idx -> {
                                            hapticTap(anchor);
                                            pauseRefreshBriefly(450L);
                                            ConfigStore.sendIntCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_AUTO_POWER_OFF, mac, mins[idx]);
                                            if (cb != null) cb.onUpdated();
                                            MAIN_HANDLER.postDelayed(rebuild, 150L);
                                        }));
                pDiv = true;
            }

            if (st.supportsNoAudioAutoOff) {
                addSwitchRow(card, uiCtx, pal,
                        loc(uiCtx, "無音源自動關機", "无音源自动关机", "Auto Off Without Audio"),
                        loc(uiCtx, "長時間未播放媒體時自動省電關機", "长时间未播放媒体时自动省电关机", "Power off when idle"),
                        st.noAudioAutoOff, pDiv, checked -> {
                            pauseRefreshBriefly(500L);
                            ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_SET_NO_AUDIO_AUTO_OFF, mac, 0, 0, false, checked);
                            if (cb != null) cb.onUpdated();
                        });
            }
            finalizeCard(card, uiCtx);
            body.addView(card);
        }

        // Clean horizontal COUI-Kit Key-Value Device Info card
        addSectionHeader(body, uiCtx, pal, loc(uiCtx, "裝置資訊", "设备信息", "Device Info"));
        LinearLayout infoCard = createCard(uiCtx, pal);
        String protoStr = "Edifier V" + (st != null ? st.protocolVersion : 2)
                + (st != null && st.xorMask != 0 ? " (XOR 0xA5)" : " (Plain)");
        addKeyValueRow(infoCard, uiCtx, pal,
                loc(uiCtx, "協定版本", "协议版本", "Protocol"), protoStr, false);
        if (st != null && !st.firmwareVersion.isEmpty()) {
            addKeyValueRow(infoCard, uiCtx, pal,
                    loc(uiCtx, "韌體版本", "固件版本", "Firmware Version"), st.firmwareVersion, true);
        }
        addKeyValueRow(infoCard, uiCtx, pal,
                loc(uiCtx, "內建產品庫", "内置产品库", "Bundled Catalog"),
                EdifierModelImageManager.getCatalogCount(uiCtx) + loc(uiCtx, " 款機型 / ", " 款机型 / ", " models / ")
                        + EdifierModelImageManager.getSeriesCount() + loc(uiCtx, " 系列", " 系列", " series"),
                true);
        finalizeCard(infoCard, uiCtx);
        body.addView(infoCard);

        boolean isOverEar = st != null && EdifierDeviceDetector.isEdifierOverEarModel(st.effectiveModelName());
        if (st != null && st.supportsShutdown && !isOverEar) {
            addSectionHeader(body, uiCtx, pal, loc(uiCtx, "電源控制", "电源控制", "Power Control"));
            LinearLayout pCard = createCard(uiCtx, pal);
            addActionRow(pCard, uiCtx, pal,
                    loc(uiCtx, "立即關閉耳機電源", "立即关闭耳机电源", "Power Off Headset"),
                    loc(uiCtx, "發送關機指令 (0xEC 0xCE)", "发送关机指令 (0xEC 0xCE)", "Send shutdown command"),
                    false, () -> showConfirmSheet(
                            uiCtx, pal,
                            loc(uiCtx, "關閉耳機電源", "关闭耳机电源", "Power Off Headset"),
                            loc(uiCtx, "確定要將耳機關機嗎？", "确定要将耳机关机吗？", "Turn off headset now?"),
                            loc(uiCtx, "關機", "关机", "Power Off"),
                            true,
                            () -> {
                                ConfigStore.sendCommandBroadcast(cmdCtx, ConfigStore.CMD_POWER_OFF, mac, 0, 0, false, false);
                                if (cb != null) cb.onUpdated();
                                popStagePage(stage);
                            }));
            finalizeCard(pCard, uiCtx);
            body.addView(pCard);
        }
    }

    // ==================== Same-Layer Living Flow Stage Navigation ====================

    public static boolean hasActiveStage(Context ctx) {
        HostStage st = HostStage.fromContext(ctx);
        if (st == null || st.container == null) return false;
        synchronized (STAGE_STATES) {
            StageState ss = STAGE_STATES.get(st.container);
            return ss != null && !ss.stack.isEmpty();
        }
    }

    public static void resetHostStage(HostStage stage) {
        if (stage == null || stage.container == null) return;
        StageState ss;
        synchronized (STAGE_STATES) {
            ss = STAGE_STATES.remove(stage.container);
        }
        if (ss != null) {
            for (PageRef r : ss.stack) {
                unregisterBackCallback(stage, r);
                stage.container.removeView(r.pageView);
            }
        }
        if (stage.level1Content != null) {
            stage.level1Content.setVisibility(View.VISIBLE);
            stage.level1Content.setTranslationX(0f);
            stage.level1Content.setAlpha(1f);
        }
    }

    public static boolean popStagePage(HostStage stage) {
        if (stage == null || stage.container == null) return false;
        final PageRef popped;
        final View underView;
        synchronized (STAGE_STATES) {
            StageState ss = STAGE_STATES.get(stage.container);
            if (ss == null || ss.stack.isEmpty()) return false;
            popped = ss.stack.remove(ss.stack.size() - 1);
            underView = ss.stack.isEmpty()
                    ? stage.level1Content
                    : ss.stack.get(ss.stack.size() - 1).pageView;
        }
        unregisterBackCallback(stage, popped);
        if (underView != null) {
            underView.setVisibility(View.VISIBLE);
            underView.animate().alpha(1f).translationX(0f).setDuration(220L).setInterpolator(POP_EASE).start();
        }
        float w = Math.max(stage.container.getWidth(), dp(stage.container.getContext(), 360));
        popped.pageView.animate()
                .translationX(w)
                .setDuration(240L)
                .setInterpolator(POP_EASE)
                .withEndAction(() -> stage.container.removeView(popped.pageView))
                .start();
        return true;
    }

    private static void pushStagePage(HostStage stage, Context uiCtx, CouiBottomSheet.Palette pal,
                                      String title, LinearLayout body, Runnable rebuilder) {
        if (stage == null || stage.container == null) return;
        float d = uiCtx.getResources().getDisplayMetrics().density;
        boolean embedded = stage.embeddedPanel;

        ProgressiveBlurFrameLayout root = new ProgressiveBlurFrameLayout(uiCtx);
        root.setClickable(true);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);

        int pageBg = pal.dark ? 0xFF000000 : 0xFFF0F1F2;
        if (embedded) {
            root.setBackgroundColor(pal.dark ? 0xFF0D0D0F : 0xFFF0F1F2);
            final int topRadiusPx = Math.round(28f * d);
            root.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    int w = view.getWidth();
                    int h = view.getHeight();
                    if (w > 0 && h > 0) {
                        outline.setRoundRect(0, 0, w, h + topRadiusPx, topRadiusPx);
                    }
                }
            });
            root.setClipToOutline(true);
        } else {
            root.setBackgroundColor(pageBg);
        }
        root.setClipChildren(false);
        root.setClipToPadding(false);

        int statusInset = embedded ? 0 : resolveStatusBarFallbackPx(uiCtx);
        int headerPadH = Math.round(16f * d);
        int headerPadTop = statusInset + Math.round((embedded ? 12f : 12f) * d);
        int headerPadBot = Math.round((embedded ? 8f : 10f) * d);
        int btnSize = Math.round(40f * d);
        int headerHeightPx = headerPadTop + btnSize + headerPadBot;
        int blurExtraPx = Math.round((embedded ? 8f : 22f) * d);

        CouiBounceScrollView scrollView = new CouiBounceScrollView(uiCtx);
        scrollView.setDisallowParentOnDown(embedded);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);
        int scrollPadH = Math.round(16f * d);
        int navBottomFallback = embedded ? Math.round(28f * d) : (resolveNavBarFallbackPx(uiCtx) + Math.round(28f * d));
        scrollView.setPadding(scrollPadH, headerHeightPx + Math.round((embedded ? 8f : 4f) * d), scrollPadH, navBottomFallback);
        scrollView.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TopGradientBlurView topBlur = new TopGradientBlurView(uiCtx);
        topBlur.setClickable(false);
        topBlur.setFocusable(false);
        topBlur.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        topBlur.setStatusBarTopPx(statusInset);
        if (embedded) {
            topBlur.setDynamicBackdrop(true);
        } else {
            topBlur.setSurfaceColor(pageBg);
        }

        FrameLayout contentContainer = embedded
                ? new TopFadeContentLayout(uiCtx, topBlur)
                : new FrameLayout(uiCtx);
        contentContainer.addView(scrollView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(contentContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(topBlur, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, headerHeightPx + blurExtraPx, Gravity.TOP));
        topBlur.setOutlineProvider(null);
        topBlur.setTranslationZ(4f * d);

        root.bindProgressiveBlur(contentContainer, topBlur);
        scrollView.getViewTreeObserver().addOnScrollChangedListener(topBlur::notifyTargetInvalidated);
        scrollView.setOnOverscrollListener(translationY -> topBlur.notifyTargetInvalidated());

        LinearLayout headerWrap = new LinearLayout(uiCtx);
        headerWrap.setOutlineProvider(null);
        headerWrap.setTranslationZ(12f * d);
        headerWrap.setOrientation(LinearLayout.HORIZONTAL);
        headerWrap.setGravity(Gravity.CENTER_VERTICAL);
        headerWrap.setClipChildren(false);
        headerWrap.setClipToPadding(false);
        headerWrap.setPadding(headerPadH, headerPadTop, Math.round(20f * d), headerPadBot);

        FloatingBackButtonView backBtn = new FloatingBackButtonView(uiCtx, pal, embedded);
        backBtn.setOnClickListener(v -> popStagePage(stage));
        headerWrap.addView(backBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

        TextView tvTitle = new TextView(uiCtx);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvTitle.setTextColor(pal.textPrimary);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMarginStart(Math.round(12f * d));
        headerWrap.addView(tvTitle, titleLp);

        root.addView(headerWrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        if (!embedded) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                int top = Build.VERSION.SDK_INT >= 30
                        ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()).top
                        : insets.getSystemWindowInsetTop();
                int bottom = Build.VERSION.SDK_INT >= 30
                        ? insets.getInsets(WindowInsets.Type.systemBars()).bottom
                        : insets.getSystemWindowInsetBottom();
                int actualTop = top > 0 ? top : statusInset;
                int newHeaderTopPad = actualTop + Math.round(14f * d);
                int newHeaderH = newHeaderTopPad + btnSize + headerPadBot;
                headerWrap.setPadding(headerPadH, newHeaderTopPad, Math.round(20f * d), headerPadBot);
                scrollView.setPadding(scrollPadH, newHeaderH + Math.round(4f * d), scrollPadH, bottom + Math.round(28f * d));
                topBlur.setStatusBarTopPx(actualTop);
                ViewGroup.LayoutParams blurLp = topBlur.getLayoutParams();
                if (blurLp != null && blurLp.height != newHeaderH + blurExtraPx) {
                    blurLp.height = newHeaderH + blurExtraPx;
                    topBlur.setLayoutParams(blurLp);
                }
                topBlur.notifyTargetInvalidated();
                return insets;
            });
        }

        root.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                popStagePage(stage);
                return true;
            }
            return false;
        });

        final View underView;
        final PageRef ref = new PageRef(root, rebuilder);
        synchronized (STAGE_STATES) {
            StageState ss = STAGE_STATES.get(stage.container);
            if (ss == null) {
                ss = new StageState();
                STAGE_STATES.put(stage.container, ss);
            }
            underView = ss.stack.isEmpty()
                    ? stage.level1Content
                    : ss.stack.get(ss.stack.size() - 1).pageView;
            ss.stack.add(ref);
        }
        registerBackCallback(stage, ref);

        if (rebuilder != null) {
            final android.view.ViewTreeObserver.OnWindowFocusChangeListener focusListener = hasFocus -> {
                if (!hasFocus || !root.isAttachedToWindow()) return;
                boolean isTop = false;
                synchronized (STAGE_STATES) {
                    StageState ss = STAGE_STATES.get(stage.container);
                    if (ss != null && !ss.stack.isEmpty() && ss.stack.get(ss.stack.size() - 1) == ref) {
                        isTop = true;
                    }
                }
                if (isTop) {
                    MAIN_HANDLER.post(rebuilder);
                    MAIN_HANDLER.postDelayed(rebuilder, 260L);
                }
            };
            root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                    try {
                        v.getViewTreeObserver().addOnWindowFocusChangeListener(focusListener);
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    try {
                        v.getViewTreeObserver().removeOnWindowFocusChangeListener(focusListener);
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        stage.container.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        float w = Math.max(stage.container.getWidth(), dp(uiCtx, 360));
        if (underView != null) {
            underView.animate().translationX(-w * 0.14f).alpha(0.6f).setDuration(260L).setInterpolator(PUSH_EASE).start();
        }
        root.setTranslationX(w);
        root.animate()
                .translationX(0f)
                .setDuration(280L)
                .setInterpolator(PUSH_EASE)
                .start();
    }

    private static void registerBackCallback(HostStage stage, PageRef ref) {
        if (Build.VERSION.SDK_INT < 33 || stage == null || ref == null) return;
        try {
            OnBackInvokedDispatcher disp = null;
            if (stage.hostDialog != null) {
                disp = stage.hostDialog.getOnBackInvokedDispatcher();
            } else if (stage.hostActivity != null) {
                disp = stage.hostActivity.getOnBackInvokedDispatcher();
            }
            if (disp != null) {
                OnBackInvokedCallback cb = () -> popStagePage(stage);
                disp.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT + 1, cb);
                ref.backCallback = cb;
            }
        } catch (Throwable ignored) {
        }
    }

    private static void unregisterBackCallback(HostStage stage, PageRef ref) {
        if (Build.VERSION.SDK_INT < 33 || stage == null || ref == null || ref.backCallback == null) return;
        try {
            OnBackInvokedDispatcher disp = null;
            if (stage.hostDialog != null) {
                disp = stage.hostDialog.getOnBackInvokedDispatcher();
            } else if (stage.hostActivity != null) {
                disp = stage.hostActivity.getOnBackInvokedDispatcher();
            }
            if (disp != null) {
                disp.unregisterOnBackInvokedCallback((OnBackInvokedCallback) ref.backCallback);
            }
        } catch (Throwable ignored) {
        }
        ref.backCallback = null;
    }

    // ==================== Living Flow UI Builders ====================

    private static LinearLayout createPageContainer(Context ctx) {
        LinearLayout ll = new LinearLayout(ctx);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding(0, dp(ctx, 2), 0, dp(ctx, 28));
        return ll;
    }

    private static void addSectionHeader(LinearLayout parent, Context ctx, CouiBottomSheet.Palette pal, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(pal.textSecondary);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // Combined with 16dp scroll padding -> exact COUI-Kit 32dp inset
        lp.setMargins(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 8));
        parent.addView(tv, lp);
    }

    private static void addGroupFooter(LinearLayout parent, Context ctx, CouiBottomSheet.Palette pal, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        tv.setTextColor(pal.textSecondary);
        tv.setLineSpacing(dp(ctx, 2), 1.0f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 4));
        parent.addView(tv, lp);
    }

    private static LinearLayout createCard(Context ctx, CouiBottomSheet.Palette pal) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable gd = new GradientDrawable();
        // Exact COUI-Kit CouiPageDefaults.shape = CouiShape(24.dp, 3f), borderless surface
        gd.setCornerRadius(dp(ctx, 24));
        gd.setColor(pal.cardBg);
        card.setBackground(gd);
        card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        card.setClipToOutline(true);
        try {
            ColorOsLivingFlowEngine.applySmoothCard(card, 24f, 3.0f, pal.dark, false);
        } catch (Throwable ignored) {
        }
        return card;
    }

    /**
     * Applies COUI-Kit group.md rule: when a Group card has more than 1 visible row,
     * add +2dp to the first row's top padding and the last row's bottom padding so press
     * ripples extend flush into the 24dp card corners without visual seam gaps.
     */
    private static void finalizeCard(LinearLayout card, Context ctx) {
        if (card == null) return;
        int rowCount = 0;
        View firstRow = null;
        View lastRow = null;
        int hairlineMax = Math.max(2, dp(ctx, 2));
        for (int i = 0; i < card.getChildCount(); i++) {
            View child = card.getChildAt(i);
            if (child == null || child.getVisibility() == View.GONE) continue;
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            if (lp != null && lp.height > 0 && lp.height <= hairlineMax) continue;
            if (firstRow == null) firstRow = child;
            lastRow = child;
            rowCount++;
        }
        if (rowCount > 1 && firstRow != null && lastRow != null) {
            int extra = dp(ctx, 2);
            firstRow.setPadding(firstRow.getPaddingLeft(), firstRow.getPaddingTop() + extra,
                    firstRow.getPaddingRight(), firstRow.getPaddingBottom());
            firstRow.setMinimumHeight(firstRow.getMinimumHeight() + extra);
            lastRow.setPadding(lastRow.getPaddingLeft(), lastRow.getPaddingTop(),
                    lastRow.getPaddingRight(), lastRow.getPaddingBottom() + extra);
            lastRow.setMinimumHeight(lastRow.getMinimumHeight() + extra);
        }
    }

    private static LinearLayout createSheetGroupCard(Context ctx, CouiBottomSheet.Palette pal) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(dp(ctx, 20));
        gd.setColor(pal.dark ? 0x16FFFFFF : 0x0D000000);
        card.setBackground(gd);
        card.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        card.setClipToOutline(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(ctx, 16), 0, dp(ctx, 16), dp(ctx, 8));
        card.setLayoutParams(lp);
        return card;
    }

    private static void addCouiDialogHeader(LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
                                            String title, String message) {
        boolean hasTitle = title != null && !title.isEmpty();
        boolean hasMsg = message != null && !message.isEmpty();
        if (hasTitle) {
            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(title);
            tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            tvTitle.setTypeface(Build.VERSION.SDK_INT >= 28
                    ? Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 550, false)
                    : Typeface.create("sans-serif-medium", Typeface.BOLD));
            tvTitle.setTextColor(pal.textPrimary);
            tvTitle.setGravity(Gravity.CENTER_HORIZONTAL);
            tvTitle.setLineSpacing(0f, 1.15f);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.setMargins(dp(ctx, 24), dp(ctx, 24), dp(ctx, 24), dp(ctx, hasMsg ? 6 : 16));
            card.addView(tvTitle, tLp);
        }
        if (hasMsg) {
            TextView tvMsg = new TextView(ctx);
            tvMsg.setText(message);
            tvMsg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            tvMsg.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            tvMsg.setTextColor(pal.textSecondary);
            tvMsg.setGravity(Gravity.CENTER_HORIZONTAL);
            tvMsg.setLineSpacing(0f, 1.17f);
            tvMsg.post(() -> {
                if (tvMsg.getLineCount() > 1) {
                    tvMsg.setGravity(Gravity.START);
                }
            });
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.setMargins(dp(ctx, 24), hasTitle ? 0 : dp(ctx, 22), dp(ctx, 24), dp(ctx, 16));
            card.addView(tvMsg, mLp);
        }
    }

    /**
     * Builds a COUI-Kit capsule dialog button:
     * {@code buttonStyle}: 0 = Secondary (neutral translucent), 1 = Primary (accent),
     * 2 = Destructive (translucent tinted red glass material).
     */
    private static TextView buildCouiDialogButton(Context ctx, CouiBottomSheet.Palette pal,
                                                  String text, int buttonStyle) {
        final float d = ctx.getResources().getDisplayMetrics().density;
        final int bgColor;
        final int strokeColor;
        final int fgColor;
        final int rippleColor;
        if (buttonStyle == 2) {
            bgColor = pal.dark ? 0x38FF453A : 0x22EB3B2F;
            strokeColor = pal.dark ? 0x52FF6961 : 0x38EB3B2F;
            fgColor = pal.dark ? 0xFFFF6C61 : 0xFFDB382C;
            rippleColor = pal.dark ? 0x33FF6C61 : 0x24DB382C;
        } else if (buttonStyle == 1) {
            bgColor = (0xE6 << 24) | (pal.accent & 0x00FFFFFF);
            strokeColor = pal.dark ? 0x2EFFFFFF : 0x22FFFFFF;
            fgColor = pal.onAccent;
            rippleColor = 0x33FFFFFF;
        } else {
            bgColor = pal.dark ? 0x1EFFFFFF : 0x14000000;
            strokeColor = pal.dark ? 0x1AFFFFFF : 0x0C000000;
            fgColor = pal.textPrimary;
            rippleColor = pal.ripple;
        }

        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        btn.setTypeface(Build.VERSION.SDK_INT >= 28
                ? Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 550, false)
                : Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setTextColor(fgColor);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0);

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(999f * d);
        bg.setColor(bgColor);
        bg.setStroke(Math.max(1, Math.round(0.75f * d)), strokeColor);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), bg, bg));

        LivingFlowEffects.TouchFeedback.attach(btn,
                LivingFlowEffects.TouchFeedback.Profile.PRIMARY_BUTTON, pal.dark, 22f, false, true, false);
        ColorOsLivingFlowEngine.applyLuminousPillButton(
                btn, buttonStyle == 1, buttonStyle == 2 ? fgColor : pal.accent, pal.dark, false);
        return btn;
    }

    private static void addSheetSingleCloseButton(LinearLayout card, Context ctx, CouiBottomSheet.Palette pal, Dialog dialog) {
        TextView closeBtn = buildCouiDialogButton(ctx, pal, loc(ctx, "完成", "完成", "Done"), 0);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44));
        lp.setMargins(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 16));
        card.addView(closeBtn, lp);
    }

    private static void addSheetCancelApplyButtons(LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
                                                   Dialog dialog, Runnable onApply) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 16));

        TextView btnCancel = buildCouiDialogButton(ctx, pal,
                loc(ctx, "取消", "取消", "Cancel"), 0);
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, dp(ctx, 44), 1f);
        cLp.setMarginEnd(dp(ctx, 4));
        row.addView(btnCancel, cLp);

        TextView btnApply = buildCouiDialogButton(ctx, pal,
                loc(ctx, "套用", "应用", "Apply"), 1);
        btnApply.setOnClickListener(v -> {
            hapticConfirm(v);
            dialog.dismiss();
            if (onApply != null) onApply.run();
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, dp(ctx, 44), 1f);
        aLp.setMarginStart(dp(ctx, 4));
        row.addView(btnApply, aLp);
        card.addView(row, rowLp);
    }

    private static TextView buildPillButton(Context ctx, CouiBottomSheet.Palette pal,
                                            String text, int bgColor, int fgColor, int rippleColor) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        btn.setTextColor(fgColor);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(999f * ctx.getResources().getDisplayMetrics().density);
        bg.setColor(bgColor);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), bg, bg));
        return btn;
    }

    private static void addDivider(LinearLayout card, Context ctx, CouiBottomSheet.Palette pal) {
        View d = new View(ctx);
        d.setBackgroundColor(pal.divider);
        int thick = Math.max(1, Math.round(0.33f * ctx.getResources().getDisplayMetrics().density));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thick);
        lp.setMargins(dp(ctx, 16), 0, dp(ctx, 16), 0);
        card.addView(d, lp);
    }

    private static void addRadioRow(
            LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
            RadioGroupController group, int value,
            String title, String sub, boolean checked, boolean divider, Runnable onClick) {
        if (divider) addDivider(card, ctx, pal);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 48));
        row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        row.setBackground(makeRipple(pal.ripple));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTextColor(pal.textPrimary);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        texts.addView(tv);

        if (sub != null && !sub.isEmpty()) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(sub);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvSub.setTextColor(pal.textSecondary);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = dp(ctx, 2);
            texts.addView(tvSub, subLp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        CouiDonutRadioView radio = new CouiDonutRadioView(ctx, pal, checked);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(dp(ctx, 24), dp(ctx, 24));
        rLp.setMarginStart(dp(ctx, 12));
        row.addView(radio, rLp);

        if (group != null) {
            group.register(value, new RadioRowHolder(tv, radio));
        }
        row.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        card.addView(row);
    }

    private static void addDiscreteStopsSlider(
            LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
            String[] labels, int activeIdx, IntListener listener) {
        if (labels == null || labels.length == 0) return;
        final int count = labels.length;
        final int safeActive = Math.max(0, Math.min(count - 1, activeIdx));

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 16));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(loc(ctx, "模式檔位", "模式档位", "Level"));
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvTitle.setTextColor(pal.textSecondary);
        top.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView tvCur = new TextView(ctx);
        tvCur.setText(labels[safeActive]);
        tvCur.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvCur.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvCur.setTextColor(pal.accent);
        top.addView(tvCur);
        wrap.addView(top);

        final CouiPillSeekBar sb = new CouiPillSeekBar(ctx);
        sb.setCustomPalette(pal.seekbarTrack, pal.accent, 0xFFFFFFFF);
        sb.setStopCount(count);
        sb.setMax(Math.max(1, count - 1));
        sb.setProgress(safeActive);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 34));
        sbLp.topMargin = dp(ctx, 10);
        wrap.addView(sb, sbLp);

        LinearLayout labelsRow = new LinearLayout(ctx);
        labelsRow.setOrientation(LinearLayout.HORIZONTAL);
        labelsRow.setPadding(0, dp(ctx, 6), 0, 0);
        final TextView[] lbls = new TextView[count];
        for (int i = 0; i < count; i++) {
            TextView tv = new TextView(ctx);
            tv.setText(labels[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, count >= 5 ? 10.5f : 12f);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            if (i == 0) tv.setGravity(Gravity.START);
            else if (i == count - 1) tv.setGravity(Gravity.END);
            else tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(ctx, 3), 0, dp(ctx, 3));
            lbls[i] = tv;
            labelsRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        Runnable syncLabels = () -> {
            int p = Math.max(0, Math.min(count - 1, sb.getProgress()));
            tvCur.setText(labels[p]);
            for (int i = 0; i < count; i++) {
                boolean on = (i == p);
                lbls[i].setTextColor(on ? pal.textPrimary : pal.textSecondary);
                lbls[i].setTypeface(Typeface.create("sans-serif-medium", on ? Typeface.BOLD : Typeface.NORMAL));
            }
        };
        syncLabels.run();

        for (int i = 0; i < count; i++) {
            final int pos = i;
            lbls[i].setOnClickListener(v -> {
                sb.setProgress(pos);
                hapticTick(v);
                syncLabels.run();
                if (listener != null) listener.onChanged(pos);
            });
        }
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                syncLabels.run();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                syncLabels.run();
                if (listener != null) listener.onChanged(seekBar.getProgress());
            }
        });
        wrap.addView(labelsRow);
        card.addView(wrap);
    }

    private static void addSwitchRow(LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
                                     String title, String sub, boolean checked, boolean divider, BoolListener listener) {
        if (divider) addDivider(card, ctx, pal);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 48));
        row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        row.setBackground(makeRipple(pal.ripple));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(pal.textPrimary);
        texts.addView(tv);
        if (sub != null && !sub.isEmpty()) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(sub);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvSub.setTextColor(pal.textSecondary);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = dp(ctx, 2);
            texts.addView(tvSub, subLp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Exact COUI-Kit CouiSwitchDefaults: 44dp x 24dp
        final CouiToggleSwitch sw = new CouiToggleSwitch(ctx, pal, checked);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 24));
        swLp.setMarginStart(dp(ctx, 12));
        row.addView(sw, swLp);

        row.setOnClickListener(v -> {
            boolean next = !sw.isChecked();
            sw.setChecked(next, true);
            hapticSwitch(v);
            if (listener != null) listener.onChanged(next);
        });
        card.addView(row);
    }

    private static void addSliderRow(LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
                                     String title, int minVal, int maxVal, int curVal,
                                     ValueFormatter fmt, IntListener listener) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 16));

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTextColor(pal.textSecondary);
        top.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView tvVal = new TextView(ctx);
        tvVal.setText(fmt.format(curVal));
        tvVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvVal.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        tvVal.setTextColor(pal.accent);
        top.addView(tvVal);
        wrap.addView(top);

        CouiPillSeekBar sb = new CouiPillSeekBar(ctx);
        sb.setCustomPalette(pal.seekbarTrack, pal.accent, 0xFFFFFFFF);
        sb.setMax(Math.max(1, maxVal - minVal));
        int clamped = Math.max(minVal, Math.min(maxVal, curVal));
        sb.setProgress(clamped - minVal);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 34));
        sbLp.topMargin = dp(ctx, 10);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvVal.setText(fmt.format(minVal + progress));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                if (listener != null) listener.onChanged(minVal + seekBar.getProgress());
            }
        });
        wrap.addView(sb, sbLp);
        card.addView(wrap);
    }

    private interface AnchorListener { void onOpen(View anchor); }

    private static void addDropdownSelectorRow(
            LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
            String title, String sub, String currentValue, boolean divider, AnchorListener onOpen) {
        if (divider) addDivider(card, ctx, pal);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 48));
        row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        row.setBackground(makeRipple(pal.ripple));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(pal.textPrimary);
        texts.addView(tv);
        if (sub != null && !sub.isEmpty()) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(sub);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvSub.setTextColor(pal.textSecondary);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = dp(ctx, 2);
            texts.addView(tvSub, subLp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout valueWrap = new LinearLayout(ctx);
        valueWrap.setOrientation(LinearLayout.HORIZONTAL);
        valueWrap.setGravity(Gravity.CENTER_VERTICAL);
        TextView valTv = new TextView(ctx);
        valTv.setText(currentValue != null ? currentValue : "");
        valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        valTv.setTextColor(pal.textSecondary);
        valTv.setSingleLine(true);
        valTv.setEllipsize(TextUtils.TruncateAt.END);
        valTv.setMaxWidth(dp(ctx, 130));
        valueWrap.addView(valTv);

        CouiUpDownChevronView chev = new CouiUpDownChevronView(ctx, pal.textSecondary);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 24));
        cLp.setMarginStart(dp(ctx, 2));
        valueWrap.addView(chev, cLp);

        LinearLayout.LayoutParams vwLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vwLp.setMarginStart(dp(ctx, 10));
        row.addView(valueWrap, vwLp);

        row.setOnClickListener(v -> {
            hapticTap(v);
            if (onOpen != null) {
                onOpen.onOpen(valueWrap);
            }
        });
        card.addView(row);
    }

    /** COUI-Kit jump row with right-side status value + '>' chevron. */
    private static void addJumpValueRow(
            LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
            String title, String sub, String rightValue, boolean divider, Runnable onClick) {
        if (divider) addDivider(card, ctx, pal);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 48));
        row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        if (onClick != null) {
            row.setBackground(makeRipple(pal.ripple));
            row.setOnClickListener(v -> {
                hapticTap(v);
                onClick.run();
            });
        }

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(pal.textPrimary);
        texts.addView(tv);
        if (sub != null && !sub.isEmpty()) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(sub);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvSub.setTextColor(pal.textSecondary);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = dp(ctx, 2);
            texts.addView(tvSub, subLp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rightValue != null && !rightValue.isEmpty()) {
            TextView valTv = new TextView(ctx);
            valTv.setText(rightValue);
            valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            valTv.setTextColor(pal.textSecondary);
            valTv.setSingleLine(true);
            valTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vLp.setMarginStart(dp(ctx, 10));
            row.addView(valTv, vLp);
        }
        if (onClick != null) {
            CouiChevronView chev = new CouiChevronView(ctx, pal.textSecondary);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14));
            cLp.setMarginStart(dp(ctx, 6));
            row.addView(chev, cLp);
        }
        card.addView(row);
    }

    /** Exact COUI-Kit horizontal Key-Value info row (ItemTitle on left, ItemValue on right). */
    private static void addKeyValueRow(
            LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
            String title, String value, boolean divider) {
        if (divider) addDivider(card, ctx, pal);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 48));
        row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tvTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tvTitle.setTextColor(pal.textPrimary);
        row.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvVal = new TextView(ctx);
        tvVal.setText(value != null ? value : "");
        tvVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tvVal.setTextColor(pal.textSecondary);
        tvVal.setSingleLine(true);
        tvVal.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.setMarginStart(dp(ctx, 12));
        row.addView(tvVal, vLp);

        card.addView(row);
    }

    /**
     * Exact native ColorOS 17 / COUI-Kit {@code coui_pop_up_next.xml} vector geometry
     * ({@code viewportWidth=14, viewportHeight=24, strokeWidth=1.4, lineCap=ROUND}).
     */
    private static final class CouiUpDownChevronView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        CouiUpDownChevronView(Context ctx, int color) {
            super(ctx);
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float scale = Math.min(w / 14f, h / 24f);
            float ox = (w - 14f * scale) * 0.5f;
            float oy = (h - 24f * scale) * 0.5f;
            paint.setStrokeWidth(1.4f * scale);

            path.reset();
            path.moveTo(ox + 4.199f * scale, oy + 10.0f * scale);
            path.lineTo(ox + 8.328f * scale, oy + 5.413f * scale);
            path.cubicTo(
                    ox + 8.526f * scale, oy + 5.192f * scale,
                    ox + 8.872f * scale, oy + 5.192f * scale,
                    ox + 9.071f * scale, oy + 5.413f * scale);
            path.lineTo(ox + 13.199f * scale, oy + 10.0f * scale);

            path.moveTo(ox + 13.199f * scale, oy + 14.0f * scale);
            path.lineTo(ox + 9.071f * scale, oy + 18.587f * scale);
            path.cubicTo(
                    ox + 8.872f * scale, oy + 18.808f * scale,
                    ox + 8.526f * scale, oy + 18.808f * scale,
                    ox + 8.328f * scale, oy + 18.587f * scale);
            path.lineTo(ox + 4.199f * scale, oy + 14.0f * scale);
            canvas.drawPath(path, paint);
        }
    }

    private static void addActionRow(LinearLayout card, Context ctx, CouiBottomSheet.Palette pal,
                                     String title, String sub, boolean divider, Runnable onClick) {
        if (divider) addDivider(card, ctx, pal);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ctx, 48));
        row.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
        if (onClick != null) {
            row.setBackground(makeRipple(pal.ripple));
            row.setOnClickListener(v -> {
                hapticTap(v);
                onClick.run();
            });
        }

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setTextColor(pal.textPrimary);
        texts.addView(tv);
        if (sub != null && !sub.isEmpty()) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(sub);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            tvSub.setTextColor(pal.textSecondary);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = dp(ctx, 2);
            texts.addView(tvSub, subLp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (onClick != null) {
            CouiChevronView chev = new CouiChevronView(ctx, pal.textSecondary);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(dp(ctx, 14), dp(ctx, 14));
            cLp.setMarginStart(dp(ctx, 8));
            row.addView(chev, cLp);
        }
        card.addView(row);
    }

    private static void addInfoRow(LinearLayout body, Context ctx, CouiBottomSheet.Palette pal, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTextColor(pal.textSecondary);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(ctx, 16), dp(ctx, 24), dp(ctx, 16), dp(ctx, 24));
        body.addView(tv);
    }

    // ==================== Drawn Living Flow Components ====================

    private static final class TopFadeContentLayout extends FrameLayout {
        private final TopGradientBlurView blurView;
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lastMaskH = -1;

        TopFadeContentLayout(Context ctx, TopGradientBlurView blurView) {
            super(ctx);
            this.blurView = blurView;
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            setWillNotDraw(false);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            int fadeH = blurView != null ? Math.max(0, blurView.getHeight()) : 0;
            int w = getWidth();
            int h = getHeight();
            if (fadeH <= 0 || w <= 0 || h <= 0) {
                super.dispatchDraw(canvas);
                return;
            }
            int save = canvas.saveLayer(0f, 0f, w, h, null);
            super.dispatchDraw(canvas);
            if (fadeH != lastMaskH) {
                lastMaskH = fadeH;
                maskPaint.setShader(new LinearGradient(
                        0f, 0f, 0f, fadeH,
                        new int[]{0x00000000, 0xFF000000},
                        new float[]{0.35f, 1.0f},
                        Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0f, 0f, w, fadeH, maskPaint);
            canvas.restoreToCount(save);
        }
    }

    private static final class FloatingBackButtonView extends FrameLayout {
        private final float d;
        private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrowPath = new Path();

        FloatingBackButtonView(Context ctx, CouiBottomSheet.Palette pal, boolean embedded) {
            super(ctx);
            this.d = ctx.getResources().getDisplayMetrics().density;
            setWillNotDraw(false);
            setClickable(true);
            setFocusable(true);
            try {
                ColorOsLivingFlowEngine.applyGlassSurface(
                        this,
                        embedded
                                ? ColorOsLivingFlowEngine.GlassPreset.EMBEDDED_TOP_CIRCLE
                                : ColorOsLivingFlowEngine.GlassPreset.TOP_BAR_CIRCLE,
                        pal.dark, 21f, true, false);
            } catch (Throwable ignored) {
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(pal.dark ? 0x26FFFFFF : 0x14000000);
                setBackground(bg);
            }
            arrowPaint.setStyle(Paint.Style.STROKE);
            arrowPaint.setStrokeCap(Paint.Cap.ROUND);
            arrowPaint.setStrokeJoin(Paint.Join.ROUND);
            arrowPaint.setStrokeWidth(2.0f * d);
            arrowPaint.setColor(pal.textPrimary);
            try {
                LivingFlowEffects.TouchFeedback.attach(
                        this, LivingFlowEffects.TouchFeedback.Profile.GLASS_CIRCLE,
                        pal.dark, 21f, true, false, true);
            } catch (Throwable ignored) {
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float cx = w * 0.5f;
            float cy = h * 0.5f;
            float arm = 7.2f * d;
            float head = 5.4f * d;
            arrowPath.reset();
            arrowPath.moveTo(cx + arm, cy);
            arrowPath.lineTo(cx - arm, cy);
            arrowPath.moveTo(cx - arm + head, cy - head);
            arrowPath.lineTo(cx - arm, cy);
            arrowPath.lineTo(cx - arm + head, cy + head);
            canvas.drawPath(arrowPath, arrowPaint);
        }
    }

    /**
     * Exact COUI-Kit RadioButton geometry ({@code RadioButton.kt}, 24dp baseline):
     * - Unselected: 9.2u outline ring, 1.3u stroke
     * - Selected: 10.0u solid accent circle + 6.0u crisp white center dot
     */
    private static final class CouiDonutRadioView extends View {
        private static final PathInterpolator SELECT_EASE = new PathInterpolator(0.30f, 0f, 0.10f, 1f);
        private static final PathInterpolator DESELECT_EASE = new PathInterpolator(0.33f, 0f, 0.67f, 1f);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int unselectedColor;
        private final int selectedColor;
        private boolean checked;
        private float progress; // 0 = unselected, 1 = selected
        private ValueAnimator anim;

        CouiDonutRadioView(Context ctx, CouiBottomSheet.Palette pal, boolean checked) {
            super(ctx);
            this.checked = checked;
            this.progress = checked ? 1f : 0f;
            this.selectedColor = pal.accent;
            this.unselectedColor = pal.unselectedRing;
            ringPaint.setStyle(Paint.Style.STROKE);
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(selectedColor);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(0xFFFFFFFF);
        }

        void setChecked(boolean target) {
            if (this.checked == target) return;
            this.checked = target;
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(progress, target ? 1f : 0f);
            anim.setDuration(240L);
            anim.setInterpolator(target ? SELECT_EASE : DESELECT_EASE);
            anim.addUpdateListener(a -> {
                progress = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float minDim = Math.min(getWidth(), getHeight());
            if (minDim <= 0f) return;
            float unit = minDim / 24f;
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float pulse = (progress > 0.01f && progress < 0.99f)
                    ? (1f + 0.08f * (float) Math.sin(progress * Math.PI))
                    : 1f;

            if (progress < 0.99f) {
                ringPaint.setColor(unselectedColor);
                ringPaint.setAlpha(Math.round(Color.alpha(unselectedColor) * (1f - progress)));
                ringPaint.setStrokeWidth(1.3f * unit * pulse);
                canvas.drawCircle(cx, cy, 9.2f * unit * pulse, ringPaint);
            }
            if (progress > 0.01f) {
                fillPaint.setAlpha(Math.round(255f * progress));
                canvas.drawCircle(cx, cy, 10.0f * unit * pulse, fillPaint);
                dotPaint.setAlpha(Math.round(255f * progress));
                canvas.drawCircle(cx, cy, 6.0f * unit * progress, dotPaint);
            }
        }
    }

    private static final class CouiChevronView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        CouiChevronView(Context ctx, int color) {
            super(ctx);
            float d = ctx.getResources().getDisplayMetrics().density;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(1.6f * d);
            paint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            path.reset();
            path.moveTo(w * 0.35f, h * 0.25f);
            path.lineTo(w * 0.65f, h * 0.50f);
            path.lineTo(w * 0.35f, h * 0.75f);
            canvas.drawPath(path, paint);
        }
    }

    /** Exact COUI-Kit Switch geometry ({@code Switch.kt}, 44dp x 24dp, 18dp thumb, 3dp inset). */
    private static final class CouiToggleSwitch extends View {
        private static final PathInterpolator EASE = new PathInterpolator(0.22f, 1.08f, 0.36f, 1.0f);
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final int offTrackColor;
        private final int onTrackColor;
        private boolean checked;
        private float frac;
        private ValueAnimator anim;

        CouiToggleSwitch(Context ctx, CouiBottomSheet.Palette pal, boolean initialChecked) {
            super(ctx);
            this.checked = initialChecked;
            this.frac = initialChecked ? 1f : 0f;
            this.onTrackColor = pal.accent;
            this.offTrackColor = pal.dark ? 0x40FFFFFF : 0x29000000;
            thumbPaint.setColor(0xFFFFFFFF);
            thumbPaint.setStyle(Paint.Style.FILL);
            trackPaint.setStyle(Paint.Style.FILL);
        }

        boolean isChecked() {
            return checked;
        }

        void setChecked(boolean target, boolean animate) {
            if (this.checked == target) return;
            this.checked = target;
            float end = target ? 1f : 0f;
            if (anim != null) anim.cancel();
            if (!animate) {
                frac = end;
                invalidate();
                return;
            }
            anim = ValueAnimator.ofFloat(frac, end);
            anim.setDuration(240L);
            anim.setInterpolator(EASE);
            anim.addUpdateListener(a -> {
                frac = (Float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float r = h * 0.5f;
            trackPaint.setColor(lerpArgb(offTrackColor, onTrackColor, frac));
            trackRect.set(0f, 0f, w, h);
            canvas.drawRoundRect(trackRect, r, r, trackPaint);

            float pad = h * (3f / 24f);
            float thumbR = r - pad;
            float cx = r + (w - 2f * r) * frac;
            canvas.drawCircle(cx, r, thumbR, thumbPaint);
        }

        private static int lerpArgb(int a, int b, float t) {
            float ct = Math.max(0f, Math.min(1f, t));
            return Color.argb(
                    Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * ct),
                    Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * ct),
                    Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * ct),
                    Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * ct));
        }
    }

    // ==================== Custom Living Flow Views for 发烧友 Parametric EQ ====================

    private static final class VerticalGainFader extends View {
        private final CouiBottomSheet.Palette pal;
        private final float minVal;
        private final float maxVal;
        private final float step;
        private float value;
        private boolean dragging;
        private final FloatListener listener;
        private final Paint upperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint lowerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float d;

        VerticalGainFader(Context ctx, CouiBottomSheet.Palette pal,
                          float minVal, float maxVal, float step, float initial, FloatListener listener) {
            super(ctx);
            this.pal = pal;
            this.minVal = minVal;
            this.maxVal = maxVal;
            this.step = step > 0f ? step : 1f;
            this.value = Math.max(minVal, Math.min(maxVal, initial));
            this.listener = listener;
            this.d = ctx.getResources().getDisplayMetrics().density;

            upperPaint.setStyle(Paint.Style.STROKE);
            upperPaint.setStrokeCap(Paint.Cap.ROUND);
            upperPaint.setStrokeWidth(2.4f * d);
            upperPaint.setColor(pal.dark ? 0xFF38383E : 0xFFE6E7EC);

            lowerPaint.setStyle(Paint.Style.STROKE);
            lowerPaint.setStrokeCap(Paint.Cap.ROUND);
            lowerPaint.setStrokeWidth(2.6f * d);

            tickPaint.setColor(pal.dark ? 0x33FFFFFF : 0x22000000);
            tickPaint.setStrokeWidth(1.2f * d);

            thumbFillPaint.setStyle(Paint.Style.FILL);
            thumbFillPaint.setColor(Color.alpha(pal.cardBg) >= 0xF0 ? pal.cardBg : (pal.dark ? 0xFF1E1E22 : 0xFFFFFFFF));

            thumbRingPaint.setStyle(Paint.Style.STROKE);
            thumbRingPaint.setStrokeWidth(2.8f * d);

            textPaint.setTextSize(11.5f * d);
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            textPaint.setTextAlign(Paint.Align.RIGHT);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float top = 16f * d;
            float bot = h - 16f * d;
            float span = Math.max(1f, bot - top);
            float trackX = w * 0.64f;
            float thumbR = 7.8f * d;

            for (int i = 0; i <= 12; i++) {
                float ty = top + (span * i) / 12f;
                float tickLen = (i % 3 == 0) ? 10f * d : 5.5f * d;
                c.drawLine(trackX - tickLen - 7f * d, ty, trackX - 7f * d, ty, tickPaint);
            }

            float frac = (value - minVal) / Math.max(0.01f, maxVal - minVal);
            float knobY = bot - frac * span;
            int stemColor = dragging ? pal.accent : (pal.dark ? 0xFFE5E5EA : 0xFF3F3F46);

            if (knobY - thumbR > top) {
                c.drawLine(trackX, top, trackX, knobY - thumbR, upperPaint);
            }
            lowerPaint.setColor(stemColor);
            if (bot > knobY + thumbR) {
                c.drawLine(trackX, knobY + thumbR, trackX, bot, lowerPaint);
            }

            thumbRingPaint.setColor(stemColor);
            c.drawCircle(trackX, knobY, thumbR, thumbFillPaint);
            c.drawCircle(trackX, knobY, thumbR, thumbRingPaint);

            textPaint.setColor(dragging ? pal.accent : pal.textPrimary);
            String label = (step < 1f)
                    ? String.format(Locale.US, "%+.1fdB", value).replace("+0.0dB", "0dB")
                    : (Math.round(value) == 0 ? "0dB" : String.format(Locale.US, "%+ddB", Math.round(value)));
            c.drawText(label, trackX - 13f * d, knobY + 4f * d, textPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            float top = 16f * d;
            float bot = getHeight() - 16f * d;
            float span = Math.max(1f, bot - top);
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE
                    || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                dragging = (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE);
                float frac = Math.max(0f, Math.min(1f, (bot - ev.getY()) / span));
                float raw = minVal + frac * (maxVal - minVal);
                float snapped = Math.round(raw / step) * step;
                snapped = Math.max(minVal, Math.min(maxVal, snapped));
                if (Math.abs(snapped - value) > 0.001f) {
                    value = snapped;
                    hapticTick(this);
                }
                invalidate();
                if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && listener != null) {
                    listener.onChanged(value);
                }
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private static final class QDialView extends View {
        private final CouiBottomSheet.Palette pal;
        private final float qMin;
        private final float qMax;
        private float value;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF oval = new RectF();
        private final float d;

        QDialView(Context ctx, CouiBottomSheet.Palette pal, float qMin, float qMax, float initial) {
            super(ctx);
            this.pal = pal;
            this.qMin = qMin;
            this.qMax = qMax;
            this.value = Math.max(qMin, Math.min(qMax, initial));
            this.d = ctx.getResources().getDisplayMetrics().density;
            setClickable(true);
        }

        void setValue(float v) {
            this.value = Math.max(qMin, Math.min(qMax, v));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(getWidth(), getHeight()) * 0.40f;

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.2f * d);
            paint.setColor(pal.divider);
            c.drawCircle(cx, cy, r, paint);

            float frac = (value - qMin) / Math.max(0.01f, qMax - qMin);
            oval.set(cx - r, cy - r, cx + r, cy + r);
            paint.setColor(pal.accent);
            paint.setStrokeWidth(3.6f * d);
            paint.setStrokeCap(Paint.Cap.ROUND);
            c.drawArc(oval, -90f, 360f * frac, false, paint);

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(pal.textPrimary);
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(14f * d);
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            c.drawText(String.format(Locale.US, "%.1f", value), cx, cy + 5f * d, paint);
        }
    }

    private static void hapticTick(View v) {
        try { ColorOsLivingFlowEngine.performHaptic(v, ColorOsLivingFlowEngine.HapticKind.TICK); } catch (Throwable ignored) {}
    }

    private static void hapticTap(View v) {
        try { ColorOsLivingFlowEngine.performHaptic(v, ColorOsLivingFlowEngine.HapticKind.TAP); } catch (Throwable ignored) {}
    }

    private static void hapticSwitch(View v) {
        try { ColorOsLivingFlowEngine.performHaptic(v, ColorOsLivingFlowEngine.HapticKind.SWITCH); } catch (Throwable ignored) {}
    }

    private static void hapticConfirm(View v) {
        try { ColorOsLivingFlowEngine.performHaptic(v, ColorOsLivingFlowEngine.HapticKind.CONFIRM); } catch (Throwable ignored) {}
    }

    private static int resolveStatusBarFallbackPx(Context ctx) {
        int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? ctx.getResources().getDimensionPixelSize(id) : dp(ctx, 28);
    }

    private static int resolveNavBarFallbackPx(Context ctx) {
        int id = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        return id > 0 ? ctx.getResources().getDimensionPixelSize(id) : dp(ctx, 24);
    }

    private static RippleDrawable makeRipple(int color) {
        return new RippleDrawable(ColorStateList.valueOf(color), null, new GradientDrawable());
    }

    private static int dp(Context ctx, float dpVal) {
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dpVal, dm));
    }

    private static Activity unwrapActivity(Context ctx) {
        Context c = ctx;
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    public static String loc(Context ctx, String tw, String cn, String en) {
        String lang = ConfigStore.getEffectiveAppLanguage(ctx);
        if (ConfigStore.LANG_ZH_TW.equals(lang)) return tw;
        if (ConfigStore.LANG_EN.equals(lang)) return en;
        return cn;
    }
}
