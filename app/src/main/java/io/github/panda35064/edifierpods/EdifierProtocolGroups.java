package io.github.panda35064.edifierpods;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Auto-generated exact wire group tables extracted from Edifier Connect v8.5.8
 * {@code ProtocolConfigurations} (getANC 1..54, getEQ 1..98, getScene 0..22,
 * getHighDefinitionAudioCodec 1..18, getInEarDetectionOptions 1..4).
 */
public final class EdifierProtocolGroups {
    public static final class AncItem {
        public static final int GAIN_NONE = 0;
        public static final int GAIN_01 = 1;    // -3..+3 dB numeric gain
        public static final int GAIN_02 = 2;    // 3-stop: 1=突出人声, 2=平衡, 3=突出背景声
        public static final int GAIN_03 = 3;    // 4-stop: 1=透音自适应, 2=突出人声, 3=平衡, 4=突出背景声
        public static final int GAIN_06 = 4;    // -50..0 dB NC depth
        public static final int GAIN_07 = 5;    // 5-stop: 1=深度, 2=机舱, 3=高铁, 4=室内, 5=户外
        public static final int GAIN_08 = 6;    // 5-stop: 1=深度, 2=机舱, 3=高铁, 4=室内, 5=防风噪
        public static final int GAIN_0B = 7;    // 4-stop: 1=自适应降噪, 2=深度降噪, 3=舒适降噪, 4=防风噪
        public static final int GAIN_RANGE = 8; // 1..10 NC level

        // Backward-compatibility alias
        public static final int GAIN_3STOP = GAIN_02;

        public final int wireIndex;
        public final String labelZh;
        public final String enumType;
        public final boolean adjustableGain;
        public final int gainStyle;

        public AncItem(int wireIndex, String labelZh, String enumType, boolean adjustableGain) {
            this(wireIndex, labelZh, enumType, adjustableGain,
                    adjustableGain ? GAIN_01 : GAIN_NONE);
        }

        public AncItem(int wireIndex, String labelZh, String enumType, boolean adjustableGain, int gainStyle) {
            this.wireIndex = wireIndex;
            this.labelZh = labelZh;
            this.enumType = enumType;
            this.adjustableGain = adjustableGain;
            this.gainStyle = adjustableGain ? gainStyle : GAIN_NONE;
        }

        public int toSimpleAncMode() {
            if (enumType == null) return ConfigStore.ANC_OFF;
            if (enumType.contains("Off") || "Close".equals(enumType)
                    || "Standard".equals(enumType) || "StandardMode".equals(enumType)) {
                return ConfigStore.ANC_OFF;
            }
            if (enumType.contains("Ambient") || enumType.contains("Transparent")
                    || enumType.contains("VoiceEnhancement")) {
                return ConfigStore.ANC_AMBIENT;
            }
            return ConfigStore.ANC_NC;
        }

        public boolean isWindReduction() {
            return enumType != null && enumType.contains("Wind");
        }

        public boolean hasDiscreteGainStops() {
            return gainStyle == GAIN_02 || gainStyle == GAIN_03
                    || gainStyle == GAIN_07 || gainStyle == GAIN_08
                    || gainStyle == GAIN_0B;
        }

        public String[] getDiscreteGainLabels() {
            switch (gainStyle) {
                case GAIN_02:
                    return new String[]{"突出人声", "平衡", "突出背景声"};
                case GAIN_03:
                    return new String[]{"透音自适应", "突出人声", "平衡", "突出背景声"};
                case GAIN_07:
                    return new String[]{"深度", "机舱", "高铁", "室内", "户外"};
                case GAIN_08:
                    return new String[]{"深度", "机舱", "高铁", "室内", "防风噪"};
                case GAIN_0B:
                    return new String[]{"自适应降噪", "深度降噪", "舒适降噪", "防风噪"};
                default:
                    return new String[0];
            }
        }

        public int[] getDiscreteGainWireValues() {
            switch (gainStyle) {
                case GAIN_02:
                    return new int[]{1, 2, 3};
                case GAIN_03:
                case GAIN_0B:
                    return new int[]{1, 2, 3, 4};
                case GAIN_07:
                case GAIN_08:
                    return new int[]{1, 2, 3, 4, 5};
                default:
                    return new int[0];
            }
        }

        public int getRangeMin() {
            switch (gainStyle) {
                case GAIN_01:
                    return -3;
                case GAIN_06:
                    return -50;
                case GAIN_RANGE:
                    return 1;
                default:
                    return 1;
            }
        }

        public int getRangeMax() {
            switch (gainStyle) {
                case GAIN_01:
                    return 3;
                case GAIN_06:
                    return 0;
                case GAIN_RANGE:
                    return 10;
                case GAIN_02:
                    return 3;
                case GAIN_03:
                case GAIN_0B:
                    return 4;
                case GAIN_07:
                case GAIN_08:
                    return 5;
                default:
                    return 3;
            }
        }

        public int clampGain(int rawVal) {
            return Math.max(getRangeMin(), Math.min(getRangeMax(), rawVal));
        }

        public String formatGainValue(int rawVal) {
            if (!adjustableGain || gainStyle == GAIN_NONE) return labelZh;
            if (hasDiscreteGainStops()) {
                int[] vals = getDiscreteGainWireValues();
                String[] labels = getDiscreteGainLabels();
                for (int i = 0; i < vals.length; i++) {
                    if (vals[i] == rawVal && i < labels.length) {
                        return labels[i];
                    }
                }
                return labels.length > 0 ? labels[0] : String.valueOf(rawVal);
            }
            if (gainStyle == GAIN_01) {
                int v = clampGain(rawVal);
                return (v > 0 ? "+" : "") + v + " dB";
            }
            if (gainStyle == GAIN_06) {
                return clampGain(rawVal) + " dB";
            }
            if (gainStyle == GAIN_RANGE) {
                return clampGain(rawVal) + " 级";
            }
            return String.valueOf(rawVal);
        }
    }

    public static final class HdCodecGroupSpec {
        public static final int APPLY_RECONNECT = 0;
        public static final int APPLY_REPAIR = 1;
        public static final int APPLY_REPAIR_CLOSE_MULTIPOINT = 2;

        public final int groupIndex;
        public final boolean supportsLdac;
        public final String[] ldacLabels;
        public final boolean supportsLhdc;
        public final String[] lhdcLabels;
        public final int applyBehavior;

        public HdCodecGroupSpec(int groupIndex, boolean supportsLdac, String[] ldacLabels,
                                boolean supportsLhdc, String[] lhdcLabels) {
            this(groupIndex, supportsLdac, ldacLabels, supportsLhdc, lhdcLabels, APPLY_RECONNECT);
        }

