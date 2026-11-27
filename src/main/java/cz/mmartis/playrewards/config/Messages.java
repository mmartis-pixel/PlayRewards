package cz.mmartis.playrewards.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.configuration.ConfigurationSection;

import java.util.List;
import java.util.Map;

/** Texts from messages.yml in MiniMessage format. Every message may use {@code <prefix>}. */
public final class Messages {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();

    private final ConfigurationSection yaml;

    /** Missing keys fall back to {@code yaml}'s defaults (the bundled messages.yml). */
    public Messages(ConfigurationSection yaml) {
        this.yaml = yaml;
    }

    public Component get(String key) {
        return get(key, Map.of());
    }

    /**
     * @param placeholders Components are inserted as they are; anything else as plain text,
     *                     so a value (like a player name) can never inject formatting or click events.
     */
    public Component get(String key, Map<String, ?> placeholders) {
        String raw = yaml.getString(key); // getString(key, def) would bypass setDefaults()
        return MINI_MESSAGE.deserialize(raw != null ? raw : key, tags(placeholders));
    }

    /** A list message (item lore), one component per line. */
    public List<Component> lines(String key, Map<String, ?> placeholders) {
        TagResolver tags = tags(placeholders);
        return yaml.getStringList(key).stream().map(line -> MINI_MESSAGE.deserialize(line, tags)).toList();
    }

    private TagResolver tags(Map<String, ?> placeholders) {
        String prefix = yaml.getString("prefix");
        TagResolver.Builder tags = TagResolver.builder()
                .resolver(Placeholder.parsed("prefix", prefix != null ? prefix : ""));
        placeholders.forEach((name, value) -> tags.resolver(value instanceof ComponentLike component
                ? Placeholder.component(name, component)
                : Placeholder.unparsed(name, String.valueOf(value))));
        return tags.build();
    }
}
