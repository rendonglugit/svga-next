# SVGA-Next 性能优化全解析：从内存所有权治理到内核工程化重构

在 Android 直播礼物、IM 聊天动效与 Feed 流列表等高频播放场景中，官方 `SVGAPlayer-Android`（停更于 2.6.1，对应基准提交 `662d0dc`）在多视图复用、并发调度与资源生命周期管理方面存在诸多历史局限。

**SVGA-Next** 基于 Apache-2.0 官方播放内核进行了模块化重构与工程化升级。本文对照当前代码实现与官方基线，客观介绍 SVGA-Next 在**内存所有权、缓存与并发、数据扁平化与绘制修复、磁盘 I/O 以及存量迁移**维度的核心优化及实测边界。

---

## 一、 架构分层：把“格式渲染”与“资源所有权”彻底解耦

官方库将文件下载、解压、缓存路径、Bitmap 生命周期与 View 播放全部耦合在 `SVGAParser` / `SVGAVideoEntity` / `SVGAImageView` 中。SVGA-Next 将其拆分为四个职责明确的模块：

- **`svga-core`**：纯 Kotlin 模块（零 Android 类型依赖），承载共享引用租约（`ResourceLease`）、字节计量 LRU 缓存（`ByteSizedCache`）与并发代次门控（`GenerationGate`）。
- **`svga-player`**：保留并重构的 SVGA 解码与 Canvas 绘制内核，负责格式解析、采样、帧绘制、动态内容与 SoundPool 音频。
- **`svga-runtime`**：Android 运行时调度层，提供 `SvgaLoader` 与生命周期感知的 `ManagedSvgaImageView`。
- **`svga-compat`**：面向存量项目的源码级平滑平替层，保留 `com.opensource.svgaplayer.*` 常用包名与 API 签名。

---

## 二、 核心优化方案拆解

### 1. `ResourceLease` 引用租约 + 锁外释放 + 音频状态隔离

#### 官方痛点
在多个 View 共享同一个 `SVGAVideoEntity` 时，官方库缺乏引用计数边界。只要其中一个 View 退出页面并调用 `clear()`，官方 `clear()` 会直接清空 `imageMap`、`spriteList` 并释放 `SoundPool`，导致其他正在播放的 View 出现**黑屏/空白帧与声音中断**（若业务或二开分支额外调用了 `bitmap.recycle()`，则会进一步触发 `Canvas: trying to draw recycled bitmap` 崩溃）。此外，官方将音频 `playID` 存储在共享 `SVGAAudioEntity` 中，多 View 共播时音频控制互相干扰。

#### SVGA-Next 优化
`svga-core` 引入了基于引用计数的共享租约模型 **`ResourceLease`**：

```text
缓存 Owner Lease + View A Lease + View B Lease = 3 个活跃引用
缓存淘汰 / 清缓存                                = 仅关闭缓存 Owner Lease（剩余 2 个引用，View A/B 正常播放）
View A 离开销毁                                 = 剩余 1 个引用（View B 仍正常播放）
View B 离开销毁                                 = 引用归零 ➔ 执行底层资源销毁
```

- **幂等且线程安全**：`ResourceLease.close()` 幂等可重入；客户端通过 `fork()` 获取独立租约，绝不相互干扰。
- **锁外清理防死锁**：`SharedResource.release()` 在 `synchronized(lock)` 块内完成计数递减并取出待回收对象后，**在 SharedResource 自身的锁外执行 `dispose`**；但当前 Runtime complete 仍可能持有外层 loader 锁，需进一步缩小锁粒度。
- **Per-Drawable 状态隔离**：抽出 `SVGAAudioPlayback` 与 Drawable 独立的 `antiAlias`，共享同一实体的多 View 拥有各自的音频流 ID 与停止/暂停状态，互不干扰。

---

### 2. `ByteSizedCache` 字节级 LRU 与并发请求合并（Request Coalescing）

#### 官方痛点
1. **无内存实体缓存**：官方仅做磁盘缓存，同一资源每次播放都要重新走磁盘读取、ZIP 解压/inflate、Protobuf 反序列化和 Bitmap 解码，重复加载耗时通常在 `50 ~ 700+ ms`。
2. **并发无合并**：多个 View 同时请求同一网络 URL 时，会各自发起重复的下载与解码任务。

#### SVGA-Next 优化
- **按估算字节计量的 LRU 缓存**：`ByteSizedCache` 根据实体 `estimatedCacheWeightBytes`（位图/编码 + 帧、Shape、音频元数据近似；不包括完整 JVM 对象图、GPU 和 SoundPool native 缓存）进行容量预算，并在宿主内存紧张时通过 `ComponentCallbacks2` 主动清理闲置缓存，同时定时淘汰闲置超过 60 秒的条目。
  - 若单个超大资源超过预算，仍可正常返回给请求方播放，而不会挤占或留在缓存池中；**正在播放的活跃租约受保护绝不误删**。
