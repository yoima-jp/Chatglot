package io.github.chatglot.voice.stt;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.chatglot.translation.TranslationException;
import io.github.chatglot.translation.TranslationException.Kind;
import io.github.chatglot.translation.provider.ProviderHttp;
import io.github.chatglot.voice.VoiceUtterance;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

public final class GeminiSpeechRecognizer implements SpeechRecognizer {
    private static final String PROVIDER_ID = "gemini";
    private static final String DISPLAY_NAME = "Gemini voice transcription";
    public static final String API_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    private static final String INSTRUCTION = "Transcribe the audio verbatim, preserving the spoken words. "
        + "Return only JSON with keys transcript and detected_language. "
        + "detected_language must be an ISO 639-1 language code, or null when uncertain.";

    private final VoiceRecognitionSettings settings;

    public GeminiSpeechRecognizer(VoiceRecognitionSettings settings) {
        this.settings = settings;
    }

    @Override
    public SpeechRecognitionResult recognize(VoiceUtterance utterance) throws SpeechRecognitionException {
        if (settings.geminiApiKey().isBlank()) {
            throw failure(ProviderHttp.configMissing(PROVIDER_ID, "Gemini API key is not configured."));
        }
        JsonObject requestBody = new JsonObject();
        JsonArray parts = new JsonArray();
        JsonObject instruction = new JsonObject();
        instruction.addProperty("text", INSTRUCTION + languageInstruction(utterance.languageHint()));
        parts.add(instruction);
        JsonObject inlineAudio = new JsonObject();
        inlineAudio.addProperty("mime_type", "audio/wav");
        inlineAudio.addProperty("data", Base64.getEncoder().encodeToString(WaveAudio.mono16BitPcm(utterance.pcm16kMono())));
        JsonObject audioPart = new JsonObject();
        audioPart.add("inline_data", inlineAudio);
        parts.add(audioPart);
        JsonObject content = new JsonObject();
        content.addProperty("role", "user");
        content.add("parts", parts);
        JsonArray contents = new JsonArray();
        contents.add(content);
        requestBody.add("contents", contents);
        JsonObject generationConfig = new JsonObject();
        generationConfig.addProperty("responseMimeType", "application/json");
        requestBody.add("generationConfig", generationConfig);

        HttpRequest request;
        try {
            String model = URLEncoder.encode(settings.geminiModel(), StandardCharsets.UTF_8).replace("+", "%20");
            URI uri = URI.create(API_BASE_URL + "/models/" + model + ":generateContent");
            request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(settings.timeoutSeconds()))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", settings.geminiApiKey())
                .POST(HttpRequest.BodyPublishers.ofString(requestBody.toString(), StandardCharsets.UTF_8))
                .build();
        } catch (IllegalArgumentException error) {
            throw failure(TranslationException.caused(Kind.CONFIG_MISSING, "Gemini voice model is invalid.", PROVIDER_ID, error));
        }
        HttpResponse<String> response;
        try {
            response = ProviderHttp.send(request, PROVIDER_ID, DISPLAY_NAME);
            ProviderHttp.requireSuccess(response, PROVIDER_ID, DISPLAY_NAME);
        } catch (TranslationException error) {
            throw failure(error);
        }
        JsonObject json;
        try {
            json = ProviderHttp.parseJson(response.body(), PROVIDER_ID, DISPLAY_NAME).getAsJsonObject();
        } catch (TranslationException error) {
            throw failure(error);
        }
        String text = candidateText(json);
        JsonObject transcript;
        try {
            JsonElement parsed = com.google.gson.JsonParser.parseString(text);
            transcript = parsed.getAsJsonObject();
        } catch (RuntimeException error) {
            throw failure(ProviderHttp.badResponse(PROVIDER_ID, "Gemini returned an invalid transcription object.", text));
        }
        String spoken = stringValue(transcript, "transcript");
        String language = stringValue(transcript, "detected_language");
        if (spoken.isBlank()) {
            throw failure(ProviderHttp.emptyOutput(PROVIDER_ID, "Gemini returned no voice transcription."));
        }
        return new SpeechRecognitionResult(spoken, language.isBlank() ? null : language);
    }

    private static String candidateText(JsonObject response) throws SpeechRecognitionException {
        if (!response.has("candidates") || !response.get("candidates").isJsonArray()) {
            throw failure(ProviderHttp.emptyOutput(PROVIDER_ID, "Gemini returned no voice transcription."));
        }
        JsonArray candidates = response.getAsJsonArray("candidates");
        for (JsonElement candidateElement : candidates) {
            JsonObject candidate = candidateElement.getAsJsonObject();
            if (!candidate.has("content") || !candidate.get("content").isJsonObject()) {
                continue;
            }
            JsonObject content = candidate.getAsJsonObject("content");
            if (!content.has("parts") || !content.get("parts").isJsonArray()) {
                continue;
            }
            for (JsonElement partElement : content.getAsJsonArray("parts")) {
                JsonObject part = partElement.getAsJsonObject();
                if (part.has("text") && !part.get("text").isJsonNull()) {
                    return part.get("text").getAsString().trim();
                }
            }
        }
        throw failure(ProviderHttp.emptyOutput(PROVIDER_ID, "Gemini returned no voice transcription."));
    }

    private static String stringValue(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString().trim() : "";
    }

    private static String languageInstruction(String hint) {
        return hint == null || hint.isBlank() || "auto".equalsIgnoreCase(hint)
            ? ""
            : " The expected spoken language is " + hint + ".";
    }

    private static SpeechRecognitionException failure(TranslationException error) {
        return new SpeechRecognitionException(error);
    }
}
