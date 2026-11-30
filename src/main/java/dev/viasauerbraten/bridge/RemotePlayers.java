package dev.viasauerbraten.bridge;

import net.minestom.server.entity.Entity;

import java.util.Collection;

/**
 * Other Sauerbraten players (and bots) as seen by this session. Implemented by the movement bridge,
 * registered as {@code session.register(RemotePlayers.class, impl)}; consumed by gameplay
 * (hit detection, held-item display, nametags/team colours, death animations).
 * All positions in Sauerbraten world units (eye position, z up). Thread-safe.
 */
public interface RemotePlayers {

    interface Remote {
        int clientNum();
        String name();
        String team();
        /** Sauer client state, see Game.CS_* (alive, dead, spawning, lagged, editing, spectator). */
        int state();
        int lifeSequence();
        /** Latest eye position in sauer units {x,y,z}. */
        double[] eye();
        /** Latest velocity in sauer units/second {x,y,z}. */
        double[] velocity();
        float yaw();
        float pitch();
        /** Millis (System.currentTimeMillis) of the last position update. */
        long lastUpdate();
        /** The Minecraft entity that represents this player, or null if not currently shown. */
        Entity entity();
    }

    Remote get(int clientNum);
    Collection<? extends Remote> all();
}
