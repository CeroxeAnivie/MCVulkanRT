# Minecraft 26.2 只读审计

审计目标：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST
```

## 已确认版本事实

- Client jar：`26.2-RT-TEST.jar`
- Fabric Loader：`0.19.3`
- 运行目录 mods 中存在：`fabric-api-0.154.0+26.2.jar`
- Version json 声明 Java runtime：Java 25
- Version json 声明了 LWJGL Vulkan / VMA library。

## 关键发现

26.2 client jar 已经包含 Mojang Vulkan classes：

```text
com/mojang/blaze3d/vulkan/
```

`javap` public API 审计确认：

```text
VulkanBackend
VulkanDevice
VulkanPhysicalDevice
VulkanInstance
RenderSystem
```

快速扫描没有发现明显的 ray tracing 或 acceleration structure 类，因此不能把它等同于硬件 RTX backend。

## 初步 Hook 面

```text
Minecraft.renderFrame(boolean)
GameRenderer.renderLevel(DeltaTracker)
LevelRenderer.render(...)
ClientLevel.setSectionDirtyWithNeighbors(int, int, int)
ClientLevel.setSectionRangeDirty(...)
LevelChunk.setBlockState(...)
LevelChunk.replaceWithPacketData(...)
```

这些点覆盖 frame loop、level render、section dirty、block mutation、chunk packet data。当前已通过 `javap -public -s` 和运行时 `HookSignatureAudit` 确认签名，烟测结果为：

```text
present=7/7, missing=none
```

第一阶段 Mixin 已接入，但只做观测，不接管 Minecraft 原渲染路径。

## 26.2-RT-TEST 烟测记录

已将当前 Mod 产物复制到：

```text
D:\local专用\soft\games\mc\HMCL\.minecraft\versions\26.2-RT-TEST\mods\MCVulkanRT-0.1.0.jar
```

静默启动烟测事实：

- Fabric Loader 识别到 `mcvulkanrt 0.1.0`。
- Mod main entrypoint 与 client entrypoint 均执行。
- `HookSignatureAudit` 通过 7/7。
- LWJGL Vulkan RT binding 可见。
- Mojang Vulkan backend class / device / queue 查询 API 可见。
- 启动使用临时离线凭据，因此 Mojang 用户属性请求返回 401；这是认证烟测环境问题，不是本 Mod 崩溃。
- 25 秒烟测未进入实际世界，因此 frame / level / chunk 生命周期计数仍需后续在可控交互环境下验证。

## Chunk section extraction

已接入 `LevelChunk.replaceWithPacketData(...)` 后的 chunk section snapshot extraction：

- `ChunkSectionExtractor` 使用 26.2 public API：`LevelChunk.getSections()`、`LevelChunkSection.getBlockState(...)`、`LevelChunkSection.getFluidState(...)`。
- 每个 `SectionVoxelSnapshot` 保存 4096 个 `Block.getId(BlockState)` 结果。
- 每个 `SectionVoxelSnapshot` 保存 4096 个 fluid amount，空 fluid 记为 0。
- Snapshot 不保存 `LevelChunk`、`LevelChunkSection`、`BlockState` 或 `FluidState` 引用。
- Snapshot 会进入 `SceneUpdateBatch.sectionSnapshots()`，成为后续 mesh / BLAS 构建输入。

## 硬件快照

- CPU：Intel Core Ultra 9 275HX
- Logical processors：24
- RAM：约 32 GB
- GPU adapters：Intel Graphics、NVIDIA GeForce RTX 5080 Laptop GPU

`wmic` 对现代 GPU 的 AdapterRAM 字段会截断，不能作为真实 VRAM 依据。

## 构建性能规则

本项目后续任何 Gradle 构建超过 30 秒都视为异常，不继续盲等。

## 静默自测记录

已新增无外部测试依赖的 scene database 自测任务：

```text
gradlew.bat sceneDatabaseSelfTest --no-daemon --offline --console=plain
```

当前验证覆盖：

- pending dirty section / chunk 可以被 `SceneUpdateBatch` 原子 drain。
- 负坐标 block mutation 使用 `Math.floorDiv` 映射到正确 section。
- 小 section range 会展开，巨大 range 不展开并标记 full resync。
- 同一个 section 在 drain 后再次标记不会丢失。
- `Integer.MAX_VALUE` 边界 range 不会因为 `int` 自增溢出卡死。
- 全 int 范围不会因为 `long` 乘法溢出绕过 full resync 保护。
- chunk snapshot replacement 会把 section snapshot 放入 batch。
- `SectionVoxelSnapshot` 会复制输入数组，防止外部 mutation。
