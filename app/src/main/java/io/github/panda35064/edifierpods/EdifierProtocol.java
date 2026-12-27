package io.github.panda35064.edifierpods;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Exact Edifier Connect v8.5.8 ({@code AppCode=0xEC}) command opcodes, builders,
 * and response parsers including the full 32-byte {@code 0xEC 0xD8} capability bitmap.
 */
public final class EdifierProtocol {
    // Verified CommandIndex opcodes (AppCode = 0xEC unless >= 0x100)
    public static final int CMD_PROMPT_VOL_QUERY = 0x05;
    public static final int CMD_PROMPT_VOL_SET = 0x06;
    public static final int CMD_SCENE_QUERY = 0x08;
    public static final int CMD_SCENE_SET = 0x09;
    public static final int CMD_DEVICE_EXCEPTION = 0x16;
    public static final int CMD_CHARGING_CASE_INFO_QUERY = 0x19;
    public static final int CMD_CUSTOM_EQ_QUERY = 0x43;
    public static final int CMD_CUSTOM_EQ_SET = 0x44;
    public static final int CMD_CUSTOM_EQ_RESET = 0x45;
    public static final int CMD_LHDC_QUERY = 0x37;
    public static final int CMD_LHDC_SET = 0x38;
    public static final int CMD_LDAC_QUERY = 0x48;
    public static final int CMD_LDAC_SET = 0x49;
    public static final int CMD_WIND_NOISE_QUERY = 0x5C;
    public static final int CMD_WIND_NOISE_SET = 0x5D;
    public static final int CMD_SPATIAL_AUDIO_QUERY = 0x6C;
    public static final int CMD_SPATIAL_AUDIO_SET = 0x6D;
    public static final int CMD_MULTIPOINT_QUERY = 0x7C;
    public static final int CMD_MULTIPOINT_SET = 0x7D;
    public static final int CMD_HD_CODEC_QUERY = 0x91;
    public static final int CMD_HD_CODEC_SET = 0x92;
    public static final int CMD_PAIR_RECORD_QUERY = 0xAD;
    public static final int CMD_PAIR_RECORD_CONNECT = 0xAE;
    public static final int CMD_PAIR_RECORD_DISCONNECT = 0xAF;
    public static final int CMD_PAIR_RECORD_DELETE = 0xB0;
    public static final int CMD_PROMPT_LANG_SET = 0xB8;
    public static final int CMD_PROMPT_LANG_QUERY = 0xB9;
    public static final int CMD_ANC_SET = 0xC1;
    public static final int CMD_EQ_SET = 0xC4;
    public static final int CMD_FW_VERSION_QUERY = 0xC6;
    public static final int CMD_ANC_QUERY = 0xCC;
    public static final int CMD_POWER_OFF = 0xCE;
    public static final int CMD_REPAIR = 0xCF;
    public static final int CMD_BATTERY_QUERY = 0xD0;
    public static final int CMD_AUTO_OFF_SET = 0xD1;
    public static final int CMD_AUTO_OFF_CANCEL = 0xD2;
    public static final int CMD_AUTO_OFF_QUERY = 0xD3;
    public static final int CMD_EQ_QUERY = 0xD5;
    public static final int CMD_NO_AUDIO_OFF_SET = 0xD6;
    public static final int CMD_NO_AUDIO_OFF_QUERY = 0xD7;
    public static final int CMD_CAPABILITY_QUERY = 0xD8;
    public static final int CMD_TAP_QUERY = 0xF0;
    public static final int CMD_TAP_SET = 0xF1;
    public static final int CMD_DEVICE_STATE_QUERY_F2 = 0xF2;
    public static final int CMD_LED_QUERY = 0xF7;
    public static final int CMD_LED_SET = 0xF8;
    public static final int CMD_BEEP_SWITCH_QUERY = 0xF9;
    public static final int CMD_BEEP_SWITCH_SET = 0xFA;
    public static final int CMD_IN_EAR_QUERY = 0xFB;
    public static final int CMD_IN_EAR_SET = 0xFC;
    public static final int CMD_TAP_SENSITIVITY_QUERY = 0xFD;
    public static final int CMD_TAP_SENSITIVITY_SET = 0xFE;

    // Multipoint record action types for ConfigStore.CMD_MULTIPOINT_ACTION
    public static final int MP_ACTION_CONNECT = 1;
    public static final int MP_ACTION_DISCONNECT = 2;
    public static final int MP_ACTION_DELETE = 3;

    private EdifierProtocol() {
    }

    // ==================== Capability Bitmap (0xEC 0xD8) ====================

