/*
 * Why this file exists: it turns raw timestamps into the latency numbers the project is measuring.
 * What it does for the program: it listens to the 7777 player connection's PONG and REVEAL callbacks, estimates
 * the clock offset between client and server, and computes per-reveal latency (server decision -> send ->
 * on client). LatencyViewApp shows these numbers under its comparison of the 7777 player feed against the 7778
 * server-decision feed.
 */
package client;

import common.Protocol;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.ToDoubleFunction;

/**
 * Real network latency bookkeeping for one player connection (no UI, thread-safe).
 *
 * <p>Clock sync (NTP-style) from PING/PONG: for t0 client send, t1 server receive, t2 server send, t3 client
 * receive, rtt = (t3 - t0) - (t2 - t1) and offset = ((t1 - t0) + (t2 - t3)) / 2 is "server clock minus client
 * clock". The offset estimate is the offset of the lowest-RTT sample among the last {@link #OFFSET_WINDOW} (the
 * least queued exchange is the most symmetric one). Its error is at most half the path asymmetry.
 *
 * <p>For every REVEAL record of kind WITHHELD (the server had withheld the entity and now sends it):
 * <ul>
 *   <li>decision_to_send_ms = server send - server decision (server clock only, exact)</li>
 *   <li>oneway_offset_ms    = client receive - (server send - offset)  (needs the offset estimate)</li>
 *   <li>total_offset_ms     = client receive - (server decision - offset): withheld -> on client</li>
 *   <li>peek_units          = entity speed * total_offset_ms: how far it moved while the client did not know</li>
 * </ul>
 * Kind PREKNOWN records (became visible while the client already held the entity) are counted with 0 latency.
 * Reveals that arrive before the first PONG are skipped (no clock estimate yet).
 */
public final class NetLatencyMeter implements Connection.NetListener {
    private static final int OFFSET_WINDOW = 64;

    /** One measured reveal of a withheld entity. Times in ms, distances in world units. */
    public record RevealSample(double decisionToSendMs, double oneWayOffsetMs, double totalOffsetMs,
                               double peekUnits) {
    }

    /** Summary statistics over a list of values. */
    public record Stats(int count, double min, double mean, double p95, double max) {
        /** Builds count, min, mean, p95 and max from the values; all NaN (count 0) for an empty list. */
        static Stats of(List<Double> values) {
            if (values.isEmpty()) {
                return new Stats(0, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
            }
            List<Double> s = new ArrayList<>(values);
            Collections.sort(s);
            double sum = 0;
            for (double v : s) {
                sum += v;
            }
            return new Stats(s.size(), s.get(0), sum / s.size(), pct(s, 0.95), s.get(s.size() - 1));
        }

        /** Nearest-rank percentile p (0..1) of an already sorted, non-empty list. */
        private static double pct(List<Double> sorted, double p) {
            int i = (int) Math.ceil(p * sorted.size()) - 1;
            return sorted.get(Math.max(0, Math.min(sorted.size() - 1, i)));
        }
    }

    private final List<Double> rttAll = new ArrayList<>();
    private final ArrayDeque<double[]> window = new ArrayDeque<>();
    private final List<RevealSample> reveals = new ArrayList<>();
    private int preknown;

    /** Records one PING/PONG exchange: computes RTT and clock offset, keeps it in the offset window and RTT list. */
    @Override
    public synchronized void onPong(long t0, long t1, long t2, long t3) {
        double rtt = ((t3 - t0) - (t2 - t1)) / 1000.0;
        double offset = ((t1 - t0) + (t2 - t3)) / 2000.0;
        window.addLast(new double[] {rtt, offset});
        while (window.size() > OFFSET_WINDOW) {
            window.pollFirst();
        }
        rttAll.add(rtt);
    }

    /** Counts PREKNOWN records and stores a latency sample for each WITHHELD record (once a clock estimate exists). */
    @Override
    public synchronized void onReveal(Protocol.Reveal r, long receivedMicros) {
        for (Protocol.RevealRecord rec : r.records()) {
            if (rec.kind() == Protocol.REVEAL_PREKNOWN) {
                preknown++;
                continue;
            }
            if (window.isEmpty()) {
                continue;
            }
            reveals.add(sample(r, rec, receivedMicros, offsetMs()));
        }
    }

    /** Pure computation of one sample; offsetMs = server clock minus client clock. */
    private static RevealSample sample(Protocol.Reveal r, Protocol.RevealRecord rec, long receivedMicros,
                                       double offsetMs) {
        double offsetUs = offsetMs * 1000.0;
        double decisionToSend = (r.sendMicros() - r.decisionMicros()) / 1000.0;
        double oneWayOffset = (receivedMicros - (r.sendMicros() - offsetUs)) / 1000.0;
        double total = (receivedMicros - (r.decisionMicros() - offsetUs)) / 1000.0;
        double speed = Math.hypot(rec.vx(), rec.vy());
        return new RevealSample(decisionToSend, oneWayOffset, total, speed * total / 1000.0);
    }

    /** Current clock offset estimate (server minus client), ms; NaN before the first PONG. */
    public synchronized double offsetMs() {
        double bestRtt = Double.MAX_VALUE;
        double best = Double.NaN;
        for (double[] s : window) {
            if (s[0] < bestRtt) {
                bestRtt = s[0];
                best = s[1];
            }
        }
        return best;
    }

    /** Stats over every RTT measured so far, ms. */
    public synchronized Stats rttStats() {
        return Stats.of(rttAll);
    }

    /** Number of PREKNOWN reveal records seen (counted as 0 latency). */
    public synchronized int preknown() {
        return preknown;
    }

    /** Stats of one reveal field, e.g. stats(RevealSample::totalOffsetMs). */
    public synchronized Stats stats(ToDoubleFunction<RevealSample> f) {
        List<Double> v = new ArrayList<>(reveals.size());
        for (RevealSample s : reveals) {
            v.add(f.applyAsDouble(s));
        }
        return Stats.of(v);
    }

    /** Last n samples of one field (for live charts). */
    public synchronized List<Double> recent(ToDoubleFunction<RevealSample> f, int n) {
        List<Double> v = new ArrayList<>();
        for (int i = Math.max(0, reveals.size() - n); i < reveals.size(); i++) {
            v.add(f.applyAsDouble(reveals.get(i)));
        }
        return v;
    }
}
