# XiaoaiOpt

<img src="docs/icon.png" width="112" alt="XiaoaiOpt 图标">

在 HyperOS 4 的系统导航设置里恢复超级小爱语音输入。双击小白条时，原生扩散光效和电源键光环同时播放。

[下载最新版 APK](https://github.com/PDSB001/XiaoaiOpt/releases/latest)

适配 Redmi K70 Ultra、HyperOS OS4.0.2.0.XNNCNXM、系统桌面 RELEASE-8.01.03.1383、超级小爱 8.4.30.1022（同时兼容 8.01.02.9259 与 8.3.50.9319）。需要支持现代 API 102 和 HyperOS 原生桌面注入的 LSPosed。安装 APK 后启用模块，作用域勾选「系统桌面」`com.miui.home` 和「超级小爱」`com.miui.voiceassist`，然后重启手机。

在「设置 → 桌面 → 系统导航方式 → 双击手势提示线」选择超级小爱语音输入。系统桌面将选项保存到 `Settings.Secure.NavDoubleClick`。模块仅在选中语音输入且小爱收到相应双击请求时跳过小爱键盘。原文字输入选项仍按系统行为弹出键盘。

在支持 PowerWake 的设备上，透明的小白条动效层叠在电源键光环上方，两层都由小爱管理。

1.2.7 及 1.2.8 已逐一比对以下小米系统桌面（`com.miui.home`）的 APK 并加入匹配。除上面列出的实测组合外，其余版本待真机验证。

- `8.01.02`：8602、8607、9209、9226、9239、9248、9258、9259、9261、9263
- `8.01.03`：308、311、330、338、343、1029、1032、1036、1383

1.2.7 及 1.2.8 也比对并适配了以下超级小爱版本。新增组合待真机验证。

| 超级小爱版本 | 适配内容 |
| --- | --- |
| 8.2.82.10722、8.2.90.11316、8.2.100.12415 | 双击进入语音输入 |
| 8.3.40.9022 | 双击进入语音输入，在设备支持时叠加电源键光环 |
| 8.3.50.9319 | 已实测的语音输入与双光效组合 |
| 8.4.30.1022 | 已实测的语音输入与双光效组合（原生全屏底部向上光效与电源键光环同时播放） |
| 8.4.31.1515 | 用户已在搭配系统桌面 8.01.03.1675 的设备上确认双击语音输入与双光效正常 |

1.2.9 新增系统桌面 `8.01.03.1675` 的手势设置布局，并搭配超级小爱 `8.4.31.1515` 完成真机验证。

停用前可在系统页面选择文字输入，再关闭模块并重启。桌面或小爱升级后如果失效，可以用 `adb logcat -d -s NavXiaoAiRestore` 查看加载记录。

## 构建

需要 Windows PowerShell、JDK 17、Android SDK `android-37.0`、Build Tools 37.0.0 和 Zig 0.15.2。

```powershell
./build.ps1 -Sdk 'C:/path/to/Android/Sdk' -Jdk 'C:/path/to/jdk-17' -Zig 'C:/path/to/zig.exe'
```

APK 和本地测试签名密钥默认生成到 `build`。保留本地密钥可用同一签名构建后续版本。

正式发布时，使用稳定的签名密钥构建：

```powershell
./build.ps1 -Sdk 'C:/path/to/Android/Sdk' -Jdk 'C:/path/to/jdk-17' -Zig 'C:/path/to/zig.exe' -Keystore 'C:/path/to/release.p12' -KeyAlias 'your-alias'
```

省略 `-StorePass` 时脚本会安全地提示输入密码。请备份密钥，并在所有更新中使用同一个签名证书。

1.2.4 将 Android 包名改为 `io.github.pdsb001.xiaoaiopt` 以符合 LSPosed 模块仓库要求。Android 将其识别为新应用；从 1.2.3 升级时请先卸载旧版，再安装新版，并在 LSPosed 中重新启用模块和作用域。

手势选项的 Dart 结构参考 [HyperTweak 的选项过滤器](https://github.com/TakeKazeX/HyperTweak/blob/main/app/src/main/cpp/NativeRules/rules/xiaoai_gesture_target.inc)，并在上述桌面 APK 上核对。