        public HdCodecGroupSpec(int groupIndex, boolean supportsLdac, String[] ldacLabels,
                                boolean supportsLhdc, String[] lhdcLabels, int applyBehavior) {
            this.groupIndex = groupIndex;
            this.supportsLdac = supportsLdac;
            this.ldacLabels = ldacLabels != null ? ldacLabels : new String[0];
            this.supportsLhdc = supportsLhdc;
            this.lhdcLabels = lhdcLabels != null ? lhdcLabels : new String[0];
            this.applyBehavior = applyBehavior;
        }

        public boolean isDualCodec() {
            return supportsLdac && supportsLhdc;
        }

        public boolean requiresRepair() {
            return applyBehavior == APPLY_REPAIR || applyBehavior == APPLY_REPAIR_CLOSE_MULTIPOINT;
        }

        public boolean closesMultipoint() {
            return applyBehavior == APPLY_REPAIR_CLOSE_MULTIPOINT;
        }
    }

    public static final class InEarOption {
        public final int wireIndex;
        public final String labelZh;

        public InEarOption(int wireIndex, String labelZh) {
            this.wireIndex = wireIndex;
            this.labelZh = labelZh;
        }
    }

    public static final class EqItem {
        public final int wireIndex;
        public final String labelZh;
        public final String enumType;

        public EqItem(int wireIndex, String labelZh, String enumType) {
            this.wireIndex = wireIndex;
            this.labelZh = labelZh;
            this.enumType = enumType;
        }

        public boolean isCustomEq() {
            if (enumType == null) return false;
            return enumType.equals("Audiophile")
                    || enumType.equals("Customized")
                    || enumType.equals("DspCustomized");
        }
    }

    public static final class SceneItem {
        public final int wireIndex;
        public final String labelZh;
        public final String enumType;

        public SceneItem(int wireIndex, String labelZh, String enumType) {
            this.wireIndex = wireIndex;
            this.labelZh = labelZh;
            this.enumType = enumType;
        }

        public boolean isGameMode() {
            if (enumType == null) return false;
            return enumType.equals("Game") || enumType.equals("GameMode") || enumType.equals("GameOn") || enumType.equals("FPS");
        }

        public boolean isSpatialAudio() {
            if (enumType == null) return false;
            return enumType.equals("SpaceEffect")
                    || enumType.equals("Space")
                    || enumType.equals("SpaceTrack")
                    || enumType.equals("SpaceOn")
                    || enumType.equals("DolbyEffect")
                    || enumType.equals("DolbyEffectTrack");
        }
    }

    public static final class CustomEqGroupSpec {
        public final int bandCount;
        public final int bytesPerBand;
        public final boolean hasEqIndexPrefix;
        public final float minGain;
        public final float maxGain;
        public final float gainStep;
        public final int gainRawScale;
        public final boolean hasQ;
        public final float qMin;
        public final float qMax;
        public final float qDefault;
        public final int[] minFreqs;
        public final int[] maxFreqs;
        public final int[] defFreqs;

        public CustomEqGroupSpec(
                int bandCount, int bytesPerBand, boolean hasEqIndexPrefix,
                float minGain, float maxGain, float gainStep, int gainRawScale,
                boolean hasQ, float qMin, float qMax, float qDefault,
                int[] minFreqs, int[] maxFreqs, int[] defFreqs) {
            this.bandCount = bandCount;
            this.bytesPerBand = bytesPerBand;
            this.hasEqIndexPrefix = hasEqIndexPrefix;
            this.minGain = minGain;
            this.maxGain = maxGain;
            this.gainStep = gainStep;
            this.gainRawScale = gainRawScale;
            this.hasQ = hasQ;
            this.qMin = qMin;
            this.qMax = qMax;
            this.qDefault = qDefault;
            this.minFreqs = minFreqs;
            this.maxFreqs = maxFreqs;
            this.defFreqs = defFreqs;
        }

        public int minFreq(int bandIdx) {
            return (minFreqs != null && bandIdx >= 0 && bandIdx < minFreqs.length) ? minFreqs[bandIdx] : 20;
        }

        public int maxFreq(int bandIdx) {
            return (maxFreqs != null && bandIdx >= 0 && bandIdx < maxFreqs.length) ? maxFreqs[bandIdx] : 10000;
        }

        public int defFreq(int bandIdx) {
            return (defFreqs != null && bandIdx >= 0 && bandIdx < defFreqs.length) ? defFreqs[bandIdx] : 1000;
        }
    }

    private static final Map<Integer, AncItem[]> ANC_GROUPS = new HashMap<>();
    private static final Map<Integer, EqItem[]> EQ_GROUPS = new HashMap<>();
    private static final Map<Integer, SceneItem[]> SCENE_GROUPS = new HashMap<>();

    private static final Set<Integer> GAIN_02_AMBIENT_GROUPS = new HashSet<>(Arrays.asList(19, 32, 47, 48));
    private static final Set<Integer> GAIN_03_AMBIENT_GROUPS = new HashSet<>(Arrays.asList(29, 36, 41));

    static {
        initAnc();
        applyExactGainStyles();
        initEq();
        initScene();
    }

    private EdifierProtocolGroups() {}

    /**
     * Exact per-group {@code AdjustableGain} mapping from EC v8.5.8 {@code ProtocolConfigurations.getANC(1..54)}.
     */
    private static void applyExactGainStyles() {
        for (Map.Entry<Integer, AncItem[]> entry : ANC_GROUPS.entrySet()) {
            int g = entry.getKey();
            AncItem[] arr = entry.getValue();
            if (arr == null) continue;
            for (int i = 0; i < arr.length; i++) {
                AncItem it = arr[i];
                if (!it.adjustableGain) continue;
                int style = AncItem.GAIN_01;
                if ("AmbientSound".equals(it.enumType)) {
                    if (GAIN_02_AMBIENT_GROUPS.contains(g)) {
                        style = AncItem.GAIN_02;
                    } else if (GAIN_03_AMBIENT_GROUPS.contains(g)) {
                        style = AncItem.GAIN_03;
                    } else {
                        style = AncItem.GAIN_01;
                    }
                } else if ("AdjustableAmbientSound".equals(it.enumType)
                        || "AdjustableVoiceEnhancement".equals(it.enumType)) {
                    style = AncItem.GAIN_01;
                } else if (g == 44 && "NoiseCancellationHigh".equals(it.enumType)) {
                    style = AncItem.GAIN_06;
                } else if (g == 49 && "NoiseCancellation".equals(it.enumType)) {
                    style = AncItem.GAIN_07;
                } else if (g == 50 && "NoiseCancellation".equals(it.enumType)) {
                    style = AncItem.GAIN_08;
                } else if (g == 54 && "NoiseCancellation".equals(it.enumType)) {
                    style = AncItem.GAIN_0B;
                } else if ((g == 43 && "NoiseCancellation".equals(it.enumType))
                        || (g == 51 && "NoiseCancellationMedium".equals(it.enumType))) {
                    style = AncItem.GAIN_RANGE;
                }
                arr[i] = new AncItem(it.wireIndex, it.labelZh, it.enumType, true, style);
            }
        }
    }

