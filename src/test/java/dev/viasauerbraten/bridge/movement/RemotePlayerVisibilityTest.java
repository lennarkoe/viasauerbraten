package dev.viasauerbraten.bridge.movement;

import dev.viasauerbraten.bridge.game.SauerRay;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Nametag occlusion: only the ray between the two eyes decides (see RemotePlayerTracker#eyeVisible). */
class RemotePlayerVisibilityTest {
    private static final double[] FROM = {0, 0, 0};
    private static final double[] TO = {100, 0, 0};

    @Test
    void clearLineShowsName() {
        assertTrue(RemotePlayerTracker.eyeVisible((o, d, max) -> max, FROM, TO));
    }

    @Test
    void wallBeforeTargetHidesName() {
        assertFalse(RemotePlayerTracker.eyeVisible((o, d, max) -> max / 2, FROM, TO));
    }

    @Test
    void wallRightAtTheTargetCountsAsBlocked() {
        assertFalse(RemotePlayerTracker.eyeVisible((o, d, max) -> max - 1, FROM, TO));
    }

    @Test
    void wallBehindTheTargetStillShowsName() {
        assertTrue(RemotePlayerTracker.eyeVisible((o, d, max) -> max + 10, FROM, TO));
    }

    @Test
    void noMapOrPositionShowsName() {
        assertTrue(RemotePlayerTracker.eyeVisible(null, FROM, TO));
        assertTrue(RemotePlayerTracker.eyeVisible((o, d, max) -> 1, null, TO));
        assertTrue(RemotePlayerTracker.eyeVisible((o, d, max) -> 1, FROM, null));
    }

    @Test
    void touchingPlayersNeedNoRay() {
        assertTrue(RemotePlayerTracker.eyeVisible(SauerRay.World.EMPTY, new double[]{0, 0, 0}, new double[]{0.5, 0, 0}));
    }
}
