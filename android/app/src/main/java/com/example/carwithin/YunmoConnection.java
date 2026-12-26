package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// Android port of CarWithin iOS v1.0.8 YunmoConnection / YunmoProtocol.
// Upstream: MOTO-HUB, Copyright (C) 2026 Vincenzo Buonomano and contributors.
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.util.Arrays;

final class YunmoConnection implements AutoCloseable {
    private final Socket socket = new Socket();
    private final Object state = new Object();
    private DataInputStream input;
    private OutputStream output;
    private int width, height;
    private long sent = -1, acknowledged = -1;
    private boolean confirmed;
    private IOException failure;
    private volatile boolean closed;

    void start(P2pController.Route route, int expectedWidth, int expectedHeight) throws Exception {
        if (route.network() != null) route.network().bindSocket(socket);
        socket.bind(new InetSocketAddress(route.local(), 0));
        socket.connect(new InetSocketAddress(route.remote(), 8200), 4_000);
        socket.setSoTimeout(15_000);
        socket.setTcpNoDelay(true);
        input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        output = socket.getOutputStream();
        new Thread(this::read, "CarWithin Yunmo receiver").start();
        output.write(simple(0xb0, 1, 0, 1));
        for (int attempt = 0; attempt < 3; attempt++) {
            output.write(simple(0xa0, 6));
            synchronized (state) {
                await(() -> confirmed, 2_000);
                if (confirmed) break;
            }
        }
        synchronized (state) {
            await(() -> width > 0, 3_000);
            if (width != expectedWidth || height != expectedHeight) {
                throw new IOException(width == 0 ? "仪表未上报画面尺寸，请打开互联页面"
                    : "仪表尺寸为 " + width + "×" + height + "，与此实验档不符");
            }
        }
    }

    private interface Condition { boolean ready(); }

    private void await(Condition condition, long timeout) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (!condition.ready() && !closed && failure == null) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) break;
            state.wait(remaining);
        }
        if (failure != null) throw failure;
        if (closed) throw new EOFException("会话已关闭");
    }

    void send(byte[] jpeg) throws Exception {
        long id;
        synchronized (state) {
            await(() -> sent - acknowledged < 2, 6_000);
            if (sent - acknowledged >= 2) throw new SocketTimeoutException("仪表未确认 JPEG");
            if (sent == 0xffffffffL) throw new IOException("帧序号已用尽");
            id = ++sent;
        }
        int padded = (jpeg.length + 31) / 32 * 32;
        if (jpeg.length == 0 || padded > (65535 - 1) * 32) throw new IOException("JPEG 长度无效");
        byte[] header = header(0x1d, padded / 32 + 1, 40);
        little(header, 8, jpeg.length, 4);
        int sum = 0;
        for (byte value : jpeg) sum += value & 255;
        little(header, 12, sum, 2);
        little(header, 16, id, 4);
        output.write(header);
        output.write(jpeg);
        output.write(new byte[padded - jpeg.length]);
    }

    private void read() {
        try {
            while (!closed) {
                byte[] h = new byte[8];
                input.readFully(h);
                for (int skip = 0; !magic(h); skip++) {
                    if (skip == 4096) throw new IOException("Yunmo 帧同步失败");
                    System.arraycopy(h, 1, h, 0, 7);
                    h[7] = input.readByte();
                }
                int type = h[4] & 255, size = (h[5] & 255) * 256 + (h[6] & 255);
                if (size > 10240 || (byte)(h[5] + h[6]) != h[7]) throw new IOException("Yunmo 帧长度异常");
                byte[] data = new byte[size];
                input.readFully(data);
                int trailer = input.readUnsignedByte(), sum = type + h[5] + h[6] + h[7];
                for (byte value : data) sum += value;
                if ((sum & 255) != trailer && !(type == 0x41 && size == 513 && trailer == 0)) {
                    throw new IOException("Yunmo 帧校验失败");
                }
                synchronized (state) {
                    if ((type == 0x32 || type == 0x33) && size >= 8) {
                        int w = ((data[4] & 255) * 256 + (data[5] & 255)) & ~1;
                        int hgt = ((data[6] & 255) * 256 + (data[7] & 255)) & ~1;
                        if (w >= 16 && w <= 1920 && hgt >= 16 && hgt <= 1080) {
                            if (width > 0 && (w != width || hgt != height)) throw new IOException("仪表尺寸发生变化");
                            width = w;
                            height = hgt;
                        }
                    } else if (type == 0x34) {
                        throw new IOException("仪表拒绝显示请求");
                    } else if (type == 0xa0 && size > 0) {
                        if (data[0] == 6) confirmed = true;
                        else if (data[0] == 5 || data[0] == 2) throw new IOException("仪表已退出互联");
                        else if (data[0] == 0 && size >= 5) {
                            long id = 0;
                            for (int j = 0; j < 4; j++) id |= (data[j+1] & 255L) << (j*8);
                            if (id <= sent && id > acknowledged) acknowledged = id;
                        }
                    }
                    state.notifyAll();
                }
            }
        } catch (IOException error) {
            synchronized (state) {
                if (!closed) failure = error;
                state.notifyAll();
            }
        }
    }

    private static boolean magic(byte[] h) {
        return h[0] == (byte)254 && h[1] == (byte)254 && h[2] == (byte)254 && h[3] == (byte)254 && h[4] != (byte)254;
    }

    private static byte[] header(int tag, int size, int bytes) {
        byte[] result = new byte[bytes];
        Arrays.fill(result, 0, 4, (byte)254);
        result[4] = (byte)tag;
        result[5] = (byte)(size >> 8);
        result[6] = (byte)size;
        result[7] = (byte)(result[5] + result[6]);
        return result;
    }

    private static byte[] simple(int tag, int... payload) {
        byte[] result = header(tag, payload.length, 9 + payload.length);
        for (int i = 0; i < payload.length; i++) result[8+i] = (byte)payload[i];
        for (int i = 4; i < result.length-1; i++) result[result.length-1] += result[i];
        return result;
    }

    private static void little(byte[] bytes, int offset, long value, int count) {
        for (int i = 0; i < count; i++) bytes[offset+i] = (byte)(value >> (8*i));
    }

    @Override public void close() {
        closed = true;
        try { socket.close(); } catch (IOException ignored) { }
        synchronized (state) { state.notifyAll(); }
    }
}
