package top.ceroxe.mcvulkanrt.trailer;

import java.util.List;
import top.ceroxe.mcvulkanrt.trailer.TrailerCamera.Easing;
import top.ceroxe.mcvulkanrt.trailer.TrailerCamera.Keyframe;

import static top.ceroxe.mcvulkanrt.trailer.TrailerCamera.lookAt;
import static top.ceroxe.mcvulkanrt.trailer.TrailerWorldBuilder.*;

/**
 * 60.0-second Experimental RTXPT Real-Time Ray Tracing showcase timeline.
 * Precision-synced to "Crystal Skies (Sped Up)" [82.0s -> 142.0s] (103.36 BPM):
 *   00:00.0 - 00:05.5  Ethereal crystal intro (no bass)      -> Shot 01 Cathedral opening + Monumental Title
 *   00:05.5 - 00:14.5  00:09.0 vacuum -> 00:10.0 +20dB Drop  -> Shot 02 Live RenderOptionsScreen RT OFF -> ON
 *   00:14.5 - 00:21.5  Heavy bass phrase                     -> Shot 03 7s near-static Sun Penumbra timelapse (shadowScale=1)
 *   00:21.5 - 00:28.5  Bright uplifting phrase               -> Shot 04 High-key Water Optics & underwater dive
 *   00:28.5 - 00:35.5  Mid-drive pulse                       -> Shot 05 Chiaroscuro Cathedral caustics & custom IOR
 *   00:35.5 - 00:41.5  Cool atmospheric drive                -> Shot 06 Rain-slicked street Directional Specular & Fog
 *   00:41.5 - 00:45.0  High-energy climax part 1             -> Shot 07 Cavern Colored Dynamic Lights & lightning
 *   00:45.0 - 00:53.5  00:48.0 drums vanish -> ethereal tail -> Shot 08 DLSS 2x flight -> live Gaussian-blur Experimental Card
 *   00:53.5 - 01:00.0  Pure void-black outro (6.5s)          -> Exact-coordinate brand lockup & musical decay
 */
public final class TrailerTimeline {
    public enum HudMode {
        CLEAN_NO_HUD,
        STATUS_HUD_VISIBLE,
        RT_OPTIONS_DEMO
    }

    public enum ActorCue {
        NONE,
        CATHEDRAL_TORCH_SWEEP,
        DYNAMIC_LIGHT_CAVERN_SHOW,
        OPTIONS_RT_TOGGLE
    }

    public record Shot(
            String id,
            String act,
            String titleEn,
            String kickerEn,
            String titleZh,
            double durationSeconds,
            int fov,
            long startDayTime,
            long endDayTime,
            boolean raining,
            HudMode hudMode,
            ActorCue actorCue,
            int shadowScaleOverride, // 0 = use launch default
            Easing easing,
            List<Keyframe> rail
    ) {
        public int frameCount(int fps) {
            return Math.max(1, (int) Math.round(durationSeconds * fps));
        }
    }

    private TrailerTimeline() {}

