# BiliClean 0.5.2 在竖屏视频页冻结并退回首页

2026-12-19，手机本地时间 UTC+8。用户回忆当时正常观看视频，可能正准备切到下一条，明确没有连续频繁操作。没有可靠的必现步骤。期望播放和页面交互正常，实际发生冻结，旧进程退出后系统重新启动首页。

## 环境与版本核验

- 一加 PLQ110，Android 16 / API 36，SM8750，arm64-v8a。包名 `tv.danmaku.bili`，宿主 9.22.0，versionCode 9220300，targetSdk 35。
- 设备安装包最近更新时间为 12 月 19 日 01:09:44。通过 USB ADB 回读唯一的 base.apk，SHA-256 为 `13e43e7c8e54870f4e1e80e5e68bf508b49be4cab714f564e31d58254ecd13b0`，与[仓库 0.5.2 构建记录](../../short-drama.md)一致。未重装、清数据或切换补丁设置。
- 故障页面为 `com.bilibili.video.story.StoryVideoActivity`。进程 PID 16816，报错线程 TID 17637，主线程 TID 16816。以下间隔相对本次 libc 报错，单位为毫秒。

## 时间线

| 时间 | 相对时间 | 已观察到的事件 |
| --- | ---: | --- |
| 13:14:14.490 | −151808 | 启动进程 16816 |
| 13:14:22.417 | −143881 | StoryVideoActivity 进入前台 |
| 13:16:38.413 | −7885 | 音轨 pause |
| 13:16:38.426 / .435 | −7872 / −7863 | 释放音频焦点后再次申请 |
| 13:16:38.527 / .528 | −7771 / −7770 | 音轨 flush 和 start |
| 13:16:38.546 | −7752 | 最近一条 codec 统计为 OMX.qcom.video.decoder.hevc，1280×720 |
| 13:16:46.298 | 0 | libc 报告 stack corruption detected (-fstack-protector) |
| 13:16:48.582 | +2284 | AudioFlinger 记录 AT::remove |
| 13:16:52.337 / .352 | +6039 / +6054 | DropBox 的 ANR 时间与 events 的 am_anr 时间。触摸 MOVE 等待 5000 ms |
| 13:16:57.613 | +11315 | am_proc_died，音频焦点持有者死亡 |
| 13:16:57.616 | +11318 | AudioFlinger 记录 removeTrack_l |
| 13:16:57.622 | +11324 | ApplicationExitInfo 记录 SIGNALED，status=3（SIGQUIT） |
| 13:16:57.623 | +11325 | Story 页面因原进程死亡而关闭，未保存状态 |
| 13:16:57.644 | +11346 | 系统启动 PID 21377 |
| 13:16:58.065 | +11767 | MainActivityV2 恢复 |

## 同一设备的历史对照

12 月 18 日和 19 日的崩溃缓冲区按应用 UID 共匹配到 5 个不同 PID 的栈保护报错。12 月 18 日的 4 条均早于本次 0.5.2 安装时间，不能合计为 0.5.2 的故障次数。仅下面两条能与保留的 Story ANR 配对。其余三条只有报错或部分音频证据，无法确认页面。

| 日期 | 栈保护报错 | PID / TID | ANR 报告时间 | 间隔 | 超时事件 | 采样线程数 |
| --- | --- | --- | --- | ---: | --- | ---: |
| 12-18 | 10:31:34.043 | 9646 / 10840 | 10:31:41.644 | 7601 ms | KeyEvent DOWN | 393 |
| 12-19 | 13:16:46.298 | 16816 / 17637 | 13:16:52.337 | 6039 ms | MotionEvent MOVE | 433 |

两份 DropBox 外层报告均显示 PID 0、Foreground No，内部诊断段则显示 Foreground Yes。PID 采用内部 dumping pid、等待通道和同一时间的崩溃记录交叉匹配。本次还由 am_anr、am_proc_died 和 exit-info 复核。两次线程采样均只留下 ptrace_stop 等待状态，读取 tombstoned 响应超时，重试时进程已不存在。该状态不能说明冻结前哪个函数在执行。栈损坏报错、输入超时和退出先后发生，无法凭时间关系判定是哪个库或补丁引起的。

[此前播放中断排查](../../playback-interruptions.md)记录了另一台设备的原生回溯，不能套用到本机。仓库脚本在本次报错前后 30 秒内提取到 24 条音轨事件，未匹配到 A2DP 路由变化。音轨事件不等同于用户操作，AT::remove 也不能当作耳机断开。12 月 18 日 10:31 的报错前约 5 秒有全机 A2DP 事件。记录有留存窗口，不能据此确定两次音频输出状态或因果关系。

## 证据与读取边界

| 文件 | 说明 |
| --- | --- |
| [process.txt](process.txt) | 5 条同 UID 的崩溃记录，12 月 19 日的页面生命周期、进程、CPU、退出信息和通知时间。当天报错在汇总和时间线中各出现一次 |
| [anr-1219.txt](anr-1219.txt) | 本次系统 ANR 的应用段、压力统计、等待通道和采集失败信息 |
| [anr-1218.txt](anr-1218.txt) | 前一天同页面事件的同类证据 |
| [audio-timeline.json](audio-timeline.json) | [仓库脚本](../../../scripts/capture-audio-timeline.py)通过 USB ADB 生成的原始结果，时间为 UTC+8，偏移相对各次报错 |
| [audio-resources.txt](audio-resources.txt) | AudioService 音频焦点、AudioFlinger 音轨事件和 MediaResourceManager 资源占用 |
| [media-metrics.txt](media-metrics.txt) | 本次进程启动至首页重启期间与该包关联的音轨、焦点、解码和 DRM 统计，保留原始数值，节选字段 |

初次通过无线 ADB 读取事件，随后通过 USB ADB 复核。两者为同一手机。USB 会话仍为 shell，run-as 返回 package not debuggable。应用私有日志、厂商私有崩溃目录、原始 /data/anr 文件和 procexitstore 压缩文件无法直接读取。系统 DropBox 可导出上述 ANR 片段。可见的 /data/tombstones 没有同期记录，main 和 system 事发时段已经滚动覆盖，应用外部 diagnose 目录的最新网络诊断早于故障。未获得服务端报告。

公开材料只包括应用相关字段和必要的系统统计。已省略手机序列号、网络地址、账号和内容标识、输入坐标、通知正文、蓝牙设备信息、对象地址、DRM 数据块及其他应用的明细。时间、进程号、线程号和本机音轨编号用于交叉核对。

## 建议开发团队复核

1. 按报错时刻、版本、机型、Story 页面及线程信息查找同一构建的应用内崩溃报告或服务端原生回溯。请分别核对栈保护报错与最终 SIGQUIT 的来源。
2. 优先覆盖自然播放和单次切换视频，分别记录播放器切换、页面生命周期、音频焦点及补丁回调。对照同一宿主原版与 0.5.2，记录每次实际开关状态。当前没有对照实验可以归因。
