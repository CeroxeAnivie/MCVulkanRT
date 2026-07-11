package top.ceroxe.mcvulkanrt.renderer;

/**
 * Converts vanilla per-frame environment facts into renderer-owned RT inputs.
 *
 * <p>Weather, clouds, and fog are view-scoped render phases in Minecraft 26.2.
 * Treating them like section materials would tie sky and atmosphere lifetime to
 * terrain rebuilds. This adapter keeps the UE-style split: stable world geometry
 * stays in GPUScene/TLAS-style storage, while environment uniforms and transient
 * weather columns are refreshed as bounded frame facts.</p>
 */
public final class MinecraftEnvironmentSceneAdapter {
    private MinecraftEnvironmentSceneAdapter() {
    }

    public static DynamicRenderScene.EnvironmentState environmentState(
            float fogRed,
            float fogGreen,
            float fogBlue,
            float fogAlpha,
            float environmentalStart,
            float environmentalEnd,
            float renderDistanceStart,
            float renderDistanceEnd,
            float skyEnd,
            float cloudEnd,
            int cloudArgb,
            float cloudHeight,
            int cloudRange,
            int cloudStatusOrdinal,
            long gameTime,
            float partialTicks,
            boolean skyVisible
    ) {
        boolean fogKnown = positiveDistance(environmentalEnd) || positiveDistance(renderDistanceEnd) || positiveDistance(skyEnd);
        boolean cloudKnown = cloudStatusOrdinal > 0 && ((cloudArgb >>> 24) & 0xFF) > 0 && cloudRange > 0;
        return new DynamicRenderScene.EnvironmentState(
                fogKnown,
                fogRed,
                fogGreen,
                fogBlue,
                fogAlpha,
                environmentalStart,
                environmentalEnd,
                renderDistanceStart,
                renderDistanceEnd,
                skyEnd,
                cloudEnd,
                cloudKnown,
                argbToRgba8(cloudArgb),
                cloudHeight,
                cloudRange,
                cloudStatusOrdinal,
                gameTime,
                partialTicks,
                skyVisible
        );
    }

    public static DynamicRenderScene.WeatherColumn weatherColumn(
            DynamicRenderScene.WeatherKind kind,
            int x,
            int z,
            int bottomY,
            int topY,
            float uOffset,
            float vOffset,
            int lightCoords,
            float intensity,
            int radius,
            double cameraX,
            double cameraZ
    ) {
        float alpha = weatherAlpha(kind, x, z, intensity, radius, cameraX, cameraZ);
        return new DynamicRenderScene.WeatherColumn(
                kind,
                x,
                z,
                bottomY,
                topY,
                uOffset,
                vOffset,
                lightCoords,
                alpha
        );
    }

    public static int argbToRgba8(int argb) {
        int alpha = (argb >>> 24) & 0xFF;
        int red = (argb >>> 16) & 0xFF;
        int green = (argb >>> 8) & 0xFF;
        int blue = argb & 0xFF;
        return red | (green << 8) | (blue << 16) | (alpha << 24);
    }

    private static float weatherAlpha(
            DynamicRenderScene.WeatherKind kind,
            int x,
            int z,
            float intensity,
            int radius,
            double cameraX,
            double cameraZ
    ) {
        if (!Float.isFinite(intensity) || intensity <= 0.0F || radius <= 0) {
            return 0.0F;
        }
        double relativeX = x + 0.5D - cameraX;
        double relativeZ = z + 0.5D - cameraZ;
        float radiusSq = radius * (float) radius;
        float distanceSq = (float) (relativeX * relativeX + relativeZ * relativeZ);
        float maxAlpha = kind == DynamicRenderScene.WeatherKind.SNOW ? 0.8F : 1.0F;
        float distanceT = Math.min(distanceSq / Math.max(radiusSq, 1.0F), 1.0F);
        float vanillaAlpha = maxAlpha * (1.0F - distanceT) + 0.5F * distanceT;
        return clamp01(vanillaAlpha * intensity);
    }

    private static boolean positiveDistance(float value) {
        return Float.isFinite(value) && value > 0.0F;
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }
}
