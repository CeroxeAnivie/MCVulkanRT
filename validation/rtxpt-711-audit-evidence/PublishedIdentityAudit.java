package top.ceroxe.rt.renderer.rtxpt;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class PublishedIdentityAudit {
    static String sha(Path file) throws Exception {
        var hash=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(file)) {var buffer=new byte[65536];int n;while((n=in.read(buffer))>=0)hash.update(buffer,0,n);}
        return HexFormat.of().formatHex(hash.digest());
    }
    public static void main(String[] args) throws Exception {
        for(String name:new String[]{"top.ceroxe.rt.renderer.api.Renderer", "top.ceroxe.rt.renderer.backend.vulkan.VulkanSceneRuntime", "top.ceroxe.rt.renderer.rtxpt.RtxptRenderer"}) {
            var source=Class.forName(name).getProtectionDomain().getCodeSource().getLocation();
            if(!source.getPath().endsWith("-7.1.1.jar"))throw new AssertionError("Development implementation: "+source);
            System.out.println("IDENTITY_CLASS "+name+" "+source);
        }
        var runtime=RtxptNative.runtime();
        String dll=sha(runtime.resolve("rtrenderer_rtxpt.dll"));
        String raw=sha(runtime.resolve("ShaderPrecompiled/Rtxpt/dxil/ProcessingPasses/RtrNativeLighting.bin"));
        if(!dll.equals("b8b4bca550f2dce38fc169e3edb4f8249e5a3a5f78695556396acd7337f2fd57"))throw new AssertionError("Old DLL "+dll);
        if(!raw.equals("6a28236824a82f958539fbcaf1cfc586ca2a7225fd4dec301d80d836328b6c57"))throw new AssertionError("Old shader "+raw);
        System.out.println("IDENTITY_RUNTIME "+runtime+" dll="+dll+" raw="+raw);
        System.out.println("PUBLISHED_IDENTITY PASS");
    }
}
