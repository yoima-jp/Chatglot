package io.github.chatglot.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Carries a chat line's styles through a text-only translation by wrapping each styled run in
 * {@code [[CGT_n]]...[[/CGT_n]]} markers and rebuilding the component from the translated markers.
 *
 * <p>Translators do not treat the markers as structure. Google's keyless endpoint was observed
 * crossing them when it reorders a sentence ({@code [[CGT_3]]A[[/CGT_4]][[CGT_5]]B[[/CGT_3]]}),
 * dropping or duplicating opening and closing markers, and transliterating the marker name into
 * the target script ({@code [[/सीजीटी_5]]} for Hindi). Restoration therefore reads the translation
 * as a flat stream of marker tokens and text instead of expecting matched pairs, so a damaged
 * marker can only cost styling. Marker text must never reach chat: issue #14 reported every
 * formatted line on a server turning into raw {@code [[CGT_n]]} tokens because the previous
 * exact-pair restoration gave up and returned the marked string unchanged.
 */
final class StyledTranslationTemplate {
    private static final Logger LOGGER = LoggerFactory.getLogger("Chatglot/StyledTranslation");
    private static final String TOKEN_PREFIX = "[[CGT_";
    private static final String TOKEN_SUFFIX = "]]";
    private static final String TOKEN_CLOSE_PREFIX = "[[/CGT_";
    private static final Style DEFAULT_TEXT_STYLE = Style.EMPTY.withColor(ChatFormatting.WHITE);
    private static final Pattern LEADING_SPEAKER_PATTERN = Pattern.compile("^(<[^<>\\r\\n]+>\\s*)");
    // Accepts the damage seen from translators while still requiring the "[[name_digits]]" shape:
    // whitespace and case changes inside the token ("[[/CG T_22]]"), full-width brackets, slash,
    // underscore and digits from CJK targets, and a transliterated name. The transliterated branch
    // only admits non-ASCII names, so ordinary ASCII chat such as "[[wiki_2]]" is left alone.
    // UNICODE_CHARACTER_CLASS lets \d and \s cover native digits and spaces; Integer.parseInt
    // accepts any Unicode decimal digit, so the id survives a digit-script change.
    private static final Pattern MARKER_TOKEN_PATTERN = Pattern.compile(
        "[\\[［]\\s*[\\[［]\\s*([/／]?)\\s*"
            + "(?:C\\s*G\\s*T|[^\\p{ASCII}\\[\\]［］_＿/／\\s]{1,16})"
            + "\\s*[_＿]\\s*(\\d{1,4})\\s*[\\]］]\\s*[\\]］]",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS
    );

    private final String markedText;
    private final List<Segment> segments;
    private final Style fallbackStyle;
    private final String preservedPrefix;

    private StyledTranslationTemplate(String markedText, List<Segment> segments, Style fallbackStyle, String preservedPrefix) {
        this.markedText = markedText;
        this.segments = segments;
        this.fallbackStyle = mergeWithDefaultStyle(fallbackStyle);
        this.preservedPrefix = preservedPrefix == null ? "" : preservedPrefix;
    }

