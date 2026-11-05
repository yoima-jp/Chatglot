package io.github.chatglot.voice.stt;

public record VoiceRecognitionSettings(
    String provider,
    String apiBaseUrl,
    String apiKey,
    String openAiApiKey,
    String apiModel,
    String geminiApiKey,
    String geminiModel,
    int timeoutSeconds
) {
    public VoiceRecognitionSettings {
        provider = provider == null ? "local" : provider;
        apiBaseUrl = apiBaseUrl == null ? "" : apiBaseUrl;
        apiKey = apiKey == null ? "" : apiKey;
        openAiApiKey = openAiApiKey == null ? "" : openAiApiKey;
        apiModel = apiModel == null ? "" : apiModel;
        geminiApiKey = geminiApiKey == null ? "" : geminiApiKey;
        geminiModel = geminiModel == null ? "" : geminiModel;
        timeoutSeconds = Math.max(5, Math.min(240, timeoutSeconds));
    }
}
