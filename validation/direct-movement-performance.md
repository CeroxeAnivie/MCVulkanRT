# 直接光路线移动性能与内存

当前报告为 rc7 参考场与 rc8 首场结果，内存压到 5 GB、移动达到 180 FPS 均未完成；rc9 两池回收及枚举缓存候选尚未集成。报告不以最佳场代替后续退化场。

相同隐藏测试入口、2560×1600 原生底图、1280×800 单 RGBA8 直接增益图，GI/RR/beauty 为 0，236 格/300 tick 路线，260 无上限、VSync 关闭、CICompilerCount=2。参考初始 GPU 51%，候选首场22%，关闭合并场20%，内存归因重复场38%；均不具备绝对FPS收益判定条件。帧率和GPU耗时只列观测差异。

## 静止和移动FPS

| 场景 | rc7 | rc8首场 | 绝对差 | 变化 |
|---|---|---|---|---|
| 静止·谷地 | 188.19 | 250.76 | +62.57 | +33.25% |
| 静止·山脊 | 208.26 | 319.25 | +110.99 | +53.29% |
| 移动·236格 | 57.19 | 113.21 | +56.02 | +97.95% |

## 优化项

专项分配量、上传量和整场峰值属于不同量，不能相互替代。下表 MB/GB 按十进制换算。

| 测量范围 | 旧值 | 新值 | 绝对差 | 变化 |
|---|---|---|---|---|
| 法线捕获累计分配 / 8192顶点 | 134.382 MB | 0.113 MB | -134.270 MB | -99.92% |
| 已消费快照预留容量 | 58.553 MB | 1.770 MB | -56.783 MB | -96.98% |
| 24帧 staging 请求 | 3843 | 1726 | -2117 | -55.09% |
| 24帧 staging 请求字节 | 23.203 MB | 24.239 MB | +1.036 MB | +4.47% |
| 24帧最大 staging 分配 | 2.000 MiB | 2.000 MiB | 0.000 MiB | 0.00% |
| 散落规划器写入次数 | 9040.000 次 | 16.000 次 | -9024.000 次 | -99.82% |
| 散落规划器实际复制量 | 0.579 MB | 16.750 MB | +16.171 MB | +2795.04% |
| 整场最大观测Java堆 used | 2.391 GB | 2.183 GB | -0.208 GB | -8.70% |
| 整场最大观测Java堆 committed | 2.456 GB | 2.303 GB | -0.153 GB | -6.23% |
| 整场GC后最大观测堆used | 1.906 GB | 1.385 GB | -0.521 GB | -27.34% |
| 整场Job进程树提交峰值 | 8.092 GB | 8.575 GB | +0.483 GB | +5.97% |

法线专项输出完全相同。散落规划器复制量增幅很大，不能只报次数下降。已撤回稳定叶前沿：25k源专项 packed bytes +31.6%、节点访问+69.1%，这些收益或代价不算入最终rc8。原treelet旋转导致区域成员重建仍在。

枚举查找缓存追加专项：131072事件分配85,478,352→30,951,296 B，差−54,527,056 B／−63.79%；尚未进入此处MC首场成绩。

## 移动CPU步骤延迟

严格按JFR移动窗口的帧身份选取，参考909项、候选1711项（两者各比benchmark正式帧数多一条边界身份），均无缺失。API failed/cancelled/truncated=0；本帧等待/回退/非预期/旧帧复用=0。包含耗时有嵌套，不能相加。

平均耗时：

