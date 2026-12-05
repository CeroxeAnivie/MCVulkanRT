# MCVulkanRT Trailer Studio（宣传片场景与录制工具链）

所有宣传片地图构建、轨道相机、演出导演和帧录制代码均严格隔离在 `src/gametest` 与 `tools/` 下，**零修改 `src/main` 核心光追与渲染代码**，不会进入正式发布的模组 JAR。

## 一、 包含的四大定制摄影剧场（`TrailerWorldBuilder`）

| 剧场 | 坐标区域 | 展示内容与艺术镜头 |
| :--- | :--- | :--- |
| **剧场 1：柱廊庭院与橡木林径** | `x=0..40, z=0..40` | 同机位 RTX OFF / ON 扫线对照、太阳软半影延时 |
| **剧场 2：阶梯光学海湾与斜坡水瀑** | `x=96..152, z=0..48` | 1–8 格深浅渐变比尔-朗伯吸收、水底高对比折射马赛克、斜坡流水与**平滑潜入水下镜头** |
| **剧场 3：极暗彩绘玻璃礼拜堂** | `x=0..34, z=112..156` | 卡拉瓦乔式明暗法、彩色玻璃花窗/玫瑰窗焦散、玻璃/冰/蜂蜜/史莱姆/蓝宝石资源包自定义光学柱 + 移动双火把扫光 |
| **剧场 4：雨夜石板古街 + 动态光溶洞 + 巡航山谷** | `x=96..196, z=112..244` | 阴雨石板方向高光反射、滚落发光物品/末影水晶/守卫者光束/生物发光/闪电、无 HUD 的高空飞行与动态虚化片尾底图 |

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

* **模式 A：`internal`（逐帧录制 8 个镜头，默认 1920×1080 / 60 fps）**
  相机沿轨道按输出帧推进，RTXPT 使用原生系统时钟。所有镜头隐藏 HUD；内部录制逐帧核对画面无设置页、无 HUD，并检查 RTXPT 接管状态。镜头 02 在固定太阳位置沿同一轨道分别录制完整 ON、OFF 两条素材，合成时用细绿线从左向右露出 ON 画面，扫线中点对齐 00:10 的音乐重拍。遇到故障回退或未录足目标帧数，不生成完整清单。
  ```powershell
  .\tools\Prepare-TrailerStudio.ps1 -Mode internal -Width 1920 -Height 1080 -Fps 60 -ShadowScale 2
  .\tools\Start-TrailerCapture.ps1 -SessionDirectory "<输出目录>"
  ```
  也可在新目录只重拍单个镜头，例如太阳半影延时：
  ```powershell
  .\tools\Prepare-TrailerStudio.ps1 -Mode internal -Shots "03_sun_penumbra_timelapse" -ShadowScale 1
  ```

* **模式 B：`realtime`（前台可见窗口，推荐配合 OBS / ShadowPlay 验证 DLSS 2× 帧生成）**
  使用指定的客户端实例或独立游戏目录，打开可见窗口并启用 DLSS 2× 帧生成，在 `trailer-manifest.json` 记录每个镜头的起止时间：
  ```powershell
  .\tools\Prepare-TrailerStudio.ps1 -Mode realtime -Width 1920 -Height 1080 -Fps 60 -ShadowScale 3
  .\tools\Start-TrailerCapture.ps1 -SessionDirectory "<输出目录>" -RecordDesktop
  ```

### 第 3 步：合成约 60 秒成片（极简排版、动态虚化参数页与 6.5 秒黑场片尾）

```powershell
python tools/Assemble-Trailer.py `
  --manifest "<输出目录>/trailer-manifest.json" `
  --output "<输出目录>/MCVulkanRT_Trailer_Master.mp4" `
  --bilingual `
  --bgm "<Crystal Skies (Sped Up).mp3>" --bgm-start 82
```
只补录部分镜头时，可传入 `--replace-manifest` 指定补录清单，保留主清单的镜头顺序和时长。内部录制不会把 60 fps 母版标作 DLSS 帧生成演示；只有实时录制清单确认正在生成帧时才使用该标签。
