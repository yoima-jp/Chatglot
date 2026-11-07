package io.github.chatglot.fabric.voicemultiplayer;

import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.fabric.voice.VoiceCaptionRenderer;
import io.github.chatglot.translation.LanguageUtil;
import io.github.chatglot.voice.VoiceCaption;
import io.github.chatglot.voice.local.LocalSpeechModelCatalog;
import io.github.chatglot.voice.local.LocalTranscript;
import de.maxhenkel.voicechat.VoicechatClient;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VoiceMultiplayerHarnessClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/VoiceMultiplayer");
    private static final String MODEL_ID = "whisper-base";
    private static final Object STATE_LOCK = new Object();
    private static final Path CASE_FILE = configuredPath("chatglot.voice.multiplayer.case-file");
    private static final Path READY_FILE = configuredPath("chatglot.voice.multiplayer.ready-file");
    private static final Path SCREENSHOT_FILE = configuredPath("chatglot.voice.multiplayer.screenshot-file");
    private static final Path COMMAND_FILE = configuredPath("chatglot.voice.multiplayer.command-file");
    private static final Path RECEIVE_CAPTURE_DIR = configuredPath("chatglot.voice.multiplayer.capture-dir");
    private static final String ROLE = System.getProperty("chatglot.voice.multiplayer.role", "");
    private static final List<CaseState> CASE_ORDER = new CopyOnWriteArrayList<>();
    private static final Map<Long, CaseState> CAPTION_CASES = new ConcurrentHashMap<>();
    private static final Map<String, ArrayDeque<RecognitionTiming>> RECOGNITION_TIMINGS = new ConcurrentHashMap<>();
    private static final AtomicReference<UUID> SPEAKER_UUID = new AtomicReference<>();
    private static final AtomicLong LAST_FRAME_NANOS = new AtomicLong();
    private static final ConcurrentLinkedDeque<FrameTimeSample> FRAME_TIME_SAMPLES = new ConcurrentLinkedDeque<>();

    private static volatile boolean voiceChatConnected;
    private static volatile boolean modelStaged;
    private static volatile boolean baseConfigReady;
    private static volatile boolean casesApplied;
    private static volatile String lastCaseFileContents = "";
    private static volatile String lastModelStatus = "";
    private static volatile String lastReadyCaseId = "";
    private static volatile String lastScreenshotRequest = "";
    private static volatile String lastCommandRequest = "";
    private static volatile boolean connectStarted;
    private static volatile boolean tutorialSuppressed;
    private static volatile long lastCasePollNanos;
    private static volatile long lastReceiveNanos;
    private static volatile CaseState activeReceiveCase;
    private static volatile List<CaseState> activeCases = List.of();
    private static int receiveCaseIndex;

    @Override
    public void onInitializeClient() {
        LOGGER.info("VOICE_MULTIPLAYER_CLIENT_READY: role={}, fakeMicrophone={}, caseFile={}", ROLE,
            Boolean.getBoolean("chatglot.voice.multiplayer.fake-microphone"), CASE_FILE);
        ClientTickEvents.END_CLIENT_TICK.register(VoiceMultiplayerHarnessClient::clientTick);
        VoiceMultiplayerVoicechatPlugin.registerClientTick();
    }

    public static boolean isSpeaker() {
        return "speaker".equals(ROLE);
    }

    public static boolean isListener() {
        return "listener".equals(ROLE);
    }

    public static Path caseFile() {
        return CASE_FILE;
    }

    public static Path readyFile() {
        return READY_FILE;
    }

    public static boolean isVoiceChatConnected() {
        return voiceChatConnected;
    }

    public static void setVoiceChatConnected(boolean connected) {
        voiceChatConnected = connected;
        LOGGER.info("VOICE_MULTIPLAYER_SVC_CONNECTION: connected={}", connected);
    }

    public static List<CaseSpec> readCases(Path path) {
        if (path == null || !Files.isRegularFile(path)) {
            return List.of();
        }
        try {
            List<CaseSpec> cases = Files.readAllLines(path, java.nio.charset.StandardCharsets.UTF_8).stream()
                .map(String::trim)
                .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                .map(CaseSpec::parse)
                .toList();
            validateCaseBatch(cases);
            return cases;
        } catch (IOException | IllegalArgumentException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_CASE_FILE_ERROR: {}", failure.toString());
            return List.of();
        }
    }

    private static void validateCaseBatch(List<CaseSpec> cases) {
        if (cases.size() < 2) {
            return;
        }
        CaseSpec batch = cases.getFirst();
        Set<String> ids = new HashSet<>();
        for (CaseSpec spec : cases) {
            if (!ids.add(spec.id())) {
                throw new IllegalArgumentException("Case IDs must be unique within a batch");
            }
        }
        boolean mixedSettings = cases.stream().skip(1).anyMatch(spec ->
            !batch.display().equals(spec.display())
                || Double.compare(batch.volume(), spec.volume()) != 0
                || !batch.camera().equals(spec.camera())
                || batch.clearCaptions() != spec.clearCaptions());
        if (mixedSettings) {
            throw new IllegalArgumentException(
                "Every case in a batch must share display, volume, camera, and clearCaptions settings"
            );
        }
    }

    public static void recordRecognition(String text, long startedAtNanos, long elapsedNanos, int sampleCount) {
        String key = normalize(text);
        if (key.isEmpty()) {
            return;
        }
        RecognitionTiming timing = new RecognitionTiming(startedAtNanos, startedAtNanos + elapsedNanos, elapsedNanos);
        RECOGNITION_TIMINGS.compute(key, (ignored, timings) -> {
            ArrayDeque<RecognitionTiming> values = timings == null ? new ArrayDeque<>() : timings;
            synchronized (values) {
                values.addLast(timing);
                while (values.size() > 4) {
                    values.removeFirst();
                }
            }
            return values;
        });
        LOGGER.info("VOICE_MULTIPLAYER_RECOGNITION: transcript='{}', elapsedMs={}, audioSeconds={}",
            text, elapsedNanos / 1_000_000.0D, sampleCount / 16_000.0D);
        addRecognitionWindow(text, timing);
    }

    public static void recordCaptionAdded(VoiceCaption caption, long observedAtNanos) {
        if (!isListener() || caption == null || !isSpeakerCaption(caption)) {
            return;
        }
        CaseState state = nextCaseWithAudio();
        if (state == null) {
            LOGGER.info("VOICE_MULTIPLAYER_CAPTION_UNMATCHED: transcript='{}'", caption.originalText());
            return;
        }
        synchronized (STATE_LOCK) {
            if (state.captionId != 0L) {
                return;
            }
            state.captionId = caption.utteranceId();
            state.transcript = caption.originalText();
            state.transcriptNanos = observedAtNanos;
            state.sourceLanguage = caption.sourceLanguage();
            if (caption.state() == VoiceCaption.State.DONE && caption.translatedText() == null
                && LanguageUtil.isSameLanguage(caption.sourceLanguage(), "JA")) {
                state.translation = "(same language)";
                state.translationNanos = observedAtNanos;
            }
            RecognitionTiming timing = takeRecognitionTiming(caption.originalText());
            if (timing != null) {
                state.recognitionNanos = timing.elapsedNanos;
                state.recognitionStartedNanos = timing.startedAtNanos;
                state.recognitionFinishedNanos = timing.finishedAtNanos;
            }
            CAPTION_CASES.put(caption.utteranceId(), state);
            boolean exact = normalize(state.spec.expected()).equals(normalize(caption.originalText()));
            state.transcriptMatches = exact;
            LOGGER.info("VOICE_MULTIPLAYER_TRANSCRIPT: id={}, text='{}', expected='{}', normalizedMatch={}, "
                    + "sourceLanguage={}, rxDelayMs={}, recognitionMs={}",
                state.spec.id(), caption.originalText(), state.spec.expected(), exact,
                caption.sourceLanguage(), delayMs(state.receiveEndNanos, observedAtNanos),
                state.recognitionNanos == 0L ? "pending" : state.recognitionNanos / 1_000_000.0D);
            logCaseResultIfReady(state, false);
        }
    }

    public static void recordCaptionUpdated(long utteranceId, String translatedText, VoiceCaption.State stateValue, long observedAtNanos) {
        if (!isListener()) {
            return;
        }
        CaseState state = CAPTION_CASES.get(utteranceId);
        if (state == null) {
            return;
        }
        synchronized (STATE_LOCK) {
            if (translatedText != null && !translatedText.isBlank() && state.translationNanos == 0L) {
                state.translation = translatedText;
                state.translationNanos = observedAtNanos;
                LOGGER.info("VOICE_MULTIPLAYER_TRANSLATION: id={}, text='{}', translateDelayMs={}",
                    state.spec.id(), translatedText, delayMs(state.receiveEndNanos, observedAtNanos));
            } else if (stateValue == VoiceCaption.State.ERROR) {
                state.translation = "ERROR";
                state.translationNanos = observedAtNanos;
                LOGGER.warn("VOICE_MULTIPLAYER_TRANSLATION_ERROR: id={}", state.spec.id());
            } else if (stateValue == VoiceCaption.State.DONE && state.translationNanos == 0L) {
                state.translation = "(same language)";
                state.translationNanos = observedAtNanos;
            }
            logCaseResultIfReady(state, false);
        }
    }

    public static void recordTranslationCacheLookup(String text, boolean hit) {
        if (!isListener() || text == null || text.isBlank()) {
            return;
        }
        String key = normalize(text);
        CaseState state = CASE_ORDER.stream()
            .filter(candidate -> candidate.transcript != null && !candidate.translationCacheLookupSeen
                && normalize(candidate.transcript).equals(key))
            .findFirst()
            .orElse(null);
        if (state != null) {
            state.translationCacheLookupSeen = true;
            state.translationCacheHit = hit;
        }
    }

    public static void recordFrameTime(long nowNanos) {
        if (!isListener() || nowNanos <= 0L) {
            return;
        }
        long previous = LAST_FRAME_NANOS.getAndSet(nowNanos);
        if (previous <= 0L || nowNanos <= previous) {
            return;
        }
        FRAME_TIME_SAMPLES.addLast(new FrameTimeSample(nowNanos, nowNanos - previous));
        long cutoff = nowNanos - 60_000_000_000L;
        FrameTimeSample oldest = FRAME_TIME_SAMPLES.peekFirst();
        while (oldest != null && oldest.nanos() < cutoff) {
            FRAME_TIME_SAMPLES.pollFirst();
            oldest = FRAME_TIME_SAMPLES.peekFirst();
        }
    }

    public static void recordAboveHeadRender(List<VoiceCaption> captions) {
        recordRenderedCaptions(captions, "above_head", System.nanoTime());
    }

    public static void recordHudRender() {
        if (!isListener() || !ChatglotRuntime.isInitialized()) {
            return;
        }
        ChatglotConfig config = ChatglotRuntime.get().configManager().get();
        if (!config.enabled || !config.voiceCaptionsEnabled) {
            return;
        }
        recordRenderedCaptions(
            ChatglotRuntime.get().voiceCaptionService().captions().recent(24),
            "hud",
            System.nanoTime()
        );
    }

    private static void recordRenderedCaptions(List<VoiceCaption> captions, String surface, long renderedAtNanos) {
        if (!isListener() || captions == null || captions.isEmpty()) {
            return;
        }
        long nowMillis = System.currentTimeMillis();
        for (VoiceCaption caption : captions) {
            if (caption == null || !isSpeakerCaption(caption)
                || !VoiceCaptionRenderer.isActive(caption, nowMillis,
                    ChatglotRuntime.get().configManager().get().voiceCaptionDurationSeconds * 1_000L)) {
                continue;
            }
            if ("hud".equals(surface) && !VoiceCaptionRenderer.shouldRenderInHud(
                caption, ChatglotRuntime.get().configManager().get(), nowMillis
            )) {
                continue;
            }
            CaseState caseState = CAPTION_CASES.get(caption.utteranceId());
            if (caseState == null) {
                continue;
            }
            synchronized (STATE_LOCK) {
                if (caseState.transcriptRenderedNanos == 0L) {
                    caseState.transcriptRenderedNanos = renderedAtNanos;
                    caseState.renderSurface = surface;
                    LOGGER.info("VOICE_MULTIPLAYER_RENDERED: id={}, surface={}, kind=transcript, delayMs={}",
                        caseState.spec.id(), surface, delayMs(caseState.receiveEndNanos, renderedAtNanos));
                }
                if (caption.translatedText() != null && !caption.translatedText().isBlank()
                    && caseState.translationRenderedNanos == 0L) {
                    caseState.translationRenderedNanos = renderedAtNanos;
                    LOGGER.info("VOICE_MULTIPLAYER_RENDERED: id={}, surface={}, kind=translation, delayMs={}",
                        caseState.spec.id(), surface, delayMs(caseState.receiveEndNanos, renderedAtNanos));
                }
            }
        }
    }

    public static void receivedEntityAudio(UUID speakerId, short[] audio) {
        if (!isListener() || audio == null) {
            return;
        }
        UUID expectedSpeaker = SPEAKER_UUID.get();
        if (expectedSpeaker != null && !expectedSpeaker.equals(speakerId)) {
            return;
        }
        synchronized (STATE_LOCK) {
            if (activeReceiveCase == null) {
                activeReceiveCase = nextReceiveCase();
                if (activeReceiveCase == null) {
                    return;
                }
                activeReceiveCase.firstReceiveNanos = System.nanoTime();
                LOGGER.info("VOICE_MULTIPLAYER_RECEIVE_START: id={}, speaker={}", activeReceiveCase.spec.id(), speakerId);
            }
            long now = System.nanoTime();
            activeReceiveCase.lastReceiveNanos = now;
            activeReceiveCase.receiveEndNanos = now;
            activeReceiveCase.receivedFrames++;
            activeReceiveCase.receivedSamples += audio.length;
            for (short sample : audio) {
                activeReceiveCase.receivedSumSquares += sample * (long) sample;
                activeReceiveCase.receivedPeak = Math.max(activeReceiveCase.receivedPeak, Math.abs((int) sample));
            }
            activeReceiveCase.receivedAudioFrames.add(audio.clone());
            lastReceiveNanos = now;
        }
    }

    private static void clientTick(Minecraft client) {
        long now = System.nanoTime();
        client.options.pauseOnLostFocus = false;
        if (isListener() && client.level != null && client.player != null && !tutorialSuppressed) {
            client.getTutorial().setStep(TutorialSteps.NONE);
            tutorialSuppressed = true;
        }
        if (client.level != null && client.player != null && client.gui.screen() instanceof PauseScreen) {
            client.gui.setScreen(null);
        }
        startDedicatedServerConnection(client);
        processScreenshotRequest(client);
        if (!isListener() || client.level == null || client.player == null) {
            return;
        }
        processCommandRequest(client);
        updateSpeakerUuid(client);
        if (now - lastCasePollNanos >= 200_000_000L) {
            lastCasePollNanos = now;
            loadCasesIfChanged(client);
        }
        applyPendingCases(client);
        observeModelState();
        closeReceiveWindowIfQuiet(now);
        logCaseResultsAfterSampling(now);
    }

    private static void startDedicatedServerConnection(Minecraft client) {
        if ((!isListener() && !isSpeaker()) || client.level != null || client.gui.screen() == null || connectStarted) {
            return;
        }
        if (client.gui.screen() instanceof ConnectScreen) {
            connectStarted = true;
            return;
        }
        connectStarted = true;
        ServerData server = new ServerData("Chatglot voice multiplayer", "localhost:25565", ServerData.Type.OTHER);
        LOGGER.info("VOICE_MULTIPLAYER_AUTO_CONNECT: role={}, address=localhost:25565", ROLE);
        ConnectScreen.startConnecting(client.gui.screen(), client, ServerAddress.parseString("localhost:25565"), server,
            false, null);
    }

    private static void processScreenshotRequest(Minecraft client) {
        if (!isListener() || client.level == null || client.player == null || client.gui.screen() != null
            || SCREENSHOT_FILE == null || !Files.isRegularFile(SCREENSHOT_FILE)) {
            return;
        }
        try {
            String request = Files.readString(SCREENSHOT_FILE, java.nio.charset.StandardCharsets.UTF_8).trim();
            if (request.isEmpty() || request.equals(lastScreenshotRequest)) {
                return;
            }
            String[] fields = request.split("\\t", 2);
            if (fields.length != 2) {
                LOGGER.warn("VOICE_MULTIPLAYER_SCREENSHOT_REQUEST_INVALID: {}", request);
                lastScreenshotRequest = request;
                return;
            }
            String id = fields[0].trim();
            Path destination = Path.of(fields[1].trim()).toAbsolutePath().normalize();
            Files.createDirectories(destination.getParent());
            lastScreenshotRequest = request;
            Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                try {
                    image.writeToFile(destination);
                    LOGGER.info("VOICE_MULTIPLAYER_SCREENSHOT_SAVED: id={}, file={}", id, destination);
                } catch (IOException failure) {
                    LOGGER.warn("VOICE_MULTIPLAYER_SCREENSHOT_FAILED: id={}, file={}", id, destination, failure);
                } finally {
                    image.close();
                }
            });
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_SCREENSHOT_REQUEST_FAILED: {}", failure.toString());
        }
    }

    private static void processCommandRequest(Minecraft client) {
        if (COMMAND_FILE == null || !Files.isRegularFile(COMMAND_FILE)) {
            return;
        }
        try {
            String request = Files.readString(COMMAND_FILE, java.nio.charset.StandardCharsets.UTF_8).trim();
            if (request.isEmpty() || request.equals(lastCommandRequest)) {
                return;
            }
            lastCommandRequest = request;
            new ChatScreen("", true).handleChatInput(request, true);
            LOGGER.info("VOICE_MULTIPLAYER_COMMAND_SUBMITTED: command={}", request);
        } catch (IOException | RuntimeException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_COMMAND_FAILED: {}", failure.toString());
        }
    }

    private static void loadCasesIfChanged(Minecraft client) {
        if (CASE_FILE == null || !Files.isRegularFile(CASE_FILE)) {
            return;
        }
        try {
            String contents = Files.readString(CASE_FILE, java.nio.charset.StandardCharsets.UTF_8);
            if (contents.equals(lastCaseFileContents)) {
                return;
            }
            for (CaseState previous : activeCases) {
                if (!previous.resultLogged && previous.spec.volume() <= 0.0D) {
                    previous.resultLogged = true;
                    boolean receivedAudio = previous.receivedFrames > 0;
                    boolean noCaption = previous.captionId == 0L;
                    boolean passed = receivedAudio && noCaption;
                    String reason = !receivedAudio ? "no_received_audio_frames"
                        : noCaption ? "muted_audio_received" : "caption_unexpected";
                    LOGGER.info("VOICE_MULTIPLAYER_RESULT: id={}, mode={}, caption={}, volume=0, "
                            + "pass={}, reason={}, rxFrames={}", previous.spec.id(), previous.spec.display(),
                        noCaption ? "none" : "present", passed, reason, previous.receivedFrames);
                }
            }
            lastCaseFileContents = contents;
            List<CaseSpec> specs = readCases(CASE_FILE);
            casesApplied = false;
            lastReadyCaseId = "";
            writeReadyFile("");
            if (specs.isEmpty()) {
                activeCases = List.of();
                return;
            }
            List<CaseState> states = new ArrayList<>(specs.size());
            for (CaseSpec spec : specs) {
                CaseState state = new CaseState(spec);
                CASE_ORDER.add(state);
                states.add(state);
            }
            activeCases = List.copyOf(states);
            receiveCaseIndex = 0;
            activeReceiveCase = null;
            lastReceiveNanos = 0L;
            LOGGER.info("VOICE_MULTIPLAYER_CASES_LOADED: ids={}", specs.stream().map(CaseSpec::id).toList());
        } catch (IOException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_CASE_FILE_ERROR: {}", failure.toString());
        }
    }

    private static void applyPendingCases(Minecraft client) {
        List<CaseState> states = activeCases;
        if (states.isEmpty() || !voiceChatConnected || VoicechatClient.PLAYER_VOLUME_CONFIG == null
            || !ChatglotRuntime.isInitialized()) {
            return;
        }
        updateSpeakerUuid(client);
        if (SPEAKER_UUID.get() == null) {
            return;
        }
        if (!casesApplied) {
            applyCases(client, states);
            casesApplied = true;
        }
        if (lastReadyCaseId.isEmpty()
            && ChatglotRuntime.get().voiceCaptionService().localSpeechModelStatus(MODEL_ID).state().name().equals("READY")) {
            String id = states.getFirst().spec.id();
            writeReadyFile(id);
            lastReadyCaseId = id;
            LOGGER.info("VOICE_MULTIPLAYER_LISTENER_READY: id={}, voiceChatConnected=true, localModel=READY", id);
        }
    }

    private static void applyCases(Minecraft client, List<CaseState> states) {
        // readCases validates these batch-wide settings before this method is called.
        CaseSpec first = states.getFirst().spec;
        if (!baseConfigReady) {
            stageModel();
            configureCaptionSettings();
            baseConfigReady = true;
        }

        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();
        config.voiceCaptionDisplay = first.display();
        config.voiceTranslate = true;
        config.voiceShowOriginal = true;
        config.voiceCaptionDurationSeconds = 30;
        config.voiceSpeechLanguage = "auto";
        runtime.configManager().save();
        runtime.voiceCaptionService().configure(config, LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage));
        runtime.voiceCaptionService().setWorld(client.level, client.level != null && client.player != null);

        if (first.clearCaptions()) {
            runtime.voiceCaptionService().captions().clear();
        }
        updateSpeakerUuid(client);
        UUID speakerId = SPEAKER_UUID.get();
        if (speakerId != null) {
            VoicechatClient.PLAYER_VOLUME_CONFIG.setVolume(speakerId, first.volume(), "Chatglot voice multiplayer check");
            VoicechatClient.PLAYER_VOLUME_CONFIG.saveSync();
        }
        orientCamera(client, first.camera());
        LOGGER.info("VOICE_MULTIPLAYER_CASES_READY: ids={}, display={}, speakerVolume={}, camera={}, "
                + "modelReady={}, targetLanguage={}, translationProvider={}",
            states.stream().map(state -> state.spec.id()).toList(), first.display(), first.volume(), first.camera(),
            runtime.voiceCaptionService().localSpeechModelStatus(MODEL_ID).state(), config.targetLanguage, config.provider);
    }

    private static void configureCaptionSettings() {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();
        config.enabled = true;
        config.voiceCaptionsEnabled = true;
        config.voiceRecognitionProvider = "local";
        config.voiceLocalModelId = MODEL_ID;
        config.voiceSpeechLanguage = "auto";
        config.targetLanguage = "JA";
        config.provider = "default";
        config.voiceTranslate = true;
        config.voiceShowOriginal = true;
        config.voiceCaptionDisplay = "above_head";
        config.voiceCaptionDurationSeconds = 30;
        runtime.configManager().save();
        runtime.voiceCaptionService().configure(config, LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage));
        runtime.voiceCaptionService().setWorld(Minecraft.getInstance().level, Minecraft.getInstance().level != null);
    }

    private static void stageModel() {
        if (modelStaged) {
            return;
        }
        modelStaged = true;
        String supplied = System.getProperty("chatglot.voice.gametest.model-dir", "").trim();
        if (supplied.isEmpty()) {
            LOGGER.warn("VOICE_MULTIPLAYER_MODEL_MISSING: set -Dchatglot.voice.gametest.model-dir to the external whisper-base directory.");
            return;
        }
        Path source = Path.of(supplied).toAbsolutePath().normalize();
        if (!containsModel(source)) {
            Path nested = source.resolve(MODEL_ID);
            if (containsModel(nested)) {
                source = nested;
            }
        }
        if (!containsModel(source)) {
            LOGGER.warn("VOICE_MULTIPLAYER_MODEL_MISSING: no complete whisper-base model in {}", source);
            return;
        }
        Path destination = FabricLoader.getInstance().getGameDir().resolve("chatglot/voice-models").resolve(MODEL_ID);
        try {
            Files.createDirectories(destination);
            try (var files = Files.list(source)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Files.copy(file, destination.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING);
                }
            }
            LOGGER.info("VOICE_MULTIPLAYER_MODEL_STAGED: source={}, destination={}", source, destination);
        } catch (IOException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_MODEL_STAGE_FAILED: {}", failure.toString());
        }
    }

    private static boolean containsModel(Path directory) {
        if (!Files.isDirectory(directory)) {
            return false;
        }
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(MODEL_ID).orElseThrow();
        return model.files().stream().allMatch(file -> Files.isRegularFile(directory.resolve(file.fileName())));
    }

    private static void updateSpeakerUuid(Minecraft client) {
        Player speaker = client.level.players().stream()
            .filter(player -> player.getName().getString().equals("Speaker"))
            .findFirst()
            .orElse(null);
        if (speaker != null) {
            SPEAKER_UUID.set(speaker.getUUID());
        }
    }

    private static void orientCamera(Minecraft client, String direction) {
        if ("away".equalsIgnoreCase(direction)) {
            client.player.setYRot(0.0F);
            client.player.setXRot(0.0F);
        } else if ("speaker".equalsIgnoreCase(direction)) {
            client.player.setYRot(180.0F);
            client.player.setXRot(0.0F);
        }
    }

    private static void observeModelState() {
        if (!ChatglotRuntime.isInitialized()) {
            return;
        }
        String current = ChatglotRuntime.get().voiceCaptionService().localSpeechModelStatus(MODEL_ID).state().name();
        if (!current.equals(lastModelStatus)) {
            lastModelStatus = current;
            LOGGER.info("VOICE_MULTIPLAYER_MODEL_STATE: {}", current);
        }
    }

    private static void closeReceiveWindowIfQuiet(long now) {
        synchronized (STATE_LOCK) {
            CaseState state = activeReceiveCase;
            long last = lastReceiveNanos;
            if (state == null || last == 0L || now - last < 200_000_000L) {
                return;
            }
            state.receiveEndNanos = last;
            activeReceiveCase = null;
            receiveCaseIndex++;
            double audioRms = state.receivedSamples == 0 ? 0.0D
                : Math.sqrt(state.receivedSumSquares / (double) state.receivedSamples);
            LOGGER.info("VOICE_MULTIPLAYER_RECEIVE_END: id={}, frames={}, samples={}, pcmRms={}, pcmPeak={}, rxWindowMs={}",
                state.spec.id(), state.receivedFrames, state.receivedSamples,
                String.format(Locale.ROOT, "%.2f", audioRms), state.receivedPeak,
                delayMs(state.firstReceiveNanos, state.receiveEndNanos));
            saveReceivedAudio(state);
        }
    }

    private static void saveReceivedAudio(CaseState state) {
        if (RECEIVE_CAPTURE_DIR == null || state.receivedSamples == 0) {
            return;
        }
        try {
            Files.createDirectories(RECEIVE_CAPTURE_DIR);
            ByteBuffer pcm = ByteBuffer.allocate(state.receivedSamples * Short.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            for (short[] frame : state.receivedAudioFrames) {
                for (short sample : frame) {
                    pcm.putShort(sample);
                }
            }
            AudioFormat format = new AudioFormat(48_000.0F, 16, 1, true, false);
            Path destination = RECEIVE_CAPTURE_DIR.resolve(state.spec.id() + ".wav");
            try (AudioInputStream stream = new AudioInputStream(
                new ByteArrayInputStream(pcm.array()), format, state.receivedSamples
            )) {
                AudioSystem.write(stream, javax.sound.sampled.AudioFileFormat.Type.WAVE, destination.toFile());
            }
            LOGGER.info("VOICE_MULTIPLAYER_RECEIVE_AUDIO_SAVED: id={}, file={}, samples={}",
                state.spec.id(), destination, state.receivedSamples);
        } catch (IOException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_RECEIVE_AUDIO_SAVE_FAILED: id={}, error={}",
                state.spec.id(), failure.toString());
        }
    }

    private static CaseState nextReceiveCase() {
        List<CaseState> states = activeCases;
        while (receiveCaseIndex < states.size()) {
            CaseState candidate = states.get(receiveCaseIndex);
            if (candidate.receivedFrames == 0) {
                return candidate;
            }
            receiveCaseIndex++;
        }
        return null;
    }

    private static CaseState nextCaseWithAudio() {
        for (CaseState state : activeCases) {
            if (state.receivedFrames > 0 && state.captionId == 0L && state.spec.volume() > 0.0D) {
                return state;
            }
        }
        return null;
    }

    private static void logCaseResultsAfterSampling(long now) {
        synchronized (STATE_LOCK) {
            for (CaseState state : CASE_ORDER) {
                if (state.resultLogged || state.translationNanos == 0L || state.recognitionFinishedNanos == 0L
                    || now - state.recognitionFinishedNanos < 3_000_000_000L) {
                    continue;
                }
                logCaseResultIfReady(state, true);
            }
        }
    }

    private static void logCaseResultIfReady(CaseState state, boolean includeAfterSamples) {
        if (!includeAfterSamples || state.resultLogged || state.translationNanos == 0L
            || state.recognitionFinishedNanos == 0L) {
            return;
        }
        state.resultLogged = true;
        String beforeSpeech = frameStats(state.firstReceiveNanos - 3_000_000_000L, state.firstReceiveNanos);
        String receiving = frameStats(state.firstReceiveNanos, state.receiveEndNanos);
        String recognizing = frameStats(state.recognitionStartedNanos, state.recognitionFinishedNanos);
        String afterRecognition = frameStats(
            state.recognitionFinishedNanos, state.recognitionFinishedNanos + 3_000_000_000L
        );
        boolean exact = normalize(state.spec.expected()).equals(normalize(state.transcript));
        LOGGER.info("VOICE_MULTIPLAYER_RESULT: id={}, mode={}, audio={}, reference='{}', transcript='{}', "
                + "translation='{}', exactMatch={}, wer={}, cer={}, rxFrames={}, rxDelayMs={}, recognitionMs={}, "
                + "translationDelayMs={}, transcriptToTranslationDisplayMs={}, translationCache={}, "
                + "renderSurface={}, transcriptRenderDelayMs={}, translationRenderDelayMs={}, "
                + "frameStatsBeforeSpeech={}, frameStatsReceiving={}, frameStatsRecognition={}, frameStatsAfterRecognition={}",
            state.spec.id(), state.spec.display(), state.spec.audio().getFileName(), state.spec.expected(), state.transcript,
            state.translation, exact, errorRate(state.spec.expected(), state.transcript, false),
            errorRate(state.spec.expected(), state.transcript, true), state.receivedFrames,
            delayMs(state.receiveEndNanos, state.transcriptNanos),
            state.recognitionNanos == 0L ? "unmatched" : state.recognitionNanos / 1_000_000.0D,
            state.translation.equals("(same language)") ? "n/a" : delayMs(state.receiveEndNanos, state.translationNanos),
            state.translation.equals("(same language)") ? "n/a"
                : delayMs(state.transcriptRenderedNanos, state.translationRenderedNanos),
            state.translationCacheLookupSeen ? (state.translationCacheHit ? "HIT" : "MISS") : "unknown",
            state.renderSurface == null ? "n/a" : state.renderSurface,
            state.transcriptRenderedNanos == 0L ? "n/a" : delayMs(state.receiveEndNanos, state.transcriptRenderedNanos),
            state.translation.equals("(same language)") || state.translationRenderedNanos == 0L
                ? "n/a" : delayMs(state.receiveEndNanos, state.translationRenderedNanos),
            beforeSpeech, receiving, recognizing, afterRecognition);
    }

    private static void addRecognitionWindow(String text, RecognitionTiming timing) {
        CaseState state = CASE_ORDER.stream()
            .filter(candidate -> candidate.transcript != null && normalize(candidate.transcript).equals(normalize(text)))
            .findFirst()
            .orElse(null);
        if (state != null) {
            state.recognitionNanos = timing.elapsedNanos;
            state.recognitionStartedNanos = timing.startedAtNanos;
            state.recognitionFinishedNanos = timing.finishedAtNanos;
        }
    }

    private static RecognitionTiming takeRecognitionTiming(String text) {
        ArrayDeque<RecognitionTiming> timings = RECOGNITION_TIMINGS.get(normalize(text));
        if (timings == null) {
            return null;
        }
        synchronized (timings) {
            return timings.pollFirst();
        }
    }

    private static boolean isSpeakerCaption(VoiceCaption caption) {
        UUID speaker = SPEAKER_UUID.get();
        return caption.entityId() != null && (speaker == null || speaker.equals(caption.entityId()));
    }

    private static void writeReadyFile(String caseId) {
        if (READY_FILE == null) {
            return;
        }
        try {
            Files.createDirectories(READY_FILE.getParent());
            Files.writeString(READY_FILE, caseId + System.lineSeparator(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException failure) {
            LOGGER.warn("VOICE_MULTIPLAYER_READY_FILE_ERROR: {}", failure.toString());
        }
    }

    private static String frameStats(long start, long end) {
        if (start <= 0L || end < start) {
            return "n/a";
        }
        List<Long> intervals = FRAME_TIME_SAMPLES.stream()
            .filter(sample -> sample.nanos() >= start && sample.nanos() <= end)
            .map(FrameTimeSample::durationNanos)
            .sorted()
            .toList();
        if (intervals.isEmpty()) {
            return "n/a";
        }
        double averageMillis = intervals.stream().mapToLong(Long::longValue).average().orElse(0L) / 1_000_000.0D;
        double medianMillis = percentileMillis(intervals, 0.50D);
        double p99Millis = percentileMillis(intervals, 0.99D);
        double maximumMillis = intervals.getLast() / 1_000_000.0D;
        return String.format(Locale.ROOT,
            "fpsAvg=%.1f/fpsMin=%.1f, frameMsAvg=%.2f/median=%.2f/p99=%.2f/max=%.2f/n=%d",
            averageMillis <= 0.0D ? 0.0D : 1_000.0D / averageMillis,
            maximumMillis <= 0.0D ? 0.0D : 1_000.0D / maximumMillis,
            averageMillis, medianMillis, p99Millis, maximumMillis, intervals.size());
    }

    private static double percentileMillis(List<Long> sortedIntervals, double percentile) {
        double position = (sortedIntervals.size() - 1) * percentile;
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        double fraction = position - lower;
        return (sortedIntervals.get(lower) * (1.0D - fraction) + sortedIntervals.get(upper) * fraction)
            / 1_000_000.0D;
    }

    private static double errorRate(String reference, String hypothesis, boolean characters) {
        List<String> expected = errorUnits(reference, characters);
        List<String> actual = errorUnits(hypothesis, characters);
        if (expected.isEmpty()) {
            return actual.isEmpty() ? 0.0D : 1.0D;
        }
        int[] previous = new int[actual.size() + 1];
        for (int column = 0; column <= actual.size(); column++) {
            previous[column] = column;
        }
        for (int row = 1; row <= expected.size(); row++) {
            int[] current = new int[actual.size() + 1];
            current[0] = row;
            for (int column = 1; column <= actual.size(); column++) {
                int substitution = previous[column - 1]
                    + (expected.get(row - 1).equals(actual.get(column - 1)) ? 0 : 1);
                current[column] = Math.min(Math.min(previous[column] + 1, current[column - 1] + 1), substitution);
            }
            previous = current;
        }
        return previous[actual.size()] / (double) expected.size();
    }

    private static List<String> errorUnits(String text, boolean characters) {
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            return List.of();
        }
        return characters
            ? normalized.replace(" ", "").codePoints()
                .mapToObj(codePoint -> new String(Character.toChars(codePoint))).toList()
            : List.of(normalized.split(" "));
    }

    private static double delayMs(long start, long end) {
        return start <= 0L || end < start ? -1.0D : (end - start) / 1_000_000.0D;
    }

    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim().replaceAll("\\s+", " ");
    }

    private static Path configuredPath(String property) {
        String value = System.getProperty(property, "").trim();
        return value.isEmpty() ? null : Path.of(value).toAbsolutePath().normalize();
    }

    public record CaseSpec(
        String id,
        String display,
        double volume,
        String camera,
        String expected,
        Path audio,
        long gapAfterMillis,
        boolean clearCaptions
    ) {
        private static CaseSpec parse(String line) {
            String[] fields = line.split("\\t", -1);
            if (fields.length < 7) {
                throw new IllegalArgumentException("Expected 7 tab-separated fields per voice multiplayer case: " + line);
            }
            return new CaseSpec(fields[0].trim(), fields[1].trim(), Double.parseDouble(fields[2].trim()),
                fields[3].trim(), fields[4], Path.of(fields[5].trim()).toAbsolutePath().normalize(),
                Long.parseLong(fields[6].trim()), fields.length > 7 && Boolean.parseBoolean(fields[7].trim()));
        }
    }

    private static final class CaseState {
        private final CaseSpec spec;
        private volatile long firstReceiveNanos;
        private volatile long lastReceiveNanos;
        private volatile long receiveEndNanos;
        private volatile int receivedFrames;
        private volatile int receivedSamples;
        private volatile long receivedSumSquares;
        private volatile int receivedPeak;
        private volatile long captionId;
        private volatile long transcriptNanos;
        private volatile long translationNanos;
        private volatile long recognitionNanos;
        private volatile long recognitionStartedNanos;
        private volatile long recognitionFinishedNanos;
        private volatile long transcriptRenderedNanos;
        private volatile long translationRenderedNanos;
        private volatile String transcript;
        private volatile String translation;
        private volatile String sourceLanguage;
        private volatile String renderSurface;
        private volatile boolean transcriptMatches;
        private volatile boolean translationCacheLookupSeen;
        private volatile boolean translationCacheHit;
        private volatile boolean resultLogged;
        private final List<short[]> receivedAudioFrames = new ArrayList<>();

        private CaseState(CaseSpec spec) {
            this.spec = spec;
        }
    }

    private record FrameTimeSample(long nanos, long durationNanos) {
    }

    private record RecognitionTiming(long startedAtNanos, long finishedAtNanos, long elapsedNanos) {
    }
}