| 步骤 | 旧平均 | 新平均 | 绝对差 | 变化 |
|---|---|---|---|---|
| FRAME | 17.432 ms | 8.798 ms | -8.634 ms | -49.53% |
| GAME_RENDER | 14.395 ms | 7.200 ms | -7.195 ms | -49.99% |
| LEVEL_RENDER | 14.062 ms | 6.966 ms | -7.095 ms | -50.46% |
| HAND_RENDER | 0.001 ms | 0.000 ms | -0.000 ms | -27.75% |
| BRIDGE | 8.976 ms | 4.086 ms | -4.891 ms | -54.48% |
| WORLD_RT | 2.508 ms | 1.192 ms | -1.316 ms | -52.48% |
| ATLAS | 0.912 ms | 0.334 ms | -0.578 ms | -63.39% |
| PRESENT_PREPARE | 0.057 ms | 0.037 ms | -0.019 ms | -34.12% |
| SCENE_SYNC | 0.387 ms | 0.169 ms | -0.218 ms | -56.40% |
| TERRAIN_SYNC | 0.350 ms | 0.149 ms | -0.202 ms | -57.58% |
| FEATURE_SYNC | 0.010 ms | 0.007 ms | -0.003 ms | -32.07% |
| ATLAS_PUBLISH | 0.006 ms | 0.003 ms | -0.003 ms | -54.47% |
| SCENE_APPLY | 0.001 ms | 0.001 ms | -0.000 ms | -33.82% |
| BLOCK_LIGHTS | 0.937 ms | 0.519 ms | -0.418 ms | -44.65% |
| DYNAMIC_LIGHTS | 0.163 ms | 0.105 ms | -0.058 ms | -35.79% |
| REQUEST_BUILD | 0.017 ms | 0.012 ms | -0.006 ms | -32.55% |
| GPU_WAIT | 0.520 ms | 0.347 ms | -0.173 ms | -33.19% |
| EXTERNAL_COPY | 0.221 ms | 0.148 ms | -0.074 ms | -33.24% |
| NATIVE_COPY | 0.093 ms | 0.062 ms | -0.031 ms | -33.33% |
| COMPOSITE_DRAW | 0.105 ms | 0.068 ms | -0.037 ms | -35.32% |
| GL_READY_ENQUEUE | 0.023 ms | 0.015 ms | -0.008 ms | -35.31% |
| GL_COMPLETION_SIGNAL | 0.076 ms | 0.049 ms | -0.027 ms | -35.10% |
| GL_FLUSH | 0.004 ms | 0.003 ms | -0.001 ms | -34.81% |
| API_JOIN | 8.097 ms | 3.578 ms | -4.519 ms | -55.81% |
| API_DISPATCH | 0.011 ms | 0.008 ms | -0.003 ms | -30.18% |
| MESH_CONVERT | 0.571 ms | 0.407 ms | -0.164 ms | -28.71% |
| DIAGNOSTIC_STATE | 4.982 ms | 4.018 ms | -0.964 ms | -19.34% |
| FEATURE_CAPTURE | 0.023 ms | 0.010 ms | -0.013 ms | -55.15% |

P95：

