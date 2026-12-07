/*
 * Why this file exists: it is the single shared definition of the binary wire protocol, used by BOTH the server
 * and every client, so the two sides always agree on message type bytes, field order and sizes.
 * What it does for the program: it defines the message ids for the player port (7777: WELCOME, SNAPSHOT, INPUT,
 * PING/PONG, REVEAL) and the spectator port (7778: SPECTATE_WELCOME, FULL_SNAPSHOT), the shared monotonic
 * microsecond clock used for latency timestamps, and the read/write helpers for the latency messages. The latency
 * view compares the 7777 player feed (what the client actually received) against the 7778 server-decision feed
 * (what the server decided to send), and both feeds are decoded according to this file.
 */
package common;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * Wire protocol (big-endian, via DataInput/DataOutput streams).
 *
 * PLAYER connection (main port, default 7777):
 * Server -> client:
 *   WELCOME  : byte 1, int clientId, float worldW, float worldH, float interestRadius
 *   SNAPSHOT : byte 2, int tick, int count, count * (int id, float x, float y)
 * Client -> server:
 *   INPUT    : byte 3, float dx, float dy   (each in -1..1)
 *
 * SPECTATOR connection (separate port, default main port + 1).
 * A spectator never spawns an avatar, is never counted as a player, sends nothing, and receives
 * the UNFILTERED world every tick.
 * Server -> spectator:
 *   SPECTATE_WELCOME : byte 4, float worldW, float worldH, float interestRadius
 *   FULL_SNAPSHOT    : byte 5, int tick,
 *                      int count, count * (int id, float x, float y, byte isPlayer 0/1),
 *                      int players, players * (int playerId, int visibleCount, visibleCount * int entityId)
 *   The per-player id lists are exactly the entities that were sent to that player in the SNAPSHOT
 *   of the same tick (the server reuses the InterestManager result, it does not recompute it).
 *
 * OBSTACLE RECTS (sent on BOTH connection types):
 *   OBSTACLE_RECTS : byte 9, int count, count * (float x, float y, float w, float h)
 *   Axis-aligned rectangles covering [x, x+w] x [y, y+h] in world units. These are the server's
 *   collision obstacles. Sent exactly once, immediately after WELCOME (player) or SPECTATE_WELCOME
 *   (spectator), before the first SNAPSHOT/FULL_SNAPSHOT, and only when the server has an obstacle map.
 *
 * REAL NETWORK LATENCY (opt-in, per PLAYER connection; works across two machines):
 * All times below are "mono epoch micros" (see monoEpochMicros): microseconds on the sender's own clock, anchored
 * to the Unix epoch once per process and advanced by System.nanoTime, so they never jump. Two machines' clocks
 * differ by an unknown offset; the client estimates it from PING/PONG (NTP-style) and corrects with it.
 * Player -> server:
 *   PING            : byte 12, long t0 (client send time)
 *   REQUEST_REVEALS : byte 14 (no body)
 * Server -> player:
 *   PONG   : byte 13, long t0 (echoed), long t1 (server receive), long t2 (server send)
 *            client receive t3: rtt = (t3 - t0) - (t2 - t1), offset(server - client) = ((t1 - t0) + (t2 - t3)) / 2
 *   REVEAL : byte 15, int tick, long decisionMicros, long sendMicros, int count,
 *            count * (int id, byte kind, float x, float y, float vx, float vy, float distance)
 *            Sent once per tick, only when count > 0 and only after REQUEST_REVEALS, immediately BEFORE the SNAPSHOT
 *            of the same tick. decisionMicros = when the interest manager finished deciding this tick's visible
 *            set; sendMicros = just before this player's frame is written to the socket.
 *            kind REVEAL_WITHHELD (0): the entity was NOT in the previous snapshot and is in this one (withheld ->
 *            sent). kind REVEAL_PREKNOWN (1): the entity just became geometrically visible to the player (within
 *            the interest radius and, when the map has obstacles, with a clear line of sight) but the client
 *            already held it, so it costs no network wait. x,y,vx,vy = entity state at the decision (world units,
 *            units/s); distance = to the player.
 */
public final class Protocol {
    public static final byte WELCOME = 1;
    public static final byte SNAPSHOT = 2;
    public static final byte INPUT = 3;
    public static final byte SPECTATE_WELCOME = 4;
    public static final byte FULL_SNAPSHOT = 5;
    public static final byte OBSTACLE_RECTS = 9;
    public static final byte PING = 12;
    public static final byte PONG = 13;
    public static final byte REQUEST_REVEALS = 14;
    public static final byte REVEAL = 15;

