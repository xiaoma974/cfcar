package com.example.carwithin;

import org.junit.Test;

import static com.example.carwithin.NinebotJpegHeartbeat.State.*;
import static org.junit.Assert.assertEquals;

public class NinebotJpegHeartbeatTest {
    @Test
    public void waitsForReplyToARecentProbeSentByThisSession() {
        NinebotJpegHeartbeat heartbeat = new NinebotJpegHeartbeat();
        assertEquals(-1, heartbeat.receive(0, 999));
        heartbeat.sent(0, 1_000);
        assertEquals(-1, heartbeat.receive(-1, 1_025));
        assertEquals(-1, heartbeat.receive(1, 1_050));
        assertEquals(WAITING, heartbeat.state(1_050));
        assertEquals(75, heartbeat.receive(0, 1_075));
        assertEquals(READY, heartbeat.state(1_075));
    }

    @Test
    public void expiredProbeCannotStartAWaitingSession() {
        NinebotJpegHeartbeat heartbeat = new NinebotJpegHeartbeat();
        heartbeat.sent(0, 0);
        assertEquals(-1, heartbeat.receive(0, 4_000));
        assertEquals(WAITING, heartbeat.state(4_000));
        heartbeat.sent(1, 4_000);
        assertEquals(25, heartbeat.receive(1, 4_025));
        assertEquals(READY, heartbeat.state(4_025));
    }

    @Test
    public void onlyNewerConfirmedProbeExtendsSession() {
        NinebotJpegHeartbeat heartbeat = new NinebotJpegHeartbeat();
        heartbeat.sent(0, 0);
        assertEquals(20, heartbeat.receive(0, 20));
        heartbeat.sent(1, 1_000);
        heartbeat.sent(2, 2_000);
        assertEquals(20, heartbeat.receive(2, 2_020));
        assertEquals(-1, heartbeat.receive(1, 2_030));
        assertEquals(-1, heartbeat.receive(2, 5_990));
        assertEquals(READY, heartbeat.state(5_999));
        heartbeat.sent(3, 5_999);
        assertEquals(-1, heartbeat.receive(3, 6_000));
        assertEquals(LOST, heartbeat.state(6_000));

        NinebotJpegHeartbeat restarted = new NinebotJpegHeartbeat();
        assertEquals(-1, restarted.receive(3, 6_010));
        assertEquals(WAITING, restarted.state(6_010));
    }
}
