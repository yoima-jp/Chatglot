package io.github.chatglot.voice.stt;

public record SpeechRecognitionResult(String text, String detectedLanguage, boolean stale) {
    public SpeechRecognitionResult(String text, String detectedLanguage) {
        this(text, detectedLanguage, false);
    }

    /**
     * The audio was never decoded because the utterance outlived its deadline while the local pool
     * waited for a slot. The stage counts this as a stale utterance, not as an empty transcript.
     */
    public static SpeechRecognitionResult expired() {
        return new SpeechRecognitionResult("", null, true);
    }
}
