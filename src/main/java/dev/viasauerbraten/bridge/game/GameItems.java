package dev.viasauerbraten.bridge.game;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minestom.server.component.DataComponents;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

import java.util.List;

import static dev.viasauerbraten.sauer.Game.*;

/**
 * Vanilla item mapping (no resource pack). Weapons are inert sticks that only borrow another item's model
 * ({@code item_model}), so right-click never triggers vanilla behaviour (no bow charging / slowdown).
 */
public final class GameItems {
    private GameItems() {}

    /** Hotbar slot == gun number (slot 0 fist .. slot 6 pistol). */
    public record GunLook(String name, String model, TextColor color, String info) {}

    public static final List<GunLook> GUNS = List.of(
            new GunLook("Chainsaw", "minecraft:iron_axe", NamedTextColor.GRAY, "melee, 50 dmg, range 14"),
            new GunLook("Shotgun", "minecraft:crossbow", NamedTextColor.GOLD, "20 pellets x 10 dmg"),
            new GunLook("Chaingun", "minecraft:blaze_rod", NamedTextColor.YELLOW, "30 dmg, 10 shots/s"),
            new GunLook("Rocket Launcher", "minecraft:firework_rocket", NamedTextColor.RED, "120 dmg splash"),
            new GunLook("Rifle", "minecraft:spyglass", NamedTextColor.AQUA, "100 dmg, long range"),
            new GunLook("Grenade Launcher", "minecraft:fire_charge", NamedTextColor.GREEN, "90 dmg bouncing grenades"),
            new GunLook("Pistol", "minecraft:iron_hoe", NamedTextColor.WHITE, "35 dmg"));

    public static ItemStack gunItem(int gun, int ammo, boolean selected) { return gunItem(gun, ammo, selected, false); }

    /** Client cooldown group of a gun's hotbar item (see SetCooldownPacket). */
    public static String cooldownGroup(int gun) { return "viasauerbraten:gun_" + gun; }

    /** @param active chainsaw currently running: shown as a netherite axe instead of the iron one. */
    public static ItemStack gunItem(int gun, int ammo, boolean selected, boolean active) {
        GunLook l = GUNS.get(gun);
        String model = gun == GUN_FIST && active ? "minecraft:netherite_axe" : l.model();
        int count = gun == GUN_FIST ? 1 : Math.clamp(ammo, 1, 99);
        Component name = Component.text(l.name(), l.color()).decoration(TextDecoration.ITALIC, false)
                .append(gun == GUN_FIST ? Component.empty() : Component.text("  " + ammo, NamedTextColor.WHITE));
        return ItemStack.builder(Material.DEBUG_STICK)
                .set(DataComponents.ITEM_MODEL, model)
                // own cooldown group per gun, so the reload sweep (like the ender pearl's) only covers this slot
                .set(DataComponents.USE_COOLDOWN, new net.minestom.server.item.component.UseCooldown(0.05f, cooldownGroup(gun)))
                .set(DataComponents.MAX_STACK_SIZE, 99)
                .set(DataComponents.CUSTOM_NAME, name)
                .set(DataComponents.LORE, List.of(
                        Component.text(l.info(), NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                        Component.text("Right click (hold) / left click: fire", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)))
                .set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, selected)
                .amount(count)
                .build();
    }

    /** Item used to show a map item / pickup of entity type I_SHELLS..I_QUAD. */
    public static ItemStack pickupItem(int type) {
        Material m = switch (type) {
            case I_SHELLS -> Material.CROSSBOW;
            case I_BULLETS -> Material.BLAZE_ROD;
            case I_ROCKETS -> Material.FIREWORK_ROCKET;
            case I_ROUNDS -> Material.SPYGLASS;
            case I_GRENADES -> Material.FIRE_CHARGE;
            case I_CARTRIDGES -> Material.IRON_HOE;
            case I_HEALTH -> Material.GLISTERING_MELON_SLICE;
            case I_BOOST -> Material.GOLDEN_APPLE;
            case I_GREENARMOUR -> Material.EMERALD;
            case I_YELLOWARMOUR -> Material.GOLD_INGOT;
            case I_QUAD -> Material.NETHER_STAR;
            default -> Material.BARRIER;
        };
        return ItemStack.of(m);
    }

    public static String pickupName(int type) {
        return switch (type) {
            case I_SHELLS -> "shells";
            case I_BULLETS -> "bullets";
            case I_ROCKETS -> "rockets";
            case I_ROUNDS -> "rifle rounds";
            case I_GRENADES -> "grenades";
            case I_CARTRIDGES -> "cartridges";
            case I_HEALTH -> "health";
            case I_BOOST -> "health boost";
            case I_GREENARMOUR -> "green armour";
            case I_YELLOWARMOUR -> "yellow armour";
            case I_QUAD -> "quad damage";
            default -> "item";
        };
    }

    public static ItemStack named(Material m, Component name) {
        return ItemStack.builder(m).set(DataComponents.CUSTOM_NAME, name.decoration(TextDecoration.ITALIC, false)).build();
    }
}