    public static final byte REVEAL_WITHHELD = 0;
    public static final byte REVEAL_PREKNOWN = 1;

    private static final int MAX_REVEAL_RECORDS = 1_000_000;

    public static final int DEFAULT_PORT = 7777;

    /** Bytes of one entity record inside a snapshot. */
    public static final int ENTITY_BYTES = 12;

    private static final int MAX_OBSTACLE_RECTS = 100_000;

    private static final long ANCHOR_EPOCH_MICROS = nowEpochMicros();
    private static final long ANCHOR_NANOS = System.nanoTime();

    /** Monotonic microseconds on this process's clock, anchored once to the Unix epoch (never jumps backwards). */
    public static long monoEpochMicros() {
        return ANCHOR_EPOCH_MICROS + (System.nanoTime() - ANCHOR_NANOS) / 1000;
    }

    /** One record of a REVEAL message. */
    public record RevealRecord(int id, byte kind, float x, float y, float vx, float vy, float distance) {
    }

    /** Body of a REVEAL message. */
    public record Reveal(int tick, long decisionMicros, long sendMicros, RevealRecord[] records) {
    }

    /** Writes a complete PING message (type byte included). */
    public static void writePing(DataOutput out, long t0) throws IOException {
        out.writeByte(PING);
        out.writeLong(t0);
    }

    /** Writes a complete PONG message (type byte included). */
    public static void writePong(DataOutput out, long t0, long t1, long t2) throws IOException {
        out.writeByte(PONG);
        out.writeLong(t0);
        out.writeLong(t1);
        out.writeLong(t2);
    }

    /** Reads the body of a PONG message (type byte already consumed): {t0, t1, t2}. */
    public static long[] readPong(DataInput in) throws IOException {
        return new long[] {in.readLong(), in.readLong(), in.readLong()};
    }

    /** Writes a complete REVEAL message (type byte included). */
    public static void writeReveal(DataOutput out, Reveal r) throws IOException {
        out.writeByte(REVEAL);
        out.writeInt(r.tick());
        out.writeLong(r.decisionMicros());
        out.writeLong(r.sendMicros());
        out.writeInt(r.records().length);
        for (RevealRecord e : r.records()) {
            out.writeInt(e.id());
            out.writeByte(e.kind());
            out.writeFloat(e.x());
            out.writeFloat(e.y());
            out.writeFloat(e.vx());
            out.writeFloat(e.vy());
            out.writeFloat(e.distance());
        }
    }

    /** Reads the body of a REVEAL message (type byte already consumed). */
    public static Reveal readReveal(DataInput in) throws IOException {
        int tick = in.readInt();
        long decision = in.readLong();
        long send = in.readLong();
        int n = in.readInt();
        if (n < 0 || n > MAX_REVEAL_RECORDS) {
            throw new IOException("implausible reveal count " + n);
        }
        RevealRecord[] recs = new RevealRecord[n];
        for (int i = 0; i < n; i++) {
            recs[i] = new RevealRecord(in.readInt(), in.readByte(), in.readFloat(), in.readFloat(), in.readFloat(),
                    in.readFloat(), in.readFloat());
        }
        return new Reveal(tick, decision, send, recs);
    }

    /** Wall-clock microseconds since the Unix epoch. */
    private static long nowEpochMicros() {
        java.time.Instant now = java.time.Instant.now();
        return now.getEpochSecond() * 1_000_000L + now.getNano() / 1000;
    }

    /** Writes a complete OBSTACLE_RECTS message (type byte included). rects = x,y,w,h per obstacle. */
    public static void writeObstacleRects(DataOutput out, float[] rects) throws IOException {
        if (rects.length % 4 != 0) {
            throw new IllegalArgumentException("rects length must be a multiple of 4");
        }
        out.writeByte(OBSTACLE_RECTS);
        out.writeInt(rects.length / 4);
        for (float f : rects) {
            out.writeFloat(f);
        }
    }

    /** Reads the body of an OBSTACLE_RECTS message; the type byte has already been consumed. */
    public static float[] readObstacleRects(DataInput in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MAX_OBSTACLE_RECTS) {
            throw new IOException("implausible obstacle count " + n);
        }
        float[] rects = new float[n * 4];
        for (int i = 0; i < rects.length; i++) {
            rects[i] = in.readFloat();
        }
        return rects;
    }

    /** Private constructor: Protocol only holds constants and static helpers and is never instantiated. */
    private Protocol() {
    }
}
