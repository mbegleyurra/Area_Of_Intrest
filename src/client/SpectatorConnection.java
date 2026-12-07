/*
 * Why this file exists: the latency view needs to know what the server DECIDED to send, not only what arrived.
 * What it does for the program: it connects to the server's spectator port (7778), which sends the unfiltered
 * world plus, per player, the exact entity ids the server chose to send that tick. This is the
 * "server-decision feed" side of the latency comparison; LatencyViewApp draws it in the left panel and compares
 * it against the 7777 player feed from Connection.
 */
package client;

import common.Protocol;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.function.Consumer;

/** Connects to the spectator port and reads unfiltered full-world snapshots. */
public final class SpectatorConnection implements AutoCloseable {
    /**
     * @param playerIds  ids of connected players
     * @param visible    visible[i] = entity ids the server sent to playerIds[i] this tick
     */
    public record FullSnapshot(int tick, int[] ids, float[] xs, float[] ys, int[] playerIds, int[][] visible) {
    }

    private final Socket socket;
    private final DataInputStream in;

    /** Connects to the spectator port, checks for SPECTATE_WELCOME and skips its world size and radius fields. */
    public SpectatorConnection(String host, int port) throws IOException {
        socket = new Socket(host, port);
        socket.setTcpNoDelay(true);
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        byte type = in.readByte();
        if (type != Protocol.SPECTATE_WELCOME) {
            socket.close();
            throw new IOException("expected SPECTATE_WELCOME, got " + type
                    + " (is this the spectator port? default is player port + 1)");
        }
        in.readFloat();
        in.readFloat();
        in.readFloat();
    }

    /** Blocks reading snapshots until the connection closes. */
    public void readLoop(Consumer<FullSnapshot> onSnapshot) {
        try {
            while (true) {
                byte type = in.readByte();
                if (type == Protocol.OBSTACLE_RECTS) {
                    Protocol.readObstacleRects(in);
                    continue;
                }
                if (type != Protocol.FULL_SNAPSHOT) {
                    throw new IOException("unexpected message type " + type);
                }
                int tick = in.readInt();
                int n = in.readInt();
                int[] ids = new int[n];
                float[] xs = new float[n];
                float[] ys = new float[n];
                for (int i = 0; i < n; i++) {
                    ids[i] = in.readInt();
                    xs[i] = in.readFloat();
                    ys[i] = in.readFloat();
                    in.readByte();
                }
                int p = in.readInt();
                int[] playerIds = new int[p];
                int[][] visible = new int[p][];
                for (int i = 0; i < p; i++) {
                    playerIds[i] = in.readInt();
                    int m = in.readInt();
                    visible[i] = new int[m];
                    for (int j = 0; j < m; j++) {
                        visible[i][j] = in.readInt();
                    }
                }
                onSnapshot.accept(new FullSnapshot(tick, ids, xs, ys, playerIds, visible));
            }
        } catch (IOException e) {
            // closed
        }
    }

    /** Closes the spectator socket, which also ends readLoop. */
    @Override
    public void close() throws IOException {
        socket.close();
    }
}
