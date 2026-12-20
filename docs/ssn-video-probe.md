# SponsorSkipperNet 前台视频播放对照

2026-12-19，Android 36.1 x86_64 AVD，4 核、3072 MiB、SwiftShader，独立测试应用。前台用 Android MediaPlayer 解码本地 H.264 + AAC 视频，横屏 TextureView 显示画面。本次不接入宿主播放器，不下载网络音轨，不执行广告跳转，便于单独比较推理负载。

检测组并行运行补丁使用的 SponsorSkipperNet 1.6 JNI、软件 AAC 解码和 ONNX Runtime。工作线程优先级 14，输入为 BV1CsgczHEXF 的 162.56 秒完整音轨。对照组不启动识别线程。两组都在第一帧后等 3 秒再计数。

- 短测每轮 12 秒，结束时取消未完成的识别。真实视频取 [BV1CsgczHEXF](https://www.bilibili.com/video/BV1CsgczHEXF/) 前 26 秒，852×480、30 fps。交替使用的 1920×1080、30 fps 高运动测试片由 FFmpeg testsrc2 生成。
- 完整推理组使用同一 BV 的完整视频。开启后等模型输出并校验广告起止位置，再从相同位置播放同样时长的关闭组。测的是一次完整推理期间的播放表现。
- 视频更新率按 TextureView 获得不同画面时间戳的回调数除以计时长度计算。此指标会受主线程、合成和模拟器负载影响，不能等同于物理显示器刷新率。未使用屏幕录制。
- [逐轮记录](../evidence/ssn-video-frames.csv) 中 on=1 表示开启。wall、pos 是经过时间与播放进度增量，单位毫秒。gap95 和 gapMax 为画面间隔的第 95 百分位与最大值，gap100 是至少 100 毫秒的间隔次数。uiMax 为每 100 毫秒采样的主线程最长间隔，stalls 为播放位置未前进的次数。codecDrop 取播放器报告值。checks 和 cpu 为模型检查点数和工作线程 CPU 毫秒数。completed 仅在完整推理组要求为 1。

## 2026-12-19 结果

每组画面更新率按各轮更新次数之和除以各轮计时总长计算。所有 14 轮均无进度停滞、缓冲事件或解码器报告的丢帧。

| 测试内容 | 每种状态轮数 | 关闭时更新率 | 开启时更新率 | ≥100 ms 间隔（关 / 开） |
|---|---:|---:|---:|---:|
| 480p 实际视频短测 | 4 | 29.38 fps | 26.87 fps | 1 / 8 |
| 1080p 合成压力片短测 | 2 | 29.87 fps | 29.79 fps | 0 / 0 |
| 480p 实际视频，完整识别一次 | 1 | 23.16 fps | 29.18 fps | 10 / 0 |

480p 短测开启时分别为 21.00、30.03、26.47、30.00 fps。有一轮画面更新明显变慢，其余三轮未重复这种幅度的下降。完整推理的一轮用时 28.41 秒，输出命中预期广告，此时反而是关闭组更慢。两组最大画面间隔均约 101 ms，最长主线程采样间隔为关闭 142 ms、开启 154 ms。测试表明有短时画面不流畅的风险，无法把它稳定归因于推理，也无法据此保证 ARM64 真机和 B 站播放器完全不受影响。

## 复测

沿用[音轨测试](local-sponsor.md)的模型、四条音轨和模拟器。将输入文件放在 local/ssn 下，从该目录执行以下命令。original.m4s 是上述 BV 的 AVC 480p 视频流。测试不分发视频和音轨。

```powershell
ffmpeg -i original.m4s -i BV1CsgczHEXF.m4a -t 26 -map 0:v -map 1:a -c copy -movflags +faststart real480.mp4
ffmpeg -i original.m4s -i BV1CsgczHEXF.m4a -map 0:v -map 1:a -c copy -movflags +faststart full480.mp4
ffmpeg -f lavfi -i testsrc2=size=1920x1080:rate=30 -i BV1CsgczHEXF.m4a -t 26 -map 0:v -map 1:a -c:v libx264 -preset veryfast -threads 4 -pix_fmt yuv420p -b:v 4500k -c:a copy -movflags +faststart stress1080.mp4
../../scripts/test-ssn.ps1 -Serial emulator-5564 -Video
../../scripts/test-ssn.ps1 -Serial emulator-5564 -Full
../../scripts/test-ssn.ps1 -Serial emulator-5564 -RepeatReal
```