- **在途请求合并**：`SvgaLoader` 以 `SvgaSource` 资源身份为缓存 Key（本地文件还会校验规范路径、文件大小与修改时间）。同 Key 的并发请求合并为**单次网络下载与单次解码**，完成后向各个订阅者 `fork()` 派发独立租约；任一调用方取消时仅关闭其自身订阅，不影响其他等待者。
- **纯净磁盘预取（`prefetchToDisk`）与下载复用**：`SVGAParser` 通过 `downloadShared` 合并同 URL 在途 HTTP 下载，并提供 `prefetchToDisk` 仅将网络资源预热至磁盘缓存，不提前解码 Bitmap，也不占用 SoundPool 音频采样通道。（注：在默认 `SVGACache.Type.DEFAULT` 下，普通非 ZIP 的 SVGA 2.0 `decodeFromURL` 仍依赖 `HttpResponseCache`，如需库内 `.svga` 磁盘持久化可配置 `SVGACache.Type.FILE` 或使用 `prefetchToDisk`。）

---

### 3. 帧数据扁平化（`FloatArray(11)`）与 Matte 遮罩绘制修复

#### 官方痛点
1. **解析期与驻留期海量小对象**：官方 `2.6.1` 在 `onDraw` 绘制阶段已复用了共享 `Matrix`，但**在解析构造阶段**会为每个图层每一帧分配独立的 `Matrix`（含 native `SkMatrix` 对象与回收登记）、`SVGARect` 与临时 `FloatArray(9)`。复杂动效驻留缓存时会显著增加堆/Native 对象数与 GC 扫描压力。
2. **Matte 遮罩逐帧重建位图**：官方 `SVGACanvasDrawer.ShareValues.shareMatteCanvas` 存在遗漏缓存 `Canvas` 实例的 Bug，导致含 `.matte` 遮罩的动画每一帧都在新建 `Bitmap` 与 `Canvas`。

#### SVGA-Next 优化
- **`FloatArray(11)` 扁平化存储**：`SVGAVideoSpriteFrameEntity` 将每帧的仿射变换矩阵、透明度与布局包围盒扁平化打包进一个紧凑的 **`FloatArray(11)`** 中：

```kotlin
// svga-player/src/main/java/dev/svganext/player/entities/SVGAVideoSpriteFrameEntity.kt
const val INDEX_A = 0
const val INDEX_C = 1
const val INDEX_TX = 2
const val INDEX_B = 3
const val INDEX_D = 4
const val INDEX_TY = 5
const val INDEX_ALPHA = 6
const val INDEX_LAYOUT_X = 7
const val INDEX_LAYOUT_Y = 8
const val INDEX_LAYOUT_WIDTH = 9
const val INDEX_LAYOUT_HEIGHT = 10
const val FRAME_DATA_SIZE = 11
```

在 `SVGACanvasDrawer` 绘制时，通过 `populateFrameTransform(frameData)` 复用共享 `sharedFrameTransform` 写入数组中的前 6 个仿射值，消减了解析阶段海量 `Matrix` 与 `SVGARect` 对象的堆/Native 分配；同时在 `SVGAVideoEntity.prepare()` 完成后释放原始 `movieItem` 编码数据，并在 `SVGACanvasDrawer` 中改为按绘制器跟踪 `textVersion`、校验文本缓存尺寸及缓存 `BitmapShader`。（注：绘制期 `requestFrameSprites` 集合构建与虚线绘制等路径仍有少量临时分配。）
- **修复 `shareMatteCanvas` 复用与释放**：缓存 `sharedMatteBitmap`、`shareMatteCanvas` 与 `PorterDuffXfermode` 实例（改用 `ARGB_8888` 并仅在尺寸变化时重建），每帧通过 `PorterDuff.Mode.CLEAR` 擦除复用，并在 `SVGADrawable.clear()` 时主动回收临时遮罩与文本缓存。

---

### 4. 分段读写锁（`KeyedFileLocks`）、原子缓存发布与磁盘 LRU

#### 官方痛点
1. **全局文件锁与无界线程池**：官方使用全局单一 `fileLock`（配合非线程安全的 `isUnzipping`）同步磁盘解压，并使用无界 `newCachedThreadPool`，不同动画文件 I/O 互相阻塞。
2. **写盘残留与磁盘无限增长**：直接向目标文件/目录写入缓存，强杀容易留下残缺缓存且默认缺少磁盘总容量控制。

