# 架构与所有权

## 加载和播放

```mermaid
flowchart LR
    View[ManagedSvgaImageView] --> Loader[SvgaLoader]
    Loader --> Cache[ByteSizedCache]
    Loader --> Decode[SVGAParser]
    Decode --> Entity[SVGAVideoEntity]
    Entity --> Lease[ResourceLease]
    Lease --> View
    View --> Drawable[SVGADrawable]
    Drawable --> Canvas[SVGACanvasDrawer]
```

请求由资源来源 `SvgaSource` 定义。文件来源的缓存身份还包含 canonical path、文件长度和修改时间。相同来源与采样档位的请求 key 共享一次正在进行的解码与内存缓存；默认 ORIGINAL 保留原分辨率，SMALL(128) 与 MEDIUM(256) 是显式可选的固定采样目标，不支持任意尺寸拆分缓存，完成后各个订阅者拿到独立 lease；多个 View 可安全共享同一只读实体。

View 的 bind/清理和回调交付运行在主线程。decode 可以在播放器工作线程进行；音频准备完成后才将实体交付给缓存和客户端。错误不会作为可复用实体进入缓存。

## 为什么缓存淘汰不直接 clear

假设缓存和两个 View 共同拥有一个实体：

```text
缓存 owner + View A lease + View B lease = 3 个引用
清缓存后                                 = 2 个引用，仍可播放
View A 离开                              = 1 个引用，View B 仍可播放
View B 离开                              = 0 个引用，清实体
```

缓存只管理自己的 owner lease。资源被缓存替换、清理或淘汰时释放缓存所有权，不触碰 client lease。超过缓存预算的大资源仍可返回给请求方，但不继续留在缓存中。

`ResourceLease.close` 幂等。`fork` 创建新所有者；`value` 不能在本 lease 已关闭后读取。关闭最后一个 lease 后在锁外执行资源清理，避免清理回调导致锁反转。

## 请求和 View 生命周期

重新 bind 会使旧代次失效。即便旧解码随后成功，旧结果也不能安装到新 View；其 lease 会被关闭。

取消存在两种情况：尚未交付的结果由 loader 负责释放；已经交付的 lease 则仍属于调用方。网络下载取消是尽力而为，本地解析已经开始时可能继续完成。正确性依赖结果归属和释放，不能依赖任务一定即时终止。

View detach、临时 detach 或不可见时立即取消未交付请求；已显示资源排队到主线程清理，恢复资格可撤销清理并保留原 Drawable 和播放状态。若清理已执行，再恢复时重新加载。显式清除或换绑始终立即释放。Loader 注册 ComponentCallbacks2 以响应内存通知，关闭后注销并拒绝新请求。

## 共享与非共享状态

- 可共享：解码图片、帧数据、音频 sample 数据及实体的准备结果。
- 每个 View/Drawable 独立：播放代次、ValueAnimator、当前帧、动态内容对象、音频 stream ID。
- 属于 loader：内存缓存、in-flight 请求和未交付结果。

帧数据和位图虽然由同一个实体承载，直接 player API 仍暴露部分可变属性。通过 runtime 接入时，不应在外部调用实体 clear 或修改共享图片/帧内容。不同 View 的动态图片和文本应使用各自的 SVGADynamicEntity。

## 预算和并发限制

`cachedBytes` 只统计当前缓存持有的估算资源大小。正在播放但已被淘汰的实体不在此数中，仍会占用实际内存。缓存预算改为 estimatedCacheWeightBytes，包含位图、编码数据及帧、Shape、音频元数据近似；另保留 estimatedMemoryBytes 用于旧测量口径。liveResourceStats 统计仍由 cache 或 client 持有的实体及近似权重。原位图/编码估算计入已解码位图及尚未释放的编码数据（实体在 `prepare` 完成后即释放 `movieItem`），不包括完整对象图、GPU、native 声音内存。

默认解码与网络线程池各 4 线程、64 个排队任务；超载通过错误回调快速失败。默认输入 32 MiB、展开 128 MiB、ZIP 4096 条目、单张源图 32 Mi 像素、单实体解码位图估算 96 MiB、跨网络/解析/远程动态图片的在途估算 256 MiB，可通过 SVGAParser.setDecodeLimits 调整。超限快速错误而非隐式降画质；预算持有至回调交付、取消或失败。输入复制及模型/位图估算保守计价，多个限额同时生效，不能当作进程内存硬限制。大型或大量不同动画仍需业务层节制请求，并在真实设备上测量。首版没有引入帧转置、激进位图降质或音频格式裁剪。

### Compat 原始实体的迁移边界

普通可缓存请求共用 ByteSizedCache，兼容层交付前临时 pin，回调中绑定 View 或 `retain()` 获得显式 ResourceLease。需要异步保存尚未绑定的旧 API 实体时，必须在回调内 retain，并在结束时 close；直接 get() 仅即时访问，使用 acquire() 获得可跨线程/排队的 lease。大实体超过预算不进入缓存；没有活跃绑定的非缓存 raw 结果由调用方 clear。用户显式关闭 Safe-Clear 仍可能使其他持有者失效。自定义下载器、PlayCallback、needCache=false 单独解码以保留语义。

兼容层内部实体缓存与合并请求按来源及实际请求采样宽高隔离，默认原图仍可用原 legacy key；公开 get/acquire 优先返回原图，缺少原图时回退最近访问的采样版本；remove 清理该来源全部采样版本。磁盘键不按采样拆分，仍共享同一原始文件。

## P1/P2（Maven 0.1.5）

每个 Drawer 按源 sprite 列表准备 O(sprite count) 元数据和可见 scratch slots；按帧更新可见性，不复制整个帧计划。matte slot 复用，向量 clip/scale/dash 复用精确参数；不改变全尺寸遮罩 compositing。前台 load 保持合并和租约契约，可选 memory prefetch 每 loader 限 16 个不同 queued flight、空闲时一次启动一个；前台可抢先启动 exact queued key，不抢占已经开始的解码。宿主显式 viewportVisible 控制 offscreen 所有权；本地 diagnostics 只计数和准备回调时间，不能当作实际首帧。见 [P1/P2](P1-P2.md)。

### 最新锁粒度复核

ResourceLease 与 ByteSizedCache 的自身锁外执行 dispose，不代表外层调用者没有持锁。当前 SvgaLoader.complete 仍在 loader monitor 内调用 cache.putAndAcquire；淘汰清理可能阻塞同 loader 的请求/取消/诊断。需分离提交状态与清理阶段，保持缓存发布和租约转移原子性；见 [最新 review](REVIEW-2026-12-25.md)。

### Shared SoundPool lifecycle

A global `SVGASoundManager.release()` intentionally ends that pool generation. Already prepared entities cannot transfer their numeric sample/stream IDs into a newly initialized pool. Stop and clear bound views, close the owning loader (or clear legacy cache and release its owners) before global release; after initialization of a new pool, prepare audio-bearing entities again. Do not release/reinitialize the global pool from an individual list cell or screen while other views still play.
