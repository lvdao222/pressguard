# PressGuard 急按守护

PressGuard 是一个面向 **已 root Android 设备** 的紧急求助模块：短时间内连续按电源键，自动开始录音；继续连按到设定次数后，自动进入系统紧急拨号并拨打报警号码。

项目以 Magisk / KernelSU / APatch 模块形式安装，主要面向 Android 13，代码尽量使用 AOSP 公共接口，不绑定某一个厂商。已在小米 / MIUI 设备上针对后台启动、紧急拨号和麦克风权限做过兼容处理，但不同 ROM 的拨号界面仍有差异，**不能保证所有机型都能自动完成拨号**。

> 这是紧急求助工具，不是隐蔽监控软件。录音、自动拨号都可能受当地法律限制；安装和使用前请确认你有权这样做。真实报警测试必须事先取得相关方同意。

## 功能

- 在 `RECORD_WINDOW_SEC`（默认 5 秒）内连按电源键 `RECORD_AFTER`（默认 5）次：开始录音
- 在 `ALARM_WINDOW_SEC`（默认 20 秒）内连按电源键 `ALARM_AFTER`（默认 20）次：亮屏、倒计时，然后自动拨打 `ALARM_NUMBER`（默认 110）
- 长按电源键达到 `LONG_PRESS_MS`（默认 1500 ms）不计入连按次数，也不会清空已有计数
- 报警倒计时期间按音量减：取消本次拨号，并结束本次录音
- 录音中按音量减：停止并保存录音
- 录音时通知栏显示常驻通知，可直接点“停止录音”
- 录音与拨号流程默认不播放提示音；报警时可自动开免提
- 录音只采集环境音（麦克风），**不是通话录音**
- 录音文件不会自动删除，默认保存到 `/sdcard/PressGuard/`

## 安全默认值

首次安装默认 `SAFE_TEST=1`：

- 会完整执行亮屏、打开系统紧急拨号盘、输入报警号码
- **绝不会点击拨号按钮**
- 适合先验证设备兼容性

确认设备能正常打开拨号盘后，把 `/data/adb/pressguard/config.conf` 里的 `SAFE_TEST` 改成 `0`，再重启守护进程，才会真正拨出。

```sh
su -c 'sed -i "s/^SAFE_TEST=.*/SAFE_TEST=0/" /data/adb/pressguard/config.conf'
su -c 'sh /data/adb/modules/pressguard/action.sh restart'
```

`action.sh test-alarm-safe` 还会写入一个 10 分钟有效的运行时安全标记，因此即使配置已经是 `SAFE_TEST=0`，该测试也不会真的拨号。

## 工作原理

模块由两部分组成：

| 组件 | 路径 | 作用 |
| --- | --- | --- |
| root 守护进程 | `bin/classes.dex` | 读取 `/dev/input/event*` 电源键事件、计数、倒计时、打开紧急拨号盘、UI 自动化 |
| 辅助 APK | `app/PressGuard.apk` | 申请麦克风权限、运行前台录音服务、显示通知栏“停止录音”按钮、在 MIUI 拒绝 shell 后台启动界面时作为跳板 |

辅助 APK 由 `service.sh` 在开机后自动安装并授权，不需要手动打开。若辅助 APK 安装或启动失败，root 会退回自己的录音子进程，保证录音不丢，但**这条兜底路径没有通知栏按钮**，只能按音量减停止。

root 守护进程使用独立子进程执行兜底录音，避免某些 MTK / MIUI 设备在初始化麦克风时崩溃，连带杀掉电源键监听。

## 安装

1. 从 Releases 下载 `pressguard.zip`
2. 在 Magisk、KernelSU 或 APatch 中刷入
3. 重启设备
4. 用 root 执行状态检查：

> 从旧名 `PowerGuard` 升级：直接刷入新包并重启即可。模块会禁用旧模块、迁移旧配置和暂存录音，并把 `/sdcard/PowerGuard/` 中的 WAV 移到 `/sdcard/PressGuard/`。旧辅助 APK 会被自动卸载，避免重复通知和权限。升级后可在模块管理器中手动删除已禁用的旧模块。

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh status'
```

正常输出应包含：

```text
running: pid ...
helper: /data/app/.../base.apk
helper version: 1.3.3
recording: no
```

如果显示 `not running`，查看：

```sh
su -c 'tail -50 /data/adb/pressguard/pressguard.log'
su -c 'tail -50 /data/adb/pressguard/stdout.log'
```

## 配置

配置文件在 `/data/adb/pressguard/config.conf`。修改后重启设备，或执行：

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh restart'
```

