package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// Based on CarWithin iOS v1.0.8 Kove450RRConnection and Kove450RRProtocol.
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

final class Kove450RRConnection implements AutoCloseable {
    private static final int MAX_PAYLOAD = 2 * 1024 * 1024;
    private static final int MAX_NALS = 256;
    private final Socket control = new Socket();
    private final Socket video = new Socket();
    private final CountDownLatch negotiated = new CountDownLatch(1);
    private volatile boolean closed;
    private volatile IOException failure;
    private long nextKeepalive;
    private final boolean hard;
    private int frames;

    Kove450RRConnection(boolean hard) { this.hard = hard; }

    void start(P2pController.Route route) throws Exception {
        connect(control, route, 11113);
        receive(control, true);
        if (hard) {
            byte[] payload = "{\"fun\":\"activate\",\"type\":\"1\"}".getBytes(StandardCharsets.UTF_8);
            control.getOutputStream().write(ByteBuffer.allocate(10 + payload.length).put((byte)0x45)
                .put((byte)0x59).putInt(payload.length).putInt(0).put(payload).array());
        }
        connect(video, route, 11111);
        receive(video, false);
        video.getOutputStream().write(hard ? dimensions(4, 592, 800) : dimensions(4, 352, 640));
        if (!negotiated.await(hard ? 20 : 8, TimeUnit.SECONDS)) throw new IOException("凯越仪表未返回 H.264 参数");
        checkHealth();
        nextKeepalive = android.os.SystemClock.elapsedRealtime() + 2000;
    }

    static void connect(Socket socket, P2pController.Route route, int port) throws IOException {
        if (route.network() != null) route.network().bindSocket(socket);
        socket.bind(new InetSocketAddress(route.local(), 0));
        socket.connect(new InetSocketAddress(route.remote(), port), 4000);
        socket.setTcpNoDelay(true);
    }

    private void receive(Socket socket, boolean isControl) {
        new Thread(() -> {
            try {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                while (!closed) {
                    socket.setSoTimeout(0);
                    int first = in.readUnsignedByte();
                    socket.setSoTimeout(5000);
                    int second = in.readUnsignedByte();
                    if (isControl) {
                        if (first != 0x45 || second != 0x59) throw new IOException("凯越控制帧头无效");
                        int length = in.readInt();
                        int extra = in.readInt();
                        if (length <= 0 || length > 65536 || extra < 0 || extra > MAX_PAYLOAD)
                            throw new IOException("凯越控制帧长度无效");
                        JSONObject event = readJson(in, length);
                        in.readFully(new byte[extra]);
                        if ("mirrorControl".equals(event.optString("fun")) && "0".equals(event.optString("type")))
                            throw new IOException("仪表已退出互联");
                    } else if (first == 0x4f && second == 0x4b) {
                        byte[] body = new byte[11];
                        in.readFully(body);
                        ByteBuffer params = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);
                        if (hard) {
                            if (Short.toUnsignedInt(params.getShort()) == 0 || Short.toUnsignedInt(params.getShort()) == 0)
                                throw new IOException("凯越 800X 硬汉上报尺寸无效");
                        } else if (params.getShort() != 640 || params.getShort() != 352 ||
                            params.getShort() != 640 || params.getShort() != 352 ||
                            params.get() != 30 || params.getShort() != 2000)
                            throw new IOException("凯越仪表上报的参数与曼岛Ⅱ H.264 档不符");
                        negotiated.countDown();
                    } else {
                        if (first != 0xaa || second != 0xbb || in.readUnsignedByte() != 0xcc ||
                            in.readUnsignedByte() != 0x0f) throw new IOException("凯越视频响应帧头无效");
                        in.readInt();
                        int length = Integer.reverseBytes(in.readInt());
                        if (length <= 0 || length > 4096) throw new IOException("凯越视频响应长度无效");
                        readJson(in, length);
                    }
                }
            } catch (Exception error) {
                fail(error);
            }
        }, isControl ? "Kove control" : "Kove video").start();
    }

    private static JSONObject readJson(DataInputStream in, int length) throws Exception {
        byte[] data = new byte[length];
        in.readFully(data);
        return new JSONObject(new String(data, StandardCharsets.UTF_8));
    }

    void tick(long now) throws IOException {
        checkHealth();
        if (!hard && now >= nextKeepalive) {
            video.getOutputStream().write(dimensions(6, 640, 352));
            nextKeepalive = now + 2000;
        }
    }

    void send(byte[] annexB, long milliseconds) throws IOException {
        checkHealth();
        if (hard) {
            video.getOutputStream().write(hardVideoPacket(annexB, milliseconds));
            if (++frames % 30 == 0) video.getOutputStream().write(dimensions(6, 800, 592));
        } else video.getOutputStream().write(packetize(annexB, milliseconds));
    }

    static byte[] hardVideoPacket(byte[] annexB, long milliseconds) throws IOException {
        if (annexB.length > 512 * 1024 || Avc.startLength(annexB, 0) == 0)
            throw new IOException("凯越 800X H.264 帧格式或长度无效");
        return packet(0, 4 + annexB.length).putInt((int) milliseconds).put(annexB).array();
    }

    static byte[] packetize(byte[] annexB, long milliseconds) throws IOException {
        if (annexB.length == 0 || annexB.length > MAX_PAYLOAD - 4)
            throw new IOException("凯越 H.264 帧长度无效");
        ByteArrayOutputStream wire = new ByteArrayOutputStream(annexB.length);
        int cursor = 0;
        int count = 0;
        while (cursor < annexB.length) {
            int prefix = Avc.startLength(annexB, cursor);
            if (prefix == 0 || ++count > MAX_NALS) throw new IOException("凯越 H.264 NAL 格式无效");
            int start = cursor + prefix;
            int end = start;
            if (end < annexB.length && Avc.startLength(annexB, end) == 0) end++;
            while (end < annexB.length && Avc.startLength(annexB, end) == 0) end++;
            int length = end - start;
            if (length <= 0 || length > MAX_PAYLOAD - 8) throw new IOException("凯越 H.264 NAL 长度无效");
            int header = annexB[start] & 255;
            int type = header & 31;
            if ((header & 128) != 0 || type == 0 || type > 12 || (length == 1 && type != 10 && type != 11))
                throw new IOException("凯越 H.264 NAL 类型无效");
            wire.write(packet(0, length + 8).putInt((int) milliseconds)
                .putInt(0x01000000).put(annexB, start, length).array());
            cursor = end;
        }
        return wire.toByteArray();
    }

    static ByteBuffer packet(int command, int length) {
        return ByteBuffer.allocate(12 + length).order(ByteOrder.LITTLE_ENDIAN)
            .put((byte) 0xaa).put((byte) 0xbb).put((byte) 0xcc).put((byte) command)
            .putInt(0).putInt(length);
    }

    private static byte[] dimensions(int command, int first, int second) {
        return packet(command, 4).putShort((short) first).putShort((short) second).array();
    }

    private void checkHealth() throws IOException {
        if (failure != null) throw failure;
        if (closed) throw new IOException("凯越会话已停止");
    }

    private synchronized void fail(Exception error) {
        if (!closed) {
            failure = new IOException("凯越会话结束：" + error.getMessage(), error);
            close();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        negotiated.countDown();
        try { video.close(); } catch (IOException ignored) { }
        try { control.close(); } catch (IOException ignored) { }
    }
}
