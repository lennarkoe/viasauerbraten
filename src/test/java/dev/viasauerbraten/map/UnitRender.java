package dev.viasauerbraten.map;

import net.minestom.server.instance.block.Block;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

/**
 * Test helper: renders the map at 1 sauer unit resolution, either from the exact octree occupancy
 * (ground truth) or from the Minecraft {@link BlockGrid} (each block's outline shape sampled per unit),
 * as orthographic elevations or a small perspective ray caster. All coordinates are sauer units.
 */
final class UnitRender {
    /** A unit volume in sauer orientation. */
    interface Source {
        /** RGB of the solid at that unit, or -1 when empty. */
        int color(int ux, int uy, int uz);

        boolean water(int ux, int uy, int uz);
    }

    static final int WATER_RGB = 0x2a5fc4, SKY_RGB = 0xb8d4f0;

    // ------------------------------------------------------------------ sources

    /** Ground truth: exact occupancy, coloured with the texture -> block colour of the cell. */
    static Source truth(LoadedMap map, Occupancy occ, java.util.function.ToIntFunction<Block> colorOf) {
        VoxelGrid g = map.voxels();
        Map<Integer, Integer> perSlot = new HashMap<>();
        int ws = occ.worldSize;
        return new Source() {
            public int color(int ux, int uy, int uz) {
                if (ux < 0 || uy < 0 || uz < 0 || ux >= ws || uy >= ws || uz >= ws) return -1;
                int idx = occ.idx(ux >> 3, uy >> 3, uz >> 3);
                if (!Occupancy.get(occ.solid[idx], ux & 7, uy & 7, uz & 7)) return -1;
                int vs = g.vslot[idx];
                if (vs < 0) {
                    // hidden cell: look at the cell above/below for a texture
                    for (int d = 1; d < 4 && vs < 0; d++) {
                        int cz = (uz >> 3) + d;
                        if (cz < occ.n) vs = g.vslot[occ.idx(ux >> 3, uy >> 3, cz)];
                    }
                }
                if (vs < 0) return 0x9e9e9e;
                return perSlot.computeIfAbsent(vs, v -> colorOf.applyAsInt(map.blockMapper().blockFor(map.textureSlots().textureOf(v))));
            }

            public boolean water(int ux, int uy, int uz) {
                if (ux < 0 || uy < 0 || uz < 0 || ux >= ws || uy >= ws || uz >= ws) return false;
                int idx = occ.idx(ux >> 3, uy >> 3, uz >> 3);
                return Occupancy.get(occ.water[idx], ux & 7, uy & 7, uz & 7);
            }
        };
    }

    private static final Map<Block, boolean[]> MASKS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Unit mask of a block's outline shape (sauer orientation, index (z*8+y)*8+x). */
    static boolean[] mask(Block b) {
        return MASKS.computeIfAbsent(b, bb -> {
            double[] cov = ShapeTemplates.sample(bb);
            boolean[] m = new boolean[512];
            for (int i = 0; i < 512; i++) m[i] = cov[i] >= 0.5;
            return m;
        });
    }

    /** Minecraft blocks (barrier / light are invisible). */
    static Source mc(BlockGrid g, java.util.function.ToIntFunction<Block> colorOf) {
        return new Source() {
            public int color(int ux, int uy, int uz) {
                Block b = g.get(ux >> 3, uz >> 3, uy >> 3);
                if (b.air() || b.compare(Block.WATER) || b.compare(Block.LAVA) || b.compare(Block.BARRIER) || b.compare(Block.LIGHT))
                    return b.compare(Block.LAVA) ? 0xff6a00 : -1;
                if (!mask(b)[((uz & 7) * 8 + (uy & 7)) * 8 + (ux & 7)]) return -1;
                String n = b.key().value();
                // see-through blocks: draw bars / pane frames only
                if (n.equals("iron_bars") && ((ux + uy) & 1) != 0 && (uz & 7) != 7 && (uz & 7) != 0) return -1;
                if (n.endsWith("glass_pane") && (uz & 7) != 7 && (uz & 7) != 0 && (ux & 7) % 7 != 0 && (uy & 7) % 7 != 0) return -1;
                return colorOf.applyAsInt(b);
            }

            public boolean water(int ux, int uy, int uz) {
                Block b = g.get(ux >> 3, uz >> 3, uy >> 3);
                if (b.compare(Block.WATER)) return true;
                if (!"true".equals(b.getProperty("waterlogged"))) return false;
                return !mask(b)[((uz & 7) * 8 + (uy & 7)) * 8 + (ux & 7)];
            }
        };
    }

