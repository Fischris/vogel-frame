package dev.fischmann.vogelframe.image;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import dev.fischmann.vogelframe.config.FrameProperties;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

@Component
public class Spectra6ImagePipeline {

    private static final int MAX_IMAGE_EDGE = 12_000;
    private static final long MAX_IMAGE_PIXELS = 100_000_000L;
    private static final long MAX_DECODED_PIXELS = 16_000_000L;

    public record ProcessedFrame(byte[] devicePng, byte[] simulatedPng, byte[] originalJpg) {
    }

    // Real gemessene Spectra-6-Pigmentfarben (Reihenfolge fix)
    private static final int[][] MEASURED_PALETTE = {
            {22, 26, 30},     // 0: Schwarz
            {232, 232, 226},  // 1: Weiß
            {238, 218, 62},   // 2: Gelb
            {178, 44, 42},    // 3: Rot
            {38, 86, 178},    // 4: Blau
            {62, 128, 74}     // 5: Grün
    };

    // Reine RGB-Farben exakt passend zu Pimoronis DESATURATED_PALETTE in inky_e673.py
    private static final int[][] DEVICE_PALETTE = {
            {0, 0, 0},
            {255, 255, 255},
            {255, 255, 0},
            {255, 0, 0},
            {0, 0, 255},
            {0, 255, 0}
    };

    private static final double[][] PALETTE_LAB = new double[MEASURED_PALETTE.length][3];
    private static final double PANEL_L_MIN;
    private static final double PANEL_L_MAX;

    static {
        for (int i = 0; i < MEASURED_PALETTE.length; i++) {
            rgbToLab(MEASURED_PALETTE[i][0], MEASURED_PALETTE[i][1], MEASURED_PALETTE[i][2], PALETTE_LAB[i]);
        }
        PANEL_L_MIN = PALETTE_LAB[0][0];
        PANEL_L_MAX = PALETTE_LAB[1][0];
    }

    public ProcessedFrame process(byte[] rawBytes, FrameProperties.Processing cfg) throws IOException {
        BufferedImage img = readImageWithDimensionLimit(rawBytes);

        img = applyExifOrientation(img, readExifOrientation(rawBytes));
        img = fitCenterCrop(img, cfg.width(), cfg.height());

        byte[] originalJpg = encodeJpeg(img);

        int[] pixels = img.getRGB(0, 0, cfg.width(), cfg.height(), null, 0, cfg.width());
        if (cfg.autocontrastCutoff() > 0.0) {
            applyAutocontrast(pixels, cfg.autocontrastCutoff());
        }
        if (cfg.sCurveStrength() > 0.0) {
            applySCurve(pixels, cfg.sCurveStrength());
        }
        if (cfg.colorBoost() != 1.0) {
            applyColorBoost(pixels, cfg.colorBoost());
        }
        if (cfg.sharpness() != 1.0) {
            pixels = applySharpness(pixels, cfg.width(), cfg.height(), cfg.sharpness());
        }

        byte[] indices = ditherCieLabSerpentine(pixels, cfg.width(), cfg.height(), cfg.ditherStrength());
        byte[] devicePng = encodePalettePng(indices, cfg.width(), cfg.height(), DEVICE_PALETTE);
        byte[] simulatedPng = encodePalettePng(indices, cfg.width(), cfg.height(), MEASURED_PALETTE);

        return new ProcessedFrame(devicePng, simulatedPng, originalJpg);
    }

    public void validateImage(byte[] rawBytes) throws ImageValidationException {
        try {
            BufferedImage image = readImageWithDimensionLimit(rawBytes);
            image.flush();
        } catch (ImageValidationException exc) {
            throw exc;
        } catch (IOException | RuntimeException exc) {
            throw new ImageValidationException("Bilddatei ist ungültig oder nicht unterstützt.", exc);
        }
    }