    public static List<AncItem> getNcSubmodes(int groupIndex) {
        List<AncItem> out = new ArrayList<>();
        for (AncItem it : getAncGroup(groupIndex)) {
            if (it.toSimpleAncMode() == ConfigStore.ANC_NC) {
                out.add(it);
            }
        }
        return out;
    }

    public static List<AncItem> getAmbientSubmodes(int groupIndex) {
        List<AncItem> out = new ArrayList<>();
        for (AncItem it : getAncGroup(groupIndex)) {
            if (it.toSimpleAncMode() == ConfigStore.ANC_AMBIENT) {
                out.add(it);
            }
        }
        return out;
    }

    public static HdCodecGroupSpec getHdCodecSpec(int groupIndex) {
        String[] ldac = new String[]{"关闭 LDAC", "44.1/48 kHz 采样率", "96 kHz 采样率"};
        String[] lhdcStd = new String[]{"关闭 LHDC", "48 kHz", "96 kHz", "192 kHz"};
        String[] lhdc44 = new String[]{"关闭 LHDC", "44.1/48 kHz", "96 kHz", "192 kHz"};
        String[] lhdcBitrate = new String[]{"关闭 LHDC", "48 kHz / 400 kbps", "96 kHz / 500 kbps", "192 kHz / 900 kbps"};
        String[] lhdc3 = new String[]{"关闭 LHDC", "44.1/48 kHz", "96 kHz"};
        switch (groupIndex) {
            case 1:
                return new HdCodecGroupSpec(groupIndex, true, ldac, true, lhdcStd,
                        HdCodecGroupSpec.APPLY_REPAIR);
            case 2:
                return new HdCodecGroupSpec(groupIndex, true, ldac, true, lhdc44,
                        HdCodecGroupSpec.APPLY_RECONNECT);
            case 3:
                return new HdCodecGroupSpec(groupIndex, true, ldac, true, lhdcBitrate,
                        HdCodecGroupSpec.APPLY_RECONNECT);
            case 5:
            case 6:
                return new HdCodecGroupSpec(groupIndex, true, ldac, true, lhdcStd,
                        HdCodecGroupSpec.APPLY_REPAIR_CLOSE_MULTIPOINT);
            case 7:
                return new HdCodecGroupSpec(groupIndex, false, null, true, lhdcStd,
                        HdCodecGroupSpec.APPLY_REPAIR_CLOSE_MULTIPOINT);
            case 8:
                return new HdCodecGroupSpec(groupIndex, true, ldac, false, null,
                        HdCodecGroupSpec.APPLY_REPAIR_CLOSE_MULTIPOINT);
            case 11:
                return new HdCodecGroupSpec(groupIndex, true, ldac, true, lhdc3,
                        HdCodecGroupSpec.APPLY_REPAIR);
            case 10:
                return new HdCodecGroupSpec(groupIndex, false, null, true, lhdcStd,
                        HdCodecGroupSpec.APPLY_RECONNECT);
            case 13:
            case 18:
                return new HdCodecGroupSpec(groupIndex, false, null, true, lhdc44,
                        HdCodecGroupSpec.APPLY_RECONNECT);
            case 4:
            case 9:
            case 12:
            case 14:
            case 15:
            case 16:
            case 17:
            default:
                return new HdCodecGroupSpec(groupIndex, true, ldac, false, null,
                        HdCodecGroupSpec.APPLY_RECONNECT);
        }
    }

    public static InEarOption[] getInEarOptions(int groupIndex) {
        switch (groupIndex) {
            case 2:
                return new InEarOption[]{
                        new InEarOption(0, "关闭"),
                        new InEarOption(1, "入耳播放，出耳暂停")
                };
            case 3:
                return new InEarOption[]{
                        new InEarOption(0, "关闭"),
                        new InEarOption(1, "入耳无动作，出耳暂停")
                };
            case 4:
                return new InEarOption[]{
                        new InEarOption(0, "关闭（无提示）"),
                        new InEarOption(1, "入耳播放，出耳暂停"),
                        new InEarOption(2, "入耳无动作，出耳暂停")
                };
            case 1:
            default:
                return new InEarOption[]{
                        new InEarOption(0, "关闭"),
                        new InEarOption(1, "入耳播放，出耳暂停"),
                        new InEarOption(2, "入耳无动作，出耳暂停")
                };
        }
    }

    public static AncItem[] getAncGroup(int groupIndex) {
        AncItem[] arr = ANC_GROUPS.get(groupIndex);
        return arr != null ? arr : new AncItem[0];
    }

    public static EqItem[] getEqGroup(int groupIndex) {
        EqItem[] arr = EQ_GROUPS.get(groupIndex);
        return arr != null ? arr : new EqItem[0];
    }

    public static SceneItem[] getSceneGroup(int groupIndex) {
        SceneItem[] arr = SCENE_GROUPS.get(groupIndex);
        return arr != null ? arr : new SceneItem[0];
    }

    public static AncItem findAncItem(int groupIndex, int wireIndex) {
        for (AncItem it : getAncGroup(groupIndex)) {
            if (it.wireIndex == wireIndex) return it;
        }
        return null;
    }

    public static AncItem findAmbientItem(int groupIndex) {
        for (AncItem it : getAncGroup(groupIndex)) {
            if (it.toSimpleAncMode() == ConfigStore.ANC_AMBIENT) return it;
        }
        return null;
    }

    public static AncItem findPrimaryNcItem(int groupIndex) {
        for (AncItem it : getAncGroup(groupIndex)) {
            if (it.toSimpleAncMode() == ConfigStore.ANC_NC && !it.isWindReduction()) return it;
        }
        for (AncItem it : getAncGroup(groupIndex)) {
            if (it.toSimpleAncMode() == ConfigStore.ANC_NC) return it;
        }
        return null;
    }

    public static AncItem findOffItem(int groupIndex) {
        for (AncItem it : getAncGroup(groupIndex)) {
            if (it.toSimpleAncMode() == ConfigStore.ANC_OFF) return it;
        }
        return null;
    }

    public static EqItem findEqItem(int groupIndex, int wireIndex) {
        for (EqItem it : getEqGroup(groupIndex)) {
            if (it.wireIndex == wireIndex) return it;
        }
        return null;
    }

    public static EqItem findCustomEqItem(int groupIndex) {
        for (EqItem it : getEqGroup(groupIndex)) {
            if (it.isCustomEq()) return it;
        }
        return null;
    }

