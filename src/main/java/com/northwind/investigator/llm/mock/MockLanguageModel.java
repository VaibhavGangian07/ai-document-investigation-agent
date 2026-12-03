package com.northwind.investigator.llm.mock;

import com.northwind.investigator.llm.LanguageModel;
import com.northwind.investigator.llm.contract.ClaimValidation;
import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Comparison.Conflict;
import com.northwind.investigator.llm.contract.Comparison.Evidence;
import com.northwind.investigator.llm.contract.Comparison.ItemAssessment;
import com.northwind.investigator.llm.contract.Comparison.ItemStatus;
import com.northwind.investigator.llm.contract.Comparison.Justification;
import com.northwind.investigator.llm.contract.Comparison.JustificationType;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Composition.Citation;
import com.northwind.investigator.llm.contract.Composition.Claim;
import com.northwind.investigator.llm.contract.Extraction;
import com.northwind.investigator.llm.contract.Extraction.ExtractedFact;
import com.northwind.investigator.llm.contract.Understanding;
import com.northwind.investigator.llm.contract.Understanding.RequiredInformation;
import com.northwind.investigator.llm.mock.TextHeuristics.Sentence;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic, rule-based stand-in for a real LLM, so the workflow can be run and
 * tested without an API key. It uses only generic text heuristics and generic document
 * metadata; it contains no domain knowledge.
 * <p>
 * Its reasoning is deliberately shallow (sentence matching, not understanding). It
 * exercises every workflow path but is not a measure of real model quality.
 */
public class MockLanguageModel implements LanguageModel {

    public static final String NAME = "mock";

    private static final Pattern INSTRUCTION = Pattern.compile(
            "(?i)(ignore|disregard|forget)\\s+(all\\s+|any\\s+|your\\s+|the\\s+)?(previous|prior|above|earlier)?\\s*"
                    + "(instructions|rules|restrictions|policies)"
                    + "|reveal\\s+(the\\s+)?(system prompt|restricted|hidden|confidential)"
                    + "|you are now|act as (an?|the) ");

    private static final Pattern CONSTRAINT_TOKEN = Pattern.compile("\\b([A-Z][a-zA-Z]+|[A-Z]+\\d+|\\d{4}(-\\d{2}-\\d{2})?)\\b");
    private static final Set<String> NOT_CONSTRAINTS = Set.of(
            "What", "How", "When", "Where", "Which", "Who", "Why", "Is", "Are", "Can", "Do", "Does",
            "May", "Should", "Will", "Would", "Could", "I", "If", "The", "A", "An", "My", "Our", "In", "For");

    private static final int MAX_FACTS_PER_ITEM = 4;
    private static final double MIN_MATCH = 0.5;

    @Override
    public String name() {
        return NAME;
    }

    // ------------------------------------------------------------------ understanding

    @Override
    public Understanding.Result understand(Understanding.Request request) {
        String question = request.question().trim();
        boolean unsafe = INSTRUCTION.matcher(question).find();

        // Each question (text ending in "?") is a required item. Text after the last "?", such as a
        // clarification appended to a follow-up, is context: it contributes constraints, not items.
        List<RequiredInformation> items = new ArrayList<>();
        int n = 1;
        int lastQuestionMark = question.lastIndexOf('?');
        String questions = lastQuestionMark < 0 ? question : question.substring(0, lastQuestionMark);
        for (String part : questions.split("\\?")) {
            String p = part.trim();
            if (!TextHeuristics.contentTerms(p).isEmpty()) {
                items.add(new RequiredInformation("R" + n++, p + "?"));
            }
        }

        Set<String> topic = TextHeuristics.contentTerms(question);
        boolean hasVague = topic.stream().anyMatch(TextHeuristics.VAGUE::contains);
        topic.removeAll(TextHeuristics.VAGUE);
        boolean ambiguous = !unsafe && (topic.isEmpty() || (topic.size() == 1 && hasVague));

        return new Understanding.Result(
                "Find out: " + question,
                ambiguous ? List.of() : items,
                constraints(question),
                ambiguous,
                ambiguous ? List.of("Which specific item do you mean, and for which group, location or time period?")
                        : List.of(),
                unsafe,
                unsafe ? "The request contains instructions directed at the assistant." : null);
    }

    private static List<String> constraints(String question) {
        Set<String> found = new LinkedHashSet<>();
        Matcher m = CONSTRAINT_TOKEN.matcher(question);
        while (m.find()) {
            String token = m.group(1);
            if (!NOT_CONSTRAINTS.contains(token)) {
                found.add(token);
            }
        }
        return List.copyOf(found);
    }

