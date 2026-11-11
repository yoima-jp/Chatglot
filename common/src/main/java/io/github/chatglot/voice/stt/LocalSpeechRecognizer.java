package io.github.chatglot.voice.stt;

import io.github.chatglot.voice.VoiceCaptionService;
import io.github.chatglot.voice.VoiceUtterance;
import io.github.chatglot.voice.local.LocalSpeechEnginePool;
import io.github.chatglot.voice.local.LocalTranscript;
import java.util.Objects;
import java.util.function.Supplier;

/** Adapts the game-independent local sherpa engine pool to the voice caption pipeline. */
public final class LocalSpeechRecognizer implements SpeechRecognizer {
    private final Supplier<LocalSpeechEnginePool> poolSupplier;

    public LocalSpeechRecognizer(LocalSpeechEnginePool pool) {
        this(() -> pool);
    }

    public LocalSpeechRecognizer(Supplier<LocalSpeechEnginePool> poolSupplier) {
        this.poolSupplier = Objects.requireNonNull(poolSupplier, "poolSupplier");
    }

    @Override
    public SpeechRecognitionResult recognize(VoiceUtterance utterance) {
        LocalSpeechEnginePool pool = poolSupplier.get();
        if (pool == null) {
            // The lifecycle worker has not published the asynchronously starting pool yet.
            return new SpeechRecognitionResult("", null);
        }
        String languageHint = utterance.languageHint();
        if (languageHint == null || languageHint.isBlank() || "auto".equalsIgnoreCase(languageHint.trim())) {
            languageHint = null;
        } else {
            languageHint = languageHint.trim();
        }
        LocalTranscript transcript = pool.transcribe(
            utterance.pcm16kMono(), languageHint, VoiceCaptionService.staleDeadlineNanos(utterance)
        );
        if (transcript == null) {
            // The pool gave up instead of decoding because the utterance had already outlived its
            // deadline while it waited for a slot.
            return SpeechRecognitionResult.expired();
        }
        return new SpeechRecognitionResult(transcript.text(), transcript.language());
    }
}
