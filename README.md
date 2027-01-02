# A9摇杆 (VirtualPad)

安卓端《狂野飙车9》(Asphalt 9) 虚拟手柄：屏幕上的悬浮触控控件 → 注入系统级 Xbox 360 手柄设备，
让游戏获得**线性转向**与完整手柄按键。

![界面](screenshots/main.png)

## 原理

```
悬浮层 OverlayService（每个控件一个独立小窗）
  └─ PadEngine：读原始触点帧 → 算每个控件状态 → 输出手柄事件
        │  TCP 127.0.0.1:47832（握手带协议版本 v3 前缀的 token）
        ▼
PadLink（App 侧唯一连接：连接/重连 · 命令队列 · 触点帧分发）
        ▼
PadServer（root/shell 独立进程，app_process，纯 Java 无 NDK）
        │  /dev/uhid：UHID_CREATE2 建手柄 + UHID_INPUT2 写 13 字节报告
        ▼
系统输入子系统 → 游戏看到一只 Xbox 360 Controller (VID 045E / PID 028E)
```

设计要点：

- **每控件一个小窗**：控件之外的屏幕没有任何窗口遮挡，游戏自己的按钮照常原生触控。
- **原始触点驱动**：核心读物理触摸屏 evdev，把每帧触点推给 App；手指可从任意空白处**滑到控件上即触发**（悬停触发），
  摇杆拖出边缘只钳制在满偏、不归零。控件窗口本身只负责画。
- **手势语义**：摇杆=进入后跟手；漂移/氮气=进入按下、滑出释放；表情=点按切表情（右摇杆脉冲 110ms）/长按 420ms 发 Y；
  眼睛=短按（<500ms）切换显隐。
- **窗口类型**：优先无障碍悬浮窗（`TYPE_ACCESSIBILITY_OVERLAY`，开无障碍时用）；没开无障碍回落到普通悬浮窗
  （`TYPE_APPLICATION_OVERLAY`，需要悬浮窗权限）。无障碍悬浮窗不需要悬浮窗权限。
- **坐标方向**：物理面板 → 屏幕的方向编号固定（本机 `touch_hyp=0`），不再运行时自动校准
  （历史上自动投票两次把方向投错，导致整片控件错位断触）。
- **健壮性**：
  - 核心重复拉起安全：新实例先探测端口上已有实例，健康就安静退出；不健康才杀旧重建。
  - 手柄写失败由看门狗（3s）原地重建设备，不重启进程；应用进程被系统清掉时核心用 `am` 把服务拉起来。
  - 悬浮层 400ms 巡检 + 连续 2 次一致的防抖才建/撤窗；屏幕旋转、息屏、切后台、切编辑页都会自动收起。
  - 引擎在专用触摸线程运行；撤窗时 `kill()` 置死亡标志并放开所有按键，迟到的触摸帧一律丢弃。
  - 核心链路连接断开 1.2s 自动重连；离开游戏 25 秒后才销毁手柄（避免瞬时切焦点反复拆建）。
- **配置键名与 v2.x 完全一致**：升级后已调好的位置/大小/透明度/曲线自动继承。
  握手 token 带 `v3:` 前缀，新 App 会拒绝与仍在跑的旧核心（旧协议）握手，从而自动替换掉旧核心进程。

## 功能

- 悬浮控件：转向摇杆、漂移（刹车板）、氮气（气瓶）、表情（笑脸）、眼睛（显隐切换）
- 每个控件可调大小、透明度、位置；转向摇杆带可编辑转向曲线（5 个控制点 + 死区 + 5 个预设）
- 眼睛一键隐藏/显示除自己外的全部控件
- 只在《狂野飙车9》前台、横屏、虚拟手柄就绪、不在布局页时显示
- 布局页（横屏沉浸）：直接拖控件改位置、轻点选中、顶部可拖面板、导出/导入布局 JSON（剪贴板）、重置

## 权限说明

| 需求 | 说明 |
|---|---|
| 悬浮窗权限 | 显示普通悬浮控件（开了无障碍悬浮层时不需要） |
| 使用情况访问 | 判断游戏是否在前台 |
| Shizuku 授权 | 拉起 PadServer 访问 /dev/uhid |
| 无障碍服务（可选，推荐） | 让控件窗口用无障碍悬浮窗（不占悬浮窗权限、不被系统当成第三方小窗）；可用 root 自动开启 |

### 开机自启 / 免手动启动（root）

有 root 的机型把 `scripts/vpad_autostart.sh` 放到 `/data/adb/service.d/`（权限 755），开机后会：

1. 应用进程不在就拉起 `OverlayService`
2. 保持无障碍服务启用
3. 保持 whale_tidal 等调度模块白名单里包含本应用

应用本身不需要 root；`/dev/uhid` 需要 shell 或 root 身份，因此经 Shizuku（或 Stellar 等兼容实现）拉起核心。
部分机型 SELinux 不允许 shell 访问 `/dev/uhid`（本机实测如此），此时 Shizuku 需以 root 模式运行。

## 构建

免 Gradle，需要 JDK 17+、Android SDK（build-tools 35 / platform 35）、Python 3：

```bash
bash build.sh
```

产物为 `VirtualPad.apk`。签名密钥 `vpad.jks` 不入库，首次构建自动生成。

## 兼容性

- Android 8.0 (API 26) 及以上；Android 14+ 用 `FOREGROUND_SERVICE_TYPE_SPECIAL_USE`
- 已在 OPPO PKD130 / Android 15 (ColorOS, SukiSU root) 实测

## 目录结构

```
src/com/whale/vpad/
  Control.java          控件常量：id / 类型 / HID 按钮位
  Curve.java            转向曲线求值 + 规整（纯函数）
  Prefs.java            配置唯一读写口（SharedPreferences，键名兼容 v2.x）
  PadLink.java          App 侧唯一连接（TCP 客户端：队列/写线程/重连/触点帧分发）
  PadServer.java        核心进程：UHID 手柄 + evdev 触摸监听 + 看门狗
  PadEngine.java        输入引擎：触点帧 → 控件状态 → 手柄事件（悬停触发/饱和/表情/眼睛）
  ControlView.java      单控件小窗视图
  Icons.java            控件图标绘制（摇杆/气瓶/刹车/笑脸/眼睛/选中框）
  OverlayService.java   悬浮层服务：显示条件、控件窗口、核心生命周期
  VpadA11yService.java  无障碍服务：只提供无障碍悬浮窗的窗口会话
  Core.java             Shizuku/su 拉起 PadServer；root 命令 / 自动开无障碍
  MainActivity.java     主界面：组件状态卡 + 布局/保活入口
  SettingsActivity.java 布局编辑页
  CurveView.java        转向曲线编辑器
  Ui.java               配色与圆角背景工具
  BootReceiver.java     开机自启
scripts/vpad_autostart.sh root 开机自启守护脚本（放 /data/adb/service.d/）
```

## 已知限制

- 部分厂商后台清理较凶（实测 OPPO 会杀前台服务），已做自动恢复；建议允许自启动
- 游戏包名在 `OverlayService.GAME_PKGS`（国服 `com.aligames.kuang.kybc.tap` + 国际服 `com.gameloft.android.ANMP.GloftA9HM`）
- 表情键按 A9 官方手柄映射：点按 = 右摇杆拨动切换表情，长按 = Y 键触发表情（Y = bit4，右摇杆 = AXIS_RX/RY）
- 游戏赛前界面本身有约 1 分钟周期的雾气/光照循环，画面周期变亮属游戏自身效果，与悬浮层无关

## 许可

仅供学习交流使用。《狂野飙车9》及相关商标归 Gameloft 所有。
