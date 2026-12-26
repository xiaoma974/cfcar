package com.example.carwithin;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class ThinkerRideProtocolTest {
    @Test public void controlPacketsUseBigEndianUtf8LengthAndTail() throws Exception {
        String json = "{\"name\":\"仪表\"}";
        byte[] packet = ThinkerRideProtocol.controlJson(json);
        byte[] body = utf8(json);
        assertArrayEquals(new byte[]{(byte) 0xee, (byte) 0xfd, 0, 0, 0, (byte) body.length}, Arrays.copyOf(packet, 6));
        assertArrayEquals(body, Arrays.copyOfRange(packet, 6, packet.length - 1));
        assertEquals(0xff, packet[packet.length - 1] & 0xff);
        assertFalse(ThinkerRideProtocol.readControl(input(packet)));

        byte[] binary = {1, 17, 0, 0, 0, 2, 17, 34};
        DataInputStream stream = input(Avc.join(binary, ThinkerRideProtocol.KEEPALIVE));
        assertFalse(ThinkerRideProtocol.readControl(stream));
        assertTrue(ThinkerRideProtocol.readControl(stream));
        assertEquals(-1, stream.read());
    }

    @Test public void rejectsInvalidControlLengthMarkersAndTruncation() {
        for (int length : new int[]{-1, 65537}) {
            DataInputStream stream = input(ByteBuffer.allocate(6).putShort((short) 0xeefd).putInt(length).array());
            assertThrows(IOException.class, () -> ThinkerRideProtocol.readControl(stream));
        }
        byte[] packet = ThinkerRideProtocol.controlJson("{}");
        assertThrows(EOFException.class, () -> ThinkerRideProtocol.readControl(input(Arrays.copyOf(packet, packet.length - 1))));
        packet[packet.length - 1] = 0;
        assertThrows(IOException.class, () -> ThinkerRideProtocol.readControl(input(packet)));
        assertThrows(IOException.class, () -> ThinkerRideProtocol.readControl(input(new byte[]{2, 2, 0, 0, 0, 0})));
        assertThrows(IOException.class, () -> ThinkerRideProtocol.readControl(input(ThinkerRideProtocol.controlJson("{broken"))));
    }

    @Test public void activationIsCheckedOnlyForTucResponses() throws Exception {
        assertFalse(readJson("{\"func\":\"TUC\",\"tucs\":1}"));
        assertFalse(readJson("{\"func\":\"TUC\",\"act\":\"GET\"}"));
        assertFalse(readJson("{\"func\":\"INSIDENAVI\",\"tucs\":0}"));
        assertFalse(readJson("[]"));
        IOException error = assertThrows(IOException.class, () -> readJson("{\"func\":\"TUC\",\"tucs\":0}"));
        assertTrue(error.getMessage().contains("尚未激活"));
        assertThrows(IOException.class, () -> readJson("{\"func\":\"TUC\",\"tucs\":false}"));
    }

    @Test public void handshakeAndVideoHeadersMatchIosWireFixtures() {
        byte[] handshake = ThinkerRideProtocol.handshake();
        assertEquals(290, handshake.length);
        assertArrayEquals(new byte[]{1, 1, 0, 0, 0, 0, 1, 23, 0, 0, 0, 4, 0, 0, 0, 2, 1, 18, 0, 0, 1, 0},
            Arrays.copyOf(handshake, 22));
        assertArrayEquals(utf8("CarWithin"), Arrays.copyOfRange(handshake, 22, 31));
        assertArrayEquals(new byte[247], Arrays.copyOfRange(handshake, 31, 278));
        assertArrayEquals(new byte[]{1, 14, 0, 0, 0, 0, 1, 17, 0, 0, 0, 0}, Arrays.copyOfRange(handshake, 278, 290));

        byte[] header = ThinkerRideProtocol.videoHeader(1280, 640);
        assertEquals(69, header.length);
        assertEquals(0, header[0]);
        assertArrayEquals(utf8("android"), Arrays.copyOfRange(header, 1, 8));
        assertArrayEquals(new byte[57], Arrays.copyOfRange(header, 8, 65));
        assertArrayEquals(new byte[]{5, 0, 2, (byte) 128}, Arrays.copyOfRange(header, 65, 69));
        assertArrayEquals(new byte[]{2, 88, 4, 0}, Arrays.copyOfRange(ThinkerRideProtocol.videoHeader(600, 1024), 65, 69));
    }

    @Test public void rawBleChunksPreserveUtf8AndReassembleEscapedAndConcatenatedObjects() throws Exception {
        ThinkerRideProtocol.JsonStream stream = new ThinkerRideProtocol.JsonStream();
        byte[] prefix = utf8("\u0000{\"act\":\"send_pair");
        assertTrue(stream.append(prefix).isEmpty());
        List<JSONObject> messages = stream.append(utf8("result\",\"result\":1}{\"nested\":{\"text\":\"}\\\"\"}}"));
        assertEquals(2, messages.size());
        assertEquals("send_pairresult", messages.get(0).getString("act"));
        assertEquals(1, messages.get(0).getInt("result"));
        assertEquals("}\"", messages.get(1).getJSONObject("nested").getString("text"));

        byte[] json = utf8("{\"name\":\"仪表仪表仪表仪表\"}");
        assertArrayEquals(json, ThinkerRideProtocol.rawChunks(json, 100).get(0));
        List<byte[]> chunks = ThinkerRideProtocol.rawChunks(json, 20);
        assertEquals(2, chunks.size());
        assertEquals(20, chunks.get(0).length); // Splits a multibyte character.
        assertTrue(stream.append(chunks.get(0)).isEmpty());
        assertEquals("仪表仪表仪表仪表", stream.append(chunks.get(1)).get(0).getString("name"));
    }

    @Test public void bleAssemblerRecoversFromMalformedAndOversizedNotifications() throws Exception {
        ThinkerRideProtocol.JsonStream stream = new ThinkerRideProtocol.JsonStream();
        assertTrue(stream.append(utf8("{invalid}")).isEmpty());
        byte[] oversized = new byte[8193];
        Arrays.fill(oversized, (byte) 'x');
        oversized[0] = '{';
        assertTrue(stream.append(oversized).isEmpty());
        assertEquals(13, stream.append(utf8("{\"msg_id\":13}")).get(0).getInt("msg_id"));
    }

    @Test public void byteCatSplitsChecksumsPadsAndWrapsItsSequence() {
        ThinkerRideProtocol.ByteCat codec = new ThinkerRideProtocol.ByteCat(0xffff);
        byte[] payload = new byte[120];
        Arrays.fill(payload, (byte) 65);
        List<byte[]> frames = codec.encode(payload);
        assertEquals(2, frames.size());
        byte[] first = frames.get(0), last = frames.get(1);
        assertEquals(104, first.length);
        assertEquals(104, last.length);
        assertArrayEquals(new byte[]{(byte) 0xfe, (byte) 0xff, (byte) 0xff}, Arrays.copyOf(first, 3));
        assertArrayEquals(new byte[]{(byte) 0xfe, 0, 0}, Arrays.copyOf(last, 3));
        assertArrayEquals(payload, Avc.join(Arrays.copyOfRange(first, 3, 103), Arrays.copyOfRange(last, 3, 23)));
        assertEquals(0xff, first[103] & 0xff);
        assertArrayEquals(new byte[]{(byte) 0x87, (byte) 0x88, 0, (byte) 0xff}, Arrays.copyOfRange(last, 23, 27));
        assertArrayEquals(new byte[77], Arrays.copyOfRange(last, 27, 104));
        assertArrayEquals(new byte[]{(byte) 0xfe, 0, 1}, Arrays.copyOf(codec.encode(utf8("{}")).get(0), 3));
    }

    @Test public void loopbackWaitsForPairingThenStreamsAnnexBAndHeartbeats() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        TestBle ble = new TestBle();
        // Current Wi-Fi AP has no preconfigured dashboard address.
        try (ThinkerRideConnection connection = new ThinkerRideConnection(local, null, StreamProfile.kove450R(), ble::start, ble::close)) {
            FutureTask<Void> started = start(connection, ble);
            try (Socket control = connect(local, ThinkerRideConnection.CONTROL_PORT);
                 Socket mirror = connect(local, ThinkerRideConnection.MIRROR_PORT);
                 Socket video = connect(local, ThinkerRideConnection.VIDEO_PORT)) {
                DataInputStream controlInput = reader(control);
                assertEquals("{\"act\":\"GET\",\"func\":\"TUC\",\"msg_id\":27}", readJsonPacket(controlInput));
                OutputStream controlOutput = control.getOutputStream();
                controlOutput.write(ThinkerRideProtocol.KEEPALIVE);
                assertArrayEquals(new byte[]{2, 1, 0, 0, 0, 0}, read(controlInput, 6));
                assertArrayEquals(ThinkerRideProtocol.handshake(), read(controlInput, 290));
                assertEquals("{\"func\":\"INSIDENAVI\",\"msg_id\":27,\"query\":2}", readJsonPacket(controlInput));
                assertEquals("{\"func\":\"INSIDENAVI\",\"msg_id\":27,\"query\":1}", readJsonPacket(controlInput));
                controlOutput.write(ThinkerRideProtocol.controlJson("{\"func\":\"TUC\",\"tucs\":1}"));
                controlOutput.write(ThinkerRideProtocol.KEEPALIVE);
                assertArrayEquals(ThinkerRideProtocol.KEEPALIVE, read(controlInput, 6));

                DataInputStream videoInput = reader(video);
                assertArrayEquals(ThinkerRideProtocol.videoHeader(1280, 640), read(videoInput, 69));
                assertArrayEquals(ThinkerRideProtocol.KEEPALIVE, read(reader(mirror), 6));
                assertFalse(started.isDone());
                ble.ready.run();
                started.get(3, TimeUnit.SECONDS);

                byte[] frame = Avc.annexB(new byte[]{0, 0, 0, 2, 0x65, (byte) 0x88});
                connection.send(frame);
                // The video heartbeat and access unit share a socket and either can be next.
                byte[] next = read(videoInput, 6);
                if (Arrays.equals(next, ThinkerRideProtocol.KEEPALIVE)) next = read(videoInput, 6);
                else assertArrayEquals(ThinkerRideProtocol.KEEPALIVE, read(videoInput, 6));
                assertArrayEquals(new byte[]{0, 0, 0, 1, 0x65, (byte) 0x88}, next);

                connection.close();
                assertTrue(ble.closed.await(1, TimeUnit.SECONDS));
                assertThrows(IOException.class, () -> connection.send(frame));
                assertEquals(-1, controlInput.read());
            }
        }
    }

    @Test public void inactiveDashboardClosesSessionBeforeStreaming() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        TestBle ble = new TestBle();
        try (ThinkerRideConnection connection = new ThinkerRideConnection(local, local, StreamProfile.kove450R(), ble::start, ble::close)) {
            FutureTask<Void> started = start(connection, ble);
            ble.ready.run();
            try (Socket control = connect(local, ThinkerRideConnection.CONTROL_PORT)) {
                DataInputStream input = reader(control);
                readJsonPacket(input);
                control.getOutputStream().write(ThinkerRideProtocol.controlJson("{\"func\":\"TUC\",\"tucs\":0}"));
                ExecutionException error = assertThrows(ExecutionException.class, () -> started.get(3, TimeUnit.SECONDS));
                assertTrue(error.getCause().getMessage().contains("尚未激活"));
                assertTrue(ble.closed.await(1, TimeUnit.SECONDS));
                assertEquals(-1, input.read());
            }
        }
    }

    @Test public void shutdownWhileWaitingReleasesAllListeners() throws Exception {
        InetAddress local = InetAddress.getByName("127.0.0.1");
        TestBle ble = new TestBle();
        try (ThinkerRideConnection connection = new ThinkerRideConnection(local, local, StreamProfile.kove450R(), ble::start, ble::close)) {
            FutureTask<Void> started = start(connection, ble);
            connection.close();
            assertTrue(ble.closed.await(1, TimeUnit.SECONDS));
            ExecutionException error = assertThrows(ExecutionException.class, () -> started.get(3, TimeUnit.SECONDS));
            assertTrue(error.getCause() instanceof IOException);
            for (int port : new int[]{ThinkerRideConnection.CONTROL_PORT, ThinkerRideConnection.MIRROR_PORT, ThinkerRideConnection.VIDEO_PORT}) {
                try (ServerSocket bound = new ServerSocket()) {
                    bound.setReuseAddress(true);
                    bound.bind(new InetSocketAddress(local, port));
                }
            }
        }
    }

    @Test public void presetIsIndependentOfOtherKoveTransports() {
        StreamProfile profile = StreamProfile.kove450R();
        assertEquals(1280, profile.width());
        assertEquals(640, profile.height());
        assertEquals(30, profile.fps());
        assertEquals(1280 * 640 * 3, profile.bitrate());
        assertEquals(StreamProfile.Codec.H264, profile.codec());
        assertEquals(StreamProfile.Transport.THINKERRIDE_TCP, profile.transport());
        assertEquals(profile, StreamProfile.decode(profile.encode()));
        assertEquals(StreamProfile.Transport.RT150E_TCP, StreamProfile.decode("480,720,24,4194304,0,0,0,80,15").transport());

        InstrumentModel model = InstrumentModel.KOVE_450R;
        assertEquals("凯越 450R（曼岛一代）（实验）", model.getTitle());
        assertEquals(profile, model.getProfile());
        assertFalse(model.getByteCatBLE());
        assertTrue(model.getUsesThinkerRide());
        assertTrue(model.getSupportsAp());
        assertFalse(model.getUsesNamedAp());
        assertNull(model.getApGateway());
        assertTrue(model.matchesP2p("Dashboard", false));
        assertFalse(model.matchesP2p(null, true));
        assertFalse(InstrumentModel.KOVE_450RR_MAN_ISLAND_2.getUsesThinkerRide());
    }

    private static final class TestBle {
        final CountDownLatch listening = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        Runnable ready;

        void start(Runnable ready, Consumer<String> failed) {
            this.ready = ready;
            listening.countDown();
        }

        void close() { closed.countDown(); }
    }

    private static FutureTask<Void> start(ThinkerRideConnection connection, TestBle ble) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> { connection.start(); return null; });
        new Thread(task, "thinkerride-test").start();
        assertTrue("All listeners must be ready before BLE starts", ble.listening.await(3, TimeUnit.SECONDS));
        return task;
    }

    private static Socket connect(InetAddress address, int port) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(address, port), 3000);
            socket.setSoTimeout(4000);
            return socket;
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    private static byte[] utf8(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static DataInputStream input(byte[] bytes) { return new DataInputStream(new ByteArrayInputStream(bytes)); }
    private static DataInputStream reader(Socket socket) throws IOException { return new DataInputStream(socket.getInputStream()); }

    private static boolean readJson(String json) throws IOException {
        return ThinkerRideProtocol.readControl(input(ThinkerRideProtocol.controlJson(json)));
    }

    private static String readJsonPacket(DataInputStream input) throws IOException {
        assertEquals(0xeefd, input.readUnsignedShort());
        String json = new String(read(input, input.readInt()), StandardCharsets.UTF_8);
        assertEquals(0xff, input.readUnsignedByte());
        return json;
    }

    private static byte[] read(DataInputStream input, int length) throws IOException {
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return bytes;
    }
}
