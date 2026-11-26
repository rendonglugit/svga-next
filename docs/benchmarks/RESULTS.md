# Pixel 8 实测记录

2026-11-26，在 Pixel 8 / API 37 上使用同一个 `0.1.2` debug APK、每负载预热 1 次、5 轮加载采样、3 秒播放窗口及预测试 GC 归一化完成两侧对照测试。双方使用公开共享声音管理器，静音播放，仍保留音频准备。

## `0.1.2` 多场景实测（2026-11-26）

| 素材 / 场景 | 视口 (px) | 顺序 | 实现 | 内核解析中位 ms | 重复加载中位 ms | 绘制 / 素材 FPS | onDraw P95 ms | 进程 PSS 变化 |
|---|---|---|---:|---:|---:|---:|---:|---:|
| `Castle.svga` / `NORMAL` | `480×270` | `svga-next → official` | SVGA-Next | 70.73 | 0.169 | 19.65 / 20 | 2.608 | +9.41 MiB |
| `Castle.svga` / `NORMAL` | `480×270` | `svga-next → official` | 官方 SVGAPlayer | 64.91 | 55.680 | 20.00 / 20 | 3.967 | +7.87 MiB |
| `Castle.svga` / `LIST`（6 View） | `480×270` | `svga-next → official` | SVGA-Next | 43.41 | 0.079 | 119.96 / 20（合计） | 1.205 | +8.96 MiB |
| `Castle.svga` / `LIST`（6 View） | `480×270` | `svga-next → official` | 官方 SVGAPlayer | 61.34 | 58.693 | 117.91 / 20（合计） | 1.289 | +7.93 MiB |
| `Castle.svga` / `DOWNSAMPLE_WIDGET` | `168×168`（64dp） | `svga-next → official` | SVGA-Next | 53.26 | 0.271 | 19.99 / 20 | 3.068 | +7.43 MiB |
| `Castle.svga` / `DOWNSAMPLE_WIDGET` | `168×168`（64dp） | `svga-next → official` | 官方 SVGAPlayer | 60.34 | 54.462 | 19.99 / 20 | 3.502 | +6.33 MiB |
| `Castle.svga` / `FULLSCREEN` | `1080×2400` | `svga-next → official` | SVGA-Next | 70.89 | 0.111 | 19.65 / 20 | 2.130 | +8.95 MiB |
| `Castle.svga` / `FULLSCREEN` | `1080×2400` | `svga-next → official` | 官方 SVGAPlayer | 65.96 | 61.245 | 20.00 / 20 | 3.008 | +7.94 MiB |
| `matteRect.svga` / `NORMAL` | `480×270` | `svga-next → official` | SVGA-Next | 19.49 | 0.127 | 28.98 / 30 | 1.400 | **+3.45 MiB** |
| `matteRect.svga` / `NORMAL` | `480×270` | `svga-next → official` | 官方 SVGAPlayer | 23.64 | 22.269 | 29.32 / 30 | 1.594 | **+27.95 MiB** |
| `heartbeat.svga` / `NORMAL` | `480×270` | `svga-next → official` | SVGA-Next（先跑） | 1481.21 | 0.038 | 29.65 / 30 | 1.349 | +8.56 MiB |
| `heartbeat.svga` / `NORMAL` | `480×270` | `svga-next → official` | 官方 SVGAPlayer（后跑） | 441.44 | 538.943 | 29.99 / 30 | 1.115 | +2.89 MiB |
| `heartbeat.svga` / `NORMAL` | `480×270` | `official → svga-next` | 官方 SVGAPlayer（先跑） | 1321.45 | 715.588 | 29.97 / 30 | 0.939 | +9.96 MiB |
| `heartbeat.svga` / `NORMAL` | `480×270` | `official → svga-next` | SVGA-Next（后跑） | 735.04 | 0.227 | 29.67 / 30 | 1.384 | +2.67 MiB |

### 关键观察与边界

1. **重复加载差距来自内存租约缓存复用**：在所有场景中，`SVGA-Next` 的重复加载中位数均维持在 `0.038 ~ 0.271 ms`（官方为 `22.269 ~ 715.588 ms`），这反映的是 `SvgaLoader` 内存缓存命中并 `fork()` 租约的耗时，而不是冷解析器提速百倍。
2. **`heartbeat.svga` 冷启动顺位偏差验证**：正反序对照证明，进程冷启动后**先跑的一方**会额外承担 Android 系统音频解码 / `SoundPool` 冷初始化开销（先跑侧分别为 `1481.21 ms` 和 `1321.45 ms`，后跑侧分别为 `441.44 ms` 和 `735.04 ms`），并非单个实现独占的性能回退；一旦命中内存缓存，再次加载可直接跳过解码与 `SoundPool` 重建（`0.038 ~ 0.227 ms`）。
3. **`matteRect.svga` 遮罩内存对比**：3 秒播放窗口内，官方因 `shareMatteCanvas` 未赋值的历史缺陷每帧重建遮罩位图，Native 堆由 `20,992 KB` 增至 `34,690 KB`（进程 PSS `+27.95 MiB`）；`SVGA-Next` 复用遮罩位图后 Native 堆为 `19,743 → 21,412 KB`（进程 PSS `+3.45 MiB`）。
4. **`Castle.svga` 降采样估算（`0.1.2` 基线记录）**：在 `168×168`（`64dp`）小组件场景中，经 `setFrameSize(168, 168)` 降采样后的资源估算字节均为 `3,606,255 B`（约 `3.44 MiB`），相比全尺寸 `480×270` 的 `5,137,855 B`（约 `4.90 MiB`）下降约 `29.8%`。后续版本为避免多尺寸碎片与重复音频负载，`SvgaLoader` / `SvgaRequest` 收敛为按 `SvgaSource` 单一全分辨率实体共享；需显式降采样时可直接使用 `SVGAParser.setFrameSize`。

Java 堆和 PSS 为共享进程快照，不能单独从单次差值推断精确驻留占用。`onDraw` 只计 CPU 记录时间，不含 GPU 与合成耗时；`LIST` 场景的绘制 FPS 为 6 个并发 View 的合计值。实测系统为 API 37，单机 debug 短测不代表发布版或其他机型。

原始数据（`0.1.2`）：
- [Castle NORMAL](2026-11-26-pixel8-castle.json)
- [Castle LIST](2026-11-26-pixel8-castle-list.json)
- [Castle DOWNSAMPLE_WIDGET](2026-11-26-pixel8-castle-downsample.json)
- [Castle FULLSCREEN](2026-11-26-pixel8-castle-fullscreen.json)
- [matteRect NORMAL](2026-11-26-pixel8-matte.json)
- [heartbeat 正序](2026-11-26-pixel8-heartbeat.json)
- [heartbeat 反序](2026-11-26-pixel8-heartbeat-reverse.json)

## 历史基线记录（`0.1.0`，2026-11-19）

`0.1.0` 早期基准文件归档于：[城堡 (`0.1.0`)](2026-11-19-pixel8-castle.json)、[心跳 (`0.1.0`)](2026-11-19-pixel8-heartbeat.json)。其中 `heartbeat-preliminary.json` 为早期诊断采样，未去除逐轮 UI 刷新干扰，不用于结论对比。测量方法与复现方式见 [测量说明](../PERFORMANCE.md)。

页面截图：[完整截图](pixel8-performance-castle.png)。本表数据均直接提取自仓库原始 JSON。