    public static List<Shot> defaultShots() {
        double y = BASE_Y;
        return List.of(
                // 00:00.0 - 00:05.5 (5.5s): Ethereal crystal intro — quiet breathing light in the dark optical nave
                new Shot(
                        "01_intro_crystal_cathedral", "act1_intro",
                        "MCVulkanRT", "EXPERIMENTAL RTXPT · REAL-TIME RAY TRACING", "实验性 RTXPT 实时硬件光追",
                        5.5, 64, 11350, 11520, false,
                        HudMode.CLEAN_NO_HUD, ActorCue.CATHEDRAL_TORCH_SWEEP, 2,
                        Easing.SINE_IN_OUT,
                        List.of(
                                lookAt(CATHEDRAL_X + 17.0, y + 3.8, CATHEDRAL_Z + 8.0, CATHEDRAL_X + 17.0, y + 4.4, CATHEDRAL_Z + 36.0),
                                lookAt(CATHEDRAL_X + 17.0, y + 3.6, CATHEDRAL_Z + 11.2, CATHEDRAL_X + 17.0, y + 4.2, CATHEDRAL_Z + 38.0)
                        )
                ),

                // 00:05.5 - 00:14.5 (9.0s): Authenticity proof — RT OFF -> opens RenderOptionsScreen -> 00:10.0 Drop clicks RT ON!
                new Shot(
                        "02_drop_rt_toggle", "act2_drop",
                        "Real-Time Ray Tracing", "NATIVE OPENGL + D3D12 RTXPT", "实时硬件光追 · 零拷贝跨接",
                        9.0, 68, 2000, 2220, false,
                        HudMode.RT_OPTIONS_DEMO, ActorCue.OPTIONS_RT_TOGGLE, 2,
                        Easing.SMOOTHSTEP,
                        List.of(
                                lookAt(COURTYARD_X + 12.2, y + 2.8, COURTYARD_Z + 9.5, COURTYARD_X + 22.0, y + 3.2, COURTYARD_Z + 24.0),
                                lookAt(COURTYARD_X + 12.6, y + 2.8, COURTYARD_Z + 10.6, COURTYARD_X + 22.0, y + 3.2, COURTYARD_Z + 24.5),
                                lookAt(COURTYARD_X + 15.8, y + 3.2, COURTYARD_Z + 16.5, COURTYARD_X + 23.0, y + 3.5, COURTYARD_Z + 30.0)
                        )
                ),

                // 00:14.5 - 00:21.5 (7.0s): Monumental near-static hold (shadowScale=1) — sweeping sun penumbra & leaf shadows
                new Shot(
                        "03_sun_penumbra_timelapse", "act3_penumbra",
                        "Sun Penumbra & Shadows", "SUB-PIXEL EDGE RECONSTRUCTION", "太阳软半影与亚像素边缘重建",
                        7.0, 64, 850, 11850, false,
                        HudMode.CLEAN_NO_HUD, ActorCue.NONE, 1,
                        Easing.LINEAR,
                        List.of(
                                lookAt(COURTYARD_X + 19.8, y + 8.6, COURTYARD_Z + 3.2, COURTYARD_X + 20.5, y + 2.2, COURTYARD_Z + 24.5),
                                lookAt(COURTYARD_X + 20.2, y + 8.4, COURTYARD_Z + 4.0, COURTYARD_X + 20.5, y + 2.2, COURTYARD_Z + 24.5)
                        )
                ),

                // 00:21.5 - 00:28.5 (7.0s): High-key sunlit optical lagoon -> refraction mosaic -> smooth underwater dive
                new Shot(
                        "04_physical_water_optics", "act3_water",
                        "Physical Water Optics", "REFRACTION & BEER-LAMBERT ABSORPTION", "物理水体折射与深度吸收",
                        7.0, 68, 5200, 5400, false,
                        HudMode.CLEAN_NO_HUD, ActorCue.NONE, 2,
                        Easing.SINE_IN_OUT,
                        List.of(
                                lookAt(LAGOON_X + 8.5, y + 7.0, LAGOON_Z + 15.5, LAGOON_X + 34.0, y - 0.5, LAGOON_Z + 24.0),
                                lookAt(LAGOON_X + 17.5, y + 3.2, LAGOON_Z + 21.0, LAGOON_X + 37.0, y - 1.0, LAGOON_Z + 24.0),
                                lookAt(LAGOON_X + 25.0, y + 0.85, LAGOON_Z + 24.0, LAGOON_X + 41.0, y - 1.5, LAGOON_Z + 24.0),
                                lookAt(LAGOON_X + 30.5, y - 2.2, LAGOON_Z + 24.5, LAGOON_X + 43.0, y + 2.4, LAGOON_Z + 24.0)
                        )
                ),

                // 00:28.5 - 00:35.5 (7.0s): Chiaroscuro Cathedral — stained glass, ice, honey, custom sapphire IOR 1.65 caustics
                new Shot(
                        "05_optical_media_caustics", "act4_caustics",
                        "Optical Caustics", "DIELECTRIC MEDIA & CUSTOM IOR", "透光介质焦散与自定义折射率",
                        7.0, 66, 11300, 11850, false,
                        HudMode.CLEAN_NO_HUD, ActorCue.CATHEDRAL_TORCH_SWEEP, 2,
                        Easing.SINE_IN_OUT,
                        List.of(
                                lookAt(CATHEDRAL_X + 12.6, y + 3.1, CATHEDRAL_Z + 14.5, CATHEDRAL_X + 17.4, y + 2.5, CATHEDRAL_Z + 25.5),
                                lookAt(CATHEDRAL_X + 21.4, y + 3.3, CATHEDRAL_Z + 22.8, CATHEDRAL_X + 17.0, y + 3.0, CATHEDRAL_Z + 32.0),
                                lookAt(CATHEDRAL_X + 17.0, y + 4.3, CATHEDRAL_Z + 28.2, CATHEDRAL_X + 17.0, y + 8.8, CATHEDRAL_Z + 44.0)
                        )
                ),

                // 00:35.5 - 00:41.5 (6.0s): Rain-slicked slate street — wet directional specular & atmospheric fog
                new Shot(
                        "06_rain_specular_fog", "act4_rain",
                        "Directional Specular", "WET SURFACE & ATMOSPHERIC FOG", "雨天方向高光与大气雾",
                        6.0, 68, 12980, 13180, true,
                        HudMode.CLEAN_NO_HUD, ActorCue.NONE, 2,
                        Easing.SINE_IN_OUT,
                        List.of(
                                lookAt(STREET_X + 18.0, y + 2.1, STREET_Z + 6.0, STREET_X + 18.0, y + 2.2, STREET_Z + 42.0),
                                lookAt(STREET_X + 16.5, y + 1.8, STREET_Z + 19.0, STREET_X + 18.5, y + 2.3, STREET_Z + 48.0),
                                lookAt(STREET_X + 19.0, y + 2.0, STREET_Z + 32.0, STREET_X + 18.0, y + 3.2, STREET_Z + 52.0)
                        )
                ),

                // 00:41.5 - 00:45.0 (3.5s): High-energy dynamic light cavern — rolling items, beams, mobs & lightning
                new Shot(
                        "07_colored_dynamic_lights", "act4_dynamic",
                        "Colored Dynamic Lights", "BLOCKS · ENTITIES · ITEMS · PARTICLES", "全域彩色动态光与实体阴影",
                        3.5, 70, 18000, 18000, false,
                        HudMode.CLEAN_NO_HUD, ActorCue.DYNAMIC_LIGHT_CAVERN_SHOW, 2,
                        Easing.EASE_OUT_CUBIC,
                        List.of(
                                lookAt(CAVERN_X + 15.0, y + 5.2, CAVERN_Z + 9.0, CAVERN_X + 18.0, y + 2.4, CAVERN_Z + 26.0),
                                lookAt(CAVERN_X + 21.5, y + 4.4, CAVERN_Z + 18.5, CAVERN_X + 18.0, y + 3.2, CAVERN_Z + 33.0)
                        )
                ),

                // 00:45.0 - 00:53.5 (8.5s): 3.0s DLSS 2x flight (StatusHud ON) -> 00:48.0 drums vanish -> 5.5s golden-hour blurred Experimental Card!
                new Shot(
                        "08_realtime_dlss_and_outro_glide", "act5_dlss_outro",
                        "DLSS 2x Frame Gen", "ZERO-COPY D3D12 · STREAMLINE", "零拷贝跨接 · DLSS 2× 帧生成",
                        8.5, 72, 12180, 12360, false,
                        HudMode.STATUS_HUD_VISIBLE, ActorCue.NONE, 3,
                        Easing.SINE_IN_OUT,
                        List.of(
                                // 0.0 - 3.0s (video 45.0 - 48.0s): Energetic flythrough with real-time StatusHud
                                lookAt(VISTA_X + 10.0, y + 18.5, VISTA_Z + 6.0, VISTA_X + 46.0, y + 12.5, VISTA_Z + 24.0),
                                lookAt(VISTA_X + 42.0, y + 18.0, VISTA_Z + 16.0, VISTA_X + 76.0, y + 13.0, VISTA_Z + 28.0),
                                // 3.0 - 8.5s (video 48.0 - 53.5s): HUD hides cleanly; calm warm bokeh canvas for Experimental Preview card
                                lookAt(VISTA_X + 72.0, y + 21.5, VISTA_Z + 22.0, VISTA_X + 94.0, y + 11.5, VISTA_Z + 52.0),
                                lookAt(VISTA_X + 88.0, y + 24.0, VISTA_Z + 36.0, VISTA_X + 106.0, y + 10.0, VISTA_Z + 72.0)
                        )
                )
        );
    }
}