    public static final class DeviceCapabilities {
        public final byte[] raw;
        public int ncGroupIndex;
        public int batteryDisplayType;
        public boolean supportsShowBattery;
        public boolean supportsGetBtName;
        public boolean supportsGetBtMac;
        public boolean supportsGetDeviceVersion;
        public boolean supportsDisconnectA2dp;
        public boolean supportsRepair;
        public boolean supportsNoAudioAutoOff;
        public int timerShutdownGroupIndex;
        public boolean supportsTimerShutdown;
        public boolean supportsShutdown;
        public int eqGroupIndex;
        public int tapGroupIndex;
        public boolean supportsLed;
        public boolean supportsBeepSwitch;
        public boolean supportsInEarDetect;
        public boolean supportsTapSensitive;
        public boolean supportsBeepVolume;
        public boolean supportsDeviceReset;
        public boolean supportsScene;
        public boolean supportsShowBoxBattery;
        public boolean supportsLhdc;
        public boolean supportsLdac;
        public boolean supportsWindNoise;
        public boolean supportsClearPairing;
        public boolean supportsMusicInfoCtrl; // inverted bit 4 of p[19]!
        public boolean supportsSpatialAudio;  // p[20] bit 0 (isSupportSoundSpace)
        public boolean supportsHiResWireless;
        public boolean supportsMultipoint;
        public boolean supportsHdAudioCodec;
        public boolean supportsBtPairRecord;
        public boolean supportsLhdc192;
        public boolean supportsBeepLanguage;
        public boolean supportsScreenSettings;
        public boolean supportsDeviceCustomFile;
        public boolean supportsHwaRes;
        public boolean supportsBoxBle;
        public boolean supportsDolbyAudio;
        public boolean deviceStateQueryByCmdF2;

        private DeviceCapabilities(byte[] raw) {
            this.raw = raw != null ? raw.clone() : new byte[0];
        }

        private static boolean bit(byte[] p, int idx, int shift) {
            return idx < p.length && (((p[idx] & 0xFF) >> shift) & 1) == 1;
        }

        private static int u8(byte[] p, int idx) {
            return idx < p.length ? (p[idx] & 0xFF) : 0;
        }

        public static DeviceCapabilities parse(byte[] p) {
            DeviceCapabilities c = new DeviceCapabilities(p);
            if (p == null || p.length == 0) {
                return c;
            }
            c.ncGroupIndex = u8(p, 0) & 0x0F;
            if (p.length >= 2) {
                c.batteryDisplayType = u8(p, 1);
                c.supportsShowBattery = c.batteryDisplayType != 0;
            }
            c.supportsGetBtName = bit(p, 2, 0);
            c.supportsGetBtMac = bit(p, 4, 0);
            c.supportsGetDeviceVersion = bit(p, 5, 0);
            c.supportsDisconnectA2dp = bit(p, 6, 0);
            c.supportsRepair = bit(p, 7, 0);
            c.supportsNoAudioAutoOff = bit(p, 8, 0);
            if (p.length >= 10) {
                c.timerShutdownGroupIndex = u8(p, 9);
                c.supportsTimerShutdown = c.timerShutdownGroupIndex > 0;
            }
            c.supportsShutdown = bit(p, 10, 0);
            if (p.length >= 14) {
                c.eqGroupIndex = u8(p, 13);
            }
            if (p.length >= 17) {
                c.tapGroupIndex = u8(p, 16);
            }
            c.supportsLed = bit(p, 17, 0);
            c.supportsBeepSwitch = bit(p, 17, 1);
            c.supportsInEarDetect = bit(p, 17, 2);
            c.supportsTapSensitive = bit(p, 17, 3);
            c.supportsBeepVolume = bit(p, 17, 4);
            c.supportsDeviceReset = bit(p, 17, 5);
            c.supportsScene = bit(p, 17, 6);
            c.supportsShowBoxBattery = bit(p, 17, 7);

            c.supportsLhdc = bit(p, 18, 1);
            c.supportsLdac = bit(p, 18, 2);
            c.supportsWindNoise = bit(p, 18, 4);
            c.supportsClearPairing = bit(p, 18, 6);

            // INVERTED per DeviceFunctionQueryResponse pc=0x01xx: bit 4 == 0 means supported
            if (p.length >= 20) {
                c.supportsMusicInfoCtrl = (((p[19] & 0xFF) >> 4) & 1) == 0;
            }

            c.supportsSpatialAudio = bit(p, 20, 0);
            c.supportsHiResWireless = bit(p, 20, 2);
            c.supportsMultipoint = bit(p, 20, 7);

            c.supportsHdAudioCodec = bit(p, 22, 0);
            c.supportsBtPairRecord = bit(p, 22, 6);
            c.supportsLhdc192 = bit(p, 22, 7);

            c.supportsBeepLanguage = bit(p, 23, 6);

            c.supportsScreenSettings = bit(p, 25, 7);
            c.supportsDeviceCustomFile = bit(p, 25, 7);

            c.supportsHwaRes = bit(p, 26, 0);
            c.supportsBoxBle = bit(p, 26, 2);

            c.supportsDolbyAudio = bit(p, 29, 5);
            c.deviceStateQueryByCmdF2 = bit(p, 29, 6);
            return c;
        }
    }