| 步骤 | 旧P95 | 新P95 | 绝对差 | 变化 |
|---|---|---|---|---|
| FRAME | 47.127 ms | 24.230 ms | -22.897 ms | -48.59% |
| GAME_RENDER | 40.003 ms | 21.134 ms | -18.868 ms | -47.17% |
| LEVEL_RENDER | 39.352 ms | 20.896 ms | -18.456 ms | -46.90% |
| HAND_RENDER | 0.001 ms | 0.001 ms | -0.000 ms | -22.22% |
| BRIDGE | 26.295 ms | 13.403 ms | -12.892 ms | -49.03% |
| WORLD_RT | 8.880 ms | 4.130 ms | -4.750 ms | -53.49% |
| ATLAS | 5.115 ms | 2.137 ms | -2.978 ms | -58.22% |
| PRESENT_PREPARE | 0.084 ms | 0.054 ms | -0.030 ms | -35.51% |
| SCENE_SYNC | 1.884 ms | 0.922 ms | -0.962 ms | -51.07% |
| TERRAIN_SYNC | 1.823 ms | 0.885 ms | -0.938 ms | -51.45% |
| FEATURE_SYNC | 0.003 ms | 0.023 ms | +0.020 ms | +631.25% |
| ATLAS_PUBLISH | 0.019 ms | 0.010 ms | -0.009 ms | -47.67% |
| SCENE_APPLY | 0.003 ms | 0.002 ms | -0.001 ms | -18.52% |
| BLOCK_LIGHTS | 1.645 ms | 1.162 ms | -0.482 ms | -29.32% |
| DYNAMIC_LIGHTS | 0.213 ms | 0.142 ms | -0.071 ms | -33.43% |
| REQUEST_BUILD | 0.030 ms | 0.015 ms | -0.014 ms | -47.64% |
| GPU_WAIT | 0.731 ms | 0.520 ms | -0.211 ms | -28.83% |
| EXTERNAL_COPY | 0.317 ms | 0.232 ms | -0.085 ms | -26.71% |
| NATIVE_COPY | 0.132 ms | 0.105 ms | -0.027 ms | -20.33% |
| COMPOSITE_DRAW | 0.154 ms | 0.109 ms | -0.045 ms | -29.31% |
| GL_READY_ENQUEUE | 0.036 ms | 0.023 ms | -0.012 ms | -34.64% |
| GL_COMPLETION_SIGNAL | 0.108 ms | 0.081 ms | -0.027 ms | -25.09% |
| GL_FLUSH | 0.006 ms | 0.005 ms | -0.001 ms | -22.03% |
| API_JOIN | 24.480 ms | 12.493 ms | -11.987 ms | -48.97% |
| API_DISPATCH | 0.015 ms | 0.010 ms | -0.004 ms | -29.73% |
| MESH_CONVERT | 1.954 ms | 1.508 ms | -0.447 ms | -22.86% |
| DIAGNOSTIC_STATE | 7.797 ms | 6.767 ms | -1.030 ms | -13.21% |
| FEATURE_CAPTURE | 0.057 ms | 0.021 ms | -0.036 ms | -63.68% |

API完整提交口径：

| 步骤 | 旧平均 | 新平均 | 绝对差 | 变化 |
|---|---|---|---|---|
| Owner整体 | 8.904 ms | 4.235 ms | -4.669 ms | -52.44% |
| Owner场景应用 | 1.248 ms | 0.726 ms | -0.522 ms | -41.79% |
| API提交 | 7.597 ms | 3.484 ms | -4.112 ms | -54.13% |
| 有更新的API提交 | 13.534 ms | 8.149 ms | -5.385 ms | -39.79% |

| 步骤 | 旧P95 | 新P95 | 绝对差 | 变化 |
|---|---|---|---|---|
| Owner整体 | 25.224 ms | 13.193 ms | -12.031 ms | -47.70% |
| Owner场景应用 | 2.459 ms | 1.683 ms | -0.776 ms | -31.58% |
| API提交 | 23.203 ms | 11.865 ms | -11.338 ms | -48.86% |
| 有更新的API提交 | 29.360 ms | 16.346 ms | -13.014 ms | -44.32% |

## 移动GPU步骤延迟

均为实际GPU时间样本；外部GPU忙、几何更新时序不同，不能把下表波动全部归因于代码。NativeLightingFrameFull含队列中的完整包络，子步骤不可相加。

| 步骤 | 旧平均 | 新平均 | 绝对差 | 变化 |
|---|---|---|---|---|
| NativeLightingFrameFull | 4.035 ms | 2.041 ms | -1.994 ms | -49.42% |
| Skinned BLAS Updates | 0.001 ms | 0.002 ms | +0.000 ms | +33.53% |
| NativeLightingUpload | 0.022 ms | 0.012 ms | -0.010 ms | -45.60% |
| NativeLightingDispatch | 0.712 ms | 0.774 ms | +0.062 ms | +8.74% |
| NativeLightingEncode | 0.016 ms | 0.016 ms | -0.001 ms | -3.93% |
| SharedSignalCopy | 0.010 ms | 0.010 ms | -0.000 ms | -2.11% |
| ResourceBlasBuild | 0.030 ms | 0.031 ms | +0.002 ms | +5.56% |
| TLAS Update | 0.144 ms | 0.155 ms | +0.011 ms | +7.68% |

