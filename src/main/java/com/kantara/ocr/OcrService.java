package com.kantara.ocr;

import com.kantara.exception.ExtractionException;
import net.sourceforge.tess4j.Tesseract;
import net.sourceforge.tess4j.TesseractException;
import net.sourceforge.tess4j.util.LoadLibs;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class OcrService {
    private static final Duration OCR_TIMEOUT = Duration.ofSeconds(60);

    public boolean isAvailable() {
        if (isEmbeddedAvailable()) {
            return true;
        }
        return isCommandAvailable();
    }

    private boolean isEmbeddedAvailable() {
        try {
            LoadLibs.extractTessResources("tessdata");
            new Tesseract();
            return true;
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            return false;
        }
    }

    private boolean isCommandAvailable() {
        try {
            Process process = new ProcessBuilder("tesseract", "--version")
                    .redirectErrorStream(true)
                    .start();
            return process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public OcrPageResult extractText(BufferedImage image, int pageNumber, String language) {
        Path imagePath = null;
        try {
            imagePath = Files.createTempFile("kantara-ocr-page-" + pageNumber + "-", ".png");
            ImageIO.write(image, "png", imagePath.toFile());

            try {
                return extractWithEmbeddedTesseract(imagePath, pageNumber, language);
            } catch (RuntimeException e) {
                return extractWithCommand(imagePath, pageNumber, language);
            }
        } catch (IOException e) {
            throw new ExtractionException("OCR failed on page " + pageNumber + ".", e);
        } finally {
            if (imagePath != null) {
                try {
                    Files.deleteIfExists(imagePath);
                } catch (IOException ignored) {
                    // Temporary OCR image cleanup is best-effort.
                }
            }
        }
    }

    private OcrPageResult extractWithEmbeddedTesseract(Path imagePath, int pageNumber, String language) {
        try {
            Tesseract tesseract = new Tesseract();
            tesseract.setDatapath(LoadLibs.extractTessResources("tessdata").getAbsolutePath());
            tesseract.setLanguage(language == null || language.isBlank() ? "eng" : language);
            tesseract.setPageSegMode(3);

            String text = tesseract.doOCR(imagePath.toFile()).trim();
            return new OcrPageResult(pageNumber, text, 0, countWords(text));
        } catch (TesseractException e) {
            throw new ExtractionException("Embedded OCR failed on page " + pageNumber + ".", e);
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            throw new ExtractionException("Embedded OCR is unavailable.", e);
        }
    }

    private OcrPageResult extractWithCommand(Path imagePath, int pageNumber, String language) {
        try {
            Process process = new ProcessBuilder(
                    "tesseract",
                    imagePath.toString(),
                    "-",
                    "-l",
                    language == null || language.isBlank() ? "eng" : language,
                    "--psm",
                    "3",
                    "tsv"
            )
                    .redirectErrorStream(true)
                    .start();

            String output;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                output = reader.lines().reduce("", (left, right) -> left + right + "\n");
            }

            if (!process.waitFor(OCR_TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new ExtractionException("OCR timed out on page " + pageNumber + ".");
            }
            if (process.exitValue() != 0) {
                throw new ExtractionException("OCR failed on page " + pageNumber + ".");
            }

            return parseTsv(pageNumber, output);
        } catch (IOException e) {
            throw new ExtractionException("OCR failed on page " + pageNumber + ".", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExtractionException("OCR was interrupted on page " + pageNumber + ".", e);
        }
    }

    private OcrPageResult parseTsv(int pageNumber, String tsv) {
        if (tsv == null || tsv.isBlank()) {
            return new OcrPageResult(pageNumber, "", 0, 0);
        }

        String[] lines = tsv.split("\\R");
        if (lines.length <= 1) {
            return new OcrPageResult(pageNumber, "", 0, 0);
        }

        Map<String, StringBuilder> textByLine = new LinkedHashMap<>();
        double confidenceTotal = 0;
        int confidenceCount = 0;
        int wordCount = 0;

        for (int i = 1; i < lines.length; i++) {
            String[] columns = lines[i].split("\\t", -1);
            if (columns.length < 12 || !"5".equals(columns[0])) {
                continue;
            }

            String text = columns[11].trim();
            if (text.isBlank()) {
                continue;
            }

            String lineKey = columns[1] + "." + columns[2] + "." + columns[3] + "." + columns[4];
            StringBuilder line = textByLine.computeIfAbsent(lineKey, ignored -> new StringBuilder());
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(text);
            wordCount++;

            double confidence = parseConfidence(columns[10]);
            if (confidence >= 0) {
                confidenceTotal += confidence;
                confidenceCount++;
            }
        }

        StringBuilder text = new StringBuilder();
        for (StringBuilder line : textByLine.values()) {
            if (line.isEmpty()) {
                continue;
            }
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(line);
        }

        double averageConfidence = confidenceCount == 0 ? 0 : confidenceTotal / confidenceCount;
        return new OcrPageResult(pageNumber, text.toString(), averageConfidence, wordCount);
    }

    private double parseConfidence(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int countWords(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return text.trim().split("\\s+").length;
    }
}
