package top.ceroxe.mcvulkanrt.integration.capture;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Immutable, Minecraft-independent environment payload for the G1 OpenGL terrain replay.
 *
 * <p>The payload contains only the values consumed by CFR's terrain vertex/fragment shaders:
 * camera-relative origin, fog parameters, and the lightmap inputs. It intentionally does not
 * retain a Minecraft render-state object or a provider handle.</p>
 */
public record RtMinecraftReplayEnvironment(
        int cameraBlockX,
        int cameraBlockY,
        int cameraBlockZ,
        float cameraOffsetX,
        float cameraOffsetY,
        float cameraOffsetZ,
        float fogColorR,
        float fogColorG,
        float fogColorB,
        float fogColorA,
        float fogEnvironmentalStart,
        float fogEnvironmentalEnd,
        float fogRenderDistanceStart,
        float fogRenderDistanceEnd,
        float blockFactor,
        float skyFactor,
        float blockLightTintR,
        float blockLightTintG,
        float blockLightTintB,
        float skyLightColorR,
        float skyLightColorG,
        float skyLightColorB,
        float ambientColorR,
        float ambientColorG,
        float ambientColorB,
        float brightness,
        float darknessEffectScale,
        float nightVisionEffectIntensity,
        float nightVisionColorR,
        float nightVisionColorG,
        float nightVisionColorB,
        float bossOverlayWorldDarkening
) {
    private static final int MAGIC = 0x4D43_454E; // MCEN
    private static final int VERSION = 1;
    private static final int ENCODED_BYTES = Integer.BYTES * 3 + Float.BYTES * 29;

    public RtMinecraftReplayEnvironment {
        float[] values = {
                cameraOffsetX, cameraOffsetY, cameraOffsetZ,
                fogColorR, fogColorG, fogColorB, fogColorA,
                fogEnvironmentalStart, fogEnvironmentalEnd,
                fogRenderDistanceStart, fogRenderDistanceEnd,
                blockFactor, skyFactor,
                blockLightTintR, blockLightTintG, blockLightTintB,
                skyLightColorR, skyLightColorG, skyLightColorB,
                ambientColorR, ambientColorG, ambientColorB,
                brightness, darknessEffectScale, nightVisionEffectIntensity,
                nightVisionColorR, nightVisionColorG, nightVisionColorB,
                bossOverlayWorldDarkening
        };
        for (float value : values) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("replay environment contains a non-finite value");
            }
        }
        if (fogColorA < 0.0F || fogColorA > 1.0F) {
            throw new IllegalArgumentException("fog alpha outside [0,1]");
        }
        if (fogEnvironmentalStart < 0.0F || fogEnvironmentalEnd < fogEnvironmentalStart
                || fogRenderDistanceStart < 0.0F || fogRenderDistanceEnd < fogRenderDistanceStart) {
            throw new IllegalArgumentException("fog ranges are not ordered");
        }
    }

    public byte[] encode() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(ENCODED_BYTES + 16);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(cameraBlockX);
            out.writeInt(cameraBlockY);
            out.writeInt(cameraBlockZ);
            writeFloats(out);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException("in-memory replay environment encoding failed", impossible);
        }
    }

    public static RtMinecraftReplayEnvironment decode(byte[] encoded) {
        if (encoded == null || encoded.length != ENCODED_BYTES + Integer.BYTES * 2) {
            throw new IllegalArgumentException("replay environment has an invalid size");
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded));
            if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                throw new IllegalArgumentException("unknown replay environment format");
            }
            int blockX = in.readInt();
            int blockY = in.readInt();
            int blockZ = in.readInt();
            float[] values = new float[29];
            for (int i = 0; i < values.length; i++) values[i] = in.readFloat();
            if (in.read() != -1) throw new IllegalArgumentException("trailing replay environment bytes");
            return new RtMinecraftReplayEnvironment(
                    blockX, blockY, blockZ,
                    values[0], values[1], values[2],
                    values[3], values[4], values[5], values[6],
                    values[7], values[8], values[9], values[10],
                    values[11], values[12],
                    values[13], values[14], values[15],
                    values[16], values[17], values[18],
                    values[19], values[20], values[21],
                    values[22], values[23], values[24],
                    values[25], values[26], values[27], values[28]
            );
        } catch (IOException | RuntimeException invalid) {
            if (invalid instanceof IllegalArgumentException argument) throw argument;
            throw new IllegalArgumentException("invalid replay environment", invalid);
        }
    }

    private void writeFloats(DataOutputStream out) throws IOException {
        out.writeFloat(cameraOffsetX);
        out.writeFloat(cameraOffsetY);
        out.writeFloat(cameraOffsetZ);
        out.writeFloat(fogColorR);
        out.writeFloat(fogColorG);
        out.writeFloat(fogColorB);
        out.writeFloat(fogColorA);
        out.writeFloat(fogEnvironmentalStart);
        out.writeFloat(fogEnvironmentalEnd);
        out.writeFloat(fogRenderDistanceStart);
        out.writeFloat(fogRenderDistanceEnd);
        out.writeFloat(blockFactor);
        out.writeFloat(skyFactor);
        out.writeFloat(blockLightTintR);
        out.writeFloat(blockLightTintG);
        out.writeFloat(blockLightTintB);
        out.writeFloat(skyLightColorR);
        out.writeFloat(skyLightColorG);
        out.writeFloat(skyLightColorB);
        out.writeFloat(ambientColorR);
        out.writeFloat(ambientColorG);
        out.writeFloat(ambientColorB);
        out.writeFloat(brightness);
        out.writeFloat(darknessEffectScale);
        out.writeFloat(nightVisionEffectIntensity);
        out.writeFloat(nightVisionColorR);
        out.writeFloat(nightVisionColorG);
        out.writeFloat(nightVisionColorB);
        out.writeFloat(bossOverlayWorldDarkening);
    }
}
