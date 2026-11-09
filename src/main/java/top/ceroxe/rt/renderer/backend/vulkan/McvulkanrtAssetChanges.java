package top.ceroxe.rt.renderer.backend.vulkan;

/** Project-owned API5 package bridge; reads the exact change certificate without reflection. */
public final class McvulkanrtAssetChanges {
    private McvulkanrtAssetChanges() {}
    public static boolean unchanged(Object input,int domain) {
        var change=(VulkanSceneResidency.SceneChangeSet)input;
        if(change.reset())return false;
        var delta=switch(domain){case 0->change.textures();case 1->change.materials();case 2->change.meshes();default->throw new IllegalArgumentException("Asset domain");};
        return delta.writes().isEmpty()&&delta.removedIdentities().length==0&&delta.clearedSlots().length==0;
    }
}
