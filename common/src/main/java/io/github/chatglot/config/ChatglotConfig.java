package io.github.chatglot.config;

import java.util.Locale;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

public class ChatglotConfig {
    public static final String DEFAULT_TRANSLATE_BUTTON_LABEL = "✍";
    public static final String LEGACY_TRANSLATE_BUTTON_LABEL = "✍️";
    public static final String DEFAULT_PROVIDER = "default";
    public static final int CURRENT_CONFIG_VERSION = 1;
    public static final int TRANSLATION_CACHE_MIN_ENTRIES = 100;
    public static final int TRANSLATION_CACHE_MAX_ENTRIES = 50000;
    public static final String CODEX_DEFAULT_MODEL = "gpt-5.6-luna";
    public static final String OPENAI_DEFAULT_MODEL = "gpt-5.6-luna";
    private static final String LEGACY_OPENAI_DEFAULT_MODEL = "gpt-5-nano";
    public static final String OPENAI_COMPATIBLE_DEFAULT_BASE_URL = "http://127.0.0.1:11434/v1";
    public static final String OPENAI_COMPATIBLE_PROTOCOL_OPEN_RESPONSES = "openresponses";
    public static final String OPENAI_COMPATIBLE_PROTOCOL_CHAT_COMPLETIONS = "chat_completions";
    public static final String GEMINI_DEFAULT_MODEL = "gemini-flash-latest";
    public static final String VOICE_API_DEFAULT_BASE_URL = "https://api.openai.com/v1";
    public static final String VOICE_API_DEFAULT_MODEL = "gpt-4o-mini-transcribe";
    public static final String ANTHROPIC_DEFAULT_MODEL = "claude-haiku-4-5";
    public static final String AZURE_TRANSLATOR_DEFAULT_ENDPOINT = "https://api.cognitive.microsofttranslator.com";
    public static final int LOCAL_BACKEND_DEFAULT_PORT = 17870;
    public static final String LOCAL_BACKEND_DEFAULT_MODEL_ALIAS = "translategemma";
    public static final String LOCAL_BACKEND_DEFAULT_MODEL_FILE_NAME = "translategemma-4b-it.Q4_K_M.gguf";
    public static final String LOCAL_BACKEND_DEFAULT_MODEL_URL =
        "https://huggingface.co/mradermacher/translategemma-4b-it-GGUF/resolve/main/translategemma-4b-it.Q4_K_M.gguf?download=true";

    public static final String CODEX_REASONING_EFFORT_LOW = "low";
    public static final String CODEX_REASONING_EFFORT_MEDIUM = "medium";
    public static final String CODEX_REASONING_EFFORT_HIGH = "high";
    public static final String CODEX_REASONING_EFFORT_EXTRA_HIGH = "xhigh";

    public boolean enabled = true;
    public int configVersion = CURRENT_CONFIG_VERSION;
    public boolean appendTranslateButton = true;
    public String translateButtonLabel = DEFAULT_TRANSLATE_BUTTON_LABEL;

    public boolean autoTranslateEnabled = false;
    public boolean autoTranslateEnabledWhenSupported = false;
    public boolean overwriteOriginalWithTranslation = false;
    public boolean showTranslationPrefix = true;
    public boolean preserveLeadingSpeakerPrefix = true;
    public boolean preserveTextStyles = true;
    public boolean showBookTranslateButton = true;
    public String targetLanguage = "EN";
    public String outgoingTargetLanguage = "en";
    public List<String> recentOutgoingLanguages = new ArrayList<>();
    public boolean showSourceLanguageTag = true;

    public String provider = DEFAULT_PROVIDER;
    public boolean useSharedAppDataSettings = false;

    public String deeplApiKey = "";
    public boolean deeplUseFreeApi = true;
    public String googleTranslateApiKey = "";
    public String gasWebAppUrl = "";

    public String codexTokenFile = "";
    public String codexModel = CODEX_DEFAULT_MODEL;
    public String codexReasoningEffort = CODEX_REASONING_EFFORT_LOW;
    public String codexReasoningSummary = "auto";

    public String openaiApiKey = "";
    public String openaiModel = OPENAI_DEFAULT_MODEL;

