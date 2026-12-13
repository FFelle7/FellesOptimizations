import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Usage: java tools/PixelDiff.java a.png b.png out.png
 * Prints how many pixels differ and their bounding box, and writes out.png: image a dimmed, with differing pixels in red.
 */
public class PixelDiff {
    public static void main(String[] args) throws Exception {
        BufferedImage a = ImageIO.read(new File(args[0])), b = ImageIO.read(new File(args[1]));
        int w = Math.min(a.getWidth(), b.getWidth()), h = Math.min(a.getHeight(), b.getHeight());
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int diff = 0, minX = w, minY = h, maxX = -1, maxY = -1, maxDelta = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int pa = a.getRGB(x, y), pb = b.getRGB(x, y);
                int dim = ((pa >> 16 & 255) / 3) << 16 | ((pa >> 8 & 255) / 3) << 8 | (pa & 255) / 3;
                if ((pa & 0xFFFFFF) != (pb & 0xFFFFFF)) {
                    diff++;
                    minX = Math.min(minX, x); minY = Math.min(minY, y); maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
                    int d = Math.max(Math.abs((pa >> 16 & 255) - (pb >> 16 & 255)), Math.max(Math.abs((pa >> 8 & 255) - (pb >> 8 & 255)), Math.abs((pa & 255) - (pb & 255))));
                    maxDelta = Math.max(maxDelta, d);
                    out.setRGB(x, y, 0xFF0000);
                } else {
                    out.setRGB(x, y, dim);
                }
            }
        }
        System.out.printf("%d differing pixels, box x %d..%d y %d..%d, largest channel difference %d%n", diff, minX, maxX, minY, maxY, maxDelta);
        ImageIO.write(out, "png", new File(args[2]));
    }
}