    // ==================== Response Models ====================

    public static final class AncState {
        public final int groupIndex;
        public final int ancConfigIndex;
        public final int gainDb; // Integer.MIN_VALUE if absent

        public AncState(int groupIndex, int ancConfigIndex, int gainDb) {
            this.groupIndex = groupIndex;
            this.ancConfigIndex = ancConfigIndex;
            this.gainDb = gainDb;
        }

        public boolean hasGain() {
            return gainDb != Integer.MIN_VALUE;
        }
    }

    public static final class HdCodecState {
        public final int groupIndex;
        public final int ldacMode;
        public final int lhdcMode;
        public final int modeIndex;

        public HdCodecState(int groupIndex, int modeIndex) {
            this(groupIndex, modeIndex, 0);
        }

        public HdCodecState(int groupIndex, int ldacMode, int lhdcMode) {
            this.groupIndex = groupIndex;
            this.ldacMode = ldacMode;
            this.lhdcMode = lhdcMode;
            EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(groupIndex);
            this.modeIndex = (groupIndex > 0 && spec.supportsLhdc && !spec.supportsLdac) ? lhdcMode : ldacMode;
        }
    }

    public static final class MultipointState {
        public final boolean isIndexed;
        public final int index;
        public final boolean enabled;
        public final boolean restartRequired;
        public final boolean mutuallyExclusiveWithHd;

        public MultipointState(boolean isIndexed, int index, boolean enabled,
                               boolean restartRequired, boolean mutuallyExclusiveWithHd) {
            this.isIndexed = isIndexed;
            this.index = index;
            this.enabled = enabled;
            this.restartRequired = restartRequired;
            this.mutuallyExclusiveWithHd = mutuallyExclusiveWithHd;
        }
    }

    public static final class SceneState {
        public final int sceneIndex;
        public final int groupIndex;

        public SceneState(int sceneIndex, int groupIndex) {
            this.sceneIndex = sceneIndex;
            this.groupIndex = groupIndex;
        }
    }

    public static final class CustomEqBand {
        public int index;
        public int filterMode;
        public int freqHz;
        public float gainDb;
        public float qFactor;

        public CustomEqBand(int index, int filterMode, int freqHz, float gainDb, float qFactor) {
            this.index = index;
            this.filterMode = filterMode;
            this.freqHz = freqHz;
            this.gainDb = gainDb;
            this.qFactor = qFactor;
        }
    }

    public static final class CustomEqState {
        public final int groupIndex;
        public final int eqIndex;
        public final List<CustomEqBand> bands;

        public CustomEqState(int groupIndex, int eqIndex, List<CustomEqBand> bands) {
            this.groupIndex = groupIndex;
            this.eqIndex = eqIndex;
            this.bands = bands != null ? bands : new ArrayList<>();
        }
    }

