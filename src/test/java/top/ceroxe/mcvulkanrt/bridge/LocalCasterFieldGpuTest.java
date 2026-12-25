package top.ceroxe.mcvulkanrt.bridge;

import java.nio.ByteBuffer;
import java.util.List;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import top.ceroxe.rt.renderer.api.SparseLightSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

@Tag("native")
class LocalCasterFieldGpuTest {
    @Test
    void offscreenSupportKeepsItsPageAndGridDropsRetiredLights() {
        assertTrue(glfwInit(), "GLFW initialization");
        long window = 0;
        try {
            glfwDefaultWindowHints();
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 5);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(32, 32, "Local caster field", 0, 0);
            assertNotEquals(0L, window, "OpenGL 4.5 context");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            verifyField();
            verifySparseDepth();
            verifyLayerTransition();
        } finally {
            if (window != 0) {
                GL.setCapabilities(null);
                glfwMakeContextCurrent(0);
                glfwDestroyWindow(window);
            }
            glfwTerminate();
        }
    }

    private static void verifyLayerTransition() {
        int fbo = glCreateFramebuffers();
        int depth = glCreateTextures(GL_TEXTURE_2D_ARRAY);
        int colours = DirectionalCasterField.transmission(32, 32, 2);
        try {
            glTextureStorage3D(depth, 1, GL_DEPTH_COMPONENT32F, 32, 32, 2);
            glNamedFramebufferTexture(fbo, GL_DEPTH_ATTACHMENT, depth, 0);
            glNamedFramebufferTexture(fbo, GL_COLOR_ATTACHMENT0, colours, 0);
            assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckNamedFramebufferStatus(fbo, GL_FRAMEBUFFER));
            glNamedFramebufferTextureLayer(fbo, GL_DEPTH_ATTACHMENT, depth, 0, 1);
            assertEquals(GL_FRAMEBUFFER_INCOMPLETE_LAYER_TARGETS, glCheckNamedFramebufferStatus(fbo, GL_FRAMEBUFFER));
            DirectionalCasterField.attachPage(fbo, depth, colours, 1);
            assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckNamedFramebufferStatus(fbo, GL_FRAMEBUFFER));
        } finally {
            glDeleteFramebuffers(fbo);
            glDeleteTextures(depth);
            glDeleteTextures(colours);
        }
    }

    private static void verifySparseDepth() {
        int field = glCreateTextures(GL_TEXTURE_2D_ARRAY);
        // Deliberately end the active rectangle in a partial 128x128 tile.
        int side = 352;
        glTextureStorage3D(field, 1, GL_DEPTH_COMPONENT32F, side, side, 2);
        try (var backing = new MovingCutouts.Backing()) {
            var page = new DirectionalCasterField.Page();
            page.set(1, 0, 0, 16);
            page.right = page.top = side;
            var edge = new MovingCutouts.Run(0, 1, true, false, new double[]{4, 0, 4, 11, 1, 11});
            var outside = new MovingCutouts.Run(1, 2, true, false, new double[]{20, 0, 0, 21, 1, 1});
            assertTrue(backing.mark(edge, page, side, 16, 0, 0, 0));
            assertTrue(backing.mark(edge, page, side, 16, 0, 0, 0));
            assertFalse(backing.mark(outside, page, side, 16, 0, 0, 0));
            glClearTexImage(field, 0, GL_DEPTH_COMPONENT, GL_FLOAT, new float[]{.25f});
            backing.save(field, 1, side);
            glClearTexImage(field, 0, GL_DEPTH_COMPONENT, GL_FLOAT, new float[]{.75f});
            backing.restore(field, 1, side, false);
            float[] depth = new float[2 * side * side];
            glGetTextureImage(field, 0, GL_DEPTH_COMPONENT, GL_FLOAT, depth);
            assertEquals(.75f, depth[side * side - 1], "other angular page");
            assertEquals(.75f, depth[side * side], "untouched tile");
            assertEquals(.25f, depth[side * side + 244 * side + 244], "first occupied tile");
            assertEquals(.25f, depth[depth.length - 1], "last occupied tile");
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            glDeleteTextures(field);
        }
    }

    private static void verifyField() {
        var camera = CameraFrame.create(1, 32, 32,
                new Matrix4f().setPerspective((float) Math.toRadians(65), 1, 1000, .05f, true),
                new Matrix4f(), 0, 0, 0);
        // -Z is forward. At z=-8.5 the right edge is x≈5.4; x=11.5 is offscreen,
        // but this source's Manhattan support contains the in-frame receiver (5,0,-8.5).
        var offscreen = source(1, 11.5, .5, -8.5, 8, false, false);
        var shortReach = source(6, 11.5, .5, -8.5, 1, false, false);
        var behind = source(2, .5, .5, 30.5, 5, false, false);
        var torch = source(3, -3.5, .5, -9.5, 5, false, true);
        var moving = source(4, 3.5, .5, -10.5, 5, true, false);
        var mask = new FeatureShadowMask();
        int texture;
        var field = new LocalCasterField();
        try (field) {
            mask.sources(List.of(torch, behind, offscreen, shortReach), List.of(moving));
            field.update(camera, mask);
            assertEquals(List.of(torch, offscreen, moving), field.lights());
            assertEquals(-1, field.slot(behind), "source and its support are entirely behind the camera");
            assertEquals(-1, field.slot(shortReach), "same offscreen position, but its support cannot reach the view");
            int offscreenSlot = field.slot(offscreen), movingSlot = field.slot(moving), torchSlot = field.slot(torch);
            assertTrue(offscreenSlot >= 0 && movingSlot >= 0 && torchSlot >= 0);
            assertEquals(3, java.util.Set.of(offscreenSlot, movingSlot, torchSlot).size());

            texture = field.texture();
            assertTrue(glIsTexture(texture));
            assertEquals(3 * LocalCasterField.SIZE, glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_WIDTH));
            assertEquals(2 * LocalCasterField.SIZE, glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_HEIGHT));
            assertTrue(glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_DEPTH) > Math.max(torchSlot, Math.max(offscreenSlot, movingSlot)));
            assertEquals(GL_DEPTH_COMPONENT16, glGetTextureLevelParameteri(texture, 0, GL_TEXTURE_INTERNAL_FORMAT));

            ByteBuffer first = ReceiverLightGrid.pack(field.lights(), field);
            assertEquals(3, first.getInt(8));
            assertEquals((torchSlot + 1) | (1 << 17), flags(first, 0), "torch is static with spherical visibility");
            assertEquals(offscreenSlot + 1, flags(first, 1), "ordinary static box support");
            assertEquals((movingSlot + 1) | (1 << 16) | (1 << 17), flags(first, 2), "moving source and spherical visibility");
            assertTrue(cellContains(first, ReceiverLightGrid.key(0, 0, -2), 1),
                    "offscreen source must reach a grid cell containing a visible receiver");

            mask.sources(List.of(offscreen, torch), List.of(moving));
            field.update(camera, mask);
            assertEquals(List.of(offscreen, torch, moving), field.lights());
            assertEquals(offscreenSlot, field.slot(offscreen));
            assertEquals(torchSlot, field.slot(torch));
            assertEquals(movingSlot, field.slot(moving));

            mask.sources(List.of(offscreen), List.of(moving));
            field.update(camera, mask);
            assertEquals(List.of(offscreen, moving), field.lights());
            assertEquals(-1, field.slot(torch));
            assertEquals(offscreenSlot, field.slot(offscreen));
            assertEquals(movingSlot, field.slot(moving));
            assertEquals(texture, field.texture(), "retiring a source does not reallocate the array");

            ByteBuffer next = ReceiverLightGrid.pack(field.lights(), field);
            assertEquals(2, next.getInt(8));
            assertEquals(offscreenSlot + 1, flags(next, 0));
            assertEquals((movingSlot + 1) | (1 << 16) | (1 << 17), flags(next, 1));
            assertTrue(cellContains(next, ReceiverLightGrid.key(0, 0, -2), 0), "the receiver cell uses the new record index");
            int end = next.getInt(4), firstRef = end - next.getInt(12);
            for (int i = firstRef; i < end; i++) {
                int reference = next.getInt(i * Integer.BYTES);
                assertTrue(reference == end || reference == end + 12, "retired light left a grid reference");
            }

            var range = source(5, .5, .5, .5, 15, false, false);
            assertTrue(LocalCasterField.intersects(range, 0, 0, 0));
            assertTrue(LocalCasterField.intersects(range, 16, 0, 0), "support reaches into the neighboring section");
            assertFalse(LocalCasterField.intersects(range, 32, 0, 0), "beyond the axial support");
            assertFalse(LocalCasterField.intersects(range, 16, 16, 0), "outside L1 support despite overlapping its AABB");
            for(int edge:new int[]{64,40,32,24,128,32}){
                field.update(camera,mask,edge);
                assertEquals(offscreenSlot,field.slot(offscreen));
                assertEquals(3*edge,glGetTextureLevelParameteri(field.texture(),0,GL_TEXTURE_WIDTH));
                assertEquals(2*edge,glGetTextureLevelParameteri(field.filter(),0,GL_TEXTURE_HEIGHT));
                assertEquals(edge,field.faceSize());
            }
            texture=field.texture();
            assertEquals(GL_NO_ERROR, glGetError());
        }
        assertEquals(0, field.texture());
        assertFalse(glIsTexture(texture), "close deletes the actual GL texture");
        assertEquals(GL_NO_ERROR, glGetError());
    }

    private static int flags(ByteBuffer grid, int index) {
        return grid.getInt((grid.getInt(4) + index * 12 + 11) * Integer.BYTES);
    }

    private static boolean cellContains(ByteBuffer grid, int cellKey, int lightIndex) {
        int mask = grid.getInt(0), wanted = grid.getInt(4) + lightIndex * 12;
        int slot = ReceiverLightGrid.hash(cellKey) & mask;
        for (int n = 0; n <= mask; n++, slot = (slot + 1) & mask) {
            int record = 16 + slot * 12;
            int count = grid.getInt(record + 8);
            if (count == 0) return false;
            if (grid.getInt(record) != cellKey) continue;
            int offset = grid.getInt(record + 4);
            for (int i = 0; i < count; i++) if (grid.getInt((offset + i) * Integer.BYTES) == wanted) return true;
            return false;
        }
        return false;
    }

    // Mirror NativeLightSources.source, which is package-private in renderer.
    private static SparseLightSource source(long id, double x, double y, double z, float range, boolean dynamic, boolean torch) {
        return new SparseLightSource(id, SparseLightSource.Shape.BOX, x, y, z, .5f, .5f, .5f, 0, -1, 0,
                1, .5f, .25f, range / 15f, range, 1, 1, -1,
                SparseLightSource.Composition.VISIBLE_GROUP_CHANNEL_MAX, 0, true,
                dynamic ? SparseLightSource.Layer.DYNAMIC : SparseLightSource.Layer.STATIC,
                SparseLightSource.Attenuation.MANHATTAN_LINEAR,
                dynamic || torch ? SparseLightSource.Visibility.CENTER_SPHERE_SUPPORT_V1 : SparseLightSource.Visibility.CENTER_BOX_SUPPORT_V1,
                torch ? .5f - 1f / 64f : -1, torch ? 1f / 16f : -1);
    }
}
