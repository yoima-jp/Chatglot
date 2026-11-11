package io.github.chatglot.voice.segment;

import io.github.chatglot.voice.VoiceAudioFrame;
import io.github.chatglot.voice.VoiceSpeaker;
import io.github.chatglot.voice.VoiceUtterance;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/**
 * Turns the received voice packets of a channel into utterances.
 *
 * <p>An utterance normally ends after {@link #GAP_TIMEOUT_NANOS} without packets, but push-to-talk
 * and a low voice-activation threshold keep Simple Voice Chat sending packets through short pauses.
 * A player who talks for ten seconds without a break would then only get a caption once the whole
 * buffer closed, long after the conversation moved on. Two bounds keep that latency down:
 *
 * <ul>
 *   <li><b>Soft split</b>: once a channel holds {@value #SOFT_SPLIT_MIN_MILLIS} ms of audio, the
 *       utterance closes at the first pause of at least {@value #PAUSE_MIN_MILLIS} ms and is cut in
 *       the middle of that pause, so neither side loses speech. Five seconds hold a full sentence
 *       while still captioning it during the conversation, and 250 ms is the shortest run that is a
 *       pause between phrases rather than a soft phoneme.</li>
 *   <li><b>Hard cap</b>: at {@link #MAX_UTTERANCE_MILLIS} the utterance is cut at the quietest
 *       20 ms frame of the last second, so a talker without any pause is still split at a
 *       low-energy point instead of an arbitrary sample. Ten seconds halve the old worst case while
 *       keeping one caption's audio within what a recognizer handles comfortably.</li>
 * </ul>
 *
 * <p>The audio after a cut starts the next utterance of the same channel immediately. Every
 * utterance keeps the time of the last packet that contributed to it, which the scheduler uses as
 * the recognition deadline.
 */
public final class AudioSegmenter {
    public static final long GAP_TIMEOUT_NANOS = 600_000_000L;
    public static final int MAX_UTTERANCE_MILLIS = 10_000;
    public static final int SAMPLE_RATE_16K = 16_000;
    /** Buffer length from which a talker is cut at the first pause instead of at the hard cap. */
    static final int SOFT_SPLIT_MIN_MILLIS = 5_000;
    /** Shortest low-energy run that counts as a pause between phrases. */
    static final int PAUSE_MIN_MILLIS = 250;
    /** Look-back window used to place the hard-cap cut. */
    static final int HARD_CAP_QUIET_WINDOW_MILLIS = 1_000;
    /**
     * A pause frame stays this far below the running speech level. Pauses fall 10 dB or more below
     * the surrounding speech, but SVC volume differs per player and per microphone gain, so the
     * limit follows the buffer's own voiced level instead of a fixed amplitude. The 250 ms minimum
     * run keeps short soft phonemes from being mistaken for a pause at this ratio.
     */
    static final double PAUSE_LEVEL_RATIO = 0.30D;
    private static final int INPUT_RATE = 48_000;
    private static final int MAX_INPUT_SAMPLES = INPUT_RATE * MAX_UTTERANCE_MILLIS / 1_000;
    private static final int SOFT_SPLIT_MIN_SAMPLES = INPUT_RATE * SOFT_SPLIT_MIN_MILLIS / 1_000;
    // Pause detection runs on 20 ms frames, the packet size Simple Voice Chat sends.
    private static final int ANALYSIS_FRAME_MILLIS = 20;
    private static final int ANALYSIS_FRAME_SAMPLES = INPUT_RATE * ANALYSIS_FRAME_MILLIS / 1_000;
    private static final int SOFT_SPLIT_MIN_FRAMES = SOFT_SPLIT_MIN_MILLIS / ANALYSIS_FRAME_MILLIS;
    // Round up so a "250 ms" pause is never shorter than the requested run.
    private static final int PAUSE_MIN_FRAMES = (PAUSE_MIN_MILLIS + ANALYSIS_FRAME_MILLIS - 1) / ANALYSIS_FRAME_MILLIS;
    private static final int QUIET_WINDOW_FRAMES = HARD_CAP_QUIET_WINDOW_MILLIS / ANALYSIS_FRAME_MILLIS;
    // One extra frame keeps the last-frame time of a cut at the oldest window frame available.
    private static final int RECENT_FRAME_CAPACITY = QUIET_WINDOW_FRAMES + 1;

    private final SpeechActivityDetector activityDetector;
    private final LongConsumer gateAccepted;
    private final LongConsumer gateRejected;
    private final Map<String, ChannelBuffer> channels = new HashMap<>();

    public AudioSegmenter() {
        this(new RmsSpeechActivityDetector(), ignored -> {}, ignored -> {});
    }

    public AudioSegmenter(SpeechActivityDetector activityDetector) {
        this(activityDetector, ignored -> {}, ignored -> {});
    }

