package com.dnd.web;

import com.dnd.web.CompanionWorld.Art;
import com.dnd.web.CompanionWorld.Layer;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cuts the background art of one visible square into a 48×48 PNG, so the full map picture never
 * leaves the GM's machine. Images are read only from inside the campaign folder.
 */
public final class TileRenderer {
    static final int TILE = StreamProjector.CELL_SIZE;
    private static final long MAX_IMAGE_BYTES = 64L * 1024 * 1024;
    private final Map<Path, BufferedImage> images = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Path, BufferedImage> eldest) { return size() > 8; }
    };

    /** Short version of the art covering a square, or null when nothing is painted there. */
    public static String artVersion(Art art, int x, int y) {
        StringBuilder sb = new StringBuilder();
        for (Layer layer : covering(art, x, y)) {
            sb.append(layer.imagePath()).append('|').append(layer.fillColor()).append('|').append(layer.x()).append(',')
                .append(layer.y()).append(',').append(layer.width()).append(',').append(layer.height()).append('|')
                .append(layer.zOrder()).append('|').append(layer.opacity()).append(';');
        }
        if (sb.isEmpty()) return null;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public synchronized byte[] render(Art art, int x, int y) {
        BufferedImage tile = new BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = tile.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.translate(-x * TILE, -y * TILE);
            for (Layer layer : covering(art, x, y)) {
                int lx = (int) Math.round(layer.x() * TILE), ly = (int) Math.round(layer.y() * TILE);
                int lw = (int) Math.round(layer.width() * TILE), lh = (int) Math.round(layer.height() * TILE);
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER,
                    (float) Math.max(0, Math.min(1, layer.opacity()))));
                BufferedImage image = layer.imagePath() == null ? null : image(art.campaignRoot(), layer.imagePath());
                if (image != null) {
                    // Scale only the source region under this square, never the whole picture.
                    double sx = image.getWidth() / (double) lw, sy = image.getHeight() / (double) lh;
                    int dx1 = x * TILE, dy1 = y * TILE;
                    int sx1 = Math.max(0, (int) Math.floor((dx1 - lx) * sx));
                    int sy1 = Math.max(0, (int) Math.floor((dy1 - ly) * sy));
                    int sx2 = Math.min(image.getWidth(), (int) Math.ceil((dx1 + TILE - lx) * sx));
                    int sy2 = Math.min(image.getHeight(), (int) Math.ceil((dy1 + TILE - ly) * sy));
                    if (sx2 <= sx1 || sy2 <= sy1) continue;
                    int ddx1 = lx + (int) Math.round(sx1 / sx), ddy1 = ly + (int) Math.round(sy1 / sy);
                    int ddx2 = lx + (int) Math.round(sx2 / sx), ddy2 = ly + (int) Math.round(sy2 / sy);
                    g.drawImage(image, ddx1, ddy1, ddx2, ddy2, sx1, sy1, sx2, sy2, null);
                } else {
                    Color color = color(layer.fillColor());
                    if (color != null) {
                        g.setColor(color);
                        g.fillRect(lx, ly, lw, lh);
                    }
                }
            }
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(tile, "png", out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private static List<Layer> covering(Art art, int x, int y) {
        return art.layers().stream()
            .filter(l -> l.imagePath() != null || l.fillColor() != null)
            .filter(l -> l.opacity() > 0 && l.width() > 0 && l.height() > 0)
            .filter(l -> l.x() < x + 1 && l.x() + l.width() > x && l.y() < y + 1 && l.y() + l.height() > y)
            .sorted(Comparator.comparingInt(Layer::zOrder)).toList();
    }

    private BufferedImage image(Path root, String relative) {
        Path file = inside(root, relative);
        if (file == null) return null;
        return images.computeIfAbsent(file, f -> {
            try {
                if (Files.size(f) > MAX_IMAGE_BYTES) return null;
                return ImageIO.read(f.toFile());
            } catch (IOException e) {
                return null;
            }
        });
    }

    /** The real file for a campaign-relative path, or null if it escapes the campaign folder. */
    static Path inside(Path root, String relative) {
        if (root == null || relative == null || relative.isBlank() || relative.indexOf('\0') >= 0) return null;
        try {
            Path base = root.toRealPath();
            Path file = base.resolve(relative).normalize();
            if (!file.startsWith(base) || !Files.isRegularFile(file)) return null;
            Path real = file.toRealPath();
            return real.startsWith(base) ? real : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    static Color color(String value) {
        if (value == null) return null;
        String hex = value.trim();
        if (hex.startsWith("#")) hex = hex.substring(1);
        if (hex.startsWith("0x")) hex = hex.substring(2);
        try {
            if (hex.length() == 3 || hex.length() == 4) {
                StringBuilder sb = new StringBuilder();
                for (char c : hex.toCharArray()) sb.append(c).append(c);
                hex = sb.toString();
            }
            if (hex.length() == 6) return new Color(Integer.parseInt(hex, 16));
            if (hex.length() == 8) {
                long v = Long.parseLong(hex, 16);
                return new Color((int) (v >> 24) & 0xff, (int) (v >> 16) & 0xff, (int) (v >> 8) & 0xff, (int) v & 0xff);
            }
        } catch (NumberFormatException ignored) {
            // An unreadable colour is left unpainted, as the map editor does.
        }
        return null;
    }
}