    public static SceneItem findSceneItem(int groupIndex, int wireIndex) {
        for (SceneItem it : getSceneGroup(groupIndex)) {
            if (it.wireIndex == wireIndex) return it;
        }
        return null;
    }

    public static SceneItem findSpatialSceneItem(int groupIndex) {
        for (SceneItem it : getSceneGroup(groupIndex)) {
            if (it.isSpatialAudio()) return it;
        }
        return null;
    }

    public static SceneItem findMusicSceneItem(int groupIndex) {
        for (SceneItem it : getSceneGroup(groupIndex)) {
            if (!it.isGameMode() && !it.isSpatialAudio()) return it;
        }
        return null;
    }

    public static CustomEqGroupSpec getCustomEqSpec(int groupIndex, int bandCount) {
        int[] fourMin = new int[]{20, 201, 3001, 5001};
        int[] fourMax = new int[]{200, 3000, 5000, 10000};
        int[] fourDef = new int[]{100, 2000, 4000, 8000};
        int[] sixMin = new int[]{20, 201, 3001, 5001, 10001, 12001};
        int[] sixMax = new int[]{200, 3000, 5000, 10000, 12000, 14000};
        int[] sixDef = new int[]{100, 2000, 4000, 8000, 10500, 13000};
        int[] fixed100_8k = new int[]{100, 500, 2000, 8000};
        int[] alt6kMin = new int[]{20, 201, 2001, 4001};
        int[] alt6kMax = new int[]{200, 2000, 4000, 6000};
        int[] alt6kDef = new int[]{100, 1000, 3000, 5000};
        int[] alt8kMin = new int[]{20, 201, 2001, 4001};
        int[] alt8kMax = new int[]{200, 2000, 4000, 8000};
        int[] alt8kDef = new int[]{100, 1000, 3000, 6000};

        int g = groupIndex > 0 ? groupIndex : 1;
        switch (g) {
            case 2:
                return new CustomEqGroupSpec(
                        6, 4, false,
                        -3f, 3f, 0.5f, 1, false, 0.7f, 2f, 0.7f, sixMin, sixMax, sixDef);
            case 3:
                return new CustomEqGroupSpec(
                        6, 6, false,
                        -3f, 3f, 0.5f, 1, true, 0.7f, 2f, 0.7f, sixMin, sixMax, sixDef);
            case 4:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -9f, 3f, 1f, 1, true, 0.5f, 2f, 0.7f, fourMin, fourMax, fourDef);
            case 5:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 0.5f, 5, true, 0.5f, 2f, 0.7f, fourMin, fourMax, fourDef);
            case 6:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 0.5f, 1, true, 0.7f, 2f, 0.7f, fixed100_8k, fixed100_8k, fixed100_8k);
            case 7:
                return new CustomEqGroupSpec(
                        6, 4, true,
                        -3f, 3f, 0.5f, 1, false, 0.7f, 2f, 0.7f, sixMin, sixMax, sixDef);
            case 8:
                // Verified from EC v8.5.8 ProtocolConfigurations.getCustomEqConfig(8) (pc 0x031d):
                // 4 bands, 6 bytes/band, -3.0..+3.0 dB step 0.5 (rawGain 0..12, 0dB=6), Q 0.5..2.0 def 0.7.
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 0.5f, 1, true, 0.5f, 2f, 0.7f, fourMin, fourMax, fourDef);
            case 9:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 0.5f, 5, true, 0.7f, 2f, 0.7f, alt6kMin, alt6kMax, alt6kDef);
            case 10:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 0.5f, 1, true, 0.5f, 2f, 0.7f, alt8kMin, alt8kMax, alt8kDef);
            case 11:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 0.5f, 1, true, 0.7f, 2f, 0.7f, alt6kMin, alt6kMax, alt6kDef);
            case 12: {
                int bc = 9;
                int[] mins = new int[bc];
                int[] maxs = new int[bc];
                int[] defs = new int[bc];
                for (int i = 0; i < bc; i++) {
                    mins[i] = 20;
                    maxs[i] = 20000;
                    defs[i] = i < sixDef.length ? sixDef[i] : 1000;
                }
                return new CustomEqGroupSpec(
                        bc, 4, true,
                        -3f, 3f, 0.5f, 1, false, 0.7f, 2f, 0.7f, mins, maxs, defs);
            }
            case 13:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 1f, 1, true, 0.7f, 2f, 0.7f, fourMin, fourMax, fourDef);
            case 14:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 0.5f, 1, true, 0.7f, 2f, 0.7f, alt8kMin, alt8kMax, alt8kDef);
            case 15:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -3f, 3f, 1f, 1, true, 0.7f, 2f, 0.7f, fixed100_8k, fixed100_8k, fixed100_8k);
            case 16:
            case 17:
            case 18:
            case 19: {
                int bc = (g == 16) ? 9 : (bandCount > 0 ? bandCount : 10);
                int[] mins = new int[bc];
                int[] maxs = new int[bc];
                int[] defs = new int[bc];
                for (int i = 0; i < bc; i++) {
                    mins[i] = 20;
                    maxs[i] = 20000;
                    defs[i] = i < fourDef.length ? fourDef[i] : 1000;
                }
                float minG = (g == 17) ? -6f : (g == 18 ? -4f : -3f);
                float maxG = (g == 17) ? 6f : (g == 18 ? 4f : 3f);
                float step = (g == 16 || g == 19) ? 0.5f : 1f;
                return new CustomEqGroupSpec(
                        bc, 4, false, minG, maxG, step, 1, false, 0.7f, 2f, 0.7f, mins, maxs, defs);
            }
            case 1:
            default:
                return new CustomEqGroupSpec(
                        4, 6, false,
                        -6f, 6f, 1f, 1, true, 0.5f, 2f, 0.7f, fourMin, fourMax, fourDef);
        }
    }

    private static void initAnc() {
        ANC_GROUPS.put(1, new AncItem[] { new AncItem(1, "降噪关", "NoiseCancellationOff", false), new AncItem(2, "降噪", "NoiseCancellation", false), new AncItem(3, "环境声", "AmbientSound", false) });
        ANC_GROUPS.put(2, new AncItem[] { new AncItem(1, "环境声关", "AmbientSoundOff", false), new AncItem(2, "环境声", "AmbientSound", false) });
        ANC_GROUPS.put(3, new AncItem[] { new AncItem(1, "降噪关", "NoiseCancellationOff", false), new AncItem(2, "降噪", "NoiseCancellation", false), new AncItem(3, "可调增益环境声", "AdjustableAmbientSound", true) });
        ANC_GROUPS.put(4, new AncItem[] { new AncItem(1, "通透", "Transparency", false), new AncItem(2, "关闭", "Close", false) });
        ANC_GROUPS.put(5, new AncItem[] { new AncItem(1, "降噪关", "NoiseCancellationOff", false), new AncItem(2, "深度降噪", "NoiseCancellationHigh", false), new AncItem(3, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(4, "可调增益环境声", "AdjustableAmbientSound", true) });
        ANC_GROUPS.put(6, new AncItem[] { new AncItem(1, "标准", "Standard", false), new AncItem(2, "深度降噪", "NoiseCancellationHigh", false), new AncItem(3, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(4, "可调增益环境声", "AdjustableAmbientSound", true) });
        ANC_GROUPS.put(7, new AncItem[] { new AncItem(1, "降噪关", "NoiseCancellationOff", false), new AncItem(2, "降噪开", "NoiseCancellationOn", false) });
        ANC_GROUPS.put(8, new AncItem[] { new AncItem(1, "标准", "Standard", false), new AncItem(2, "深度降噪", "NoiseCancellationHigh", false), new AncItem(3, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(4, "环境声", "AmbientSound", false), new AncItem(5, "可调增益人声增强", "AdjustableVoiceEnhancement", true), new AncItem(6, "防风噪", "WindReduction", false) });
        ANC_GROUPS.put(9, new AncItem[] { new AncItem(1, "标准", "Standard", false), new AncItem(2, "降噪", "NoiseCancellation", false) });
        ANC_GROUPS.put(10, new AncItem[] { new AncItem(1, "标准", "Standard", false), new AncItem(2, "深度降噪", "NoiseCancellationHigh", false), new AncItem(3, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(4, "环境声", "AmbientSound", false), new AncItem(5, "防风噪", "WindReduction", false) });
        ANC_GROUPS.put(11, new AncItem[] { new AncItem(1, "标准", "Standard", false), new AncItem(2, "舒适降噪", "NoiseCancellationMedium", false) });
        ANC_GROUPS.put(12, new AncItem[] { new AncItem(1, "降噪关", "NoiseCancellationOff", false), new AncItem(2, "降噪", "NoiseCancellation", false), new AncItem(3, "可调增益环境声", "AdjustableAmbientSound", true) });
        ANC_GROUPS.put(13, new AncItem[] { new AncItem(1, "标准", "Standard", false), new AncItem(2, "降噪", "NoiseCancellation", false), new AncItem(3, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(4, "人声增强", "VoiceEnhancement", false) });
        ANC_GROUPS.put(14, new AncItem[] { new AncItem(1, "降噪关", "NoiseCancellationOff", false), new AncItem(2, "可调增益人声增强", "AdjustableVoiceEnhancement", true), new AncItem(3, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(4, "深度降噪", "NoiseCancellationHigh", false), new AncItem(5, "自适应降噪", "NoiseCancellationAdaptive", false) });
        ANC_GROUPS.put(15, new AncItem[] { new AncItem(1, "深度降噪模式", "NoiseCancellationHighMode", false), new AncItem(2, "舒适降噪模式", "NoiseCancellationMediumMode", false), new AncItem(3, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(4, "标准模式", "StandardMode", false), new AncItem(5, "防风噪模式", "WindReductionMode", false) });
        ANC_GROUPS.put(16, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "舒适", "NoiseCancellationMedium", false), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(17, new AncItem[] { new AncItem(1, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(2, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(3, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(18, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "舒适", "NoiseCancellationMedium", false), new AncItem(3, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(4, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(19, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "舒适", "NoiseCancellationMedium", false), new AncItem(3, "轻度", "NoiseCancellationLow", false), new AncItem(4, "环境声", "AmbientSound", true), new AncItem(5, "防风噪", "WindReduction", false), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(20, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "宽频", "NoiseCancellationBroad", false), new AncItem(3, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(4, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(21, new AncItem[] { new AncItem(1, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(2, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(3, "防风噪", "WindReduction", false) });
        ANC_GROUPS.put(22, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "宽频", "NoiseCancellationBroad", false), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(23, new AncItem[] { new AncItem(1, "降噪开", "NoiseCancellationOn", false), new AncItem(2, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(3, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(24, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", false), new AncItem(2, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(3, "防风噪", "WindReduction", false) });
        ANC_GROUPS.put(25, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "舒适", "NoiseCancellationMedium", false), new AncItem(3, "自适应", "NoiseCancellationAdaptive", false), new AncItem(4, "防风噪", "WindReduction", false), new AncItem(5, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(26, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "轻度", "NoiseCancellationLow", false), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(27, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "舒适", "NoiseCancellationMedium", false), new AncItem(3, "宽频", "NoiseCancellationBroad", false), new AncItem(4, "防风噪", "WindReduction", false), new AncItem(5, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(28, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", false), new AncItem(2, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(3, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(29, new AncItem[] { new AncItem(1, "自适应", "NoiseCancellationAdaptive", false), new AncItem(2, "深度", "NoiseCancellationHigh", false), new AncItem(3, "舒适", "NoiseCancellationMedium", false), new AncItem(4, "环境声", "AmbientSound", true), new AncItem(5, "防风噪", "WindReduction", false), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(31, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "舒适", "NoiseCancellationMedium", false), new AncItem(3, "轻度", "NoiseCancellationLow", false), new AncItem(4, "可调增益环境声", "AdjustableAmbientSound", true), new AncItem(5, "防风噪", "WindReduction", false), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(32, new AncItem[] { new AncItem(1, "自适应", "NoiseCancellationAdaptive", false), new AncItem(2, "深度", "NoiseCancellationHigh", false), new AncItem(3, "舒适", "NoiseCancellationMedium", false), new AncItem(4, "环境声", "AmbientSound", true), new AncItem(5, "防风噪", "WindReduction", false), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(33, new AncItem[] { new AncItem(1, "轻降噪", "NoiseCancellationLow", false), new AncItem(2, "环境声", "AmbientSound", false) });
        ANC_GROUPS.put(34, new AncItem[] { new AncItem(1, "深度", "NoiseCancellationHigh", false), new AncItem(2, "舒适", "NoiseCancellationMedium", false), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "环境声", "AmbientSound", false), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(35, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", false), new AncItem(2, "环境声", "AmbientSound", false) });
        ANC_GROUPS.put(36, new AncItem[] { new AncItem(1, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(2, "降噪", "NoiseCancellation", false), new AncItem(3, "环境声", "AmbientSound", true), new AncItem(4, "防风噪", "WindReduction", false), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(37, new AncItem[] { new AncItem(1, "轻降噪", "NoiseCancellationLow", false), new AncItem(2, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(38, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", false), new AncItem(2, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(39, new AncItem[] { new AncItem(1, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(2, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(40, new AncItem[] { new AncItem(1, "降噪开", "NoiseCancellationOn", false), new AncItem(2, "环境声", "AmbientSound", false), new AncItem(3, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(41, new AncItem[] { new AncItem(1, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(2, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(3, "环境声", "AmbientSound", true), new AncItem(4, "防风噪", "WindReduction", false), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(42, new AncItem[] { new AncItem(1, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(2, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(43, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", true), new AncItem(2, "环境声", "AmbientSound", true), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(44, new AncItem[] { new AncItem(1, "深度降噪", "NoiseCancellationHigh", true), new AncItem(2, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "环境声", "AmbientSound", true), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(45, new AncItem[] { new AncItem(1, "深度降噪", "NoiseCancellationHigh", false), new AncItem(2, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(3, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(4, "环境声", "AmbientSound", true), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(46, new AncItem[] { new AncItem(1, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(2, "深度降噪", "NoiseCancellationHigh", false), new AncItem(3, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(4, "防风噪", "WindReduction", false), new AncItem(5, "环境声", "AmbientSound", true), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(47, new AncItem[] { new AncItem(1, "深度降噪", "NoiseCancellationHigh", false), new AncItem(2, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "环境声", "AmbientSound", true), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(48, new AncItem[] { new AncItem(1, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(2, "深度降噪", "NoiseCancellationHigh", false), new AncItem(3, "舒适降噪", "NoiseCancellationMedium", false), new AncItem(4, "防风噪", "WindReduction", false), new AncItem(5, "环境声", "AmbientSound", true), new AncItem(6, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(49, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", true), new AncItem(2, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(3, "环境声", "AmbientSound", true), new AncItem(4, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(50, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", true), new AncItem(2, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(3, "环境声", "AmbientSound", true), new AncItem(4, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(51, new AncItem[] { new AncItem(1, "深度降噪", "NoiseCancellationHigh", false), new AncItem(2, "舒适降噪", "NoiseCancellationMedium", true), new AncItem(3, "防风噪", "WindReduction", false), new AncItem(4, "环境声", "AmbientSound", true), new AncItem(5, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(53, new AncItem[] { new AncItem(1, "自适应降噪", "NoiseCancellationAdaptive", false), new AncItem(2, "防风噪", "WindReduction", false), new AncItem(3, "环境声", "AmbientSound", true), new AncItem(4, "降噪关", "NoiseCancellationOff", false) });
        ANC_GROUPS.put(54, new AncItem[] { new AncItem(1, "降噪", "NoiseCancellation", true), new AncItem(2, "环境声", "AmbientSound", true), new AncItem(3, "降噪关", "NoiseCancellationOff", false) });
    }

    private static void initEq() {
        EQ_GROUPS.put(1, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "古典", "Classical"), new EqItem(3, "摇滚", "Rock") });
        EQ_GROUPS.put(2, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "古典", "Classical"), new EqItem(3, "摇滚", "Rock"), new EqItem(4, "舞曲", "Dance"), new EqItem(5, "蓝调", "Blues") });
        EQ_GROUPS.put(3, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "摇滚", "Rock") });
        EQ_GROUPS.put(4, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "古典", "Classical"), new EqItem(3, "摇滚", "Rock"), new EqItem(4, "自定义", "Customized") });
        EQ_GROUPS.put(5, new EqItem[] { new EqItem(0, "左耳均衡", "LeftBalance"), new EqItem(1, "右耳均衡", "RightBalance") });
        EQ_GROUPS.put(6, new EqItem[] { new EqItem(0, "标准", "Standard"), new EqItem(1, "全景声", "Surround"), new EqItem(2, "游戏", "Game") });
        EQ_GROUPS.put(7, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "发烧友", "Audiophile") });
        EQ_GROUPS.put(8, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "全景声", "Surround"), new EqItem(3, "发烧友", "Audiophile") });
        EQ_GROUPS.put(9, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "HIFI", "Hifi"), new EqItem(2, "STAX", "Stax") });
        EQ_GROUPS.put(10, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "监听", "Monitor"), new EqItem(2, "动态", "Variable"), new EqItem(3, "人声", "Vocal"), new EqItem(4, "自设", "Customized") });
        EQ_GROUPS.put(11, new EqItem[] { new EqItem(0, "空间", "Space"), new EqItem(1, "游戏", "Game"), new EqItem(2, "纯正", "Pure"), new EqItem(3, "动感", "Dynamic"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(12, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "游戏", "Game"), new EqItem(2, "电影", "Movie"), new EqItem(3, "DIY", "Customized") });
        EQ_GROUPS.put(13, new EqItem[] { new EqItem(0, "影院", "Theater"), new EqItem(1, "游戏", "Game"), new EqItem(2, "自定义", "Customized") });
        EQ_GROUPS.put(14, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "游戏", "Game"), new EqItem(2, "电影", "Movie") });
        EQ_GROUPS.put(15, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "电影", "Movie"), new EqItem(2, "游戏", "Game"), new EqItem(3, "DIY", "Customized") });
        EQ_GROUPS.put(16, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "监听", "Monitor"), new EqItem(2, "动态", "Variable"), new EqItem(3, "人声", "Vocal"), new EqItem(4, "自设", "Customized") });
        EQ_GROUPS.put(17, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost") });
        EQ_GROUPS.put(18, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "监听", "Monitor"), new EqItem(2, "游戏", "Game"), new EqItem(3, "人声", "Vocal"), new EqItem(4, "自设", "Customized") });
        EQ_GROUPS.put(19, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "监听", "Monitor"), new EqItem(2, "游戏", "Game"), new EqItem(3, "电影", "Movie"), new EqItem(4, "DIY", "Customized") });
        EQ_GROUPS.put(20, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "低音增强", "BassBoost") });
        EQ_GROUPS.put(21, new EqItem[] { new EqItem(0, "电影", "Movie"), new EqItem(1, "音乐", "Music"), new EqItem(2, "新闻", "News"), new EqItem(3, "游戏", "Game"), new EqItem(4, "自设", "Customized") });
        EQ_GROUPS.put(22, new EqItem[] { new EqItem(0, "原声", "Original"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "监听", "Monitor"), new EqItem(3, "发烧友", "Audiophile") });
        EQ_GROUPS.put(23, new EqItem[] { new EqItem(0, "原声", "Original"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "静电", "Electrostatic"), new EqItem(3, "发烧友", "Audiophile") });
        EQ_GROUPS.put(24, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "动感", "Dynamic"), new EqItem(3, "自定义", "Customized") });
        EQ_GROUPS.put(25, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "重低音", "HeavyBass"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "自设", "Customized") });
        EQ_GROUPS.put(26, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "古典", "Classical"), new EqItem(3, "摇滚", "Rock"), new EqItem(4, "影院", "Theater") });
        EQ_GROUPS.put(27, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "古典", "Classical"), new EqItem(2, "重低音", "HeavyBass"), new EqItem(3, "摇滚", "Rock"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(28, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "游戏", "Game"), new EqItem(2, "电影", "Movie"), new EqItem(3, "户外", "Outdoor") });
        EQ_GROUPS.put(29, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost") });
        EQ_GROUPS.put(30, new EqItem[] { new EqItem(0, "监听", "Monitor"), new EqItem(1, "音乐", "Music"), new EqItem(2, "自定义", "Customized") });
        EQ_GROUPS.put(31, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "重低音", "HeavyBass") });
        EQ_GROUPS.put(32, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "发烧友", "Audiophile") });
        EQ_GROUPS.put(33, new EqItem[] { new EqItem(0, "流行", "Popular"), new EqItem(1, "古典", "Classical"), new EqItem(2, "摇滚", "Rock"), new EqItem(3, "自设", "Customized") });
        EQ_GROUPS.put(34, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "重低音", "HeavyBass"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "自定义", "Customized") });
        EQ_GROUPS.put(35, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "古典", "Classical"), new EqItem(3, "摇滚", "Rock"), new EqItem(4, "影院", "Theater"), new EqItem(5, "自定义", "Customized") });
        EQ_GROUPS.put(36, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "高音增强", "TrebleBoost") });
        EQ_GROUPS.put(37, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "高音增强", "TrebleBoost"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(38, new EqItem[] { new EqItem(0, "演唱会", "Concert"), new EqItem(1, "剧场", "Playhouse"), new EqItem(2, "HIFI现场", "HifiLive") });
        EQ_GROUPS.put(39, new EqItem[] { new EqItem(0, "电影", "Movie"), new EqItem(1, "音乐", "Music"), new EqItem(2, "新闻", "News"), new EqItem(3, "游戏", "Game") });
        EQ_GROUPS.put(40, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "派对", "Party"), new EqItem(2, "听书", "Audiobook"), new EqItem(3, "电影", "Movie"), new EqItem(4, "游戏", "Game"), new EqItem(5, "DIY", "Customized") });
        EQ_GROUPS.put(41, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "FPS", "FPS"), new EqItem(2, "RTS", "RTS"), new EqItem(3, "电影", "Movie"), new EqItem(4, "DIY", "Customized") });
        EQ_GROUPS.put(42, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "重低音", "HeavyBass"), new EqItem(2, "摇滚", "Rock"), new EqItem(3, "发烧友", "Audiophile") });
        EQ_GROUPS.put(43, new EqItem[] { new EqItem(0, "标准", "Standard"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "静电", "Electrostatic"), new EqItem(3, "发烧友", "Audiophile") });
        EQ_GROUPS.put(44, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "电影", "Movie"), new EqItem(2, "游戏", "Game"), new EqItem(3, "K歌", "Karaoke"), new EqItem(4, "自设", "Customized") });
        EQ_GROUPS.put(45, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "重低音", "HeavyBass"), new EqItem(4, "自定义", "Customized") });
        EQ_GROUPS.put(46, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(5, "空间音效", "SpatialAudio") });
        EQ_GROUPS.put(48, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "游戏", "Game"), new EqItem(2, "电影", "Movie"), new EqItem(3, "户外", "Outdoor"), new EqItem(4, "DIY", "Customized") });
        EQ_GROUPS.put(49, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "爵士", "Classical"), new EqItem(2, "摇滚", "Rock"), new EqItem(3, "自定义", "Customized") });
        EQ_GROUPS.put(50, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "影院模式", "Theater") });
        EQ_GROUPS.put(51, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "自定义", "Customized") });
        EQ_GROUPS.put(52, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "爵士", "Classical"), new EqItem(2, "摇滚", "Rock"), new EqItem(3, "低音", "BassBoost"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(53, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "自定义", "Customized") });
        EQ_GROUPS.put(54, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "自定义", "Customized") });
        EQ_GROUPS.put(55, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "高音增强", "TrebleBoost"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(56, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "重低音", "HeavyBass"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(57, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "隐私保护", "PrivacyProtection") });
        EQ_GROUPS.put(58, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "古典", "Classical"), new EqItem(3, "摇滚", "Rock"), new EqItem(4, "空间音效", "SpatialAudio") });
        EQ_GROUPS.put(59, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(60, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "自定义", "Customized") });
        EQ_GROUPS.put(61, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "流行", "Popular"), new EqItem(2, "古典", "Classical"), new EqItem(3, "摇滚", "Rock"), new EqItem(4, "影院", "Theater"), new EqItem(5, "DIY", "Customized") });
        EQ_GROUPS.put(62, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "影院模式", "Theater"), new EqItem(5, "自定义", "Customized") });
        EQ_GROUPS.put(63, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "派对", "Party"), new EqItem(2, "听书", "Audiobook"), new EqItem(3, "游戏", "Game"), new EqItem(4, "DIY", "Customized") });
        EQ_GROUPS.put(64, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "重低音", "HeavyBass"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(65, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "游戏", "Game"), new EqItem(2, "电影", "Movie"), new EqItem(3, "虚拟环境", "VirtualSurround") });
        EQ_GROUPS.put(66, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(67, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "动态", "Variable"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "自定义", "Customized") });
        EQ_GROUPS.put(68, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "柔和", "Soft"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "隐私保护", "PrivacyProtection") });
        EQ_GROUPS.put(69, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "柔和", "Soft"), new EqItem(4, "空间音效", "SpatialAudio") });
        EQ_GROUPS.put(70, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "柔和", "Soft"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(71, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "柔和", "Soft") });
        EQ_GROUPS.put(72, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "监听", "Monitor"), new EqItem(2, "动态", "Variable"), new EqItem(3, "自定义", "Customized") });
        EQ_GROUPS.put(73, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "动感模式", "Dynamic"), new EqItem(2, "人声模式", "Vocal"), new EqItem(3, "影院模式", "Theater"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(74, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "人声模式", "Vocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "自定义", "Customized") });
        EQ_GROUPS.put(75, new EqItem[] { new EqItem(0, "低音增强", "BassBoost"), new EqItem(1, "高音", "TrebleBoost"), new EqItem(2, "纯正", "Pure"), new EqItem(3, "动感", "Dynamic"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(76, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "派对", "Party"), new EqItem(2, "电影", "Movie"), new EqItem(3, "游戏", "Game"), new EqItem(4, "K歌", "Karaoke"), new EqItem(5, "自定义", "Customized") });
        EQ_GROUPS.put(77, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "柔和", "Soft"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "自定义", "Customized") });
        EQ_GROUPS.put(78, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "监听", "Monitor"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(79, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "低音增强", "BassBoost"), new EqItem(5, "空间音效", "SpatialAudio"), new EqItem(6, "发烧友", "Audiophile") });
        EQ_GROUPS.put(80, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "柔和", "Soft"), new EqItem(4, "隐私保护", "PrivacyProtection"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(81, new EqItem[] { new EqItem(0, "演唱会", "Concert"), new EqItem(1, "剧场", "Playhouse"), new EqItem(2, "HIFI现场", "HifiLive"), new EqItem(3, "巨幕影院", "Movie"), new EqItem(4, "固定声场", "FixedSurround") });
        EQ_GROUPS.put(82, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "监听", "Monitor") });
        EQ_GROUPS.put(83, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "监听", "Monitor"), new EqItem(4, "低音增强", "BassBoost"), new EqItem(5, "高音增强", "TrebleBoost"), new EqItem(6, "发烧友", "Audiophile") });
        EQ_GROUPS.put(84, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "重低音", "HeavyBass"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(85, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "监听", "Monitor"), new EqItem(2, "电影", "Movie"), new EqItem(3, "游戏", "Game"), new EqItem(4, "自定义", "Customized") });
        EQ_GROUPS.put(86, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(87, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "低音增强", "BassBoost"), new EqItem(3, "清晰人声", "ClearVocal"), new EqItem(4, "高音增强", "TrebleBoost"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(88, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(89, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "经典", "Classic"), new EqItem(2, "低音增强", "BassBoost"), new EqItem(3, "清晰人声", "ClearVocal"), new EqItem(4, "高音增强", "TrebleBoost") });
        EQ_GROUPS.put(90, new EqItem[] { new EqItem(0, "经典", "Classic"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "动感模式", "Dynamic"), new EqItem(5, "自定义", "Customized") });
        EQ_GROUPS.put(91, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "隐私保护", "PrivacyProtection"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(92, new EqItem[] { new EqItem(0, "动感", "Dynamic"), new EqItem(1, "原声", "Original"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "空间音效", "SpatialAudio"), new EqItem(5, "隐私保护", "PrivacyProtection") });
        EQ_GROUPS.put(93, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "低音增强", "BassBoost"), new EqItem(2, "清晰人声", "ClearVocal"), new EqItem(3, "高音增强", "TrebleBoost"), new EqItem(4, "HiFi原音", "HifiOriginal"), new EqItem(5, "发烧友", "Audiophile") });
        EQ_GROUPS.put(94, new EqItem[] { new EqItem(0, "纯正", "Pure"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "人声", "Vocal"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "高音增强", "TrebleBoost"), new EqItem(5, "AI妙音", "AiMelody"), new EqItem(6, "臻听定制", "HearingPersonalized") });
        EQ_GROUPS.put(95, new EqItem[] { new EqItem(0, "音乐", "Music"), new EqItem(1, "游戏", "Game"), new EqItem(2, "电影", "Movie"), new EqItem(3, "宽域声场", "WideSoundstage") });
        EQ_GROUPS.put(96, new EqItem[] { new EqItem(0, "低音增强", "BassBoost"), new EqItem(1, "高音增强", "TrebleBoost"), new EqItem(2, "纯正", "Pure"), new EqItem(3, "动感", "Dynamic") });
        EQ_GROUPS.put(97, new EqItem[] { new EqItem(0, "EDIFIER", "EDIFIER"), new EqItem(1, "动感", "Dynamic"), new EqItem(2, "静电", "Electrostatic"), new EqItem(3, "低音增强", "BassBoost"), new EqItem(4, "发烧友", "Audiophile") });
        EQ_GROUPS.put(98, new EqItem[] { new EqItem(0, "Knobs", "Knobs"), new EqItem(1, "自定义", "DspCustomized") });
    }

    private static void initScene() {
        SCENE_GROUPS.put(0, new SceneItem[] { new SceneItem(0, "游戏关", "GameOff"), new SceneItem(1, "游戏开", "GameOn") });
        SCENE_GROUPS.put(1, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game") });
        SCENE_GROUPS.put(2, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "影院", "Theaters") });
        SCENE_GROUPS.put(3, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "空间音频(支持头部追踪)", "SpaceTrack") });
        SCENE_GROUPS.put(4, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "空间音频开(支持头部追踪)", "SpaceOn") });
        SCENE_GROUPS.put(5, new SceneItem[] { new SceneItem(0, "蓝牙", "Bluetooth"), new SceneItem(1, "FM", "FM") });
        SCENE_GROUPS.put(6, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "空间音效", "SpaceEffect") });
        SCENE_GROUPS.put(7, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "运动", "Sport"), new SceneItem(3, "听书", "Book"), new SceneItem(4, "影院", "Theaters") });
        SCENE_GROUPS.put(8, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "空间音效", "SpaceEffect") });
        SCENE_GROUPS.put(9, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "空间音频", "Space") });
        SCENE_GROUPS.put(10, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "空间音频(支持头部追踪)", "SpaceTrack") });
        SCENE_GROUPS.put(11, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "运动", "Sport"), new SceneItem(3, "听书", "Book"), new SceneItem(4, "空间音效", "SpaceEffect") });
        SCENE_GROUPS.put(12, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "空间音效", "SpaceEffect") });
        SCENE_GROUPS.put(13, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "电影", "Movie") });
        SCENE_GROUPS.put(14, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "运动", "Sport"), new SceneItem(3, "空间音效", "SpaceEffect") });
        SCENE_GROUPS.put(15, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "耳返", "EarReturn") });
        SCENE_GROUPS.put(16, new SceneItem[] { new SceneItem(0, "FPS(FPS音效不可调)", "FPS"), new SceneItem(1, "均衡", "Balance") });
        SCENE_GROUPS.put(17, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "运动", "Sport"), new SceneItem(3, "听书", "Book"), new SceneItem(4, "影院", "Theaters") });
        SCENE_GROUPS.put(18, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "影院", "Theaters") });
        SCENE_GROUPS.put(19, new SceneItem[] { new SceneItem(0, "音乐模式", "MusicMode"), new SceneItem(1, "游戏模式", "GameMode"), new SceneItem(2, "杜比音效", "DolbyEffect") });
        SCENE_GROUPS.put(20, new SceneItem[] { new SceneItem(0, "音乐模式", "MusicMode"), new SceneItem(1, "游戏模式", "GameMode"), new SceneItem(2, "杜比音效(支持头部追踪)", "DolbyEffectTrack") });
        SCENE_GROUPS.put(21, new SceneItem[] { new SceneItem(0, "音乐模式", "MusicMode"), new SceneItem(1, "游戏模式", "GameMode"), new SceneItem(2, "专属调音", "ExclusiveTuning") });
        SCENE_GROUPS.put(22, new SceneItem[] { new SceneItem(0, "音乐", "Music"), new SceneItem(1, "游戏", "Game"), new SceneItem(2, "运动", "Sport"), new SceneItem(3, "听书", "Book"), new SceneItem(4, "影院", "Theaters") });
    }
}
