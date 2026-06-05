package com.kantara.ocr;

import java.util.Locale;

public record OcrOptions(String mode, String language) {
    public static OcrOptions defaults() {
        return new OcrOptions("auto", "eng");
    }

    public static OcrOptions disabled() {
        return new OcrOptions("off", "eng");
    }

    public OcrOptions {
        mode = normalizeMode(mode);
        language = language == null || language.isBlank() ? "eng" : language.trim();
    }

    public boolean enabled() {
        return !"off".equals(mode);
    }

    public boolean force() {
        return "force".equals(mode);
    }

    private static String normalizeMode(String value) {
        if (value == null || value.isBlank()) {
            return "auto";
        }
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "auto", "off", "force" -> value.toLowerCase(Locale.ROOT);
            default -> "auto";
        };
    }
}
