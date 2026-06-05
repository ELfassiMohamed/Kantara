package com.kantara.processing;

import com.kantara.exception.ExtractionException;
import com.kantara.extractor.DataExtractor;
import com.kantara.extractor.OfficeDocumentExtractor;
import com.kantara.extractor.PdfExtractor;
import com.kantara.formatter.HtmlFormatter;
import com.kantara.formatter.JsonFormatter;
import com.kantara.formatter.MarkdownFormatter;
import com.kantara.formatter.OutputFormatter;
import com.kantara.ocr.OcrOptions;

import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class ProcessingService {

    private final DataExtractor dataExtractor;
    private final OfficeDocumentExtractor officeDocumentExtractor;
    private final PdfExtractor pdfExtractor;
    private final TokenOptimizer tokenOptimizer;
    private final DocumentChunker documentChunker;
    private final Map<String, OutputFormatter> formatters;

    public ProcessingService() {
        this(new PdfExtractor());
    }

    ProcessingService(PdfExtractor pdfExtractor) {
        this.dataExtractor = new DataExtractor();
        this.officeDocumentExtractor = new OfficeDocumentExtractor();
        this.pdfExtractor = pdfExtractor;
        this.tokenOptimizer = new TokenOptimizer();
        this.documentChunker = new DocumentChunker();

        this.formatters = new HashMap<>();
        OutputFormatter json = new JsonFormatter();
        OutputFormatter md = new MarkdownFormatter();
        OutputFormatter html = new HtmlFormatter();
        this.formatters.put(json.formatName(), json);
        this.formatters.put(md.formatName(), md);
        this.formatters.put(html.formatName(), html);
    }

    public ProcessingResult process(InputStream fileStream, String fileName, String format, String verbosity) {
        return processBatch(List.of(new SourceDocument(fileName, fileStream)), format, verbosity);
    }

    public ProcessingResult processBatch(List<SourceDocument> documents, String format, String verbosity) {
        return processBatch(documents, format, verbosity, "clean", OcrOptions.defaults());
    }

    public ProcessingResult process(
            InputStream fileStream,
            String fileName,
            String format,
            String verbosity,
            String outputMode
    ) {
        return processBatch(List.of(new SourceDocument(fileName, fileStream)), format, verbosity, outputMode);
    }

    public ProcessingResult process(
            InputStream fileStream,
            String fileName,
            String format,
            String verbosity,
            String outputMode,
            OcrOptions ocrOptions
    ) {
        return processBatch(List.of(new SourceDocument(fileName, fileStream)), format, verbosity, outputMode, ocrOptions);
    }

    public ProcessingResult processBatch(
            List<SourceDocument> documents,
            String format,
            String verbosity,
            String outputMode
    ) {
        return processBatch(documents, format, verbosity, outputMode, OcrOptions.defaults());
    }

    public ProcessingResult processBatch(
            List<SourceDocument> documents,
            String format,
            String verbosity,
            String outputMode,
            OcrOptions ocrOptions
    ) {
        if (documents == null || documents.isEmpty()) {
            throw new ExtractionException("No files uploaded.");
        }

        long start = System.currentTimeMillis();
        OutputFormatter formatter = formatterFor(format);
        String mode = normalizeOutputMode(outputMode);
        if ("compact".equals(mode) && !"json".equals(formatter.formatName())) {
            mode = "llm";
        }
        List<Map<String, Object>> processedDocuments = new ArrayList<>();
        List<Map<String, Object>> errors = new ArrayList<>();
        List<Map<String, Object>> chunkBlocks = new ArrayList<>();

        for (SourceDocument document : documents) {
            try {
                Map<String, Object> processed = processDocument(document, verbosity, ocrOptions);
                processedDocuments.add(processed);
                chunkBlocks.addAll(blocksForChunking(processed));
            } catch (RuntimeException e) {
                errors.add(errorMap(document.fileName(), e));
            }
        }

        if (processedDocuments.isEmpty()) {
            throw new ExtractionException("Failed to process uploaded files.");
        }

        List<Map<String, Object>> chunks = documentChunker.chunk(chunkBlocks);
        Map<String, Object> smartExtraction = smartExtractionSummary(processedDocuments, chunks);
        Map<String, Object> data = rootData(processedDocuments, errors, chunks, verbosity, smartExtraction);
        data = shapeForOutputMode(data, processedDocuments, errors, chunks, smartExtraction, mode);
        String sourceType = processedDocuments.size() == 1
                ? asString(processedDocuments.get(0).get("source_type"))
                : "batch";

        String formatted = formatter.format(data, sourceType);
        String optimized = tokenOptimizer.optimize(formatted);
        int originalTokenEstimate = estimateTokens(formatted);
        int tokenEstimate = estimateTokens(optimized);
        long duration = System.currentTimeMillis() - start;

        return new ProcessingResult(
                optimized,
                formatter.formatName(),
                mode,
                resultName(processedDocuments, errors),
                sourceType,
                originalTokenEstimate,
                tokenEstimate,
                duration,
                chunks.size(),
                processedDocuments.size(),
                intValue(smartExtraction.get("quality_score")),
                Boolean.TRUE.equals(smartExtraction.get("ocr_recommended")),
                Boolean.TRUE.equals(smartExtraction.get("ocr_available")),
                Boolean.TRUE.equals(smartExtraction.get("ocr_applied"))
        );
    }

    private Map<String, Object> processDocument(SourceDocument sourceDocument, String verbosity, OcrOptions ocrOptions) {
        String fileName = sourceDocument.fileName();
        String lowerName = fileName.toLowerCase();
        String sourceType;
        Map<String, Object> extracted;

        if (lowerName.endsWith(".pdf")) {
            sourceType = "pdf";
            extracted = pdfExtractor.extract(sourceDocument.stream(), fileName, ocrOptions);
        } else if (lowerName.endsWith(".docx") || lowerName.endsWith(".pptx")) {
            sourceType = lowerName.endsWith(".docx") ? "docx" : "pptx";
            extracted = officeDocumentExtractor.extractDocument(sourceDocument.stream(), fileName);
        } else if (lowerName.endsWith(".csv")) {
            sourceType = "csv";
            extracted = dataExtractor.extractDocument(sourceDocument.stream(), fileName);
        } else {
            throw new ExtractionException("Unsupported file type: " + fileName);
        }

        Map<String, Object> document = new LinkedHashMap<>();
        document.put("filename", fileName);
        document.put("source_type", sourceType);
        document.putAll(extracted);
        document.put("extraction_profile", extractionProfile(document));
        pruneByVerbosity(document, verbosity);
        return document;
    }

    private Map<String, Object> rootData(
            List<Map<String, Object>> documents,
            List<Map<String, Object>> errors,
            List<Map<String, Object>> chunks,
            String verbosity,
            Map<String, Object> smartExtraction
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema_version", "1.0");
        Map<String, Object> processingMetadata = Map.of(
                "file_count", documents.size(),
                "chunk_count", chunks.size(),
                "generated_at", Instant.now().toString()
        );

        if (documents.size() == 1) {
            data.putAll(documents.get(0));
        } else {
            data.put("documents", documents);
        }

        data.put("processing_metadata", processingMetadata);
        data.put("smart_extraction", smartExtraction);
        data.put("chunks", chunks);
        if (!errors.isEmpty()) {
            data.put("errors", errors);
        }
        if ("minimal".equalsIgnoreCase(verbosity)) {
            data.remove("pages");
        }
        return data;
    }

    private Map<String, Object> shapeForOutputMode(
            Map<String, Object> fullData,
            List<Map<String, Object>> documents,
            List<Map<String, Object>> errors,
            List<Map<String, Object>> chunks,
            Map<String, Object> smartExtraction,
            String outputMode
    ) {
        if ("full".equals(outputMode)) {
            return fullData;
        }

        if ("clean".equals(outputMode)) {
            return cleanData(documents, errors);
        }

        if ("compact".equals(outputMode)) {
            return compactData(documents, errors, chunks, smartExtraction);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema_version", "1.0");
        data.put("output_mode", "llm");
        data.put("smart_extraction", smartExtraction);
        data.put("sources", sourceSummaries(documents));
        data.put("chunks", chunks);
        if (!errors.isEmpty()) {
            data.put("errors", errors);
        }
        return data;
    }

    private Map<String, Object> cleanData(
            List<Map<String, Object>> documents,
            List<Map<String, Object>> errors
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schema_version", "1.0");
        data.put("output_mode", "clean");
        if (documents.size() == 1) {
            data.putAll(cleanDocument(documents.get(0)));
        } else {
            List<Map<String, Object>> cleanDocuments = new ArrayList<>();
            for (Map<String, Object> document : documents) {
                cleanDocuments.add(cleanDocument(document));
            }
            data.put("documents", cleanDocuments);
        }
        if (!errors.isEmpty()) {
            data.put("errors", errors);
        }
        return data;
    }

    private Map<String, Object> cleanDocument(Map<String, Object> document) {
        Map<String, Object> clean = new LinkedHashMap<>();
        putIfPresent(clean, "filename", document.get("filename"));
        putIfPresent(clean, "source_type", document.get("source_type"));
        putIfPresent(clean, "sections", document.get("sections"));
        putIfPresent(clean, "tables", document.get("tables"));
        if (!clean.containsKey("sections") && !clean.containsKey("tables")) {
            putIfPresent(clean, "pages", document.get("pages"));
        }
        return clean;
    }

    private void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof List<?> list && list.isEmpty()) {
            return;
        }
        target.put(key, value);
    }

    private Map<String, Object> compactData(
            List<Map<String, Object>> documents,
            List<Map<String, Object>> errors,
            List<Map<String, Object>> chunks,
            Map<String, Object> smartExtraction
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("_compact_json", true);
        data.put("v", "1.0");
        data.put("mode", "compact");
        data.put("q", intValue(smartExtraction.get("quality_score")));
        data.put("ocr", Boolean.TRUE.equals(smartExtraction.get("ocr_recommended")));
        data.put("src", sourceSummaries(documents));
        data.put("c", compactChunks(chunks));
        if (!errors.isEmpty()) {
            data.put("err", errors);
        }
        return data;
    }

    private List<Map<String, Object>> compactChunks(List<Map<String, Object>> chunks) {
        List<Map<String, Object>> compact = new ArrayList<>();
        for (Map<String, Object> chunk : chunks) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", chunk.get("id"));
            item.put("i", chunk.get("index"));
            item.put("t", chunk.get("token_estimate"));
            item.put("s", chunk.get("sources"));
            item.put("x", chunk.get("text"));
            compact.add(item);
        }
        return compact;
    }

    private List<Map<String, Object>> sourceSummaries(List<Map<String, Object>> documents) {
        List<Map<String, Object>> summaries = new ArrayList<>();
        for (Map<String, Object> document : documents) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("filename", document.get("filename"));
            summary.put("source_type", document.get("source_type"));
            summary.put("extraction_profile", document.get("extraction_profile"));
            summaries.add(summary);
        }
        return summaries;
    }

    private Map<String, Object> smartExtractionSummary(
            List<Map<String, Object>> documents,
            List<Map<String, Object>> chunks
    ) {
        int totalScore = 0;
        int ocrRecommendedCount = 0;
        int emptyPages = 0;
        int scannedPages = 0;
        int textTokens = 0;
        int tableCount = 0;
        int sectionCount = 0;
        int ocrAppliedCount = 0;
        int ocrAvailableCount = 0;

        for (Map<String, Object> document : documents) {
            Object profileValue = document.get("extraction_profile");
            if (!(profileValue instanceof Map<?, ?> profile)) {
                continue;
            }
            totalScore += intValue(profile.get("quality_score"));
            if (Boolean.TRUE.equals(profile.get("ocr_recommended"))) {
                ocrRecommendedCount++;
            }
            emptyPages += intValue(profile.get("empty_page_count"));
            scannedPages += intValue(profile.get("scanned_page_count"));
            textTokens += intValue(profile.get("text_token_estimate"));
            tableCount += intValue(profile.get("table_count"));
            sectionCount += intValue(profile.get("section_count"));
            if (Boolean.TRUE.equals(profile.get("ocr_applied"))) {
                ocrAppliedCount++;
            }
            if (Boolean.TRUE.equals(profile.get("ocr_available"))) {
                ocrAvailableCount++;
            }
        }

        int quality = documents.isEmpty() ? 0 : Math.round((float) totalScore / documents.size());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("quality_score", quality);
        summary.put("ocr_recommended", ocrRecommendedCount > 0);
        summary.put("ocr_recommended_files", ocrRecommendedCount);
        summary.put("scanned_page_count", scannedPages);
        summary.put("empty_page_count", emptyPages);
        summary.put("text_token_estimate", textTokens);
        summary.put("section_count", sectionCount);
        summary.put("table_count", tableCount);
        summary.put("chunk_count", chunks.size());
        summary.put("ocr_available", ocrAvailableCount > 0);
        summary.put("ocr_applied", ocrAppliedCount > 0);
        summary.put("ocr_applied_files", ocrAppliedCount);
        return summary;
    }

    private Map<String, Object> extractionProfile(Map<String, Object> document) {
        String sourceType = asString(document.get("source_type"));
        List<Map<String, Object>> pages = listOfMaps(document.get("pages"));
        List<Map<String, Object>> sections = listOfMaps(document.get("sections"));
        List<Map<String, Object>> tables = listOfMaps(document.get("tables"));
        Map<String, Object> ocrMetadata = mapValue(document.get("ocr_metadata"));
        int textTokens = estimateDocumentTextTokens(document, pages, sections, tables);
        int emptyPageCount = countEmptyPages(pages);
        int scannedPageCount = countLikelyScannedPages(pages);
        boolean ocrApplied = Boolean.TRUE.equals(ocrMetadata.get("ocr_applied"));
        boolean ocrRecommended = "pdf".equals(sourceType)
                && !pages.isEmpty()
                && !ocrApplied
                && (textTokens < Math.max(12, pages.size() * 8) || scannedPageCount > 0);
        int qualityScore = qualityScore(sourceType, pages, sections, tables, textTokens, emptyPageCount, ocrRecommended);

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("quality_score", qualityScore);
        profile.put("ocr_recommended", ocrRecommended);
        profile.put("scanned_page_count", scannedPageCount);
        profile.put("empty_page_count", emptyPageCount);
        profile.put("text_token_estimate", textTokens);
        profile.put("section_count", sections.size());
        profile.put("table_count", tables.size());
        profile.put("ocr_available", Boolean.TRUE.equals(ocrMetadata.get("ocr_available")));
        profile.put("ocr_applied", ocrApplied);
        profile.put("ocr_page_count", intValue(ocrMetadata.get("ocr_page_count")));
        return profile;
    }

    private int qualityScore(
            String sourceType,
            List<Map<String, Object>> pages,
            List<Map<String, Object>> sections,
            List<Map<String, Object>> tables,
            int textTokens,
            int emptyPageCount,
            boolean ocrRecommended
    ) {
        int score = 35;
        if (textTokens > 0) {
            score += 25;
        }
        if (!sections.isEmpty() || "csv".equals(sourceType)) {
            score += 15;
        }
        if (!tables.isEmpty()) {
            score += 10;
        }
        if (!pages.isEmpty() && emptyPageCount == 0) {
            score += 10;
        }
        if ("docx".equals(sourceType) || "pptx".equals(sourceType) || "csv".equals(sourceType)) {
            score += 10;
        }
        if (ocrRecommended) {
            score -= 25;
        }
        score -= Math.min(20, emptyPageCount * 5);
        return Math.max(0, Math.min(100, score));
    }

    private void pruneByVerbosity(Map<String, Object> document, String verbosity) {
        if ("verbose".equalsIgnoreCase(verbosity)) {
            return;
        }

        document.remove("raw_text");
        document.remove("ocr_metadata");
        if ("minimal".equalsIgnoreCase(verbosity)) {
            document.remove("pages");
            document.remove("metadata");
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> blocksForChunking(Map<String, Object> document) {
        List<Map<String, Object>> blocks = new ArrayList<>();
        String filename = asString(document.get("filename"));

        Object sectionsValue = document.get("sections");
        if (sectionsValue instanceof List<?> sections) {
            for (Object sectionValue : sections) {
                if (sectionValue instanceof Map<?, ?> section) {
                    String title = asString(section.get("title"));
                    String text = asString(section.get("text"));
                    String page = asString(section.get("page_start"));
                    addBlock(blocks, filename + (page.isBlank() ? "" : " p" + page), title, text);
                }
            }
        }

        Object tablesValue = document.get("tables");
        if (tablesValue instanceof List<?> tables) {
            for (Object tableValue : tables) {
                if (tableValue instanceof Map<?, ?> table) {
                    blocks.add(tableBlock(filename, (Map<String, Object>) table));
                }
            }
        }

        Object pagesValue = document.get("pages");
        if (blocks.isEmpty() && pagesValue instanceof List<?> pages) {
            for (Object pageValue : pages) {
                if (pageValue instanceof Map<?, ?> page) {
                    addBlock(blocks, filename + " p" + asString(page.get("page_number")), "", asString(page.get("text")));
                }
            }
        }

        return blocks;
    }

    private void addBlock(List<Map<String, Object>> blocks, String source, String title, String text) {
        if (text == null || text.isBlank()) {
            return;
        }

        Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", source);
        block.put("text", title == null || title.isBlank() ? text : title + "\n" + text);
        blocks.add(block);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> tableBlock(String filename, Map<String, Object> table) {
        String name = asString(table.get("name"));
        StringBuilder text = new StringBuilder();
        text.append(name.isBlank() ? "Table" : name).append("\n");

        Object rows = table.get("data");
        if (rows instanceof List<?> dataRows) {
            for (Object rowValue : dataRows) {
                if (rowValue instanceof Map<?, ?> row) {
                    Object values = row.get("values");
                    text.append("Row ").append(asString(row.get("row_number"))).append(": ");
                    if (values instanceof Map<?, ?> valueMap) {
                        List<String> cells = new ArrayList<>();
                        for (Map.Entry<?, ?> entry : valueMap.entrySet()) {
                            cells.add(entry.getKey() + "=" + entry.getValue());
                        }
                        text.append(String.join("; ", cells));
                    }
                    text.append('\n');
                }
            }
        } else if (table.get("rows") instanceof List<?> pdfRows) {
            for (Object row : pdfRows) {
                text.append(row).append('\n');
            }
        }

        Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", filename + " " + name);
        block.put("text", text.toString());
        return block;
    }

    private OutputFormatter formatterFor(String format) {
        if (format == null || format.isBlank()) {
            return formatters.get("json");
        }
        OutputFormatter formatter = formatters.get(format.toLowerCase());
        return formatter == null ? formatters.get("json") : formatter;
    }

    private String normalizeOutputMode(String outputMode) {
        if (outputMode == null || outputMode.isBlank()) {
            return "clean";
        }
        String normalized = outputMode.toLowerCase();
        return switch (normalized) {
            case "full", "llm", "compact", "clean" -> normalized;
            default -> "clean";
        };
    }

    private Map<String, Object> errorMap(String fileName, RuntimeException e) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("filename", fileName);
        error.put("error", e.getMessage());
        return error;
    }

    private String resultName(List<Map<String, Object>> documents, List<Map<String, Object>> errors) {
        if (documents.size() == 1 && errors.isEmpty()) {
            return asString(documents.get(0).get("filename"));
        }
        return documents.size() + " file" + (documents.size() == 1 ? "" : "s");
    }

    private int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return Math.max(1, text.length() / 4);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOfMaps(Object value) {
        if (value instanceof List<?>) {
            return (List<Map<String, Object>>) value;
        }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapValue(Object value) {
        if (value instanceof Map<?, ?>) {
            return (Map<String, Object>) value;
        }
        return Map.of();
    }

    private int estimateDocumentTextTokens(
            Map<String, Object> document,
            List<Map<String, Object>> pages,
            List<Map<String, Object>> sections,
            List<Map<String, Object>> tables
    ) {
        String rawText = asString(document.get("raw_text"));
        if (!rawText.isBlank()) {
            return estimateTokens(rawText);
        }

        int total = 0;
        for (Map<String, Object> section : sections) {
            total += intValue(section.get("token_estimate"));
        }
        if (total > 0) {
            return total;
        }

        for (Map<String, Object> page : pages) {
            total += intValue(page.get("token_estimate"));
        }
        if (total > 0) {
            return total;
        }

        for (Map<String, Object> table : tables) {
            total += estimateTokens(table.toString());
        }
        return total;
    }

    private int countEmptyPages(List<Map<String, Object>> pages) {
        int count = 0;
        for (Map<String, Object> page : pages) {
            if (asString(page.get("text")).isBlank()) {
                count++;
            }
        }
        return count;
    }

    private int countLikelyScannedPages(List<Map<String, Object>> pages) {
        int count = 0;
        for (Map<String, Object> page : pages) {
            if (intValue(page.get("token_estimate")) < 8) {
                count++;
            }
        }
        return count;
    }

    private int intValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? 0 : Integer.parseInt(value.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String asString(Object value) {
        return value == null ? "" : value.toString();
    }

    public record SourceDocument(String fileName, InputStream stream) {
    }
}