    private static BufferedImage readImageWithDimensionLimit(byte[] rawBytes) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (input == null) {
                throw new ImageValidationException("Bildformat konnte nicht gelesen werden.");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new ImageValidationException("Bildformat konnte nicht dekodiert werden.");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0
                        || width > MAX_IMAGE_EDGE
                        || height > MAX_IMAGE_EDGE
                        || (long) width * height > MAX_IMAGE_PIXELS) {
                    throw new ImageValidationException("Bildabmessungen überschreiten das zulässige Limit.");
                }
                long pixels = (long) width * height;
                int subsampling = (int) Math.max(1, Math.ceil(Math.sqrt((double) pixels / MAX_DECODED_PIXELS)));
                javax.imageio.ImageReadParam readParam = reader.getDefaultReadParam();
                if (subsampling > 1) {
                    readParam.setSourceSubsampling(subsampling, subsampling, 0, 0);
                }
                BufferedImage image = reader.read(0, readParam);
                if (image == null) {
                    throw new ImageValidationException("Bildformat konnte nicht dekodiert werden.");
                }
                return image;
            } catch (IOException exc) {
                if (exc instanceof ImageValidationException validationException) {
                    throw validationException;
                }
                throw new ImageValidationException("Bilddatei ist ungültig oder nicht unterstützt.", exc);
            } finally {
                reader.dispose();
            }
        } catch (IOException exc) {
            if (exc instanceof ImageValidationException validationException) {
                throw validationException;
            }
            throw new ImageValidationException("Bilddatei ist ungültig oder nicht unterstützt.", exc);
        }
    }

    public static final class ImageValidationException extends IOException {
        public ImageValidationException(String message) {
            super(message);
        }

        public ImageValidationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static int readExifOrientation(byte[] rawBytes) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(rawBytes));
            ExifIFD0Directory dir = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            if (dir != null && dir.containsTag(ExifIFD0Directory.TAG_ORIENTATION)) {
                return dir.getInt(ExifIFD0Directory.TAG_ORIENTATION);
            }
        } catch (Exception ignored) {
            // PNG/WebP oder Bilder ohne EXIF
        }
        return 1;
    }

    private static BufferedImage applyExifOrientation(BufferedImage src, int orientation) {
        if (orientation <= 1 || orientation > 8) {
            return ensureRgb(src);
        }
        int w = src.getWidth();
        int h = src.getHeight();
        boolean swap = orientation >= 5;
        int dstW = swap ? h : w;
        int dstH = swap ? w : h;

        AffineTransform tx = new AffineTransform();
        switch (orientation) {
            case 2 -> { tx.scale(-1, 1); tx.translate(-w, 0); }
            case 3 -> { tx.translate(w, h); tx.rotate(Math.PI); }
            case 4 -> { tx.scale(1, -1); tx.translate(0, -h); }
            case 5 -> { tx.rotate(-Math.PI / 2); tx.scale(-1, 1); }
            case 6 -> { tx.translate(h, 0); tx.rotate(Math.PI / 2); }
            case 7 -> { tx.scale(-1, 1); tx.translate(-h, 0); tx.translate(0, w); tx.rotate(3 * Math.PI / 2); }
            case 8 -> { tx.translate(0, w); tx.rotate(3 * Math.PI / 2); }
            default -> { }
        }

        BufferedImage dst = new BufferedImage(dstW, dstH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.drawImage(src, tx, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private static BufferedImage ensureRgb(BufferedImage src) {
        if (src.getType() == BufferedImage.TYPE_INT_RGB) {
            return src;
        }
        BufferedImage rgb = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        try {
            g.drawImage(src, 0, 0, null);
        } finally {
            g.dispose();
        }
        return rgb;
    }

    private static BufferedImage fitCenterCrop(BufferedImage src, int targetW, int targetH) {
        double srcRatio = (double) src.getWidth() / src.getHeight();
        double dstRatio = (double) targetW / targetH;

        int cropX = 0;
        int cropY = 0;
        int cropW = src.getWidth();
        int cropH = src.getHeight();

        if (srcRatio > dstRatio) {
            cropW = Math.max(1, (int) Math.round(src.getHeight() * dstRatio));
            cropX = (src.getWidth() - cropW) / 2;
        } else if (srcRatio < dstRatio) {
            cropH = Math.max(1, (int) Math.round(src.getWidth() / dstRatio));
            cropY = (src.getHeight() - cropH) / 2;
        }

        BufferedImage current = src.getSubimage(cropX, cropY, cropW, cropH);

        // Schrittweises Halbieren vermeidet Aliasing beim Herunterskalieren großer Handyfotos
        int curW = cropW;
        int curH = cropH;
        while (curW > targetW * 2 && curH > targetH * 2) {
            curW = Math.max(targetW, curW / 2);
            curH = Math.max(targetH, curH / 2);
            current = scaleImage(current, curW, curH);
        }
        return scaleImage(current, targetW, targetH);
    }

    private static BufferedImage scaleImage(BufferedImage src, int w, int h) {
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(src, 0, 0, w, h, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private static void applyAutocontrast(int[] pixels, double cutoffPercent) {
        int[][] hist = new int[3][256];
        for (int p : pixels) {
            hist[0][(p >> 16) & 0xFF]++;
            hist[1][(p >> 8) & 0xFF]++;
            hist[2][p & 0xFF]++;
        }

        int cut = (int) Math.round(pixels.length * (cutoffPercent / 100.0));
        int[][] lut = new int[3][256];

        for (int ch = 0; ch < 3; ch++) {
            int lo = 0;
            int acc = 0;
            while (lo < 255 && acc + hist[ch][lo] <= cut) {
                acc += hist[ch][lo++];
            }
            int hi = 255;
            acc = 0;
            while (hi > 0 && acc + hist[ch][hi] <= cut) {
                acc += hist[ch][hi--];
            }
            if (hi <= lo) {
                for (int v = 0; v < 256; v++) {
                    lut[ch][v] = v;
                }
            } else {
                double scale = 255.0 / (hi - lo);
                for (int v = 0; v < 256; v++) {
                    lut[ch][v] = clampByte((int) Math.round((v - lo) * scale));
                }
            }
        }

        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int r = lut[0][(p >> 16) & 0xFF];
            int g = lut[1][(p >> 8) & 0xFF];
            int b = lut[2][p & 0xFF];
            pixels[i] = (r << 16) | (g << 8) | b;
        }
    }

    private static void applySCurve(int[] pixels, double strength) {
        double k = strength * 6.0;
        double y0 = 1.0 / (1.0 + Math.exp(0.5 * k));
        double y1 = 1.0 / (1.0 + Math.exp(-0.5 * k));
        int[] lut = new int[256];
        for (int v = 0; v < 256; v++) {
            double x = v / 255.0;
            double sig = 1.0 / (1.0 + Math.exp(-k * (x - 0.5)));
            lut[v] = clampByte((int) Math.round(((sig - y0) / (y1 - y0)) * 255.0));
        }

        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int r = lut[(p >> 16) & 0xFF];
            int g = lut[(p >> 8) & 0xFF];
            int b = lut[p & 0xFF];
            pixels[i] = (r << 16) | (g << 8) | b;
        }
    }

    private static void applyColorBoost(int[] pixels, double factor) {
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int r = (p >> 16) & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = p & 0xFF;
            double luma = 0.299 * r + 0.587 * g + 0.114 * b;

            int nr = clampByte((int) Math.round(luma + (r - luma) * factor));
            int ng = clampByte((int) Math.round(luma + (g - luma) * factor));
            int nb = clampByte((int) Math.round(luma + (b - luma) * factor));
            pixels[i] = (nr << 16) | (ng << 8) | nb;
        }
    }

    private static int[] applySharpness(int[] pixels, int width, int height, double factor) {
        int[] out = pixels.clone();
        double amount = factor - 1.0;

        for (int y = 1; y < height - 1; y++) {
            int row = y * width;
            for (int x = 1; x < width - 1; x++) {
                int idx = row + x;
                int sumR = 0, sumG = 0, sumB = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int rOff = (y + dy) * width + x;
                    for (int dx = -1; dx <= 1; dx++) {
                        int p = pixels[rOff + dx];
                        sumR += (p >> 16) & 0xFF;
                        sumG += (p >> 8) & 0xFF;
                        sumB += p & 0xFF;
                    }
                }
                int orig = pixels[idx];
                int r = (orig >> 16) & 0xFF;
                int g = (orig >> 8) & 0xFF;
                int b = orig & 0xFF;

                int nr = clampByte((int) Math.round(r + amount * (r - sumR / 9.0)));
                int ng = clampByte((int) Math.round(g + amount * (g - sumG / 9.0)));
                int nb = clampByte((int) Math.round(b + amount * (b - sumB / 9.0)));
                out[idx] = (nr << 16) | (ng << 8) | nb;
            }
        }
        return out;
    }

    private static byte[] ditherCieLabSerpentine(int[] pixels, int width, int height, double ditherStrength) {
        int total = width * height;
        double[] lBuf = new double[total];
        double[] aBuf = new double[total];
        double[] bBuf = new double[total];
        double[] tmpLab = new double[3];

        double lSpan = PANEL_L_MAX - PANEL_L_MIN;
        for (int i = 0; i < total; i++) {
            int p = pixels[i];
            rgbToLab((p >> 16) & 0xFF, (p >> 8) & 0xFF, p & 0xFF, tmpLab);
            lBuf[i] = PANEL_L_MIN + (tmpLab[0] / 100.0) * lSpan;
            aBuf[i] = tmpLab[1];
            bBuf[i] = tmpLab[2];
        }

        byte[] out = new byte[total];
        double w7 = (7.0 / 16.0) * ditherStrength;
        double w3 = (3.0 / 16.0) * ditherStrength;
        double w5 = (5.0 / 16.0) * ditherStrength;
        double w1 = (1.0 / 16.0) * ditherStrength;

        for (int y = 0; y < height; y++) {
            int rowOff = y * width;
            boolean reverse = (y & 1) == 1;
            int startX = reverse ? width - 1 : 0;
            int endX = reverse ? -1 : width;
            int step = reverse ? -1 : 1;
            boolean hasNextRow = (y + 1) < height;
            int nextRowOff = rowOff + width;

            for (int x = startX; x != endX; x += step) {
                int idx = rowOff + x;
                double oldL = lBuf[idx];
                double oldA = aBuf[idx];
                double oldB = bBuf[idx];

                int bestIdx = 0;
                double bestDist = Double.MAX_VALUE;
                for (int i = 0; i < PALETTE_LAB.length; i++) {
                    double dL = oldL - PALETTE_LAB[i][0];
                    double dA = oldA - PALETTE_LAB[i][1];
                    double dB = oldB - PALETTE_LAB[i][2];
                    double dist = dL * dL + dA * dA + dB * dB;
                    if (dist < bestDist) {
                        bestDist = dist;
                        bestIdx = i;
                    }
                }

                out[idx] = (byte) bestIdx;
                double errL = oldL - PALETTE_LAB[bestIdx][0];
                double errA = oldA - PALETTE_LAB[bestIdx][1];
                double errB = oldB - PALETTE_LAB[bestIdx][2];

                int nx = x + step;
                if (nx >= 0 && nx < width) {
                    int ni = rowOff + nx;
                    lBuf[ni] += errL * w7;
                    aBuf[ni] += errA * w7;
                    bBuf[ni] += errB * w7;
                }

                if (hasNextRow) {
                    int px = x - step;
                    if (px >= 0 && px < width) {
                        int ni = nextRowOff + px;
                        lBuf[ni] += errL * w3;
                        aBuf[ni] += errA * w3;
                        bBuf[ni] += errB * w3;
                    }

                    int ni = nextRowOff + x;
                    lBuf[ni] += errL * w5;
                    aBuf[ni] += errA * w5;
                    bBuf[ni] += errB * w5;

                    if (nx >= 0 && nx < width) {
                        int nni = nextRowOff + nx;
                        lBuf[nni] += errL * w1;
                        aBuf[nni] += errA * w1;
                        bBuf[nni] += errB * w1;
                    }
                }
            }
        }
        return out;
    }

    private static void rgbToLab(int r, int g, int b, double[] out) {
        double lr = srgbToLinear(r / 255.0);
        double lg = srgbToLinear(g / 255.0);
        double lb = srgbToLinear(b / 255.0);

        double x = (0.4124564 * lr + 0.3575761 * lg + 0.1804375 * lb) / 0.95047;
        double y = (0.2126729 * lr + 0.7151522 * lg + 0.0721750 * lb);
        double z = (0.0193339 * lr + 0.1191920 * lg + 0.9503041 * lb) / 1.08883;

        double fx = labF(x);
        double fy = labF(y);
        double fz = labF(z);

        out[0] = 116.0 * fy - 16.0;
        out[1] = 500.0 * (fx - fy);
        out[2] = 200.0 * (fy - fz);
    }

    private static double srgbToLinear(double c) {
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double labF(double t) {
        return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16.0 / 116.0;
    }

    private static byte[] encodePalettePng(byte[] indices, int width, int height, int[][] palette) throws IOException {
        byte[] r = new byte[palette.length];
        byte[] g = new byte[palette.length];
        byte[] b = new byte[palette.length];
        for (int i = 0; i < palette.length; i++) {
            r[i] = (byte) palette[i][0];
            g[i] = (byte) palette[i][1];
            b[i] = (byte) palette[i][2];
        }
        // Exakt 6 Farben -> inky_e673 setzt beim Empfangen dither = NONE
        IndexColorModel icm = new IndexColorModel(8, palette.length, r, g, b);
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_INDEXED, icm);
        byte[] rasterData = ((DataBufferByte) img.getRaster().getDataBuffer()).getData();
        System.arraycopy(indices, 0, rasterData, 0, indices.length);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static byte[] encodeJpeg(BufferedImage img) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", baos);
        return baos.toByteArray();
    }

    private static int clampByte(int value) {
        return Math.max(0, Math.min(255, value));
    }
}