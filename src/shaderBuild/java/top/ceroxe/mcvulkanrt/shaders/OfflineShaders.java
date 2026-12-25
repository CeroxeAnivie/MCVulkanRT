package top.ceroxe.mcvulkanrt.shaders;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.util.spvc.Spv.*;

/** Builds all supported display variants without a game process or GPU. */
public final class OfflineShaders {
    private static final Pattern VERSION = Pattern.compile("(?m)^#version [^\\r\\n]+\\R");
    private static final Pattern IMPORT = Pattern.compile("(?m)^#moj_import <(minecraft|mcvulkanrt):([a-z_.]+)>\\R");
    private static final Pattern INTERFACE = Pattern.compile("(?m)^((?:flat )?)(in|out) [a-z0-9]+ (\\w+);");
    private static final Pattern SAMPLER = Pattern.compile("(?m)^uniform u?sampler2D (\\w+);");
    private static final Pattern BLOCK = Pattern.compile("(?m)^layout\\(std140\\) uniform (\\w+)");
    private final Path sources;
    private final Path output;
    private final ZipFile minecraft;
    private final Set<String> processedSources = new HashSet<>();
    private final long compiler;
    private String worldFog;

    private OfflineShaders(Path sources, Path output, ZipFile minecraft, long compiler) {
        this.sources = sources;
        this.output = output;
        this.minecraft = minecraft;
        this.compiler = compiler;
    }

    public static void main(String[] args) throws IOException {
        long compiler = shaderc_compiler_initialize();
        if (compiler == 0) throw new IllegalStateException("Could not initialize the build-time shader compiler");
        try (var minecraft = new ZipFile(args[2])) {
            Path output = Path.of(args[1]);
            var build = new OfflineShaders(Path.of(args[0]), output, minecraft, compiler);
            if (args[3].equals("terrain-shadow")) {
                // Targeted rebuild against the existing, matching world-fog fixture.
                build.worldFog = Files.readString(output.resolve("fixtures/assets/minecraft/shaders/include/fog.glsl"), UTF_8);
                build.terrainShadows();
                return;
            }
            clearOutput(output);
            if (args[3].equals("benchmark")) {
                build.shader("shadow_reconstruct_before", "fsh");
            } else {
                build.mainShaders();
            }
            try (var files = Files.list(build.sources)) {
                var unbuilt = files.filter(Files::isRegularFile).map(path -> path.getFileName().toString())
                        // Legacy replays read this source directly from the fixture classpath.
                        .filter(name -> !name.equals("shadow_reconstruct.fsh"))
                        .filter(name -> name.matches(".*\\.(vsh|fsh|comp)") && !build.processedSources.contains(name)).toList();
                if (!unbuilt.isEmpty()) throw new IllegalStateException("Unpackaged shader sources: " + unbuilt);
            }
        } finally {
            shaderc_compiler_release(compiler);
        }
    }

