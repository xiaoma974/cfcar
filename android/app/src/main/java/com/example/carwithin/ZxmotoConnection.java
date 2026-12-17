package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// Mirror channel shared by App/EylinkOutput.swift (820R) and App/ZxMotoOutput.swift (500RR).
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class ZxmotoConnection implements AutoCloseable {
    record Geometry(int width, int height, int fps, int bitrate) {}

    private final StreamProfile profile;
    private final Socket socket = new Socket();
    private final CountDownLatch ready = new CountDownLatch(1);
    private volatile Geometry geometry;
    private volatile IOException failure;
    private long nextSizeReport;
    private final Zxmoto500rr extra;
    private final MirrorSession.Listener listener;
    private int sent;
    private final String model;

    ZxmotoConnection(StreamProfile profile) {
        this(profile, null);
    }

    ZxmotoConnection(StreamProfile profile, MirrorSession.Listener listener) {
        this.profile = profile;
        this.listener = listener;
        extra = profile.zxmoto500rr() ? new Zxmoto500rr(listener) : null;
        model = extra == null ? "张雪 820R" : "张雪 500RR";
    }

    Geometry start(P2pController.Route route) throws IOException, InterruptedException {
        return start(route, 11111);
    }

    Geometry start(P2pController.Route route, int port) throws IOException, InterruptedException {
        return start(route, port, 11113);
    }

    Geometry start(P2pController.Route route, int port, int messagePort) throws IOException, InterruptedException {
        if (extra != null) extra.open(route, messagePort);
        Kove450RRConnection.connect(socket, route, port);
        new Thread(this::readReplies, "ZXMOTO EYLink mirror").start();
        byte[] start = dimensions(4, Math.min(profile.width(), profile.height()),
            Math.max(profile.width(), profile.height()));
        for (int attempt = 0; attempt < 15; attempt++) {
            checkHealth();
            if (ready.getCount() != 0) socket.getOutputStream().write(start);
            if (ready.await(500, TimeUnit.MILLISECONDS)) {
                checkHealth();
                if (extra != null) extra.activate();
                return geometry;
            }
        }
        throw new IOException(model + " 仪表未返回画面参数");
    }

    private void readReplies() {
        try {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            while (!socket.isClosed()) {
                socket.setSoTimeout(0);
                int first = in.readUnsignedByte();
                socket.setSoTimeout(5000);
                int second = in.readUnsignedByte();
                if (first == 0x4f && second == 0x4b) {
                    byte[] body = new byte[11];
                    in.readFully(body);
                    if (geometry == null) {
                        geometry = parseGeometry(body, profile);
                        ready.countDown();
                    }
                } else if (extra != null && first == 0x54 && second == 0x50) {
                    in.readFully(new byte[13]);
                } else if (first == 0xaa && second == 0xbb &&
                        in.readUnsignedByte() == 0xcc && in.readUnsignedByte() == 0x0f) {
                    in.readInt();
                    int length = Integer.reverseBytes(in.readInt());
                    if (length < 0 || length > 2048) throw new IOException("EYLink 心跳长度无效");
                    byte[] body = new byte[length];
                    in.readFully(body);
                    if (extra != null) extra.observe(body, System.nanoTime());
                } else {
                    throw new IOException(model + " 仪表回应格式不受支持");
                }
            }
        } catch (IOException error) {
            if (!socket.isClosed()) failure = error;
            close();
        } finally {
            ready.countDown();
        }
    }

    static Geometry parseGeometry(byte[] body, StreamProfile profile) throws IOException {
        if (body.length != 11) throw new IOException("EYLink 画面参数长度无效");
        ByteBuffer input = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
        int portraitWidth = Short.toUnsignedInt(input.getShort());
        int portraitHeight = Short.toUnsignedInt(input.getShort());
        int landscapeWidth = Short.toUnsignedInt(input.getShort());
        int landscapeHeight = Short.toUnsignedInt(input.getShort());
        boolean hasLandscape = landscapeWidth > 0 && landscapeHeight > 0;
        int width = hasLandscape ? landscapeWidth : portraitWidth;
        int height = hasLandscape ? landscapeHeight : portraitHeight;
        int fps = Byte.toUnsignedInt(input.get());
        int bitrate = Short.toUnsignedInt(input.getShort()) * 1000;

        width += width % 2;
        height += height % 2;
        if (width < 160 || height < 160 || width > 1920 || height > 1920 ||
                (long) width * height > 1920L * 1080 || fps == 0) {
            throw new IOException("EYLink 画面参数超出支持范围");
        }
        return new Geometry(width, height, Math.min(profile.fps(), fps),
            bitrate == 0 ? profile.bitrate() : Math.max(250_000, Math.min(bitrate, 8_000_000)));
    }

    static byte[] dimensions(int command, int width, int height) {
        return Kove450RRConnection.packet(command, 4).putShort((short) width).putShort((short) height).array();
    }

    void send(byte[] annexB, long timestamp, long now) throws IOException {
        checkHealth();
        if (now >= nextSizeReport) {
            socket.getOutputStream().write(dimensions(6, Math.max(profile.width(), profile.height()),
                Math.min(profile.width(), profile.height())));
            nextSizeReport = now + 2000;
        }
        if (extra == null) {
            socket.getOutputStream().write(Kove450RRConnection.hardVideoPacket(annexB, timestamp));
        } else {
            socket.getOutputStream().write(Zxmoto500rr.video(annexB, timestamp));
            if (++sent % 30 == 1 && listener != null) listener.acknowledged(now);
        }
    }

    void checkHealth() throws IOException {
        if (failure != null) throw failure;
        if (extra != null) extra.checkHeartbeat(System.nanoTime());
        if (socket.isClosed()) throw new IOException(model + " 会话已停止");
    }

    boolean shouldReopen(Exception error) {
        Exception cause = failure != null ? failure : error;
        return extra != null && sent > 0 && (cause instanceof java.io.EOFException ||
            cause instanceof java.net.SocketException || cause instanceof java.net.SocketTimeoutException);
    }

    // Cancellation may originate on the main thread. Give the writer a short chance
    // to send STOP, then interrupt a blocked write even if the peer stopped reading.
    void cancel() {
        if (extra == null || geometry == null) { close(); return; }
        new Thread(() -> {
            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
            close();
        }, "500RR cancel").start();
    }

    void finish() {
        try {
            if (extra != null && geometry != null && !socket.isClosed())
                socket.getOutputStream().write(Kove450RRConnection.packet(5, 0).array());
        } catch (IOException ignored) { }
        finally { close(); }
    }

    @Override public void close() {
        if (extra != null) extra.close();
        try { socket.close(); } catch (IOException ignored) { }
        ready.countDown();
    }
}