完整配置项：

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `RECORD_AFTER` | `5` | 多少次短按开始录音 |
| `ALARM_AFTER` | `20` | 多少次短按触发报警 |
| `RECORD_WINDOW_SEC` | `5` | 录音连按的统计窗口（秒） |
| `ALARM_WINDOW_SEC` | `20` | 报警连按的统计窗口（秒） |
| `LONG_PRESS_MS` | `1500` | 按住超过该毫秒数视为长按，不计入次数 |
| `ALARM_NUMBER` | `110` | 报警号码 |
| `SAFE_TEST` | `1` | `1` = 只打开拨号盘并输入号码，不点拨号；`0` = 真正拨出 |
| `DEBUG` | `0` | `1` = 改拨 `DEBUG_NUMBER`，用于解锁状态下的普通号码测试 |
| `DEBUG_NUMBER` | `10086` | 调试号码示例，可改成自己的测试号码 |
| `CANCEL_SEC` | `8` | 报警前倒计时秒数，期间按音量减可取消 |
| `MAX_RECORD_SEC` | `0` | 单次录音上限（秒）；`0` = 不限，直到手动停止 |
| `SAMPLE_RATE` | `16000` | WAV 采样率，单声道 16-bit PCM |
| `MIN_FREE_MB` | `200` | 剩余空间低于该值时不再开始新录音 |
| `SPEAKER_ON_ALARM` | `1` | 拨出后尝试点击免提按钮 |

注意：

- `DEBUG=1` 时使用普通 `ACTION_CALL`，锁屏状态下会被 Android 拒绝，必须先解锁。
- 普通号码（如 `10086`）不能通过紧急拨号盘拨出，这是系统限制，不是模块故障。
- `SAMPLE_RATE` 会同时传给辅助 APK 和 root 兜底录音；修改后建议重启守护进程。

## 测试命令

以下命令都需要 root。把 `/data/adb/modules/pressguard` 当作模块目录。

### 状态

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh status'
```

显示守护进程、辅助 APK、录音心跳和最近日志。

### 自检

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh selftest'
```

检查输入设备节点、录音链路、紧急拨号 Activity、UI 控件识别结果。首次部署建议先跑这个。

### 测试录音

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh test-record'
```

模拟 5 次短按，不依赖真实按键。它会自动安装/更新辅助 APK、补齐权限、重启守护进程，并输出：

- 守护进程日志
- `/sdcard/PressGuard/` 文件列表
- 辅助 APK 心跳与错误
- root 兜底录音日志

预期：通知栏出现“正在录音”，目录中出现 `REC-*.wav`。

停止录音：

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh test-cancel'
```

也可以按音量减，或点通知栏的“停止录音”。

### 安全测试报警（不会拨号）

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh test-alarm-safe'
```

模拟 20 次短按，走完整报警流程。预期：约 20 秒后亮屏，打开系统紧急拨号盘并显示 `110`，但不会点击拨号。

如果失败，安全标记会保留约 10 分钟。诊断完成后可手动清除：

```sh
su -c 'rm -f /data/adb/pressguard/run/force_safe'
```

### 只打开拨号盘

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh open-dialer'
su -c 'sh /data/adb/modules/pressguard/action.sh probe-dialer'
```

两条命令都只打开紧急拨号盘并输入号码，不会点击拨号。`probe-dialer` 会额外输出界面识别结果，适合排查 MIUI 拨号界面差异。

### 只测试通知与录音

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh test-notify'
```

直接启动辅助 APK 录音 5 秒后停止，不经过 root 守护进程。用于判断“没有通知”是 APK 问题还是守护进程问题。

### 直接录 5 秒

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh test-record-now'
```

不依赖按键和守护进程，直接调用录音前端。

### 诊断

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh diagnose'
```

输出设备信息、配置、守护日志、窗口焦点、锁屏状态、紧急拨号解析结果、辅助 APK 日志和 UI dump。

公开日志前请先删除设备型号、序列号、手机号、坐标等个人信息。

### 重新授权

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh fix-perms'
```

重新授予麦克风、通知、前台服务、后台运行等权限。

### 真实按键测试

锁屏后，在设定窗口内连续短按电源键。每次短按都会让屏幕亮 / 灭，这是系统行为，不影响计数。

不要用真实 110 做测试。先用 `SAFE_TEST=1` 验证链路，再在获得同意的前提下测试真实拨号。

## 录音文件

- 目录：`/sdcard/PressGuard/`
- 格式：WAV，单声道，16-bit PCM
- 命名：`REC-yyyyMMdd-HHmmss.wav`
- 不自动删除，不自动上传

录音先在辅助 APK 私有目录中写入，关闭并修补 WAV 头后再移动到 `/sdcard/PressGuard/`，避免移动正在写入的文件导致空文件。

