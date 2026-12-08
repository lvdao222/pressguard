# Changelog

## v1.3.3

- 项目更名为 PressGuard（中文名：急按守护），避免与已有模块重名
- 模块 ID 改为 `pressguard`，辅助 APK 包名改为 `com.pressguard.notifier`
- 首次升级自动迁移旧版配置和暂存录音
- 自动禁用旧模块，避免两个守护进程同时计数
- 自动移除旧包名的辅助 APK，避免重复授权和通知
- 录音目录改为 `/sdcard/PressGuard/`，旧目录中的录音会移动到新目录

## v1.3.2

- 辅助 APK 版本提升到 `1.3.2 / 6`，已安装旧测试版的设备会自动升级
- `test-record` / `test-alarm-safe` 开始前先停止旧的辅助 APK 录音
- 修正默认 `DEBUG=0`
- 修正 `SAMPLE_RATE` 只对 root 兜底录音生效的问题
- 修复安全测试标记可能被旧日志误清除
- 构建脚本支持干净仓库直接构建

## v1.3.1

- 修复 MIUI 上辅助 APK 录音失败时连带杀死电源键监听的问题，改用独立子进程兜底录音
- 新增 `EmergencyActivity` 跳板，绕过 MIUI 对 root shell 后台启动界面的限制
- `test-record` 自动安装/更新辅助 APK、补齐权限、重启守护进程，并输出心跳与错误
- `test-alarm-safe` 改为运行时安全标记，不再修改 `config.conf`
- 修复连续执行测试时第二次无反应：测试前重置计数和防重复状态
- 修复 `/sdcard/PressGuard` 创建时机与录音文件移动
- 增强 MIUI 紧急拨号 UI 匹配、盲打、确认弹窗和免提按钮识别
- 修复安全测试标记可能被旧日志误清除的问题
- `SAMPLE_RATE` 现在同时作用于辅助 APK 和 root 兜底录音
- 默认 `DEBUG=0`，避免误拨调试号码
- 构建脚本移除硬编码 SDK 路径，支持标准 Android SDK 和外部签名

## v1.3.0

- 辅助 APK 前台服务录音与通知栏停止按钮
- 电源键连按计数、长按忽略、音量减取消
- 安全测试模式
- Magisk / KernelSU / APatch 模块打包
