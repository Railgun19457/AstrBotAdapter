package io.github.railgun19457.astrbotadapter.paper;

import io.github.railgun19457.astrbotadapter.common.EndpointHost;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PaperMiniMessageTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void rendersMiniMessageTagsAndKeepsLiteralAngleBrackets() {
        Component result = PaperPlugin.render(new EndpointHost.FormattedMessage(
            "<aqua>[AI私聊]</aqua> <{ai_name}> {message}",
            Map.of("ai_name", "苏苏", "player", "", "message", "你好")
        ));
        assertEquals("[AI私聊] <苏苏> 你好", PLAIN.serialize(result));
        assertEquals(NamedTextColor.AQUA, result.children().isEmpty() ? result.color() : result.children().getFirst().color());
    }

    @Test
    void supportsColoredAngleWrappedNamesAndNativeMiniMessagePlaceholders() {
        Component colored = PaperPlugin.render(new EndpointHost.FormattedMessage(
            "<<light_purple>{ai_name}</light_purple>> {message}",
            Map.of("ai_name", "苏苏", "player", "", "message", "hi")
        ));
        assertEquals("<苏苏> hi", PLAIN.serialize(colored));

        Component nativePlaceholder = PaperPlugin.render(new EndpointHost.FormattedMessage(
            "<gray>[<platform>]</gray> <sender>: <message>",
            Map.of("platform", "QQ", "sender", "Alex", "message", "hello")
        ));
        assertEquals("[QQ] Alex: hello", PLAIN.serialize(nativePlaceholder));
    }

    @Test
    void preventsMiniMessageTagInjectionInUserValues() {
        Component result = PaperPlugin.render(new EndpointHost.FormattedMessage(
            "<{ai_name}> {message}",
            Map.of("ai_name", "red", "player", "", "message", "<click:run_command:/op evil><red>hack</red></click>")
        ));
        assertEquals("<red> <click:run_command:/op evil><red>hack</red></click>", PLAIN.serialize(result));
        assertNull(result.clickEvent());
    }
}