    public static String serializeCustomEqBands(List<CustomEqBand> bands) {
        if (bands == null || bands.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (CustomEqBand b : bands) {
            if (sb.length() > 0) sb.append(';');
            sb.append(b.index).append('~')
                    .append(b.filterMode).append('~')
                    .append(b.freqHz).append('~')
                    .append(Math.round(b.gainDb * 10f)).append('~')
                    .append(Math.round(b.qFactor * 10f));
        }
        return sb.toString();
    }

    public static List<CustomEqBand> parseCustomEqBandsCompact(String raw, int groupIndex) {
        List<CustomEqBand> out = new ArrayList<>();
        if (raw != null && !raw.trim().isEmpty()) {
            String[] recs = raw.split(";");
            for (String r : recs) {
                String[] f = r.split("~", -1);
                if (f.length < 5) continue;
                try {
                    out.add(new CustomEqBand(
                            Integer.parseInt(f[0].trim()),
                            Integer.parseInt(f[1].trim()),
                            Integer.parseInt(f[2].trim()),
                            Integer.parseInt(f[3].trim()) / 10f,
                            Integer.parseInt(f[4].trim()) / 10f
                    ));
                } catch (Throwable ignored) {
                }
            }
        }
        if (out.isEmpty()) {
            EdifierProtocolGroups.CustomEqGroupSpec spec = EdifierProtocolGroups.getCustomEqSpec(groupIndex, 4);
            for (int i = 0; i < spec.bandCount; i++) {
                out.add(new CustomEqBand(i, 0, spec.defFreq(i), 0f, spec.qDefault));
            }
        }
        return out;
    }

    public static final class PairingRecord {
        public final String mac;
        public final String name;
        public final boolean connected;

        public PairingRecord(String mac, String name, boolean connected) {
            this.mac = mac != null ? mac : "";
            this.name = name != null ? name : "";
            this.connected = connected;
        }
    }

    public static final class PairingRecordList {
        public final int maxCount;
        public final int connectedCount;
        public final List<PairingRecord> records;

        public PairingRecordList(int maxCount, int connectedCount, List<PairingRecord> records) {
            this.maxCount = maxCount;
            this.connectedCount = connectedCount;
            this.records = records != null ? records : new ArrayList<>();
        }

        public String serializeCompact() {
            StringBuilder sb = new StringBuilder();
            for (PairingRecord r : records) {
                if (sb.length() > 0) sb.append(';');
                String safeName = r.name.replace("~", " ").replace(";", " ").replace("|", " ").trim();
                sb.append(r.mac).append('~').append(safeName).append('~').append(r.connected ? '1' : '0');
            }
            return sb.toString();
        }
    }

    public static final class BatteryReading {
        public final boolean isTws;
        public final int single;
        public final int left;
        public final int right;
        public final int box;

        public BatteryReading(boolean isTws, int single, int left, int right, int box) {
            this.isTws = isTws;
            this.single = single;
            this.left = left;
            this.right = right;
            this.box = box;
        }
    }

    public static final class DeviceStateReading {
        public final int peerType;
        public final boolean isTws;
        public final int left;
        public final int right;
        public final int box;
        public final boolean leftOnline;
        public final boolean rightOnline;
        public final boolean caseCharging;
        public final boolean caseStateKnown;
        public final int single;
        public final boolean singleCharging;
        public final boolean singleChargingKnown;
        public final boolean ancAvailableKnown;
        public final boolean ancAvailable;
        public final int inEarState; // -1 if absent

        public DeviceStateReading(
                int peerType,
                boolean isTws,
                int left,
                int right,
                int box,
                boolean leftOnline,
                boolean rightOnline,
                boolean caseCharging,
                boolean caseStateKnown,
                int single,
                boolean singleCharging,
                boolean singleChargingKnown,
                boolean ancAvailableKnown,
                boolean ancAvailable,
                int inEarState
        ) {
            this.peerType = peerType;
            this.isTws = isTws;
            this.left = left;
            this.right = right;
            this.box = box;
            this.leftOnline = leftOnline;
            this.rightOnline = rightOnline;
            this.caseCharging = caseCharging;
            this.caseStateKnown = caseStateKnown;
            this.single = single;
            this.singleCharging = singleCharging;
            this.singleChargingKnown = singleChargingKnown;
            this.ancAvailableKnown = ancAvailableKnown;
            this.ancAvailable = ancAvailable;
            this.inEarState = inEarState;
        }
    }

    // ==================== Payload Builders ====================

    public static byte[] buildEmpty() {
        return new byte[0];
    }

    public static byte[] buildAncSet(int groupIndex, int ancConfigIndex, Integer gainDb) {
        if (gainDb != null) {
            return new byte[]{
                    (byte) (groupIndex & 0xFF),
                    (byte) (ancConfigIndex & 0xFF),
                    (byte) (gainDb & 0xFF)
            };
        }
        return new byte[]{
                (byte) (groupIndex & 0xFF),
                (byte) (ancConfigIndex & 0xFF)
        };
    }

    public static byte[] buildWindNoiseSet(boolean enabled) {
        return new byte[]{(byte) (enabled ? 1 : 0)};
    }

    public static byte[] buildSpatialAudioSet(boolean enabled) {
        return new byte[]{(byte) (enabled ? 1 : 0)};
    }

    public static byte[] buildSceneSet(int groupIndex, int sceneIndex, boolean includeGroup) {
        if (includeGroup) {
            return new byte[]{(byte) (groupIndex & 0xFF), (byte) (sceneIndex & 0xFF)};
        }
        return new byte[]{(byte) (sceneIndex & 0xFF)};
    }

    public static byte[] buildEqSet(int eqConfigIndex) {
        return new byte[]{(byte) (eqConfigIndex & 0xFF)};
    }

    public static byte[] buildCustomEqSet(int bandIndex, int freqHz, int rawGainDb) {
        return new byte[]{
                (byte) (bandIndex & 0xFF),
                (byte) ((freqHz >> 8) & 0xFF),
                (byte) (freqHz & 0xFF),
                (byte) (rawGainDb & 0xFF)
        };
    }

    public static byte[] buildCustomEqSetBand(
            int groupIndex, int eqIndex, int bandIndex, int filterMode, int freqHz, float gainDb, float qFactor) {
        EdifierProtocolGroups.CustomEqGroupSpec spec = EdifierProtocolGroups.getCustomEqSpec(groupIndex, 4);
        float clampedGain = Math.max(spec.minGain, Math.min(spec.maxGain, gainDb));
        float steps = (spec.maxGain - spec.minGain) / spec.gainStep;
        float ratio = (clampedGain - spec.minGain) / Math.max(0.0001f, (spec.maxGain - spec.minGain));
        int rawGain = Math.round(steps * ratio * spec.gainRawScale);
        int clampedFreq = Math.max(spec.minFreq(bandIndex), Math.min(spec.maxFreq(bandIndex), freqHz));
        if (spec.bytesPerBand == 6) {
            int qByte = Math.round(Math.max(spec.qMin, Math.min(spec.qMax, qFactor)) * 10f);
            return new byte[]{
                    (byte) (bandIndex & 0xFF),
                    (byte) (filterMode == 1 ? 1 : 0),
                    (byte) ((clampedFreq >> 8) & 0xFF),
                    (byte) (clampedFreq & 0xFF),
                    (byte) (rawGain & 0xFF),
                    (byte) (qByte & 0xFF)
            };
        }
        if (spec.hasEqIndexPrefix) {
            return new byte[]{
                    (byte) (eqIndex & 0xFF),
                    (byte) (bandIndex & 0xFF),
                    (byte) ((clampedFreq >> 8) & 0xFF),
                    (byte) (clampedFreq & 0xFF),
                    (byte) (rawGain & 0xFF)
            };
        }
        return new byte[]{
                (byte) (bandIndex & 0xFF),
                (byte) ((clampedFreq >> 8) & 0xFF),
                (byte) (clampedFreq & 0xFF),
                (byte) (rawGain & 0xFF)
        };
    }

    public static byte[] buildLdacSet(int modeValue) {
        return new byte[]{(byte) (modeValue & 0xFF)};
    }

    public static byte[] buildLhdcSet(int modeValue) {
        return new byte[]{(byte) (modeValue & 0xFF)};
    }

    public static byte[] buildLedSet(boolean enabled) {
        return new byte[]{(byte) (enabled ? 1 : 0)};
    }

    public static byte[] buildBeepSwitchSet(boolean enabled) {
        return new byte[]{(byte) (enabled ? 1 : 0)};
    }

    public static byte[] buildPromptLangSet(int langIndex) {
        return new byte[]{(byte) (langIndex & 0xFF)};
    }

    public static byte[] buildHdCodecSet(int modeValue) {
        return buildHdCodecSet(0, modeValue, 0);
    }

    public static byte[] buildHdCodecSet(int groupIndex, int modeValue) {
        if (groupIndex > 0) {
            EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(groupIndex);
            if (spec.supportsLhdc && !spec.supportsLdac) {
                return buildHdCodecSet(groupIndex, 0, modeValue);
            }
        }
        return buildHdCodecSet(groupIndex, modeValue, 0);
    }

    /**
     * Builds {@code 0xEC 0x92} ({@code HighDefinitionAudioCodecSet}) payload matching EC v8.5.8
     * {@code HighDefinitionAudioCodecCodec.encode()}:
     * <ul>
     *   <li>Dual-codec groups ({@code G1, G2, G3, G5, G6, G11}): 3 bytes {@code [group, ldacMode, lhdcMode]}</li>
     *   <li>LHDC-only groups ({@code G7, G10, G13, G18}): 2 bytes {@code [group, lhdcMode]}</li>
     *   <li>LDAC-only groups ({@code G4, G8, G9, G12, G14..G17}): 2 bytes {@code [group, ldacMode]}</li>
     * </ul>
     */
    public static byte[] buildHdCodecSet(int groupIndex, int ldacMode, int lhdcMode) {
        if (groupIndex <= 0) {
            return new byte[]{(byte) (ldacMode & 0xFF)};
        }
        EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(groupIndex);
        if (spec.isDualCodec()) {
            return new byte[]{
                    (byte) (groupIndex & 0xFF),
                    (byte) (ldacMode & 0xFF),
                    (byte) (lhdcMode & 0xFF)
            };
        }
        if (spec.supportsLhdc) {
            return new byte[]{(byte) (groupIndex & 0xFF), (byte) (lhdcMode & 0xFF)};
        }
        return new byte[]{(byte) (groupIndex & 0xFF), (byte) (ldacMode & 0xFF)};
    }

    public static byte[] buildMultipointSetLegacy(boolean enabled) {
        return new byte[]{(byte) (enabled ? 2 : 1)};
    }

    public static byte[] buildMultipointSetIndexed(int index, boolean enabled) {
        return new byte[]{(byte) (index & 0xFF), (byte) (enabled ? 1 : 0)};
    }

    public static byte[] buildMultipointSet(boolean isIndexed, int index, boolean enabled) {
        if (isIndexed && index >= 0) {
            return buildMultipointSetIndexed(index, enabled);
        }
        return buildMultipointSetLegacy(enabled);
    }

    public static byte[] buildPairRecordAction(String targetMac) {
        byte[] mac = EdifierDeviceDetector.parseMacBytes(targetMac);
        return mac != null ? mac : new byte[0];
    }

    public static byte[] buildPromptVolumeSet(int volume) {
        int v = Math.max(0, Math.min(15, volume));
        return new byte[]{(byte) v};
    }

    public static byte[] buildInEarSet(int groupIndex, int modeIndex) {
        return new byte[]{(byte) (groupIndex & 0xFF), (byte) (modeIndex & 0xFF)};
    }

    public static byte[] buildTapQuery(int optionType) {
        return new byte[]{(byte) (optionType & 0xFF)};
    }

    public static byte[] buildTapSet(int optionType, int funcIndex, int childIndex) {
        if (childIndex >= 0) {
            return new byte[]{(byte) (optionType & 0xFF), (byte) (funcIndex & 0xFF), (byte) (childIndex & 0xFF)};
        }
        return new byte[]{(byte) (optionType & 0xFF), (byte) (funcIndex & 0xFF)};
    }

    public static byte[] buildTapSensitivitySet(int sensitivityIndex) {
        return new byte[]{3, (byte) (sensitivityIndex & 0xFF)};
    }

    public static byte[] buildAutoOffSet(int minutes) {
        int m = Math.max(0, Math.min(0xFFFF, minutes));
        return new byte[]{(byte) ((m >> 8) & 0xFF), (byte) (m & 0xFF)};
    }

    public static byte[] buildNoAudioAutoOffSet(boolean enabled) {
        return new byte[]{(byte) (enabled ? 1 : 0)};
    }

    // ==================== Response Parsers ====================

    public static BatteryReading parseBattery(byte[] p) {
        if (p == null || p.length == 0) {
            return null;
        }
        if (p.length == 1) {
            int val = p[0] & 0xFF;
            if (val > 100 && val != 0xFF) val = 100;
            return new BatteryReading(false, val == 0xFF ? -1 : val, -1, -1, -1);
        }
        if (p.length >= 2) {
            // Common TWS format: [left, right, optional box] or [0x00, single]
            int b0 = p[0] & 0xFF;
            int b1 = p[1] & 0xFF;
            int b2 = p.length >= 3 ? (p[2] & 0xFF) : 0xFF;
            int left = (b0 <= 100) ? b0 : -1;
            int right = (b1 <= 100) ? b1 : -1;
            int box = (b2 <= 100) ? b2 : -1;
            if (left >= 0 || right >= 0) {
                return new BatteryReading(true, -1, left, right, box);
            }
            if (b1 <= 100) {
                return new BatteryReading(false, b1, -1, -1, -1);
            }
        }
        return null;
    }

    public static AncState parseAncResponse(byte[] p) {
        if (p == null || p.length == 0) {
            return null;
        }
        if (p.length == 1) {
            return new AncState(0, p[0] & 0xFF, Integer.MIN_VALUE);
        }
        int group = p[0] & 0xFF;
        int idx = p[1] & 0xFF;
        int gain = p.length >= 3 ? p[2] : Integer.MIN_VALUE;
        return new AncState(group, idx, gain);
    }

    public static boolean parseBool(byte[] p) {
        return p != null && p.length > 0 && (p[0] & 0xFF) == 1;
    }

    public static int parseU8(byte[] p, int defaultVal) {
        return (p != null && p.length > 0) ? (p[0] & 0xFF) : defaultVal;
    }

    public static int parseAutoOffMinutes(byte[] p) {
        if (p == null || p.length == 0) return 0;
        if (p.length == 1) return p[0] & 0xFF;
        return ((p[0] & 0xFF) << 8) | (p[1] & 0xFF);
    }

    public static int parseSceneIndex(byte[] p) {
        SceneState ss = parseSceneResponse(p);
        return ss != null ? ss.sceneIndex : -1;
    }

    public static SceneState parseSceneResponse(byte[] p) {
        if (p == null || p.length == 0) return null;
        int sceneIdx = p[0] & 0xFF;
        int groupIdx = p.length >= 2 ? (p[1] & 0xFF) : 0;
        return new SceneState(sceneIdx, groupIdx);
    }

    public static HdCodecState parseHdCodecResponse(byte[] p) {
        if (p == null || p.length == 0) return null;
        if (p.length == 1) {
            return new HdCodecState(0, p[0] & 0xFF, 0);
        }
        int groupIndex = p[0] & 0xFF;
        EdifierProtocolGroups.HdCodecGroupSpec spec = EdifierProtocolGroups.getHdCodecSpec(groupIndex);
        if (spec.isDualCodec()) {
            int ldac = p[1] & 0xFF;
            int lhdc = p.length >= 3 ? (p[2] & 0xFF) : 0;
            return new HdCodecState(groupIndex, ldac, lhdc);
        }
        if (spec.supportsLhdc) {
            return new HdCodecState(groupIndex, 0, p[1] & 0xFF);
        }
        return new HdCodecState(groupIndex, p[1] & 0xFF, 0);
    }

    public static CustomEqState parseCustomEqResponse(byte[] p) {
        if (p == null || p.length < 2) return null;
        int groupIndex = p[0] & 0xFF;
        int count = p[1] & 0xFF;
        if (count <= 0 || count > 16) return null;
        EdifierProtocolGroups.CustomEqGroupSpec spec = EdifierProtocolGroups.getCustomEqSpec(groupIndex, count);
        int prefixOffset = spec.hasEqIndexPrefix ? 1 : 0;
        int dataStart = 2 + prefixOffset;
        int eqIndex = (spec.hasEqIndexPrefix && p.length > 2) ? (p[2] & 0xFF) : 0;
        int expectedLen = dataStart + count * spec.bytesPerBand;
        if (p.length < expectedLen) {
            return null;
        }
        List<CustomEqBand> bands = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int off = dataStart + i * spec.bytesPerBand;
            int idx = p[off++] & 0xFF;
            int filterMode = 0;
            if (spec.bytesPerBand == 6) {
                int rawFilter = p[off++] & 0xFF;
                filterMode = (rawFilter == 0 || rawFilter == 2) ? 0 : 1;
            }
            int freqHz = ((p[off] & 0xFF) << 8) | (p[off + 1] & 0xFF);
            off += 2;
            int rawGain = p[off++] & 0xFF;
            float steps = (spec.maxGain - spec.minGain) / spec.gainStep;
            float norm = (spec.gainRawScale > 1 ? (rawGain / (float) spec.gainRawScale) : rawGain) / Math.max(1f, steps);
            float gainDb = Math.round((spec.minGain + (spec.maxGain - spec.minGain) * norm) * 10f) / 10f;
            float qFactor = spec.qDefault;
            if (spec.bytesPerBand == 6 && spec.hasQ) {
                qFactor = (p[off] & 0xFF) / 10f;
                if (qFactor < spec.qMin || qFactor > spec.qMax) {
                    qFactor = spec.qDefault;
                }
            }
            bands.add(new CustomEqBand(idx, filterMode, freqHz, gainDb, qFactor));
        }
        return new CustomEqState(groupIndex, eqIndex, bands);
    }