    public String openaiCompatibleBaseUrl = OPENAI_COMPATIBLE_DEFAULT_BASE_URL;
    public String openaiCompatibleProtocol = OPENAI_COMPATIBLE_PROTOCOL_OPEN_RESPONSES;
    public String openaiCompatibleApiKey = "";
    public String openaiCompatibleModel = "";
    /**
     * Optional OpenAI-style reasoning effort for the compatible API. Blank sends nothing; "none" asks
     * providers that support it (for example DeepSeek) to answer without thinking, which cuts latency.
     */
    public String openaiCompatibleReasoningEffort = "";

    public String geminiApiKey = "";
    public String geminiModel = GEMINI_DEFAULT_MODEL;

    public boolean voiceCaptionsEnabled = false;
    public String voiceRecognitionProvider = "local";
    public String voiceLocalModelId = "whisper-base";
    // Local recognizer slots to run at once: 0 selects the automatic rule, otherwise 1-4.
    public int voiceLocalMaxEngines = 0;
    public String voiceSpeechLanguage = "auto";
    public String voiceApiBaseUrl = VOICE_API_DEFAULT_BASE_URL;
    public String voiceApiKey = "";
    public String voiceApiModel = VOICE_API_DEFAULT_MODEL;
    public String voiceGeminiModel = GEMINI_DEFAULT_MODEL;
    // above_head: HUD only for speakers that are not rendered; above_head_only: never in the HUD;
    // above_head_and_hud: both; hud_only: HUD only.
    public String voiceCaptionDisplay = "above_head";
    public int voiceCaptionDurationSeconds = 6;
    public boolean voiceShowOriginal = true;
    public boolean voiceTranslate = true;

    public String anthropicApiKey = "";
    public String anthropicModel = ANTHROPIC_DEFAULT_MODEL;

    public String azureTranslatorApiKey = "";
    public String azureTranslatorRegion = "";
    public String azureTranslatorEndpoint = AZURE_TRANSLATOR_DEFAULT_ENDPOINT;

    public String localBackendBaseUrl = "";
    public int localBackendPort = LOCAL_BACKEND_DEFAULT_PORT;
    public String localBackendSharedDirectory = "";
    public String localBackendCommand = "";
    public String localModelPath = "";
    public String localModelAlias = LOCAL_BACKEND_DEFAULT_MODEL_ALIAS;
    public String localModelFileName = LOCAL_BACKEND_DEFAULT_MODEL_FILE_NAME;
    public String localModelDownloadUrl = LOCAL_BACKEND_DEFAULT_MODEL_URL;

    public int requestTimeoutSeconds = 45;
    public int maxConcurrentTranslations = 1;
    public boolean translationCacheEnabled = true;
    public int translationCacheMaxEntries = 5000;