如果目录为空，按顺序检查：

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh status'
su -c 'tail -20 /data/data/com.pressguard.notifier/files/pressguard-app.log'
su -c 'tail -20 /data/adb/pressguard/root-recorder.log'
```

## 日志

| 日志 | 路径 |
| --- | --- |
| 守护进程 | `/data/adb/pressguard/pressguard.log` |
| 守护进程标准输出 | `/data/adb/pressguard/stdout.log` |
| 辅助 APK | `/data/data/com.pressguard.notifier/files/pressguard-app.log` |
| root 兜底录音 | `/data/adb/pressguard/root-recorder.log` |
| 辅助 APK 安装 | `/data/adb/pressguard/install.log` |

日志超过 2 MB 会轮转为 `pressguard.log.1`。

## 常见问题

**守护进程没有启动**

确认模块已启用并重启过。执行 `action.sh start`，然后看 `stdout.log`。常见原因是模块目录权限或 SELinux 标签异常，重新刷入模块通常可以恢复。

**没有 `/sdcard/PressGuard/` 目录**

模块会在开机完成后创建。若仍不存在，执行一次 `action.sh test-record`，它会主动创建并打印结果。MIUI 上不要在开机早期用 root 手动创建该目录，否则可能留下 root 所有、应用无法写入的目录。

**通知栏看不到录音通知**

先跑 `action.sh test-notify`。若仍看不到：

- 系统设置中允许 PressGuard 通知
- MIUI 中允许“后台弹出界面”、自启动、后台运行
- 执行 `action.sh fix-perms`

如果日志出现 `recording via root fallback (no notification)`，说明辅助 APK 没起来，root 已兜底录音；此时只能按音量减停止。

**安全测试没有跳转**

先执行：

```sh
su -c 'sh /data/adb/modules/pressguard/action.sh probe-dialer'
su -c 'sh /data/adb/modules/pressguard/action.sh diagnose'
```

模块会依次尝试 AOSP 紧急拨号、MIUI 紧急拨号、普通拨号盘，以及辅助 APK 跳板。若全部失败，通常是 ROM 禁止后台启动界面，需要在系统设置中允许 PressGuard 后台弹出界面。

**录音文件是 0 字节或只有几十 KB**

查看 `pressguard-app.log` 和 `root-recorder.log`。常见原因是麦克风权限被回收、麦克风被其他应用占用，或录音刚开始就被停止。执行 `action.sh fix-perms` 后重试。

**真实报警没有拨出**

确认：

1. `SAFE_TEST=0`
2. 屏幕能被唤醒
3. 系统紧急拨号盘允许在锁屏显示
4. 没有开启系统 SOS 的冲突流程
5. `action.sh diagnose` 中 `call state` 相关日志

自动拨号依赖 UI 自动化，不同 ROM 的按钮文案、资源 ID、确认弹窗都可能不同，不能保证 100% 成功。

**会不会自动删除录音？**

不会。卸载模块也不会删除 `/sdcard/PressGuard/`。

**会不会上传录音？**

不会。模块和辅助 APK 没有联网权限，也没有遥测。

## 安全与隐私

- 只监听电源键和音量减的 evdev 事件
- 不读取通讯录、短信、位置或通话内容
- 不申请网络权限，不上传任何数据
- 录音仅保存在本地
- 报警流程通过系统紧急拨号通道打开界面，不破解锁屏密码，也不绕过锁屏安全机制
- root 权限本身风险很高，请只从可信来源安装模块

## 兼容性

- Android 10+（`minSdk 29`），主要验证 Android 13
- Magisk / KernelSU / APatch
- 小米 / MIUI 做了额外兼容，但并非只支持小米
- 需要设备内核暴露标准 `/dev/input/event*` 电源键事件
- 部分 ROM 的紧急拨号界面无法被 `uiautomator` 读取，此时会使用盲打和 `KEYCODE_CALL` 兜底

## 构建

依赖：

- JDK 17+
- Android SDK Platform 33
- Android Build-Tools 33.x（`aapt2`、`d8`、`zipalign`、`apksigner`）
- `zip`、`unzip`

设置 SDK：

```sh
export PRESSGUARD_SDK="$HOME/Android/Sdk"
# 或 export ANDROID_HOME=...
```

构建：

```sh
bash build.sh
bash build-apk.sh
bash package.sh
```

产物：`build/pressguard.zip`。

签名：

- 未设置环境变量时，会在 `build/pressguard.keystore` 生成一个本地调试密钥
- 正式发布请使用自己的密钥，且**不要提交密钥**

```sh
export PRESSGUARD_KEYSTORE=/secure/path/release.keystore
export PRESSGUARD_KEYSTORE_PASS='...'
export PRESSGUARD_KEY_ALIAS='...'
export PRESSGUARD_KEY_PASS='...'
```

构建脚本支持两种 SDK 布局：

- 标准 SDK：`$SDK/platforms/android-33` + `$SDK/build-tools/<version>`
- 扁平平台目录：`$SDK/android.jar`、`$SDK/aapt2`、`$SDK/d8` 等

## 卸载

在 Magisk / KernelSU / APatch 中卸载模块并重启。卸载脚本会停止守护进程、移除辅助 APK 和运行时配置，但保留 `/sdcard/PressGuard/` 中的录音。

## 许可证

MIT，见 `LICENSE`。