#### SVGA-Next 优化
- **分段读写锁 `KeyedFileLocks` 与拆分可回收线程池**：按缓存 Key 维护独立的 `ReentrantReadWriteLock`，不同动画 I/O 互不阻塞；内部记录引用计数 `users`，最后一名访问者退出后自动从 `HashMap` 移除 Slot，不产生 Key 内存泄漏。后台任务拆分为独立的解码池（4 线程）、网络下载池（4 线程）与单线程磁盘清理池，并开启 `allowCoreThreadTimeOut(true)` 避免慢网络下载阻塞本地解码或空闲线程常驻；`SVGAImageView` 动画驱动改用归一化 `[0f, 1f]` 等分所有帧槽位，消除 `ValueAnimator.ofInt(0, N-1)` 在循环播放时丢尾帧和 `N/(N-1)` 降速问题。
- **单文件与 ZIP 原子发布 + 损坏自愈**：在 `prefetchToDisk` 与 `SVGACache.Type.FILE` 写入 `.svga` 单文件缓存时，先写 `svga-*.pending` 临时文件并 `sync()` 后 `renameTo`；ZIP 解压先写入 `.unzip-*` 临时目录完成后再原子切换；`decodeFromCacheKey` 发现损坏缓存目录时会在写锁下自动清理以便重试自愈。
- **磁盘缓存隔离与 LRU 容量控制**：磁盘缓存目录隔离至独立的 `svga-next/`，避免与同应用内的旧版库互相覆盖；默认内置 `128 MiB` 磁盘 LRU 上限（可通过 `SVGACache.setMaxDiskCacheBytes` 调整或调用 `trimCache`），淘汰最久未访问文件时会通过 `KeyedFileLocks` 跳过仍在读写的活跃 Key。

---

### 5. 单一全分辨率共享与 `ManagedSvgaImageView` 生命周期闭环

#### 设计取舍
- 列表快速滑动复用时，旧异步解码回调晚到容易覆盖当前 View 的新绑定；
- 若将每个 View 的目标宽高直接拆分进全局内存缓存 Key，反而更容易造成多尺寸缓存碎片、动态文本降采样失真与 `SoundPool` 音频重复装载，因此共享缓存统一按资源来源保存单份全分辨率实体更稳健。

#### SVGA-Next 优化
- **按 `SvgaSource` 单一全分辨率共享**：`SvgaRequest(source)` 默认统一按资源身份共享同一只读 `SVGAVideoEntity`，由各个 `SVGADrawable` 各自隔离播放与音频状态；`SMALL/MEDIUM` 可选采样档隔离实体缓存键，`svga-player` 的 `SVGAParser.setFrameSize` 仍供直接 parser 接入使用。
- **代次门控（`GenerationGate`）**：每次 `bind()` 递增代次，过期回调即便完成也无法安装到新绑定上，其多余租约会被立即关闭。
- **延迟安全释放**：View 临时 detach 或不可见时，立即取消尚未交付的请求；已显示资源通过 `deferredRelease` 排入主线程队列延迟清理，列表快速滑回时可零重载继续播放。

---

### 6. `svga-compat`：存量项目平滑平替方案

对于已经大量使用 `com.opensource.svgaplayer.*` 的存量工程，`svga-compat` 保留了常用原包名、原类名与主要静态接口：

- **低改造成本替换**：在 Gradle 替换依赖为 `io.github.rendonglugit:svga-compat:0.1.4`。
- **内置 `SVGAActivitiesCache` 与 Safe-Clear**：使用与 runtime 相同的 `ByteSizedCache`，回调交付前持有资源；缓存外的大资源不占单独的无预算槽位，并通过引用计数协调缓存淘汰与 View 清理，避免在播 View 因外部调用 `clear()` 出现黑屏/丢图；同时内置 `SvgaInitProvider` 自动初始化并补充了 `SVGASimpleCallback`、`startAnimationFromAppointFrame`、`clearAudioList` 等历史衍生接口。
- **兼容边界**：定位为源码级平替（不保证闭源二进制 AAR 的 ABI 兼容）；极早期的 `SVGAParser.parse(...)` 废弃重载未保留；`SVGAActivitiesCache` 与 `svga-runtime` 一致，两者均按资源来源与实际采样策略共享实体；compat 的 `setFrameSize` 不同尺寸使用独立缓存键，runtime 区分 ORIGINAL/SMALL/MEDIUM，以免错用低清素材。

---

## 三、 真机基准与实测边界说明

仓库 [docs/benchmarks/RESULTS.md](benchmarks/RESULTS.md) 记录了一组 **Google Pixel 8（API 37）** 上基于历史 **`0.1.3` Debug APK**（每负载预热 1 次、5 轮加载采样、3 秒播放窗口、开启预测试 GC 归一化；双方静音播放并保留音频准备）的多场景真机对照数据：