    public static StyledTranslationTemplate create(Component originalMessage, String fallbackPlainText, boolean preserveLeadingSpeakerPrefix) {
        String plainText = fallbackPlainText;
        if ((plainText == null || plainText.isEmpty()) && originalMessage != null) {
            plainText = originalMessage.getString();
        }
        PrefixMatch prefixMatch = preserveLeadingSpeakerPrefix ? extractLeadingSpeakerPrefix(plainText) : new PrefixMatch("", 0);

        if (originalMessage == null) {
            String body = plainText == null ? "" : plainText.substring(prefixMatch.prefixLength());
            return new StyledTranslationTemplate(body, List.of(), Style.EMPTY, prefixMatch.prefix());
        }

        List<StyledRun> runs = new ArrayList<>();
        int[] remainingPrefixLength = {prefixMatch.prefixLength()};
        // Since 26.4, visit() stops after FormattedText.DEFAULT_MAX_ITERATION parts and returns the
        // given value; visitUnbounded() is the old behaviour. Chat components come from the server,
        // so keep the bound and translate an oversized message as plain text instead.
        Optional<Boolean> iterationLimitReached = originalMessage.visit((style, string) -> {
            if (string == null || string.isEmpty()) {
                return Optional.<Boolean>empty();
            }

            String remainder = string;
            if (remainingPrefixLength[0] > 0) {
                int consumed = Math.min(remainingPrefixLength[0], remainder.length());
                remainder = remainder.substring(consumed);
                remainingPrefixLength[0] -= consumed;
            }
            if (remainder.isEmpty()) {
                return Optional.<Boolean>empty();
            }

            Style merged = mergeWithDefaultStyle(style);
            StyledRun previous = runs.isEmpty() ? null : runs.getLast();
            // Servers and legacy formatting codes often split one visual run into several
            // components with an identical style. Every marker pair is another place where the
            // translator can split a sentence or damage a marker, so identical neighbours share one.
            if (previous != null && previous.style().equals(merged)) {
                previous.text().append(remainder);
            } else {
                runs.add(new StyledRun(merged, new StringBuilder(remainder)));
            }
            return Optional.<Boolean>empty();
        }, Boolean.TRUE, Style.EMPTY);

        if (iterationLimitReached.isPresent()) {
            String body = plainText == null ? "" : plainText.substring(prefixMatch.prefixLength());
            return new StyledTranslationTemplate(body, List.of(), Style.EMPTY, prefixMatch.prefix());
        }
        if (runs.isEmpty()) {
            String body = plainText == null ? originalMessage.getString() : plainText.substring(prefixMatch.prefixLength());
            return new StyledTranslationTemplate(body, List.of(), originalMessage.getStyle(), prefixMatch.prefix());
        }

        List<Segment> segments = new ArrayList<>(runs.size());
        StringBuilder marked = new StringBuilder();
        for (StyledRun run : runs) {
            int index = segments.size();
            String text = run.text().toString();
            segments.add(new Segment(run.style(), text));
            marked.append(TOKEN_PREFIX).append(index).append(TOKEN_SUFFIX)
                .append(text)
                .append(TOKEN_CLOSE_PREFIX).append(index).append(TOKEN_SUFFIX);
        }
        return new StyledTranslationTemplate(marked.toString(), List.copyOf(segments), originalMessage.getStyle(), prefixMatch.prefix());
    }

    public String markedText() {
        return markedText;
    }

