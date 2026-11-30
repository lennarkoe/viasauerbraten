package dev.viasauerbraten.bridge.game;

import dev.viasauerbraten.sauer.Game;
import dev.viasauerbraten.sauer.Hit;
import dev.viasauerbraten.sauer.PacketLog;
import dev.viasauerbraten.sauer.SauerClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Friendly-fire guard. The server operator auto-bans the IP of team killers and every proxied player shares the
 * proxy's IP, so no proxied player may ever report a hit on a teammate (server.cpp dodamage() applies team damage
 * for every hit we report; {@code isteam(a,b) = m_teammode && strcmp(a,b)==0}).
 *
 * <p>Rules (fail safe: whenever anything is unknown the player counts as a teammate and is not hit):
 * <ul>
 *   <li>mode unknown / not a multiplayer mode / map change in progress (bridge and protocol mode disagree) → nobody is an enemy</li>
 *   <li>unknown client, or a client whose N_INITCLIENT / N_INITAI has not arrived yet (no name) → not an enemy</li>
 *   <li>non-team mode → every other known client is an enemy</li>
 *   <li>team mode → enemy only if our own team is known from the server (N_SETTEAM for our cn: welcome,
 *       /team, master setteam, autoteam on map change), the other team is known and non-empty, and they differ</li>
 *   <li>projectiles: a victim must be an enemy both when the projectile was fired and when it explodes</li>
 *   <li>self hits are only allowed in N_EXPLODE (rocket / grenade jumps); never in N_SHOOT</li>
 * </ul>
 *
 * <p>Tripwire: if the server ever reports that we damaged or killed a teammate (N_DAMAGE / N_DIED with actor == us),
 * all hits on other players are suppressed for {@link #COOLDOWN_MS} and the event is logged loudly.
 *
 * <p>Threading: {@link #isEnemy} / guards are called on the Minestom tick, the tripwire on the ENet thread; all
 * state read here is volatile.
 */
final class TeamGuard {
    private static final Logger LOG = LoggerFactory.getLogger(TeamGuard.class);
    static final long COOLDOWN_MS = 30_000;

    /** The authoritative game state the guard decides on. */
    interface View {
        int selfCn();

        /** Current game mode, or {@link Integer#MIN_VALUE} when unknown / inconsistent (map change in progress). */
        int mode();

        /** Latest mode announced by the server (for judging server reports, which may race the bridge's map change). */
        default int serverMode() { return mode(); }

        /** Own team as last set by the server (N_SETTEAM for our cn), null when not received yet. */
        String ownTeam();

        /** Team of another client, null when the client or its team info is unknown. */
        String teamOf(int cn);

        /** Display name for logs. */
        default String nameOf(int cn) { return "cn" + cn; }

        /** Session tag for logs / packet log. */
        default String who() { return "?"; }
    }

    /**
     * View backed by the protocol layer.
     *
     * @param bridgeMode mode the game bridge has processed (a mismatch with the protocol mode = map change in
     *                   progress → unknown)
     * @param authTeam   own team from the last N_SETTEAM for our cn (null = not received on this connection);
     *                   must also agree with {@link SauerClient#team()}
     */
    static View sauerView(SauerClient sauer, IntSupplier bridgeMode, Supplier<String> authTeam) {
        return new View() {
            @Override public int selfCn() { return sauer.clientNum(); }

            @Override public int mode() {
                int m = sauer.gameMode();
                return m == bridgeMode.getAsInt() ? m : Integer.MIN_VALUE;
            }

            @Override public int serverMode() { return sauer.gameMode(); }

            @Override public String ownTeam() {
                String t = authTeam.get();
                return t != null && t.equals(sauer.team()) ? t : null;
            }

            @Override public String teamOf(int cn) {
                SauerClient.RemoteClient c = sauer.client(cn);
                if (c == null || c.name().isEmpty()) return null; // N_INITCLIENT / N_INITAI not received yet
                return c.team();
            }

            @Override public String nameOf(int cn) {
                if (cn == sauer.clientNum()) return sauer.name();
                SauerClient.RemoteClient c = sauer.client(cn);
                return c == null ? "cn" + cn : c.name() + (c.isBot() ? " [bot]" : "");
            }

            @Override public String who() { return sauer.name(); }
        };
    }

    private final View view;
    private final LongSupplier clock;
    private final Consumer<String> warn;
    private volatile long blockedUntil = Long.MIN_VALUE;
    private volatile int trips;

    /**
     * @param clock wall clock millis
     * @param warn  called (on the thread that detected it) with a sauer-coded chat warning for the player
     */
    TeamGuard(View view, LongSupplier clock, Consumer<String> warn) {
        this.view = view;
        this.clock = clock;
        this.warn = warn;
    }

    // ------------------------------------------------------------------ classification

    /** True only if {@code cn} is certainly an enemy we may damage right now. */
    boolean isEnemy(int cn) {
        int self = view.selfCn();
        if (self < 0 || cn < 0 || cn == self) return false;
        int mode = view.mode();
        if (!Game.mMp(mode) || Game.mDemo(mode)) return false;
        String theirs = view.teamOf(cn);
        if (theirs == null) return false; // unknown client: fail safe
        if (!Game.mTeamMode(mode)) return true;
        String ours = view.ownTeam();
        if (ours == null || ours.isEmpty() || theirs.isEmpty()) return false;
        return !theirs.equals(ours);
    }

    /** Enemies among {@code cns} right now (snapshot stored with a projectile at fire time). */
    Set<Integer> enemies(Collection<Integer> cns) {
        Set<Integer> out = new HashSet<>();
        for (int cn : cns) if (isEnemy(cn)) out.add(cn);
        return Set.copyOf(out);
    }

    /** Tripwire active: no hits on other players. */
    boolean blocked() { return clock.getAsLong() < blockedUntil; }

    int trips() { return trips; }

    // ------------------------------------------------------------------ hard guards (right before N_SHOOT / N_EXPLODE)

    /** Final filter for an N_SHOOT hit list: only certain enemies, never ourselves, nothing while blocked. */
    List<Hit> guardShoot(int gun, List<Hit> hits) {
        if (hits == null || hits.isEmpty()) return List.of();
        boolean blocked = blocked();
        List<Hit> out = new ArrayList<>(hits.size());
        for (Hit h : hits) {
            if (!blocked && isEnemy(h.target())) out.add(h);
            else dropped("N_SHOOT gun " + gun, h, blocked);
        }
        return List.copyOf(out);
    }

    /**
     * Final filter for an N_EXPLODE hit list: ourselves (rocket jump) or players that are enemies now and were
     * enemies when the projectile was fired ({@code enemiesAtFire}, null = unknown → nobody but ourselves).
     */
    List<Hit> guardExplode(int gun, int id, List<Hit> hits, Set<Integer> enemiesAtFire) {
        if (hits == null || hits.isEmpty()) return List.of();
        boolean blocked = blocked();
        int self = view.selfCn();
        List<Hit> out = new ArrayList<>(hits.size());
        for (Hit h : hits) {
            boolean ok = self >= 0 && h.target() == self
                    || !blocked && enemiesAtFire != null && enemiesAtFire.contains(h.target()) && isEnemy(h.target());
            if (ok) out.add(h);
            else dropped("N_EXPLODE gun " + gun + " id " + id, h, blocked);
        }
        return List.copyOf(out);
    }

    private void dropped(String where, Hit h, boolean blocked) {
        if (blocked) {
            LOG.info("[{}] team guard cool-down: dropped {} hit on {} ({})", view.who(), where, h.target(), view.nameOf(h.target()));
            return;
        }
        // the target lists already exclude non-enemies from hits; reaching this means a team change raced the shot
        String msg = String.format("team guard dropped %s hit on cn %d (%s) team=%s ours=%s mode=%d",
                where, h.target(), view.nameOf(h.target()), view.teamOf(h.target()), view.ownTeam(), view.mode());
        LOG.warn("[{}] {}", view.who(), msg);
        PacketLog.note(view.who(), msg);
    }

    // ------------------------------------------------------------------ tripwire (server reports)

    /** N_DAMAGE from the server. Returns true if this tripped the guard. */
    boolean onDamage(int target, int actor, int damage, int health) {
        return check("N_DAMAGE", target, actor, "damage=" + damage + " health=" + health);
    }

    /** N_DIED from the server. Returns true if this tripped the guard. */
    boolean onDied(int victim, int actor) {
        return check("N_DIED", victim, actor, "kill");
    }

    private boolean check(String what, int victim, int actor, String detail) {
        int self = view.selfCn();
        if (self < 0 || actor != self || victim == self) return false;
        int mode = view.serverMode();
        if (!Game.mTeamMode(mode)) return false; // ffa (or unknown mode: cannot judge) – everyone is an enemy
        String ours = view.ownTeam(), theirs = view.teamOf(victim);
        boolean teammate = ours != null && ours.equals(theirs);
        if (!teammate) {
            if (ours == null || theirs == null || ours.isEmpty() || theirs.isEmpty()) {
                // we should never have hit somebody with unknown team; be safe and treat it as a team hit
                trip(what, victim, actor, detail + " (team unknown: ours=" + ours + " theirs=" + theirs + ")");
                return true;
            }
            return false;
        }
        trip(what, victim, actor, detail);
        return true;
    }

    /** Suppress all hits on other players for {@link #COOLDOWN_MS}. */
    void trip(String what, int victim, int actor, String detail) {
        boolean already = blocked(); // e.g. N_DAMAGE immediately followed by N_DIED: warn the player once
        blockedUntil = clock.getAsLong() + COOLDOWN_MS;
        trips++;
        String msg = String.format("TEAM DAMAGE REPORTED BY SERVER: %s victim cn %d (%s, team %s) actor cn %d (%s, team %s) mode %d (%s) %s"
                        + " - all hits suppressed for %d s (trip #%d)",
                what, victim, view.nameOf(victim), view.teamOf(victim), actor, view.nameOf(actor), view.ownTeam(),
                view.serverMode(), Game.modeName(view.serverMode()), detail, COOLDOWN_MS / 1000, trips);
        LOG.error("[{}] {}", view.who(), msg);
        PacketLog.note(view.who(), msg);
        if (already) return;
        try {
            warn.accept("\f3WARNING: the server reports that you " + ("N_DIED".equals(what) ? "killed" : "damaged")
                    + " a teammate (" + view.nameOf(victim) + "). Team kills get the whole proxy banned!"
                    + " Your shots deal no damage for " + COOLDOWN_MS / 1000 + " seconds.");
        } catch (RuntimeException e) {
            LOG.debug("warn", e);
        }
    }
}
