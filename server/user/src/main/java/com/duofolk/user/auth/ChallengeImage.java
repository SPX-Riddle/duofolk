package com.duofolk.user.auth;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.QuadCurve2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.Random;

/** Draws glyphs from stroke paths so rendering never depends on fonts installed in the image. */
final class ChallengeImage {
    static final int WIDTH = 180;
    static final int HEIGHT = 56;
    private static final double UNIT = 4.2;
    private static final double ADVANCE = 22;
    /** Strokes on a 4 by 6 grid, each array is one polyline of x,y pairs. */
    private static final Map<Character, double[][]> GLYPHS = Map.ofEntries(
            Map.entry('0', new double[][] {{1, 0, 3, 0, 4, 1, 4, 5, 3, 6, 1, 6, 0, 5, 0, 1, 1, 0}}),
            Map.entry('1', new double[][] {{1, 1.2, 2.2, 0, 2.2, 6}, {1, 6, 3.4, 6}}),
            Map.entry('2', new double[][] {{0, 1.2, 1, 0, 3, 0, 4, 1, 4, 2.2, 0, 6, 4, 6}}),
            Map.entry('3', new double[][] {{0, 0, 4, 0, 2, 2.6, 3, 2.6, 4, 3.6, 4, 5, 3, 6, 1, 6, 0, 5}}),
            Map.entry('4', new double[][] {{3, 6, 3, 0, 0, 4, 4, 4}}),
            Map.entry('5', new double[][] {{4, 0, 0, 0, 0, 2.6, 3, 2.6, 4, 3.6, 4, 5, 3, 6, 0, 6}}),
            Map.entry('6', new double[][] {{3.6, 0, 1.2, 0, 0, 1.4, 0, 5, 1, 6, 3, 6, 4, 5, 4, 3.6, 3, 2.8, 0, 2.8}}),
            Map.entry('7', new double[][] {{0, 0, 4, 0, 1.6, 6}}),
            Map.entry('8', new double[][] {
                {1, 0, 3, 0, 4, 1, 4, 1.9, 3, 2.8, 1, 2.8, 0, 3.8, 0, 5, 1, 6, 3, 6, 4, 5, 4, 3.8, 3, 2.8},
                {1, 2.8, 0, 1.9, 0, 1, 1, 0}
            }),
            Map.entry('9', new double[][] {{4, 3.2, 1, 3.2, 0, 2.2, 0, 1, 1, 0, 3, 0, 4, 1, 4, 4.6, 2.6, 6, 0.4, 6}}),
            Map.entry('+', new double[][] {{0, 3, 4, 3}, {2, 1, 2, 5}}),
            Map.entry('-', new double[][] {{0.4, 3, 3.6, 3}}),
            Map.entry('=', new double[][] {{0, 2.2, 4, 2.2}, {0, 3.8, 4, 3.8}}),
            Map.entry('?', new double[][] {{0, 1.2, 1, 0, 3, 0, 4, 1, 4, 2, 2, 3.3, 2, 4.4}, {2, 5.6, 2, 6}}));

    private ChallengeImage() {}

    static byte[] render(String text, Random random) {
        var image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(244 + random.nextInt(12), 244 + random.nextInt(12), 240 + random.nextInt(16)));
            g.fillRect(0, 0, WIDTH, HEIGHT);
            for (int i = 0; i < 140; i++) {
                g.setColor(gray(random, 150, 90));
                g.fillRect(random.nextInt(WIDTH), random.nextInt(HEIGHT), 1 + random.nextInt(2), 1 + random.nextInt(2));
            }
            double start = (WIDTH - ADVANCE * text.length()) / 2 + 2;
            for (int i = 0; i < text.length(); i++) {
                var transform = new AffineTransform();
                transform.translate(
                        start + i * ADVANCE + random.nextDouble() * 4 - 2, 14 + random.nextDouble() * 8 - 4);
                transform.rotate(random.nextDouble() * 0.5 - 0.25, 8, 12);
                double scale = UNIT * (0.9 + random.nextDouble() * 0.2);
                transform.scale(scale, scale);
                var glyph = new Path2D.Double();
                for (double[] line : GLYPHS.get(text.charAt(i))) {
                    glyph.moveTo(line[0], line[1]);
                    for (int p = 2; p < line.length; p += 2) {
                        glyph.lineTo(line[p], line[p + 1]);
                    }
                }
                g.setColor(gray(random, 30, 60));
                g.setStroke(new BasicStroke(
                        3.2f + random.nextFloat() * 0.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(transform.createTransformedShape(glyph));
            }
            g.setStroke(new BasicStroke(1.4f));
            for (int i = 0; i < 3; i++) {
                g.setColor(gray(random, 90, 80));
                g.draw(new QuadCurve2D.Double(
                        0,
                        random.nextInt(HEIGHT),
                        random.nextInt(WIDTH),
                        random.nextInt(HEIGHT) * 2 - HEIGHT / 2.0,
                        WIDTH,
                        random.nextInt(HEIGHT)));
            }
        } finally {
            g.dispose();
        }
        var png = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, "png", png);
        } catch (IOException impossible) {
            throw new UncheckedIOException(impossible);
        }
        return png.toByteArray();
    }

    private static Color gray(Random random, int base, int spread) {
        return new Color(base + random.nextInt(spread), base + random.nextInt(spread), base + random.nextInt(spread));
    }
}
