/*
 * GameServer.java - the authoritative networked game loop.
 *
 * Why it exists: it is the server half of the latency view comparison. Each tick (20 Hz) it steps the World,
 * asks the InterestManager which entities each player may see, and writes that filtered snapshot to the
 * player on the player port (default 7777). On the spectator port (default 7778) it broadcasts the
 * server-decision feed: the full unfiltered world plus, per player, the ids that player was just sent.
 * Comparing the two feeds shows how long it takes for a new entity to reach a client. It also answers
 * PING with PONG for clock sync and, on request, sends REVEAL records stamped with decision time.
 */
package server;

import common.Protocol;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Authoritative tick-based server: steps the world, filters it per client through an InterestManager, sends snapshots. */
public final class GameServer {
    private static final int TICK_HZ = 20;

    private final World world;
    private final InterestManager interest;
    private final int port;
    private final int spectatorPort;
    private final String bindHost;
    private final List<ClientConn> clients = new CopyOnWriteArrayList<>();
    private final List<SpectatorConn> spectators = new CopyOnWriteArrayList<>();

    private final AtomicLong entitiesSent = new AtomicLong();
    private final AtomicLong bytesSent = new AtomicLong();
    private int tick;

    /** bindHost "0.0.0.0" accepts connections on every interface, so other machines can connect. */
    public GameServer(World world, InterestManager interest, int port, int spectatorPort, String bindHost) {
        this.world = world;
        this.interest = interest;
        this.port = port;
        this.spectatorPort = spectatorPort;
        this.bindHost = bindHost;
    }

