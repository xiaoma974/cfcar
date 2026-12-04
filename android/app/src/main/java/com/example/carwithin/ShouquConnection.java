package com.example.carwithin;

// SPDX-License-Identifier: AGPL-3.0-only
// Based on CarWithin iOS v1.0.8 ShouquConnection and ShouquProtocol.
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.Base64;
import java.io.Closeable;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import org.json.JSONObject;

final class ShouquConnection implements AutoCloseable {
    static final int MAX_JPEG_BYTES = 40 * 1024;
    private static final String VIEW_OK = "{\"viewAreaConfig\":{\"state\":0}}";
    private static final String PACKAGE = "com.skymotor.wujie";
    private final Set<Closeable> sockets = new HashSet<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final CountDownLatch ready = new CountDownLatch(3);
    private final CountDownLatch identityReady = new CountDownLatch(1);
    private final Context context;
    private final P2pController.Route route;
    private final StreamProfile profile;
    private final boolean h264;
    private int mediaHeight;
    private int sequence;
    private volatile boolean closed;
    private volatile Exception failure;
    private KeyPair keys;
    private String phoneId;
    private String huid;
    private Socket control;
    private Socket image;
    private boolean configured;
    private byte[] pending;
    private byte[] last;
    private long lastSentAt;

    ShouquConnection(Context context, P2pController.Route route, StreamProfile profile) {
        this.context = context;
        this.route = route;
        this.profile = profile;
        h264 = profile.codec()==StreamProfile.Codec.H264;
    }

    int start() throws Exception {
        loadIdentity();
        listen(10922);
        listen(10711);
        listen(10710);
        try (Socket probe = track(new Socket())) {
            if (route.network()!=null) route.network().bindSocket(probe);
            probe.bind(new InetSocketAddress(route.local(),0));
            probe.connect(new InetSocketAddress(route.remote(),10930),4000);
            probe.setSoTimeout(4000);
            writeControl(probe, false, 0x70000010, 0, new JSONObject().put("packageName",PACKAGE).put("phoneType","iOS").toString());
            Control reply = readControl(probe, h264, false);
            if (reply.command()!=0x70000011 || !new JSONObject(reply.body()).optBoolean("status"))
                throw new IOException("首驱仪表未接受投屏请求");
        }
        if (!ready.await(20, TimeUnit.SECONDS)) throw new IOException("首驱仪表握手未完成");
        checkHealth();
        synchronized (this) { return h264 ? mediaHeight : profile.height(); }
    }

