package io.github.springstudent.dekstop.client.utils;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

public final class ImageUtilities {
    private ImageUtilities() {
    }

    private static final Map<String, ImageIcon> ICON_CACHE = new HashMap<>();

    public static ImageIcon getOrCreateIcon(String name) {
        final String rname = "/images/" + name;
        ImageIcon icon = ICON_CACHE.get(name);
        if (icon == null) {
            try {
                icon = new ImageIcon(ImageUtilities.class.getResource(rname));
            } catch (NullPointerException ex) {
                throw new IllegalStateException(String.format("Missing icon [%s].", rname));
            }
            ICON_CACHE.put(name, icon);
        }
        return icon;
    }

    /**
     * 获取按指定边长缩放后的图标(用于紧凑工具栏,降低标题栏/工具栏高度)。
     */
    public static ImageIcon getOrCreateIcon(String name, int size) {
        final String key = name + "@" + size;
        ImageIcon icon = ICON_CACHE.get(key);
        if (icon != null) {
            return icon;
        }
        ImageIcon source = getOrCreateIcon(name);
        int width = source.getIconWidth();
        int height = source.getIconHeight();
        if (width <= 0 || height <= 0 || (width == size && height == size)) {
            icon = source;
        } else {
            double scale = Math.min(size / (double) width, size / (double) height);
            int targetWidth = Math.max(1, (int) Math.round(width * scale));
            int targetHeight = Math.max(1, (int) Math.round(height * scale));
            BufferedImage scaled = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = scaled.createGraphics();
            try {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g2.drawImage(source.getImage(), 0, 0, targetWidth, targetHeight, null);
            } finally {
                g2.dispose();
            }
            icon = new ImageIcon(scaled);
        }
        ICON_CACHE.put(key, icon);
        return icon;
    }

}
