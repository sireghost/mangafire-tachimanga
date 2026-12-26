import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Original flame and open-book mark. Render all Android densities from one drawing. */
public final class DrawIcon {
    private static void writeIcon(int size, Path path) throws IOException {
        int samples = 3;
        var image = new BufferedImage(size * samples, size * samples, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(size * samples / 512.0, size * samples / 512.0);
        g.setPaint(new GradientPaint(112, 16, new Color(0x302442), 373, 512, new Color(0x121323)));
        g.fillRoundRect(0, 0, 512, 512, 120, 120);
        Path2D flame = new Path2D.Double();
        flame.moveTo(251, 58);
        flame.curveTo(301, 96, 330, 147, 321, 202);
        flame.curveTo(342, 192, 356, 174, 362, 151);
        flame.curveTo(402, 191, 414, 244, 390, 288);
        flame.curveTo(339, 295, 289, 313, 256, 341);
        flame.curveTo(223, 313, 173, 295, 122, 288);
        flame.curveTo(92, 227, 128, 180, 161, 152);
        flame.curveTo(160, 180, 172, 202, 189, 210);
        flame.curveTo(182, 151, 247, 126, 251, 58);
        flame.closePath();
        g.setPaint(new GradientPaint(213, 74, new Color(0xFFBD54), 283, 333, new Color(0xFF4050)));
        g.fill(flame);
        Path2D spark = new Path2D.Double();
        spark.moveTo(258, 186);
        spark.curveTo(260, 231, 210, 243, 210, 279);
        spark.curveTo(210, 308, 230, 319, 256, 337);
        spark.curveTo(316, 305, 321, 249, 258, 186);
        g.setPaint(new GradientPaint(244, 185, new Color(0xFFFBDA), 250, 321, new Color(0xFFBD4F)));
        g.fill(spark);
        Path2D leaf = new Path2D.Double();
        leaf.moveTo(82, 306);
        leaf.curveTo(146, 306, 202, 327, 244, 364);
        leaf.lineTo(244, 437);
        leaf.curveTo(198, 400, 139, 382, 82, 383);
        leaf.closePath();
        g.setColor(new Color(0xFFF9E9));
        g.fill(leaf);
        g.translate(512, 0);
        g.scale(-1, 1);
        g.fill(leaf);
        g.dispose();
        var out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D resized = out.createGraphics();
        resized.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        resized.drawImage(image, 0, 0, size, size, null);
        resized.dispose();
        Files.createDirectories(path.getParent());
        ImageIO.write(out, "png", path.toFile());
    }

    public static void main(String[] args) throws IOException {
        Path res = Path.of(args[0]);
        String[] densities = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] sizes = {48, 72, 96, 144, 192};
        for (int i = 0; i < sizes.length; i++) {
            writeIcon(sizes[i], res.resolve("mipmap-" + densities[i]).resolve("ic_launcher.png"));
        }
        writeIcon(512, Path.of("art/mangafire-web.png"));
    }
}
