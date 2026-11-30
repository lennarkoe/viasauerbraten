package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.map.MapEntities;
import dev.viasauerbraten.sauer.Game;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.instance.Instance;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * Pickup items of the map (entities.cpp): spawned state per entity index, floating item displays visible only
 * to the owning player, and the client-side pickup check ({@code checkitems}).
 */
final class MapItems {
    /** entities.cpp checkitems(): pickup distance from the feet position. */
    static final double PICKUP_DIST = 12;

    private final Player viewer;
    private MapEntities ents;
    private Instance instance;
    private final Set<Integer> spawned = new HashSet<>(), noPickup = new HashSet<>();
    private final Map<Integer, Entity> displays = new HashMap<>();

    MapItems(Player viewer) { this.viewer = viewer; }

    void setMap(MapEntities ents, Instance instance) {
        clearDisplays();
        this.ents = ents;
        this.instance = instance;
        refreshAll();
    }

    /** entities.cpp resetspawns(). */
    void reset() {
        spawned.clear();
        noPickup.clear();
        refreshAll();
    }

    /** spawnitems(force=false) on N_MAPCHANGE with items flag. */
    void spawnInitial(int mode) {
        if (Game.mNoItems(mode) || ents == null) return;
        for (MapEntities.Ent e : ents.items()) {
            int t = e.typeId();
            if (Game.mNoAmmo(mode) && t >= Game.I_SHELLS && t <= Game.I_CARTRIDGES) continue;
            if (!delaySpawn(t)) spawned.add(e.index());
            noPickup.remove(e.index());
        }
        refreshAll();
    }

    /** server.cpp delayspawn(). */
    static boolean delaySpawn(int type) {
        return type == Game.I_GREENARMOUR || type == Game.I_YELLOWARMOUR || type == Game.I_BOOST || type == Game.I_QUAD;
    }

    void setSpawned(int index, boolean on) {
        if (on) spawned.add(index); else spawned.remove(index);
        noPickup.remove(index);
        refresh(index);
    }

    boolean isSpawned(int index) { return spawned.contains(index); }

    int typeOf(int index) {
        return ents != null && index >= 0 && index < ents.all().size() ? ents.get(index).typeId() : -1;
    }

    /**
     * entities.cpp checkitems()/trypickup(): request every spawned item within reach that we can pick up.
     *
     * @param feet sauer feet position (eye - eyeheight)
     */
    void check(V3 feet, FpsState st, IntConsumer pickup) {
        if (ents == null) return;
        for (int idx : spawned.toArray(new Integer[0])) {
            if (noPickup.contains(idx)) continue;
            MapEntities.Ent e = ents.get(idx);
            V3 o = new V3(e.sauerPos().x(), e.sauerPos().y(), e.sauerPos().z());
            if (o.dist(feet) < PICKUP_DIST && st.canPickup(e.typeId())) {
                pickup.accept(idx);
                noPickup.add(idx); // even if someone else gets it first
            }
        }
    }

    /** Pure version of the distance rule for tests. */
    static boolean inReach(V3 item, V3 feet) { return item.dist(feet) < PICKUP_DIST; }

    private void refreshAll() {
        if (ents == null) return;
        for (MapEntities.Ent e : ents.items()) refresh(e.index());
    }

    private void refresh(int index) {
        boolean want = spawned.contains(index) && instance != null && ents != null;
        Entity cur = displays.get(index);
        if (want && cur == null) {
            MapEntities.Ent e = ents.get(index);
            Entity d = new Entity(EntityType.ITEM_DISPLAY);
            d.setNoGravity(true);
            int type = e.typeId();
            float scale = type == Game.I_QUAD || type == Game.I_BOOST ? 0.9f : 0.6f;
            d.editEntityMeta(ItemDisplayMeta.class, m -> {
                m.setItemStack(GameItems.pickupItem(type));
                m.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.VERTICAL);
                m.setScale(new Vec(scale, scale, scale));
                if (type == Game.I_QUAD) m.setGlowColorOverride(0x8080FF);
            });
            if (type == Game.I_QUAD || type == Game.I_BOOST || type == Game.I_YELLOWARMOUR) d.setGlowing(true);
            d.updateViewableRule(p -> p == viewer);
            Vec v = e.mcPos();
            d.setInstance(instance, new Pos(v.x(), v.y() + 0.45, v.z()));
            displays.put(index, d);
        } else if (!want && cur != null) {
            cur.remove();
            displays.remove(index);
        }
    }

    private void clearDisplays() {
        for (Entity e : displays.values()) e.remove();
        displays.clear();
    }

    void close() { clearDisplays(); }
}
