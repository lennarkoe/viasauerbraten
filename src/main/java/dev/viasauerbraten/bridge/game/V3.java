package dev.viasauerbraten.bridge.game;

/** Small immutable 3D vector in Sauerbraten world units (x, y horizontal, z up). */
public record V3(double x, double y, double z) {
    public static final V3 ZERO = new V3(0, 0, 0);

    public static V3 of(double[] a) { return new V3(a[0], a[1], a[2]); }

    public V3 add(V3 o) { return new V3(x + o.x, y + o.y, z + o.z); }
    public V3 sub(V3 o) { return new V3(x - o.x, y - o.y, z - o.z); }
    public V3 mul(double k) { return new V3(x * k, y * k, z * k); }
    public double dot(V3 o) { return x * o.x + y * o.y + z * o.z; }
    public double squaredLen() { return x * x + y * y + z * z; }
    public double len() { return Math.sqrt(squaredLen()); }
    public double dist(V3 o) { return sub(o).len(); }
    public boolean isZero() { return x == 0 && y == 0 && z == 0; }

    /** vec::safenormalize: zero stays zero. */
    public V3 safeNormalize() {
        double m = len();
        return m > 0 ? mul(1 / m) : ZERO;
    }

    /** vec::reject(o, r): differs by more than r in x or y. */
    public boolean reject(V3 o, double r) {
        return x > o.x + r || x < o.x - r || y > o.y + r || y < o.y - r;
    }

    public V3 withZ(double nz) { return new V3(x, y, nz); }

    /** vecfromyawpitch(yaw, pitch, 1, 0): sauer yaw 0 = +y, counter-clockwise; pitch up positive. */
    public static V3 fromYawPitch(double yawDeg, double pitchDeg) {
        double yaw = Math.toRadians(yawDeg), pitch = Math.toRadians(pitchDeg);
        return new V3(-Math.sin(yaw) * Math.cos(pitch), Math.cos(yaw) * Math.cos(pitch), Math.sin(pitch));
    }
}
