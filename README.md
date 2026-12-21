# bili-clean-patch

BiliClean 为 Android 版哔哩哔哩提供界面广告过滤、社区片段跳过和可选播放手势，独立于 PiliPlus。**0.5.8 适配官方 9.22.0（9220300，ARM64）**。[下载安装包与校验文件](https://github.com/LumiaBlack51/bili-clean-patch/releases/tag/v0.5.8) · [兼容性对照与测试记录](docs/host-9.22.0.md)

**0.5.8** 从竖屏流点全屏时，默认进入当前视频的详情页全屏。在「设置 → 去广告与空降助手」关闭「竖屏流全屏时进入详情页」，即可在原播放器横屏。缩小相邻视频预加载范围，保留通知封面修复。长时间使用仍可能闪退。[操作说明与小米实测](docs/story-fullscreen-058.md)

**0.5.7** 恢复在竖屏流内直接横屏，点「全屏观看」不再自动跳到详情页。播放通知复用当前会话的封面信息，减少暂停和恢复时重复打开的位图文件描述符。[发布说明与小米实测](docs/release-0.5.7.md)

**0.5.6** 从竖屏流请求横屏时，优先打开当前视频的普通详情页并自动全屏。竖屏仍可上下滑动。此改动用于避开独立竖屏播放器内的横屏暂停问题。[使用说明与模拟器测试](docs/release-0.5.6.md)

**0.5.5** 取消两项延迟的 WebView 预热，降低竖屏流转横屏后长暂停期间的资源开销。小米 13 Pro 上的对照测试显示改善迹象，仍有原生闪退风险。[发布说明与测试结果](docs/release-0.5.5.md)

**0.5.4** 增加本地音频广告识别、绿色进度条标记和拖动回看，扩展短剧引流过滤。取消启动时的小程序预热，降低竖屏播放时的资源开销。[发布说明与暂停测试](docs/release-0.5.4.md)

**0.5.3** 修复从搜索进入普通视频详情页后，播放中双击画面暂停导致的闪退。保留暂停广告过滤和原有手势设置。[修复与验证记录](docs/manual-and-pause-ads.md)

**0.5.2** 默认开启[短剧引流推荐过滤](docs/short-drama.md)，只过滤首页和竖屏推荐，保留主动点开的内容。也包含 0.5.1 的[播放中断处理](docs/playback-interruptions.md)，在页面暂停或耳机断开时暂缓空降检查。此前的原生闪退仍在排查。

从项目同签名旧版可直接覆盖更新。保留原有过滤、手势、空降分类、选源及更新偏好。补丁功能无需登录或大会员，平台内容权限不变。实验版本，线上广告和不同设备尚未全面覆盖。

0.4.0 新增的三个默认开启开关是隐藏首页横幅、屏蔽创作推广、隐藏会员购，见 [功能与验证说明](docs/content-filters.md)。手势、播放到结束和自动更新说明见 [原生播放器功能](docs/playback-controls.md)；此前播完关闭修复和真机更新结果见 [0.4.1 记录](docs/release-0.4.1.md)。加密签名备份保留在 [0.1.0 发布页](https://github.com/LumiaBlack51/bili-clean-patch/releases/tag/v0.1.0-avd-preview)。

0.4.0 同时包含此前本地 0.3.1 的首页播放器迁移手势修复和新版共用定时关闭菜单，见 [修复与验证说明](docs/playback-handoff-fix.md)。

**0.4.2** 新增可选的「屏蔽小火箭 / 付费推广」，默认开启，覆盖首页和竖屏流中的商业徽标、自然流商业视频及有效图片推广标记，包括 `is_ad=false` 的推广视频。识别规则、BV 核对及验证边界见 [功能记录](docs/paid-promotions.md)。

**0.4.3** 新增默认开启、可独立关闭的「屏蔽竖屏课程」，过滤竖屏流中的所有课程、免费和试听片段；另新增「屏蔽指定课程」，按已核对的课程、课时和 AV 编号过滤两门指定课程及试听推荐，覆盖首页和竖屏推荐。同时新增「屏蔽未解锁充电专属」，只过滤竖屏中的未解锁充电专属，保留已解锁内容。手机小火箭漏屏蔽的安装版本排查和验证记录见 [指定课程说明](docs/selected-courses.md)。

**0.4.4** 修复从桌面返回应用时偶现开屏广告的缓存遗漏：拦截旧版开屏的素材选择与页面创建，以及 KSplash 的素材选择、热启动准备和共用热启动回调中的开屏分支。跟随「过滤界面广告」开关；关闭时保留原逻辑。已通过缓存对照测试、广告与内容过滤回归和 OPPO 真机覆盖更新/返回测试；完整安装包、manifest 和 SHA-256 校验文件见上方发布页。见 [验证记录](docs/test-record.md#044-后台返回开屏缓存修复2026-10-02)。

**0.4.5** 将双击快进/后退的底部提示替换为播放器左右侧半透明弧面、方向箭头和累计秒数动画，同方向连续双击显示 10、20、30、40 秒；每次有效跳转增加一次短促系统触感。沿用默认关闭的「YouTube 风格手势」开关，尊重系统触感设置。最终 APK 通过 AVD 67 项播放器检查、25 项开屏回归，以及小米 13 Pro / Android 16 的横竖屏双向跳转、累计动画和系统触感验证，详见 [测试记录](docs/test-record.md#045-双击跳转动画与触感2026-10-05)。

## 当前实现

**一加 Ace 6 独立竖屏暂停仍有闪退风险。** 本版保留原生竖屏流，增加[分集充电引流过滤](docs/short-drama.md)。小米 13 Pro 的测试结果不能代表所有机型，原生栈损坏的根因仍未确认。

0.5.4 新增[本地广告识别](docs/local-sponsor.md)。仅在社区明确无标记且赞助分类允许自动跳过时，后台分析低码率音轨。保留原播放器界面，在原进度条上用绿色标出本地识别的赞助区间。手动拖入后允许回看该段。功能默认开启，可单独关闭，会额外使用流量和电量。本次发布包在 [SM8550](docs/ssn-sm8550.md) 上可用高通 NPU 编码，其他芯片使用 CPU。

**0.4.9** 新增空降主备源和手动选源，原地址仍可手动选择。无需登录或大会员，沿用原有分类、手势和过滤偏好。仍基于 9.12.0。见 [选源说明与播放复查](docs/airborne-sources.md)。

**0.4.7** 为主动打开的竖屏视频增加页面内放行：按进入参数中的 AV/BV 编号保留该视频，即使命中推广、小火箭、购物袋、课程或未解锁充电规则；后续滑动推荐仍正常过滤，退出播放页面后撤销放行。无需新增开关，也不会改变宿主的解锁权限。实现与 AVD 验证见 [说明](docs/manual-story-entry.md)。

同时包含此前本地 **0.4.6** 的默认开启、可独立关闭的「屏蔽购物袋视频」，过滤竖屏推荐中的购物袋入口视频，包括正常内容附带购物袋的情况；普通文字链接和游戏等其他入口不触发此规则。识别范围与验证方法见 [说明](docs/shopping-bag.md)。

- 固定 BiliRoamingX GPL-3.0 源码提交，使用 ReVanced 静态补丁和现有设置入口。
- 可选 YouTube 风格左右双击跳转 10 秒，附带累计秒数动画和系统触感、单击中间播放控制；原生定时菜单支持播放到当前视频结束；通过本仓库 GitHub Release 自动检查更新。
- 设置页展示去广告、空降助手和提示开关，以及 11 类片段的独立行为选择：总是跳过、跳过一次、手动跳过、仅显示、禁用；不查询账号等级或大会员状态。
- 独立推荐流和 JSON 广告过滤，按 9.22.0 实际模型适配开屏；复用部分视频页面过滤。尚未证明覆盖所有界面广告。
- 独立空降策略引擎、只读社区接口客户端、BV/CID/时长校验；详情页分类标签、横竖屏及收起进度条的彩色区间、片段列表、手动按钮和原生播放器 seek。全片标签与精彩时刻不自动跳过，静音区间支持手动跳过，不自动静音。
- 9.22.0 暂停广告请求与预载解析入口过滤，跟随“过滤界面广告”开关；已适配入口的验证与线上广告覆盖边界见下方专项记录。
- 片段详情入口跟随原生播放控件显示与收起，正常观看不再常驻遮挡；手动跳过按钮仍在对应时段独立出现。
- 网络请求不携带账号 cookie，不写入社区数据库。HTTP 404/空列表、请求错误、播放器异常分别处理。

## 构建

PowerShell 7.4+、JDK 17、Git、Android SDK（API 35、Build Tools 35.0.0、NDK 28.2.13676358、CMake 3.22.1）。本项目将上游的 Java 11 补丁编译目标更新到 17，运行 CLI 也需要 JDK 17。依赖源包括 Google、Maven Central、JitPack。

```powershell
./scripts/fetch-original.ps1
./scripts/test.ps1
./scripts/build.ps1
```

下载脚本固定官方 9.22.0 构建 32338896，校验整个 APK 的 SHA-256。也可将相同哈希的原包放到 `local/official-9.22.0.apk`。构建时优先使用 `ANDROID_HOME`，其次 `ANDROID_SDK_ROOT`，否则使用 Windows 默认 SDK 目录；脚本检查 SDK 组件并生成未入库的 `upstream/local.properties`。首次下载 CLI 需要 GitHub CLI（`gh`）。

`prepare.ps1` 核验上游提交并覆盖本项目源文件；重复运行不会重复插入设置和 hook。上游依赖 `kofua.app.revanced:revanced-patcher:19.3.1` 的 GitHub Packages 地址实测匿名 HTTP 401；本项目改从公开 CLI v4.6.0.2 的 fat JAR 引用引擎（该 CLI 源码声明 19.3.1.2），已通过完整构建和静态补丁试验。

构建脚本限制两个 worker，结束后退出 Gradle daemon。在 16 GB 主机上应先构建，再启动 AVD；同时运行两者曾导致内存压力和原版 ANR。Dobby 的 Android 日志头文件已移到文件作用域以兼容 NDK 28。

准备好本地签名密钥后，使用以下命令生成 9.22.0 候选包。

```text
./scripts/patch-experimental.ps1
```

脚本核验 CLI 和宿主 SHA-256，检查每个补丁的执行结果和最终包的 94 个原生库，使用 `local/avd-test.keystore` 生成测试签名。不得用手机备份的已改包 APK 替代原版输入。本次交付使用同一测试签名保持更新连续性；新建密钥会导致同包名无法覆盖更新。

通用 CPU 构建产物为 `local/BiliClean-0.5.8-ssn16-bilibili-9.22.0-arm64.apk`。GitHub 发布包另外包含 SM8550 加速资源，详见[打包说明](docs/ssn-sm8550.md)。`candidate-9.22.0.apk` 只供对照诊断，请勿安装。

## 验证和交付

- [真机分类设置核对与观看提示收起](docs/phone-and-quiet-overlay.md)：新版 APK、SHA-256 校验文件与 manifest 见上方 0.2.2 发布页。
- [0.2.1 手动按钮、1047 期回归与暂停广告验证](docs/manual-and-pause-ads.md)。
- [0.2.0 空降助手分类、设置与 AVD 验收（2026-09-24）](docs/airborne-categories.md)。
- [调查和方案](docs/investigation.md)
- [交付 APK 的实际测试与支持边界](docs/candidate-9.md)
- [历次测试记录](docs/test-record.md)
- [推荐流适配与误删修正](docs/feed-investigation.md)
- [真实宿主模型的受控测试](docs/host-model-tests.md)
- [重签名运行兼容及对照证据](docs/native-compat.md)
- [手机安装与回滚方案](docs/install-rollback.md)
- `evidence/` 保存公开片段接口的实际返回。

`local/`、`upstream/`、APK、密钥文件均忽略。`scripts/backup-signing-key.ps1` 生成 AES-256-GCM 加密的 BKS 签名备份，并验证解密一致性。可单独上传 `local/signing-key.encrypted.json`；恢复密钥 `local/signing-recovery-key.bin` 保留本地并另外保管，不与加密文件一起上传。恢复方法：

```powershell
./scripts/restore-signing-key.ps1 -BackupPath ./signing-key.encrypted.json -RecoveryKeyPath ./signing-recovery-key.bin -OutputKeystore ./local/avd-test.keystore
```

恢复脚本拒绝覆盖已有密钥。重新构建前应恢复同一签名密钥，否则 CLI 会生成另一把密钥，Android 无法将其作为原测试包的更新。当前证书是测试用途，不是官方签名。没有导出手机的账号数据库、cookie 或令牌；APK 本身不包含这些账号数据。

本项目代码按 GPL-3.0 提供；上游代码许可见 LICENSE。PiliPlus 仅用于研究空降接口约定，没有修改或转换其客户端代码。
