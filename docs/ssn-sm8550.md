# 小米 13 Pro 后台广告识别实测

2026-12-19，Android 16，SM8550，BiliClean 0.5.3 开发版，B 站 9.22.0。0.5.4 发布包也附带 SM8550 的预编译模型。下方实测数据来自开发版。

## 为什么通用接口没用上 NPU

手机的 NNAPI 枚举只返回 `nnapi-reference`，类型为 CPU。请求 ONNX Runtime NNAPI 加速时，编码器 799 个节点仍在 CPU，另 4 个分给 NNAPI。分类头 1043 个节点都在 CPU。禁止 CPU 回退后模型无法启动。

改用 [ONNX Runtime 的高通 QNN 执行提供程序](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md)，直接选择 HTP。编码器改为固定 34 秒输入，折叠固定长度掩码，只展开无法对齐 128 元素分块的首个投影层。保留其他 55 个打包权重层。逐窗推理，每次保留 30 秒。末窗使用真实音频补足上下文。音频解码、特征提取和广告分类仍使用 CPU。

- 编译实测 412 个编码器节点全部分配给 QNN。加载预编译上下文时只报告一个 QNN 分区。编码器会话禁止隐式 CPU 回退，校验所有分区后才调用。
- 在固定合成输入上，编码结果与原始 CPU 模型的余弦相似度约 0.999999，单窗编码约 27–30 ms。这个测试不包含音频处理和分类。
- 当前设备的 SoC 型号与 SM8550 不符、视频短于 35 秒、上下文或 NPU 不可用时，工作线程可显式改用单线程 CPU。日志中的 `SSN encoder=QNN-HTP windows=… head=CPU` 表示完成了 NPU 推理。仅看到加载动态库不足以证明使用了 NPU。
- 在这台手机上，首次使用会把约 111 MiB 的模型上下文写入应用的私有目录。专用 APK 约 495 MiB，含通用 CPU 后备模型和高通运行库。模型初始化、下载、解码和推理都在低优先级后台线程。

## 对照社区标记

独立测试工具直接读取四条真实视频的低码率音轨。播放器里的社区优先规则保持开启。耗时包含本地音频解码、特征提取、编码、分类和区间生成，排除网络下载和会话初始化。不同轮次的 CPU 负载和温度会影响耗时。详见[原始计时和标记](../evidence/ssn-sm8550.csv)。

| BV 号 | 时长 | 单线程 CPU | NPU 编码与 CPU 分类 | 预测的赞助区间（秒） |
|---|---:|---:|---:|---|
| BV1CsgczHEXF | 162.6 秒 | 15.69 秒 | 5.01 秒 | 26.71–43.88 |
| BV1UUXhBvEos | 150.6 秒 | 16.16 秒 | 4.72 秒 | 无 |
| BV1DNQUYsEqU | 293.0 秒 | 25.59 秒 | 5.50 秒 | 78.01–121.81 |
| BV19drWB4ELi | 663.4 秒 | 67.01 秒 | 20.45 秒 | 376.48–428.16、640.46–651.29 |

只评价赞助分类。四条音轨合计 1269.60 秒。社区标注 123.488 秒，模型预测 123.480 秒，重合 122.230 秒。按时长计算，精确率 98.99%，召回率 98.98%，准确率 99.80%。最后一条用于检查并修正末窗对齐。这四条属于移植回归样本，不能推断全站效果。

标注来自 wrinkle1146 整理的 [BSB 测试集](https://huggingface.co/datasets/wrinkle1146/BSB-Subtitle-Sponsor-Detector)，按 [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) 共享。CSV 仅保留赞助片段并加入预测、耗时和重合时长。

## 播放器验证

直接打开原应用的播放页，使用 `adb logcat -v monotonic -s BiliClean:I` 对齐视频画面层的 SurfaceFlinger 呈现时间戳。用 `python scripts/ssn-htp/frames.py --serial SERIAL --name playback --seconds 45` 持续采集。按图层区分视频和弹幕，合并去重时间戳，去掉尚未完成的帧。详见[分阶段统计](../evidence/ssn-sm8550-frames.csv)。

- 有标记的 BV1CsgczHEXF 收到一个社区片段，从 27.034 秒跳至 44.300 秒。未触发音轨下载或模型。
- 无标记的 BV1A5Yy67Ee7 在首次安装的测试版本中等待播放稳定后开始下载，13.89 秒后启动识别，11 个窗口耗时 11.01 秒。推理期间和随后等长的对照时段，视频帧间隔中位数都是 33.03 ms，P99 分别为 49.55 ms 和 49.54 ms。两个时段都未出现超过 100 ms 的间隔。开播首秒内出现过 123.93 ms 的间隔，当时还没有开始分析。
- 修订版再次播放 BV1A5Yy67Ee7，后台下载用时 13.89 秒，推理 13.215 秒，日志记录 `SSN encoder=QNN-HTP windows=11 head=CPU`，未预测到赞助片段。推理期间观测到 394 帧，中位间隔 33.01 ms，P99 为 49.53 ms，最大 66.04 ms。结束后的等长时段中位间隔 33.01 ms，P99 为 66.02 ms。开播首秒有四次超过 100 ms，最长 346.90 ms，均在下载前。
- 修订版播放 BV1UUXhBvEos 时收到两个社区标记，未启动模型。BV14YQPYtEbh 的社区结果为空，但播放响应中的音轨及公开备用音轨都返回 HTTP 403，后台任务安静退出，未产生跳转。播放器仍能继续播放。
- 这只反映所测视频和手机当时的状态。下载会消耗流量，开头广告可能早于识别结果。未测长时间发热、耗电或所有视频规格。

## 复测与构建

使用仓库的 Windows 构建环境，先运行 `scripts/build.ps1`。用已授权的同型号测试设备运行 `python scripts/ssn-htp/prepare.py --serial SERIAL`，可加 `--audio` 复测以上四条音轨。准备脚本会校验依赖、转换和输出，若上下文摘要不同则另存待核对。音频文件须预先按 BV 号放在 `local/ssn`。

运行 `scripts/patch-experimental.ps1 -StageOnly` 生成更新的功能代码和资源，然后运行 `scripts/package-ssn-phone.ps1`。打包脚本需要本地已签名的 BiliClean 0.5.3 及配套项目密钥。它核对现有应用库、签名、压缩包完整性和 16 KiB 对齐。当前脚本默认输出 `local/BiliClean-0.5.4-ssn16-SM8550-arm64.apk`。

本轮实测包 SHA-256 为 `d150ad944ee620fa6b5d86057c6320d710e2c74e303460141e6b1c7523d55db5`。手机已安装的 base.apk 与本地文件一致。