    public AudioSegmenter(
        SpeechActivityDetector activityDetector,
        LongConsumer gateAccepted,
        LongConsumer gateRejected
    ) {
        this.activityDetector = activityDetector;
        this.gateAccepted = gateAccepted;
        this.gateRejected = gateRejected;
    }

    public synchronized List<VoiceUtterance> accept(VoiceAudioFrame frame) {
        VoiceSpeaker speaker = frame.speaker();
        String channelId = speaker.channelId();
        ChannelBuffer buffer = channels.get(channelId);
        List<VoiceUtterance> completed = new ArrayList<>(1);
        short[] samples = frame.copyPcm48kMono();
        if (samples.length == 0) {
            if (buffer != null) {
                channels.remove(channelId);
                addIfSpeech(completed, buffer);
            }
            return completed;
        }
        if (samples.length > MAX_INPUT_SAMPLES) {
            channels.remove(channelId);
            return completed;
        }
        if (buffer != null && frame.receivedAtNanos() - buffer.lastFrameNanos >= GAP_TIMEOUT_NANOS) {
            channels.remove(channelId);
            addIfSpeech(completed, buffer);
            buffer = null;
        }
        if (buffer != null && buffer.samples.size() + samples.length > MAX_INPUT_SAMPLES) {
            int cutSample = buffer.quietestFrameStart();
            if (cutSample <= 0) {
                // A buffer this large always has analysed frames; keep the old whole-buffer cap if not.
                channels.remove(channelId);
                addIfSpeech(completed, buffer);
                buffer = null;
            } else {
                addIfSpeech(completed, buffer, cutSample);
                buffer = buffer.retainFrom(cutSample, frame.receivedAtNanos());
                channels.put(channelId, buffer);
            }
        }
        if (buffer == null) {
            buffer = new ChannelBuffer(speaker);
            channels.put(channelId, buffer);
        }
        buffer.append(samples, frame.receivedAtNanos());
        int pauseCutSample = buffer.pauseSplitSample();
        if (pauseCutSample > 0) {
            addIfSpeech(completed, buffer, pauseCutSample);
            channels.put(channelId, buffer.retainFrom(pauseCutSample, frame.receivedAtNanos()));
        }
        return completed;
    }

    public synchronized List<VoiceUtterance> flushExpired(long nowNanos) {
        List<VoiceUtterance> completed = new ArrayList<>();
        var iterator = channels.entrySet().iterator();
        while (iterator.hasNext()) {
            ChannelBuffer buffer = iterator.next().getValue();
            if (nowNanos - buffer.lastFrameNanos >= GAP_TIMEOUT_NANOS) {
                iterator.remove();
                addIfSpeech(completed, buffer);
            }
        }
        return completed;
    }

    public synchronized void discard(String channelId) {
        channels.remove(channelId);
    }

    public synchronized void reset() {
        channels.clear();
    }

    private void addIfSpeech(List<VoiceUtterance> completed, ChannelBuffer buffer) {
        addIfSpeech(completed, buffer, buffer.samples.size(), buffer.lastFrameNanos);
    }

    /** Finalizes the first {@code endSample} samples of the buffer as one utterance. */
    private void addIfSpeech(List<VoiceUtterance> completed, ChannelBuffer buffer, int endSample) {
        addIfSpeech(completed, buffer, endSample, buffer.frameNanosBefore(endSample));
    }

    private void addIfSpeech(
        List<VoiceUtterance> completed,
        ChannelBuffer buffer,
        int endSample,
        long lastFrameNanos
    ) {
        short[] input = buffer.samples.toShortArray(0, endSample);
        short[] downsampled = PcmResampler.downsample48kTo16k(input);
        var processed = SpeechAudioProcessor.process(downsampled, activityDetector);
        if (processed.isPresent()) {
            gateAccepted.accept(1L);
            // The last frame time, not the finalization time, drives the recognition deadline.
            completed.add(new VoiceUtterance(
                buffer.speaker, processed.get(), "", System.currentTimeMillis(), lastFrameNanos
            ));
        } else {
            gateRejected.accept(1L);
        }
    }

    private static final class ChannelBuffer {
        private final VoiceSpeaker speaker;
        private final ShortSamples samples = new ShortSamples();
        private long lastFrameNanos;
        private int analyzedSamples;
        private int analyzedFrames;
        private int quietRunStartFrame = -1;
        private long voicedSumSquares;
        private long voicedFrameSamples;
        private final double[] recentFrameRms = new double[RECENT_FRAME_CAPACITY];
        private final long[] recentFrameNanos = new long[RECENT_FRAME_CAPACITY];

        private ChannelBuffer(VoiceSpeaker speaker) {
            this.speaker = speaker;
        }

        private void append(short[] frame, long packetNanos) {
            samples.append(frame);
            lastFrameNanos = packetNanos;
            analyze(packetNanos);
        }

