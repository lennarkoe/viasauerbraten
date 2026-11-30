package dev.viasauerbraten.map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Average colours of Sauerbraten diffuse textures, used to pick the closest vanilla block.
 * Sources: bundled {@code maps/texcolors.properties} (path=RRGGBB), then the cache file
 * {@code <cache>/texcolors.properties}; missing textures can be fetched from the Sauerbraten SVN
 * ({@code packages/<path>}) and averaged with ImageIO ({@link #resolveMissing}).
 */
public final class TextureColors {
    private static final Logger LOG = LoggerFactory.getLogger(TextureColors.class);
    private final Map<String, Integer> colors = new ConcurrentHashMap<>();
    private final Path cacheFile;

    public TextureColors(Path cacheFile) {
        this.cacheFile = cacheFile;
        try (InputStream in = TextureColors.class.getClassLoader().getResourceAsStream("maps/texcolors.properties")) {
            if (in != null) parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            LOG.warn("texcolors resource: {}", e.toString());
        }
        if (cacheFile != null && Files.isRegularFile(cacheFile)) {
            try {
                parse(Files.readString(cacheFile));
            } catch (IOException e) {
                LOG.warn("texcolors cache: {}", e.toString());
            }
        }
    }

    private void parse(String text) {
        for (String line : text.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            int eq = line.lastIndexOf('=');
            if (eq <= 0) continue;
            try {
                colors.put(normalize(line.substring(0, eq).trim()), Integer.parseInt(line.substring(eq + 1).trim(), 16));
            } catch (NumberFormatException ignored) {}
        }
    }

    /** Strips cubescript texture prefixes like {@code <agrad:0,0.2>} and normalises slashes. */
    public static String normalize(String tex) {
        String t = tex.replace('\\', '/');
        while (t.startsWith("<")) {
            int e = t.indexOf('>');
            if (e < 0) break;
            t = t.substring(e + 1);
        }
        while (t.startsWith("/")) t = t.substring(1);
        if (t.startsWith("packages/")) t = t.substring(9);
        return t;
    }

    public OptionalInt color(String tex) {
        Integer c = colors.get(normalize(tex));
        return c == null ? OptionalInt.empty() : OptionalInt.of(c);
    }

    /** Downloads and averages every texture not yet known; persists results to the cache file. */
    public void resolveMissing(Collection<String> textures, String svnBase) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        boolean added = false;
        for (String raw : textures) {
            String t = normalize(raw);
            if (t.isEmpty() || colors.containsKey(t) || t.contains("..")) continue;
            try {
                URI uri = URI.create(svnBase + "packages/" + t);
                HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
                        .header("User-Agent", "viasauerbraten-map-loader").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                if (r.statusCode() != 200) { LOG.info("texture {} -> HTTP {}", t, r.statusCode()); continue; }
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(r.body()));
                if (img == null) { LOG.info("texture {} not decodable", t); continue; }
                colors.put(t, average(img));
                added = true;
            } catch (IOException e) {
                LOG.info("texture {}: {}", t, e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (added && cacheFile != null) save(cacheFile);
    }

    public void save(Path file) {
        StringBuilder sb = new StringBuilder("# sauerbraten texture -> average RGB\n");
        new TreeMap<>(colors).forEach((k, v) -> sb.append(k).append('=').append(String.format("%06x", v)).append('\n'));
        try {
            if (file.toAbsolutePath().getParent() != null) Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, sb.toString());
        } catch (IOException e) {
            LOG.warn("could not write {}: {}", file, e.toString());
        }
    }

    static int average(BufferedImage img) {
        long r = 0, g = 0, b = 0, n = 0;
        int step = Math.max(1, Math.min(img.getWidth(), img.getHeight()) / 64);
        for (int y = 0; y < img.getHeight(); y += step)
            for (int x = 0; x < img.getWidth(); x += step) {
                int argb = img.getRGB(x, y);
                if ((argb >>> 24) < 128 && img.getColorModel().hasAlpha()) continue;
                r += (argb >> 16) & 0xFF;
                g += (argb >> 8) & 0xFF;
                b += argb & 0xFF;
                n++;
            }
        if (n == 0) return 0x808080;
        return (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
    }
}
