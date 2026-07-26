package top.ceroxe.mcvulkanrt.integration.authority;

/** Client-thread-only final-state queries used to reconcile lossy Minecraft hints. */
interface RtAuthorityWorldView {
    int ABSENT = -1;

    int sectionCount(long chunkKey);

    int minimumSectionY(long chunkKey);

    int sectionEmptiness(long sectionKey);

    int blockEntityType(long blockPos);

    int blockEntityCount(long chunkKey);

    void forEachBlockEntity(long chunkKey, BlockEntityConsumer consumer);

    @FunctionalInterface
    interface BlockEntityConsumer {
        void accept(long blockPos, int typeId);
    }
}
