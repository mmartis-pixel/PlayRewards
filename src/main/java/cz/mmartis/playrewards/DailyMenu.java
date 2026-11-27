package cz.mmartis.playrewards;

import cz.mmartis.playrewards.config.Messages;
import cz.mmartis.playrewards.config.PluginConfig;
import cz.mmartis.playrewards.logic.DailyStreak;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Map;

/**
 * The /daily menu: one row, streak days 1 to 7 in slots 1 to 7. The inventory's holder is the menu itself,
 * which is how the click listener recognises it (Paper's recommended pattern).
 */
final class DailyMenu implements InventoryHolder {

    private static final int FIRST_SLOT = 1;

    private final Inventory inventory;

    DailyMenu(Component title) {
        this.inventory = Bukkit.createInventory(this, 9, title);
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    /** The daily menu the player is looking at, or null. */
    static DailyMenu openMenu(Player player) {
        InventoryView view = player.getOpenInventory();
        // our menu is a chest; the type check skips e.g. the player's own crafting view without touching its holder
        return view.getType() == InventoryType.CHEST && view.getTopInventory().getHolder(false) instanceof DailyMenu menu
                ? menu : null;
    }

    /** @return the streak day shown in this raw slot, or 0 */
    static int day(int rawSlot) {
        int day = rawSlot - FIRST_SLOT + 1;
        return day >= 1 && day <= DailyStreak.DAYS ? day : 0;
    }

    /**
     * @param claimed   days of the current streak already claimed
     * @param available the day that can be claimed now, 0 if none
     */
    void render(Messages messages, List<PluginConfig.DailyReward> rewards, int claimed, int available) {
        for (int day = 1; day <= DailyStreak.DAYS; day++) {
            String state = day == available ? "available" : day <= claimed ? "claimed" : "locked";
            Material material = switch (state) {
                case "available" -> Material.CHEST;
                case "claimed" -> Material.LIME_STAINED_GLASS_PANE;
                default -> Material.GRAY_STAINED_GLASS_PANE;
            };
            Map<String, Object> placeholders = Map.of("day", day,
                    "reward", MiniMessage.miniMessage().deserialize(rewards.get(day - 1).description()));
            ItemStack icon = ItemStack.of(material, day); // the stack size shows the day number too
            icon.editMeta(meta -> {
                // itemName (not customName): not italic and not shown as renamed
                meta.itemName(messages.get("gui-" + state + "-name", placeholders));
                meta.lore(messages.lines("gui-" + state + "-lore", placeholders).stream()
                        .map(line -> line.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE))
                        .toList());
            });
            inventory.setItem(FIRST_SLOT + day - 1, icon);
        }
    }
}