| 测试场景 | 视口 | 实现 | 预热后内核解析中位 (ms) | **重复加载中位 (ms)** | `onDraw` P95 (ms) | 进程 PSS 变化 / 说明 |
|---|---|---|---:|---:|---:|---|
| `Castle.svga` / `NORMAL` | `480×270` | **SVGA-Next** (`0.1.3`) | 56.28 | **0.133** | 5.777 | +8.41 MiB（内存缓存 4.497 MiB 估算资产） |
| `Castle.svga` / `NORMAL` | `480×270` | 官方 (`662d0dc`) | 67.75 | 60.557 | 3.286 | +7.83 MiB（每次重新读盘解析） |
| `Castle.svga` / `LIST`（6 View） | `480×270` | **SVGA-Next** (`0.1.3`) | 44.78 | **0.048** | 1.278 | 6 视图共播总绘制 119.98 FPS |
| `Castle.svga` / `LIST`（6 View） | `480×270` | 官方 (`662d0dc`) | 67.85 | 66.506 | 1.343 | 6 视图共播总绘制 117.97 FPS |
| `Castle.svga` / `DOWNSAMPLE_WIDGET` | `168×168` | **SVGA-Next** (`0.1.3`) | 41.53 | **0.166** | 4.893 | 降采样实测（Next 资产 3.037 MiB，降幅约 32.5%） |
| `Castle.svga` / `FULLSCREEN` | `1080×2400` | **SVGA-Next** (`0.1.3`) | 47.18 | **0.115** | 3.153 | 官方同场景冷解析 67.80 ms / 重复 63.745 ms / P95 5.015 ms |
| `matteRect.svga` / `NORMAL` | `480×270` | **SVGA-Next** (`0.1.3`) | 20.40 | **0.119** | 3.379 | **+1.70 MiB**（复用遮罩位图，短测增量下降） |
| `matteRect.svga` / `NORMAL` | `480×270` | 官方 (`662d0dc`) | 24.00 | 21.459 | 3.074 | **+27.35 MiB**（每帧重建 matte 位图） |
| `heartbeat.svga`（正序先跑） | `480×270` | **SVGA-Next** (`0.1.3`) | 698.36 | **0.124** | 0.581 | 官方后跑冷解析 731.00 ms / 重复 712.777 ms |
| `heartbeat.svga`（反序后跑） | `480×270` | **SVGA-Next** (`0.1.3`) | 697.72 | **0.154** | 1.102 | 官方先跑冷解析 673.80 ms / 重复 710.914 ms |

> **客观数据边界说明**：历史 FULLSCREEN 的 1080×2400 是解析目标而非实际 View 尺寸；LIST 为同实体共播，不是并发首次加载或滚动压测。
> 1. **重复加载大幅提速源于内存缓存复用**：`0.048 ~ 0.166 ms` 体现的是 `SvgaLoader` 内存 LRU 缓存命中（直接返回独立租约并跳过 `SoundPool` 重建），而非冷解析器同倍数提速。
> 2. **预热后解析处于同一量级，带音频动画由双方共享音频管理器**：在 `0.1.3` 下，双方预热后解析耗时保持在 `670 ~ 730 ms` 同一水平线，而在第二次加载时，SVGA-Next 仅需 `0.124 ~ 0.154 ms`（官方仍需 `710 ~ 712 ms` 重新解码）。
> 3. **Matte 遮罩复用与降采样收益可量化**：`matteRect.svga` 在 3 秒短播中将进程 PSS 增量从官方的 `+27.35 MiB` 压低至 `+1.70 MiB`；`168×168` 降采样将Next 位图+编码估算由 `4.497 MiB` 降至 `3.037 MiB`（历史重复加载仍缓存全分辨率）。
> 4. **未优化边界**：目前渲染管线仍沿用 CPU Canvas 绘制路径，复杂矢量/遮罩仍存在 CPU 记录及 GPU 合成开销（上述真实收益均围绕准备释放 `movieItem`、纹理尺寸控制与复用缓存展开）。`0.1.0` 历史归档记录亦保留在 `docs/benchmarks/` 中供追溯。

---

## 四、 接入方式一览

- **全新项目（推荐 `svga-runtime`）**：
  ```kotlin
  implementation("io.github.rendonglugit:svga-runtime:0.1.4")
  ```
  在 `Application` 中初始化全局单例 `SvgaLoader`，页面中使用 `ManagedSvgaImageView.bind(loader, request)`。

- **存量项目（源码平替 `svga-compat`）**：
  ```kotlin
  implementation("io.github.rendonglugit:svga-compat:0.1.4")
  ```
  直接替换旧版依赖即可。具体配置与迁移细节可参考 [README](../README.md) 与 [MIGRATION](MIGRATION.md)。
