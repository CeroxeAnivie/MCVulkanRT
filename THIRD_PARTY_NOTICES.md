# 第三方组件与许可说明

本文件记录第三方组件归属，不替项目源码新增或变更许可证，也不表示相关厂商对本 Mod 提供赞助或背书。

## 内嵌组件

构建配置内嵌 `top.ceroxe.rt` 的以下 RTRendererAPI 7.1.6 模块（最终包状态见审核记录）：

- `renderer-api`
- `renderer-core`
- `renderer-nvidia`
- `renderer-rtxpt`

其 Java 模块声明 Apache License 2.0，完整文本见 `src/main/resources/META-INF/LICENSES/RTRendererAPI-Apache-2.0.txt`。

当前模块及其附带的 NVIDIA／Streamline 等原生组件保留各自原始许可。这些二进制不因此转为 Apache-2.0；其各自的许可条款、版权声明和分发条件必须保留并遵守。`src/rtxpt` 中的旧完整 beauty 接入不构建，`src/main` 使用 RTXPT 原生光照模块。`LightingFrameCopy` 的外部内存／fence 交接依据 RTRendererAPI 的 Apache-2.0 示例 `examples/native-lighting-opengl/GlLightingPacketConsumer.java` 改编。保留的相关许可文本还包括：

- `src/main/resources/META-INF/LICENSES/NVIDIA-NIS-MIT.txt`
- `src/main/resources/META-INF/LICENSES/NVIDIA-Reflex-SDK.txt`
- `src/main/resources/META-INF/LICENSES/NVIDIA-RTX-SDK.txt`

内嵌 JAR 内的原始许可文件保持不变。

## 构建和运行依赖

- Minecraft / Mojang：游戏运行时及资源，不随本 Mod 分发。
- Fabric Loader、Fabric API、Fabric Loom：外部构建或运行依赖，不嵌套进发布 JAR。
- Gradle Wrapper：构建工具，脚本中的 Apache-2.0 与原始作者声明予以保留。
- LWJGL、JOML、fastutil：由 Minecraft 运行环境提供，不重复嵌套。

Minecraft、Mojang、NVIDIA、Streamline、Fabric、Gradle、LWJGL 等名称仅用于准确描述兼容性、依赖和许可归属；相关权利归各自权利人所有。

## 隐私与日志

验证材料只保留技术结论和通用环境说明。公开的日志不得包含登录令牌、账号凭据、私钥、个人联系方式、用户目录、机器名、内网地址或硬件 UUID。诊断输出也不得公开硬件 UUID。
