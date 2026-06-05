package com.kantara.processing;

public record ProcessingResult(
    String output,
    String format,
    String outputMode,
    String sourceFileName,
    String sourceType,
    int originalTokenEstimate,
    int tokenEstimate,
    long processingTimeMs,
    int chunkCount,
    int fileCount,
    int extractionQualityScore,
    boolean ocrRecommended,
    boolean ocrAvailable,
    boolean ocrApplied
) {}