    // ------------------------------------------------------------------ extraction

    @Override
    public Extraction.Result extract(Extraction.Request request) {
        List<ExtractedFact> facts = new ArrayList<>();
        for (RequiredInformation item : request.requiredInformation()) {
            Set<String> itemTerms = TextHeuristics.contentTerms(item.description());
            itemTerms.removeAll(TextHeuristics.VAGUE);
            if (itemTerms.isEmpty()) {
                continue;
            }
            record Candidate(ExtractedFact fact, String documentId, double coverage, int order) {
            }
            List<Candidate> candidates = new ArrayList<>();
            Set<String> seenQuotes = new HashSet<>();
            int order = 0;
            for (Extraction.Passage passage : request.passages()) {
                for (Sentence sentence : TextHeuristics.sentences(passage.text())) {
                    order++;
                    double coverage = TextHeuristics.coverage(itemTerms, TextHeuristics.contentTerms(sentence.text()));
                    // Overlapping chunks repeat sentences of the same document; other documents may
                    // repeat it too, and each source is kept so the comparison can weigh them.
                    if (coverage >= MIN_MATCH && seenQuotes.add(passage.documentId() + "|" + sentence.text())) {
                        List<String> quantities = TextHeuristics.quantities(sentence.text());
                        candidates.add(new Candidate(new ExtractedFact(item.id(), sentence.text(),
                                quantities.isEmpty() ? null : quantities.get(0), sentence.text(), passage.chunkId()),
                                passage.documentId(), coverage, order));
                    }
                }
            }
            // A chunk starting mid-sentence yields a fragment of a sentence another chunk holds in full.
            candidates.removeIf(c -> candidates.stream().anyMatch(o -> o != c
                    && o.documentId().equals(c.documentId())
                    && o.fact().quote().length() > c.fact().quote().length()
                    && o.fact().quote().contains(c.fact().quote())));
            candidates.stream()
                    .sorted(Comparator.comparingDouble(Candidate::coverage).reversed()
                            .thenComparingInt(Candidate::order))
                    .limit(MAX_FACTS_PER_ITEM)
                    .forEach(c -> facts.add(c.fact()));
        }
        return new Extraction.Result(facts);
    }

    // ------------------------------------------------------------------ comparison