    public ChatglotConfig copy() {
        ChatglotConfig copy = new ChatglotConfig();
        copy.enabled = enabled;
        copy.configVersion = configVersion;
        copy.appendTranslateButton = appendTranslateButton;
        copy.translateButtonLabel = translateButtonLabel;
        copy.autoTranslateEnabled = autoTranslateEnabled;
        copy.autoTranslateEnabledWhenSupported = autoTranslateEnabledWhenSupported;
        copy.overwriteOriginalWithTranslation = overwriteOriginalWithTranslation;
        copy.showTranslationPrefix = showTranslationPrefix;
        copy.preserveLeadingSpeakerPrefix = preserveLeadingSpeakerPrefix;
        copy.preserveTextStyles = preserveTextStyles;
        copy.showBookTranslateButton = showBookTranslateButton;
        copy.targetLanguage = targetLanguage;
        copy.outgoingTargetLanguage = outgoingTargetLanguage;
        copy.recentOutgoingLanguages = recentOutgoingLanguages == null
            ? new ArrayList<>()
            : new ArrayList<>(recentOutgoingLanguages);
        copy.showSourceLanguageTag = showSourceLanguageTag;
        copy.provider = provider;
        copy.useSharedAppDataSettings = useSharedAppDataSettings;
        copy.deeplApiKey = deeplApiKey;
        copy.deeplUseFreeApi = deeplUseFreeApi;
        copy.googleTranslateApiKey = googleTranslateApiKey;
        copy.gasWebAppUrl = gasWebAppUrl;
        copy.codexTokenFile = codexTokenFile;
        copy.codexModel = codexModel;
        copy.codexReasoningEffort = codexReasoningEffort;
        copy.codexReasoningSummary = codexReasoningSummary;
        copy.openaiApiKey = openaiApiKey;
        copy.openaiModel = openaiModel;
        copy.openaiCompatibleBaseUrl = openaiCompatibleBaseUrl;
        copy.openaiCompatibleProtocol = openaiCompatibleProtocol;
        copy.openaiCompatibleApiKey = openaiCompatibleApiKey;
        copy.openaiCompatibleModel = openaiCompatibleModel;
        copy.openaiCompatibleReasoningEffort = openaiCompatibleReasoningEffort;
        copy.geminiApiKey = geminiApiKey;
        copy.geminiModel = geminiModel;
        copy.voiceCaptionsEnabled = voiceCaptionsEnabled;
        copy.voiceRecognitionProvider = voiceRecognitionProvider;
        copy.voiceLocalModelId = voiceLocalModelId;
        copy.voiceLocalMaxEngines = voiceLocalMaxEngines;
        copy.voiceSpeechLanguage = voiceSpeechLanguage;
        copy.voiceApiBaseUrl = voiceApiBaseUrl;
        copy.voiceApiKey = voiceApiKey;
        copy.voiceApiModel = voiceApiModel;
        copy.voiceGeminiModel = voiceGeminiModel;
        copy.voiceCaptionDisplay = voiceCaptionDisplay;
        copy.voiceCaptionDurationSeconds = voiceCaptionDurationSeconds;
        copy.voiceShowOriginal = voiceShowOriginal;
        copy.voiceTranslate = voiceTranslate;
        copy.anthropicApiKey = anthropicApiKey;
        copy.anthropicModel = anthropicModel;
        copy.azureTranslatorApiKey = azureTranslatorApiKey;
        copy.azureTranslatorRegion = azureTranslatorRegion;
        copy.azureTranslatorEndpoint = azureTranslatorEndpoint;
        copy.localBackendBaseUrl = localBackendBaseUrl;
        copy.localBackendPort = localBackendPort;
        copy.localBackendSharedDirectory = localBackendSharedDirectory;
        copy.localBackendCommand = localBackendCommand;
        copy.localModelPath = localModelPath;
        copy.localModelAlias = localModelAlias;
        copy.localModelFileName = localModelFileName;
        copy.localModelDownloadUrl = localModelDownloadUrl;
        copy.requestTimeoutSeconds = requestTimeoutSeconds;
        copy.maxConcurrentTranslations = maxConcurrentTranslations;
        copy.translationCacheEnabled = translationCacheEnabled;
        copy.translationCacheMaxEntries = translationCacheMaxEntries;
        return copy;
    }

