# 性能对比页面

示例 App 首页的“性能对比 · 官方 SVGAPlayer”进入本页。对比对象为 SVGA-Next 与官方源码固定提交 `662d0dc11824e35a3f3fcd247f491efce2bf5ec5`。

页面可以选择 heartbeat、matteRect、Castle，执行 3/5/10 轮采样，并导出包含每轮原始值、设备、资源 SHA-256、尺寸、测试顺序和构建状态的 JSON。结果仅在真实运行后显示；超时/失败侧显示缺失值和错误，不能被当作零耗时。

## 负载分开比较

| 负载 | 相同条件 | SVGA-Next | 官方 |
|---|---|---|---|
| 播放内核解析 | 相同 asset、480×270 px、每项预热一次；从调用到主线程收到 prepared entity | 直接 SVGAParser，不经过实体缓存 | 直接官方 SVGAParser |
| 重复加载 | 同一资源和尺寸，预热一次后重复调用 | SvgaLoader 的实体内存缓存 | 官方 Parser 重新解析；官方+实体缓存作为第三组对照（无运行时的请求合并机制） |
| 播放 | 每库单独播放，FIT_CENTER、相同视口，开始后等待 250 ms 再采样 3 秒 | 相同资源的 SVGA-Next View | 相同资源的官方 View |

两个实现都通过其公开 API 初始化共享声音管理器，音量设为 0，仍计入音频准备工作。这个共同配置避免把声音管理使用方式的差异误认为图像解析性能差异。没有改变官方的音频加载/错误处理算法。

每个负载只在开始时更新进度文字，采样过程中不反复刷新 UI。页面内再次测试会交换先后顺序；记录中的 `engine_order` 是实际顺序。OS 文件缓存、JIT、GC、温度和共享进程状态没有被完全隔离，不应将“预热后解析”称为冷启动。源码 runner 不再异步清理磁盘缓存；网络 URL 的实际内容可能变化，不将 URL 冒充 SHA-256，也不称远端多组输入为已验证同字节。

## 指标定义

- **内核解析中位/P95**：asset 打开、解压、模型/图片和声音准备，到 prepared 主线程回调的总耗时。它包括异步交付等待。
- **重复加载中位/P95**：运行时用户可观察的再次加载耗时。缓存收益单独呈现，不算作解析器加速。
- **实际绘制 FPS**：在测量窗口内实际 `View.onDraw` 调用次数除以持续时间。素材自身为 30 fps 时，约 30 是合理结果，不应把它误判为“没达到 60”。
- **onDraw P95**：CPU 在 View 绘制记录内的耗时，不包括 GPU 执行/最终屏幕呈现。
- **主线程回调间隔 P95**：Choreographer 连续回调的时间间隔，是主线程节奏观测，不是官方 FrameMetrics/JankStats 卡顿判定。
- **位图+编码估算**：两边都使用 Bitmap allocation bytes 加仍保留的 encoded image/media bytes，不统计完整对象图、GPU 和 native 声音内存。
- **重复加载缓存**：该负载结束前缓存拥有的字节。官方无此缓存，因此为 0；这代表缓存常驻成本，不代表官方播放不占内存。
- **Java 堆/PSS 快照变化**：预热前与播放后的同一进程观测值。保留负值，历史 0.1.3 测试在各引擎开始前执行 GC 归一化，不能当作精确的 retained allocation、峰值或泄漏结论。

P95 使用 nearest-rank；5 次采样时 P95 就是本轮最大值。严谨性能结论应增加样本数、交换顺序、多设备并使用 release/profileable APK 和 Macrobenchmark/Perfetto。

## 官方对照的来源边界

`benchmark-upstream` 只供示例对比，不加入生产 `svga-runtime` 的依赖或 Maven 发布。保留官方 Apache-2.0 notices，命名空间改为 `dev.svganext.upstream`。

必要适配为 SDK 35 非空 override 签名、Kotlin 2.1 捕获变量/nullable Canvas 类型，以及禁止同步 primitive 的编译限制（仍为同一个全局 unzip monitor）。没有移植 SVGA-Next 的缓存、线程数、音频状态或解析优化。逐文件适配见 [benchmark-upstream-compat.patch](benchmark-upstream-compat.patch)，原文件哈希见 [benchmark-upstream-snapshot.json](benchmark-upstream-snapshot.json)。观测桥只读取字节估算。

## 复现与结果

```sh
./gradlew :sample:testDebugUnitTest :sample:assembleDebug :sample:lintDebug
adb install -r sample/build/outputs/apk/debug/sample-debug.apk
adb shell am start -S -W -n dev.svganext.sample/.PerformanceActivity \
  --ez benchmark_auto true --es benchmark_asset Castle.svga --ei benchmark_samples 5
```

