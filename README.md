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
- 虚拟手柄在游戏前台时创建；离开后给 25 秒宽限期再销毁，避免切通知/弹窗/瞬时焦点变化导致手柄反复拆建。
- 核心重复拉起安全：新实例先探测端口上的旧实例，健康则安静退出，不再误杀重建；看门狗对写失败的设备原地重建。
- 悬浮控件为「每个控件一个独立小窗」：控件之外的屏幕区域没有任何窗口遮挡，**游戏自己的按钮触摸原生直达**（不再依赖全屏悬浮窗 + 触摸转发/注入；虚拟触摸屏设备已废弃——实测 Android 15 不把未关联显示器的 EXTERNAL 触摸设备路由给应用）。
- 控件小窗用**无障碍悬浮窗**（`TYPE_ACCESSIBILITY_OVERLAY`，随应用的 `VpadA11yService` 提供）：ColorOS 的 Osense 小窗场景（`FloatWindowComplexScene`）只把普通悬浮窗 `TYPE_APPLICATION_OVERLAY` 计为第三方小窗，并据此切换显示面板画质特性（日志中 `OplusDisplayFeatureUIR: mFloatWindowApps [..]` + UAH rule 206 状态变化），实测会让游戏画面整体泛白；无障碍悬浮窗不触发该场景。无障碍未开启时回落到普通悬浮窗，应用与 root 开机脚本都会尽量自动保持无障碍开启。
- 控件输入由核心直接读取**物理触摸屏 evdev 原始事件流**驱动（`PadServer` 监听 touchpanel，经 TCP 推给应用）：因此手指可从屏幕任意空白处滑到控件上触发（悬停触发），不受小窗边界限制。

## 功能

- 悬浮控件：转向摇杆、漂移（刹车板）、氮气（气瓶）、表情（笑脸：点按切换表情 / 长按触发表情）
- 每个控件（含眼睛按钮）可调大小、透明度、位置；转向摇杆带**可编辑转向曲线**（控制点拖拽 + 死区 + 线性/柔和/激进/S 形预设）
- 眼睛按钮一键显隐除自己外的所有控件
- 只在《狂野飙车9》前台、横屏且虚拟手柄就绪时显示；核心断线时悬浮层自动隐藏，游戏回到原生触控
- 保活：前台服务 + JobScheduler + PadServer 内置看门狗（应用进程被系统清理后自动拉回；虚拟设备异常时原地重建）

## 权限说明

| 需求 | 说明 |
|---|---|
| 悬浮窗权限 | 显示悬浮控件 |
| 使用情况访问 | 判断游戏是否在前台 |
| Shizuku 授权 | 拉起 PadServer 访问 /dev/uhid |
| 无障碍服务（可选，推荐） | 让控件窗口使用无障碍悬浮窗，避免 ColorOS 把控件当第三方小窗导致游戏画面泛白；可用 root 自动开启 |

### 开机自启 / 免手动启动（root）

有 root 的机型把 `scripts/vpad_autostart.sh` 放到 `/data/adb/service.d/`（权限 755），开机后会：

1. 应用进程不在就拉起 `OverlayService`（开机后不用手动点一下）
2. 保持无障碍服务启用
3. 保持 whale_tidal 等调度模块的白名单里包含本应用（否则会被定时清理、控件一闪一闪）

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
- 悬浮控件优先使用无障碍悬浮窗（`TYPE_ACCESSIBILITY_OVERLAY`），未开启无障碍时回落到 `TYPE_APPLICATION_OVERLAY`（此时 ColorOS 上游戏画面可能泛白）

## 目录结构

```
src/com/whale/vpad/
  MainActivity.java      主界面：状态卡、自动启动、权限引导
  OverlayService.java    悬浮层服务：显隐条件、控件窗口管理、编辑模式
  PadViews.java          自绘控件：摇杆/气瓶/刹车板/笑脸/眼睛按钮
  PadOverlayView.java    布局页编辑层（控件视图挂进设置页窗口内）
  PadKeyView.java        游戏内单个控件的独立小窗视图（每控件一个小窗）
  PadTouchController.java 控件输入大脑：原始触摸流 → 悬停触发 / 摇杆饱和 / 表情点按长按 / 眼睛显隐
  VpadA11yService.java   无障碍服务：仅提供无障碍悬浮窗的窗口会话
  SettingsActivity.java  横屏布局编辑页（拖拽定位、滑条调参、转向曲线）
  CurveView.java         转向曲线编辑器
  Prefs.java             参数存取（SharedPreferences）
  Injector.java          TCP 客户端，队列 + 写线程
  Core.java              经 Shizuku newProcess 拉起 PadServer；root 命令/自动开启无障碍
  PadServer.java         核心服务：/dev/uhid 虚拟手柄 + 物理触摸屏监听 + 看门狗
  KeepAliveJobService.java 保活 Job
scripts/vpad_autostart.sh root 开机自启守护脚本（放 /data/adb/service.d/）
```

## 已知限制

- 部分厂商后台清理较凶（实测 OPPO 会杀前台服务），已做自动恢复；建议在系统设置中允许自启动
- 游戏包名在 `OverlayService.GAME_PKGS`（国服 `com.aligames.kuang.kybc.tap` + 国际服 `com.gameloft.android.ANMP.GloftA9HM`）
- 表情键按 A9 官方手柄映射实现：点按 = 右摇杆拨动切换表情，长按 = Y 键触发表情（HID 实测 Y = bit4、右摇杆 = AXIS_RX/RY）

## 许可

仅供学习交流使用。《狂野飙车9》及相关商标归 Gameloft 所有。
