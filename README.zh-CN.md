# SVGA-Next

<p align="center">
  <strong>面向现代 Android 的下一代高性能、生命周期感知且注重资源生命周期安全的 SVGA 播放与资源管理库</strong>
</p>

<p align="center">
  <a href="README.md">English</a> | 简体中文 | <a href="https://rendonglugit.github.io/svga-next/">GitHub Pages</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/version-0.1.4-blue.svg" alt="Version 0.1.4" />
  <img src="https://img.shields.io/badge/license-Apache--2.0-green.svg" alt="License Apache-2.0" />
  <img src="https://img.shields.io/badge/Android-API%2021%2B%20(Compile%2035)-brightgreen.svg" alt="Android API" />
  <img src="https://img.shields.io/badge/Kotlin-2.1.0-purple.svg" alt="Kotlin 2.1.0" />
</p>

---

> 0.1.4 包含 P0 稳定性修复与可选 SMALL/MEDIUM 采样档，已正式发布到 [Maven Central](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/0.1.4)。原始 0.1.3 基准记录保持不变。详见 [P0 修复及验收边界](docs/P0-RELIABILITY.md)。
> **main（0.1.5-SNAPSHOT）领先于 Maven 0.1.4：** P1 渲染热点复用、P2 可选前台优先/预取调度及本地诊断、Demo 工作台均为[尚未发布的源码改动](docs/P1-P2.md)，没有新增真机性能数据。

播放内核基于 Apache-2.0 官方 `SVGAPlayer-Android`（`662d0dc`）深度重构；资源管理层独立实现共享引用租约（`ResourceLease`）、按字节计量的 LRU 缓存（`ByteSizedCache`）、并发请求合并（Request Coalescing）及 View 生命周期安全绑定（`ManagedSvgaImageView`）。

这是独立命名空间版本（`0.1.4`），可与旧版 `com.opensource.svgaplayer` 并行接入，也可通过 `svga-compat` 实现**存量项目 import/XML 不变的迁移**。正式上线前仍需使用业务素材验证回调、音频、动态替换和解码限额，API 兼容不等于所有行为逐像素等价。资源管理层不依赖任何外部应用的私有代码或组件。

## 从哪里开始读

| 模块 | 内容 | 第一条阅读路径 |
|---|---|---|
| `svga-core` | 纯 Kotlin 的资源所有权和缓存 | `ResourceLease → ByteSizedCache → GenerationGate` |
| `svga-player` | 格式解析、采样、Canvas 绘制、动态内容和音频 | `SVGAParser → SVGAVideoEntity → SVGADrawable → SVGACanvasDrawer` |
| `svga-runtime` | Android 加载、缓存复用、取消和 View 管理 | `SvgaLoader → ManagedSvgaImageView` |
| `svga-compat` | 存量项目 0 代码改动平替（保留旧包名、内置 SVGAActivitiesCache、Safe-Clear、Java 静态兼容） | `SVGAImageView → SVGAParser → SVGAActivitiesCache` |
| `sample` | 动态头像/昵称/SVIP 示例、列表复用、Profiler 实验室与性能跑分对比 | `MainActivity`、`DynamicDemoActivity`、`CompatDemoActivity` |
| `benchmark-upstream` | 示例对照使用的官方源码快照，仅必要编译适配 | `SVGAParser → SVGADrawable` |

设计说明见 [ARCHITECTURE](docs/ARCHITECTURE.md)，官方来源及改动见 [UPSTREAM](docs/UPSTREAM.md)，旧库迁移说明见 [MIGRATION](docs/MIGRATION.md)，资源管理的设计取舍见 [DESIGN-REFERENCE](docs/DESIGN-REFERENCE.md)。

## 核心能力

- **共享租约所有权（`ResourceLease`）**：同一资源请求合并，缓存命中返回独立 client lease；缓存淘汰绝不破坏在播 View，任务取消安全释放未交付租约。
- **按字节计量的 LRU 缓存与活跃保护**：按位图、编码、帧与 Shape 近似权重和条目数计量（非进程内存硬上限），支持活跃引用保护与闲置条目按时效过期回收。
- **帧数据扁平化**：使用紧凑 `FloatArray(11)` 打包仿射参数与布局尺寸，消除解析阶段海量 `Matrix` 与 `SVGARect` 对象分配，绘制时复用共享变换矩阵。
- **细粒度并发与可靠 I/O**：引入分段读写锁 `KeyedFileLocks` 替代全局大锁，不同资源解压与读取互不阻塞；`prefetchToDisk` 与 `Type.FILE` 采用临时文件原子发布（`publishCacheFile`），坏缓存自动自愈。
- **纯净的 URL 磁盘预取与在途请求合并**：`prefetchToDisk` 仅预热磁盘，不预先分配位图或占用声音采样；同 URL 并发共享单次传输并支持独立取消。
- **View 生命周期感知**：View 重绑立即释放旧引用；隐藏或离开窗口时，已显示资源延后到主线程队列清理，快速恢复可零重载保留原播放对象；旧解码结果绝不会覆盖新绑定。
- **独立音频流跟踪**：Drawable 的音频 `streamId` 分开存放，`SVGASoundManager` 校验池代次，多 View 共享资源时可独立停止声音。
- **遮罩分配热点修复**：复用 `shareMatteCanvas` / `sharedMatteBitmap`，修复官方每帧重建遮罩位图的分配热点。
- **存量 0 代码平替（`svga-compat`）**：完整保留 `com.opensource.svgaplayer.*` 包名、XML `app:source`、`SVGAActivitiesCache`、断崖式释放与 Safe-Clear 保护及 `@JvmStatic` Java 静态互调。