        /**
         * Measures every newly completed 20 ms frame. The quiet limit tracks the running voiced
         * level, so a pause is recognised relative to this speaker's own volume.
         */
        private void analyze(long packetNanos) {
            while (analyzedSamples + ANALYSIS_FRAME_SAMPLES <= samples.size()) {
                int frameStart = analyzedSamples;
                long sumSquares = 0L;
                for (int index = frameStart; index < frameStart + ANALYSIS_FRAME_SAMPLES; index++) {
                    long sample = samples.get(index);
                    sumSquares += sample * sample;
                }
                double rms = Math.sqrt(sumSquares / (double) ANALYSIS_FRAME_SAMPLES);
                double speechRms = voicedFrameSamples == 0
                    ? 0.0D
                    : Math.sqrt(voicedSumSquares / (double) voicedFrameSamples);
                double quietLimit = Math.max(
                    RmsSpeechActivityDetector.DIGITAL_SILENCE_RMS_FLOOR, PAUSE_LEVEL_RATIO * speechRms
                );
                if (rms < quietLimit) {
                    if (quietRunStartFrame < 0) {
                        quietRunStartFrame = analyzedFrames;
                    }
                } else {
                    quietRunStartFrame = -1;
                    // Squared levels let speech frames outweigh the quiet ones that slip through
                    // before the estimate has settled, so the level converges within a few frames.
                    voicedSumSquares += sumSquares;
                    voicedFrameSamples += ANALYSIS_FRAME_SAMPLES;
                }
                int slot = analyzedFrames % RECENT_FRAME_CAPACITY;
                recentFrameRms[slot] = rms;
                recentFrameNanos[slot] = packetNanos;
                analyzedFrames++;
                analyzedSamples += ANALYSIS_FRAME_SAMPLES;
            }
        }

        /**
         * Sample offset of the soft-split cut, or -1 when the buffer is still shorter than
         * {@link #SOFT_SPLIT_MIN_MILLIS} or no pause has completed yet. The cut sits in the middle
         * of the quiet run, never before the minimum length, and always on a frame boundary.
         */
        private int pauseSplitSample() {
            if (quietRunStartFrame < 0 || samples.size() < SOFT_SPLIT_MIN_SAMPLES) {
                return -1;
            }
            if (analyzedFrames - quietRunStartFrame < PAUSE_MIN_FRAMES) {
                return -1;
            }
            int cutFrame = Math.max(
                quietRunStartFrame + (analyzedFrames - quietRunStartFrame) / 2, SOFT_SPLIT_MIN_FRAMES
            );
            return cutFrame < analyzedFrames ? cutFrame * ANALYSIS_FRAME_SAMPLES : -1;
        }

        /**
         * Sample offset of the quietest 20 ms frame in the last second, used to place the hard-cap
         * cut, or -1 when no frame has been analysed yet.
         */
        private int quietestFrameStart() {
            int windowFrames = Math.min(analyzedFrames, QUIET_WINDOW_FRAMES);
            int quietestFrame = -1;
            double quietestRms = Double.MAX_VALUE;
            for (int frame = analyzedFrames - windowFrames; frame < analyzedFrames; frame++) {
                double rms = recentFrameRms[frame % RECENT_FRAME_CAPACITY];
                if (rms < quietestRms) {
                    quietestRms = rms;
                    quietestFrame = frame;
                }
            }
            return quietestFrame < 0 ? -1 : quietestFrame * ANALYSIS_FRAME_SAMPLES;
        }

        /**
         * Time of the packet that completed the frame just before {@code endSample}, so a split
         * utterance keeps the last-frame time of the audio it actually contains.
         */
        private long frameNanosBefore(int endSample) {
            int frame = endSample / ANALYSIS_FRAME_SAMPLES - 1;
            return frame < 0 ? lastFrameNanos : recentFrameNanos[frame % RECENT_FRAME_CAPACITY];
        }

        /**
         * Keeps the audio after a cut as the next utterance of this channel. The tail is
         * re-analysed from scratch: it is shorter than the soft-split minimum, so its frame times
         * never date a cut, and the speech level re-converges on the next burst.
         */
        private ChannelBuffer retainFrom(int cutSample, long packetNanos) {
            ChannelBuffer rest = new ChannelBuffer(speaker);
            rest.append(samples.toShortArray(cutSample, samples.size() - cutSample), packetNanos);
            return rest;
        }
    }

    private static final class ShortSamples {
        private short[] values = new short[4_096];
        private int size;

        private void append(short[] next) {
            if (size + next.length > values.length) {
                int capacity = values.length;
                while (capacity < size + next.length) {
                    capacity = Math.min(MAX_INPUT_SAMPLES, capacity * 2);
                }
                short[] expanded = new short[capacity];
                System.arraycopy(values, 0, expanded, 0, size);
                values = expanded;
            }
            System.arraycopy(next, 0, values, size, next.length);
            size += next.length;
        }

        private int size() {
            return size;
        }

        private short get(int index) {
            return values[index];
        }

        private short[] toShortArray(int from, int length) {
            short[] copy = new short[length];
            System.arraycopy(values, from, copy, 0, length);
            return copy;
        }
    }
}