    private void listen(int port) throws IOException {
        ServerSocket server = track(new ServerSocket());
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(route.local(),port));
        new Thread(() -> {
            try {
                while (!closed) {
                    Socket incoming = server.accept();
                    if (!route.remote().equals(incoming.getInetAddress())) {
                        incoming.close();
                        continue;
                    }
                    track(incoming);
                    incoming.setTcpNoDelay(true);
                    incoming.setSoTimeout(15000);
                    new Thread(() -> receive(incoming,port), "Shouqu receive " + port).start();
                }
            } catch (Exception error) { fail(error); }
        }, "Shouqu listen " + port).start();
    }

    private void receive(Socket socket, int port) {
        try {
            switch (port) {
                case 10922 -> receiveControl(socket);
                case 10711 -> receiveView(socket);
                case 10710 -> receiveImage(socket);
                default -> throw new IllegalArgumentException("Unexpected port");
            }
        } catch (Exception error) {
            synchronized (this) {
                if (port != 10922 || control == socket) fail(error);
            }
        } finally {
            synchronized (this) { sockets.remove(socket); }
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private void receiveControl(Socket socket) throws Exception {
        boolean sentInfo=false;
        while (!closed) {
            Control message = readControl(socket, h264, h264);
            int id = message.id();
            switch (message.command()) {
                case 0x10000, 0x10040, 0x70000000, 0x20110, 0x201e0 ->
                    send(socket,message.command()+1,id,null);
                case 0x10010 -> {
                    String peer = new JSONObject(message.body()).optString("HUID");
                    int length = peer.getBytes(StandardCharsets.UTF_8).length;
                    if (length == 0 || length > 128) throw new IOException("首驱仪表身份无效");
                    boolean first;
                    synchronized (this) {
                        if (huid!=null && !huid.equals(peer)) throw new IOException("首驱仪表身份变更");
                        first = huid == null;
                        huid = peer;
                        identityReady.countDown();
                    }
                    if (first) send(socket,0x70000020,id,null);
                    if (!sentInfo) {
                        send(socket,0x10011,id,phoneInfo(peer).toString());
                        sentInfo = true;
                    }
                }
                case 0x103e0 -> {
                    if (h264) send(socket,0x103e1,id,null);
                }
                case 0x10450 -> {
                    long now = System.currentTimeMillis();
                    java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss:SSS",java.util.Locale.ROOT);
                    format.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                    send(socket,0x10451,id,new JSONObject().put("currentTimeZone","Asia/Shanghai")
                        .put("dateTime",format.format(now)).put("time",now).put("currentTime",now+28800000).toString());
                }
                case 0x20000 -> {
                    send(socket,0x20001,id,null);
                    synchronized (this) {
                        if (control == null) {
                            control = socket;
                            ready.countDown();
                            initialize(socket);
                        }
                    }
                }
                case 0x80000010, 0x70000001 -> { }
                default -> {
                    if ((message.command() & 0xffff0000) == 0x20000) send(socket,0x80000010,id,null);
                }
            }
        }
    }

    private void initialize(Socket active) {
        schedule(active,0,0x204c0,"{\"state\":0,\"msg\":\"\"}");
        schedule(active,500,0x20490,"{\"status\":0}");
        schedule(active,1300,0x20020,"{\"height\":896,\"width\":414,\"mode\":2,\"displayRotation\":0}");
        schedule(active,1900,0x20210,"{\"sendPlayEvent\":false}");
        schedule(active,1900,0x201e0,"{\"status\":true}");
        schedule(active,2900,0x200e0,"{\"type\":1}");
        timer.scheduleAtFixedRate(() -> sendScheduled(active,0x70000000,null),1000,1000,TimeUnit.MILLISECONDS);
    }

    private void schedule(Socket socket, long delay, int command, String body) {
        timer.schedule(() -> sendScheduled(socket,command,body),delay,TimeUnit.MILLISECONDS);
    }

    private void sendScheduled(Socket socket, int command, String body) {
        int identifier;
        synchronized (this) { identifier=++sequence; }
        try { send(socket,command,identifier,body); } catch (IOException error) { fail(error); }
    }

    private void receiveView(Socket socket) throws Exception {
        boolean accepted = false;
        while (!closed) {
            var message = TailingProtocol.readAuxiliary(socket.getInputStream());
            byte[] payload = message.payload();
            if (payload.length > 4096) throw new IOException("首驱视区消息过长");
            switch (message.command()) {
                case 0x10 -> {
                    if (payload.length < 4) throw new IOException("首驱媒体通道缺少握手字段");
                    if (h264) {
                        ByteBuffer dimensions=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
                        int width=Short.toUnsignedInt(dimensions.getShort());
                        int height=Short.toUnsignedInt(dimensions.getShort());
                        if (width!=profile.width() || !(height==profile.height() || profile.height()==512 && height==544))
                            throw new IOException("首驱 SQ 上报尺寸与当前预设不符："+width+"×"+height);
                        synchronized (this) {
                            if (mediaHeight!=0 && mediaHeight!=height) throw new IOException("首驱 SQ 投屏期间尺寸改变");
                            mediaHeight=height;
                        }
                    } else {
                        verifyViewIdentity(payload);
                    }
                    byte[] response = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(1).put(payload,0,4).putInt(1).array();
                    socket.getOutputStream().write(TailingProtocol.auxiliary(0x11,h264?0:message.token(),response));
                    accepted = true;
                }
                case 0x60 -> {
                    if (!accepted) throw new IOException("首驱视区未验证身份");
                    JSONObject view=new JSONObject(new String(payload,StandardCharsets.UTF_8));
                    if (!h264) {
                        JSONObject area=view.getJSONObject("viewAreaConfig").getJSONArray("viewAreas").getJSONObject(0);
                        if (area.getInt("width")!=profile.width() || area.getInt("height")!=profile.height())
                            throw new IOException("首驱上报尺寸与 4.3 寸 JPEG 档不符");
                    }
                    socket.getOutputStream().write(TailingProtocol.auxiliary(0x61,h264?0:message.token(),
                        VIEW_OK.getBytes(StandardCharsets.UTF_8)));
                    synchronized (this) {
                        if (!configured) {
                            configured = true;
                            ready.countDown();
                        }
                    }
                }
                case 0x40, 0x70 -> socket.getOutputStream().write(
                    TailingProtocol.auxiliary(message.command()+1,h264?0:message.token(),null));
                default -> { }
            }
        }
    }

    private void verifyViewIdentity(byte[] payload) throws Exception {
        if (payload.length<376 || !identityReady.await(4,TimeUnit.SECONDS))
            throw new IOException("首驱媒体通道缺少身份");
        byte[] echo=Base64.decode(Arrays.copyOfRange(payload,32,376),Base64.DEFAULT);
        Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(Cipher.DECRYPT_MODE,keys.getPublic());
        if (huid==null || !huid.equals(new String(rsa.doFinal(echo),StandardCharsets.UTF_8)))
            throw new IOException("首驱媒体通道身份校验失败");
    }

    private void receiveImage(Socket socket) throws IOException {
        synchronized (this) {
            if (image != null) return;
            image = socket;
            ready.countDown();
        }
        while (!closed) {
            var request = TailingProtocol.readAuxiliary(socket.getInputStream());
            if (request.command()!=0x72 || request.payload().length!=0)
                throw new IOException("首驱 JPEG 轮询格式无效");
            byte[] frame = null;
            synchronized (this) {
                long now = SystemClock.elapsedRealtime();
                if (configured && control != null) {
                    frame = pending;
                    if (!h264 && frame==null && now-lastSentAt>=1000) frame=last;
                    if (frame!=null) {
                        pending=null;
                        lastSentAt=now;
                        notifyAll();
                    }
                }
            }
            var out=socket.getOutputStream();
            if (frame==null) out.write(new byte[4]);
            else if (h264) {
                out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(frame.length).array());
                out.write(frame);
            } else TailingProtocol.writeJpeg(out,frame);
        }
    }

    synchronized void offer(byte[] frame) {
        if (frame.length<=MAX_JPEG_BYTES && !Arrays.equals(last,frame)) {
            pending=frame;
            last=frame;
        }
    }

    synchronized void sendVideo(byte[] frame) throws Exception {
        if (Avc.startLength(frame,0)==3) frame=Avc.join(new byte[1],frame);
        if (frame.length<=4 || frame.length>200*1024 || Avc.startLength(frame,0)!=4)
            throw new IOException("首驱 SQ H.264 帧格式或长度无效");
        long deadline=SystemClock.elapsedRealtime()+5000;
        while (pending!=null && !closed) {
            long remaining=deadline-SystemClock.elapsedRealtime();
            if (remaining<=0) throw new IOException("等待首驱 SQ 仪表拉取视频帧超时");
            wait(remaining);
        }
        checkHealth();
        pending=frame;
    }

    private synchronized void loadIdentity() throws Exception {
        var prefs=context.getSharedPreferences("shouqu_identity",Context.MODE_PRIVATE);
        phoneId=prefs.getString("id",null);
        String pub=prefs.getString("public",null), priv=prefs.getString("private",null);
        if (phoneId!=null && pub!=null && priv!=null) {
            KeyFactory factory=KeyFactory.getInstance("RSA");
            keys=new KeyPair(factory.generatePublic(new X509EncodedKeySpec(Base64.decode(pub,Base64.NO_WRAP))),
                factory.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(priv,Base64.NO_WRAP))));
            return;
        }
        KeyPairGenerator generator=KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        keys=generator.generateKeyPair();
        phoneId=UUID.randomUUID().toString();
        if(!prefs.edit().putString("id",phoneId).putString("public",base64(keys.getPublic().getEncoded()))
            .putString("private",base64(keys.getPrivate().getEncoded())).commit())
            throw new IOException("无法保存首驱本机身份");
    }

    private JSONObject phoneInfo(String peer) throws Exception {
        Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(Cipher.ENCRYPT_MODE,keys.getPrivate());
        return new JSONObject().put("bluetoothAddress","").put("pxcVersion","1.0.2").put("bluetoothName",Build.MODEL)
            .put("supportFunctionEx",0).put("phoneBrand",Build.BRAND).put("currentHUTime",System.currentTimeMillis())
            .put("phoneUUID",phoneId).put("supportH264IFrame",true).put("token",0).put("versionCode",204)
            .put("pubkey",base64(keys.getPublic().getEncoded())).put("phoneOs","Android").put("package",PACKAGE)
            .put("supportFunction",128).put("phoneModel",Build.MODEL)
            .put("encryptedHUID",base64(rsa.doFinal(peer.getBytes(StandardCharsets.UTF_8))))
            .put("phoneOsVersion",Build.VERSION.RELEASE).put("mirrorRequestReconnect",true);
    }

    private static String base64(byte[] value) { return Base64.encodeToString(value,Base64.NO_WRAP); }

    private record Control(int command,int id,String body) {}

    private static Control readControl(Socket socket, boolean sq, boolean allowIdle) throws IOException {
        var input=socket.getInputStream();
        ByteBuffer header=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        if (allowIdle) {
            socket.setSoTimeout(0);
            header.put(TailingProtocol.exact(input,1));
            socket.setSoTimeout(15000);
        }
        header.put(TailingProtocol.exact(input,header.remaining())).flip();
        int command=header.getInt(), size=header.getInt(), tag=header.getInt(), id=header.getInt();
        if(size<16 || size>8192 || !sq && tag!=(command^size)) throw new IOException("首驱控制报文格式无效");
        return new Control(command,id,new String(TailingProtocol.exact(input,size-16),StandardCharsets.UTF_8));
    }

    private void send(Socket socket,int command,int id,String body) throws IOException {
        writeControl(socket,h264,command,id,body);
    }

    private static void writeControl(Socket socket,boolean sq,int command,int id,String body) throws IOException {
        byte[] payload=body==null?new byte[0]:body.getBytes(StandardCharsets.UTF_8);
        int size=16+payload.length;
        int tag=command^size;
        if (sq) {
            tag=switch (command) {
                case 0x10011 -> 0x10516;
                case 0x10451 -> 0x104ce;
                case 0x103e1 -> 0x103e0;
                case 0x204c0 -> 0x204ef;
                case 0x20490 -> 0x204b2;
                case 0x20020 -> 0x2007c;
                case 0x20210 -> 0x2023d;
                case 0x201e0 -> 0x201c5;
                case 0x200e0 -> 0x200c0;
                default -> tag;
            };
            if (command==0x10011 || command==0x10451 || command==0x10001 || command==0x70000020 ||
                command==0x10041 || command==0x20001) id=0;
        }
        byte[] packet=ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(size).putInt(tag).putInt(id).put(payload).array();
        synchronized(socket) { socket.getOutputStream().write(packet); }
    }

    private synchronized <T extends Closeable> T track(T socket) throws IOException {
        if (closed || sockets.size() >= 24) {
            socket.close();
            throw new IOException("首驱会话连接不可用");
        }
        sockets.add(socket);
        return socket;
    }

    void checkHealth() throws IOException {
        if(failure!=null) throw new IOException("首驱会话结束：" + failure.getMessage(),failure);
        if(closed) throw new IOException("首驱会话已停止");
    }

    private synchronized void fail(Exception error) {
        if (!closed) {
            failure=error;
            close();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed=true;
        timer.shutdownNow();
        notifyAll();
        for (Closeable socket:sockets) try { socket.close(); } catch(IOException ignored) { }
        sockets.clear();
        identityReady.countDown();
        while(ready.getCount()>0) ready.countDown();
    }
}
