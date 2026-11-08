package top.ceroxe.mcvulkanrt.renderer;

import java.time.Duration;
import top.ceroxe.rt.renderer.api.*;

/** Native sprite shader mix(current,next,progress), with actual GPU rgba8 conversion as oracle. */
final class NativeSpriteMixGpuOracle implements AutoCloseable {
    private static final String HEADER="""
            #version 460
            #extension GL_EXT_ray_tracing : require
            #extension GL_EXT_shader_explicit_arithmetic_types_int64 : require
            struct MixHit { uint instance; uint primitive; };
            """;
    private static SceneShaderProgram program(){
        String ray=HEADER+"""
                #include "gpuscene_common.glsl"
                layout(set=0,binding=GPU_SCENE_BINDING_TLAS) uniform accelerationStructureEXT sceneTlas;
                layout(set=0,binding=GPU_SCENE_BINDING_OUTPUT_IMAGE,rgba8) uniform writeonly image2D outputImage;
                layout(location=0) rayPayloadEXT MixHit hit;
                void main(){
                    hit.instance=0xffffffffu;
                    traceRayEXT(sceneTlas,gl_RayFlagsOpaqueEXT,0xff,0,0,0,vec3(0,0,4),.001,vec3(0,0,-1),10.,0);
                    if(hit.instance==0xffffffffu){imageStore(outputImage,ivec2(gl_LaunchIDEXT.xy),vec4(1,0,1,1));return;}
                    uint mesh=gsMeshBase(gsInstanceMeshSlot(hit.instance));
                    uint material=gsTriangleMaterialSlot(mesh,hit.primitive)*GPU_SCENE_MATERIAL_RECORD_WORDS;
                    uint current=gsMaterials.words[material+GPU_SCENE_MATERIAL_BASE_COLOR_TEXTURE_WORD];
                    uint next=gsMaterials.words[material+GPU_SCENE_MATERIAL_NORMAL_TEXTURE_WORD];
                    float progress=uintBitsToFloat(gsMaterials.words[material+GPU_SCENE_MATERIAL_ALPHA_CUTOFF_WORD]);
                    vec2 uv=(vec2(gl_LaunchIDEXT.xy)+vec2(.5))/vec2(gl_LaunchSizeEXT.xy);
                    vec4 currentColor=gsSampleTextureLevel(current,uv,0u);
                    vec4 nextColor=gsSampleTextureLevel(next,uv,0u);
                    imageStore(outputImage,ivec2(gl_LaunchIDEXT.xy),mix(currentColor,nextColor,progress));
                }
                """;
        return SceneShaderProgram.builder().shader(ShaderStage.RAY_GENERATION,ray)
                .shader(ShaderStage.RAY_CLOSEST_HIT,HEADER+"""
                    layout(location=0) rayPayloadInEXT MixHit hit;
                    void main(){hit.instance=gl_InstanceCustomIndexEXT;hit.primitive=gl_PrimitiveID;}
                    """)
                .shader(ShaderStage.RAY_MISS,HEADER+"""
                    layout(location=0) rayPayloadInEXT MixHit hit;
                    void main(){hit.instance=0xffffffffu;}
                    """)
                .shader(ShaderStage.RAY_ANY_HIT,HEADER+"void main(){}\n").build();
    }
    private final Renderer renderer;
    private long sequence,revision;
    NativeSpriteMixGpuOracle(){renderer=Renderer.open(RendererConfig.builder().sceneShaders(program()).temporalRendering(TemporalRenderingOptions.disabled()).build());}
    byte[] render(byte[] current,byte[] next,int size,int nativeProgress)throws Exception{
        var transaction=SceneTransaction.builder(revision+1)
                .upsert(TextureAsset.builder(101,size,size).pixelsRgba8(current).colorSpace(TextureAsset.ColorSpace.LINEAR).filter(TextureAsset.Filter.NEAREST).addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).build())
                .upsert(TextureAsset.builder(102,size,size).pixelsRgba8(next).colorSpace(TextureAsset.ColorSpace.LINEAR).filter(TextureAsset.Filter.NEAREST).addressMode(TextureAsset.AddressMode.CLAMP_TO_EDGE).build())
                .upsert(MaterialAsset.builder(201).baseColorTextureId(101).normalTextureId(102).alphaCutoff(nativeProgress/1000f).doubleSided(true).build());
        if(revision==0)transaction.upsert(MeshAsset.builder(301,new float[]{-5,-5,0,5,-5,0,0,5,0},new int[]{0,1,2},new long[]{201})
                .textureCoordinates(new float[]{0,0,1,0,.5f,1}).normals(new float[]{0,0,1,0,0,1,0,0,1}).build())
                .upsert(SceneInstance.builder(401,301).visibilityMask(255).build());
        revision=renderer.apply(transaction.build()).acceptedSceneRevision();
        var request=RenderFrameRequest.builder(++sequence,size,size,CameraState.lookAt(0,0,4,0,0,0).build()).minimumSceneRevision(revision).build();
        var frame=FrameDelivery.render(renderer,request,Duration.ofSeconds(30));
        if(frame.renderedSceneRevision()!=revision)throw new AssertionError("Native mix GPU oracle used stale assets");
        byte[] bytes=new byte[frame.pixels().remaining()];frame.pixels().duplicate().get(bytes);return bytes;
    }
    public void close(){renderer.close();}
}
