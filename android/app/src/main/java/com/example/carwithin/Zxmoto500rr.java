package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.TimeZone;

/** 500RR-only EY control and Annex-B framing. See App/ZxMotoOutput.swift. */
final class Zxmoto500rr implements AutoCloseable {
    private final Socket message = new Socket();
    private final MirrorSession.Listener listener;
    private volatile Long heartbeat;

    Zxmoto500rr(MirrorSession.Listener listener) {
        this.listener = listener;
    }

    void open(P2pController.Route route, int port) {
        try {
            Kove450RRConnection.connect(message, route, port);
            long now = System.currentTimeMillis();
            int zone = TimeZone.getDefault().getOffset(now) / 3600000;
            write("{\"fun\":\"time\",\"data\":{\"timeZone\":\"" + zone +
                "\",\"timestamp\":\"" + now / 1000 + "\"}}");
            new Thread(this::drain, "500RR EY").start();
        } catch (IOException e) { unavailable(); }
    }

    void activate() {
        if (message.isClosed()) return;
        try { write("{\"type\":\"1\",\"fun\":\"activate\"}"); }
        catch (IOException e) { unavailable(); }
    }

    private void write(String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        message.getOutputStream().write(ByteBuffer.allocate(10 + bytes.length)
            .putShort((short) 0x4559).putInt(bytes.length).putInt(0).put(bytes).array());
    }

    private void drain() {
        try {
            DataInputStream in = new DataInputStream(message.getInputStream());
            byte[] buffer = new byte[4096];
            while (!message.isClosed()) {
                message.setSoTimeout(0);
                int first = in.readUnsignedByte();
                message.setSoTimeout(5000);
                if (first != 0x45 || in.readUnsignedByte() != 0x59) throw new IOException();
                int json = in.readInt(), extra = in.readInt();
                if (json < 0 || json > 65536 || extra < 0 || extra > 1048576) throw new IOException();
                for (int left = json + extra; left > 0; ) {
                    int length = Math.min(left, buffer.length);
                    in.readFully(buffer, 0, length);
                    left -= length;
                }
            }
        } catch (IOException e) { unavailable(); }
    }

    private void unavailable() {
        if (!message.isClosed() && listener != null)
            listener.log("张雪 500RR 消息通道不可用，继续使用镜像通道");
        close();
    }

    @Override public void close() {
        try { message.close(); } catch (IOException ignored) { }
    }

    void observe(byte[] payload, long now) {
        if (new String(payload, StandardCharsets.UTF_8).contains("\"ver\"")) heartbeat = now;
    }

    void checkHeartbeat(long now) throws SocketTimeoutException {
        Long last = heartbeat;
        if (last != null && now - last > 12_000_000_000L)
            throw new SocketTimeoutException("张雪 500RR 心跳超时");
    }

    // Keep all slices of the picture together. The dash expects SPS and PPS as separate packets.
    static byte[] video(byte[] frame, long ms) throws IOException {
        if (frame.length == 0 || frame.length > 2 * 1024 * 1024)
            throw new IOException("张雪 500RR 视频长度无效");
        if (!Avc.hasNal(frame, 7) && !Avc.hasNal(frame, 8)) {
            int prefix = Avc.startLength(frame, 0);
            if (prefix == 0 || prefix >= frame.length) throw new IOException("张雪 500RR 帧格式无效");
            return Kove450RRConnection.packet(0, frame.length + 4).putInt((int) ms).put(frame).array();
        }
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        ByteArrayOutputStream picture = new ByteArrayOutputStream();
        int count = 0;
        for (int cursor = 0; cursor < frame.length; ) {
            int prefix = Avc.startLength(frame, cursor);
            int start = cursor + prefix;
            if (prefix == 0 || start >= frame.length || ++count > 256)
                throw new IOException("张雪 500RR NAL 格式无效");
            int end = start + 1;
            while (end < frame.length && Avc.startLength(frame, end) == 0) end++;
            int type = frame[start] & 31;
            if (type == 7 || type == 8) {
                result.write(Kove450RRConnection.packet(0, 4 + end - cursor).putInt((int) ms)
                    .put(frame, cursor, end - cursor).array());
            } else picture.write(frame, cursor, end - cursor);
            cursor = end;
        }
        if (picture.size() > 0) {
            result.write(Kove450RRConnection.packet(0, 4 + picture.size()).putInt((int) ms).array(), 0, 16);
            picture.writeTo(result);
        }
        return result.toByteArray();
    }
}
