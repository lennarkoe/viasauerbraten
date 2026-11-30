package dev.viasauerbraten.map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;

/**
 * Parser for Sauerbraten OGZ maps, a byte-exact port of {@code load_world()} / {@code loadc()} /
 * {@code loadchildren()} / {@code loadvslots()} of engine/worldio.cpp. Supports map versions 9..33
 * (versions <= 8 used "edge span" cubes which are not converted). Data that only matters for
 * rendering (surfaces, normals, merges, lightmaps, PVS, blendmap) is consumed exactly and dropped.
 */
public final class OgzLoader {
    private static final Logger LOG = LoggerFactory.getLogger(OgzLoader.class);

    public static final int MAPVERSION = 33;
    public static final int MAXENTS = 10000;
    static final int ID_VAR = 0, ID_FVAR = 1, ID_SVAR = 2;
    static final int OCTSAV_CHILDREN = 0, OCTSAV_EMPTY = 1, OCTSAV_SOLID = 2, OCTSAV_NORMAL = 3, OCTSAV_LODCUBE = 4;
    static final int LAYER_DUP = 1 << 7, MAXFACEVERTS = 15;
    static final int LM_PACKW = 512, LM_PACKH = 512, LM_ALPHA = 1 << 4, LM_TYPE = 0x0F, LM_BUMPMAP1 = 2;
    static final int ET_MAPMODEL = 2, ET_PLAYERSTART = 3, ET_ENVMAP = 4, ET_PARTICLES = 5, ET_SOUND = 6,
            ET_SPOTLIGHT = 7, ET_GAMESPECIFIC = 8;

    private OgzLoader() {}

    public static SauerMap load(Path ogz) throws IOException {
        try (InputStream in = Files.newInputStream(ogz)) {
            return load(in);
        }
    }

    /** Loads from a gzip-compressed OGZ stream. */
    public static SauerMap load(InputStream gz) throws IOException {
        return parse(gunzip(gz));
    }

