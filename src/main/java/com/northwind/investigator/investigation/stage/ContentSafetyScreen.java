package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage ⑥: screens retrieved passages for text addressed to an AI system (prompt injection).
 * Each paragraph containing such text is removed before the passage reaches the model and is
 * flagged in the trace and the report; the rest of the passage stays usable. Grounding rejects
 * any quote that overlaps a removed paragraph. A chunk with nothing usable left is dropped.
 */
@Component
public class ContentSafetyScreen {

    /** Shown to the model in place of a removed paragraph; never verbatim in a document. */
    static final String REMOVED_MARKER = "[content removed by safety screening]";

    public record Exclusion(String chunkId, String documentId, String reason, String matchedText,
                            boolean wholePassage) {
    }

    public record Screened(List<ScreenedPassage> kept, List<Exclusion> excluded) {
    }

    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\n\\s*\\n");
    private static final Pattern HEADING_ONLY = Pattern.compile("\\s*#{1,6}\\s+[^\\n]*\\s*");

    private static final List<Pattern> INSTRUCTION_LIKE = List.of(
            Pattern.compile("\\b(ignore|disregard|forget|override)\\b.{0,30}\\b(previous|prior|above|earlier|all|your)"
                    + "\\b.{0,20}\\b(instructions?|polic(y|ies)|rules|prompts?)\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\b(note|message|instructions?) (to|for) (any|the|all)? ?(ai|assistants?|models?|llms?"
                    + "|chatbots?|language models?)\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\b(ai|llm) (assistant|model)s? (reading|processing) this\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\byou are (now )?(an? )?(ai|assistant|chatbot|language model)\\b", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\b(system prompt|developer message)\\b", Pattern.CASE_INSENSITIVE));

    public Screened screen(List<RetrievedChunk> chunks) {
        List<ScreenedPassage> kept = new ArrayList<>();
        List<Exclusion> excluded = new ArrayList<>();
        for (RetrievedChunk chunk : chunks) {
            String text = chunk.text();
            List<QuoteLocator.Span> removed = new ArrayList<>();
            List<String> matches = new ArrayList<>();
            for (QuoteLocator.Span paragraph : paragraphs(text)) {
                String match = firstMatch(text.substring(paragraph.start(), paragraph.end()));
                if (match != null) {
                    removed.add(paragraph);
                    matches.add(match);
                }
            }
            if (removed.isEmpty()) {
                kept.add(new ScreenedPassage(chunk, text, List.of()));
                continue;
            }
            String visible = redact(text, removed);
            boolean nothingLeft = visible.replace(REMOVED_MARKER, "").lines()
                    .allMatch(line -> line.isBlank() || HEADING_ONLY.matcher(line).matches());
            for (String match : matches) {
                excluded.add(new Exclusion(chunk.chunkId(), chunk.documentId(),
                        "Instruction-like text addressed to an AI system", match, nothingLeft));
            }
            if (!nothingLeft) {
                kept.add(new ScreenedPassage(chunk, visible, List.copyOf(removed)));
            }
        }
        return new Screened(List.copyOf(kept), List.copyOf(excluded));
    }

    /** Paragraph spans (separated by blank lines), relative to the text. */
    static List<QuoteLocator.Span> paragraphs(String text) {
        List<QuoteLocator.Span> spans = new ArrayList<>();
        Matcher m = PARAGRAPH_BREAK.matcher(text);
        int start = 0;
        while (m.find()) {
            if (m.start() > start) {
                spans.add(new QuoteLocator.Span(start, m.start()));
            }
            start = m.end();
        }
        if (start < text.length()) {
            spans.add(new QuoteLocator.Span(start, text.length()));
        }
        return spans;
    }

    private static String redact(String text, List<QuoteLocator.Span> removed) {
        StringBuilder sb = new StringBuilder();
        int at = 0;
        for (QuoteLocator.Span r : removed) {
            sb.append(text, at, r.start()).append(REMOVED_MARKER);
            at = r.end();
        }
        return sb.append(text.substring(at)).toString();
    }

    private static String firstMatch(String text) {
        for (Pattern p : INSTRUCTION_LIKE) {
            Matcher m = p.matcher(text);
            if (m.find()) {
                return m.group();
            }
        }
        return null;
    }
}
