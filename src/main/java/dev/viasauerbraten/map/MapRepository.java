package dev.viasauerbraten.map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves maps (and their cfg / texture package cfgs) by name:
 * classpath {@code maps/<name>.ogz} -> cache dir {@code <cache>/<name>.ogz} -> download from the
 * Sauerbraten SVN ({@code packages/base/<name>.ogz} + {@code .cfg}) into the cache.
 * Texture package cfgs ({@code exec "packages/x/package.cfg"}) are resolved the same way:
 * classpath {@code maps/packages/...} -> {@code <cache>/packages/...} -> SVN {@code packages/...}.
 *
 * <p>Thread-safe; loaded maps are memoised.
 */
public final class MapRepository {
    private static final Logger LOG = LoggerFactory.getLogger(MapRepository.class);
    public static final String DEFAULT_SVN = "https://svn.code.sf.net/p/sauerbraten/code/";

    private final Path cacheDir;
    private final String svnBase;
    private final boolean allowDownload;
    private final HttpClient http;
    private final Map<String, LoadedMap> loaded = new ConcurrentHashMap<>();
    private final TextureColors colors;

    public MapRepository() { this(Path.of("maps"), DEFAULT_SVN, true); }

    public MapRepository(Path cacheDir, String svnBase, boolean allowDownload) {
        this.cacheDir = cacheDir;
        this.svnBase = svnBase.endsWith("/") ? svnBase : svnBase + "/";
        this.allowDownload = allowDownload;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        this.colors = new TextureColors(cacheDir.resolve("texcolors.properties"));
    }

    /** Loads (or returns the memoised) map; parses, voxelizes and maps textures. */
    public LoadedMap load(String name) throws IOException {
        String n = sanitize(name);
        LoadedMap m = loaded.get(n);
        if (m != null) return m;
        synchronized (this) {
            m = loaded.get(n);
            if (m != null) return m;
            byte[] ogz = ogzBytes(n);
            String cfg = cfgText(n).orElse(null);
            m = LoadedMap.create(n, ogz, cfg, this::execText, colors, allowDownload ? svnBase : null);
            loaded.put(n, m);
            return m;
        }
    }

    /** Raw (gzip compressed) OGZ file bytes. */
    public byte[] ogzBytes(String name) throws IOException {
        String n = sanitize(name);
        return fetch("maps/" + n + ".ogz", cacheDir.resolve(n + ".ogz"), "packages/base/" + n + ".ogz")
                .orElseThrow(() -> new IOException("map not found: " + n));
    }

    public Optional<String> cfgText(String name) {
        String n = sanitize(name);
        try {
            return fetch("maps/" + n + ".cfg", cacheDir.resolve(n + ".cfg"), "packages/base/" + n + ".cfg")
                    .map(b -> new String(b, StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            LOG.warn("cfg for {} unavailable: {}", n, e.toString());
            return Optional.empty();
        }
    }

    /** Resolves an exec'd cfg path such as {@code packages/dg/package.cfg}. */
    public Optional<String> execText(String path) {
        String p = path.replace('\\', '/');
        while (p.startsWith("/")) p = p.substring(1);
        if (p.contains("..") || !p.endsWith(".cfg")) return Optional.empty();
        try {
            return fetch("maps/" + p, cacheDir.resolve(p), p).map(b -> new String(b, StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            LOG.warn("cfg {} unavailable: {}", p, e.toString());
            return Optional.empty();
        }
    }

    private Optional<byte[]> fetch(String resource, Path cached, String svnPath) throws IOException {
        try (InputStream in = MapRepository.class.getClassLoader().getResourceAsStream(resource)) {
            if (in != null) return Optional.of(in.readAllBytes());
        }
        if (Files.isRegularFile(cached)) return Optional.of(Files.readAllBytes(cached));
        if (!allowDownload) return Optional.empty();
        URI uri = URI.create(svnBase + svnPath);
        LOG.info("downloading {}", uri);
        try {
            HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60))
                    .header("User-Agent", "viasauerbraten-map-loader").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() != 200) {
                LOG.info("{} -> HTTP {}", uri, r.statusCode());
                return Optional.empty();
            }
            Files.createDirectories(cached.toAbsolutePath().getParent());
            Path tmp = cached.resolveSibling(cached.getFileName() + ".part");
            Files.write(tmp, r.body());
            Files.move(tmp, cached, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return Optional.of(r.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
    }

    /** validmapname(): only [A-Za-z0-9_-/] (no dots -> no traversal). */
    public static String sanitize(String name) {
        StringBuilder sb = new StringBuilder();
        for (char c : name.toCharArray()) {
            if (Character.isLetterOrDigit(c) && c < 128 || c == '_' || c == '-' || c == '/' || c == '\\') sb.append(c == '\\' ? '/' : c);
            else break;
        }
        String s = sb.toString();
        while (s.startsWith("/")) s = s.substring(1);
        if (s.isEmpty()) throw new IllegalArgumentException("invalid map name: " + name);
        // "base/foo" -> "foo" (maps live in packages/base)
        if (s.startsWith("base/")) s = s.substring(5);
        if (s.contains("/")) throw new IllegalArgumentException("only base maps supported: " + name);
        return s;
    }
}
