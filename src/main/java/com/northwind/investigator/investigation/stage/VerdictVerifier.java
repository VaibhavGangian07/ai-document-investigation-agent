package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.investigation.stage.ClaimValidator.ValidCitation;
import com.northwind.investigator.investigation.stage.ClaimValidator.ValidatedClaim;
import com.northwind.investigator.llm.contract.ClaimValidation;
import com.northwind.investigator.llm.contract.ClaimValidation.ReasonCode;
import com.northwind.investigator.llm.contract.ClaimValidation.Verdict;
import com.northwind.investigator.llm.contract.ClaimValidation.VerdictType;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Stage ⑪b, Java part: turns the model's semantic verdicts into final verdicts. A verdict is
 * only trusted when the evidence span it relies on is verbatim text of one of the claim's
 * validated citations (outside any text removed by content screening). Java can only downgrade:
 * <table>
 *   <tr><th>Model verdict</th><th>Span verified</th><th>Final</th></tr>
 *   <tr><td>SUPPORTED</td><td>yes</td><td>SUPPORTED</td></tr>
 *   <tr><td>SUPPORTED</td><td>no</td><td>NOT_SUPPORTED</td></tr>
 *   <tr><td>CONTRADICTED</td><td>yes</td><td>CONTRADICTED</td></tr>
 *   <tr><td>CONTRADICTED</td><td>no</td><td>NOT_SUPPORTED</td></tr>
 *   <tr><td>NOT_SUPPORTED</td><td>-</td><td>NOT_SUPPORTED</td></tr>
 *   <tr><td>no verdict</td><td>-</td><td>NOT_SUPPORTED</td></tr>
 * </table>
 * Verdicts for unknown claim ids are ignored; when a claim has several, the most severe counts.
 */
@Component
public class VerdictVerifier {

    /**
     * @param modelVerdict what the model said (null when it returned none for this claim)
     * @param verdict      the final verdict; only SUPPORTED claims survive
     * @param source       the verified span's citation (for CONTRADICTED: the contradicting text)
     * @param adjustment   why Java changed the model's verdict, if it did
     */
    public record FinalVerdict(String claimId, String requiredItemId, VerdictType modelVerdict, VerdictType verdict,
                               ReasonCode reasonCode, String reason, String evidenceSpan, ValidCitation source,
                               String adjustment) {

        public boolean supported() {
            return verdict == VerdictType.SUPPORTED;
        }
    }

    public List<FinalVerdict> verify(List<ValidatedClaim> claims, ClaimValidation.Result result,
                                     Map<String, ScreenedPassage> passages) {
        Map<String, Verdict> byClaim = result.verdicts().stream().collect(Collectors.toMap(Verdict::claimId,
                Function.identity(), (a, b) -> severity(a) >= severity(b) ? a : b));
        List<FinalVerdict> verdicts = new ArrayList<>();
        for (ValidatedClaim claim : claims) {
            Verdict v = byClaim.get(claim.claimId());
            if (v == null) {
                verdicts.add(new FinalVerdict(claim.claimId(), claim.requiredItemId(), null, VerdictType.NOT_SUPPORTED,
                        ReasonCode.NONE, null, null, null, "No verdict was returned for this claim"));
                continue;
            }
            if (v.verdict() == VerdictType.NOT_SUPPORTED) {
                verdicts.add(of(claim, v, VerdictType.NOT_SUPPORTED, null, null));
                continue;
            }
            Optional<ValidCitation> span = verifiedSpan(claim, v, passages);
            if (span.isEmpty()) {
                verdicts.add(of(claim, v, VerdictType.NOT_SUPPORTED, null, v.verdict()
                        + " downgraded: its evidence span is not verbatim text of the claim's validated citations"));
            } else {
                verdicts.add(of(claim, v, v.verdict(), span.get(), null));
            }
        }
        return List.copyOf(verdicts);
    }

    /** The span must be in a chunk the claim validly cites, verbatim, and not in removed text. */
    private static Optional<ValidCitation> verifiedSpan(ValidatedClaim claim, Verdict v,
                                                        Map<String, ScreenedPassage> passages) {
        if (v.chunkId() == null || v.evidenceSpan() == null || v.evidenceSpan().isBlank()) {
            return Optional.empty();
        }
        Optional<ValidCitation> cited = claim.citations().stream()
                .filter(c -> c.chunkId().equals(v.chunkId())).findFirst();
        ScreenedPassage passage = passages.get(v.chunkId());
        if (cited.isEmpty() || passage == null) {
            return Optional.empty();
        }
        return QuoteLocator.find(passage.chunk().text(), v.evidenceSpan())
                .filter(span -> !passage.overlapsRemoved(span))
                .map(span -> cited.get());
    }

    private static FinalVerdict of(ValidatedClaim claim, Verdict v, VerdictType verdict, ValidCitation source,
                                   String adjustment) {
        return new FinalVerdict(claim.claimId(), claim.requiredItemId(), v.verdict(), verdict, v.reasonCode(),
                v.reason(), v.evidenceSpan(), source, adjustment);
    }

    private static int severity(Verdict v) {
        return switch (v.verdict()) {
            case SUPPORTED -> 0;
            case NOT_SUPPORTED -> 1;
            case CONTRADICTED -> 2;
        };
    }
}