    /**
     * Rebuilds the styled component from a translation of {@link #markedText()}.
     *
     * @return empty when no translated text survives restoration (for example, when the translator
     *     returned only markers). Callers must keep the original line instead of publishing a blank
     *     replacement, because overwrite mode would otherwise erase the message.
     */
    public Optional<Component> apply(String translatedText) {
        String value = translatedText == null ? "" : translatedText;
        if (segments.isEmpty()) {
            if (value.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(Component.literal(preservedPrefix + value).setStyle(fallbackStyle));
        }

        List<TranslatedRun> runs = parseRuns(value);
        MutableComponent rebuilt = Component.empty();
        appendLiteral(rebuilt, preservedPrefix, fallbackStyle);
        boolean hasVisibleText = false;
        for (int index = 0; index < runs.size(); index++) {
            TranslatedRun run = runs.get(index);
            String text = run.text();
            if (run.segment() == null) {
                if (isInsertedWhitespaceBetweenSymbols(text, styledNeighbour(runs, index, -1), styledNeighbour(runs, index, 1))) {
                    continue;
                }
                appendLiteral(rebuilt, text, fallbackStyle);
            } else {
                text = removeInsertedBoundaryWhitespace(text, run.segment());
                appendLiteral(rebuilt, text, run.segment().style());
            }
            hasVisibleText |= !text.isBlank();
        }
        return hasVisibleText ? Optional.of(rebuilt) : Optional.empty();
    }

    private List<TranslatedRun> parseRuns(String value) {
        List<TranslatedRun> runs = new ArrayList<>();
        // A stack rather than a single "current" segment: when a closing marker is lost, text
        // after a later, intact pair returns to the still-open outer style instead of the
        // fallback. A closing marker for a segment that is not open is dropped, because the
        // translator moved it away from the text it belonged to. The stack holds marker ids, not
        // Segment records: records compare by value, and two runs with the same style and text
        // (the repeated "O" in a per-letter coloured "NOOO") must stay distinct.
        Deque<Integer> open = new ArrayDeque<>();
        Matcher matcher = MARKER_TOKEN_PATTERN.matcher(value);
        int cursor = 0;
        int markerCount = 0;
        int ignoredMarkers = 0;
        while (matcher.find()) {
            addRun(runs, value.substring(cursor, matcher.start()), segmentAt(open.peek()));
            cursor = matcher.end();
            markerCount++;

            Integer id = parseSegmentId(matcher.group(2));
            if (id == null) {
                ignoredMarkers++;
                continue;
            }
            if (matcher.group(1).isEmpty()) {
                // Korean output was observed repeating an opening marker back to back.
                if (!id.equals(open.peek())) {
                    open.push(id);
                }
            } else if (open.contains(id)) {
                while (!id.equals(open.pop())) {
                    // Closing an outer marker also closes markers left open inside it.
                }
            } else {
                ignoredMarkers++;
            }
        }
        addRun(runs, value.substring(cursor), segmentAt(open.peek()));

        // Repaired markers are routine on some servers, so per-message WARN output would only add
        // noise. Counts are enough to tell a damaged response from a missing one when debugging.
        if (ignoredMarkers > 0 || !open.isEmpty() || markerCount != segments.size() * 2) {
            LOGGER.debug(
                "Repaired translation markers: segments={}, markersFound={}, ignoredMarkers={}, unclosedMarkers={}",
                segments.size(),
                markerCount,
                ignoredMarkers,
                open.size()
            );
        }
        return runs;
    }

    private Integer parseSegmentId(String id) {
        int index;
        try {
            index = Integer.parseInt(id);
        } catch (NumberFormatException invalid) {
            // \d also matches supplementary-plane digits that Integer.parseInt cannot read
            // per char; such a token cannot be attributed and is only removed.
            return null;
        }
        return index >= 0 && index < segments.size() ? index : null;
    }

    private Segment segmentAt(Integer id) {
        return id == null ? null : segments.get(id);
    }

    private static void addRun(List<TranslatedRun> runs, String text, Segment segment) {
        if (!text.isEmpty()) {
            runs.add(new TranslatedRun(text, segment));
        }
    }

    private static Segment styledNeighbour(List<TranslatedRun> runs, int index, int step) {
        for (int candidate = index + step; candidate >= 0 && candidate < runs.size(); candidate += step) {
            Segment segment = runs.get(candidate).segment();
            if (segment != null) {
                return segment;
            }
        }
        return null;
    }

    private static PrefixMatch extractLeadingSpeakerPrefix(String plainText) {
        if (plainText == null || plainText.isEmpty()) {
            return new PrefixMatch("", 0);
        }

        Matcher matcher = LEADING_SPEAKER_PATTERN.matcher(plainText);
        if (!matcher.find()) {
            return new PrefixMatch("", 0);
        }
        String prefix = matcher.group(1);
        return new PrefixMatch(prefix, prefix.length());
    }

    private static void appendLiteral(MutableComponent target, String text, Style style) {
        if (text == null || text.isEmpty()) {
            return;
        }
        target.append(Component.literal(text).setStyle(mergeWithDefaultStyle(style)));
    }

    private static boolean isInsertedWhitespaceBetweenSymbols(String gap, Segment previous, Segment next) {
        if (previous == null || next == null || gap == null || !gap.isBlank()) {
            return false;
        }
        // Translators sometimes add HTML element separators around decorative runs. Remove
        // those only when both source segments are entirely non-linguistic; spaces inserted
        // between translated words must remain available to the target language.
        return isNonLinguistic(previous.originalText()) && isNonLinguistic(next.originalText());
    }

    private static String removeInsertedBoundaryWhitespace(String translatedText, Segment segment) {
        String originalText = segment.originalText();
        if (!isNonLinguistic(originalText) || translatedText == null || translatedText.isEmpty()) {
            return translatedText;
        }

        // GAS may add spaces inside protected spans while translating decorative symbols.
        // Remove only boundary whitespace that did not exist in the source segment, so
        // meaningful whitespace in ordinary text and deliberately spaced symbols survives.
        String normalized = translatedText;
        if (!Character.isWhitespace(originalText.codePointAt(0))) {
            normalized = normalized.stripLeading();
        }
        if (!Character.isWhitespace(originalText.codePointBefore(originalText.length()))) {
            normalized = normalized.stripTrailing();
        }
        return normalized;
    }

    private static boolean isNonLinguistic(String value) {
        return value != null && !value.isEmpty() && value.codePoints().noneMatch(Character::isLetterOrDigit);
    }

    private static Style mergeWithDefaultStyle(Style style) {
        if (style == null) {
            return DEFAULT_TEXT_STYLE;
        }
        return style.applyTo(DEFAULT_TEXT_STYLE);
    }

    private record Segment(Style style, String originalText) {
        private Segment {
            Objects.requireNonNull(originalText, "originalText");
            style = mergeWithDefaultStyle(style);
        }
    }

    private record StyledRun(Style style, StringBuilder text) {
    }

    private record TranslatedRun(String text, Segment segment) {
    }

    private record PrefixMatch(String prefix, int prefixLength) {
    }
}
