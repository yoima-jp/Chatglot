package io.github.chatglot.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

class StyledTranslationTemplateTest {

    @Test
    void restoresPrExampleWithThirtyStyledSegments() {
        Component original = createPrExample();
        StyledTranslationTemplate template = StyledTranslationTemplate.create(
            original,
            original.getString(),
            false
        );
        String gasResponse = template.markedText().replace("▬", "-");
        Component restored = template.apply(gasResponse).orElseThrow();

        assertEquals("-".repeat(30), restored.getString());
        assertFalse(restored.getString().contains("[[CGT_"));
    }

    @Test
    void restoresMarkerWhenTranslationInsertsWhitespaceInsideItsName() {
        Component original = createPrExample();
        StyledTranslationTemplate template = StyledTranslationTemplate.create(
            original,
            original.getString(),
            false
        );
        String gasResponse = template.markedText()
            .replace("▬", "-")
            .replace("[[/CGT_22]]", "[[/CG T_22]]")
            .replace("]][[CGT_", "]] [[CGT_");
        Component restored = template.apply(gasResponse).orElseThrow();

        assertEquals("-".repeat(30), restored.getString());
        assertFalse(restored.getString().contains("CG T_22"));
    }

    @Test
    void removesWhitespaceInsertedInsideDecorativeSegments() {
        Component original = createPrExample();
        StyledTranslationTemplate template = StyledTranslationTemplate.create(
            original,
            original.getString(),
            false
        );
        String gasResponse = template.markedText()
            .replace("[[CGT_4]]▬[[/CGT_4]]", "[[CGT_4]] ▬[[/CGT_4]]")
            .replace("[[CGT_15]]▬[[/CGT_15]]", "[[CGT_15]]▬ [[/CGT_15]]")
            .replace("[[CGT_26]]▬[[/CGT_26]]", "[[CGT_26]] ▬ [[/CGT_26]]");

        Component restored = template.apply(gasResponse).orElseThrow();

        assertEquals("▬".repeat(30), restored.getString());
    }

    @Test
    void preservesBoundaryWhitespaceThatExistsInDecorativeSourceSegment() {
        Component original = Component.literal(" ▬ ").withStyle(ChatFormatting.AQUA);
        StyledTranslationTemplate template = StyledTranslationTemplate.create(
            original,
            original.getString(),
            false
        );

        Component restored = template.apply("[[CGT_0]] ▬ [[/CGT_0]]").orElseThrow();

        assertEquals(" ▬ ", restored.getString());
    }

    @Test
    void preservesWhitespaceInsertedBetweenTranslatedWords() {
        Component original = Component.empty()
            .append(Component.literal("こんにちは").withStyle(ChatFormatting.RED))
            .append(Component.literal("世界").withStyle(ChatFormatting.BLUE));
        StyledTranslationTemplate template = StyledTranslationTemplate.create(
            original,
            original.getString(),
            false
        );

        Component restored = template.apply(
            "[[CGT_0]]Hello[[/CGT_0]] [[CGT_1]]world[[/CGT_1]]"
        ).orElseThrow();

        assertEquals("Hello world", restored.getString());
    }

    // The translations below are verbatim responses from Google's keyless endpoint, which is
    // where issue #14's raw "[[CGT_n]]" chat lines came from.

    @Test
    void restoresTextWhenTranslatorCrossesMarkersWhileReordering() {
        Component original = Component.empty()
            .append(Component.literal("[Admin] ").withStyle(ChatFormatting.RED))
            .append(Component.literal("Alex").withStyle(ChatFormatting.GOLD))
            .append(Component.literal(" » ").withStyle(ChatFormatting.GRAY))
            .append(Component.literal("does anyone want to trade "))
            .append(Component.literal("diamonds").withStyle(ChatFormatting.AQUA))
            .append(Component.literal(" for iron?").withStyle(ChatFormatting.YELLOW));
        StyledTranslationTemplate template = StyledTranslationTemplate.create(original, original.getString(), false);

        Component restored = template.apply(
            "[[CGT_0]][管理者] [[/CGT_0]][[CGT_1]]アレックス[[/CGT_1]][[CGT_2]] » [[/CGT_2]]"
                + "[[CGT_3]]ダイヤモンド[[/CGT_4]][[CGT_5]]を[[/CGT_3]]"
                + "[[CGT_4]]と交換したい人はいますか？鉄?[[/CGT_5]]"
        ).orElseThrow();

        assertEquals("[管理者] アレックス » ダイヤモンドをと交換したい人はいますか？鉄?", restored.getString());
        assertEquals(color(ChatFormatting.GOLD), colorOf(restored, "アレックス"));
        assertEquals(color(ChatFormatting.AQUA), colorOf(restored, "と交換したい人はいますか？鉄?"));
    }

    @Test
    void keepsLetterStylesWhenAClosingMarkerIsLost() {
        Component original = Component.empty()
            .append(Component.literal("[VIP] ").withStyle(ChatFormatting.GOLD))
            .append(Component.literal("N").withStyle(ChatFormatting.RED))
            .append(Component.literal("O").withStyle(ChatFormatting.YELLOW))
            .append(Component.literal("O").withStyle(ChatFormatting.GREEN))
            .append(Component.literal("O").withStyle(ChatFormatting.BLUE));
        StyledTranslationTemplate template = StyledTranslationTemplate.create(original, original.getString(), false);

        // The shape quoted in issue #14: segment 0 lost its text and closing marker.
        Component restored = template.apply(
            "[[CGT_0]][[CGT_1]]N[[/CGT_1]][[CGT_2]]O[[/CGT_2]][[CGT_3]]O[[/CGT_3]][[CGT_4]]O[[/CGT_4]]"
        ).orElseThrow();

        assertEquals("NOOO", restored.getString());
        assertEquals(color(ChatFormatting.RED), colorOf(restored, "N"));
    }

