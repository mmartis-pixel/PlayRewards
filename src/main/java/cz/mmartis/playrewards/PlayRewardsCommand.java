package cz.mmartis.playrewards;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import cz.mmartis.playrewards.config.TimeFormat;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/** /playtime, /daily and /playrewards (Brigadier). */
final class PlayRewardsCommand {

    private static final int OK = Command.SINGLE_SUCCESS;

    private final PlayRewardsPlugin plugin;

    PlayRewardsCommand(PlayRewardsPlugin plugin) {
        this.plugin = plugin;
    }

    LiteralCommandNode<CommandSourceStack> playtime() {
        return Commands.literal("playtime")
                .requires(permission("playrewards.playtime"))
                .executes(ctx -> {
                    if (player(ctx) instanceof Player player) {
                        plugin.showOwnPlaytime(player);
                    }
                    return OK;
                })
                .then(Commands.literal("top").requires(permission("playrewards.top")).executes(ctx -> {
                    plugin.showTop(sender(ctx));
                    return OK;
                }))
                .then(playerArgument().requires(permission("playrewards.playtime.others")).executes(ctx -> {
                    plugin.showPlaytime(sender(ctx), StringArgumentType.getString(ctx, "player"));
                    return OK;
                }))
                .build();
    }

    LiteralCommandNode<CommandSourceStack> daily() {
        return Commands.literal("daily")
                .requires(permission("playrewards.daily"))
                .executes(ctx -> {
                    if (player(ctx) instanceof Player player) {
                        plugin.openDaily(player);
                    }
                    return OK;
                })
                .build();
    }

    LiteralCommandNode<CommandSourceStack> admin() {
        return Commands.literal("playrewards")
                .requires(permission("playrewards.admin"))
                .then(Commands.literal("reload").executes(ctx -> reload(sender(ctx))))
                .then(Commands.literal("set").then(playerArgument()
                        .then(Commands.argument("time", StringArgumentType.word()).executes(ctx -> set(ctx)))))
                .then(Commands.literal("reset").then(playerArgument().executes(ctx -> {
                    plugin.adminChange(sender(ctx), StringArgumentType.getString(ctx, "player"), null);
                    return OK;
                })))
                .build();
    }

    private static Predicate<CommandSourceStack> permission(String node) {
        return source -> source.getSender().hasPermission(node);
    }

    /** Any player name (offline players too); suggests the online ones. */
    private RequiredArgumentBuilder<CommandSourceStack, String> playerArgument() {
        return Commands.argument("player", StringArgumentType.word()).suggests((ctx, builder) -> {
            String typed = builder.getRemainingLowerCase();
            for (Player online : plugin.getServer().getOnlinePlayers()) {
                if (online.getName().toLowerCase(Locale.ROOT).startsWith(typed)) {
                    builder.suggest(online.getName());
                }
            }
            return builder.buildFuture();
        });
    }

    private static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
        return ctx.getSource().getSender();
    }

    /** The player running the command, or null after telling a console it cannot. */
    private Player player(CommandContext<CommandSourceStack> ctx) {
        if (sender(ctx) instanceof Player player) {
            return player;
        }
        sender(ctx).sendMessage(plugin.messages().get("players-only"));
        return null;
    }

    private int set(CommandContext<CommandSourceStack> ctx) {
        String input = StringArgumentType.getString(ctx, "time");
        Duration time = TimeFormat.parse(input);
        if (time == null) {
            sender(ctx).sendMessage(plugin.messages().get("time-invalid", Map.of("input", input)));
            return OK;
        }
        plugin.adminChange(sender(ctx), StringArgumentType.getString(ctx, "player"), time.toSeconds());
        return OK;
    }

    private int reload(CommandSender sender) {
        String error = plugin.reloadFiles();
        sender.sendMessage(error == null
                ? plugin.messages().get("reload-success")
                : plugin.messages().get("reload-failed", Map.of("error", error)));
        return OK;
    }
}