    /** Opens a ServerSocket with address reuse on the configured bind host and the given port. */
    private ServerSocket bind(int p) throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(InetAddress.getByName(bindHost), p));
        return s;
    }

    /** Non-loopback IPv4 addresses of this machine (what a player on the same LAN connects to). */
    private static List<String> localAddresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : java.util.Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                for (InetAddress a : java.util.Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address) {
                        out.add(a.getHostAddress() + " (" + ni.getName() + ")");
                    }
                }
            }
        } catch (IOException ignored) {
            // no interface list; caller prints what it has
        }
        return out;
    }

    /** Binds the player and spectator ports, starts their accept threads, and schedules the tick and report loops. */
    public void start() throws IOException {
        ServerSocket ss = bind(port);
        System.out.println("Server listening on " + bindHost + ":" + ss.getLocalPort() + ", algorithm " + interest.name());
        for (String a : localAddresses()) {
            System.out.println("  players connect with: --host " + a.substring(0, a.indexOf(' ')) + " --port "
                    + ss.getLocalPort() + "   " + a.substring(a.indexOf(' ') + 1));
        }
        System.out.println("  over the internet: forward TCP " + ss.getLocalPort()
                + (spectatorPort > 0 ? " (and " + spectatorPort + " for spectator/view tools)" : "")
                + " on your router to this machine and give players your public IP");

        Thread acceptor = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    Socket s = ss.accept();
                    s.setTcpNoDelay(true);
                    ClientConn c = new ClientConn(s);
                    clients.add(c);
                    c.startReader();
                } catch (IOException e) {
                    return;
                }
            }
        }, "acceptor");
        acceptor.setDaemon(true);
        acceptor.start();

        if (spectatorPort > 0) {
            ServerSocket sss = bind(spectatorPort);
            System.out.println("Spectator port " + spectatorPort + " (full unfiltered world)");
            Thread specAcceptor = new Thread(() -> {
                while (!sss.isClosed()) {
                    try {
                        Socket s = sss.accept();
                        s.setTcpNoDelay(true);
                        SpectatorConn c = new SpectatorConn(s);
                        spectators.add(c);
                        c.startReader();
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "spectator-acceptor");
            specAcceptor.setDaemon(true);
            specAcceptor.start();
        }

        ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor();
        loop.scheduleAtFixedRate(this::tickOnce, 0, 1000 / TICK_HZ, TimeUnit.MILLISECONDS);
        loop.scheduleAtFixedRate(this::report, 1, 1, TimeUnit.SECONDS);
    }

    /** One server tick: steps the world, sends each player its filtered snapshot, then broadcasts the spectator frame. */
    private void tickOnce() {
        try {
            world.step(1.0 / TICK_HZ);
            tick++;
            for (ClientConn c : clients) {
                c.sendSnapshot(tick);
            }
            if (!spectators.isEmpty()) {
                byte[] frame = buildSnapshot(tick);
                for (SpectatorConn s : spectators) {
                    s.send(frame);
                }
            }
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    /** Full world plus, per player, the ids that player was just sent. Spectators are not players. */
    private byte[] buildSnapshot(int tick) throws IOException {
        List<Entity> all = new ArrayList<>(world.all());
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(all.size() * 13 + 64);
        DataOutputStream o = new DataOutputStream(bytes);
        o.writeByte(Protocol.FULL_SNAPSHOT);
        o.writeInt(tick);
        o.writeInt(all.size());
        for (Entity e : all) {
            o.writeInt(e.id);
            o.writeFloat((float) e.x);
            o.writeFloat((float) e.y);
            o.writeByte(e.bot ? 0 : 1);
        }
        List<ClientConn> players = new ArrayList<>();
        for (ClientConn c : clients) {
            if (!c.dead && c.lastVisible != null) {
                players.add(c);
            }
        }
        o.writeInt(players.size());
        for (ClientConn c : players) {
            int[] vis = c.lastVisible;
            o.writeInt(c.avatar.id);
            o.writeInt(vis.length);
            for (int id : vis) {
                o.writeInt(id);
            }
        }
        o.flush();
        return bytes.toByteArray();
    }

    /** Sends OBSTACLE_RECTS once, right after the welcome message; nothing at all when the world has no obstacles. */
    private void writeObstacleRects(DataOutputStream out) throws IOException {
        Obstacles obs = world.getObstacles();
        if (obs != null) {
            Protocol.writeObstacleRects(out, obs.rectsAsFloats());
        }
    }

    /** Prints once per second the client/spectator/entity counts and the entities and bytes sent since the last report. */
    private void report() {
        System.out.printf("clients=%d spectators=%d entities=%d  sent/s: entities=%d bytes=%d%n",
                clients.size(), spectators.size(), world.all().size(), entitiesSent.getAndSet(0), bytesSent.getAndSet(0));
    }

    private final class SpectatorConn {
        private final Socket socket;
        private final DataOutputStream out;
        private volatile boolean dead;

        /** Wraps an accepted spectator socket and sends SPECTATE_WELCOME (world size, AOI radius, obstacle rects). */
        SpectatorConn(Socket socket) throws IOException {
            this.socket = socket;
            this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            synchronized (out) {
                out.writeByte(Protocol.SPECTATE_WELCOME);
                out.writeFloat((float) World.SIZE);
                out.writeFloat((float) World.SIZE);
                out.writeFloat((float) interest.radius());
                writeObstacleRects(out);
                out.flush();
            }
            System.out.println("spectator connected");
        }

        /** Spectators send nothing meaningful; any byte is ignored. Reading only detects the disconnect. */
        void startReader() {
            Thread t = new Thread(() -> {
                try {
                    while (socket.getInputStream().read() >= 0) {
                        // ignored
                    }
                } catch (IOException ignored) {
                    // disconnect
                } finally {
                    close();
                }
            }, "spectator-reader");
            t.setDaemon(true);
            t.start();
        }

        /** Writes one prebuilt spectator frame; closes the connection on a write error. */
        void send(byte[] frame) {
            if (dead) {
                return;
            }
            try {
                synchronized (out) {
                    out.write(frame);
                    out.flush();
                }
            } catch (IOException e) {
                close();
            }
        }

        /** Marks the spectator dead, removes it from the broadcast list and closes its socket (idempotent). */
        void close() {
            if (dead) {
                return;
            }
            dead = true;
            spectators.remove(this);
            try {
                socket.close();
            } catch (IOException ignored) {
                // already closing
            }
            System.out.println("spectator disconnected");
        }
    }

    private final class ClientConn {
        private final Socket socket;
        private final DataInputStream in;
        private final DataOutputStream out;
        private final Entity avatar;
        private volatile boolean dead;
        /** Ids sent to this player in the most recent snapshot (read by the spectator broadcast, same tick thread). */
        private volatile int[] lastVisible;
        /** Set once this player sent REQUEST_REVEALS; it then gets a REVEAL before a SNAPSHOT that adds entities. */
        private volatile boolean reveals;
        /** Tick-thread state for reveals: false until the first tick after the request has seeded the sets. */
        private boolean revealsPrimed;
        private Set<Integer> prevSent = new HashSet<>();
        private Set<Integer> prevSeen = new HashSet<>();

        /** Wraps an accepted player socket, spawns its avatar and sends WELCOME (avatar id, world size, radius, obstacles). */
        ClientConn(Socket socket) throws IOException {
            this.socket = socket;
            this.in = new DataInputStream(socket.getInputStream());
            this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            this.avatar = world.spawnPlayer();
            synchronized (out) {
                out.writeByte(Protocol.WELCOME);
                out.writeInt(avatar.id);
                out.writeFloat((float) World.SIZE);
                out.writeFloat((float) World.SIZE);
                out.writeFloat((float) interest.radius());
                writeObstacleRects(out);
                out.flush();
            }
            System.out.println("client " + avatar.id + " connected");
        }

        /** Starts the reader thread that handles INPUT, REQUEST_REVEALS and PING messages until the player disconnects. */
        void startReader() {
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        byte type = in.readByte();
                        if (type == Protocol.INPUT) {
                            float dx = in.readFloat();
                            float dy = in.readFloat();
                            world.setPlayerVelocity(avatar, dx, dy);
                        } else if (type == Protocol.REQUEST_REVEALS) {
                            reveals = true;
                        } else if (type == Protocol.PING) {
                            long t0 = in.readLong();
                            long t1 = Protocol.monoEpochMicros();
                            synchronized (out) {
                                Protocol.writePong(out, t0, t1, Protocol.monoEpochMicros());
                                out.flush();
                            }
                        }
                    }
                } catch (IOException ignored) {
                    // disconnect
                } finally {
                    close();
                }
            }, "reader-" + avatar.id);
            t.setDaemon(true);
            t.start();
        }

        /** Filters the world for this player, records the sent ids, writes any REVEAL, then writes the SNAPSHOT. */
        void sendSnapshot(int tick) {
            if (dead) {
                return;
            }
            try {
                List<Entity> visible = interest.visibleTo(avatar, world.all());
                long decisionMicros = Protocol.monoEpochMicros();
                int[] ids = new int[visible.size()];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = visible.get(i).id;
                }
                lastVisible = ids;
                List<Protocol.RevealRecord> revealed = reveals ? trackReveals(visible) : null;
                synchronized (out) {
                    if (revealed != null && !revealed.isEmpty()) {
                        Protocol.writeReveal(out, new Protocol.Reveal(tick, decisionMicros, Protocol.monoEpochMicros(),
                                revealed.toArray(new Protocol.RevealRecord[0])));
                    }
                    out.writeByte(Protocol.SNAPSHOT);
                    out.writeInt(tick);
                    out.writeInt(visible.size());
                    for (Entity e : visible) {
                        out.writeInt(e.id);
                        out.writeFloat((float) e.x);
                        out.writeFloat((float) e.y);
                    }
                    out.flush();
                }
                entitiesSent.addAndGet(visible.size());
                bytesSent.addAndGet(9L + (long) visible.size() * Protocol.ENTITY_BYTES);
            } catch (IOException e) {
                close();
            }
        }

        /**
         * Entities this snapshot adds (withheld -> sent) and entities that just became geometrically visible
         * (radius + line of sight) while already held. The first call only seeds the state.
         */
        private List<Protocol.RevealRecord> trackReveals(List<Entity> visible) {
            Set<Integer> sent = new HashSet<>();
            for (Entity e : visible) {
                sent.add(e.id);
            }
            Obstacles obs = world.getObstacles();
            double r2 = interest.radius() * interest.radius();
            Set<Integer> seen = new HashSet<>();
            List<Protocol.RevealRecord> out = new ArrayList<>();
            for (Entity e : world.all()) {
                if (e.id == avatar.id) {
                    continue;
                }
                double dx = e.x - avatar.x;
                double dy = e.y - avatar.y;
                double d2 = dx * dx + dy * dy;
                boolean geometric = d2 <= r2 && (obs == null || obs.lineOfSight(avatar.x, avatar.y, e.x, e.y));
                if (geometric) {
                    seen.add(e.id);
                }
                if (!revealsPrimed) {
                    continue;
                }
                byte kind;
                if (sent.contains(e.id) && !prevSent.contains(e.id)) {
                    kind = Protocol.REVEAL_WITHHELD;
                } else if (geometric && !prevSeen.contains(e.id) && prevSent.contains(e.id)) {
                    kind = Protocol.REVEAL_PREKNOWN;
                } else {
                    continue;
                }
                out.add(new Protocol.RevealRecord(e.id, kind, (float) e.x, (float) e.y, (float) e.vx, (float) e.vy,
                        (float) Math.sqrt(d2)));
            }
            revealsPrimed = true;
            prevSent = sent;
            prevSeen = seen;
            return out;
        }

        /** Marks the player dead, removes it and its avatar from the server and world, and closes the socket (idempotent). */
        void close() {
            if (dead) {
                return;
            }
            dead = true;
            clients.remove(this);
            world.remove(avatar.id);
            try {
                socket.close();
            } catch (IOException ignored) {
                // already closing
            }
            System.out.println("client " + avatar.id + " disconnected");
        }
    }
}