    @Test
    void ignoresClosingMarkerOfAnIdenticalSegmentThatIsNotOpen() {
        Component original = Component.empty()
            .append(Component.literal("N").withStyle(ChatFormatting.RED))
            .append(Component.literal("O").withStyle(ChatFormatting.YELLOW))
            .append(Component.literal("O").withStyle(ChatFormatting.RED))
            .append(Component.literal("O").withStyle(ChatFormatting.YELLOW));
        StyledTranslationTemplate template = StyledTranslationTemplate.create(original, original.getString(), false);

        // Segments 1 and 3 have the same style and text; a stray [[/CGT_3]] while segment 1 is
        // open must not be treated as closing segment 1.
        Component restored = template.apply(
            "[[CGT_0]]N[[/CGT_0]][[CGT_1]]O[[/CGT_3]][[CGT_2]]O[[/CGT_2]][[CGT_3]]O[[/CGT_3]]"
        ).orElseThrow();

        assertEquals("NOOO", restored.getString());
    }

    @Test
    void stripsTransliteratedAndRepeatedMarkers() {
        Component original = Component.empty()
            .append(Component.literal("[Mod] ").withStyle(ChatFormatting.GREEN))
            .append(Component.literal("Bob").withStyle(ChatFormatting.GOLD))
            .append(Component.literal(": ").withStyle(ChatFormatting.GRAY))
            .append(Component.literal("I found "))
            .append(Component.literal("three").withStyle(ChatFormatting.RED))
            .append(Component.literal(" creepers near the ").withStyle(ChatFormatting.YELLOW))
            .append(Component.literal("village").withStyle(ChatFormatting.AQUA))
            .append(Component.literal(", come help me quickly!").withStyle(ChatFormatting.BLUE));
        StyledTranslationTemplate template = StyledTranslationTemplate.create(original, original.getString(), false);

        Component restored = template.apply(
            "[[CGT_0]][Mod] [[/CGT_0]][[CGT_1]]बॉब[[/CGT_1]][[CGT_2]]: [[/CGT_2]][[CGT_3]]मुझे [[/CGT_3]]"
                + "[[CGT_4]][[CGT_4]]तीन[[/CGT_4]][[CGT_5]] लताएं मिलीं [[/सीजीटी_5]][[सीजीटी_6]]गांव[[/सीजीटी_6]]"
                + "[[सीजीटी_7]], जल्दी से मेरी मदद करो![[/सीजीटी_7]]"
        ).orElseThrow();

        assertEquals("[Mod] बॉब: मुझे तीन लताएं मिलीं गांव, जल्दी से मेरी मदद करो!", restored.getString());
        assertEquals(color(ChatFormatting.AQUA), colorOf(restored, "गांव"));
    }

    @Test
    void reportsNothingWhenOnlyMarkersRemain() {
        Component original = Component.empty()
            .append(Component.literal("hello ").withStyle(ChatFormatting.RED))
            .append(Component.literal("everyone").withStyle(ChatFormatting.BLUE));
        StyledTranslationTemplate template = StyledTranslationTemplate.create(original, original.getString(), false);

        assertTrue(template.apply("[[सीजीटी_0]][[सीजीटी_0]][[सीजीटी_1]]").isEmpty());
    }

    @Test
    void sharesOneMarkerPairAcrossAdjacentRunsWithTheSameStyle() {
        Component original = Component.empty()
            .append(Component.literal("Hel").withStyle(ChatFormatting.RED))
            .append(Component.literal("lo").withStyle(ChatFormatting.RED))
            .append(Component.literal(" world").withStyle(ChatFormatting.BLUE));
        StyledTranslationTemplate template = StyledTranslationTemplate.create(original, original.getString(), false);

        assertEquals("[[CGT_0]]Hello[[/CGT_0]][[CGT_1]] world[[/CGT_1]]", template.markedText());
    }

    private static TextColor color(ChatFormatting formatting) {
        return Style.EMPTY.withColor(formatting).getColor();
    }

    private static TextColor colorOf(Component component, String text) {
        return component.visitUnbounded(
            (style, string) -> string.equals(text) ? Optional.ofNullable(style.getColor()) : Optional.empty(),
            Style.EMPTY
        ).orElse(null);
    }

    private static Component createPrExample() {
        ChatFormatting[] colors = {
            ChatFormatting.WHITE,
            ChatFormatting.RED,
            ChatFormatting.GREEN,
            ChatFormatting.BLUE,
            ChatFormatting.YELLOW,
            ChatFormatting.AQUA,
            ChatFormatting.LIGHT_PURPLE,
            ChatFormatting.GOLD,
            ChatFormatting.DARK_RED,
            ChatFormatting.DARK_GREEN,
            ChatFormatting.DARK_BLUE,
            ChatFormatting.DARK_AQUA,
            ChatFormatting.DARK_PURPLE
        };
        MutableComponent original = Component.empty();
        for (int index = 0; index < 30; index++) {
            ChatFormatting color = colors[index % colors.length];
            int decorationGroup = index / colors.length;
            original.append(Component.literal("▬").withStyle(style -> {
                style = style.withColor(color);
                if (decorationGroup == 1) {
                    style = style.withBold(true);
                } else if (decorationGroup == 2) {
                    style = style.withItalic(true);
                }
                return style;
            }));
        }
        return original;
    }
}