上述 `-S` 只重启示例 App，确保命令实际执行指定资源，不复用旧页面结果。App 私有目录 `files/benchmarks/status.json` 标识运行、完成、失败或取消；`latest.json` 存最后一份结果。页面的导出按钮使用系统文件选择器保存同样的 JSON。真实设备记录放在本项目 [benchmarks](benchmarks/) 下；它们不是启动页面的预填分数。

当前 APK 为 debug 构建，实测设备为 Pixel 8 / API 37。记录描述本次场景，不表示普遍更快或适用于所有设备。示例能运行短测，不替代生产环境长期基准。

## 性能复核后的测量协议（尚未生成新真机数据）

- 测试页面增加「官方 + 实体缓存」对照：官方解析器不修改，重复加载和 main 列表缓存对照使用 32 MiB 的全分辨率缓存；缓存收益与内核收益要分开（权重定义不同）。当前源码三方 repeatedLoad 均使用 ORIGINAL，场景目标采样仅用于独立 kernel 负载；三方 30 秒列表压测亦均使用原图解码。导出包含实际采样策略、每轮估算资源大小及重复加载命中统计。历史 0.1.3 结果不因本修复而变成等画质数据。
- FULLSCREEN 在 Activity 内容区铺满实际 View，导出 `actual_view_sizes_px`。历史 0.1.3 的 FULLSCREEN 仅解析目标为屏幕大小，实际预览区 360dp。LIST 仅同实体六 View 共播，不能当作并发首次加载或滚动场景。
- 新 cache_owned_bytes 是预算权重（Next 含帧/Shape 近似权重），不要与旧版位图/编码字节直接相减。estimated_resource_bytes 保留旧口径。
- 发布版对照须固定源码 SHA、素材 SHA、设备、实际尺寸、音频配置，随机/交叉引擎顺序，先测单次/重复/并发解码，再测实际帧时。应使用 release/profileable APK 和 Perfetto FrameTimeline；本页 onDraw/主线程回调仍不等于 GPU 或 JankStats。
- 建议真实设备压力场景：30 秒 1/6/12 路相同及不同素材请求、快速滚动重绑/暂停恢复、退出后等待回收；记录队列拒绝/取消/命中、liveResourceStats、P50/P95/P99 首帧、FrameTimeline missed deadlines、Native/PSS 峰值与回收后稳定值，以及渲染和音频一致性。低中高端设备各做交叉多轮。未实际验证的数据不得填作通过。

### 可复现的非 Debug 设备测量入口

```sh
./gradlew :sample:assembleBenchmark
adb install -r sample/build/outputs/apk/benchmark/sample-benchmark.apk
adb shell am start -S -W -n dev.svganext.sample/.PerformanceActivity   --ez benchmark_auto true --es benchmark_asset Castle.svga --ei benchmark_samples 20
adb shell am start -S -W -n dev.svganext.sample/.ListPerformanceActivity
```

benchmark 是非 debuggable、shell profileable 的内部测试变体，仅用 debug 签名以便设备安装，不是正式发布。列表页「30 秒混合素材滚动压力测试」固定本地素材和滚动节奏；同一测试分别选择 Next、官方、官方+缓存（main），日志 `SVGA_PROFILER` 输出开始/结束和 500ms Java/Native 堆、Next 缓存与存活实体估算。原始官方列表组曾在 API 35 模拟器重现 OOM，因此两个官方组均由宿主限制 2 路在途 / 32 路排队（取消未完成的在途请求不提前释放名额）；日志记录实际准入计数。此对照不再代表无限制的原始官方调度，也不能据此声称两者并发调度等价。独立三引擎顺序基准不改。真实帧时用 Perfetto 采集，不用 HUD 当 GPU 显存或 jank。为了避免安装签名冲突，应在测试设备或模拟器进行，不卸载用户生产应用。

`SvgaRequest(source, SvgaDecodeTier.SMALL)` 可对小控件显式选择 128px 采样目标，MEDIUM 为 256px；默认 ORIGINAL 保持全分辨率与原缓存 key。新三档均需做实机画质、动态文字与内存对照，历史 0.1.3 数据不代表这些新档位。

main 的 P1/P2 与 Demo 三方列表、原图解码、宿主视口控制、P95/P99 JSON 及可执行的 API 31+ Perfetto 采集入口见 [P1/P2](P1-P2.md)。没有新增设备数据，历史 JSON 不变。
