package top.ceroxe.mcvulkanrt;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RenderSettingsCommandTest {
    @Test void shortAliasIsTheSameTreeAsTheFullCommand() {
        var dispatcher = new CommandDispatcher<FabricClientCommandSource>();
        RenderSettingsCommand.registerRoots(dispatcher);
        var full = dispatcher.getRoot().getChild("mcvulkanrt");
        var alias = dispatcher.getRoot().getChild("mvrt");
        assertNotNull(full, "missing /mcvulkanrt");
        assertNotNull(alias, "missing /mvrt");
        assertNotNull(alias.getCommand(), "/mvrt has no bare form");
        assertEquals(RenderSettings.values().length, alias.getChildren().size());
        assertEquals(subtree(full), subtree(alias));
    }

    private static String subtree(CommandNode<FabricClientCommandSource> node) {
        var text = new StringBuilder();
        for (var child : node.getChildren()) append(text, child);
        return text.toString();
    }

    private static void append(StringBuilder text, CommandNode<FabricClientCommandSource> node) {
        text.append('[').append(node.getName()).append(':').append(node.getClass().getSimpleName());
        if (node.getCommand() != null) text.append(":executes");
        for (var child : node.getChildren()) append(text, child);
        text.append(']');
    }
}
