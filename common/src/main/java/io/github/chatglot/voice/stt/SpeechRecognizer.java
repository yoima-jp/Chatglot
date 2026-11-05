package io.github.chatglot.voice.stt;

import io.github.chatglot.voice.VoiceUtterance;

public interface SpeechRecognizer {
    SpeechRecognitionResult recognize(VoiceUtterance utterance) throws SpeechRecognitionException;
}