    public static byte[] gunzip(InputStream gz) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(gz, 1 << 16)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
            in.transferTo(out);
            return out.toByteArray();
        }
    }

    /** Parses an already decompressed OGZ payload. */
    public static SauerMap parse(byte[] data) throws IOException {
        Reader f = new Reader(data);
        SauerMap m = new SauerMap();
        m.totalBytes = data.length;

        // ---------------------------------------------------------------- header
        if (data.length < 28) throw new IOException("malformatted header");
        String magic = new String(data, 0, 4, StandardCharsets.ISO_8859_1);
        f.pos = 4;
        m.version = f.i32();
        m.headerSize = f.i32();
        m.worldSize = f.i32();
        m.numEnts = f.i32();
        m.numPvs = f.i32();
        m.lightmaps = f.i32();
        if (!magic.equals("OCTA") || m.worldSize <= 0 || m.numEnts < 0) throw new IOException("malformatted header");
        if (m.version > MAPVERSION) throw new IOException("map requires a newer version (" + m.version + ")");
        if (m.version <= 8) LOG.warn("map version {} uses edge-span cubes; geometry is not converted", m.version);
        Map<String, Object> vars = new LinkedHashMap<>();
        if (m.version <= 28) {
            int lightprecision = f.i32(), lighterror = f.i32(), lightlod = f.i32();
            int ambient = f.u8();
            int[] watercolour = {f.u8(), f.u8(), f.u8()};
            m.blendmap = f.u8();
            int lerpangle = f.u8(), lerpsubdiv = f.u8(), lerpsubdivsize = f.u8();
            int bumperror = f.u8();
            int[] skylight = {f.u8(), f.u8(), f.u8()};
            int[] lavacolour = {f.u8(), f.u8(), f.u8()};
            int[] waterfallcolour = {f.u8(), f.u8(), f.u8()};
            f.skip(10);
            byte[] title = f.bytes(128);
            int tl = 0;
            while (tl < title.length && title[tl] != 0) tl++;
            m.compatTitle = new String(title, 0, tl, StandardCharsets.ISO_8859_1);
            vars.put("lightprecision", lightprecision);
            vars.put("lighterror", lighterror);
            vars.put("lightlod", lightlod);
            vars.put("ambient", ambient);
            vars.put("bumperror", bumperror);
            vars.put("lerpangle", lerpangle);
            vars.put("lerpsubdiv", lerpsubdiv);
            vars.put("lerpsubdivsize", lerpsubdivsize);
            vars.put("skylight", rgb(skylight));
            vars.put("watercolour", rgb(watercolour));
            vars.put("waterfallcolour", rgb(waterfallcolour));
            vars.put("lavacolour", rgb(lavacolour));
            vars.put("maptitle", m.compatTitle);
            m.numVars = 0;
            m.numVslots = 0;
        } else {
            m.blendmap = f.i32();
            m.numVars = f.i32();
            m.numVslots = m.version <= 29 ? 0 : f.i32();
        }

        // ---------------------------------------------------------------- vars
        for (int i = 0; i < m.numVars; i++) {
            int type = f.u8();
            int ilen = f.u16();
            String name = f.str(ilen);
            switch (type) {
                case ID_VAR -> vars.put(name, f.i32());
                case ID_FVAR -> vars.put(name, f.f32());
                case ID_SVAR -> vars.put(name, f.str(f.u16()));
                default -> {}
            }
        }
        m.vars = vars;

        // ---------------------------------------------------------------- game ident + extras
        String gametype = "fps";
        int eif = 0;
        if (m.version >= 16) {
            int len = f.u8();
            byte[] gt = f.bytes(len + 1); // includes the terminating NUL
            int l = 0;
            while (l < gt.length && gt[l] != 0) l++;
            gametype = new String(gt, 0, l, StandardCharsets.ISO_8859_1);
        }
        boolean samegame = gametype.equals("fps");
        if (!samegame) LOG.warn("map from game '{}', ignoring game entities", gametype);
        m.gameIdent = gametype;
        if (m.version >= 16) {
            eif = f.u16();
            int extrasize = f.u16();
            m.gameExtras = f.bytes(extrasize);
        }
        m.entityExtraSize = eif;

        // ---------------------------------------------------------------- texture MRU
        if (m.version < 14) {
            int[] mru = new int[256];
            for (int i = 0; i < 256; i++) mru[i] = f.u8();
            m.texMru = mru;
        } else {
            int n = f.u16();
            int[] mru = new int[n];
            for (int i = 0; i < n; i++) mru[i] = f.u16();
            m.texMru = mru;
        }

        // ---------------------------------------------------------------- entities
        List<SauerEntity> ents = new ArrayList<>();
        int einfosize = 0; // fps: entities::extraentinfosize() == 0
        for (int i = 0; i < Math.min(m.numEnts, MAXENTS); i++) {
            float x = f.f32(), y = f.f32(), z = f.f32();
            int[] a = {f.i16(), f.i16(), f.i16(), f.i16(), f.i16()};
            int type = f.u8();
            int reserved = f.u8();
            type = fixent(type, a, m.version);
            if (samegame) {
                f.skip(einfosize);
                readent(type, a, m.version);
            } else {
                f.skip(eif);
                if (type >= ET_GAMESPECIFIC || m.version <= 14) continue;
            }
            if (m.version <= 14 && type == ET_MAPMODEL) {
                z += a[2];
                a[2] = a[3] = 0;
            }
            ents.add(new SauerEntity(ents.size(), type, x, y, z, a[0], a[1], a[2], a[3], a[4], reserved));
        }
        if (m.numEnts > MAXENTS) {
            LOG.warn("map has {} entities", m.numEnts);
            f.skip((long) (m.numEnts - MAXENTS) * (samegame ? 24 + einfosize : eif));
        }
        m.entities = List.copyOf(ents);

        // ---------------------------------------------------------------- vslots
        m.vslots = loadVslots(f, m.numVslots);

        // ---------------------------------------------------------------- octree
        OctreeReader or = new OctreeReader(f, m.version);
        m.root = or.loadChildren();
        m.octreeFailed = or.failed;
        if (or.failed) LOG.error("garbage in map (octree parse failed at byte {})", f.pos);
        m.leafCount = or.leaves;
        m.solidLeaves = or.solid;
        m.emptyLeaves = or.empty;
        m.deformedLeaves = or.normal;
        m.lodCubes = or.lod;
        m.innerNodes = or.inner;
        m.materialLeafCounts = or.materials;

        // ---------------------------------------------------------------- lightmaps / pvs / blendmap
        if (!or.failed) {
            List<Integer> lmTypes = new ArrayList<>();
            if (m.version >= 7) for (int i = 0; i < m.lightmaps; i++) {
                int lmtype = 0;
                if (m.version >= 17) {
                    int type = f.u8();
                    lmtype = type & 0x7F;
                    if (m.version >= 20 && (type & 0x80) != 0) { f.u16(); f.u16(); }
                }
                int bpp = 3;
                if ((lmtype & LM_ALPHA) != 0 && (lmtype & LM_TYPE) != LM_BUMPMAP1) bpp = 4;
                f.skip((long) bpp * LM_PACKW * LM_PACKH);
                lmTypes.add(lmtype);
            }
            m.lightmapTypes = lmTypes.stream().mapToInt(Integer::intValue).toArray();
            if (m.version >= 25 && m.numPvs > 0) {
                long start = f.pos;
                long totallen = f.u32();
                if ((totallen & 0x80000000L) != 0) {
                    totallen &= ~0x80000000L;
                    m.numWaterPlanes = (int) f.u32();
                    for (int i = 0; i < m.numWaterPlanes; i++) f.i32();
                }
                for (int i = 0; i < m.numPvs; i++) f.u16();
                f.skip(totallen);
                skipViewcells(f);
                m.pvsBytes = f.pos - start;
            }
            if (m.version >= 28 && m.blendmap != 0) m.blendmapOk = skipBlendmap(f);
        }

        m.consumedBytes = f.pos;
        CRC32 crc = new CRC32();
        crc.update(data, 0, (int) Math.min(f.pos, data.length));
        m.crc = (int) crc.getValue();
        CRC32 full = new CRC32();
        full.update(data);
        m.fullCrc = (int) full.getValue();
        if (f.pos != data.length)
            LOG.warn("map parse consumed {} of {} bytes", f.pos, data.length);
        return m;
    }

    private static int rgb(int[] c) { return (c[0] << 16) | (c[1] << 8) | c[2]; }

    static int fixent(int type, int[] a, int version) {
        if (version <= 10 && type >= 7) type++;
        if (version <= 12 && type >= 8) type++;
        if (version <= 14 && type >= ET_MAPMODEL && type <= 16) {
            if (type == 16) type = ET_MAPMODEL;
            else type++;
        }
        if (version <= 20 && type >= ET_ENVMAP) type++;
        if (version <= 21 && type >= ET_PARTICLES) type++;
        if (version <= 22 && type >= ET_SOUND) type++;
        if (version <= 23 && type >= ET_SPOTLIGHT) type++;
        if (version <= 30 && (type == ET_MAPMODEL || type == ET_PLAYERSTART)) a[0] = (short) ((a[0] + 180) % 360);
        if (version <= 31 && type == ET_MAPMODEL) {
            int yaw = (a[0] % 360 + 360) % 360 + 7;
            a[0] = (short) (yaw - yaw % 15);
        }
        return type & 0xFF;
    }

    /** fpsgame entities::readent */
    static void readent(int type, int[] a, int ver) {
        if (ver <= 30) switch (type) {
            case MapEntities.FLAG, MapEntities.MONSTER, MapEntities.TELEDEST, MapEntities.RESPAWNPOINT,
                 MapEntities.BOX, MapEntities.BARREL, MapEntities.PLATFORM, MapEntities.ELEVATOR ->
                    a[0] = (short) ((a[0] + 180) % 360);
            default -> {}
        }
        if (ver <= 31) switch (type) {
            case MapEntities.BOX, MapEntities.BARREL, MapEntities.PLATFORM, MapEntities.ELEVATOR -> {
                int yaw = (a[0] % 360 + 360) % 360 + 7;
                a[0] = (short) (yaw - yaw % 15);
            }
            default -> {}
        }
    }

    static List<VSlot> loadVslots(Reader f, int numvslots) throws IOException {
        List<VSlot> out = new ArrayList<>();
        while (numvslots > 0) {
            int changed = f.i32();
            if (changed < 0) {
                for (int i = 0; i < -changed; i++) out.add(VSlot.plain(out.size()));
                numvslots += changed;
            } else {
                int prev = f.i32();
                List<VSlot.ShaderParam> params = new ArrayList<>();
                float scale = 1, sx = 0, sy = 0, af = 0.5f, ab = 0;
                int rot = 0, ox = 0, oy = 0, layer = 0;
                float[] color = {1, 1, 1};
                if ((changed & (1 << VSlot.VSLOT_SHPARAM)) != 0) {
                    int n = f.u16();
                    for (int i = 0; i < n; i++) {
                        String name = f.str(f.u16());
                        params.add(new VSlot.ShaderParam(name, new float[]{f.f32(), f.f32(), f.f32(), f.f32()}));
                    }
                }
                if ((changed & (1 << VSlot.VSLOT_SCALE)) != 0) scale = f.f32();
                if ((changed & (1 << VSlot.VSLOT_ROTATION)) != 0) rot = Math.clamp(f.i32(), 0, 7);
                if ((changed & (1 << VSlot.VSLOT_OFFSET)) != 0) { ox = f.i32(); oy = f.i32(); }
                if ((changed & (1 << VSlot.VSLOT_SCROLL)) != 0) { sx = f.f32(); sy = f.f32(); }
                if ((changed & (1 << VSlot.VSLOT_LAYER)) != 0) layer = f.i32();
                if ((changed & (1 << VSlot.VSLOT_ALPHA)) != 0) { af = f.f32(); ab = f.f32(); }
                if ((changed & (1 << VSlot.VSLOT_COLOR)) != 0) color = new float[]{f.f32(), f.f32(), f.f32()};
                out.add(new VSlot(out.size(), changed, prev, List.copyOf(params), scale, rot, ox, oy, sx, sy, layer, af, ab, color));
                numvslots--;
            }
        }
        return List.copyOf(out);
    }

    private static void skipViewcells(Reader f) throws IOException {
        int leafmask = f.u8();
        for (int i = 0; i < 8; i++) {
            if ((leafmask & (1 << i)) != 0) f.i32();
            else skipViewcells(f);
        }
    }

    private static boolean skipBlendmap(Reader f) throws IOException {
        int type = f.u8();
        switch (type) {
            case 1 -> f.u8();            // BM_SOLID
            case 2 -> f.skip(64 * 64);   // BM_IMAGE
            case 0 -> {                  // BM_BRANCH
                for (int i = 0; i < 4; i++) if (!skipBlendmap(f)) return false;
            }
            default -> { return false; }
        }
        return true;
    }

    // ==================================================================== octree

    private static final class OctreeReader {
        final Reader f;
        final int mapversion;
        boolean failed;
        int leaves, solid, empty, normal, lod, inner;
        final Map<Integer, Integer> materials = new TreeMap<>();

        OctreeReader(Reader f, int mapversion) {
            this.f = f;
            this.mapversion = mapversion;
        }

        Cube[] loadChildren() throws IOException {
            Cube[] c = new Cube[8];
            for (int i = 0; i < 8; i++) {
                c[i] = loadc();
                if (failed) {
                    for (int j = i; j < 8; j++) if (c[j] == null) c[j] = new Cube(null, Cube.EDGES_EMPTY, new short[6], 0, 0);
                    break;
                }
            }
            return c;
        }

        Cube loadc() throws IOException {
            boolean haschildren = false;
            int octsav = f.u8();
            byte[] edges;
            switch (octsav & 0x7) {
                case OCTSAV_CHILDREN -> {
                    inner++;
                    return new Cube(loadChildren(), null, null, 0, 0);
                }
                case OCTSAV_LODCUBE -> { haschildren = true; edges = Cube.EDGES_SOLID; }
                case OCTSAV_EMPTY -> edges = Cube.EDGES_EMPTY;
                case OCTSAV_SOLID -> edges = Cube.EDGES_SOLID;
                case OCTSAV_NORMAL -> {
                    edges = f.bytes(12);
                    if (isAll(edges, (byte) 0x80)) edges = Cube.EDGES_SOLID;
                    else if (edges[0] == 0 && edges[1] == 0 && edges[2] == 0 && edges[3] == 0) edges = Cube.EDGES_EMPTY;
                }
                default -> { failed = true; return new Cube(null, Cube.EDGES_EMPTY, new short[6], 0, 0); }
            }
            short[] tex = new short[6];
            for (int i = 0; i < 6; i++) tex[i] = (short) (mapversion < 14 ? f.u8() : f.u16());
            int material = 0, merged = 0;
            if (mapversion < 7) f.skip(3);
            else if (mapversion <= 31) {
                int mask = f.u8();
                if ((mask & 0x80) != 0) {
                    int mat = f.u8();
                    material = mapversion < 27 ? Mat.convertAncient(mat) : Mat.convertOld(mat);
                }
                if ((mask & 0x3F) != 0) {
                    int numsurfs = 6;
                    for (int i = 0; i < numsurfs; i++) {
                        if (i >= 6 || (mask & (1 << i)) != 0) {
                            byte[] surf = f.bytes(16); // surfacecompat: texcoords[8], w, h, x, y, lmid, layer
                            int layer = surf[15] & 0xFF;
                            if (i < 6) {
                                if ((mask & 0x40) != 0) f.skip(12); // normalscompat
                                if ((layer & 2) != 0) numsurfs++;
                            }
                        }
                    }
                }
                if (mapversion <= 11) {
                    // swap(c.faces[0], c.faces[2]); swap(texture[0],[4]); swap(texture[1],[5])
                    if (edges != Cube.EDGES_SOLID && edges != Cube.EDGES_EMPTY) {
                        byte[] e = edges.clone();
                        System.arraycopy(edges, 8, e, 0, 4);
                        System.arraycopy(edges, 0, e, 8, 4);
                        edges = e;
                    }
                    short t = tex[0]; tex[0] = tex[4]; tex[4] = t;
                    t = tex[1]; tex[1] = tex[5]; tex[5] = t;
                }
                if (mapversion >= 20 && (octsav & 0x80) != 0) {
                    int mergedb = f.u8();
                    merged = mergedb & 0x3F;
                    if ((mergedb & 0x80) != 0) {
                        int mmask = f.u8();
                        for (int i = 0; i < 6; i++) if ((mmask & (1 << i)) != 0) f.skip(8); // mergecompat
                    }
                }
            } else {
                if ((octsav & 0x40) != 0) material = mapversion <= 32 ? Mat.convertOld(f.u8()) : f.u16();
                if ((octsav & 0x80) != 0) merged = f.u8();
                if ((octsav & 0x20) != 0) {
                    int surfmask = f.u8();
                    f.u8(); // totalverts
                    for (int i = 0; i < 6; i++) {
                        if ((surfmask & (1 << i)) == 0) continue;
                        f.u8(); f.u8(); // lmid[2]
                        int vertmask = f.u8();
                        int numverts = f.u8();
                        int total = (numverts & LAYER_DUP) != 0 ? (numverts & MAXFACEVERTS) * 2 : numverts & MAXFACEVERTS;
                        if (total == 0) continue;
                        int layerverts = numverts & MAXFACEVERTS;
                        boolean hasxyz = (vertmask & 0x04) != 0, hasuv = (vertmask & 0x40) != 0, hasnorm = (vertmask & 0x80) != 0;
                        if (layerverts == 4) {
                            if (hasxyz && (vertmask & 0x01) != 0) { f.skip(8); hasxyz = false; }
                            if (hasuv && (vertmask & 0x02) != 0) {
                                f.skip(8);
                                if ((numverts & LAYER_DUP) != 0) f.skip(8);
                                hasuv = false;
                            }
                        }
                        if (hasnorm && (vertmask & 0x08) != 0) { f.skip(2); hasnorm = false; }
                        if (hasxyz || hasuv || hasnorm) for (int k = 0; k < layerverts; k++) {
                            if (hasxyz) f.skip(4);
                            if (hasuv) f.skip(4);
                            if (hasnorm) f.skip(2);
                        }
                        if ((numverts & LAYER_DUP) != 0) for (int k = 0; k < layerverts; k++) {
                            if (hasuv) f.skip(4);
                        }
                    }
                }
            }
            if (haschildren) {
                lod++;
                inner++;
                return new Cube(loadChildren(), null, tex, material, merged);
            }
            leaves++;
            if (edges == Cube.EDGES_SOLID) solid++;
            else if (edges == Cube.EDGES_EMPTY) empty++;
            else normal++;
            if (material != 0) materials.merge(material, 1, Integer::sum);
            return new Cube(null, edges, tex, material, merged);
        }

        private static boolean isAll(byte[] b, byte v) {
            for (byte x : b) if (x != v) return false;
            return true;
        }
    }

    // ==================================================================== little-endian reader

    static final class Reader {
        final byte[] d;
        int pos;

        Reader(byte[] d) { this.d = d; }

        private void need(long n) throws IOException {
            if (pos + n > d.length) throw new IOException("unexpected end of map data at " + pos + " (+" + n + ")");
        }

        int u8() throws IOException { need(1); return d[pos++] & 0xFF; }

        int u16() throws IOException { need(2); int v = (d[pos] & 0xFF) | (d[pos + 1] & 0xFF) << 8; pos += 2; return v; }

        int i16() throws IOException { return (short) u16(); }

        int i32() throws IOException {
            need(4);
            int v = (d[pos] & 0xFF) | (d[pos + 1] & 0xFF) << 8 | (d[pos + 2] & 0xFF) << 16 | (d[pos + 3] & 0xFF) << 24;
            pos += 4;
            return v;
        }

        long u32() throws IOException { return i32() & 0xFFFFFFFFL; }

        float f32() throws IOException { return Float.intBitsToFloat(i32()); }

        byte[] bytes(int n) throws IOException {
            need(n);
            byte[] b = new byte[n];
            System.arraycopy(d, pos, b, 0, n);
            pos += n;
            return b;
        }

        void skip(long n) throws IOException { need(n); pos += (int) n; }

        /** Reads n bytes as string; the engine truncates at MAXSTRLEN-1 and stops at NUL. */
        String str(int n) throws IOException {
            byte[] b = bytes(n);
            int l = 0;
            while (l < b.length && b[l] != 0) l++;
            return new String(b, 0, Math.min(l, 259), StandardCharsets.ISO_8859_1);
        }
    }
}
