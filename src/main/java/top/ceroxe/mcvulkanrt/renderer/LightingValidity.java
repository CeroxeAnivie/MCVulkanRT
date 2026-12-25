package top.ceroxe.mcvulkanrt.renderer;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import top.ceroxe.rt.renderer.api.*;

/** The inputs of one native submission. No leases, device handles, or final colours. */
record LightingValidity(long settings,long world,long atlas,long atlasContent,long blocks,
        EnvironmentState sky,NativeLightingPlan.Directional moon,float rain,DistanceFogState fog,
        boolean cameraWater,NativeLightingHostResponse response,List<SparseLightSource> dynamic,
        FeatureScene.Selection casters) {
    String mismatch(long settings,long world,long atlas,long blocks,EnvironmentState sky,
            NativeLightingPlan.Directional moon,float rain,DistanceFogState fog,boolean cameraWater,
            NativeLightingHostResponse response){
        if(this.settings!=settings)return "settings-revision";
        if(this.world!=world)return "world-revision";
        if(this.atlas!=atlas)return "atlas-generation";
        if(this.blocks!=blocks)return "block-light-revision";
        if(!this.fog.equals(fog))return "fog";
        if(this.cameraWater!=cameraWater)return "camera-water-medium";
        if(!this.sky.equals(sky))return "environment-sky";
        if(!Objects.equals(this.moon,moon))return "moon-direction";
        if(this.rain!=rain)return "rain";
        if(response==null || this.response==null
                || (this.response!=response&&!Arrays.equals(this.response.values(),response.values())))return "host-lightmap-response";
        return null;
    }
    // Match what SparseLightingPublisher receives, not the rounded host RGB
    // snapshot. Bucket iteration order is immaterial, source identity is not.
    static boolean sameLights(List<SparseLightSource> a,List<SparseLightSource> b){
        if(a==b||a.equals(b))return true;
        if(a.size()!=b.size()||a.size()<2)return false;
        var byId=HashMap.<Long,SparseLightSource>newHashMap(a.size());
        for(var light:a)if(byId.put(light.id(),light)!=null)return false;
        for(var light:b)if(!light.equals(byId.remove(light.id())))return false;
        return true;
    }
}
