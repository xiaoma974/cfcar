package com.example.carwithin;

import java.util.LinkedHashMap;
import java.util.Map;

final class NinebotJpegHeartbeat {
    enum State { WAITING, READY, LOST }

    private static final long TIMEOUT_MS = 4_000;
    private final Map<Integer, Long> pending = new LinkedHashMap<>();
    private long lastConfirmedProbe = -1;

    void sent(int counter, long now) {
        pending.values().removeIf(sentAt -> now - sentAt >= TIMEOUT_MS);
        pending.put(counter, now);
    }

    long receive(int counter, long now) {
        if (counter == -1 || state(now) == State.LOST) return -1;
        Long sentAt = pending.remove(counter);
        if (sentAt == null || sentAt <= lastConfirmedProbe || now - sentAt >= TIMEOUT_MS) return -1;
        lastConfirmedProbe = sentAt;
        return now - sentAt;
    }

    State state(long now) {
        if (lastConfirmedProbe < 0) return State.WAITING;
        return now - lastConfirmedProbe < TIMEOUT_MS ? State.READY : State.LOST;
    }
}