    public void applySharedSettingsFrom(ChatglotConfig other) {
        if (other == null) {
            return;
        }

        enabled = other.enabled;
        configVersion = other.configVersion;
        appendTranslateButton = other.appendTranslateButton;
        translateButtonLabel = other.translateButtonLabel;
        autoTranslateEnabled = other.autoTranslateEnabled;
        autoTranslateEnabledWhenSupported = other.autoTranslateEnabledWhenSupported;
        overwriteOriginalWithTranslation = other.overwriteOriginalWithTranslation;
        showTranslationPrefix = other.showTranslationPrefix;
        preserveLeadingSpeakerPrefix = other.preserveLeadingSpeakerPrefix;
        preserveTextStyles = other.preserveTextStyles;
        showBookTranslateButton = other.showBookTranslateButton;
        targetLanguage = other.targetLanguage;
        outgoingTargetLanguage = other.outgoingTargetLanguage;
        recentOutgoingLanguages = other.recentOutgoingLanguages == null
            ? new ArrayList<>()
            : new ArrayList<>(other.recentOutgoingLanguages);
        showSourceLanguageTag = other.showSourceLanguageTag;
        provider = other.provider;
        deeplApiKey = other.deeplApiKey;
        deeplUseFreeApi = other.deeplUseFreeApi;
        googleTranslateApiKey = other.googleTranslateApiKey;
        gasWebAppUrl = other.gasWebAppUrl;
        codexTokenFile = other.codexTokenFile;
        codexModel = other.codexModel;
        codexReasoningEffort = other.codexReasoningEffort;
        codexReasoningSummary = other.codexReasoningSummary;
        openaiApiKey = other.openaiApiKey;
        openaiModel = other.openaiModel;
        openaiCompatibleBaseUrl = other.openaiCompatibleBaseUrl;
        openaiCompatibleProtocol = other.openaiCompatibleProtocol;
        openaiCompatibleApiKey = other.openaiCompatibleApiKey;
        openaiCompatibleModel = other.openaiCompatibleModel;
        openaiCompatibleReasoningEffort = other.openaiCompatibleReasoningEffort;
        geminiApiKey = other.geminiApiKey;
        geminiModel = other.geminiModel;
        voiceCaptionsEnabled = other.voiceCaptionsEnabled;
        voiceRecognitionProvider = other.voiceRecognitionProvider;
        voiceLocalModelId = other.voiceLocalModelId;
        voiceLocalMaxEngines = other.voiceLocalMaxEngines;
        voiceSpeechLanguage = other.voiceSpeechLanguage;
        voiceApiBaseUrl = other.voiceApiBaseUrl;
        voiceApiKey = other.voiceApiKey;
        voiceApiModel = other.voiceApiModel;
        voiceGeminiModel = other.voiceGeminiModel;
        voiceCaptionDisplay = other.voiceCaptionDisplay;
        voiceCaptionDurationSeconds = other.voiceCaptionDurationSeconds;
        voiceShowOriginal = other.voiceShowOriginal;
        voiceTranslate = other.voiceTranslate;
        anthropicApiKey = other.anthropicApiKey;
        anthropicModel = other.anthropicModel;
        azureTranslatorApiKey = other.azureTranslatorApiKey;
        azureTranslatorRegion = other.azureTranslatorRegion;
        azureTranslatorEndpoint = other.azureTranslatorEndpoint;
        localBackendBaseUrl = other.localBackendBaseUrl;
        localBackendPort = other.localBackendPort;
        localBackendSharedDirectory = other.localBackendSharedDirectory;
        localBackendCommand = other.localBackendCommand;
        localModelPath = other.localModelPath;
        localModelAlias = other.localModelAlias;
        localModelFileName = other.localModelFileName;
        localModelDownloadUrl = other.localModelDownloadUrl;
        requestTimeoutSeconds = other.requestTimeoutSeconds;
        maxConcurrentTranslations = other.maxConcurrentTranslations;
        translationCacheEnabled = other.translationCacheEnabled;
        translationCacheMaxEntries = other.translationCacheMaxEntries;
    }

    public ChatglotConfig extractSharedSettings() {
        ChatglotConfig copy = new ChatglotConfig();
        copy.applySharedSettingsFrom(this);
        copy.sanitize();
        return copy;
    }

    public void clearSharedSettings() {
        boolean useShared = useSharedAppDataSettings;
        applySharedSettingsFrom(new ChatglotConfig());
        useSharedAppDataSettings = useShared;
    }

    public static String normalizeCodexReasoningEffort(String effort) {
        if (effort == null || effort.isBlank()) {
            return CODEX_REASONING_EFFORT_LOW;
        }

        return switch (effort.trim().toLowerCase(Locale.ROOT)) {
            case CODEX_REASONING_EFFORT_LOW, "none", "minimal" -> CODEX_REASONING_EFFORT_LOW;
            case CODEX_REASONING_EFFORT_MEDIUM -> CODEX_REASONING_EFFORT_MEDIUM;
            case CODEX_REASONING_EFFORT_HIGH -> CODEX_REASONING_EFFORT_HIGH;
            case CODEX_REASONING_EFFORT_EXTRA_HIGH, "extra high", "extra_high", "extra-high", "extrahigh" -> CODEX_REASONING_EFFORT_EXTRA_HIGH;
            default -> CODEX_REASONING_EFFORT_LOW;
        };
    }

