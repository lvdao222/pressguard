# Contributing

感谢参与 PowerGuard。

## 开发

1. Fork 仓库并创建分支
2. 修改源码
3. 本地构建：

```sh
bash build.sh
bash build-apk.sh
bash package.sh
```

4. 在真实设备上验证（至少 Android 13）

## 测试要求

- **禁止**用真实 110 / 119 / 120 做自动拨号测试
- 使用 `SAFE_TEST=1` 或 `action.sh test-alarm-safe`
- 如需测试真实拨号，使用自己的测试号码，并确保已解锁、已获得同意
- 提交日志前删除设备型号、序列号、手机号、IMEI、坐标、账号等个人信息

## 代码风格

- Java 8 语法，兼容 Android 13
- 不引入第三方运行时依赖
- 不申请网络权限
- 不自动删除用户录音
- 修改配置项时同步更新 `config.conf` 和 `README.md`

## Pull Request

请说明：

- 修改内容
- 测试设备与 Android 版本
- 复现步骤
- 是否影响默认安全行为

涉及拨号、锁屏、权限的改动必须附上 `action.sh diagnose` 的脱敏输出。
