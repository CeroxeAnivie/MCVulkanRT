package top.ceroxe.mcvulkanrt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Properties;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.SoundOptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;
import net.minecraft.network.chat.Component;
import top.ceroxe.mcvulkanrt.ui.UiTheme;

/** Runs only in the disposable client game-test directory. Drive the same menu button the player sees. */
final class RenderOptionsScreenGameTest {
    static void run(ClientGameTestContext context) {
        if (Boolean.getBoolean("mcvulkanrt.checkFirstRun") || Boolean.getBoolean("mcvulkanrt.checkReturning")) {
            context.runOnClient(client -> {
                boolean fresh = Boolean.getBoolean("mcvulkanrt.checkFirstRun");
                var options = client.options;
                MCVulkanRTClient.LOG.info("DISPLAY_STARTUP fresh={} vsync={} cap={}", fresh, options.enableVsync().get(), options.framerateLimit().get());
                check(options.enableVsync().get() == !fresh && options.framerateLimit().get() == (fresh ? 260 : 90), "Wrong startup display settings");
                if (fresh) {
                    options.enableVsync().set(true);
                    options.framerateLimit().set(90);
                    options.save();
                }
            });
            return;
        }
        var options = context.computeOnClient(client -> {
            // The game-test runner forces a five-chunk distance. Exercise the normal player value instead.
            client.options.renderDistance().set(12);
            var menu = new OptionsScreen(client.gui.screen(), client.options, false);
            client.gui.setScreen(menu);
            return menu;
        });
        context.waitTicks(2);
        context.runOnClient(client -> {
            openButton(options, "options.sounds");
            check(client.gui.screen() instanceof SoundOptionsScreen, "Sound menu must remain vanilla");
            client.gui.screen().onClose();
            check(client.gui.screen() == options, "Sound menu returned to the wrong screen");
        });
        var screen = open(context, options);
        context.takeScreenshot("graphics-general");
        context.runOnClient(client -> {
            var session = screen.session();
            checkImpactLabels(session);
            var profile = session.menuRows().stream().filter(r -> r.id().equals("qualityProfile")).findFirst().orElseThrow();
            if (Boolean.getBoolean("mcvulkanrt.expectFreshSettings")) {
                check(profile.value() == 2 && !profile.modified(), "Fresh install is not Balanced");
            }
            profile.reset();
            check(profile.value() == 2 && profile.defaultValue() == 2 && profile.defaultText().equals(profile.valueText()),
                    "Profile reset is not Balanced");
            session.require("dielectricRefinement").set(0);
            check(profile.value() == 0, "Disabled refinement should be Custom");
            int[] decrement = screen.view().bounds("qualityProfile");
            check(decrement != null, "Missing profile selector");
            for (int index = 1; index <= 4; index++) {
                click(screen, decrement[0] + decrement[2] + 3, decrement[1] + decrement[3]/2);
                check(profile.value() == index, "Profile not detected");
                check(session.require("dielectricRefinement").value() == (index == 1 ? 0 : 1), "Incorrect glass detail");
                check(profile.impactLevel() == Math.min(index,3), "Wrong preset impact");
                check(session.require("shadowScale").impactLevel() == new int[]{0,1,2,2,3}[index], "Wrong shadow impact");
                check(session.require("shadowScale").value() == new int[]{0,5,3,2,1}[index], "Wrong shadow profile");
                check(session.require("renderDistance").selected().equals(index * 4 + 4), "Wrong view distance");
                check(!session.require("frameGeneration").changed() && !session.require("rt").changed(), "Hardware switches changed");
            }
            click(screen, decrement[0] + decrement[2] + 3, decrement[1] + decrement[3]/2);
            check(profile.value() == 0 && session.require("dielectricRefinement").value() == 0,
                    "Custom did not restore the previous glass detail setting");
            profile.set(2);
            session.require("shadowScale").set(4);
            check(profile.value() == 0, "Edited profile was not custom");
            session.undo();
            check(screen.view().bounds("qualityProfile") != null, "Profile not visible on home page");
        });
        String gameLanguage = context.computeOnClient(client -> client.getLanguageManager().getSelected());
        String distanceName = context.computeOnClient(client -> screen.session().require("renderDistance").label().getString());
        context.runOnClient(client -> {
            screen.session().require("windSpeed").set(81);
            click(screen, "language");
            checkImpactLabels(screen.session());
            check(screen.session().require("windSpeed").value() == 81, "Language switch lost a staged value");
            check(client.getLanguageManager().getSelected().equals(gameLanguage), "Graphics changed Minecraft language");
            check(!screen.session().require("renderDistance").label().getString().equals(distanceName), "Vanilla caption did not switch");
            check(!screen.session().require("rt").label().getString().startsWith("mcvulkanrt."), "Mod caption missing");
        });
        context.waitTicks(4);
        context.takeScreenshot("graphics-alt-language");
        context.runOnClient(client -> {
            int height = screen.view().bounds("info")[3];
            check(screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_H,0,0)), "H did not expand help");
            check(screen.view().bounds("info")[3] > height, "Long description did not expand");
            click(screen, "info");
            check(screen.view().bounds("info")[3] == height, "Help card did not collapse");
            click(screen, "language");
            check(screen.session().require("renderDistance").label().getString().equals(distanceName), "Second switch did not restore original language");
            click(screen, "undo");
        });
        context.runOnClient(client -> client.getWindow().setWindowed(960, 720));
        context.waitTicks(10);
        context.takeScreenshot("graphics-narrow");
        context.runOnClient(client -> {
            check(screen.view().bounds("done") != null, "Narrow layout lost its navigation");
            client.getWindow().setWindowed(1920, 1080);
        });
        context.waitTicks(10);
        context.runOnClient(client -> client.options.guiScale().set(3));
        context.waitTicks(4);
        context.takeScreenshot("graphics-wide");
        context.runOnClient(client -> checkShadowSteps(screen));
        context.runOnClient(client -> client.options.guiScale().set(0));
        context.waitTicks(4);
        int distance = context.computeOnClient(client -> client.options.renderDistance().get());
        context.runOnClient(client -> {
            var session = screen.session();
            check(session.rows().size() == RenderSettings.values().length + 42, "Catalog is incomplete");
            check(screen.view().bounds("rt") != null && screen.view().bounds("renderDistance") != null,
                    "First page should show ray tracing and render distance without scrolling");
            for (var row : session.rows()) {
                check(!row.label().getString().startsWith("mcvulkanrt."), "Missing label: " + row.id());
                check(!row.valueText().getString().startsWith("mcvulkanrt."), "Missing value: " + row.id());
                check(row.min() <= row.value() && row.value() <= row.max(), "Value out of range: " + row.id());
                row.description();
                check(!row.impactText().getString().startsWith("mcvulkanrt."), "Missing impact: " + row.id());
                check(!row.statusText().getString().startsWith("mcvulkanrt."), "Missing status: " + row.id());
                row.disabledReason();
                row.defaultText();
            }
            session.require("graphicsPreset").set(0);
            check(client.options.renderDistance().get() == distance, "Preset escaped the staged transaction");
            check(session.require("renderDistance").selected().equals(8), "Fast preset did not update staged distance");
            session.resetAll();
            check(session.require("enableVsync").selected().equals(false) && session.require("framerateLimit").selected().equals(260),
                    "Display reset should be uncapped without VSync");
            check(session.menuRows().stream().anyMatch(r -> r.id().equals("qualityProfile") && r.value()==2 && !r.modified()),
                    "Reset all did not restore Balanced");
            check(session.require("cloudStatus").selected() == net.minecraft.client.CloudStatus.FANCY, "Cloud reset is not high quality");
            check(session.require("cloudStatus").defaultText().getString().equals(session.language.chinese ? "高品质" : "High Quality"), "Incorrect cloud caption");
            for (var row : session.rows()) check(row.value() == row.defaultValue(), "Wrong program default: " + row.id());
            check(session.require("renderDistance").selected().equals(12), "Factory reset confused the preset with vanilla defaults");
            session.undo();
            click(screen, "rt");
            check(session.require("rt").value() == 0, "Common RT shortcut and dedicated page did not share the draft");
            click(screen, "raytracing");
            check(!session.require("localLights").enabled(), "Shortcut did not update dependencies");
            click(screen, "undo");
        });
        context.waitTicks(3);
        context.takeScreenshot("graphics-raytracing");
        context.runOnClient(client -> {
            check(RenderSettings.RT.enabled(), "Expected RT on in the fixture");
            click(screen, "rt");
            check(!screen.session().require("localLights").enabled(), "Disabled parent did not lock child");
            check(RenderSettings.RT.enabled(), "Draft changed the renderer before Apply");
            UiTheme.resourcesReloaded();
        });
        context.waitTicks(7);
        context.runOnClient(client -> {
            check(screen.view().pageIndex() == 2 && screen.session().require("rt").value() == 0, "Reload lost tab or draft");
            click(screen, "undo");
            check(!screen.session().changed() && screen.session().require("localLights").enabled(), "Undo failed");
            screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_F, 0, GLFW.GLFW_MOD_CONTROL));
            for (char c : "shadowScale".toCharArray()) screen.charTyped(new CharacterEvent(c));
            check(screen.view().searchQuery().equals("shadowScale"), "Could not type a setting id");
            UiTheme.resourcesReloaded();
        });
        context.waitTicks(7);
        context.runOnClient(client -> {
            check(screen.view().searchQuery().equals("shadowScale") && screen.view().bounds("shadowScale") != null,
                    "Search results were lost on reload");
            checkShadowSteps(screen);
            screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            check(screen.view().searchQuery().isEmpty() && client.gui.screen() == screen, "Escape did not clear the search");
            click(screen, "performance");
        });
        context.waitTicks(3);
        context.runOnClient(client -> {
            var draft = screen.session();
            var slider = screen.view().bounds("chunkBuildThreads");
            check(slider != null, "Missing chunk thread slider");
            int y = slider[1] + slider[3]/2;
            var down = new MouseButtonEvent(slider[0]+2, y, new MouseButtonInfo(0, 0));
            var end = new MouseButtonEvent(slider[0]+slider[2]+5, y, new MouseButtonInfo(0, 0));
            check(screen.mouseClicked(down, false), "Slider missed");
            check(screen.mouseDragged(end, slider[2]+3, 0), "Lost slider capture");
            screen.mouseReleased(end);
            check(draft.require("chunkBuildThreads").value() == 64, "Dragging outside did not clamp to maximum");
            draft.require("chunkBuildThreads").set(7);
            draft.require("entityOcclusion").set(1);
            draft.require("renderDistance").set(distance == 8 ? 7 : 6);
            check(RenderSettings.CHUNK_BUILD_THREADS.value() != 7, "Slider published before Apply");
            check(client.options.renderDistance().get() == distance, "Vanilla value changed before Apply");
        });
        context.waitTicks(2);
        context.takeScreenshot("graphics-performance");
        context.runOnClient(client -> {
            var path = FabricLoader.getInstance().getConfigDir().resolve("mcvulkanrt-render.properties");
            var nativePath = client.options.getFile().toPath();
            try {
                var config = Files.readAllBytes(path);
                var original = Files.readAllBytes(nativePath);
                try {
                    Files.writeString(path, "bad=\\uZZZZ\n");
                    click(screen, "apply");
                    check(screen.session().changed(), "Lost draft after failed write");
                    check(java.util.Arrays.equals(original, Files.readAllBytes(nativePath)), "Failed write changed options.txt");
                    check(client.options.renderDistance().get() == distance, "Failed write changed live distance");
                    check(RenderSettings.CHUNK_BUILD_THREADS.value() != 7, "Failed write published mod change");
                    check(Files.readString(path).equals("bad=\\uZZZZ\n"), "Bad config was overwritten");
                } finally { Files.write(path, config); }
            } catch (IOException ex) { throw new UncheckedIOException(ex); }
        });
        context.waitTicks(2);
        context.takeScreenshot("graphics-save-failure");
        context.runOnClient(client -> {
            click(screen, "message");
            check(screen.view().bounds("messageCard") != null, "Could not read save error");
            click(screen, "messageCard");
            click(screen, "apply");
            expectSaved(RenderSettings.CHUNK_BUILD_THREADS, "7");
            expectSaved(RenderSettings.ENTITY_OCCLUSION, "1");
            int expected = distance == 8 ? 9 : 8;
            check(client.options.renderDistance().get() == expected, "Vanilla distance was not applied");
            try {
                var file = Files.readString(client.options.getFile().toPath());
                check(file.lines().anyMatch(line -> line.equals("renderDistance:" + expected)), "Vanilla save missing");
                check(!file.contains("chunkBuildThreads:"), "Mod value leaked into vanilla options");
            } catch (IOException error) { throw new UncheckedIOException(error); }
            check(!screen.session().changed(), "Apply left pending edits");
            click(screen, "done");
            check(client.gui.screen() == options, "Done did not return to Options");
        });
        var reopened = open(context, options);
        context.runOnClient(client -> {
            check(reopened.session().require("chunkBuildThreads").value() == 7, "Reopen lost the slider");
            reopened.session().require("entityOcclusion").reset();
            reopened.session().require("chunkBuildThreads").reset();
            reopened.session().require("renderDistance").set(distance - 2);
        });
        context.waitTicks(2);
        context.runOnClient(client -> {
            click(reopened, "apply");
            expectSaved(RenderSettings.ENTITY_OCCLUSION, null);
            expectSaved(RenderSettings.CHUNK_BUILD_THREADS, null);
            click(reopened, "camera");
        });
        context.waitTicks(3);
        context.takeScreenshot("graphics-camera");
        context.runOnClient(client -> {
            reopened.session().require("photoLens").set(3);
            check(reopened.session().require("lensBlur").enabled(), "Lens controls did not follow a draft");
            click(reopened, "reset");
            check(reopened.session().require("photoLens").value() == RenderSettings.PHOTO_LENS.fallback(), "Page reset failed");
            check(!reopened.session().require("rt").changed(), "Page reset cleared an unrelated override");
            reopened.session().undo();
        });
        context.runOnClient(client -> {
            click(reopened, "vanilla");
            check(client.gui.screen() instanceof VideoSettingsScreen, "Vanilla fallback looped back to mod");
            client.gui.screen().onClose();
            check(client.gui.screen() == options, "Vanilla returned to wrong parent");
        });
        var pending = open(context, options);
        var time = new java.util.concurrent.atomic.AtomicLong();
        boolean wasFull = context.computeOnClient(client -> client.getWindow().isFullscreen());
        context.runOnClient(client -> {
            pending.clock(time::get);
            pending.session().require("fullscreen").set(wasFull ? 0 : 1);
            pending.session().require("bloom").set(73);
            click(pending, "apply");
            check(client.gui.screen() instanceof DisplayTrial, "Expected display timeout dialog");
            check(client.getWindow().isFullscreen() != wasFull, "Trial did not change window");
            check(client.options.fullscreen().get() == wasFull, "Trial leaked to options");
        });
        context.waitTicks(4);
        context.takeScreenshot("graphics-display-trial");
        time.set(16_000_000_000L);
        context.waitTicks(5);
        context.runOnClient(client -> {
            check(client.gui.screen() == pending && client.getWindow().isFullscreen() == wasFull, "Display timeout did not restore");
            check(pending.session().require("bloom").value() == 73, "Display timeout lost unrelated edits");
            check(!pending.session().require("fullscreen").changed(), "Expired display mode retained");
            pending.session().undo();
        });
        // Accept, persist, and then restore the fixture using a second confirmation.
        for (boolean full : new boolean[]{!wasFull, wasFull}) {
            context.runOnClient(client -> {
                pending.session().require("fullscreen").set(full ? 1 : 0);
                click(pending, "apply");
                check(client.gui.screen() instanceof DisplayTrial, "Missing trial before saving");
            });
            context.waitTicks(3);
            context.runOnClient(client -> {
                var confirm = client.gui.screen();
                var yes = confirm.children().stream().filter(Button.class::isInstance).map(Button.class::cast).findFirst().orElseThrow();
                click(confirm, yes.getX()+5, yes.getY()+5);
                check(client.gui.screen() == pending && !pending.session().changed(), "Confirmed full screen not saved");
                check(client.options.fullscreen().get() == full && client.getWindow().isFullscreen() == full, "Window/option diverged");
                try {
                    check(Files.readAllLines(client.options.getFile().toPath()).contains("fullscreen:" + full), "Display acceptance not persisted");
                } catch (IOException ex) { throw new UncheckedIOException(ex); }
            });
            context.waitTicks(3);
        }
        context.runOnClient(client -> {
            var mode = pending.session().require("fullscreenResolution");
            if (mode.max() > 0) {
                var original = client.getWindow().getPreferredFullscreenVideoMode();
                mode.set(mode.value() == mode.max() ? 0 : mode.max());
                click(pending, "apply");
                boolean rejected = client.gui.screen() == pending;
                if (!rejected) {
                    check(client.gui.screen() instanceof DisplayTrial, "Resolution did not start trial");
                    client.gui.screen().keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE,0,0));
                }
                check(client.getWindow().getPreferredFullscreenVideoMode().equals(original) && client.getWindow().isFullscreen() == wasFull,
                        "Escape did not restore resolution");
                check(!pending.session().displayChanged(), "Invalid mode remained staged");
                MCVulkanRTClient.LOG.info("GRAPHICS_RESOLUTION_RESTORE_PASS rejected={}", rejected);
            }
        });
        context.waitTicks(3);
        context.runOnClient(client -> {
            var profile = pending.session().menuRows().stream().filter(r -> r.id().equals("qualityProfile")).findFirst().orElseThrow();
            profile.set(2);
            click(pending,"apply");
            check(!pending.session().changed() && client.options.renderDistance().get() == 12, "Balanced preset not applied");
            click(pending,"done");
        });
        var saved = open(context, options);
        context.runOnClient(client -> {
            check(saved.session().menuRows().stream().anyMatch(r -> r.id().equals("qualityProfile") && r.value()==2), "Applied profile not recognized");
            check(saved.session().require("dielectricRefinement").value() == 1, "Balanced lost glass detail on reload");
            MCVulkanRTClient.LOG.info("BALANCED_PROFILE_PASS: reset=2 glassDetail=on reload=2");
            saved.session().require("chunkBuildThreads").set(9);
            saved.onClose();
            check(client.gui.screen() instanceof ConfirmScreen, "No pending changes confirmation");
            check(RenderSettings.CHUNK_BUILD_THREADS.value() != 9, "Close committed unsaved changes");
            client.gui.setScreen(options);
        });
        if (FabricLoader.getInstance().isDevelopmentEnvironment()) verifyBrokenTheme(context, options);
        context.runOnClient(client -> options.onClose());
        MCVulkanRTClient.LOG.info("RENDER_OPTIONS_SCREEN_SMOKE_PASS: rows={}", screen.session().rows().size());
    }

    private static void checkShadowSteps(RenderOptionsScreen screen) {
        var shadow = screen.session().require("shadowScale");
        int previous = shadow.value();
        int[] first = screen.view().bounds("shadowScale");
        check(first != null, "Shadow selector not visible");
        for (int i = 0; i < 5; i++) {
            click(screen, first[0] + i * first[2] + first[2] / 2, first[1] + first[3] / 2);
            check(shadow.value() == 5-i, "Shadow segment not mapped left to right: " + i);
        }
        screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_LEFT, 0, 0));
        check(shadow.value() == 2, "Left did not lower quality");
        screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_RIGHT, 0, 0));
        check(shadow.value() == 1, "Right did not raise quality");
        screen.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
        check(shadow.value() == 5, "Full resolution did not wrap back to 1/5");
        shadow.set(previous);
        MCVulkanRTClient.LOG.info("SHADOW_ORDER_PASS page={}", screen.view().pageIndex());
    }

    private static void checkImpactLabels(GraphicsSession session) {
        var limit = session.require("framerateLimit");
        check(limit.label().getString().equals(session.language.chinese ? "最大渲染帧率" : "Max Render FPS"), "Wrong render cap label");
        check(!limit.valueText().getString().contains(":"), "Render FPS value repeats the old caption");
        String[] names = session.language.chinese ? new String[]{"", "小", "中", "大"} : new String[]{"", "Low", "Medium", "High"};
        int[] totals = new int[4];
        for (var row : session.menuRows()) {
            int level = row.impactLevel();
            check(level >= 1 && level <= 3, "Missing impact level for " + row.id());
            String text = row.impactText().getString();
            check(!text.contains("mcvulkanrt.") && text.contains(names[level]), "Unexpected impact for " + row.id() + ": " + text);
            totals[level]++;
        }
        check(totals[1] > 0 && totals[2] > 0 && totals[3] > 0, "Missing impact band");
        MCVulkanRTClient.LOG.info("GRAPHICS_IMPACT_PASS: chinese={} high={} medium={} low={}", session.language.chinese, totals[3], totals[2], totals[1]);
    }

    private static void verifyBrokenTheme(ClientGameTestContext context, Screen options) {
        String previous = System.getProperty("mcvulkanrt.ui.devRoot");
        try {
            var root = Files.createTempDirectory(FabricLoader.getInstance().getGameDir(), "test-theme-");
            for (String name : new String[]{"ui/styles/theme.pss", "ui/screens/graphics.pml"}) {
                var path = root.resolve(name);
                Files.createDirectories(path.getParent());
                try (var stream = RenderOptionsScreenGameTest.class.getResourceAsStream("/assets/mcvulkanrt/" + name)) {
                    Files.copy(java.util.Objects.requireNonNull(stream), path);
                }
            }
            System.setProperty("mcvulkanrt.ui.devRoot", root.toString());
            var host = open(context, options);
            context.runOnClient(client -> host.session().require("bloom").set(71));
            var css = root.resolve("ui/styles/theme.pss");
            String original = Files.readString(css);
            Files.writeString(css, ".screen { bg: var(--missing); }");
            UiTheme.resourcesReloaded();
            context.waitTicks(8);
            context.takeScreenshot("graphics-bad-resource");
            context.runOnClient(client -> {
                check(host.session().require("bloom").value() == 71 && host.view().bounds("done") != null, "Invalid theme replaced a live draft");
                client.gui.setScreen(options);
                openButton(options, "options.video");
                check(client.gui.screen() instanceof net.minecraft.client.gui.screens.AlertScreen, "No broken resource warning");
                openButton(client.gui.screen(), "options.video");
                check(client.gui.screen() instanceof VideoSettingsScreen, "Resource failure did not offer vanilla");
                client.gui.screen().onClose();
            });
            Files.writeString(css, original);
            var recovered = open(context, options);
            context.runOnClient(client -> click(recovered,"done"));
            MCVulkanRTClient.LOG.info("GRAPHICS_RELOAD_RECOVERY_PASS");
        } catch (IOException error) { throw new UncheckedIOException(error); }
        finally {
            if (previous == null) System.clearProperty("mcvulkanrt.ui.devRoot");
            else System.setProperty("mcvulkanrt.ui.devRoot",previous);
        }
    }

    static void verifyPreview(ClientGameTestContext context) {
        boolean hudHidden = context.computeOnClient(client -> client.gui.hud.isHidden());
        var menu = context.computeOnClient(client -> {
            var options = new OptionsScreen(client.gui.screen(), client.options, false);
            client.gui.setScreen(options);
            return options;
        });
        var screen = open(context, menu);
        context.runOnClient(client -> {
            screen.session().require("photoColor").set(6);
            screen.session().require("bloom").set(48);
            screen.session().require("sunRadius").set(127);
            screen.session().preview(true, false);
            check(RenderSettings.BLOOM.value() == 48 && RenderSettings.SUN_RADIUS.value() == 100, "Release-only preview leaked");
        });
        context.waitTicks(6);
        check(RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE, "RT stopped during live preview");
        context.takeScreenshot("preview-grayscale");
        context.runOnClient(client -> {
            check(client.gui.hud.isHidden(), "HUD occludes preview");
            var box = screen.view().bounds("peek");
            check(screen.mouseClicked(new MouseButtonEvent(box[0]+2,box[1]+2,new MouseButtonInfo(0,0)),false), "Peek missed");
        });
        context.waitTicks(4);
        context.takeScreenshot("preview-new");
        context.runOnClient(client -> screen.mouseReleased(new MouseButtonEvent(0,0,new MouseButtonInfo(0,0))));
        context.runOnClient(client -> {
            check(RenderSettings.SUN_RADIUS.value() == 127 && RenderSettings.PHOTO_COLOR.value() == 6, "Preview not active");
            expectSaved(RenderSettings.PHOTO_COLOR, null);
            var box = screen.view().bounds("compare");
            check(box != null, "Missing compare button");
            check(screen.mouseClicked(new MouseButtonEvent(box[0]+2,box[1]+2,new MouseButtonInfo(0,0)),false), "Compare missed");
        });
        context.waitTicks(5);
        check(RenderStatus.current().mode() == RenderStatus.Mode.ACTIVE, "RT stopped during original comparison");
        context.takeScreenshot("preview-original");
        context.runOnClient(client -> {
            check(RenderSettings.PHOTO_COLOR.value() == 8 && RenderSettings.BLOOM.value() == 100, "Compare did not restore original");
            screen.mouseReleased(new MouseButtonEvent(0,0,new MouseButtonInfo(0,0)));
        });
        context.waitTicks(4);
        context.runOnClient(client -> {
            check(RenderSettings.PHOTO_COLOR.value() == 6, "Release did not resume preview");
            click(screen, "undo");
            check(RenderSettings.PHOTO_COLOR.value() == 8, "Undo did not restore original");
            screen.session().require("photoColor").set(1);
        });
        context.waitTicks(4);
        context.runOnClient(client -> {
            screen.onClose();
            check(RenderSettings.PHOTO_COLOR.value() == 8, "Leaving leaked preview");
            check(client.gui.hud.isHidden() == hudHidden, "Menu changed HUD preference");
            client.gui.setScreen(null);
        });
        MCVulkanRTClient.LOG.info("GRAPHICS_PREVIEW_PASS");
    }

    private static RenderOptionsScreen open(ClientGameTestContext context, Screen menu) {
        context.waitTicks(2);
        var graphics = context.computeOnClient(client -> {
            openButton(menu, "options.video");
            check(client.gui.screen() instanceof RenderOptionsScreen, "Video button did not open the graphics screen");
            return (RenderOptionsScreen)client.gui.screen();
        });
        context.waitTicks(4);
        return graphics;
    }

    private static void openButton(Screen menu, String titleKey) {
        var entry = menu.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.getMessage().equals(Component.translatable(titleKey))).findFirst().orElseThrow();
        click(menu, entry.getX()+entry.getWidth()/2, entry.getY()+entry.getHeight()/2);
    }

    private static void expectSaved(RenderSettings setting, String value) {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(FabricLoader.getInstance().getConfigDir().resolve("mcvulkanrt-render.properties"))) {
            properties.load(reader);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
        check(java.util.Objects.equals(value, properties.getProperty(setting.key())), "Unexpected saved override for " + setting.key());
        check(properties.getProperty("renderDistance") == null, "Vanilla setting leaked into mod config");
    }

    private static void click(RenderOptionsScreen screen, String id) {
        int[] box = screen.view().bounds(id);
        check(box != null, "Missing target " + id);
        click(screen, box[0] + box[2]/2, box[1] + box[3]/2);
    }

    private static void click(Screen screen, int x, int y) {
        var event = new MouseButtonEvent(x, y, new MouseButtonInfo(0, 0));
        check(screen.mouseClicked(event, false), "Click missed at " + x + "," + y);
        screen.mouseReleased(event);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
