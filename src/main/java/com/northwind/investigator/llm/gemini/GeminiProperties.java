package com.northwind.investigator.llm.gemini;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;

/**
 * Settings of the Gemini provider ({@code investigator.llm.gemini.*}). Only used when
 * {@code investigator.llm.provider=gemini}. The API key comes from the environment (or a local,
 * git-ignored {@code .env} file) and is never logged or stored.
 *
 * @param apiKey  Gemini API key ({@code GEMINI_API_KEY})
 * @param model   model id, e.g. {@code gemini-3.5-flash-lite} ({@code GEMINI_MODEL})
 * @param baseUrl Gemini API base URL
 */
@ConfigurationProperties("investigator.llm.gemini")
public record GeminiProperties(String apiKey, String model, URI baseUrl) {

    public GeminiProperties {
        if (model == null || model.isBlank()) {
            model = "gemini-3.5-flash-lite";
        }
        if (baseUrl == null) {
            baseUrl = URI.create("https://generativelanguage.googleapis.com/v1beta");
        }
    }

    @Override
    public String toString() {
        // Never print the key.
        return "GeminiProperties[model=" + model + ", baseUrl=" + baseUrl + ", apiKey=" + (apiKey == null || apiKey.isBlank() ? "<missing>" : "<set>") + "]";
    }
}
