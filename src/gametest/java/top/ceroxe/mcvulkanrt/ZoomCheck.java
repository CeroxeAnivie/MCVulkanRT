package top.ceroxe.mcvulkanrt;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.Arrays;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;

/** Isolated client only: use the real input, camera, hotbar and options persistence. */
final class ZoomCheck {
    static void run(ClientGameTestContext context) {
        context.waitTicks(5);
        var c = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_C);
        var k = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_K);
        var binding = context.computeOnClient(mc -> KeyMapping.get("key.mcvulkanrt.zoom"));
        var base = context.computeOnClient(mc -> {
            check(mc.isWindowActive(), "GameTest window has no focus");
            check(Arrays.asList(mc.options.keyMappings).contains(binding) && binding.matches(c), "Default C not registered");
            return new double[]{mc.gameRenderer.mainCamera().getFov(), hand(mc), mc.options.sensitivity().get(), mc.player.getInventory().getSelectedSlot()};
        });
        context.takeScreenshot("zoom-normal");
        context.runOnClient(mc -> KeyMapping.set(c,true));
        verify(context, base, 3);
        context.takeScreenshot("zoom-3x");
        context.runOnClient(mc -> scroll(mc,1));
        verify(context, base, 3.3);
        context.runOnClient(mc -> scroll(mc,-1));
        verify(context, base, 2.97);
        context.runOnClient(mc -> { for (int i=0;i<48;i++) scroll(mc,1); });
        verify(context, base, 50);
        context.takeScreenshot("zoom-50x");
        context.runOnClient(mc -> { for (int i=0;i<48;i++) scroll(mc,-1); });
        verify(context, base, 1);
        context.runOnClient(mc -> { KeyMapping.set(c,false); KeyMapping.set(c,true); });
        verify(context, base, 3);
        context.runOnClient(mc -> {
            var controls = new KeyBindsScreen(null, mc.options);
            mc.gui.setScreen(controls);
            check(!ViewZoom.scroll(1), "Stole menu input");
            controls.selectedKey = binding;
            check(controls.keyPressed(new KeyEvent(GLFW.GLFW_KEY_K,0,0)), "Rebind failed");
            controls.onClose();
            mc.options.save();
            binding.setKey(c);
            mc.options.load();
            KeyMapping.resetMapping();
            check(binding.matches(k), "Rebinding not persisted");
            KeyMapping.set(c,true);
        });
        verify(context, base, 1);
        context.runOnClient(mc -> { KeyMapping.set(c,false); KeyMapping.set(k,true); });
        verify(context, base, 3);
        context.runOnClient(mc -> KeyMapping.set(k,false));
        verify(context, base, 1);
        context.runOnClient(mc -> {
            binding.setKey(binding.getDefaultKey());
            KeyMapping.resetMapping();
            mc.options.save();
            scroll(mc,1);
            check(mc.player.getInventory().getSelectedSlot() != base[3], "Hotbar stayed blocked");
            mc.player.getInventory().setSelectedSlot((int)base[3]);
        });
        MCVulkanRTClient.LOG.info("ZOOM_PASS: C=3x wheel=3.3/2.97 range=1..50 rebind=K restored=C");
        verifyHud(context, binding);
    }

    private static void verifyHud(ClientGameTestContext context, KeyMapping zoom) {
        var h = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_H);
        var j = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_J);
        var hud = context.computeOnClient(mc -> KeyMapping.get("key.mcvulkanrt.hud"));
        boolean visible = RenderSettings.STATUS_HUD.enabled();
        context.runOnClient(mc -> {
            check(Arrays.asList(mc.options.keyMappings).contains(hud) && hud.getCategory() == zoom.getCategory() && hud.matches(h), "HUD key not grouped with zoom");
            var controls = new KeyBindsScreen(null, mc.options);
            mc.gui.setScreen(controls);
            controls.selectedKey = hud;
            controls.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE,0,0));
            check(hud.isUnbound() && !StatusHud.keyHint(false).getString().contains(" H "), "HUD hint still shows H");
            controls.selectedKey = hud;
            controls.keyPressed(new KeyEvent(GLFW.GLFW_KEY_J,0,0));
            controls.onClose();
            mc.options.save();
            hud.setKey(h);
            mc.options.load();
            KeyMapping.resetMapping();
            check(hud.matches(j) && StatusHud.keyHint(false).getString().contains("J") && StatusHud.keyHint(true).getString().contains("J"), "HUD rebind not reflected in hints");
            KeyMapping.click(h);
        });
        context.waitTicks(6);
        check(RenderSettings.STATUS_HUD.enabled() == visible, "Old H binding still toggles HUD");
        context.takeScreenshot("hud-rebound");
        context.runOnClient(mc -> KeyMapping.click(j));
        context.waitTicks(3);
        check(RenderSettings.STATUS_HUD.enabled() != visible, "Rebound HUD key did not toggle");
        context.runOnClient(mc -> KeyMapping.click(j));
        context.waitTicks(3);
        check(RenderSettings.STATUS_HUD.enabled() == visible, "HUD visibility not restored");
        context.runOnClient(mc -> { hud.setKey(h); KeyMapping.resetMapping(); mc.options.save(); });
        MCVulkanRTClient.LOG.info("HUD_BINDING_PASS: H -> unbound -> J -> reload -> toggle -> H");
    }

    private static void verify(ClientGameTestContext context, double[] base, double factor) {
        context.waitTicks(3);
        context.runOnClient(mc -> {
            float fov = mc.gameRenderer.mainCamera().getFov();
            check(Math.abs(fov-base[0]/factor) < .01, "FOV " + fov + " at " + factor + "x instead of " + base[0]/factor);
            check(Math.abs(hand(mc)-base[1]/factor) < .01, "Hand projection not synchronized");
            check(Math.abs(ViewZoom.sensitivity(base[2])-base[2]/factor) < 1e-8, "Sensitivity mismatch");
            check(mc.options.sensitivity().get() == base[2], "Persistent sensitivity changed");
            check(mc.player.getInventory().getSelectedSlot() == base[3], "Hotbar changed");
        });
    }

    private static float hand(Minecraft mc) {
        try {
            var field = Camera.class.getDeclaredField("hudFov");
            field.setAccessible(true);
            return field.getFloat(mc.gameRenderer.mainCamera());
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static void scroll(Minecraft mc, double amount) {
        try {
            var method = MouseHandler.class.getDeclaredMethod("onScroll", long.class, double.class, double.class);
            method.setAccessible(true);
            method.invoke(mc.mouseHandler,mc.getWindow().handle(),0.0,amount);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
