// SPDX-License-Identifier: AGPL-3.0-only
// Ported from the iOS implementation adapted from MOTO-HUB ThinkerRideProtocol.kt (16b14b8).
// Copyright (C) 2026 Vincenzo Buonomano and the MOTO-HUB contributors.
package com.example.carwithin;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

final class ThinkerRideProtocol {
    static final UUID SERVICE = UUID.fromString("0000e0ff-3c17-d293-8e48-14fe2e4da212");
    static final byte[] KEEPALIVE = {2, 1, 0, 0, 0, 0};
    private static final int JSON = 0xeefd;
    private static final int MAX_CONTROL_BODY = 65536;

    private ThinkerRideProtocol() {}

    static byte[] controlJson(String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_CONTROL_BODY) throw new IllegalArgumentException("ThinkerRide 控制长度异常");
        return ByteBuffer.allocate(7 + body.length).putShort((short) JSON).putInt(body.length)
            .put(body).put((byte) 0xff).array();
    }

    static byte[] activationQuery() {
        return controlJson("{\"act\":\"GET\",\"func\":\"TUC\",\"msg_id\":27}");
    }

    static byte[] navigationQuery(int query) {
        return controlJson("{\"func\":\"INSIDENAVI\",\"msg_id\":27,\"query\":" + query + "}");
    }

    /** Reads one packet and returns whether the dashboard heartbeat needs an echo. */
    static boolean readControl(DataInputStream input) throws IOException {
        int marker = input.readUnsignedShort();
        int length = input.readInt();
        if (length < 0 || length > MAX_CONTROL_BODY) throw new IOException("ThinkerRide 控制长度异常");
        if (marker == 0x0201 && length == 0) return true;
        if (marker != JSON && (marker >>> 8) != 1) throw new IOException("ThinkerRide 未知控制帧");

        byte[] body = new byte[length];
        input.readFully(body);
        if (marker == JSON) {
            if (input.readUnsignedByte() != 0xff) throw new IOException("ThinkerRide 控制尾标记异常");
            try {
                Object json = new JSONTokener(new String(body, StandardCharsets.UTF_8)).nextValue();
                if (json instanceof JSONObject object) {
                    Object active = object.opt("tucs");
                    if ("TUC".equals(object.optString("func")) &&
                        (Boolean.FALSE.equals(active) || active instanceof Number value && value.intValue() != 1)) {
                        throw new IOException("仪表互联尚未激活，请先通过官方应用完成激活");
                    }
                } else if (!(json instanceof JSONArray)) {
                    throw new IOException("ThinkerRide 控制 JSON 无效");
                }
            } catch (JSONException e) {
                throw new IOException("ThinkerRide 控制 JSON 无效", e);
            }
        }
        return false;
    }

    static byte[] handshake() {
        ByteBuffer packet = ByteBuffer.allocate(290);
        packet.put(new byte[]{1, 1, 0, 0, 0, 0, 1, 0x17, 0, 0, 0, 4, 0, 0, 0, 2, 1, 0x12, 0, 0, 1, 0});
        int nameEnd = packet.position() + 256;
        packet.put("CarWithin".getBytes(StandardCharsets.US_ASCII));
        packet.position(nameEnd);
        packet.put(new byte[]{1, 0x0e, 0, 0, 0, 0, 1, 0x11, 0, 0, 0, 0});
        return packet.array();
    }

    static byte[] videoHeader(int width, int height) {
        ByteBuffer header = ByteBuffer.allocate(69);
        header.position(1);
        header.put("android".getBytes(StandardCharsets.US_ASCII)); // ThinkerRide wire identifier.
        header.position(65);
        header.putShort((short) width).putShort((short) height);
        return header.array();
    }

    static List<byte[]> rawChunks(byte[] json, int maxWrite) {
        if (maxWrite <= 0) throw new IllegalArgumentException("无效的 BLE 写入长度");
        List<byte[]> packets = new ArrayList<>();
        for (int start = 0; start < json.length; start += maxWrite) {
            packets.add(Arrays.copyOfRange(json, start, Math.min(json.length, start + maxWrite)));
        }
        return packets;
    }

    static final class ByteCat {
        static final int FRAME_SIZE = 104;
        private int sequence;

        ByteCat(int sequence) {
            this.sequence = sequence & 0xffff;
        }

        List<byte[]> encode(byte[] json) {
            int checksum = 0;
            for (byte value : json) checksum = (checksum + value) & 0xff;
            byte[] payload = Arrays.copyOf(json, json.length + 3);
            payload[json.length] = (byte) (0x80 | (checksum >>> 4));
            payload[json.length + 1] = (byte) (0x80 | (checksum & 0x0f));

            List<byte[]> frames = new ArrayList<>();
            for (byte[] chunk : rawChunks(payload, 100)) {
                ByteBuffer frame = ByteBuffer.allocate(FRAME_SIZE);
                frame.put((byte) 0xfe).putShort((short) sequence).put(chunk).put((byte) 0xff);
                sequence = (sequence + 1) & 0xffff;
                frames.add(frame.array());
            }
            return frames;
        }
    }

    /** Reassembles UTF-8 JSON objects across raw notification boundaries. */
    static final class JsonStream {
        private static final int MAX_OBJECT_BYTES = 8192;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private int depth;
        private boolean quoted;
        private boolean escaped;

        List<JSONObject> append(byte[] fragment) {
            List<JSONObject> messages = new ArrayList<>();
            for (byte value : fragment) {
                if (depth == 0 && value != '{') continue;
                if (pending.size() == MAX_OBJECT_BYTES) {
                    pending.reset();
                    depth = 0;
                    quoted = false;
                    escaped = false;
                    if (value != '{') continue;
                }
                pending.write(value);
                if (escaped) escaped = false;
                else if (quoted && value == '\\') escaped = true;
                else if (value == '"') quoted = !quoted;
                else if (!quoted && value == '{') depth++;
                else if (!quoted && value == '}' && --depth == 0) {
                    try {
                        messages.add(new JSONObject(new String(pending.toByteArray(), StandardCharsets.UTF_8)));
                    } catch (JSONException ignored) {
                        // A malformed notification does not invalidate following objects.
                    }
                    pending.reset();
                }
            }
            return messages;
        }
    }
}