    public static MultipointState parseMultipointState(byte[] p) {
        if (p == null || p.length == 0) return null;
        if (p.length == 1) {
            int v = p[0] & 0xFF;
            if (v != 1 && v != 2) return null;
            return new MultipointState(false, -1, v == 2, true, true);
        }
        int idx = p[0] & 0xFF;
        int raw = p[1] & 0xFF;
        if (raw != 0 && raw != 1) return null;
        boolean restart = (idx == 0 || idx == 2 || idx == 0xFF);
        boolean mutexHd = (idx == 0 || idx == 1);
        return new MultipointState(true, idx, raw == 1, restart, mutexHd);
    }

    public static boolean parseMultipoint(byte[] p) {
        MultipointState st = parseMultipointState(p);
        return st != null && st.enabled;
    }

    public static int parseDeviceExceptionCode(byte[] p) {
        if (p == null || p.length == 0) return -1;
        return p[0] & 0xFF;
    }

    public static String describeDeviceException(int code) {
        switch (code) {
            case 1:
                return "仅在双耳均在线的情况下可用";
            case 2:
                return "请将一只耳机放入充电盒后再试";
            case 3:
                return "当前连接状态下无法开启该功能";
            case 4:
                return "双设备连接开启时无法开启高清音频编码，请先关闭双设备连接";
            case 5:
                return "当前场景下无法执行该操作";
            case 7:
                return "空间音频模式下暂不支持调整均衡器";
            case 8:
                return "当前功能与高清音频编码互斥，请先关闭 LDAC / LHDC 后再试";
            default:
                return "耳机拒绝了该操作（异常码 " + code + "）";
        }
    }

