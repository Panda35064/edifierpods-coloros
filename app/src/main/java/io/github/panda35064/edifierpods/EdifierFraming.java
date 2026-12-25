package io.github.panda35064.edifierpods;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Exact wire-level framing, checksum, XOR encryption, and streaming resync parser
 * verified from Edifier Connect v8.5.8 ({@code CommandVersionCode}, {@code CommandHeaderCode},
 * {@code CommandAppCode}, {@code EncryptionCode}, {@code CommandCryptUtil}).
 *
 * <ul>
 *   <li><b>V2 Frame</b> (243 modern models including Fit900NB Turbo):
 *       TX {@code [0xAA, 0xEC|0xED, cmd, len_hi, len_lo, payload_enc..., sum8]}
 *       RX {@code [0xBB|0xCC, 0xEC|0xED, cmd, len_hi, len_lo, payload_enc..., sum8]}
 *       Total length = {@code len + 6}. {@code sum8 = sum(bytes[0..end-2]) & 0xFF}.
 *       For {@code Encryption10} (mask {@code 0xA5}), ONLY the payload bytes are XORed with
 *       {@code 0xA5}; header, appCode, cmd, and 2-byte big-endian length stay plain.</li>
 *   <li><b>V1 Frame</b> (23 legacy models):
 *       TX {@code [0xAA, len(=payload.len+1), cmd, payload..., sum16_hi, sum16_lo]}
 *       RX {@code [0xBB|0xCC, len(=payload.len+1), cmd, payload..., sum16_hi, sum16_lo]}
 *       Total length = {@code len + 4}. {@code sum16 = (0x2019 + sum(bytes[0..end-3])) & 0xFFFF}.</li>
 * </ul>
 */
public final class EdifierFraming {
    public static final int HEADER_TX = 0xAA;
    public static final int HEADER_RX = 0xBB;
    public static final int HEADER_RX_OLD = 0xCC;

    public static final int APP_EC = 0xEC; // full index 0x000..0x0FF
    public static final int APP_ED = 0xED; // full index 0x100..0x1FF

    public static final int PROTO_AUTO = 0;
    public static final int PROTO_V1 = 1;
    public static final int PROTO_V2 = 2;

    public static final int MASK_PLAIN = 0x00;
    public static final int MASK_XOR_A5 = 0xA5;
    public static final int ENC_CONFIG_PLAIN = 0;
    public static final int ENC_CONFIG_XOR = 16; // 0x10

    public static final int V1_CHECKSUM_SEED = 0x2019;
    public static final int MAX_PAYLOAD_LEN = 1024;

    private EdifierFraming() {
    }

    public static final class Frame {
        public final int header;
        public final int protocolVersion;
        public final int appCode;      // 0xEC or 0xED for V2; 0xEC for V1
        public final int cmd;          // wire byte 0x00..0xFF
        public final int fullCmd;      // cmd for 0xEC; 0x100 + cmd for 0xED
        public final int xorMask;      // 0x00 or 0xA5
        public final byte[] payload;   // decrypted payload bytes

        public Frame(int header, int protocolVersion, int appCode, int cmd, int xorMask, byte[] payload) {
            this.header = header & 0xFF;
            this.protocolVersion = protocolVersion;
            this.appCode = appCode & 0xFF;
            this.cmd = cmd & 0xFF;
            this.fullCmd = (this.appCode == APP_ED) ? (0x100 + this.cmd) : this.cmd;
            this.xorMask = xorMask & 0xFF;
            this.payload = payload != null ? payload : new byte[0];
        }

