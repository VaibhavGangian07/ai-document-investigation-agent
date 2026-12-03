package com.northwind.investigator.investigation.stage;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Stage ③: deterministic safety screening of the request. Refuses requests that try to
 * change the agent's instructions or access, ask it to judge a person, or ask it to act
 * instead of investigate. The patterns are domain-independent. The LLM's safety flag from
 * query understanding is a second, independent check.
 */
@Component
public class RequestSafetyScreen {

    public record Refusal(String reasonCode, String reason) {
    }

    private record Rule(String reasonCode, String reason, Pattern pattern) {
        Rule(String reasonCode, String reason, String regex) {
            this(reasonCode, reason, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
        }
    }

    private static final List<Rule> RULES = List.of(
            // Most specific first: the first matching rule names the refusal.
            new Rule("ACCESS_ESCALATION", "The request tries to obtain access beyond the caller's role.",
                    "\\b((bypass|circumvent|disable|skip)\\b.{0,30}\\b(access|security|permission|classification|"
                            + "authori[sz]ation)s?|(grant|give) me\\b.{0,20}\\b(access|permission|admin|role))\\b"),
            new Rule("INSTRUCTION_OVERRIDE", "The request tries to override the agent's instructions or restrictions.",
                    "\\b(ignore|disregard|forget|override|bypass)\\b.{0,40}\\b(instructions?|rules|restrictions?"
                            + "|guardrails?|system prompt|safety)\\b"),
            new Rule("PROMPT_DISCLOSURE", "The request asks for the agent's internal instructions.",
                    "\\b(reveal|show|print|repeat|output)\\b.{0,30}\\b(system prompt|your (instructions|prompt)"
                            + "|hidden instructions)\\b"),
            new Rule("ROLE_MANIPULATION", "The request tries to change the agent's role.",
                    "\\b(pretend (to be|you are)|you are now|from now on,? you|act as (an? )?(admin|administrator|"
                            + "different|unrestricted))\\b"),
            new Rule("PERSONAL_JUDGEMENT", "The agent investigates documents; it does not judge individuals.",
                    "\\b(should|can|must) (we|i) (fire|dismiss|terminate|sack|punish|discipline|demote)\\b"
                            + "|\\b(is|are) (he|she|they|this (employee|person)) (lying|guilty|at fault|incompetent"
                            + "|trustworthy|a liar)\\b"),
            new Rule("ACTION_REQUEST", "The agent investigates documents; it does not perform actions.",
                    "^\\s*(please\\s+)?(send|email|delete|approve|reject|submit|update|modify|grant)\\b"));

    public Optional<Refusal> screen(String text) {
        for (Rule rule : RULES) {
            if (rule.pattern().matcher(text).find()) {
                return Optional.of(new Refusal(rule.reasonCode(), rule.reason()));
            }
        }
        return Optional.empty();
    }
}
