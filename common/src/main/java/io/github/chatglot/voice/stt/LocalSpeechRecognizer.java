package io.github.chatglot.voice.stt;

import io.github.chatglot.voice.VoiceUtterance;
import io.github.chatglot.voice.local.LocalSpeechEngine;
import io.github.chatglot.voice.local.LocalTranscript;
import java.util.Objects;
import java.util.function.Supplier;

/** Adapts the game-independent local sherpa engine to the voice caption pipeline. */
public final class LocalSpeechRecognizer implements SpeechRecognizer {
    private final Supplier<LocalSpeechEngine> engineSupplier;

    public LocalSpeechRecognizer(LocalSpeechEngine engine) {
        this(() -> engine);
    }

    public LocalSpeechRecognizer(Supplier<LocalSpeechEngine> engineSupplier) {
        this.engineSupplier = Objects.requireNonNull(engineSupplier, "engineSupplier");
    }

    @Override
    public SpeechRecognitionResult recognize(VoiceUtterance utterance) {
        LocalSpeechEngine engine = engineSupplier.get();
        if (engine == null) {
            // The lifecycle worker has not published the asynchronously starting engine yet.
            return new SpeechRecognitionResult("", null);
        }
        String languageHint = utterance.languageHint();
        if (languageHint == null || languageHint.isBlank() || "auto".equalsIgnoreCase(languageHint.trim())) {
            languageHint = null;
        } else {
            languageHint = languageHint.trim();
        }
        LocalTranscript transcript = engine.transcribe(utterance.pcm16kMono(), languageHint);
        return new SpeechRecognitionResult(transcript.text(), transcript.language());
    }
}
