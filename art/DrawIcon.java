import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.BasicStroke;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** A distinct mark above the same open book for each source. */
public final class DrawIcon {
    private static String source = "mangafireweb";

    private static void symbol(Graphics2D g) {
        switch (source) {
            case "mangadistrictweb" -> {
                g.setPaint(new GradientPaint(145, 98, new Color(0xF5C4FF), 280, 332, new Color(0x9364F7)));
                g.fillRoundRect(106, 175, 75, 110, 14, 14);
                g.fillRoundRect(202, 105, 107, 210, 14, 14);
                g.fillRoundRect(331, 145, 74, 140, 14, 14);
                g.setStroke(new BasicStroke(12, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.drawLine(255, 68, 255, 116);
                g.setColor(new Color(0x37224B));
                for (int x : new int[]{230, 267}) for (int y : new int[]{136, 179, 222})
                    g.fillRoundRect(x, y, 16, 24, 6, 6);
                for (int y : new int[]{201, 237}) {
                    g.fillRoundRect(125, y, 36, 12, 6, 6);
                    g.fillRoundRect(351, y, 36, 12, 6, 6);
                }
                g.fillRoundRect(350, 168, 36, 12, 6, 6);
            }
            case "mangadistrictmergeweb" -> {
                g.setPaint(new GradientPaint(145, 98, new Color(0xB8F4FF), 280, 332, new Color(0x3D83D8)));
                g.fillRoundRect(104, 145, 92, 170, 16, 16);
                g.fillRoundRect(316, 145, 92, 170, 16, 16);
                g.setColor(new Color(0x172C52));
                for (int y : new int[]{183, 224}) {
                    g.fillRoundRect(136, y, 28, 12, 6, 6);
                    g.fillRoundRect(348, y, 28, 12, 6, 6);
                }
                g.setStroke(new BasicStroke(12, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.setColor(new Color(0xE9F7FF));
                g.drawLine(199, 224, 313, 224);
                g.drawLine(199, 224, 224, 199);
                g.drawLine(199, 224, 224, 249);
                g.drawLine(313, 224, 288, 199);
                g.drawLine(313, 224, 288, 249);
            }
            case "toongodweb" -> {
                g.setPaint(new GradientPaint(153, 110, new Color(0xFFF9A2), 255, 321, new Color(0xFF8A27)));
                var crown = new Path2D.Double();
                crown.moveTo(96, 142); crown.lineTo(189, 199); crown.lineTo(256, 91);
                crown.lineTo(323, 199); crown.lineTo(416, 142); crown.lineTo(386, 274);
                crown.quadTo(320, 278, 256, 319);
                crown.quadTo(192, 278, 126, 274); crown.closePath();
                g.fill(crown);
                g.fillOval(72, 99, 40, 40); g.fillOval(400, 99, 40, 40); g.fillOval(235, 44, 42, 42);
                g.setColor(new Color(0x8B3F1A));
                g.fillPolygon(new int[]{256, 283, 256, 229}, new int[]{184, 224, 264, 224}, 4);
            }
            case "comixweb" -> {
                g.setPaint(new GradientPaint(112, 82, new Color(0x9EFFDA), 364, 306, new Color(0x0DB4D0)));
                g.fillRoundRect(89, 84, 334, 185, 112, 112);
                g.fillPolygon(new int[]{196, 205, 295}, new int[]{319, 250, 250}, 3);
                g.setColor(new Color(0x113144));
                for (int i = 0; i < 3; i++) g.fillOval(163 + i * 73, 157, 40, 40);
            }
            case "mangafireweb" -> flame(g);
            default -> throw new IllegalArgumentException(source);
        }
    }

    private static void writeIcon(int size, Path path) throws IOException {
        int samples = 3;
        var image = new BufferedImage(size * samples, size * samples, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(size * samples / 512.0, size * samples / 512.0);
        int tint = switch (source) {
            case "comixweb" -> 0x10425C;
            case "toongodweb" -> 0x562A42;
            case "mangadistrictweb" -> 0x43275F;
            case "mangadistrictmergeweb" -> 0x173A63;
            default -> 0x302442;
        };
        g.setPaint(new GradientPaint(112, 16, new Color(tint), 373, 512, new Color(0x121323)));
        g.fillRoundRect(0, 0, 512, 512, 120, 120);
        symbol(g);
        book(g);
        g.dispose();
        var out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D resized = out.createGraphics();
        resized.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        resized.drawImage(image, 0, 0, size, size, null);
        resized.dispose();
        Files.createDirectories(path.getParent());
        ImageIO.write(out, "png", path.toFile());
    }

    private static void flame(Graphics2D g) {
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
    }

    private static void book(Graphics2D g) {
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
    }

    public static void main(String[] args) throws IOException {
        Path res = Path.of(args[0]);
        if (args.length > 1) source = args[1];
        String[] densities = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] sizes = {48, 72, 96, 144, 192};
        for (int i = 0; i < sizes.length; i++) {
            writeIcon(sizes[i], res.resolve("mipmap-" + densities[i]).resolve("ic_launcher.png"));
        }
        writeIcon(512, Path.of("art/" + source.replaceFirst("web$", "-web") + ".png"));
    }
}