    private static void clearOutput(Path output) throws IOException {
        if (!Files.exists(output)) return;
        try (var paths = Files.walk(output)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    private void mainShaders() throws IOException {
        // Vanilla's shader loader and the packaged diffuse-receiver variant must use the same include.
        String vanillaFog = minecraftShader("include/fog.glsl");
        worldFog = requireReplace(vanillaFog, "float FogCloudsEnd;", "float FogCloudsEnd;\n    vec4 FogAirMedium;")
                .replace("total_fog_value(", "vanilla_total_fog_value(").replace("apply_fog(", "vanilla_apply_fog(")
                + '\n' + Files.readString(sources.resolve("display_color.glsl"), UTF_8)
                + '\n' + Files.readString(sources.resolve("air_fog.glsl"), UTF_8);
        Path fogResource = output.resolve("fixtures/assets/minecraft/shaders/include/fog.glsl");
        Files.createDirectories(fogResource.getParent());
        Files.writeString(fogResource, worldFog, UTF_8);
        new OfflineWorldFog(this, minecraft, output, worldFog).build();
        shader("screenquad", "vsh");
        shader("cutout_tiles","vsh",Map.of(),Set.of("CUTOUT_LAYERS"));
        shader("cutout_recover","fsh",Map.of(),Set.of("CUTOUT_LAYERS"));
        shader("cutout_owner","fsh",Map.of(),Set.of("CUTOUT_LAYERS"));
        shader("highlight_resolve", "vsh");
        shader("print_resolve", "fsh", Map.of(), Set.of("LOCAL_EXPOSURE"));
        shader("terrain_fill_resolve", "fsh");
        for (String stage : List.of("vsh","fsh")) {
            shader("model_receiver", stage);
            shader("model_receiver", stage, Map.of(), Set.of("NO_OVERLAY"));
            shader("model_receiver", stage, Map.of(), Set.of("LAB_MODEL"));
            shader("model_receiver", stage, Map.of(), Set.of("NO_OVERLAY","LAB_MODEL"));
            shader("model_receiver", stage, Map.of(), Set.of("LAB_MODEL","LAB_ONLY"));
            shader("model_receiver", stage, Map.of(), Set.of("NO_OVERLAY","LAB_MODEL","LAB_ONLY"));
            for (var flags : List.of(Set.<String>of(),Set.of("PER_FACE_LIGHTING"),Set.of("NO_OVERLAY","PER_FACE_LIGHTING"))){
                shader("model_receiver", stage, Map.of("ALPHA_CUTOUT","0.1"), flags);
                var labFlags=new java.util.HashSet<>(flags);labFlags.add("LAB_MODEL");
                shader("model_receiver",stage,Map.of("ALPHA_CUTOUT","0.1"),labFlags);
                labFlags.add("LAB_ONLY");
                shader("model_receiver",stage,Map.of("ALPHA_CUTOUT","0.1"),labFlags);
            }
        }
        for (String stage : List.of("cloud_layer", "cloud_resolve", "diffuse_fill", "highlight_filter", "highlight_resolve", "highlight_add", "image_finish")) shader(stage, "fsh");
        for (String stage : List.of("print_resolve", "sensor_meter", "sensor_integrate", "sensor_latch", "sensor_columns", "sensor_finish", "photo_optics")) shader(stage, "fsh");
        WeatherAtlas.write(output.resolve("assets/mcvulkanrt/textures/environment/weather.png"));
        shader("liquid_interior", "fsh");
        shader("liquid_composite", "fsh");
        shader("dielectric_composite", "vsh");
        shader("dielectric_composite", "fsh");
        for(String stage:List.of("vsh","fsh"))shader("dielectric_composite",stage,Map.of(),Set.of("GLASS_AIR"));
        for(String stage:List.of("vsh","fsh"))shader("dielectric_composite",stage,Map.of(),Set.of("TRANSMITTED_FILL"));
        for(String stage:List.of("vsh","fsh")){
            shader("dielectric_composite",stage,Map.of(),Set.of("WATER_PATH_TRACE"));
            shader("dielectric_composite",stage,Map.of(),Set.of("WATER_PATH_TRACE","GLASS_AIR"));
            shader("dielectric_composite",stage,Map.of(),Set.of("WATER_PATH_TRACE","TRANSMITTED_FILL"));
        }
        shader("frame_generation_motion", "comp");
        shader("caster_depth", "vsh");
        shader("caster_depth", "vsh",Map.of(),Set.of("LAMP_BATCH"));
        shader("caster_depth", "fsh");
        for (var batch : List.<Map<String, String>>of(Map.of(),
                Map.of("BATCH_SECTIONS", Integer.toString(DisplayShaderLayout.LIQUID_BATCH_SECTIONS)))) {
            shader("liquid_boundary", "vsh", batch, Set.of());
            shader("liquid_boundary", "fsh", batch, Set.of());
            shader("liquid_boundary", "vsh", batch, Set.of("SURFACE_PASS"));
            shader("liquid_surface", "fsh", batch, Set.of("SURFACE_PASS"));
            shader("liquid_boundary", "vsh", batch, Set.of("SURFACE_PASS","WATER_PATH_TRACE"));
            shader("liquid_surface", "fsh", batch, Set.of("SURFACE_PASS","WATER_PATH_TRACE"));
        }
        shader("optical_receiver", "fsh");
        for (var stage : List.of("vsh", "fsh")) {
            shader("terrain_diffuse_receiver", stage);
            shader("terrain_diffuse_receiver", stage, Map.of("ALPHA_CUTOUT", "0.5"), Set.of());
            shader("terrain_diffuse_receiver", stage, Map.of(), Set.of("DRY_RELIEF"));
            shader("terrain_diffuse_receiver", stage, Map.of("ALPHA_CUTOUT", "0.5"), Set.of("DRY_RELIEF"));
            for(var flags:List.of(Set.of("CUTOUT_LAYERS"),Set.of("CUTOUT_LAYERS","DRY_RELIEF"),
                    Set.of("CUTOUT_LAYERS","GRASS_DIAGNOSTIC"),Set.of("CUTOUT_LAYERS","DRY_RELIEF","GRASS_DIAGNOSTIC")))
                shader("terrain_diffuse_receiver",stage,Map.of("ALPHA_CUTOUT","0.5"),flags);
            shader("terrain_diffuse_receiver", stage, Map.of(), Set.of("DRY_RELIEF", "COLOR_ONLY"));
            shader("terrain_diffuse_receiver", stage, Map.of("ALPHA_CUTOUT", "0.5"), Set.of("DRY_RELIEF", "COLOR_ONLY"));
            shader("terrain_diffuse_receiver", stage, Map.of("ALPHA_CUTOUT", "0.1"), Set.of("DRY_RELIEF", "COLOR_ONLY", "LAB_TRANSLUCENT"));
            for(var defines:List.of(Map.<String,String>of(),Map.of("ALPHA_CUTOUT","0.5")))
                for(var flags:List.of(Set.of("GRASS_DIAGNOSTIC"),Set.of("DRY_RELIEF","GRASS_DIAGNOSTIC")))
                    shader("terrain_diffuse_receiver",stage,defines,flags);
        }
        terrainShadows();
    }

    private void terrainShadows() throws IOException {
        for (String gain : List.of("0", "1")) {
            for (int mask = 0; mask < 8; mask++) {
                var defines = new HashMap<>(Map.of("FLOAT_GAIN", gain, "DEBUG_SPECULAR", bit(mask, 0),
                        "SHADOW_RECONSTRUCTION", "0", "DIRECTIONAL_SPECULAR", bit(mask, 1),
                        "SUN_PENUMBRA", bit(mask, 2),"OPTICAL_DIFFUSE","0"));
                shader("terrain_shadow", "fsh", defines, Set.of());
                if ((mask & 1) == 0) {
                    shader("terrain_shadow", "fsh", defines, Set.of("MINERAL_RECEIVER"));
                    shader("terrain_shadow", "fsh", defines, Set.of("CUTOUT_LAYERS"));
                    shader("terrain_shadow", "fsh", defines, Set.of("CUTOUT_LAYERS","MINERAL_RECEIVER"));
                    defines.put("OPTICAL_DIFFUSE", "1");
                    shader("terrain_shadow", "fsh", defines, Set.of());
                    shader("terrain_shadow", "fsh", defines, Set.of("CUTOUT_LAYERS"));
                    shader("terrain_shadow", "fsh", defines, Set.of("RECEIVER_IDENTITY"));
                    shader("terrain_shadow", "fsh", defines, Set.of("RECEIVER_IDENTITY","CUTOUT_LAYERS"));
                    shader("terrain_shadow", "fsh", defines, Set.of("INLINE_RECEIVER_PLANE"));
                    shader("terrain_shadow", "fsh", defines, Set.of("INLINE_RECEIVER_PLANE","CUTOUT_LAYERS"));
                    for (int plane = 1; plane <= 5; plane++) {
                        defines.put("RECEIVER_TRACE", Integer.toString(plane));
                        shader("terrain_shadow", "fsh", defines, Set.of());
                        shader("terrain_shadow", "fsh", defines, Set.of("RECEIVER_IDENTITY"));
                    }
                }
            }
        }
    }

    private static String bit(int mask, int shift) {
        return Integer.toString((mask >> shift) & 1);
    }

    private void shader(String name, String stage) throws IOException {
        shader(name, stage, Map.of(), Set.of());
    }

    private void shader(String name, String stage, Map<String, String> defines, Set<String> flags) throws IOException {
        String file = name + '.' + stage;
        String source;
        if (name.equals("screenquad")) {
            source = minecraftShader("core/" + file);
        } else if (name.equals("terrain_diffuse_receiver")) {
            source = diffuseTerrainShader(stage, minecraftShader("core/terrain." + stage));
        } else if (name.equals("model_receiver")) {
            source = modelReceiverShader(stage, minecraftShader("core/entity." + stage));
        } else {
            source = Files.readString(sources.resolve(file), UTF_8);
            processedSources.add(file);
        }
        var imports = IMPORT.matcher(source);
        var expanded = new StringBuilder();
        while (imports.find()) {
            String include = imports.group(1).equals("minecraft")
                    ? minecraftShader("include/" + imports.group(2))
                    : Files.readString(sources.resolve(imports.group(2)), UTF_8);
            include = VERSION.matcher(include).replaceFirst("");
            if(imports.group(2).equals("dry_surface.glsl"))include=requireReplace(include,"#moj_import <mcvulkanrt:lab_material.glsl>",Files.readString(sources.resolve("lab_material.glsl"),UTF_8));
            if(imports.group(2).equals("cutout_layers.glsl"))include=requireReplace(include,"#moj_import <mcvulkanrt:cutout_spill.glsl>",Files.readString(sources.resolve("cutout_spill.glsl"),UTF_8));
            imports.appendReplacement(expanded, Matcher.quoteReplacement(include + '\n'));
        }
        source = imports.appendTail(expanded).toString();
        if (interlockFragment(name, stage, flags))
            source=VERSION.matcher(source).replaceFirst("$0#extension GL_ARB_fragment_shader_interlock : require\n"
                    + "layout(pixel_interlock_unordered) in;\n");
        compile("gl", name, stage, openGlSource(name, stage, source), defines, flags);
        if (!stage.equals("comp") && !name.equals("caster_depth") && !flags.contains("CUTOUT_LAYERS")) {
            compile("vk", name, stage, VERSION.matcher(source).replaceFirst("#version 450\n"), defines, flags);
        }
    }

    private static String modelReceiverShader(String stage,String source){
        // Dissolve draws stay native. Elide their optional mask before assigning GL sampler slots.
        source=source.replaceAll("(?ms)^#ifdef DISSOLVE\\R.*?^#endif\\R", "");
        if(stage.equals("vsh")){
            source=requireReplace(source,"void main() {","""
                    #ifndef LAB_ONLY
                    #moj_import <mcvulkanrt:weather_field.glsl>
                    #moj_import <mcvulkanrt:bounce_field.glsl>
                    #moj_import <mcvulkanrt:irradiance_field.glsl>
                    #moj_import <mcvulkanrt:receiver_irradiance.glsl>
                    #moj_import <mcvulkanrt:practical_light.glsl>
                    #endif
                    out vec3 modelReturn;
                    #ifdef LAB_MODEL
                    out vec3 dryPosition;
                    out float drySkyLight;
                    #endif
                    void main() {""");
            return requireReplace(source,"lightMapColor = sample_lightmap(Sampler2, UV2);","""
                    lightMapColor = sample_lightmap(Sampler2, UV2);
                    // World model vertices are already posed relative to the camera, before ModelViewMat.
                    modelReturn=vec3(0.);
                    #ifdef LAB_MODEL
                    dryPosition=Position;
                    drySkyLight=clamp(float(UV2.y)/240.,0.,1.);
                    #endif
                    #ifndef LAB_ONLY
                    if (any(lessThan(UV2,ivec2(240)))) {
                        float cameraDistance2=dot(Position,Position);
                        vec3 n=Normal*inversesqrt(max(1.e-8,dot(Normal,Normal)));
                        if(dot(n,Position)>0.)n=-n;
                        vec3 start=Position+EyeInField.xyz+n*.035;
                        // Local sources are bounded against their actual receiver in
                        // practicalLight; camera-relative distance must not hide a lit mob.
                        if(SectionRing.w>0 && cameraDistance2<10000.) {
                            vec3 direct=62.*practicalLight(start,n,4);
                            modelReturn+=Color.rgb*(1.-lightMapColor.rgb)
                                *(direct/(1.+.65*max(direct.r,max(direct.g,direct.b))));
                        }
                        // The denser indirect field remains a near-camera path to cap
                        // its cost on distant crowds; direct local light has no such cutoff.
                        if(cameraDistance2<1024.) {
                            float cameraDistance=sqrt(cameraDistance2);
                            vec3 incident=receiverIrradiance(start,n,voxel(ivec3(floor(start))));
                            modelReturn+=Color.rgb*(1.-lightMapColor.rgb)*incident
                                *(1.-smoothstep(24.,32.,cameraDistance));
                        }
                    }
                    #endif
                    """);
        }
        source=requireReplace(source,"in vec2 texCoord0;","in vec2 texCoord0;\nin vec3 modelReturn;");
        source=requireReplace(source,"void main() {","""
                #ifdef LAB_MODEL
                #ifdef LAB_ONLY
                layout(std140) uniform DrySurfaceFrame { vec4 DrySun; vec4 WindEye; vec4 RainEye; vec4 DryMaterial; vec4 NightSky; vec4 LabFrame; };
                #else
                #moj_import <mcvulkanrt:weather_field.glsl>
                #define DrySun Sun
                #endif
                #moj_import <mcvulkanrt:lab_material.glsl>
                #endif
                void main() {""");
        source=requireReplace(source,"vec4 color = texture(Sampler0, texCoord0);","""
                #ifdef LAB_MODEL
                vec2 uv=fract(texCoord0),du=dFdx(texCoord0),dv=dFdy(texCoord0);
                vec3 dp=dFdx(dryPosition),dq=dFdy(dryPosition),labLight=vec3(1.);
                ivec4 page=labPage(uv);
                if(page.z!=0)uv=labSurface(uv,page,dp,dq,du,dv,labLight);
                vec4 texel=textureGrad(Sampler0,uv,du,dv);
                if(labDisplaced){
                    vec4 coverage=textureGrad(Sampler0,texCoord0,du,dv);
                    if(texel.a<=0.)texel.rgb=coverage.rgb;
                    texel.a=coverage.a;
                }
                #else
                vec4 texel=texture(Sampler0,texCoord0);
                #endif
                vec4 color=texel;""");
        return requireReplace(source,"color *= lightMapColor;","""
                color *= lightMapColor;
                vec3 reflected=texel.rgb*ColorModulator.rgb*modelReturn;
                #ifndef NO_OVERLAY
                reflected*=overlayColor.a;
                #endif
                color.rgb+=reflected;
                #ifdef LAB_MODEL
                color.rgb=color.rgb*labLight+labReflection;
                color.rgb+=max(vec3(0.),texel.rgb*ColorModulator.rgb-color.rgb)*labEmission;
                #endif
                """);
    }

    // Keep vanilla's texture filtering, discard and fog in the very same draw. The extra
    // target exports the linear diffuse material before vanilla bakes in its light map.
    private static String diffuseTerrainShader(String stage, String source) {
        if (stage.equals("vsh")) {
            source = requireReplace(source, "void main() {", "#moj_import <mcvulkanrt:receiver_geometry.glsl>\n#moj_import <mcvulkanrt:plant_wind.glsl>\nvoid main() {");
            source = requireReplace(source, "void main() {", "#ifndef COLOR_ONLY\nout vec3 receiverShift;\nout vec3 receiverRest;\n#endif\nvoid main() {\n#ifndef COLOR_ONLY\n    receiverRest = Position;\n    receiverShift = vec3(0., clamp(vec2(UV2) / 16., 0., 15.));\n#endif");
            source = requireReplace(source, "    gl_Position =", "#if defined(DRY_RELIEF) && defined(ALPHA_CUTOUT)\n    vec2 shift = stalkOffset(pos,UV0); pos.xz += shift;\n#ifndef COLOR_ONLY\n    receiverShift.x = shift.x / WIND_AXIS.x;\n#endif\n#endif\n    gl_Position =");
            source = requireReplace(source, "out vec4 vertexColor;", "out vec4 vertexColor;\nout vec3 receiverTint;");
            source = requireReplace(source, "out vec3 receiverTint;", "out vec3 receiverTint;\n#ifdef DRY_RELIEF\nout vec3 dryPosition;\nout float drySkyLight;\n#endif");
            source=requireReplace(source, "vertexColor = Color *", "#ifdef DRY_RELIEF\n    dryPosition = pos; drySkyLight = clamp(float(UV2.y) / 240., 0., 1.);\n#endif\n    receiverTint = Color.rgb;\n    vertexColor = Color *");
            return requireReplace(source,"texCoord0 = UV0;", """
                    #ifdef DRY_RELIEF
                    #ifndef LAB_TRANSLUCENT
                    if(NightSky.x>0. && UV2.y>0){
                        // Same installed lightmap and receiver, with only the sky coordinate removed.
                        // Lamp light survives a moonlit exterior; there is no night-time colour filter over the scene.
                        vec3 lamp=Color.rgb*sample_lightmap(Sampler2,ivec2(UV2.x,0)).rgb;
                        vec3 skyOnly=max(vertexColor.rgb-lamp,vec3(0.));
                        float diffuse=dot(skyOnly,vec3(.213,.715,.072));
                        vec3 moon=mix(vec3(diffuse),skyOnly,.15)*vec3(.42,.45,.50);
                        vertexColor.rgb+=(moon-skyOnly)*NightSky.x;
                    }
                    // Shape only the local-light contribution before RT modulates visibility.
                    // The lightmap already encodes the material's block and sky light levels.
                    float practical = clamp(float(UV2.x)/240.,0.,1.);
                    float spill = practical*practical*(1.-.84*drySkyLight*DrySun.w)*DryMaterial.y;
                    // The raster attachment is UNORM. Spend remaining lightmap headroom,
                    // before sampling albedo: a bright texel and its darker border must not
                    // both saturate just because this receiver has maximum block light.
                    vec3 lift=(vertexColor.rgb*vec3(1.85,1.32,.89)
                             +Color.rgb*(1.-DrySun.w)*vec3(.34,.116,.034))*spill;
                    vec3 room=max(Color.rgb-vertexColor.rgb,vec3(0.));
                    vertexColor.rgb+=room*lift/(room+lift+vec3(.00001));
                    #endif
                    #endif
                    texCoord0 = UV0;""");
        }
        source = requireReplace(source, "in vec4 vertexColor;", "in vec4 vertexColor;\nin vec3 receiverTint;");
        source = requireReplace(source, "void main() {", "#moj_import <mcvulkanrt:dry_surface.glsl>\nvoid main() {\n#ifdef DRY_RELIEF\n    vec3 dryLight; float mineralLight,coat,phosphor; vec2 materialUv = drySurface(texCoord0, dryLight, mineralLight,coat,phosphor);\n#else\n    vec2 materialUv = texCoord0;\n#endif");
        // Relief moves the sample within the sprite, not the triangle's footprint.
        // Differentiating the displaced coordinates instead jumps mip levels at relief/mask boundaries.
        source = requireReplace(source, "(sampler2D source, vec2 uv, vec2 pixelSize) {\n    vec2 du = dFdx(uv);\n    vec2 dv = dFdy(uv);",
                "(sampler2D source, vec2 uv, vec2 pixelSize, vec2 du, vec2 dv) {");
        source = requireReplace(source, "(Sampler0, texCoord0, 1.0f / TextureSize)",
                "(Sampler0, materialUv, 1.0f / TextureSize, dFdx(texCoord0), dFdy(texCoord0))");
        source = requireReplace(source, "pixelSize / texelScreenSize", "pixelSize / max(texelScreenSize, vec2(1.e-12))");
        source = requireReplace(source, "out vec4 fragColor;", "layout(location=0) out vec4 fragColor;\n#ifndef COLOR_ONLY\nlayout(location=1) out vec4 receiverMaterial;\nlayout(location=2) out vec4 receiverMotion;\nin vec3 receiverShift;\nin vec3 receiverRest;\n#endif\n#ifdef GRASS_DIAGNOSTIC\nlayout(location=3) out vec4 grassDiagMaterial;\nlayout(location=4) out vec4 grassDiagVertex;\nlayout(location=5) out vec4 grassDiagTerms;\nlayout(location=6) out vec4 grassDiagFinal;\nlayout(location=7) out vec4 grassDiagCoverage;\n#endif");
        source = requireReplace(source, "void main() {", """
                #moj_import <mcvulkanrt:receiver_geometry.glsl>
                #moj_import <mcvulkanrt:cutout_footprint.glsl>
                #moj_import <mcvulkanrt:cutout_layers.glsl>
                #ifndef COLOR_ONLY
                uniform sampler2D ReceiverAtlasSampler;
                uint receiverSprite(vec2 uv){
                    ivec2 extent=textureSize(Sampler0,0);
                    ivec2 pixel=ivec2(floor(uv*vec2(extent)));
                    if(any(lessThan(pixel,ivec2(0)))||any(greaterThanEqual(pixel,extent)))return 0u;
                    int page=4;
                    while(max(extent.x,extent.y)>2048*page)page*=2;
                    if(any(notEqual(textureSize(ReceiverAtlasSampler,0),(extent+page-1)/page)))return 0u;
                    uvec2 tag=uvec2(round(texelFetch(ReceiverAtlasSampler,pixel/page,0).rg*255.));
                    return tag.x|(tag.y<<8u);
                }
                #endif
                void main() {
                #ifndef COLOR_ONLY
                    // Take derivatives inside the primitive, before alpha discard. Neighbouring
                    // depth samples at a crossing can belong to the other sheet or the wall.
                    vec3 restNormal=cross(dFdx(receiverRest),dFdy(receiverRest));
                    int orientation=receiverOrientation(restNormal);
                #endif
                #ifdef CUTOUT_LAYERS
                    float solidDepth=texelFetch(DepthSampler,ivec2(gl_FragCoord.xy),0).r;
                    bool hidden=gl_FragCoord.z<solidDepth;
                    // The gap derivative still needs both horizontal lanes at
                    // a silhouette. When both are hidden, neither mask is used.
                    float pairChange=dFdxFine(float(hidden));
                #endif
                """);
        source = requireReplace(source, "vec4 color = (UseRgss", """
                #ifdef CUTOUT_LAYERS
                    vec2 uvDx=dFdx(texCoord0),uvDy=dFdy(texCoord0);
                    vec4 material=vec4(0.);
                    if(!hidden || pairChange!=0.)material=cutoutFootprint(Sampler0,texCoord0,uvDx,uvDy);
                    #ifdef DRY_RELIEF
                    // Wind and relief move pigment and normals, not the caster mask.
                    if(any(notEqual(materialUv,texCoord0)) && material.a>0.){
                        vec4 pigment=cutoutFootprint(Sampler0,materialUv,uvDx,uvDy);
                        material.rgb=mix(material.rgb,pigment.rgb,pigment.a);
                    }
                    #endif
                #else
                    vec4 material = (UseRgss""");
        source = requireReplace(source, ") * vertexColor;", """
                );
                #if defined(DRY_RELIEF) && defined(ALPHA_CUTOUT)
                    // Keep vanilla coverage on the original primitive, as in RT traversal.
                    // Displacing a leaf texel must not punch a hole through its neighbour.
                    vec2 baseDu=dFdx(texCoord0),baseDv=dFdy(texCoord0);
                    if(labDisplaced){
                        vec4 coverage=UseRgss==1?sampleRGSS(Sampler0,texCoord0,1./TextureSize,baseDu,baseDv)
                            :sampleNearest(Sampler0,texCoord0,1./TextureSize,baseDu,baseDv);
                        if(material.a<ALPHA_CUTOUT)material.rgb=coverage.rgb;
                        material.a=coverage.a;
                    }
                #endif
                #endif
                    vec4 color = material * vertexColor;
                #if defined(ALPHA_CUTOUT) && !defined(COLOR_ONLY)
                    // Before discard, the paired invocation still knows both the
                    // filtered alpha and the mip-zero texel seen by the ray.
                    float gap=0.;
                    if((orientation==4 || orientation==5) && receiverShift.x==0. && color.a<ALPHA_CUTOUT){
                        ivec2 texel=ivec2(texCoord0*vec2(textureSize(Sampler0,0)));
                        gap=float(texelFetch(Sampler0,texel,0).a*vertexColor.a>=ALPHA_CUTOUT);
                    }
                    bool pairedGap=abs(dFdxFine(gap))>0.;
                #endif
                #ifdef DRY_RELIEF
                    color.rgb = color.rgb*dryLight + vertexColor.rgb*coat*(1.-material.rgb*.65)
                              + material.rgb*phosphor*vec3(.34,1.26,.92) + labReflection;
                #ifndef ALPHA_CUTOUT
                    color.rgb = rainFilm(color.rgb);
                #endif
                    color.rgb += max(vec3(0.),material.rgb*receiverTint-color.rgb)*labEmission;
                #endif
                """);
        source=requireReplace(source,"    if (color.a < ALPHA_CUTOUT) {\n        discard;\n    }", """
                #ifndef CUTOUT_LAYERS
                    if(color.a < ALPHA_CUTOUT)discard;
                #endif""");
        source=requireReplace(source,"FogRenderDistanceEnd, FogColor);", """
                FogRenderDistanceEnd, FogColor);
                #ifdef CUTOUT_LAYERS
                    // Keep the interlock pair unconditional and in main. Only
                    // fractional fragments strictly in front of solids enqueue.
                    bool partialCoverage=color.a < 1.-.5/255.;
                    bool enqueue=partialCoverage && color.a>=.5/255. && gl_FragCoord.z>solidDepth;
                    beginInvocationInterlockARB();
                    if(enqueue && !gl_HelperInvocation)
                        storeCutout(vec4(fragColor.rgb,color.a),receiverMaterial,receiverMotion);
                    endInvocationInterlockARB();
                    if(hidden || partialCoverage)discard;
                #endif""");
        return requireReplace(source, "    fragColor = apply_fog", """
                    #ifndef COLOR_ONLY
                    vec3 base = mix(material.rgb / 12.92, pow((material.rgb + .055) / 1.055, vec3(2.4)), greaterThan(material.rgb, vec3(.04045)));
                    // Encode linear tint times linear texture into UNORM without losing dark tones.
                    float response = 0.0;
                    #ifdef DRY_RELIEF
                    // Both values belong to this receiver, not the camera or a neighbouring depth tap.
                    float shelter=(1.-drySkyLight*drySkyLight)*DryMaterial.y;
                    response=(16.*round(15.*shelter*ChunkVisibility)+round(15.*mineralLight*ChunkVisibility))/255.;
                    #endif
                    receiverMaterial = vec4(sqrt(base * receiverTint), response);
                    float support=mix(.09+.91*smoothstep(1.,9.,receiverShift.y),1.,smoothstep(1.,10.,receiverShift.z));
                    receiverMotion=vec4(receiverShift.x,float(orientation*256)+round(support*255.),
                            receiverCode(receiverSprite(texCoord0)),encodeReceiverLight(receiverShift.yz));
                    #ifdef DRY_RELIEF
                    // Sign is independent of the atlas allocation.
                    if(labMappedNormal)receiverMotion.b=uintBitsToFloat(floatBitsToUint(receiverMotion.b)|0x80000000u);
                    #endif
                    if(orientation==6 && receiverShift.x==0.)receiverMotion.x=encodeSheet(restNormal);
                    #ifdef ALPHA_CUTOUT
                    if(pairedGap && receiverShift.x==0. && (orientation==4 || orientation==5))
                        receiverMotion.x=POINT_MASK_GAP;
                    if(receiverShift.z>=14.999 && (orientation==4 || orientation==5))
                        receiverMotion.y=float(orientation*256+OPEN_SKY_CUTOUT);
                    receiverMotion.y=-receiverMotion.y;
                    #endif
                    #endif
                    #ifdef GRASS_DIAGNOSTIC
                    grassDiagMaterial=material;
                    grassDiagVertex=vertexColor;
                    #ifdef DRY_RELIEF
                    grassDiagTerms=vec4(dryLight,coat);
                    #else
                    grassDiagTerms=vec4(1.,1.,1.,0.);
                    #endif
                    grassDiagFinal=color;
                    grassDiagCoverage=vec4(vertexColor.a,material.a,texture(Sampler0,materialUv).a,color.a);
                    #ifdef DRY_RELIEF
                    if(LabFrame.y==1.){
                        grassDiagMaterial=pbrLod;grassDiagVertex=pbrUv;grassDiagTerms=pbrHit;
                        grassDiagFinal=pbrNormal;grassDiagCoverage=vec4(dryLight,gl_FragCoord.z);
                    }
                    #endif
                    #endif
                    fragColor = apply_fog""");
    }

    private static String requireReplace(String source, String original, String replacement) {
        if (!source.contains(original)) throw new IllegalStateException("Terrain shader build input changed at " + original);
        return source.replace(original, replacement);
    }

    private String minecraftShader(String path) throws IOException {
        if (worldFog != null && path.equals("include/fog.glsl")) return worldFog;
        var entry = minecraft.getEntry("assets/minecraft/shaders/" + path);
        if (entry == null) throw new IOException("Missing Minecraft shader build input: " + path);
        try (var input = minecraft.getInputStream(entry)) {
            return new String(input.readAllBytes(), UTF_8);
        }
    }

    private static String openGlSource(String name, String stage, String source) {
        if (stage.equals("comp")) return source;
        source = VERSION.matcher(source).replaceFirst("#version 450 core\n");
        var attributes = switch (name) {
            case "terrain_diffuse_receiver" -> List.of("Position", "Color", "UV0", "UV2");
            case "model_receiver" -> List.of("Position","Color","UV0","UV1","UV2","Normal");
            case "liquid_boundary" -> List.of("Position", "Extinction", "UV0", "Color", "Light", "Optics", "VolumePosition", "SurfaceSlope");
            case "dielectric_composite" -> List.of("Position", "SurfaceSlope");
            default -> List.<String>of();
        };
        var varyings = switch (name) {
            case "highlight_resolve" -> List.of("texCoord","lensKey");
            case "model_receiver" -> List.of("sphericalVertexDistance","cylindricalVertexDistance","vertexColor","vertexPerFaceColorBack","vertexPerFaceColorFront","lightMapColor","overlayColor","texCoord0","modelReturn","dryPosition","drySkyLight");
            case "terrain_diffuse_receiver" -> List.of("sphericalVertexDistance", "cylindricalVertexDistance", "vertexColor", "texCoord0", "receiverTint", "dryPosition", "drySkyLight", "receiverShift", "receiverRest");
            case "liquid_boundary", "liquid_surface" -> List.of("extinction", "relativePosition", "fluidUv", "fluidColor",
                    "fluidLight", "fluidOptics", "surfaceSlope", "rasterPosition", "physicalPosition");
            case "dielectric_composite" -> List.of("viewPosition", "waterSurface", "surfaceNormal");
            default -> List.of("texCoord");
        };
        return bindOpenGl(stage, source, attributes, varyings);
    }

    static String bindOpenGl(String stage, String source, List<String> attributes, List<String> varyings) {
        source = INTERFACE.matcher(source).replaceAll(line -> {
            boolean vertex = stage.equals("vsh");
            boolean input = line.group(2).equals("in");
            int location = vertex && input ? slot(attributes, line.group(3))
                    : !vertex && !input ? 0 : slot(varyings, line.group(3));
            return Matcher.quoteReplacement("layout(location=" + location + ") " + line.group());
        });
        source = SAMPLER.matcher(source).replaceAll(line -> {
            int slot = DisplayShaderLayout.samplerSlot(line.group(1));
            if(slot<0)throw new IllegalArgumentException("No binary sampler slot for "+line.group(1));
            return Matcher.quoteReplacement("layout(location=" + slot + ", binding=" + slot + ") " + line.group());
        });
        return BLOCK.matcher(source).replaceAll(line -> "layout(std140, binding="
                + slot(DisplayShaderLayout.BLOCKS, line.group(1)) + ") uniform " + line.group(1));
    }

    private static int slot(List<String> names, String name) {
        int slot = names.indexOf(name);
        if (slot < 0) throw new IllegalArgumentException("No binary shader interface slot for " + name);
        return slot;
    }

    private static boolean interlockFragment(String name, String stage, Set<String> flags) {
        return name.equals("terrain_diffuse_receiver") && stage.equals("fsh") && flags.contains("CUTOUT_LAYERS");
    }

    // ARB is the GLSL spelling; GL binaries require the EXT pixel-interlock instructions.
    private static void verifyInterlock(String resource, byte[] bytes) {
        var words = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        boolean extension = false, pixel = false, unordered = false, begin = false, end = false;
        for (int i = 5, count; i < words.limit(); i += count) {
            count = words.get(i) >>> SpvWordCountShift;
            if (count == 0 || i + count > words.limit()) throw new IllegalStateException("Malformed SPIR-V: " + resource);
            switch (words.get(i) & SpvOpCodeMask) {
                case SpvOpExtension -> extension |= new String(bytes, (i + 1) * 4, (count - 1) * 4, UTF_8)
                        .startsWith("SPV_EXT_fragment_shader_interlock\0");
                case SpvOpCapability -> pixel |= count == 2 && words.get(i + 1) == SpvCapabilityFragmentShaderPixelInterlockEXT;
                case SpvOpExecutionMode -> unordered |= count == 3 && words.get(i + 2) == SpvExecutionModePixelInterlockUnorderedEXT;
                case SpvOpBeginInvocationInterlockEXT -> begin = count == 1;
                case SpvOpEndInvocationInterlockEXT -> end = begin && count == 1;
            }
        }
        if (words.get(1) != shaderc_spirv_version_1_0 || !extension || !pixel || !unordered || !begin || !end) {
            throw new IllegalStateException("Expected SPIR-V 1.0 with unordered EXT pixel interlock: " + resource);
        }
    }

    void compile(String target, String name, String stage, String source,
                         Map<String, String> defines, Set<String> flags) throws IOException {
        String resource = DisplayShaderLayout.resource(target, name, stage, defines, flags);
        int kind = switch (stage) {
            case "vsh" -> shaderc_vertex_shader;
            case "fsh" -> shaderc_fragment_shader;
            case "comp" -> shaderc_compute_shader;
            default -> throw new IllegalArgumentException(stage);
        };
        long options = shaderc_compile_options_initialize();
        if (options == 0) throw new IllegalStateException("Could not initialize shader compiler options");
        try {
            if (target.equals("vk")) {
                // Match Blaze3D's intermediary ABI, including names for pipeline-time rebinding.
                shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
                shaderc_compile_options_set_auto_bind_uniforms(options, true);
                shaderc_compile_options_set_auto_map_locations(options, true);
                shaderc_compile_options_add_macro_definition(options, "gl_VertexID", "gl_VertexIndex");
                shaderc_compile_options_add_macro_definition(options, "gl_InstanceID", "gl_InstanceIndex");
            } else {
                shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
                shaderc_compile_options_set_target_spirv(options, shaderc_spirv_version_1_0);
            }
            defines.forEach((key, value) -> shaderc_compile_options_add_macro_definition(options, key, value));
            flags.forEach(key -> shaderc_compile_options_add_macro_definition(options, key, ""));
            long result = shaderc_compile_into_spv(compiler, source, kind, name + '.' + stage, "main", options);
            if (result == 0) throw new IllegalStateException("Shader compiler did not return a result: " + resource);
            try {
                if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                    throw new IllegalStateException(resource + '\n' + shaderc_result_get_error_message(result));
                }
                var binary = shaderc_result_get_bytes(result);
                byte[] bytes = new byte[binary.remaining()];
                binary.get(bytes);
                if (interlockFragment(name, stage, flags)) verifyInterlock(resource, bytes);
                // Replay-only projections must not ship as a second lighting pipeline.
                boolean replay = name.equals("caster_depth");
                Path path = (replay ? output.resolve("fixtures") : output).resolve(resource);
                Files.createDirectories(path.getParent());
                Files.write(path, bytes);
            } finally {
                shaderc_result_release(result);
            }
        } finally {
            shaderc_compile_options_release(options);
        }
    }

}
