package top.ceroxe.mcvulkanrt;

import java.io.IOException;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

final class RenderSettingsCommand {
    private RenderSettingsCommand() {}

    static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> registerRoots(dispatcher));
    }

    /** The alias is a second name for the same tree, built by the same code, so it cannot drift from the full command. */
    static void registerRoots(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(root("mcvulkanrt"));
        dispatcher.register(root("mvrt"));
    }

    private static LiteralArgumentBuilder<FabricClientCommandSource> root(String name) {
        var root = literal(name).executes(context -> {
            for (var setting : RenderSettings.values()) show(context.getSource(), setting);
            return 1;
        });
        for (var setting : RenderSettings.values()) {
            var option = literal(setting.key())
                    .executes(context -> show(context.getSource(), setting))
                    .then(literal("reset").executes(context -> save(context.getSource(), setting, null)));
            if (setting == RenderSettings.CHUNK_UPDATE_LATENCY) {
                for (var mode : ChunkUpdateLatency.values()) {
                    option.then(literal(mode.key()).executes(context -> save(context.getSource(), setting, mode.id())));
                }
            } else if (setting.isToggle()) {
                option.then(literal("on").executes(context -> save(context.getSource(), setting, 1)));
                option.then(literal("off").executes(context -> save(context.getSource(), setting, 0)));
            } else {
                option.then(argument("value", IntegerArgumentType.integer(setting.min(), setting.max()))
                        .executes(context -> save(context.getSource(), setting,
                                IntegerArgumentType.getInteger(context, "value"))));
            }
            root.then(option);
        }
        return root;
    }

    private static int show(FabricClientCommandSource source, RenderSettings setting) {
        var message = Component.literal(setting.key() + " = " + setting.display());
        if (setting.needsRestart()) message.append(" · ").append(Component.translatable("options.restartRequired"));
        source.sendFeedback(message);
        return 1;
    }

    private static int save(FabricClientCommandSource source, RenderSettings setting, Integer value) {
        try {
            setting.save(value);
            return show(source, setting);
        } catch (IOException failure) {
            MCVulkanRTClient.LOG.error("Could not save render setting: key={}", setting.key(), failure);
            source.sendError(Component.translatable("mcvulkanrt.settings.save_failed", setting.key()));
            return 0;
        }
    }
}
