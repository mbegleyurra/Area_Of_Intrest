# AOI Latency View

Competitive games often withhold information about other players until the server decides a client should see them (area-of-interest filtering, line-of-sight checks), to stop wallhacks. This project measures what that costs: when a hidden entity becomes visible, how long does it take from the server's decision until it is on the client's screen? A server simulates a world of moving bots and walls, and the latency view window connects to it as a player and shows, live, what the server decided to send next to what the client has actually received, with the measured times.

## Requirements
(Not made for Windows PCs)

- Java 21 (JDK)
- Maven 3.9+ on the PATH (`mvn`)

The scripts build the project themselves (`mvn -q package`).

## Run on one computer

Starts a server in the background and opens the latency view connected to it. Closing the window stops both.

```sh
./run-latency-view.sh --local [algo] [simDelayMs]
```

`algo` is the server's filtering method:

- `distance` - send every entity within the radius
- `ray` - within the radius and with a clear line of sight (walls hide entities)
- `all` - send everything, always (baseline: nothing is ever withheld)

## Run across two computers

On the host computer, start the server:

```sh
./run-server.sh [algo=distance] [bots=300] [radius=150] [port=7777] [seed=42]
```

The server listens on all interfaces: port 7777 for players and port 7778 (port + 1) for the spectator feed.

On the player computer, open the latency view with the host's IP address:

```sh
./run-latency-view.sh <hostIP>
```

## What the window shows

- **Left panel** - Spectator port (7778): every entity the server has filtering for distance
- **Right panel** - what this client has actually received on the player port (7777). Yellow rings mark entities the server already decided to send that have not arrived yet.
- **entities received / decided but not yet received** - counts for the two panels; `reveals` is how many withheld entities have been measured, `preknown` how many became visible while the client already had them (no wait).
- **RTT min/avg/p95/max** - measured round-trip time from ping/pong messages.
- **clock offset** - estimated difference between the server's clock and this computer's clock, used to compare timestamps from the two machines (ping pong method).
- **withheld -> on client** - for each entity the server had withheld and then sent: time from the server's decision to the entity arriving here (mean, p95, max).
- **server decision->send** - part of that time spent on the server between deciding and writing to the network.
- **network one-way** - part of that time spent travelling from server to client.
- **entity moved meanwhile** - how far the entity moved during latency, in world units (world is 1000x1000).
- **Bar chart** - one bar per withheld entity, its withheld -> on client time.

Controls: SPACE toggles auto-wander, arrow keys steer.

## Simulated delay

`simDelayMs` adds an artificial delay in each direction on the client, to see the effect of a slower connection without a real one. The default is 0 (real network only). When it is set, the window labels the numbers as SIMULATED.