    /**
     * Keeps a compatible-API reasoning effort only when it is an OpenAI-style word this mod is willing to
     * forward. Anything else becomes blank, which means "do not send the field at all".
     */
    public static String normalizeCompatibleReasoningEffort(String effort) {
        if (effort == null) {
            return "";
        }

        return switch (effort.trim().toLowerCase(Locale.ROOT)) {
            case "none", "minimal", "low", "medium", "high", "xhigh" -> effort.trim().toLowerCase(Locale.ROOT);
            case "false", "off", "disabled", "no" -> "none";
            default -> "";
        };
    }

    public void sanitize() {
        if (
            translateButtonLabel == null
                || translateButtonLabel.isBlank()
                || LEGACY_TRANSLATE_BUTTON_LABEL.equals(translateButtonLabel)
        ) {
            translateButtonLabel = DEFAULT_TRANSLATE_BUTTON_LABEL;
        }
        if (autoTranslateEnabled) {
            autoTranslateEnabledWhenSupported = true;
        }
        if (targetLanguage == null || targetLanguage.isBlank()) {
            targetLanguage = "EN";
        }
        targetLanguage = targetLanguage.trim().toUpperCase(Locale.ROOT);
        if (outgoingTargetLanguage == null || outgoingTargetLanguage.isBlank()) {
            outgoingTargetLanguage = "en";
        }
        outgoingTargetLanguage = normalizeOutgoingLanguage(outgoingTargetLanguage);
        LinkedHashSet<String> recentLanguages = new LinkedHashSet<>();
        if (recentOutgoingLanguages != null) {
            for (String language : recentOutgoingLanguages) {
                if (language != null && !language.isBlank()) {
                    recentLanguages.add(normalizeOutgoingLanguage(language));
                    if (recentLanguages.size() == 5) {
                        break;
                    }
                }
            }
        }
        recentOutgoingLanguages = new ArrayList<>(recentLanguages);

        if (provider == null || provider.isBlank()) {
            provider = DEFAULT_PROVIDER;
        }
        provider = provider.trim().toLowerCase(Locale.ROOT);
        // Preserve settings written by the initial development build while exposing the clearer custom_llm ID.
        if ("openai_compatible".equals(provider)) {
            provider = "custom_llm";
        }
        // google_web is only the internal implementation behind "default", not a user-selectable
        // provider. Fold it back so the settings UI and saved config only ever show "default".
        if ("google_web".equals(provider)) {
            provider = DEFAULT_PROVIDER;
        }
        switch (provider) {
            case "default", "deepl", "google", "gas", "codex", "openai", "custom_llm", "gemini", "anthropic", "azure", "translategemma_local" -> {
            }
            default -> provider = DEFAULT_PROVIDER;
        }

        if (codexModel == null || codexModel.isBlank()) {
            codexModel = CODEX_DEFAULT_MODEL;
        }
        codexModel = codexModel.trim();

        if (codexReasoningEffort == null || codexReasoningEffort.isBlank()) {
            codexReasoningEffort = CODEX_REASONING_EFFORT_LOW;
        }
        codexReasoningEffort = normalizeCodexReasoningEffort(codexReasoningEffort);

        if (requestTimeoutSeconds < 5) {
            requestTimeoutSeconds = 5;
        }
        if (requestTimeoutSeconds > 240) {
            requestTimeoutSeconds = 240;
        }
        if (maxConcurrentTranslations < 1) {
            maxConcurrentTranslations = 1;
        }
        if (maxConcurrentTranslations > 16) {
            maxConcurrentTranslations = 16;
        }
        translationCacheMaxEntries = Math.max(
            TRANSLATION_CACHE_MIN_ENTRIES,
            Math.min(TRANSLATION_CACHE_MAX_ENTRIES, translationCacheMaxEntries)
        );

        if (deeplApiKey == null) {
            deeplApiKey = "";
        }
        if (googleTranslateApiKey == null) {
            googleTranslateApiKey = "";
        }
        if (gasWebAppUrl == null) {
            gasWebAppUrl = "";
        }
        gasWebAppUrl = gasWebAppUrl.trim();
        if (codexTokenFile == null) {
            codexTokenFile = "";
        }
        if (openaiApiKey == null) {
            openaiApiKey = "";
        }
        if (
            openaiModel == null
                || openaiModel.isBlank()
                || LEGACY_OPENAI_DEFAULT_MODEL.equalsIgnoreCase(openaiModel.trim())
        ) {
            openaiModel = OPENAI_DEFAULT_MODEL;
        }
        openaiModel = openaiModel.trim();

        if (openaiCompatibleBaseUrl == null || openaiCompatibleBaseUrl.isBlank()) {
            openaiCompatibleBaseUrl = OPENAI_COMPATIBLE_DEFAULT_BASE_URL;
        }
        openaiCompatibleBaseUrl = openaiCompatibleBaseUrl.trim().replaceAll("/+$", "");
        if (openaiCompatibleProtocol == null) {
            openaiCompatibleProtocol = OPENAI_COMPATIBLE_PROTOCOL_OPEN_RESPONSES;
        }
        openaiCompatibleProtocol = switch (openaiCompatibleProtocol.trim().toLowerCase(Locale.ROOT)) {
            case OPENAI_COMPATIBLE_PROTOCOL_CHAT_COMPLETIONS -> OPENAI_COMPATIBLE_PROTOCOL_CHAT_COMPLETIONS;
            default -> OPENAI_COMPATIBLE_PROTOCOL_OPEN_RESPONSES;
        };
        if (openaiCompatibleApiKey == null) {
            openaiCompatibleApiKey = "";
        }
        if (openaiCompatibleModel == null) {
            openaiCompatibleModel = "";
        }
        openaiCompatibleApiKey = openaiCompatibleApiKey.trim();
        openaiCompatibleModel = openaiCompatibleModel.trim();
        openaiCompatibleReasoningEffort = normalizeCompatibleReasoningEffort(openaiCompatibleReasoningEffort);

        if (geminiApiKey == null) {
            geminiApiKey = "";
        }
        if (geminiModel == null || geminiModel.isBlank()) {
            geminiModel = GEMINI_DEFAULT_MODEL;
        }
        geminiModel = geminiModel.trim();

        if (voiceRecognitionProvider == null) {
            voiceRecognitionProvider = "local";
        }
        voiceRecognitionProvider = switch (voiceRecognitionProvider.trim().toLowerCase(Locale.ROOT)) {
            case "openai_compatible", "gemini" -> voiceRecognitionProvider.trim().toLowerCase(Locale.ROOT);
            default -> "local";
        };
        if (voiceLocalModelId == null || voiceLocalModelId.isBlank()) {
            voiceLocalModelId = "whisper-base";
        } else {
            voiceLocalModelId = voiceLocalModelId.trim();
        }
        // 0 keeps the automatic rule; an explicit pool size is limited to the supported range.
        voiceLocalMaxEngines = Math.clamp(voiceLocalMaxEngines, 0, 4);
        if (voiceSpeechLanguage == null || voiceSpeechLanguage.isBlank()) {
            voiceSpeechLanguage = "auto";
        }
        voiceSpeechLanguage = voiceSpeechLanguage.trim().toLowerCase(Locale.ROOT);
        if (!"auto".equals(voiceSpeechLanguage) && !voiceSpeechLanguage.matches("[a-z]{2,3}([-_][a-zA-Z0-9]{2,8})?")) {
            voiceSpeechLanguage = "auto";
        }
        if (voiceApiBaseUrl == null || voiceApiBaseUrl.isBlank()) {
            voiceApiBaseUrl = VOICE_API_DEFAULT_BASE_URL;
        }
        voiceApiBaseUrl = voiceApiBaseUrl.trim().replaceAll("/+$", "");
        if (voiceApiKey == null) {
            voiceApiKey = "";
        }
        voiceApiKey = voiceApiKey.trim();
        if (voiceApiModel == null || voiceApiModel.isBlank()) {
            voiceApiModel = VOICE_API_DEFAULT_MODEL;
        }
        voiceApiModel = voiceApiModel.trim();
        if (voiceGeminiModel == null || voiceGeminiModel.isBlank()) {
            voiceGeminiModel = GEMINI_DEFAULT_MODEL;
        }
        voiceGeminiModel = voiceGeminiModel.trim();
        if (voiceCaptionDisplay == null) {
            voiceCaptionDisplay = "above_head";
        }
        voiceCaptionDisplay = switch (voiceCaptionDisplay.trim().toLowerCase(Locale.ROOT)) {
            case "above_head_only" -> "above_head_only";
            case "above_head_and_hud" -> "above_head_and_hud";
            case "hud_only" -> "hud_only";
            default -> "above_head";
        };
        voiceCaptionDurationSeconds = Math.max(2, Math.min(20, voiceCaptionDurationSeconds));

        if (anthropicApiKey == null) {
            anthropicApiKey = "";
        }
        if (anthropicModel == null || anthropicModel.isBlank()) {
            anthropicModel = ANTHROPIC_DEFAULT_MODEL;
        }
        anthropicModel = anthropicModel.trim();

        if (azureTranslatorApiKey == null) {
            azureTranslatorApiKey = "";
        }
        if (azureTranslatorRegion == null) {
            azureTranslatorRegion = "";
        }
        if (azureTranslatorEndpoint == null || azureTranslatorEndpoint.isBlank()) {
            azureTranslatorEndpoint = AZURE_TRANSLATOR_DEFAULT_ENDPOINT;
        }
        azureTranslatorEndpoint = azureTranslatorEndpoint.trim();
        azureTranslatorRegion = azureTranslatorRegion.trim();

        if (localBackendBaseUrl == null) {
            localBackendBaseUrl = "";
        }
        localBackendBaseUrl = localBackendBaseUrl.trim();
        if (localBackendPort < 1024 || localBackendPort > 65535) {
            localBackendPort = LOCAL_BACKEND_DEFAULT_PORT;
        }
        if (localBackendSharedDirectory == null) {
            localBackendSharedDirectory = "";
        }
        localBackendSharedDirectory = localBackendSharedDirectory.trim();
        if (localBackendCommand == null) {
            localBackendCommand = "";
        }
        localBackendCommand = localBackendCommand.trim();
        if (localModelPath == null) {
            localModelPath = "";
        }
        localModelPath = localModelPath.trim();
        if (localModelAlias == null || localModelAlias.isBlank()) {
            localModelAlias = LOCAL_BACKEND_DEFAULT_MODEL_ALIAS;
        }
        localModelAlias = localModelAlias.trim();
        if (localModelFileName == null || localModelFileName.isBlank()) {
            localModelFileName = LOCAL_BACKEND_DEFAULT_MODEL_FILE_NAME;
        }
        localModelFileName = localModelFileName.trim();
        if (
            "txgemma-2b-predict-Q4_K_M.gguf".equals(localModelFileName)
                || "txgemma-2b-predict-q4_k_m.gguf".equals(localModelFileName)
        ) {
            localModelFileName = LOCAL_BACKEND_DEFAULT_MODEL_FILE_NAME;
        }
        if (
            "https://huggingface.co/matrixportalx/txgemma-2b-predict-GGUF/resolve/main/txgemma-2b-predict-Q4_K_M.gguf?download=true".equals(localModelDownloadUrl)
                || "https://huggingface.co/matrixportalx/txgemma-2b-predict-GGUF/resolve/main/txgemma-2b-predict-q4_k_m.gguf?download=true".equals(localModelDownloadUrl)
        ) {
            localModelDownloadUrl = LOCAL_BACKEND_DEFAULT_MODEL_URL;
        }
        if (localModelDownloadUrl == null || localModelDownloadUrl.isBlank()) {
            localModelDownloadUrl = LOCAL_BACKEND_DEFAULT_MODEL_URL;
        }
        localModelDownloadUrl = localModelDownloadUrl.trim();

        codexTokenFile = codexTokenFile.trim();
        if (codexReasoningSummary == null) {
            codexReasoningSummary = "auto";
        }
        codexReasoningSummary = codexReasoningSummary.trim();

        autoTranslateEnabled = autoTranslateEnabledWhenSupported;
    }

    private static String normalizeOutgoingLanguage(String language) {
        return language.trim().replace('-', '_').toLowerCase(Locale.ROOT);
    }
}