> [!NOTE]
> 缓存预算只约束缓存持有的资源，不是进程内存上限。正在播放的已淘汰资源仍然占用内存，直到最后一个 client lease 关闭。

## Pixel 8（API 37）实测数据（v0.1.3）

在 Pixel 8 / API 37 上使用同一个 `0.1.3` debug APK、每负载预热 1 次、5 轮加载采样及 3 秒播放窗口实测（[完整数据与方法论](docs/benchmarks/RESULTS.md)）：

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

## 构建与示例

需要 JDK 17+、Android SDK 35。配置 Android Studio 的 SDK 路径或本地 `local.properties`，使用仓库自带 wrapper：

```sh
./gradlew :svga-core:test :svga-player:testDebugUnitTest :svga-runtime:testDebugUnitTest :svga-compat:testDebugUnitTest
./gradlew :sample:assembleDebug :svga-player:assembleRelease :svga-runtime:assembleRelease :svga-compat:assembleRelease
```

示例 APK 位于 `sample/build/outputs/apk/debug/sample-debug.apk`，直接依赖本工程 P1/P2 模块，首页可持久切换英文/简体中文。详见 [英文演示验收指南](docs/DEMO.md)。
- **Next Runtime Lab**：真实验证同源合并、缓存、预取、视口所有权、准备回调及首个 CPU draw 观测，不伪造 FPS。
- 其它示例：
- **Profiler 专项实验室（main）**：单 View、全屏、64dp 小控件，及三引擎 30 秒本地混合 RecyclerView 压测，统一原图解码与视口。
- **三引擎对比报告**：Next、官方 `662d0dc`、官方+实体缓存，支持 JSON 导出、P95/P99 CPU 观测以及独立 [Perfetto 采集流程](docs/P1-P2.md)。
- **动态元素替换演示（`DynamicDemoActivity`）**：动态头像、通过标准 `setDynamicImage` 承载长昵称自适应缩小与 SVIP 徽章、图层显隐（`setHidden`）、点击热区（`setClickArea`）与双 View 独立实例隔离。
- **存量兼容模式演示（`CompatDemoActivity`）**：零代码迁移官方 API 与 Safe-Clear 验证。

## 接入指南

```sh
./gradlew :svga-core:publishToMavenLocal :svga-player:publishToMavenLocal :svga-runtime:publishToMavenLocal :svga-compat:publishToMavenLocal
```

正式版使用 `mavenCentral()`；仅源码开发时执行上述命令、配置 `mavenLocal()` 并使用 `0.1.5-SNAPSHOT` 版本，不覆盖线上 0.1.4。按项目阶段选择依赖：

```kotlin
// 方式 A（新项目推荐）：完整现代化运行时（租约所有权、请求合并、字节 LRU 缓存与 ManagedSvgaImageView）
implementation("io.github.rendonglugit:svga-runtime:0.1.4")

// 方式 B（存量项目极速平替）：官方旧版完全兼容层（保留 com.opensource.svgaplayer 包名、0 行代码修改、Safe-Clear 防崩）
implementation("io.github.rendonglugit:svga-compat:0.1.4")
```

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
    setDynamicText("SVGA-Next", textPaint, "banner_text")
    setDynamicImage(avatarBitmap, "avatar_key")
}
svgaView.bind(MainApplication.svgaLoader, request, dynamic)

// 在 Activity 销毁或 RecyclerView ViewHolder 复用时释放
svgaView.clearRequest()
```

### 3. 存量项目 0 代码平替（`svga-compat`）

在工程根 `build.gradle.kts` 中配置 Gradle 依赖替换规则，无需修改任何业务代码与 XML 布局：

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
| `SvgaLoader` | `clearMemoryCache()` / `stats()` | 清空内存缓存；获取当前缓存条目数、已用字节与命中统计 |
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

可选 `loader.prefetch()`、`view.viewportVisible`、本地 `loader.diagnostics()` 及性能验收边界见 [P1/P2](docs/P1-P2.md)，这些接口尚未进入 Maven 0.1.4。
