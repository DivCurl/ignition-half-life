/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Two screenshots side by side, as two browser windows on one 1920x1080 screen: the left one (the
 * Perspective session) and the right one (the game), each scaled to half the width.
 *
 * java SideBySide.java LEFT.png RIGHT.png OUT.png
 */
public class SideBySide {
    public static void main(String[] a) throws Exception {
        BufferedImage l = ImageIO.read(new File(a[0])), r = ImageIO.read(new File(a[1]));
        int half = 960, h = 1080;
        BufferedImage out = new BufferedImage(half * 2, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, half * 2, h);
        draw(g, l, 0, half, h);
        draw(g, r, half, half, h);
        g.setColor(new Color(0x3a, 0x3f, 0x47));
        g.fillRect(half - 1, 0, 2, h);
        g.dispose();
        ImageIO.write(out, "png", new File(a[2]));
    }

    private static void draw(Graphics2D g, BufferedImage img, int x, int w, int h) {
        double s = Math.min(w / (double) img.getWidth(), h / (double) img.getHeight());
        int dw = (int) Math.round(img.getWidth() * s), dh = (int) Math.round(img.getHeight() * s);
        g.drawImage(img, x + (w - dw) / 2, 0, dw, dh, null);
    }
}