    private static boolean inRange1To100(int v) {
        return v >= 1 && v <= 100;
    }

    /**
     * Parses {@code 0xEC 0xF2} ({@code DeviceStateQueryResponse}) matching EC v8.5.8
     * {@code CommandParseManager} bytecode offsets {@code [0245..047f]}.
     */
    public static DeviceStateReading parseDeviceStateF2(byte[] p) {
        if (p == null || p.length < 3) {
            return null;
        }
        int peer = p[0] & 0xFF;
        int b1 = p[1] & 0xFF;
        int b2 = p[2] & 0xFF;
        int b3 = p.length >= 6 ? (p[3] & 0xFF) : -1;
        int b4 = p.length >= 6 ? (p[4] & 0xFF) : -1;
        int inEarRaw = (p.length == 4) ? (p[3] & 0xFF) : (p.length >= 6 ? (p[5] & 0xFF) : -1);

        if (peer == 1 || peer == 2 || peer == 3 || peer == 8 || peer == 9) {
            boolean leftOnline = (peer == 1 || peer == 3 || peer == 8);
            boolean rightOnline = (peer == 2 || peer == 3 || peer == 9);
            int left = (leftOnline && inRange1To100(b1)) ? b1 : -1;
            int right = (rightOnline && inRange1To100(b2)) ? b2 : -1;
            boolean caseStateKnown = (b4 == 1 || b4 == 2 || b4 == 3);
            boolean caseCharging = (b4 == 1);
            int box = (p.length >= 6 && b4 != 3 && inRange1To100(b3)) ? b3 : -1;
            boolean ancAvailKnown = inEarRaw >= 0;
            boolean ancAvail = ancAvailKnown && (((inEarRaw >> 4) & 0x0F) == 1);
            int inEarState = ancAvailKnown ? (inEarRaw & 0x0F) : -1;
            return new DeviceStateReading(
                    peer, true,
                    left, right, box, leftOnline, rightOnline,
                    caseCharging, caseStateKnown,
                    -1, false, false,
                    ancAvailKnown, ancAvail, inEarState
            );
        }

        if (peer == 4) {
            int single = -1;
            if (p.length >= 6 && inRange1To100(b3)) {
                single = b3;
            } else if (inRange1To100(b1)) {
                single = b1;
            }
            int chargeState = p.length >= 5 ? (p[4] & 0xFF) : -1;
            boolean chgKnown = (chargeState == 1 || chargeState == 2);
            boolean charging = (chargeState == 1);
            int inEarState = (inEarRaw >= 0) ? (inEarRaw & 0x0F) : -1;
            return new DeviceStateReading(
                    peer, false,
                    -1, -1, -1, false, false,
                    false, false,
                    single, charging, chgKnown,
                    false, false, inEarState
            );
        }

        if (peer == 5 || peer == 6 || peer == 7) {
            int left = inRange1To100(b1) ? b1 : -1;
            int right = inRange1To100(b2) ? b2 : -1;
            int single = (p.length >= 6 && inRange1To100(b3)) ? b3 : -1;
            return new DeviceStateReading(
                    peer, true,
                    left, right, -1, left >= 0, right >= 0,
                    false, false,
                    single, false, false,
                    false, false, -1
            );
        }

        if (peer == 10) {
            int left = inRange1To100(b1) ? b1 : -1;
            int right = inRange1To100(b2) ? b2 : -1;
            int single = (p.length >= 6 && inRange1To100(b3)) ? b3 : -1;
            boolean chgKnown = b4 >= 0;
            boolean charging = chgKnown && ((b4 & 0x01) != 0);
            return new DeviceStateReading(
                    peer, false,
                    left, right, -1, left >= 0, right >= 0,
                    false, false,
                    single, charging, chgKnown,
                    false, false, -1
            );
        }

        return null;
    }