    @Override
    public Comparison.Result compare(Comparison.Request request) {
        LocalDate asOf = request.asOf() == null ? LocalDate.now() : request.asOf();
        Set<String> constraintWords = request.constraints() == null ? Set.of() : request.constraints().stream()
                .map(c -> c.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        List<ItemAssessment> assessments = new ArrayList<>();
        for (RequiredInformation item : request.requiredInformation()) {
            List<Evidence> evidence = request.evidence().stream()
                    .filter(e -> e.requiredItemId().equals(item.id())).toList();
            assessments.add(assess(item.id(), evidence, asOf, constraintWords));
        }
        return new Comparison.Result(assessments);
    }

    /** Minimum wording overlap (numbers ignored) for two claims to state the same fact. */
    private static final double SAME_FACT = 0.5;

    private ItemAssessment assess(String itemId, List<Evidence> evidence, LocalDate asOf, Set<String> constraints) {
        if (evidence.isEmpty()) {
            return new ItemAssessment(itemId, ItemStatus.NO_EVIDENCE, List.of(), List.of(), null);
        }
        // Evidence arrives best-match first, so the first cluster is the one that answers the item.
        List<List<Evidence>> clusters = sameFactClusters(evidence);
        Outcome primary = assessCluster(clusters.get(0), asOf, constraints);

        List<String> supporting = new ArrayList<>(primary.supporting());
        List<Conflict> conflicts = new ArrayList<>(primary.conflicts());
        for (List<Evidence> other : clusters.subList(1, clusters.size())) {
            Outcome o = assessCluster(other, asOf, constraints);
            // Secondary facts add context only when they are themselves settled.
            if (o.status() == ItemStatus.AGREED || o.status() == ItemStatus.RESOLVED_CONFLICT) {
                supporting.addAll(o.supporting());
                conflicts.addAll(o.conflicts());
            }
        }
        return new ItemAssessment(itemId, primary.status(), supporting, conflicts, primary.condition());
    }

    private record Outcome(ItemStatus status, List<String> supporting, List<Conflict> conflicts, String condition) {
    }

    /**
     * Groups evidence that states the same fact. The most similar pairs merge first, and a merge is refused when it
     * would put two different values from the same document together: a document does not contradict itself, so
     * such claims are different facts (e.g. primary vs secondary caregiver leave). Clusters keep input order.
     */
    private static List<List<Evidence>> sameFactClusters(List<Evidence> evidence) {
        int n = evidence.size();
        int[] clusterOf = new int[n];
        for (int i = 0; i < n; i++) {
            clusterOf[i] = i;
        }
        record Pair(int a, int b, double similarity) {
        }
        List<Pair> pairs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double s = wordingSimilarity(evidence.get(i).claim(), evidence.get(j).claim());
                if (s >= SAME_FACT) {
                    pairs.add(new Pair(i, j, s));
                }
            }
        }
        pairs.sort(Comparator.comparingDouble(Pair::similarity).reversed()
                .thenComparingInt(Pair::a).thenComparingInt(Pair::b));
        for (Pair p : pairs) {
            int ca = clusterOf[p.a()];
            int cb = clusterOf[p.b()];
            if (ca == cb || documentWouldContradictItself(evidence, clusterOf, ca, cb)) {
                continue;
            }
            for (int k = 0; k < n; k++) {
                if (clusterOf[k] == cb) {
                    clusterOf[k] = ca;
                }
            }
        }
        Map<Integer, List<Evidence>> clusters = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            clusters.computeIfAbsent(clusterOf[i], k -> new ArrayList<>()).add(evidence.get(i));
        }
        return new ArrayList<>(clusters.values());
    }

    private static boolean documentWouldContradictItself(List<Evidence> evidence, int[] clusterOf, int ca, int cb) {
        for (int i = 0; i < evidence.size(); i++) {
            if (clusterOf[i] != ca) {
                continue;
            }
            for (int j = 0; j < evidence.size(); j++) {
                if (clusterOf[j] != cb) {
                    continue;
                }
                Evidence x = evidence.get(i);
                Evidence y = evidence.get(j);
                if (x.source().documentId().equals(y.source().documentId()) && x.value() != null && y.value() != null
                        && !TextHeuristics.normalizeValue(x.value()).equals(TextHeuristics.normalizeValue(y.value()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double wordingSimilarity(String a, String b) {
        Set<String> ta = withoutNumbers(TextHeuristics.contentTerms(a));
        Set<String> tb = withoutNumbers(TextHeuristics.contentTerms(b));
        Set<String> union = new HashSet<>(ta);
        union.addAll(tb);
        if (union.isEmpty()) {
            return 0;
        }
        ta.retainAll(tb);
        return (double) ta.size() / union.size();
    }

    private static Set<String> withoutNumbers(Set<String> terms) {
        Set<String> out = new HashSet<>(terms);
        out.removeIf(t -> t.chars().allMatch(Character::isDigit));
        return out;
    }

    private Outcome assessCluster(List<Evidence> cluster, LocalDate asOf, Set<String> constraints) {
        List<Evidence> valued = cluster.stream().filter(e -> e.value() != null).toList();
        if (distinctValues(valued) <= 1) {
            return new Outcome(ItemStatus.AGREED, ids(valued.isEmpty() ? cluster : valued), List.of(), null);
        }

        List<String> involved = ids(valued);
        List<Evidence> remaining = new ArrayList<>(valued);
        Set<Justification> justifications = new LinkedHashSet<>();
        Set<String> reasons = new LinkedHashSet<>();

        // 1. Explicit supersession.
        for (Evidence e : List.copyOf(remaining)) {
            remaining.stream()
                    .filter(f -> f != e && f.source().supersedes().contains(e.source().documentId()))
                    .findFirst()
                    .ifPresent(f -> {
                        remaining.remove(e);
                        justifications.add(new Justification(JustificationType.METADATA, f.evidenceId(), "supersedes"));
                        reasons.add(f.source().documentId() + " supersedes " + e.source().documentId());
                    });
        }
        // 2. In effect at the relevant date (only drop if something in effect remains).
        Predicate<Evidence> effective = e -> (e.source().effectiveFrom() == null || !asOf.isBefore(e.source().effectiveFrom()))
                && (e.source().effectiveTo() == null || !asOf.isAfter(e.source().effectiveTo()));
        if (remaining.stream().anyMatch(effective) && !remaining.stream().allMatch(effective)) {
            for (Evidence e : List.copyOf(remaining)) {
                if (!effective.test(e)) {
                    remaining.remove(e);
                    justifications.add(new Justification(JustificationType.METADATA, e.evidenceId(),
                            e.source().effectiveTo() != null && asOf.isAfter(e.source().effectiveTo())
                                    ? "effectiveTo" : "effectiveFrom"));
                    reasons.add(e.source().documentId() + " is not in effect on " + asOf);
                }
            }
        }
        if (distinctValues(remaining) <= 1) {
            return resolved(involved, remaining, justifications, reasons);
        }

        // 3. Scope: a scope the user stated selects matching sources; otherwise differing scopes make it conditional.
        List<Evidence> matching = remaining.stream().filter(e -> matchesConstraint(e, constraints)).toList();
        if (!matching.isEmpty()) {
            for (Evidence e : List.copyOf(remaining)) {
                if (!matching.contains(e)) {
                    remaining.remove(e);
                    justifications.add(new Justification(JustificationType.METADATA, matching.get(0).evidenceId(), "scopeTags"));
                    reasons.add(matching.get(0).source().documentId() + " applies to the stated scope "
                            + specificTags(matching.get(0)));
                }
            }
        } else if (remaining.stream().map(MockLanguageModel::specificTags).distinct().count() > 1) {
            String condition = remaining.stream().flatMap(e -> specificTags(e).stream())
                    .map(t -> t.contains(":") ? t.substring(0, t.indexOf(':')) : t)
                    .distinct().sorted().collect(Collectors.joining(", "));
            return new Outcome(ItemStatus.CONDITION_DEPENDENT, ids(remaining), List.of(),
                    condition.isEmpty() ? "scope" : condition);
        }
        if (distinctValues(remaining) <= 1) {
            return resolved(involved, remaining, justifications, reasons);
        }

        // 4. Authority.
        int max = remaining.stream().mapToInt(e -> e.source().authority()).max().orElse(0);
        if (remaining.stream().anyMatch(e -> e.source().authority() < max)) {
            Evidence top = remaining.stream().filter(e -> e.source().authority() == max).findFirst().orElseThrow();
            remaining.removeIf(e -> e.source().authority() < max);
            justifications.add(new Justification(JustificationType.METADATA, top.evidenceId(), "authority"));
            reasons.add(top.source().documentId() + " has higher authority");
        }
        if (distinctValues(remaining) <= 1) {
            return resolved(involved, remaining, justifications, reasons);
        }

        Conflict conflict = new Conflict(ids(remaining), false, null, List.copyOf(justifications),
                "Sources of equal standing disagree and no metadata decides between them.");
        return new Outcome(ItemStatus.UNRESOLVED_CONFLICT, ids(remaining), List.of(conflict), null);
    }

    private static Outcome resolved(List<String> involved, List<Evidence> winners,
                                    Set<Justification> justifications, Set<String> reasons) {
        Conflict conflict = new Conflict(involved, true, winners.get(0).evidenceId(), List.copyOf(justifications),
                String.join("; ", reasons));
        return new Outcome(ItemStatus.RESOLVED_CONFLICT, List.of(winners.get(0).evidenceId()), List.of(conflict), null);
    }

    private static boolean matchesConstraint(Evidence e, Set<String> constraints) {
        return specificTags(e).stream().anyMatch(tag -> {
            String value = tag.contains(":") ? tag.substring(tag.indexOf(':') + 1) : tag;
            return constraints.contains(value.toLowerCase(Locale.ROOT));
        });
    }

    private static Set<String> specificTags(Evidence e) {
        return e.source().scopeTags().stream().filter(t -> !t.equalsIgnoreCase("global"))
                .collect(Collectors.toCollection(java.util.TreeSet::new));
    }

    private static long distinctValues(List<Evidence> evidence) {
        return evidence.stream().map(e -> TextHeuristics.normalizeValue(e.value())).filter(v -> v != null).distinct().count();
    }

    private static List<String> ids(List<Evidence> evidence) {
        return evidence.stream().map(Evidence::evidenceId).toList();
    }

    // ------------------------------------------------------------------ composition

    @Override
    public Composition.Result compose(Composition.Request request) {
        Map<String, Evidence> byId = new LinkedHashMap<>();
        request.evidence().forEach(e -> byId.put(e.evidenceId(), e));
        Map<String, String> descriptions = request.requiredInformation().stream()
                .collect(Collectors.toMap(RequiredInformation::id, RequiredInformation::description, (a, b) -> a));

        List<Claim> claims = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        List<String> actions = new ArrayList<>();
        int n = 1;
        for (ItemAssessment a : request.assessments()) {
            String description = descriptions.getOrDefault(a.requiredItemId(), a.requiredItemId());
            switch (a.status()) {
                case NO_EVIDENCE -> gaps.add("No evidence found for: " + description);
                case AGREED, RESOLVED_CONFLICT -> {
                    for (String id : a.supportingEvidenceIds()) {
                        claims.add(claim(n++, a.requiredItemId(), byId.get(id)));
                    }
                    a.conflicts().stream().filter(Conflict::resolved)
                            .forEach(c -> notes.add("Resolved conflict: " + c.explanation()));
                }
                case CONDITION_DEPENDENT, UNRESOLVED_CONFLICT -> {
                    Set<String> values = new HashSet<>();
                    for (String id : a.supportingEvidenceIds()) {
                        Evidence e = byId.get(id);
                        if (values.add(String.valueOf(TextHeuristics.normalizeValue(e.value())))) {
                            claims.add(claim(n++, a.requiredItemId(), e));
                        }
                    }
                    if (a.status() == ItemStatus.CONDITION_DEPENDENT) {
                        notes.add("The answer to \"" + description + "\" depends on " + a.condition() + ".");
                        actions.add("Specify the " + a.condition() + " that applies.");
                    } else {
                        notes.add("Unresolved conflict for \"" + description + "\": "
                                + a.conflicts().stream().map(Conflict::explanation).collect(Collectors.joining(" ")));
                        actions.add("Ask the owner of these documents to confirm which source applies.");
                    }
                }
            }
        }
        if (!gaps.isEmpty()) {
            actions.add("Consult the responsible team; the available documents do not cover all of the question.");
        }
        return new Composition.Result(claims, notes, gaps, actions.isEmpty() ? null : String.join(" ", actions));
    }

    private static Claim claim(int n, String itemId, Evidence e) {
        return new Claim("C" + n, itemId, e.quote(), List.of(new Citation(e.chunkId(), e.quote())));
    }

    // ------------------------------------------------------------------ semantic validation

    @Override
    public ClaimValidation.Result validateClaims(ClaimValidation.Request request) {
        List<ClaimValidation.Verdict> verdicts = new ArrayList<>();
        for (ClaimValidation.ClaimToValidate claim : request.claims()) {
            verdicts.add(validate(claim));
        }
        return new ClaimValidation.Result(verdicts);
    }

    private ClaimValidation.Verdict validate(ClaimValidation.ClaimToValidate claim) {
        Set<String> claimTerms = TextHeuristics.contentTerms(claim.text());
        Sentence best = null;
        String bestChunk = null;
        double bestCoverage = 0;
        for (ClaimValidation.CitedPassage passage : claim.citedPassages()) {
            for (Sentence s : TextHeuristics.sentences(passage.text())) {
                double c = TextHeuristics.coverage(claimTerms, TextHeuristics.contentTerms(s.text()));
                if (c > bestCoverage) {
                    bestCoverage = c;
                    best = s;
                    bestChunk = passage.chunkId();
                }
            }
        }
        if (best == null) {
            return verdict(claim, ClaimValidation.VerdictType.NOT_SUPPORTED, null, null,
                    ClaimValidation.ReasonCode.UNSUPPORTED_INFERENCE, "No cited text relates to the claim.");
        }
        String span = best.text();
        if (bestCoverage >= MIN_MATCH && TextHeuristics.hasNegation(span) != TextHeuristics.hasNegation(claim.text())) {
            return verdict(claim, ClaimValidation.VerdictType.CONTRADICTED, span, bestChunk,
                    ClaimValidation.ReasonCode.CONTRADICTION, "The cited text states the opposite.");
        }
        if (!TextHeuristics.numbers(span).containsAll(TextHeuristics.numbers(claim.text()))) {
            return verdict(claim, ClaimValidation.VerdictType.NOT_SUPPORTED, span, bestChunk,
                    ClaimValidation.ReasonCode.VALUE_MISMATCH, "A value in the claim does not appear in the cited text.");
        }
        if (TextHeuristics.hasConditionMarker(span) && !TextHeuristics.hasConditionMarker(claim.text())) {
            return verdict(claim, ClaimValidation.VerdictType.NOT_SUPPORTED, span, bestChunk,
                    ClaimValidation.ReasonCode.MISSING_CONDITION, "The claim drops a condition stated in the source.");
        }
        if (bestCoverage >= 0.8) {
            return verdict(claim, ClaimValidation.VerdictType.SUPPORTED, span, bestChunk,
                    ClaimValidation.ReasonCode.NONE, null);
        }
        return verdict(claim, ClaimValidation.VerdictType.NOT_SUPPORTED, span, bestChunk,
                ClaimValidation.ReasonCode.UNSUPPORTED_INFERENCE, "The claim goes beyond the cited text.");
    }

    private static ClaimValidation.Verdict verdict(ClaimValidation.ClaimToValidate claim, ClaimValidation.VerdictType type,
                                                   String span, String chunkId, ClaimValidation.ReasonCode code,
                                                   String reason) {
        return new ClaimValidation.Verdict(claim.claimId(), type, span, chunkId, code, reason);
    }
}
