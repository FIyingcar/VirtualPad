# A9摇杆 (VirtualPad)

安卓端《狂野飙车9》(Asphalt 9) 虚拟手柄：触摸悬浮控件 → 注入系统级 Xbox 360 手柄设备，让游戏获得**线性转向**与完整手柄按键。

![界面](screenshots/main.png)

## 原理

```
悬浮层 OverlayService（每控件一个独立窗口）
        │  TCP 127.0.0.1:47832 + token 握手
        ▼
Injector（App 侧客户端，队列 + 写线程）
        │
        ▼
PadServer（app_process 独立进程，root/shell 身份）
        │  写 /dev/uhid，UHID_CREATE2 + UHID_INPUT2
        ▼
系统输入子系统 → 游戏看到一只 Xbox 360 Controller (VID 045E PID 028E)
```

- PadServer 通过 Shizuku（或其兼容实现，如 Stellar）以 shell/root 身份拉起，纯 Java 实现，无 NDK。
- HID 报告描述符为完整 Xbox 360 手柄：15 个按钮 + 左摇杆 (ABS_X/Y) + 右摇杆 (RX/RY)。
- 虚拟手柄只在游戏位于前台时创建，退出即销毁。

## 功能

- 悬浮控件：转向摇杆、漂移（刹车板）、氮气（气瓶）、表情（笑脸，按住变迷你右摇杆）
- 每个控件可调大小、透明度、位置；转向摇杆带**可编辑转向曲线**（控制点拖拽 + 死区 + 线性/柔和/激进/S 形预设）
- 眼睛按钮一键显隐所有控件（位置可在布局页调整；游戏内只可点击）
- 只在《狂野飙车9》前台且横屏时显示；布局页横屏时进入编辑模式
- 保活：前台服务 + JobScheduler + PadServer 内置看门狗（应用进程被系统清理后自动拉回，悬浮手柄自动恢复）

## 权限说明

| 需求 | 说明 |
|---|---|
| 悬浮窗权限 | 显示悬浮控件 |
| 使用情况访问 | 判断游戏是否在前台 |
| Shizuku 授权 | 拉起 PadServer 访问 /dev/uhid |

应用本身不需要 root；`/dev/uhid` 需要 shell 或 root 身份访问，因此经由 Shizuku（或 Stellar 等兼容实现）拉起核心服务。部分机型的 SELinux 策略不允许 shell 访问 `/dev/uhid`（本机实测如此），此时 Shizuku 需以 root 模式运行。

## 构建

免 Gradle，需要 JDK 17+、Android SDK（build-tools 35 / platform 35）、Python 3：

```bash
bash build.sh
```

产物为 `VirtualPad.apk`。签名密钥 `vpad.jks` 不入库，首次构建自动生成。

## 兼容性

- Android 8.0 (API 26) 及以上；Android 14+ 使用 `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`
- 已在 OPPO PKD130 / Android 15 (ColorOS, SukiSU root) 实测
- 悬浮控件基于 `TYPE_APPLICATION_OVERLAY`，跟随系统主题无关（自绘无彩色样式）

## 目录结构

```
src/com/whale/vpad/
  MainActivity.java      主界面：状态卡、自动启动、权限引导
  OverlayService.java    悬浮层服务：显隐条件、控件窗口管理、编辑模式
  PadViews.java          自绘控件：摇杆/气瓶/刹车板/笑脸/眼睛按钮
  SettingsActivity.java  横屏布局编辑页（拖拽定位、滑条调参、转向曲线）
  CurveView.java         转向曲线编辑器
  Prefs.java             参数存取（SharedPreferences）
  Injector.java          TCP 客户端，队列 + 写线程
  Core.java              经 Shizuku newProcess 拉起 PadServer
  PadServer.java         核心服务：/dev/uhid 虚拟手柄 + 看门狗
  KeepAliveJobService.java 保活 Job
```

## 已知限制

- 部分厂商后台清理较凶（实测 OPPO 会杀前台服务），已做自动恢复；建议在系统设置中允许自启动
- 游戏包名写死为 `com.aligames.kuang.kybc.tap`（国服狂野飙车9），国际服需改 `OverlayService.GAME_PKG`
- 表情键按住变摇杆输出的右摇杆在游戏内的具体用途以游戏版本为准

## 许可

仅供学习交流使用。《狂野飙车9》及相关商标归 Gameloft 所有。
