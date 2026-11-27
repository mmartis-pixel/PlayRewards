package cz.mmartis.playrewards.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MessagesTest {

    private static Messages messages(String yaml) throws InvalidConfigurationException {
        YamlConfiguration config = new YamlConfiguration();
        config.loadFromString(yaml);
        return new Messages(config);
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    @Test
    void fillsPrefixAndPlaceholders() throws Exception {
        Messages messages = messages("""
                prefix: "<gold>[PR]</gold> "
                other: "<prefix><player> has played <time>"
                """);
        assertEquals("[PR] Steve has played 1h 5m", plain(messages.get("other", Map.of("player", "Steve", "time", "1h 5m"))));
    }

    @Test
    void placeholderValuesAreNotParsedAsMiniMessage() throws Exception {
        assertEquals("Hi <red>X", plain(messages("hi: \"Hi <player>\"\n").get("hi", Map.of("player", "<red>X"))));
    }

    @Test
    void missingKeysFallBackToDefaultsAlsoForLists() throws Exception {
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.loadFromString("""
                hi: "default hi"
                lore: ["Day <day>", "<reward>"]
                """);
        YamlConfiguration user = new YamlConfiguration();
        user.setDefaults(defaults);
        Messages messages = new Messages(user);

        assertEquals("default hi", plain(messages.get("hi")));
        assertEquals(List.of("Day 3", "bread"), messages.lines("lore", Map.of("day", 3, "reward", Component.text("bread")))
                .stream().map(MessagesTest::plain).toList());
    }

    @Test
    void unknownKeyShowsTheKey() throws Exception {
        assertEquals("nope", plain(messages("a: b\n").get("nope")));
    }
}
