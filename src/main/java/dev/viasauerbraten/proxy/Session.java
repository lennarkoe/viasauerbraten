package dev.viasauerbraten.proxy;

import dev.viasauerbraten.Config;
import dev.viasauerbraten.map.LoadedMap;
import dev.viasauerbraten.sauer.SauerClient;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;

import java.util.HashMap;
import java.util.Map;

/**
 * Per Minecraft player: the Minecraft side, the Sauerbraten client connection and the
 * currently loaded map. Created by ProxyServer (lead). Bridges get this in their constructor.
 *
 * Map/instance change at N_MAPCHANGE: the lead swaps {@link #map()} / {@link #instance()} and calls
 * {@link Bridge#onMapLoaded(Session)} on every bridge, on the Minestom thread, after the player has been
 * moved into the new instance.
 */
public final class Session {
    private final Config config;
    private final Player player;
    private final SauerClient sauer;
    private final ListenerFanout fanout;
    private volatile LoadedMap map;
    private volatile Instance instance;
    private final Map<Class<?>, Object> services = new HashMap<>();

    public Session(Config config, Player player, SauerClient sauer, ListenerFanout fanout) {
        this.config = config;
        this.player = player;
        this.sauer = sauer;
        this.fanout = fanout;
    }

    public Config config() { return config; }
    public Player player() { return player; }
    public SauerClient sauer() { return sauer; }
    public LoadedMap map() { return map; }
    public Instance instance() { return instance; }

    void setMap(LoadedMap map, Instance instance) { this.map = map; this.instance = instance; }

    /** Simple service registry so bridges can find each other (e.g. RemotePlayers). */
    public synchronized <T> void register(Class<T> type, T service) { services.put(type, service); }
    public synchronized <T> T get(Class<T> type) { return type.cast(services.get(type)); }

    /** Lifecycle hooks a bridge may implement in addition to SauerListener. */
    public interface Bridge {
        /** Called on the Minestom thread when the player is in the instance of a (new) map. */
        default void onMapLoaded(Session session) {}
        /** Called every Minestom tick (50 ms) while the player is online, on the Minestom thread. */
        default void tick(Session session) {}
        /** Called once when the MC player or the sauer connection goes away. */
        default void close(Session session) {}
    }
}
