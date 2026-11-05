package io.github.chatglot.voice.stt;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.translation.TranslationException;
import io.github.chatglot.translation.TranslationException.Kind;
import io.github.chatglot.translation.provider.ProviderHttp;
import io.github.chatglot.voice.VoiceUtterance;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

public final class OpenAiCompatibleSpeechRecognizer implements SpeechRecognizer {
    private static final String PROVIDER_ID = "openai";
    private static final String DISPLAY_NAME = "Voice transcription";

    private final VoiceRecognitionSettings settings;
    private final String apiKey;

    public OpenAiCompatibleSpeechRecognizer(VoiceRecognitionSettings settings) {
        this.settings = settings;
        this.apiKey = settings.apiKey().isBlank()
            && ChatglotConfig.VOICE_API_DEFAULT_BASE_URL.equalsIgnoreCase(settings.apiBaseUrl())
            ? settings.openAiApiKey()
            : settings.apiKey();
    }

    @Override
    public SpeechRecognitionResult recognize(VoiceUtterance utterance) throws SpeechRecognitionException {
        if (apiKey.isBlank()) {
            throw failure(ProviderHttp.configMissing(PROVIDER_ID, "Voice transcription API key is not configured."));
        }
        String boundary = "chatglot-" + UUID.randomUUID();
        byte[] body = multipartBody(boundary, utterance);
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(settings.apiBaseUrl() + "/audio/transcriptions"))
                .timeout(Duration.ofSeconds(settings.timeoutSeconds()))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        } catch (IllegalArgumentException error) {
            throw failure(TranslationException.caused(
                Kind.CONFIG_MISSING, "Voice transcription base URL is invalid.", PROVIDER_ID, error
            ));
        }
        HttpResponse<String> response = send(request);
        JsonObject json;
        try {
            json = ProviderHttp.parseJson(response.body(), PROVIDER_ID, DISPLAY_NAME).getAsJsonObject();
        } catch (TranslationException error) {
            throw failure(error);
        }
        String text = json.has("text") && !json.get("text").isJsonNull() ? json.get("text").getAsString().trim() : "";
        String language = json.has("language") && !json.get("language").isJsonNull()
            ? json.get("language").getAsString().trim()
            : null;
        if (text.isBlank()) {
            throw failure(ProviderHttp.emptyOutput(PROVIDER_ID, "Voice transcription returned no text."));
        }
        return new SpeechRecognitionResult(text, language == null || language.isBlank() ? null : language);
    }

    private HttpResponse<String> send(HttpRequest request) throws SpeechRecognitionException {
        try {
            HttpResponse<String> response = ProviderHttp.send(request, PROVIDER_ID, DISPLAY_NAME);
            ProviderHttp.requireSuccess(response, PROVIDER_ID, DISPLAY_NAME);
            return response;
        } catch (TranslationException error) {
            throw failure(error);
        }
    }

    private byte[] multipartBody(String boundary, VoiceUtterance utterance) throws SpeechRecognitionException {
        try {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            writeField(body, boundary, "model", settings.apiModel());
            if (!utterance.languageHint().isBlank() && !"auto".equalsIgnoreCase(utterance.languageHint())) {
                writeField(body, boundary, "language", utterance.languageHint());
            }
            writeField(body, boundary, "response_format", "json");
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(WaveAudio.mono16BitPcm(utterance.pcm16kMono()));
            body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            return body.toByteArray();
        } catch (IOException error) {
            throw failure(TranslationException.caused(Kind.UNKNOWN, "Could not build voice transcription request.", PROVIDER_ID, error));
        }
    }

    private static void writeField(ByteArrayOutputStream output, String boundary, String name, String value) throws IOException {
        output.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
            .getBytes(StandardCharsets.UTF_8));
    }

    private static SpeechRecognitionException failure(TranslationException error) {
        return new SpeechRecognitionException(error);
    }
}
