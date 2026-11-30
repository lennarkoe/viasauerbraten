package dev.viasauerbraten.proxy;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.*;

class ServerLogoTest {
    @Test
    void logoIsA64x64Png() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/Logo/ViaSauerbraten64.png")) {
            assertNotNull(in, "server logo must be on the classpath");
            BufferedImage img = ImageIO.read(in);
            assertNotNull(img, "server logo must be a readable image");
            assertEquals(64, img.getWidth());
            assertEquals(64, img.getHeight());
        }
    }
}
