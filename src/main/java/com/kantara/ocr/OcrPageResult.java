package com.kantara.ocr;

public record OcrPageResult(
        int pageNumber,
        String text,
        double averageConfidence,
        int wordCount
) {
    public boolean hasText() {
        return text != null && !text.isBlank();
    }
}
