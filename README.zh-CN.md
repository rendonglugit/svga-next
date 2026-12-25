# SVGA-Next

<p align="center">
  <strong>Android SVGA 播放、资源所有权与兼容迁移运行时</strong>
</p>

<p align="center">
  <a href="README.md">English</a> | 简体中文 | <a href="https://rendonglugit.github.io/svga-next/">GitHub Pages</a>
</p>

<!-- SYNC:STATUS:BEGIN -->
[![Maven Central 0.1.4](https://img.shields.io/badge/Maven%20Central-0.1.4-blue.svg)](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/0.1.4) ![main 0.1.5](https://img.shields.io/badge/main-0.1.5-teal.svg) ![Apache 2.0](https://img.shields.io/badge/license-Apache--2.0-green.svg) ![Android API 21+](https://img.shields.io/badge/Android-API%2021%2B-green.svg) ![Kotlin 2.1.0](https://img.shields.io/badge/Kotlin-2.1.0-purple.svg)

| 状态 | 版本与边界 |
|---|---|
| Maven Central | `0.1.4`，已发布 P0 + 已有能力；[发布 Workflow](https://github.com/rendonglugit/svga-next/actions/runs/51612214048) |
| 本工程 main / Demo | `0.1.5`，P1/P2、稳定性修复与双语 Demo；发布候选，尚未发布到 Central |
| 已验收源码基线 | `db22a12`，220 项测试全绿、177 个源码文件审计；[Android CI / APK](https://github.com/rendonglugit/svga-next/actions/runs/51711509020) |
| 真实设备数据 | Pixel 8/API 37 与 Redmi 9C/API 29 各 10/10；vivo/API 35 六项定向用例。快照证据非最终 APK；见 0.1.5 单次例外。 [证据](docs/STABILITY-2026-12-25.md) |
<!-- SYNC:STATUS:END -->

**发布策略：** 已知问题修复不等于百分百无缺陷。候选源码仅在[稳定性发布门禁](docs/RELEASE-STABILITY.md)通过后才正式发布；模拟器和 JVM 测试不能替代真实设备 GPU/音频验收。

---

> 0.1.4 包含 P0 稳定性修复与可选 SMALL/MEDIUM 采样档，已正式发布到 [Maven Central](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/0.1.4)。原始 0.1.3 基准记录保持不变。详见 [P0 修复及验收边界](docs/P0-RELIABILITY.md)。
> **main（0.1.5 发布候选，未发布）领先于 Maven 0.1.4：** P1 渲染热点复用、P2 可选前台优先/预取调度及本地诊断、Demo 工作台均为[尚未发布的源码改动](docs/P1-P2.md)，新增三台真机证据见下文；最终 APK 未重新真机测试，见 [0.1.5 单次例外](docs/release-evidence/2026-12-25/0.1.5-maintainer-review.md)。

播放内核基于 Apache-2.0 官方 `SVGAPlayer-Android`（`662d0dc`）深度重构；资源管理层独立实现共享引用租约（`ResourceLease`）、按字节计量的 LRU 缓存（`ByteSizedCache`）、并发请求合并（Request Coalescing）及 View 生命周期安全绑定（`ManagedSvgaImageView`）。

这是独立命名空间实现（`dev.svganext.*`），可与旧版 `com.opensource.svgaplayer` 并行接入，也可通过 `svga-compat` 实现**存量项目 import/XML 不变的迁移**。正式上线前仍需使用业务素材验证回调、音频、动态替换和解码限额，API 兼容不等于所有行为逐像素等价。资源管理层不依赖任何外部应用的私有代码或组件。

## 为什么需要 SVGA-Next？

面向语聊房、直播礼物及 RecyclerView 高频复用：合并重复准备任务，通过租约保障活跃 View 所有权，限制缓存预算并取消已回收行的请求。目标是资源生命周期可预测，而不是所有场景都比官方渲染更快。

- [Maven 快速接入](#接入指南)（已发布 0.1.4） · [Demo 与验收指南](docs/DEMO.md) · [最新已测试源码构建](https://github.com/rendonglugit/svga-next/actions/runs/51711509020)（CI 产物需登录）
- [三台真机发布前验收](docs/STABILITY-2026-12-25.md) · [Pixel 8 原始跑分](docs/release-evidence/2026-12-25/pixel8-api37-benchmark.json)

### 最新发布前数据（db22a12 / 0.1.5-SNAPSHOT）

Pixel 8、Redmi 9C 各 10/10，vivo 六项定向测试通过。30 秒 Next 列表成功加载分别为 1187、1238、1187 次（Pixel / vivo / Redmi），零报告失败；绑定至首个 CPU draw P95 分别为 19.56、19.57、56.71 ms。并非 FPS 或同调度策略性能倍数。此数据来自发布前源码，最终版本化包未重新真机测试，详见单次发布例外。

| Pixel 8，heartbeat.svga | Next | 官方 | 官方+缓存 |
|---|---:|---:|---:|
| 预热解析中位数 | 583.44 ms | 657.53 ms | 702.76 ms |
| 重复加载中位数（ORIGINAL） | 0.068 ms | 680.93 ms | 0.028 ms |
| CPU onDraw P95 / P99 | 0.408 / 1.485 ms | 0.567 / 0.856 ms | 0.819 / 2.609 ms |
| ORIGINAL 位图及编码资源估算 bytes | 138,128 | 452,963 | 452,963 |

同素材 SHA、480×270、profileable 包，预热一次、采样五次，播放窗口 3 秒。两缓存组皆 5/5 命中，绘制次数约 30/s；官方缓存命中可以更快。Next 价值在租约安全、请求合并、有界缓存/调度与回收，而不是宣称渲染快数千倍。估算资源不等于总进程内存，CPU draw 不等于 GPU 呈现。

## 从哪里开始读

| 模块 | 内容 | 第一条阅读路径 |
|---|---|---|
| `svga-core` | 纯 Kotlin 的资源所有权和缓存 | `ResourceLease → ByteSizedCache → GenerationGate` |
| `svga-player` | 格式解析、采样、Canvas 绘制、动态内容和音频 | `SVGAParser → SVGAVideoEntity → SVGADrawable → SVGACanvasDrawer` |
| `svga-runtime` | Android 加载、缓存复用、取消和 View 管理 | `SvgaLoader → ManagedSvgaImageView` |
| `svga-compat` | 存量项目 0 代码改动平替（保留旧包名、内置 SVGAActivitiesCache、Safe-Clear、Java 静态兼容） | `SVGAImageView → SVGAParser → SVGAActivitiesCache` |
| `sample` | 动态头像/昵称/SVIP 示例、列表复用、Profiler 实验室与性能跑分对比 | `MainActivity`、`RuntimeLabActivity`、`PerformanceActivity`等 |
| `benchmark-upstream` | 示例对照使用的官方源码快照，仅必要编译适配 | `SVGAParser → SVGADrawable` |

设计说明见 [ARCHITECTURE](docs/ARCHITECTURE.md)，官方来源及改动见 [UPSTREAM](docs/UPSTREAM.md)，旧库迁移说明见 [MIGRATION](docs/MIGRATION.md)，资源管理的设计取舍见 [DESIGN-REFERENCE](docs/DESIGN-REFERENCE.md)。

## 核心能力与版本

<!-- SYNC:FEATURES:BEGIN -->
| 能力 | 版本 | 说明 |
|---|---|---|
| 资源租约与字节预算 | Maven 0.1.4 | ResourceLease、ByteSizedCache 与生命周期绑定；缓存淘汰不使活跃租约失效。缓存限额是估算，不是进程内存硬上限。 |
| 在途合并与磁盘预取 | Maven 0.1.4 | 相同请求键共享准备过程；prefetchToDisk(URL) 预热编码文件，不分配位图或 SoundPool 采样。 |
| 解码安全及采样档 | Maven 0.1.4 | P0 路径边界、ZIP 和解码准入限额、播放 FILE 验证后发布，以及 ORIGINAL / SMALL / MEDIUM 可选采样档。 |
| Canvas 绘制与独立音频 | Maven 0.1.4 | FloatArray(11) 帧数据、全尺寸遮罩缓冲复用、Drawable 独立音频、正向跨帧触发和静态/离屏音频抑制；不是新 GPU 渲染器。 |
| 动态内容与存量迁移 | Maven 0.1.4 | 最新请求优先的图片替换、逆变换矩形热区及保留旧 import/XML 的 svga-compat；仍需验证真实素材和 API 行为。 |
| P1 绘制热点复用 | main 源码 | 复用 sprite/matte 索引；防护自定义绘制 clear/重绑与嵌套绘制；按 shape/clip 完整发布 Path。保持全尺寸遮罩。 |
| P2 前台优先的内存预取 | main 源码 | 每 loader 最多排队 16 个不同预取键、前台同键提升/合并、不强制中断运行中解码；耗时资源清理移出 loader 锁。 |
| P2 视口与本地诊断 | main 源码 | 宿主设置 viewportVisible、diagnostics 计数及 onFirstFrameDrawn CPU 完成回调；不自动轮询视口、不等于 GPU 呈现、无遥测上传。 |
| 音频热路径与磁盘淘汰安全 | main 源码 | 共享流进入时注册、最后一条流结束或停止时反注册；排队 URL 缓存命中在键读锁内复查，真实缺失仅回退一次合并下载，ZIP 发布至首次解码受同键保护。 |
<!-- SYNC:FEATURES:END -->

**音频生命周期：** 有声素材准备前初始化共享音频池。全局 `SVGASoundManager.release()` 是终结当前音频池，不是暂停；先停止并清理 View、释放缓存所有权，再初始化新池并重新准备有声素材。


## Pixel 8（API 37）实测数据（v0.1.3）

历史记录基于 Pixel 8 / API 37 的同一个 `0.1.3` debug APK、每负载预热 1 次、5 轮加载采样及 3 秒播放窗口实测（[完整数据与方法论](docs/benchmarks/RESULTS.md)）：

| 素材 / 场景 | 实现 | 内核解析中位 ms | 重复加载中位 ms | 进程 PSS 变化 |
|---|---|---:|---:|---:|
| `Castle.svga`（`NORMAL`，480×270） | **SVGA-Next `0.1.3`** | 56.28 | **0.133** | +8.41 MiB |
| `Castle.svga`（`NORMAL`，480×270） | 官方 (`662d0dc`) | 67.75 | 60.557 | +7.83 MiB |
| `Castle.svga`（`LIST`，6 个并发 View） | **SVGA-Next `0.1.3`** | 44.78 | **0.048** | +8.68 MiB |
| `Castle.svga`（`LIST`，6 个并发 View） | 官方 (`662d0dc`) | 67.85 | 66.506 | +8.03 MiB |
| `matteRect.svga`（`NORMAL`，遮罩动效） | **SVGA-Next `0.1.3`** | 20.40 | **0.119** | **+1.70 MiB** |
| `matteRect.svga`（`NORMAL`，遮罩动效） | 官方 (`662d0dc`) | 24.00 | 21.459 | **+27.35 MiB** |
| `heartbeat.svga`（`NORMAL`，含音频） | **SVGA-Next `0.1.3`** | 698.36 | **0.124** | +8.06 MiB |
| `heartbeat.svga`（`NORMAL`，含音频） | 官方 (`662d0dc`) | 731.00 | 712.777 | +2.84 MiB |

> 缓存命中与重新解析不同；旧基准部分采样口径有差异，不是等画质加速证明。Castle 单 View CPU onDraw P95 为 Next 5.777ms、官方 3.286ms；不能宣称所有场景都更快。

## 构建与示例

需要 JDK 17+、Android SDK 35。配置 Android Studio 的 SDK 路径或本地 `local.properties`，使用仓库自带 wrapper：

```sh
./gradlew :svga-core:test :svga-player:testDebugUnitTest :svga-runtime:testDebugUnitTest :svga-compat:testDebugUnitTest :sample:testDebugUnitTest
./gradlew :sample:assembleDebug :sample:assembleBenchmark :svga-player:assembleRelease :svga-runtime:assembleRelease :svga-compat:assembleRelease
```

示例 APK 直接依赖本工程源码；`sample-debug.apk` 用于体验，`sample-benchmark.apk` 为非 Debug、shell profileable 性能采集版本。首页版本/语言可见；[英文演示指南](docs/DEMO.md)、[Android Weekly 投稿准备](docs/ANDROID-WEEKLY.md)。

<!-- SYNC:DEMOS:BEGIN -->
| Demo（main） | 验证内容 |
|---|---|
| 工作台 ([`MainActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/MainActivity.kt)) | 源码版本展示、持久语言切换、按功能导航。 |
| Next 运行时实验室 ([`RuntimeLabActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/RuntimeLabActivity.kt)) | 真实 2/6 路同键冷/热请求，预取命中和排队前台提升、采样估算、视口重绑与首个 CPU draw；不是 GPU 呈现。 |
| 动态替换 ([`DynamicDemoActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/DynamicDemoActivity.kt)) | 头像、昵称、徽章、图层显隐、矩形热区及双 View 动态实例隔离。 |
| 存量兼容 ([`CompatDemoActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/CompatDemoActivity.kt)) | 本地 compat 模块的旧 API 与 Safe-Clear 场景。 |
| 三引擎基准 ([`PerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/PerformanceActivity.kt)) | Next / 官方 / 官方+缓存。重加载三组统一 ORIGINAL，场景采样 kernel 单独比较；JSON 输出采样、资源估算和真实缓存命中；CPU P95/P99 非 GPU 性能。 |
| 30 秒列表压测 ([`ListPerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/ListPerformanceActivity.kt)) | 三引擎本地混合素材、原图和等视口；官方两组由宿主限制 2 路在途 / 32 路排队，单独采集 FrameTimeline。 |
| 单 View Profiler ([`NormalPerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/NormalPerformanceActivity.kt)) | 手动普通尺寸播放与 onDraw 观测，配合 Android Studio 或 Perfetto。 |
| 全屏 Profiler ([`FullscreenPerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/FullscreenPerformanceActivity.kt)) | 实际内容区全屏播放，默认本地素材。 |
| 小控件 Profiler ([`DownsamplePerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/DownsamplePerformanceActivity.kt)) | 64dp 控件手动采样对比；分别观察画质及尺寸。 |
<!-- SYNC:DEMOS:END -->

## 接入指南

```sh
./gradlew :svga-core:publishToMavenLocal :svga-player:publishToMavenLocal :svga-runtime:publishToMavenLocal :svga-compat:publishToMavenLocal
```

正式版使用 `mavenCentral()`；仅源码开发时执行上述命令、配置 `mavenLocal()` 并使用本地候选 `0.1.5` 版本，不覆盖线上 0.1.4。按项目阶段选择依赖：

```kotlin
// 方式 A（新项目推荐）：完整现代化运行时（租约所有权、请求合并、字节 LRU 缓存与 ManagedSvgaImageView）
implementation("io.github.rendonglugit:svga-runtime:0.1.4")

// 方式 B（存量项目极速平替）：旧版 import/XML 兼容迁移层（保留 com.opensource.svgaplayer 包名、0 行代码修改、Safe-Clear 防崩）
implementation("io.github.rendonglugit:svga-compat:0.1.4")
```

源码构建：若已 publishToMavenLocal，且确需 P1/P2 API，将选定模块版本改为本地候选 `0.1.5`（不是 Central 版本）。

### 1. 全局初始化配置（推荐在 Application 中）

```kotlin
class MainApplication : Application() {
    companion object {
        // 全局单例 Loader，确保内存缓存与请求合并跨页面、跨 View 生效
        lateinit var svgaLoader: SvgaLoader
            private set
    }

    override fun onCreate() {
        super.onCreate()
        // 1. 若动画包含音频，必须显式初始化音频池（否则播放无声）
        SVGASoundManager.init()

        // 2. 初始化全局加载器（默认 32MB 内存缓存预算）
        val config = SvgaConfig(memoryCacheBytes = 64L * 1024 * 1024)
        svgaLoader = SvgaLoader(this, config)

        // 3. 调试日志开关（可选）
        SVGALogger.setLogEnabled(BuildConfig.DEBUG)
    }
}
```

> [!IMPORTANT]
> **关于 `SvgaLoader` 生命周期的重要原则**：  
> `SvgaLoader` 内部持有 `ByteSizedCache` 内存缓存并注册了系统内存回调（`ComponentCallbacks2`）。**请务必作为应用级全局单例使用**。切勿在每次播放或每个 View 销毁时频繁创建并调用 `loader.close()`。

将 `MainApplication` 注册到应用 Manifest 的 `android:name`，并导入 `dev.svganext.runtime.*`、`dev.svganext.player.SVGASoundManager` 和 `dev.svganext.player.utils.log.SVGALogger`。

### 2. 全新项目接入（`ManagedSvgaImageView`）

```xml
<dev.svganext.runtime.ManagedSvgaImageView
    android:id="@+id/svgaView"
    android:layout_width="200dp"
    android:layout_height="200dp"
    app:autoPlay="true"
    app:loopCount="0"
    app:fillMode="Forward" />
```

> [!NOTE]
> `ManagedSvgaImageView` 故意禁用了 XML 的 `app:source` 自动解析，确保所有在播实体都严格纳入 `ResourceLease` 租约管理。

```kotlin
val request = SvgaRequest(source = SvgaSource.Asset("heartbeat.svga"))

svgaView.onLoaded = { /* 解码成功并已绑定 */ }
svgaView.onLoadError = { error -> /* 解码或网络失败 */ }
svgaView.bind(MainApplication.svgaLoader, request)

// 动态内容替换（每个 View 必须使用独占 SVGADynamicEntity 实例）
val dynamic = SVGADynamicEntity().apply {
    setDynamicText("SVGA-Next", textPaint, "nickname")
    setDynamicImage(avatarBitmap, "avatar")
}
svgaView.bind(MainApplication.svgaLoader, SvgaRequest(SvgaSource.Asset("dynamic_gift.svga")), dynamic)

// 在 Activity 销毁或 RecyclerView ViewHolder 复用时释放
svgaView.clearRequest()
```

### 3. 存量项目 0 代码平替（`svga-compat`）

在消费模块（如 app）的 `build.gradle.kts` 中配置依赖替换；旧 import/XML 保留，先验证实际素材及行为：

```kotlin
// app/build.gradle.kts (consuming module)
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.github.yyued:SVGAPlayer-Android"))
            .using(module("io.github.rendonglugit:svga-compat:0.1.4"))
            .because("一键无感升级到 SVGA-Next 高性能内核")
    }
}
```

完整迁移对比、Before & After 代码示例与详细避坑指南请查阅 [从官方 SVGAPlayer 迁移指南](docs/MIGRATION.md)。

### 4. 常用 API 速查

| 类名 / 模块 | 核心 API / 属性 | 用途与说明 |
| :--- | :--- | :--- |
| `SvgaLoader` | `load(request, callback)` | 提交动画加载请求，命中缓存或解码后主线程交付 `ResourceLease` |
| `SvgaLoader` | `clearMemoryCache()` / `stats()` | 清空内存缓存；获取当前缓存条目数、当前缓存估算字节及最大预算；命中统计是 main 的 diagnostics() |
| `SvgaLoader` | `close()` | 销毁加载器，取消在途任务并注销内存监听（仅模块彻底销毁时调用） |
| `ManagedSvgaImageView` | `bind(loader, request, dynamic)` | 绑定加载器与请求，生命周期内自动安全持有与释放资源租约 |
| `ManagedSvgaImageView` | `clearRequest()` | 解除当前绑定并排队释放资源，用于页面退出或列表项复用 |
| `SVGADynamicEntity` | `setDynamicText` / `setDynamicImage` | 动态替换文本与图片，每个 View 须使用独占实例 |
| `SVGASoundManager` | `init()` / `setVolume(volume)` | 初始化音频底层 SoundPool（有声动画必调）；设置全局音量 [0, 1] |
| `SVGACache` | `clearCache()` | 异步清空磁盘缓存目录（默认位于 `${cacheDir}/svga-next/`） |
| `SVGAParser` | `prefetchToDisk(url, callback)` | 纯磁盘预热，并发共享单次下载传输，返回取消函数 |

## 源码边界与验证

官方基线固定为 `662d0dc11824e35a3f3fcd247f491efce2bf5ec5`，其原始 notices 保留在 [NOTICE](NOTICE) 和 [LICENSE](LICENSE)。新增 `svga-core`、`svga-runtime` 与 `svga-compat` 模块均采用 Apache-2.0 协议。验证结果见 [VALIDATION](docs/VALIDATION.md)，贡献方式见 [CONTRIBUTING](CONTRIBUTING.md)。

### main 分支 P1/P2 新接口

可选 `loader.prefetch()`、`view.viewportVisible`、本地 `loader.diagnostics()`、`view.onFirstFrameDrawn` 及性能验收边界见 [P1/P2](docs/P1-P2.md)，这些接口尚未进入 Maven 0.1.4。
