package top.ceroxe.mcvulkanrt;

import java.io.IOException;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.terrain.ChunkUpdateLatency;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

final class RenderSettingsCommand {
    private RenderSettingsCommand() {}

    static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> {
            var root = literal("mcvulkanrt").executes(context -> {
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
                    root.then(literal("deferChunkUpdates")
                            .executes(context -> show(context.getSource(), setting))
                            .then(literal("on").executes(context -> save(context.getSource(), setting, ChunkUpdateLatency.DEFERRED.id())))
                            .then(literal("off").executes(context -> save(context.getSource(), setting, ChunkUpdateLatency.VANILLA.id())))
                            .then(literal("reset").executes(context -> save(context.getSource(), setting, null))));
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
            dispatcher.register(root);
        });
    }

    private static int show(FabricClientCommandSource source, RenderSettings setting) {
        source.sendFeedback(Component.literal(setting.key() + " = " + setting.display()));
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