    // ------------------------------------------------------------------ orthographic elevation

    /**
     * Elevation looking along {@code axis} (0 = +x, 1 = +y; negative directions with {@code reverse})
     * over u in [u0, u1), z in [z0, z1), depth in [d0, d1): first solid unit, shaded by depth; water
     * tints what is behind it.
     */
    static BufferedImage elevation(Source s, int axis, boolean reverse, int u0, int u1, int z0, int z1, int d0, int d1, int scale) {
        int w = u1 - u0, h = z1 - z0;
        BufferedImage img = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_RGB);
        for (int z = z0; z < z1; z++)
            for (int u = u0; u < u1; u++) {
                int c = SKY_RGB;
                boolean wet = false;
                int dn = d1 - d0;
                for (int k = 0; k < dn; k++) {
                    int d = reverse ? d1 - 1 - k : d0 + k;
                    int ux = axis == 0 ? d : u, uy = axis == 0 ? u : d;
                    if (!wet && s.water(ux, uy, z)) wet = true;
                    int col = s.color(ux, uy, z);
                    if (col >= 0) {
                        double f = 1.0 - 0.55 * k / Math.max(1, dn);
                        // darken unit edges of the depth layer for readability
                        c = shade(col, f);
                        break;
                    }
                }
                if (wet) c = mix(c, WATER_RGB, 0.55);
                int px = axis == 1 ? (reverse ? u1 - 1 - u : u - u0) : (reverse ? u - u0 : u1 - 1 - u);
                int py = z1 - 1 - z;
                for (int a = 0; a < scale; a++)
                    for (int b = 0; b < scale; b++) {
                        boolean line = (a == 0 && (u & 7) == (axis == 1 && !reverse || axis == 0 && reverse ? 0 : 7))
                                || (b == scale - 1 && (z & 7) == 0);
                        img.setRGB(px * scale + a, py * scale + b, line ? mix(c, 0, 0.3) : c);
                    }
            }
        return img;
    }

    // ------------------------------------------------------------------ perspective ray caster

    /** Perspective view from eye towards target (sauer units), horizontal fov in degrees. */
    static BufferedImage perspective(Source s, double[] eye, double[] target, double fovDeg, int w, int h, int[] boxMin, int[] boxMax) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        double[] f = norm(sub(target, eye));
        double[] r = norm(cross(f, new double[]{0, 0, 1}));
        double[] up = cross(r, f);
        double t = Math.tan(Math.toRadians(fovDeg) / 2);
        double[] light = norm(new double[]{0.4, -0.3, 0.85});
        for (int py = 0; py < h; py++)
            for (int px = 0; px < w; px++) {
                double sx = (2.0 * (px + 0.5) / w - 1) * t, sy = (1 - 2.0 * (py + 0.5) / h) * t * h / w;
                double[] d = norm(new double[]{f[0] + r[0] * sx + up[0] * sy, f[1] + r[1] * sx + up[1] * sy, f[2] + r[2] * sx + up[2] * sy});
                img.setRGB(px, py, trace(s, eye, d, light, boxMin, boxMax));
            }
        return img;
    }

    /** Unit hit by the ray through pixel (px, py) of a perspective view, or null. */
    static int[] probe(Source s, double[] eye, double[] target, double fovDeg, int w, int h, int px, int py) {
        double[] f = norm(sub(target, eye));
        double[] r = norm(cross(f, new double[]{0, 0, 1}));
        double[] up = cross(r, f);
        double t = Math.tan(Math.toRadians(fovDeg) / 2);
        double sx = (2.0 * (px + 0.5) / w - 1) * t, sy = (1 - 2.0 * (py + 0.5) / h) * t * h / w;
        double[] d = norm(new double[]{f[0] + r[0] * sx + up[0] * sy, f[1] + r[1] * sx + up[1] * sy, f[2] + r[2] * sx + up[2] * sy});
        for (double tt = 0; tt < 2000; tt += 0.05) {
            int x = (int) Math.floor(eye[0] + d[0] * tt), y = (int) Math.floor(eye[1] + d[1] * tt), z = (int) Math.floor(eye[2] + d[2] * tt);
            if (s.color(x, y, z) >= 0) return new int[]{x, y, z};
        }
        return null;
    }

    private static int trace(Source s, double[] o, double[] d, double[] light, int[] bmin, int[] bmax) {
        // clip to box
        double tmin = 0, tmax = 1e9;
        for (int a = 0; a < 3; a++) {
            if (Math.abs(d[a]) < 1e-12) {
                if (o[a] < bmin[a] || o[a] > bmax[a]) return SKY_RGB;
                continue;
            }
            double t1 = (bmin[a] - o[a]) / d[a], t2 = (bmax[a] - o[a]) / d[a];
            tmin = Math.max(tmin, Math.min(t1, t2));
            tmax = Math.min(tmax, Math.max(t1, t2));
        }
        if (tmax < tmin) return SKY_RGB;
        double t = tmin + 1e-6;
        int[] p = new int[3];
        int[] step = new int[3];
        double[] tNext = new double[3], tDelta = new double[3];
        for (int a = 0; a < 3; a++) {
            double x = o[a] + d[a] * t;
            p[a] = (int) Math.floor(x);
            step[a] = d[a] > 0 ? 1 : -1;
            tDelta[a] = Math.abs(d[a]) < 1e-12 ? 1e30 : Math.abs(1 / d[a]);
            double nb = d[a] > 0 ? p[a] + 1 : p[a];
            tNext[a] = Math.abs(d[a]) < 1e-12 ? 1e30 : t + (nb - x) / d[a];
        }
        int axis = -1;
        boolean wet = false;
        double wetT = 0;
        for (int i = 0; i < 4000 && t <= tmax; i++) {
            if (!wet && s.water(p[0], p[1], p[2])) { wet = true; wetT = t; }
            int c = s.color(p[0], p[1], p[2]);
            if (c >= 0) {
                double lam = 0.55;
                if (axis >= 0) lam = 0.45 + 0.55 * Math.max(0, -step[axis] * light[axis]) + (axis == 2 ? 0.1 : 0);
                // edge lines on block borders
                double[] hit = {o[0] + d[0] * t, o[1] + d[1] * t, o[2] + d[2] * t};
                int rgb = shade(c, Math.min(1.25, lam));
                int edges = 0;
                for (int a = 0; a < 3; a++) {
                    if (a == axis) continue;
                    double fr = hit[a] - Math.floor(hit[a] / 8) * 8;
                    if (fr < 0.25 || fr > 7.75) edges++;
                }
                if (edges > 0) rgb = shade(rgb, 0.75);
                if (wet) rgb = mix(rgb, WATER_RGB, Math.min(0.85, 0.45 + (t - wetT) / 60));
                return rgb;
            }
            int a = tNext[0] < tNext[1] ? (tNext[0] < tNext[2] ? 0 : 2) : (tNext[1] < tNext[2] ? 1 : 2);
            t = tNext[a];
            tNext[a] += tDelta[a];
            p[a] += step[a];
            axis = a;
        }
        return wet ? WATER_RGB : SKY_RGB;
    }

    // ------------------------------------------------------------------ utils

    static BufferedImage sideBySide(String title, String la, BufferedImage a, String lb, BufferedImage b) {
        int gap = 8, top = 18;
        BufferedImage img = new BufferedImage(a.getWidth() + b.getWidth() + gap, Math.max(a.getHeight(), b.getHeight()) + top, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.DARK_GRAY);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.drawImage(a, 0, top, null);
        g.drawImage(b, a.getWidth() + gap, top, null);
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        g.drawString(title + " | " + la, 4, 13);
        g.drawString(lb, a.getWidth() + gap + 4, 13);
        g.dispose();
        return img;
    }

    static int shade(int c, double f) {
        int r = (int) Math.min(255, ((c >> 16) & 0xFF) * f), g = (int) Math.min(255, ((c >> 8) & 0xFF) * f),
                b = (int) Math.min(255, (c & 0xFF) * f);
        return r << 16 | g << 8 | b;
    }

    static int mix(int a, int b, double t) {
        int r = (int) (((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = (int) (((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = (int) ((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return r << 16 | g << 8 | bl;
    }

    private static double[] sub(double[] a, double[] b) { return new double[]{a[0] - b[0], a[1] - b[1], a[2] - b[2]}; }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double[] norm(double[] a) {
        double l = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
        return new double[]{a[0] / l, a[1] / l, a[2] / l};
    }
}