    public static String parseFirmwareVersion(byte[] p) {
        if (p == null || p.length == 0) return "";
        int end = p.length;
        while (end > 0 && p[end - 1] == 0) {
            end--;
        }
        boolean asciiWithDigit = (end > 0);
        boolean hasDigit = false;
        for (int i = 0; i < end; i++) {
            int v = p[i] & 0xFF;
            if (v < 0x21 || v > 0x7E) {
                asciiWithDigit = false;
                break;
            }
            if (v >= '0' && v <= '9') {
                hasDigit = true;
            }
        }
        if (asciiWithDigit && hasDigit && end >= 3) {
            String s = new String(p, 0, end, StandardCharsets.UTF_8).trim();
            return s.isEmpty() ? "" : (s.startsWith("v") || s.startsWith("V") ? s : "v" + s);
        }
        StringBuilder sb = new StringBuilder("v");
        for (int i = 0; i < Math.min(4, p.length); i++) {
            if (i > 0) sb.append('.');
            sb.append(p[i] & 0xFF);
        }
        return sb.toString();
    }

    public static PairingRecordList parsePairingRecords(byte[] p) {
        List<PairingRecord> list = new ArrayList<>();
        if (p == null || p.length < 2) {
            return new PairingRecordList(0, 0, list);
        }
        int maxCount = p[0] & 0xFF;
        int connectedCount = p[1] & 0xFF;
        int pos = 2;
        int idx = 0;
        while (pos < p.length) {
            int recLen = p[pos++] & 0xFF;
            if (recLen < 6 || pos + recLen > p.length) {
                break;
            }
            int nameLen = recLen - 6;
            byte[] nameBytes = Arrays.copyOfRange(p, pos, pos + nameLen);
            String name = new String(nameBytes, StandardCharsets.UTF_8).trim();
            pos += nameLen;
            String mac = EdifierDeviceDetector.formatMac(p, pos);
            pos += 6;
            list.add(new PairingRecord(mac, name, idx < connectedCount));
            idx++;
        }
        return new PairingRecordList(maxCount, connectedCount, list);
    }

    public static String parseChargingCaseMac(byte[] p) {
        if (p == null || p.length < 6) {
            return null;
        }
        return EdifierDeviceDetector.formatMac(p, 0);
    }
}
