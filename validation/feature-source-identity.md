# 实体捕获身份与重复 mesh 更新

日期：2026-11-07。工作区和分支保持不变。本轮没有启动 MC、没有 CU，没有重跑亮度或渐变验收。

## 已有运行证据

来源为 `build/renderer-audit/manual-retained-update-memory`，不是本次修后性能。

|计数|已有记录|
|---|---:|
|scene-updates 场景事务|1969|
|mesh upserts 总量|151877|
|含 mesh upsert 的事务|1847|
|每事务 mesh upserts 均值/P95/最大|77.1341 / 310 / 523|
|instance upserts 总量|409767|
|mesh 顶点提交总量|17463160|
|JFR native-lighting-scene-sync 事件|1968|
|JFR 地形 meshUploads / replacements / removals|4297 / 957 / 916|
|433 帧 settled_moving 的 mesh upserts|43170（99.6998/帧）|
|该移动窗口 feature_parts 均值/P95|349.4527 / 480|
|至少200 mesh upserts 的事务数/mesh总数|361 / 101681|
|这些大批量事务的平均顶点/mesh|56.8213|

JFR 的地形计数远低于事务 mesh 总量，差额估计约147580（97.17%）为 feature。两种事件存在1条计数差，且未逐事务携同一ID匹配，不能把差额当精确逐mesh来源计数。按缺项最多523个mesh估计仍超过96.8%，但该下界依赖一对一对应假设，不作为独立实测计数。API 的151826次 exported variants 与151877次宿主mesh upserts很接近，说明宿主持续提供大量小mesh变体，是后端资源周转的上游入口。

存在963对相邻事务在feature_parts及resident_meshes数量上相同，其中958对仍有mesh upsert，合计6664次。数量相同不等于几何或姿态不变，不能据此把它们全部称为无效更新。

现有JFR中涉及FeatureScene/FeatureVertices/RigidFeatureCapture/RigidModelMesh的分配采样权重合计2560781968B，占全记录采样权重8.9657%。这是累计分配估计，不是驻留；采样栈顶部偶尔位于VertexFormat.getElement，不能把其已知map.get解释成分配或算法根因。

## 源码链与确定性问题

1. 原生 `SimpleFeatureRenderPhase` 按feature类型及HashMap中的batch集合分组；集合随实体/材质出现消失而改变。半透明阶段另按相机距离排序。MC不保证跨帧全局提交序号是对象身份。
2. `FeatureGeometry.add` 仅按调用顺序追加part。旧 `FeatureScene` 用 `meshBase+i` 以及 `entries.get(i)` 比较。前方插入或移除一个不同part，会让后续slot拿另一个模型当历史，触发真实的mesh upsert、材质比较及实例更新。该机制由代码确定；现有日志没有逐part reason，尚未测出本轮全部151877次中有多少正由它触发。
3. `ModelPartCaptureMixin` 按MC ModelPart持有 `RigidModelMesh`。其顶点在模型局部空间缓存；`RigidFeatureCapture` 单独提交真实pose。因此普通骨骼动画应更新instance transform，无需重新发布同一局部mesh。
4. fallback `FeatureVertices.decode` 把原生相机相对最终顶点加回 `camera-origin`，origin为16格边界，精确float比较。跨origin会改变fallback顶点表示，float消减也可能改变低位。rigid路径的origin只影响transform，不应把它说成所有mesh的共同原因。粒子、布料、自定义变形及面向相机的几何仍可能必须每帧更新。
5. `FeatureVertices.same` 也比较lightmap坐标。只改原生baseline仍会走完整mesh入口，这是可进一步分离的工作，但本批未修改，避免未测语义变化。

## 已落盘的最小正确修复

只改已经有原版局部几何及真实pose的rigid捕获，不逆推fallback局部空间，不用容差/量化掩盖变化。

- 新增 `bridge/FeatureIdentity`：key包含实体对象身份、原生model对象、RenderType/pass对象、同主体同pass的出现序号、RigidModelMesh对象和同part的出现序号。对象引用按identity比较，即使两个owner的equals相等也不会混用。
- 复用 `PlayerShadowModelMixin.prepareModel` 的实际原生提交边界，通过已有 `EntityLightStates.owner(state)` 取得实体。未知owner不发明身份，继续原final-vertex fallback。
- `FeatureGeometry.Part` 新增可选identity，原三/四参数构造保持兼容；`RigidFeatureCapture` 附上来源key。
- `FeatureScene` 用key保留rigid mesh/instance ID；未标识批次使用独立fallback slot序列。插入/删掉rigid part不再把其余rigid和fallback整体错位。只删除本帧真正缺失的key，不仅删除列表尾部。ID在一个scene生命周期内单调分配。
- pose仍逐float检查并提交当前transform；mesh属性仍逐float精确比较。真实一float步长的几何变化也会发布。原有receiver/caster角色、本人持灯策略及离屏补采逻辑不改。
- 材质变化、拓扑变化、真正的形变仍走原mesh更新。未知来源/离屏聚合fallback仍有原来的世界空间更新成本；本批没有宣称已全部消除。

## 定向断言与停止点

主代理已在正式7.3.1依赖上串行完成主源码、gametest源码编译和以下定向测试，不额外启动客户端：

- `top.ceroxe.mcvulkanrt.bridge.FeatureIdentityTest`：3项，实体换序、跨实体共享ModelPart不混用、重复pass/part、未知owner及嵌套scope。
- `top.ceroxe.mcvulkanrt.renderer.FeatureSceneIdentityTest`：5项，换序零mesh上传、前插/非尾删除只触及该源、动画只改instance、受控origin rebasing、一个float步长的真实变化、fallback隔离与删除生命周期。

生产文件：`bridge/FeatureIdentity.java`（新增）、`bridge/FeatureGeometry.java`、`bridge/RigidFeatureCapture.java`、`mixin/PlayerShadowModelMixin.java`、`renderer/FeatureScene.java`。测试为上述两个新类。

原子代理只做已有数据分析和源码/断言准备；主代理随后完成上述编译与8项测试，XML确认0失败、0错误、0跳过，wall 9.857s、Job峰1.804GB。已跟踪修改的 `git diff --check` 通过。随后正式API 7.3.2 Local交付，主线接入后compileJava、compileGametestJava、jar、verifyRendererRuntime及包内四模块2129项payload核验全部通过，构建wall88.630s/Job峰1.651GB。修后客户端FPS、mesh upsert减少比例和真实Mixin运行接线尚未验收；不得把已有运行计数写成修后收益。最新授权要求在人工验收启动前停下，现已停止，不启动任何MC窗口。