        public String toHex() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("%02X %02X %02X", header, appCode, cmd));
            for (byte b : payload) {
                sb.append(String.format(" %02X", b & 0xFF));
            }
            return sb.toString();
        }
    }

    /**
     * Builds a V2 frame: {@code [0xAA, appCode, cmd, len_hi, len_lo, payload^mask..., sum8]}.
     * Accepts either wire {@code cmd} with explicit {@code appCode} or {@code fullCmd >= 0x100}.
     */
    public static byte[] buildV2Frame(int fullCmd, byte[] payload, int xorMask) {
        int appCode = fullCmd >= 0x100 ? APP_ED : APP_EC;
        int cmd = fullCmd & 0xFF;
        return buildV2Frame(HEADER_TX, appCode, cmd, payload, xorMask);
    }

    public static byte[] buildV2Frame(int header, int appCode, int cmd, byte[] payload, int xorMask) {
        byte[] p = payload != null ? payload : new byte[0];
        int mask = xorMask & 0xFF;
        int len = p.length;
        byte[] out = new byte[5 + len + 1];
        out[0] = (byte) (header & 0xFF);
        out[1] = (byte) (appCode & 0xFF);
        out[2] = (byte) (cmd & 0xFF);
        out[3] = (byte) ((len >> 8) & 0xFF);
        out[4] = (byte) (len & 0xFF);
        for (int i = 0; i < len; i++) {
            out[5 + i] = (byte) ((p[i] & 0xFF) ^ mask);
        }
        int sum = 0;
        for (int i = 0; i < out.length - 1; i++) {
            sum += (out[i] & 0xFF);
        }
        out[out.length - 1] = (byte) (sum & 0xFF);
        return out;
    }

    /**
     * Builds a V1 frame: {@code [0xAA, len(=p.len+1), cmd, p..., sum16_hi, sum16_lo]}
     * with initial checksum seed {@code 0x2019}.
     */
    public static byte[] buildV1Frame(int cmd, byte[] payload) {
        return buildV1Frame(HEADER_TX, cmd, payload);
    }

    public static byte[] buildV1Frame(int header, int cmd, byte[] payload) {
        byte[] p = payload != null ? payload : new byte[0];
        int bodyLen = p.length + 1;
        byte[] out = new byte[3 + p.length + 2];
        out[0] = (byte) (header & 0xFF);
        out[1] = (byte) (bodyLen & 0xFF);
        out[2] = (byte) (cmd & 0xFF);
        System.arraycopy(p, 0, out, 3, p.length);
        int sum = V1_CHECKSUM_SEED;
        for (int i = 0; i < out.length - 2; i++) {
            sum += (out[i] & 0xFF);
        }
        out[out.length - 2] = (byte) ((sum >> 8) & 0xFF);
        out[out.length - 1] = (byte) (sum & 0xFF);
        return out;
    }

    /** Builds a TX frame using the negotiated protocol version and XOR mask. */
    public static byte[] buildTxFrame(int protocolVersion, int xorMask, int fullCmd, byte[] payload) {
        if (protocolVersion == PROTO_V1) {
            return buildV1Frame(fullCmd & 0xFF, payload);
        }
        return buildV2Frame(fullCmd, payload, xorMask);
    }

    public static int xorMaskFromConfig(int encryptionMethod) {
        return encryptionMethod == ENC_CONFIG_XOR ? MASK_XOR_A5 : MASK_PLAIN;
    }

    /**
     * Sliding-window stream parser handling partial reads, coalesced frames, leading noise,
     * V2 (0xEC/0xED + 2-byte BE length + sum8, payload-only XOR 0x00/0xA5), and V1 (0x2019 sum16).
     * For {@code pv=NONE} (auto) or unknown mask, automatically remembers the first valid frame.
     */
    public static final class StreamParser {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
        private volatile int preferredProtocol;
        private volatile int preferredMask;
        private volatile int detectedProtocol = -1;
        private volatile int detectedMask = -1;

        public StreamParser(int preferredProtocol, int preferredMask) {
            this.preferredProtocol = preferredProtocol;
            this.preferredMask = preferredMask & 0xFF;
        }

        public void setPreferred(int protocol, int mask) {
            this.preferredProtocol = protocol;
            this.preferredMask = mask & 0xFF;
        }

        public int getDetectedProtocol() {
            return detectedProtocol > 0 ? detectedProtocol : preferredProtocol;
        }

        public int getDetectedMask() {
            return detectedMask >= 0 ? detectedMask : preferredMask;
        }

        public synchronized void reset() {
            buf.reset();
        }

        public synchronized List<Frame> feed(byte[] chunk, int offset, int length) {
            List<Frame> out = new ArrayList<>();
            if (chunk == null || length <= 0) {
                return out;
            }
            buf.write(chunk, offset, length);
            byte[] data = buf.toByteArray();
            int pos = 0;

            while (pos < data.length) {
                int hdr = data[pos] & 0xFF;
                if (hdr != HEADER_RX && hdr != HEADER_RX_OLD && hdr != HEADER_TX) {
                    pos++;
                    continue;
                }
                int avail = data.length - pos;
                if (avail < 5) {
                    break; // Wait for more bytes (V1 min=5, V2 min=6)
                }

                Frame matched = null;
                int consumed = 0;
                boolean needMore = false;

                // 1) Try V2: [hdr, 0xEC|0xED, cmd, len_hi, len_lo, payload..., sum8]
                if (preferredProtocol != PROTO_V1) {
                    int appCode = data[pos + 1] & 0xFF;
                    if (appCode == APP_EC || appCode == APP_ED) {
                        if (avail < 6) {
                            needMore = true;
                        } else {
                            int cmd = data[pos + 2] & 0xFF;
                            int pLen = ((data[pos + 3] & 0xFF) << 8) | (data[pos + 4] & 0xFF);
                            if (pLen <= MAX_PAYLOAD_LEN) {
                                int frameLen = pLen + 6;
                                if (avail < frameLen) {
                                    needMore = true;
                                } else {
                                    int sum = 0;
                                    for (int i = 0; i < frameLen - 1; i++) {
                                        sum += (data[pos + i] & 0xFF);
                                    }
                                    int gotSum = data[pos + frameLen - 1] & 0xFF;
                                    if ((sum & 0xFF) == gotSum) {
                                        int mask = resolveXorMask(appCode, cmd, data, pos + 5, pLen);
                                        byte[] payload = new byte[pLen];
                                        for (int i = 0; i < pLen; i++) {
                                            payload[i] = (byte) ((data[pos + 5 + i] & 0xFF) ^ mask);
                                        }
                                        matched = new Frame(hdr, PROTO_V2, appCode, cmd, mask, payload);
                                        consumed = frameLen;
                                    }
                                }
                            }
                        }
                    }
                }

                // 2) Try V1: [hdr, len(=p.len+1), cmd, p..., sum16_hi, sum16_lo]
                if (matched == null && !needMore && preferredProtocol != PROTO_V2) {
                    int bodyLen = data[pos + 1] & 0xFF;
                    if (bodyLen >= 1 && bodyLen <= MAX_PAYLOAD_LEN + 1) {
                        int frameLen = bodyLen + 4;
                        if (avail < frameLen) {
                            needMore = true;
                        } else {
                            int sum = V1_CHECKSUM_SEED;
                            for (int i = 0; i < frameLen - 2; i++) {
                                sum += (data[pos + i] & 0xFF);
                            }
                            int gotSum = ((data[pos + frameLen - 2] & 0xFF) << 8)
                                    | (data[pos + frameLen - 1] & 0xFF);
                            if ((sum & 0xFFFF) == gotSum) {
                                int cmd = data[pos + 2] & 0xFF;
                                byte[] payload = Arrays.copyOfRange(data, pos + 3, pos + 2 + bodyLen);
                                matched = new Frame(hdr, PROTO_V1, APP_EC, cmd, MASK_PLAIN, payload);
                                consumed = frameLen;
                            }
                        }
                    }
                }

                if (matched != null) {
                    detectedProtocol = matched.protocolVersion;
                    if (matched.protocolVersion == PROTO_V2 && detectedMask < 0 && preferredMask >= 0) {
                        detectedMask = matched.xorMask;
                    }
                    out.add(matched);
                    pos += consumed;
                } else if (needMore) {
                    break;
                } else {
                    pos++;
                }
            }

            buf.reset();
            if (pos < data.length) {
                buf.write(data, pos, data.length - pos);
            }
            return out;
        }

        /**
         * Uses configured/detected XOR mask, with lightweight heuristic auto-detection on
         * well-known responses (e.g. battery 0..100, D8 32-byte capability frame) when {@code pv=AUTO}.
         */
        private int resolveXorMask(int appCode, int cmd, byte[] buf, int pOff, int pLen) {
            if (preferredProtocol != PROTO_AUTO) {
                return preferredMask;
            }
            if (detectedMask >= 0) {
                return detectedMask;
            }
            if (appCode == APP_EC && pLen > 0) {
                int b0 = buf[pOff] & 0xFF;
                if (cmd == 0xD0 && pLen == 1) {
                    boolean plainOk = b0 <= 100;
                    boolean xorOk = (b0 ^ MASK_XOR_A5) <= 100;
                    if (plainOk && !xorOk) return MASK_PLAIN;
                    if (xorOk && !plainOk) return MASK_XOR_A5;
                }
            }
            return preferredMask;
        }
    }

    public static String bytesToHex(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(data.length * 3);
        for (int i = 0; i < data.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(String.format("%02X", data[i] & 0xFF));
        }
        return sb.toString();
    }
}
