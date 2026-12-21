# Pixel 8 实测记录

2026-11-26，在 Pixel 8 / API 37 上使用同一个 `0.1.3` debug APK、每负载预热 1 次、5 轮加载采样、3 秒播放窗口及预测试 GC 归一化完成两侧对照测试。双方使用公开共享声音管理器，静音播放，仍保留音频准备。

## `0.1.3` 多场景实测（2026-11-26）

| 素材 / 场景 | 解析目标 (px) | 顺序 | 实现 | 内核解析中位 ms | 重复加载中位 ms | 绘制 / 素材 FPS | onDraw P95 ms | 进程 PSS 变化 |
|---|---|---|---:|---:|---:|---:|---:|---:|
| `Castle.svga` / `NORMAL` | `480×270` | `svga-next → official` | SVGA-Next (`0.1.3`) | 56.28 | **0.133** | 19.98 / 20 | 5.777 | +8.41 MiB |
| `Castle.svga` / `NORMAL` | `480×270` | `svga-next → official` | 官方 SVGAPlayer (`662d0dc`) | 67.75 | 60.557 | 20.00 / 20 | 3.286 | +7.83 MiB |
| `Castle.svga` / `LIST`（6 View） | `480×270` | `svga-next → official` | SVGA-Next (`0.1.3`) | 44.78 | **0.048** | 119.98 / 20（合计） | 1.278 | +8.68 MiB |
| `Castle.svga` / `LIST`（6 View） | `480×270` | `svga-next → official` | 官方 SVGAPlayer (`662d0dc`) | 67.85 | 66.506 | 117.97 / 20（合计） | 1.343 | +8.03 MiB |
| `Castle.svga` / `DOWNSAMPLE_WIDGET` | `168×168`（64dp） | `svga-next → official` | SVGA-Next (`0.1.3`) | 41.53 | **0.166** | 19.66 / 20 | 4.893 | +6.89 MiB |
| `Castle.svga` / `DOWNSAMPLE_WIDGET` | `168×168`（64dp） | `svga-next → official` | 官方 SVGAPlayer (`662d0dc`) | 61.92 | 67.024 | 20.00 / 20 | 4.034 | +6.40 MiB |
| `Castle.svga` / `FULLSCREEN` | `1080×2400` | `svga-next → official` | SVGA-Next (`0.1.3`) | 47.18 | **0.115** | 19.99 / 20 | 3.153 | +8.02 MiB |
| `Castle.svga` / `FULLSCREEN` | `1080×2400` | `svga-next → official` | 官方 SVGAPlayer (`662d0dc`) | 67.80 | 63.745 | 20.00 / 20 | 5.015 | +7.87 MiB |
| `matteRect.svga` / `NORMAL` | `480×270` | `svga-next → official` | SVGA-Next (`0.1.3`) | 20.40 | **0.119** | 30.29 / 30 | 3.379 | **+1.70 MiB** |
| `matteRect.svga` / `NORMAL` | `480×270` | `svga-next → official` | 官方 SVGAPlayer (`662d0dc`) | 24.00 | 21.459 | 29.33 / 30 | 3.074 | **+27.35 MiB** |
| `heartbeat.svga` / `NORMAL` | `480×270` | `svga-next → official` | SVGA-Next（先跑） | 698.36 | **0.124** | 29.98 / 30 | 0.581 | +8.06 MiB |
| `heartbeat.svga` / `NORMAL` | `480×270` | `svga-next → official` | 官方 SVGAPlayer（后跑） | 731.00 | 712.777 | 30.33 / 30 | 0.474 | +2.84 MiB |
| `heartbeat.svga` / `NORMAL` | `480×270` | `official → svga-next` | 官方 SVGAPlayer（先跑） | 673.80 | 710.914 | 29.96 / 30 | 1.493 | +14.58 MiB |
| `heartbeat.svga` / `NORMAL` | `480×270` | `official → svga-next` | SVGA-Next（后跑） | 697.72 | **0.154** | 29.99 / 30 | 1.102 | +2.59 MiB |

### 关键观察与边界

1. **重复加载差距来自内存租约缓存复用**：在所有场景中，`SVGA-Next` 的重复加载中位数均维持在 `0.048 ~ 0.166 ms`（官方为 `21.459 ~ 712.777 ms`），这反映的是 `SvgaLoader` 内存缓存命中并 `fork()` 租约的耗时，而不是冷解析器提速百倍。
2. **`heartbeat.svga` 冷启动顺位偏差验证**：正反序对照证明，进程冷启动后双方解析耗时维持在同一水平（SVGA-Next 先跑 `698.36 ms` / 后跑 `697.72 ms`，官方先跑 `673.80 ms` / 后跑 `731.00 ms`）；一旦命中内存缓存，再次加载可直接跳过解码与 `SoundPool` 重建（`0.124 ~ 0.154 ms` vs 官方 `710.914 ~ 712.777 ms`）。
3. **`matteRect.svga` 遮罩内存对比**：3 秒播放窗口内，官方因 `shareMatteCanvas` 未赋值的历史缺陷每帧重建遮罩位图，进程 PSS 激增 `+27.35 MiB`；`SVGA-Next` 复用遮罩位图后进程 PSS 仅增长 `+1.70 MiB`，表明该场景短时分配压力明显降低，但不能据此证明长期无泄漏。
4. **`Castle.svga` 降采样估算（`0.1.3` 基线记录）**：在 `168×168`（`64dp`）小组件场景中，SVGA-Next 经 `setFrameSize(168, 168)` 后为 `3,184,364 B`（约 3.037 MiB），相比 NORMAL 的 `4,715,964 B`（约 4.497 MiB）下降约 32.5%。官方对应为 3,606,255 B / 5,137,855 B（约 29.8%）。Next 的重复加载缓存仍为 4,715,964 B，未使用小尺寸采样。`0.1.3` 版本已收敛为按 `SvgaSource` 单一全分辨率实体共享，需显式降采样时可直接使用 `SVGAParser.setFrameSize`。

历史 FULLSCREEN 记录仅将屏幕尺寸用于解析，实际 View 位于 360dp 预览区，不是全屏绘制实测；LIST 双方都使用同一已解析实体创建六个 View，不代表滑动或并发首次加载。

Java 堆和 PSS 为共享进程快照，不能单独从单次差值推断精确驻留占用。`onDraw` 只计 CPU 记录时间，不含 GPU 与合成耗时；`LIST` 场景的绘制 FPS 为 6 个并发 View 的合计值。实测系统为 API 37，单机 debug 短测不代表发布版或其他机型。

原始数据（`0.1.3`）：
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
