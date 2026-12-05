# MCVulkanRT Trailer Studio（宣传片场景与录制工具链）

所有宣传片地图构建、轨道相机、演出导演和帧录制代码均严格隔离在 `src/gametest` 与 `tools/` 下，**零修改 `src/main` 核心光追与渲染代码**，不会进入正式发布的模组 JAR。

## 一、 包含的四大定制摄影剧场（`TrailerWorldBuilder`）

| 剧场 | 坐标区域 | 展示内容与艺术镜头 |
| :--- | :--- | :--- |
| **剧场 1：柱廊庭院与橡木林径** | `x=0..40, z=0..40` | 开篇主标题、现场打开 `RenderOptionsScreen` 热切 `rt` 开关、**`00:36` 10 秒太阳软半影延时静镜** |
| **剧场 2：阶梯光学海湾与斜坡水瀑** | `x=96..152, z=0..48` | 1–8 格深浅渐变比尔-朗伯吸收、水底高对比折射马赛克、斜坡流水与**平滑潜入水下镜头** |
| **剧场 3：极暗彩绘玻璃礼拜堂** | `x=0..34, z=112..156` | 卡拉瓦乔式明暗法、彩色玻璃花窗/玫瑰窗焦散、玻璃/冰/蜂蜜/史莱姆/蓝宝石资源包自定义光学柱 + 移动双火把扫光 |
| **剧场 4：雨夜石板古街 + 动态光溶洞 + 巡航山谷** | `x=96..196, z=112..244` | 阴雨石板方向高光反射、滚落发光物品/末影水晶/守卫者光束/生物发光/闪电、高空高速飞行（展示 `StatusHud` DLSS 2× 帧率与动态虚化片尾底图） |

同时自动在客户端 `resourcepacks/` 生成配套光学资源包 `mcvulkanrt-trailer-optics.zip`（把礼拜堂中的 `polished_diorite` 赋予折射率 `1.65` 的蓝宝石光学体积）。

---

## 二、 三步快速工作流

### 第 1 步：仅生成并导出宣传片地图（方便先手动进 HMCL 预览或微调方块）
设置 `MCVULKANRT_ACCEPTANCE_DIRECTORY` 或传入 `-ClientInstanceDirectory` 可指定 HMCL 实例，并将地图导出到该实例的 `saves` 目录。也可以用 `-ExportSave` 直接指定存档位置。

```powershell
.\tools\Prepare-TrailerStudio.ps1 -Mode build-only
.\tools\Start-TrailerCapture.ps1 -SessionDirectory "<输出目录>"
```

### 第 2 步：自动轨道录制（支持两种模式）

* **模式 A：`internal`（确定性 60fps 无掉帧母带录制，推荐用于 1–10 号镜头）**
  锁死每帧 `1/60s` 确定性水波与太阳时间，直接从 OpenGL 帧缓冲无损管道输出 CRF 14 的 60fps MP4（默认 `1920x1080`，可用 `-Width 2560 -Height 1440` 录 2K）：
  ```powershell
  .\tools\Prepare-TrailerStudio.ps1 -Mode internal -Width 1920 -Height 1080 -Fps 60 -ShadowScale 2
  .\tools\Start-TrailerCapture.ps1 -SessionDirectory "<输出目录>"
  ```
  也可只重拍单个镜头，例如只重拍 10 秒太阳半影延时：
  ```powershell
  .\tools\Prepare-TrailerStudio.ps1 -Mode internal -Shots "06_sun_penumbra_timelapse" -ShadowScale 1
  ```

* **模式 B：`realtime`（前台可见窗口 + DLSS 2× 帧生成实时播放，推荐配合 OBS / ShadowPlay 录制第 11 号 DLSS 2× 飞行镜头）**
  使用指定的客户端实例或独立游戏目录，打开可见窗口并启用 DLSS 2× 帧生成，在 `trailer-manifest.json` 记录每个镜头的起止时间：
  ```powershell
  .\tools\Prepare-TrailerStudio.ps1 -Mode realtime -Width 1920 -Height 1080 -Fps 60 -ShadowScale 3
  .\tools\Start-TrailerCapture.ps1 -SessionDirectory "<输出目录>" -RecordDesktop
  ```

### 第 3 步：一键合成对标风格成片（极简网格排版 + 动态高斯虚化参数页 + 22.5 秒纯黑留白收尾）

```powershell
python tools/Assemble-Trailer.py `
  --manifest "<输出目录>/trailer-manifest.json" `
  --output "<输出目录>/MCVulkanRT_Trailer_Master.mp4" `
  --bilingual `
  --bgm "<你的82BPM配乐.mp3>"
```
若暂未选好正式配乐，可将 `--bgm ...` 替换为 `--generate-placeholder-bgm` 自动生成一首 82 BPM、在 `00:36` 精准 Drop 的氛围占位配乐用于审片。