| 步骤 | 旧P95 | 新P95 | 绝对差 | 变化 |
|---|---|---|---|---|
| NativeLightingFrameFull | 11.962 ms | 5.983 ms | -5.978 ms | -49.98% |
| Skinned BLAS Updates | 0.003 ms | 0.003 ms | -0.000 ms | -8.99% |
| NativeLightingUpload | 0.053 ms | 0.051 ms | -0.003 ms | -5.16% |
| NativeLightingDispatch | 0.859 ms | 0.944 ms | +0.085 ms | +9.95% |
| NativeLightingEncode | 0.028 ms | 0.025 ms | -0.004 ms | -12.40% |
| SharedSignalCopy | 0.012 ms | 0.012 ms | -0.000 ms | -0.27% |
| ResourceBlasBuild | 0.181 ms | 0.192 ms | +0.011 ms | +6.16% |
| TLAS Update | 0.165 ms | 0.179 ms | +0.013 ms | +8.13% |

## 卡顿与定向对照

| 移动指标 | 参考 | 候选首场 | 绝对差 | 变化 |
|---|---|---|---|---|
| P95帧时间 | 47.188 ms | 24.274 ms | -22.914 ms | -48.56% |
| P99帧时间 | 66.977 ms | 35.524 ms | -31.453 ms | -46.96% |
| 超过50ms帧 | 37 | 5 | -32 | -86.49% |

| 观测场 | 谷地FPS | 移动FPS | 山脊FPS | Job提交峰值GB | 初始GPU |
|---|---|---|---|---|---|
| rc7参考 | 188.19 | 57.19 | 208.26 | 8.092 | 51% |
| rc8首场 | 250.76 | 113.21 | 319.25 | 8.575 | 22% |
| rc8关闭上传合并 | 191.92 | 65.89 | 223.86 | 8.253 | 20% |
| rc8同代码内存归因重复场 | 180.25 | 70.54 | 233.36 | 7.993 | 38% |

重复默认场与首场的内存差0.582GB，说明单场波动不可忽略；关闭合并场少0.322GB不足以独立量化因果。两处上传池无限期保留完成后空闲页的代码机制已确认，回收修复仍需集成实测。总峰值时的1秒快照：客户端7.216GB、同刻其他进程合计0.714GB，Job累计峰7.993GB；客户端工作集4.620GB。提交内存和物理工作集不是同一量。

## 根因和当前状态

已修复并有实测：法线捕获逐顶点精确扩容导致平方级分配；散落writeBuffer放大固定命令/诊断开销；快照无条件预留最大慢事件容量。仍在定位和处理：两个独立上传池的历史高水位保留、剩余区域重建和移动长尾。VMMap已定位于D:/VMMap/vmmap64.exe；下一候选按分类快照、JVM NMT、两池累计字节、慢帧调用链交叉归因。不能用池预算上限充当真实占用。

构建与89项CPU测试已通过。rc8已有API真实raw/RR各54逐字节一致及24帧生命周期核对，本轮MC因此取消重复离屏矩阵。首轮误设8GB Job导致的失败排除于收益表。未部署、未覆盖玩家配置或存档、未push。未打新的最终包。

证据：

- `validation/direct-movement-reference.json`
- `validation/direct-movement-candidate.json`
- `validation/direct-movement-upload-control.json`
- `validation/normal-capture-allocation.json`
- `build/renderer-audit/direct-movement-memory.processes.csv`
- `build/renderer-audit/direct-movement-candidate.job.log`
- `build/renderer-audit/direct-movement-upload-control.job.log`
- `build/renderer-audit/direct-movement-memory.job.log`
- API `build/reports/sparse-movement/receipt.json` 与 `measurements.json`

