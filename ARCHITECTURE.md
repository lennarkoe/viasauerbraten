# viasauerbraten – Architecture

Minecraft 26.3 (Minestom `26_3-SNAPSHOT`, Java 25) proxy/adapter. Cracked (offline-mode)
Minecraft clients join; for every MC player the proxy opens its own Sauerbraten client
connection (ENet/UDP) to the backend `79.218.95.166:37010` (protocol 260, Sauerbraten 2020 ed.)
and translates both ways. The Sauerbraten server stays authoritative; the proxy behaves like a
regular Sauerbraten client.

Reference C++ sources (read-only): the scratchpad `src/` folder given in your brief
(`fpsgame/client.cpp`, `server.cpp`, `game.h`, `weapon.cpp`, `entities.cpp`, `ctf.h`, `capture.h`,
`collect.h`, `engine/worldio.cpp`, `octa.h`, `physics.cpp`, `enet/protocol.c`, …).

## Packages & ownership

| Package | Content | Owner |
|---|---|---|
| `dev.viasauerbraten` | `Main`, `Config`, `Coords` (coordinate/angle conversion – single source of truth) | lead |
| `dev.viasauerbraten.sauer` | `SauerBuf`, `CubeCharset` (lead), `N` message ids, `SauerClient`, `SauerListener`, message parsing/writing, `PositionCodec` | protocol agent |
| `dev.viasauerbraten.enet` | ENet 1.3 client (UDP) | protocol agent |
| `dev.viasauerbraten.map` | OGZ loader, voxelizer, texture→block mapping, Minestom instance builder, map entities | map agent |
| `dev.viasauerbraten.bridge.movement` | MC movement → N_POS, remote players as MC entities, teleporters, jumppads, physics attributes | movement agent |
| `dev.viasauerbraten.bridge.game` | weapons/shooting/hit detection, damage/death/respawn, items, HUD, chat, scoreboard, game modes (ctf/capture/collect) | gameplay agent |
| `dev.viasauerbraten.proxy` | Minestom server bootstrap, login (offline), `ProxySession` glue per player | lead |

Do not edit classes owned by another agent. If you need something from another package, write
it against its public API and note the requirement in your final report.

## Conventions

- Coordinates: ALWAYS go through `dev.viasauerbraten.Coords` (SCALE = 8 sauer units per block,
  sauer z-up ↔ MC y-up, sauer y → MC z directly (same handedness, no mirroring); sauer pos = eye,
  MC pos = feet).
- Sauerbraten network ints: `SauerBuf` (`putInt/getInt/putUInt/getUInt/putFloat/putString`).
- Threading: the ENet client runs on its own thread and calls `SauerListener` there. Bridge
  code must hop onto Minestom's thread for entity/world changes where required
  (`player.scheduleNextTick` / `MinecraftServer.getSchedulerManager()`), or use thread-safe APIs.
- Logging: slf4j (`org.slf4j.LoggerFactory`).
- Build: `./gradlew compileJava`, tests `./gradlew test`.
