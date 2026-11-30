package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.SauerClient;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.command.CommandManager;
import net.minestom.server.command.CommandSender;
import net.minestom.server.command.builder.Command;
import net.minestom.server.command.builder.arguments.ArgumentStringArray;
import net.minestom.server.command.builder.arguments.ArgumentType;
import net.minestom.server.entity.Player;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Minecraft commands mapped to Sauerbraten client messages. Registered once globally; each execution is
 * routed to the sender's {@link GameBridge} and runs on its tick.
 */
final class GameCommands {
    private GameCommands() {}

    private static final AtomicBoolean REGISTERED = new AtomicBoolean();

    static void registerOnce() {
        if (!REGISTERED.compareAndSet(false, true)) return;
        try {
            CommandManager cm = MinecraftServer.getCommandManager();
            if (cm == null) return;
            cm.register(simple("team", "<team>", (b, a) -> b.sauer().switchTeam(a[0])));
            cm.register(simple("name", "<name>", (b, a) -> b.sauer().switchName(a[0])));
            cm.register(noArgs("kill", b -> b.sauer().suicide()));
            cm.register(noArgs("suicide", b -> b.sauer().suicide()));
            cm.register(noArgs("taunt", b -> b.sauer().taunt()));
            cm.register(noArgs("dropflag", GameBridge::dropFlag));
            cm.register(noArgs("spectate", b -> b.sauer().spectator(b.selfCn(), b.sauer().ownState() != Game.CS_SPECTATOR)));
            cm.register(sauerCommand());
        } catch (Exception e) {
            REGISTERED.set(false);
            throw e;
        }
    }

    private static GameBridge bridge(CommandSender s) {
        return s instanceof Player p ? GameBridge.BY_PLAYER.get(p.getUuid()) : null;
    }

    private static Command noArgs(String name, java.util.function.Consumer<GameBridge> action) {
        Command c = new Command(name);
        c.setDefaultExecutor((sender, ctx) -> {
            GameBridge b = bridge(sender);
            if (b != null) b.post(() -> action.accept(b));
        });
        return c;
    }

    private static Command simple(String name, String usage, BiConsumer<GameBridge, String[]> action) {
        Command c = new Command(name);
        ArgumentStringArray args = ArgumentType.StringArray("args");
        c.setDefaultExecutor((sender, ctx) -> sender.sendMessage(Component.text("usage: /" + name + " " + usage, NamedTextColor.RED)));
        c.addSyntax((sender, ctx) -> {
            GameBridge b = bridge(sender);
            String[] a = ctx.get(args);
            if (b != null && a.length > 0) b.post(() -> action.accept(b, new String[]{String.join(" ", a)}));
        }, args);
        return c;
    }

    static final String SAUER_HELP = "/sauer map <map> [mode] | mode <mode> | mastermode <0-3> | setmaster <0|1> | kick <cn> [reason] | "
            + "spectator <cn> <0|1> | setteam <cn> <team> | pause <0|1> | gamespeed <pct> | addbot [skill] | delbot | "
            + "clearbans | intermission | servcmd <text> | players";

    private static Command sauerCommand() {
        Command c = new Command("sauer");
        ArgumentStringArray args = ArgumentType.StringArray("args");
        c.setDefaultExecutor((sender, ctx) -> sender.sendMessage(Component.text(SAUER_HELP, NamedTextColor.YELLOW)));
        c.addSyntax((sender, ctx) -> {
            GameBridge b = bridge(sender);
            String[] a = ctx.get(args);
            if (b != null && a.length > 0) b.post(() -> {
                String err = runSauer(b, a);
                if (err != null) b.player().sendMessage(Component.text(err, NamedTextColor.RED));
            });
        }, args);
        return c;
    }

    /** Parses a game mode name ("insta team", "ctf", "efficiency", ...) or number. */
    static int parseMode(String s) {
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) { }
        String q = s.trim().toLowerCase().replace('_', ' ');
        for (Game.GameMode m : Game.GAMEMODES) if (m.name().equalsIgnoreCase(q)) return m.id();
        for (Game.GameMode m : Game.GAMEMODES) if (m.name().replace(" ", "").equalsIgnoreCase(q.replace(" ", ""))) return m.id();
        return Integer.MIN_VALUE;
    }

    /** @return error message or null */
    static String runSauer(GameBridge b, String[] a) {
        SauerClient s = b.sauer();
        String cmd = a[0].toLowerCase();
        try {
            switch (cmd) {
                case "map" -> {
                    if (a.length < 2) return "usage: /sauer map <map> [mode]";
                    int mode = a.length > 2 ? parseMode(String.join(" ", java.util.Arrays.copyOfRange(a, 2, a.length))) : b.mode();
                    if (!Game.modeValid(mode) || !Game.mMp(mode)) return "unknown mode";
                    s.mapVote(a[1], mode);
                }
                case "mode" -> {
                    if (a.length < 2) return "usage: /sauer mode <mode>";
                    int mode = parseMode(String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length)));
                    if (!Game.modeValid(mode) || !Game.mMp(mode)) return "unknown mode";
                    s.mapVote(s.mapName(), mode);
                }
                case "mastermode", "mm" -> s.masterMode(Integer.parseInt(a[1]));
                case "setmaster" -> s.setMaster(b.selfCn(), a.length > 1 ? Integer.parseInt(a[1]) : 1, "");
                case "kick" -> s.kick(Integer.parseInt(a[1]), a.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(a, 2, a.length)) : "");
                case "spectator", "spec" -> s.spectator(Integer.parseInt(a[1]), a.length < 3 || !a[2].equals("0"));
                case "setteam" -> s.setTeam(Integer.parseInt(a[1]), a[2]);
                case "pause" -> s.pauseGame(a.length < 2 || !a[1].equals("0"));
                case "gamespeed" -> s.gameSpeed(Integer.parseInt(a[1]));
                case "addbot" -> s.addBot(a.length > 1 ? Integer.parseInt(a[1]) : -1);
                case "delbot" -> s.delBot();
                case "clearbans" -> s.clearBans();
                case "intermission" -> s.forceIntermission();
                case "servcmd" -> s.servCmd(String.join(" ", java.util.Arrays.copyOfRange(a, 1, a.length)));
                case "players" -> {
                    StringBuilder sb = new StringBuilder("you: cn " + b.selfCn() + " (" + s.name() + ", " + s.team() + ")");
                    for (SauerClient.RemoteClient c : s.clients())
                        sb.append("\n").append(c.clientNum()).append(": ").append(c.name()).append(" [").append(c.team()).append("]")
                                .append(c.isBot() ? " bot" : "").append(" ping ").append(c.ping());
                    b.player().sendMessage(Component.text(sb.toString(), NamedTextColor.GRAY));
                }
                default -> { return SAUER_HELP; }
            }
        } catch (ArrayIndexOutOfBoundsException | NumberFormatException e) {
            return SAUER_HELP;
        }
        return null;
    }
}
