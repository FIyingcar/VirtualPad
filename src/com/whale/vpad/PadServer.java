package com.whale.vpad;

import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 运行在 root（或拥有 /dev/uhid 权限的 shell）环境下的核心服务。
 *
 * 启动方式（由 App 通过 su 拉起，或电脑上 adb 执行）：
 *   CLASSPATH=<apk路径> app_process /system/bin com.whale.vpad.PadServer <appUid> <token> <port>
 *
 * 职责：
 *   1. 打开 /dev/uhid，用 UHID_CREATE2 创建一个 VID=045E PID=028E 的 Xbox 360 手柄；
 *   2. 监听本机 TCP 127.0.0.1:<port>，校验 token 后接收 App 发来的轴/按键状态；
 *   3. 每个状态变化用 UHID_INPUT2 写一份 13 字节的 HID 输入报告。
 *
 * 协议（App -> 服务，TCP 流）：
 *   App 先 writeUTF(token)，服务回 1 字节握手（1=虚拟手柄已就绪，0=失败）；
 *   cmd=1: [1][id:byte 0=左摇杆/1=右摇杆][x:short][y:short]
 *   cmd=2: [2][bit:byte][down:byte]
 *   cmd=3: 停止（释放并退出）
 */
public class PadServer {
    private static final int UHID_CREATE2 = 11;
    private static final int UHID_INPUT2 = 12;
    private static final int REPORT_LEN = 13;

    /** Xbox 360 手柄 HID 报告描述符（97 字节）。 */
    private static final int[] DESC = {
        0x05, 0x01, 0x09, 0x05, 0xA1, 0x01, 0x05, 0x09,
        0x19, 0x01, 0x29, 0x0F, 0x15, 0x00, 0x25, 0x01,
        0x75, 0x01, 0x95, 0x0F, 0x81, 0x02, 0x75, 0x01,
        0x95, 0x01, 0x81, 0x03, 0x05, 0x01, 0x09, 0x39,
        0x15, 0x01, 0x25, 0x08, 0x35, 0x00, 0x46, 0x3B,
        0x01, 0x65, 0x14, 0x75, 0x04, 0x95, 0x01, 0x81,
        0x42, 0x65, 0x00, 0x75, 0x04, 0x95, 0x01, 0x81,
        0x03, 0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09,
        0x33, 0x09, 0x34, 0x16, 0x00, 0x80, 0x26, 0xFF,
        0x7F, 0x75, 0x10, 0x95, 0x04, 0x81, 0x02, 0x09,
        0x32, 0x09, 0x35, 0x15, 0x00, 0x26, 0xFF, 0x00,
        0x75, 0x08, 0x95, 0x02, 0x81, 0x02, 0xC0
    };

    /**
     * 多点触摸屏 HID 描述符（Digitizer/Touch Screen，5 指，Windows 8 式协议 B）。
     * 坐标逻辑范围 0..32767，Android 输入子系统会线性映射到显示区域。
     */
    private static final int[] TOUCH_DESC = buildTouchDesc();

    private static int[] buildTouchDesc() {
        int[] head = {0x05, 0x0D, 0x09, 0x04, (byte) 0xA1, 0x01,
                0x09, 0x54, 0x75, 0x08, (byte) 0x95, 0x01, 0x15, 0x00, 0x25, 0x05, 0x81, 0x02};
        int[] contact = {0x09, 0x22, (byte) 0xA1, 0x02,
                0x09, 0x42, 0x75, 0x01, (byte) 0x95, 0x01, 0x15, 0x00, 0x25, 0x01, 0x81, 0x02,
                0x09, 0x32, 0x81, 0x02,
                0x75, 0x01, (byte) 0x95, 0x06, 0x81, 0x03,
                0x09, 0x51, 0x75, 0x10, (byte) 0x95, 0x01, 0x15, 0x00, 0x26, (byte) 0xFF, 0x7F, 0x81, 0x02,
                // X/Y 在 Generic Desktop 页（0x01 的 0x30/0x31）；Digitizer 页的 0x30/0x31 是笔压，之前写错页导致只出 pressure 没有坐标
                0x05, 0x01,
                0x09, 0x30, 0x26, (byte) 0xFF, 0x7F, 0x81, 0x02,
                0x09, 0x31, 0x26, (byte) 0xFF, 0x7F, 0x81, 0x02,
                0x05, 0x0D,   // 切回 Digitizer 页，下一个 Finger 块继续用
                (byte) 0xC0};
        int[] tail = {0x05, 0x0D, 0x09, 0x55, 0x15, 0x00, 0x26, 0x05, 0x00,
                0x75, 0x08, (byte) 0x95, 0x01, (byte) 0xB1, 0x02, (byte) 0xC0};
        int n = head.length + contact.length * 5 + tail.length;
        int[] r = new int[n];
        int p = 0;
        for (int v : head) r[p++] = v & 0xFF;
        for (int k = 0; k < 5; k++) for (int v : contact) r[p++] = v & 0xFF;
        for (int v : tail) r[p++] = v & 0xFF;
        return r;
    }

    private static volatile FileDescriptor ufd;      // 手柄
    private static volatile FileDescriptor tfd;      // 触摸屏
    private static volatile boolean uhidOk = false;
    private static volatile boolean touchOk = false;

    // ---- 物理触摸屏原始事件流（evdev，app 端用来做悬停触发与控制逻辑） ----
    private static final Object TOUCH_OUT_LOCK = new Object();
    private static volatile DataOutputStream touchOut = null;   // 订阅了原始触摸流的客户端连接
    private static volatile boolean touchStreamOn = false;
    private static volatile int touchMaxX = 0, touchMaxY = 0;
    private static final Object LOCK = new Object();
    private static int buttons = 0;           // 15 个按钮位
    private static final int[] AX = new int[4]; // X, Y, RX, RY：-32767..32767
    // 触摸槽位：[slot] = {x, y, tip}
    private static final int[][] TOUCH = new int[5][3];

    public static void main(String[] args) {
        String token = args.length > 1 ? args[1] : "vpad";
        int port = args.length > 2 ? Integer.parseInt(args[2]) : 47832;

        // 先抢端口：抢到 = 没有活着的旧实例，直接起；抢不到=可能有实例在跑，
        // 先握手探测——健康就安静退出（不拆台），不健康才杀旧重建。
        // 以前每次拉起都无条件 killOld()，把刚建好的手柄连人带设备杀掉重来，
        // 游戏里就是手柄反复断开重连（好一会儿坏一会儿）。
        ServerSocket ss = null;
        for (int attempt = 0; attempt < 5 && ss == null; attempt++) {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 4);
                ss = s;
            } catch (Exception e) {
                if (probeHealthy(port, token)) {
                    log("another healthy instance already serving, exit");
                    return;
                }
                log("stale instance on port " + port + ", killing: " + e);
                killOld();
                try { Thread.sleep(350); } catch (Exception ignored) { /* ignore */ }
            }
        }
        if (ss == null) {
            log("give up: port " + port + " busy");
            System.exit(1);
        }
        uhidCreate();
        startWatchdog();
        startTouchMon();
        log("pad server ready, uhid=" + uhidOk);
        while (true) {
            try {
                final Socket c = ss.accept();
                final String tk = token;
                // 每条连接一个线程：避免正在服务的连接（Injector 长连接）把健康探测堵在 backlog 里
                Thread t = new Thread(new Runnable() {
                    @Override public void run() { handle(c, tk); }
                }, "vpad-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                log("accept error: " + e);
                try { Thread.sleep(200); } catch (Exception ignored) { /* ignore */ }
            }
        }
    }

    /** 探测端口上的已有实例是否健康（能完成 token 握手且手柄已就绪）。 */
    private static boolean probeHealthy(int port, String token) {
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", port), 600);
            s.setTcpNoDelay(true);
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            out.writeUTF(token);
            out.flush();
            int r = s.getInputStream().read();
            try { s.close(); } catch (Exception ignored) { /* ignore */ }
            return r == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    private static volatile boolean clientSeen = false;   // 是否有客户端成功握手过
    private static long bornAt = 0;

    /**
     * 看门狗：本进程独立于应用存活（游戏前台期间常驻）。应用主进程被系统后台清理杀掉时，
     * 用自身权限执行 am 把悬浮层服务重新拉起，悬浮手柄即可自动恢复。
     * 同时兜底自毁：应用已死且从未有客户端连接（游离残留）时退出，避免虚拟手柄常驻系统。
     */
    private static void startWatchdog() {
        bornAt = SystemClock.elapsedRealtime();
        Thread wd = new Thread(new Runnable() {
            @Override public void run() {
                while (true) {
                    try { Thread.sleep(3000); } catch (Exception e) { return; }
                    // 设备自愈：手柄写失败/创建失败时原地重建，不用重启整个进程（游戏不闪断）
                    if (!uhidOk) {
                        closeQuietly(ufd);
                        ufd = createDevice("Xbox 360 Controller", DESC, 0x045e, 0x028e);
                        uhidOk = ufd != null;
                        log("watchdog: gamepad recreate -> " + uhidOk);
                    }
                    boolean alive = appAlive();
                    if (!alive && !clientSeen
                            && SystemClock.elapsedRealtime() - bornAt > 10000) {
                        log("watchdog: app gone and never used, exiting");
                        System.exit(0);
                    }
                    if (alive) continue;
                    try {
                        Process p = Runtime.getRuntime().exec(new String[]{
                                "am", "start-foreground-service", "-n",
                                "com.whale.vpad/.OverlayService"});
                        p.waitFor();
                        log("watchdog: app died, OverlayService relaunched");
                        Thread.sleep(5000);   // 拉起后歇一会，避免连续猛拉
                    } catch (Throwable t) {
                        log("watchdog: " + t);
                    }
                }
            }
        }, "vpad-watchdog");
        wd.setDaemon(true);
        wd.start();
    }

    /** 遍历 /proc 判断应用主进程是否存活（排除本进程——本进程 cmdline 同样含包名）；判断不了时按存活处理。 */
    private static boolean appAlive() {
        int me = android.os.Process.myPid();
        java.io.File[] dirs = new java.io.File("/proc").listFiles();
        if (dirs == null) return true;
        for (java.io.File d : dirs) {
            String n = d.getName();
            boolean num = true;
            for (int i = 0; i < n.length(); i++) {
                char ch = n.charAt(i);
                if (ch < '0' || ch > '9') { num = false; break; }
            }
            if (!num) continue;
            int pid = 0;
            try { pid = Integer.parseInt(n); } catch (Exception e) { continue; }
            if (pid == me) continue;   // 排除自身（cmdline 含 com.whale.vpad.PadServer）
            java.io.BufferedReader r = null;
            try {
                r = new java.io.BufferedReader(new java.io.FileReader(new java.io.File(d, "cmdline")));
                String c = r.readLine();
                if (c != null && c.contains("com.whale.vpad")
                        && !c.contains("app_process") && !c.contains("PadServer")) {
                    return true;
                }
            } catch (Exception ignored) {
                // 无权限读取的进程跳过
            } finally {
                try { if (r != null) r.close(); } catch (Exception ignored) { }
            }
        }
        return false;
    }

    /** 结束旧的同名服务进程，避免两个进程同时占用 /dev/uhid 或端口。 */
    private static void killOld() {
        try {
            String full = PadServer.class.getName();
            String pat = full.substring(0, full.length() - 1) + "[r]";
            String me = String.valueOf(android.os.Process.myPid());
            String cmd = "for p in $(pgrep -f '" + pat + "'); do [ \"$p\" != \"" + me + "\" ] && kill -9 $p 2>/dev/null; done; true";
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            p.waitFor();
            Thread.sleep(250);
        } catch (Throwable t) { /* ignore */ }
    }

    private static void uhidCreate() {
        ufd = createDevice("Xbox 360 Controller", DESC, 0x045e, 0x028e);
        uhidOk = ufd != null;
        if (!uhidOk) log("gamepad create failed");
        // 虚拟触摸屏已废弃：实测 Android 15 不把「未关联显示器」的 EXTERNAL 触摸设备路由到应用，
        // 悬浮控件改为每控件一个小窗，控件之外游戏原生触摸直达，不再需要转发
    }

    private static FileDescriptor createDevice(String name, int[] desc, int vid, int pid) {
        try {
            FileDescriptor fd = Os.open("/dev/uhid", OsConstants.O_RDWR, 0);
            byte[] d = new byte[desc.length];
            for (int i = 0; i < desc.length; i++) d[i] = (byte) desc[i];

            ByteBuffer b = ByteBuffer.allocate(4 + 128 + 64 + 64 + 2 + 2 + 16 + d.length)
                    .order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(UHID_CREATE2);
            b.put(name.getBytes());
            b.position(4 + 128);          // phys[64] 留空
            b.position(4 + 128 + 64);     // uniq[64] 留空
            b.position(4 + 128 + 64 + 64);
            b.putShort((short) d.length); // rd_size
            b.putShort((short) 3);        // bus = BUS_USB
            b.putInt(vid);                // vendor
            b.putInt(pid);                // product
            b.putInt(0x0110);             // version
            b.putInt(0);                  // country
            b.put(d);
            Os.write(fd, b.array(), 0, b.position());

            // 内核会向创建者回发 UHID_START/OUTPUT 等事件，必须持续读取，否则队列会满
            final FileDescriptor f = fd;
            Thread rd = new Thread(new Runnable() {
                @Override public void run() {
                    byte[] buf = new byte[4380];
                    try {
                        while (true) {
                            if (Os.read(f, buf, 0, buf.length) < 0) break;
                        }
                    } catch (Exception e) { /* 设备被销毁时退出 */ }
                }
            }, "uhid-read-" + name);
            rd.setDaemon(true);
            rd.start();
            return fd;
        } catch (Throwable t) {
            log("uhid create failed (" + name + "): " + t);
            return null;
        }
    }

    private static void send() {
        FileDescriptor fd = ufd;
        if (fd == null || !uhidOk) return;
        synchronized (LOCK) {
            try {
                ByteBuffer b = ByteBuffer.allocate(4 + 2 + REPORT_LEN).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(UHID_INPUT2);
                b.putShort((short) REPORT_LEN);
                b.putShort((short) (buttons & 0x7FFF)); // 15 个按钮
                b.put((byte) 0);                        // hat 置中
                for (int i = 0; i < 4; i++) b.putShort((short) AX[i]);
                b.put((byte) 0);                        // LT
                b.put((byte) 0);                        // RT
                Os.write(fd, b.array(), 0, b.position());
            } catch (Exception e) {
                uhidOk = false;
                log("gamepad report fail: " + e);
            }
        }
    }

    private static void resetInput() {
        synchronized (LOCK) {
            buttons = 0;
            for (int i = 0; i < 4; i++) AX[i] = 0;
            for (int[] t : TOUCH) t[2] = 0;   // 触摸全部抬起
        }
        sendTouchReport();
    }

    /** 构造并发送多点触摸 HID 报告（协议 B：count + 每指 tip/inrange/id/x/y）。 */
    private static void sendTouchReport() {
        FileDescriptor fd = tfd;
        if (fd == null || !touchOk) return;
        synchronized (LOCK) {
            try {
                int count = 0;
                for (int[] t : TOUCH) if (t[2] != 0) count++;
                ByteBuffer b = ByteBuffer.allocate(1 + 5 * 7).order(ByteOrder.LITTLE_ENDIAN);
                b.put((byte) count);
                for (int i = 0; i < 5; i++) {
                    int tip = TOUCH[i][2] != 0 ? 0x03 : 0x00;   // tip | in-range
                    b.put((byte) tip);
                    b.putShort((short) (i + 1));                // contact id（槽位固定）
                    b.putShort((short) TOUCH[i][0]);
                    b.putShort((short) TOUCH[i][1]);
                }
                // uhid 事件 = [type u32][size u16][data ...]，之前漏了 4 字节 type 头，
                // 内核把长度字段当成事件类型 → 恒返回 ENOTSUP，触摸转发从未生效
                ByteBuffer w = ByteBuffer.allocate(4 + 2 + b.position()).order(ByteOrder.LITTLE_ENDIAN);
                w.putInt(UHID_INPUT2);
                w.putShort((short) b.position());
                w.put(b.array(), 0, b.position());
                Os.write(fd, w.array(), 0, w.position());
            } catch (Exception e) {
                touchOk = false;
                log("touch report fail: " + e);
            }
        }
    }

    private static void handle(Socket c, String token) {
        boolean authed = false;
        DataOutputStream out = null;
        try {
            c.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(c.getInputStream());
            out = new DataOutputStream(c.getOutputStream());
            String tk = in.readUTF();
            if (!token.equals(tk)) {
                return;
            }
            out.writeByte(uhidOk ? 1 : 0);
            out.flush();
            authed = true;
            clientSeen = true;
            while (true) {
                int cmd = in.read();
                if (cmd < 0) break;
                if (cmd == 1) {
                    int id = in.read();
                    int x = in.readShort();
                    int y = in.readShort();
                    synchronized (LOCK) {
                        if (id == 0) {
                            AX[0] = x;
                            AX[1] = y;
                        } else {
                            AX[2] = x;
                            AX[3] = y;
                        }
                    }
                    send();
                } else if (cmd == 2) {
                    int bit = in.read();
                    int down = in.read();
                    synchronized (LOCK) {
                        if (down != 0) buttons |= (1 << bit);
                        else buttons &= ~(1 << bit);
                    }
                    send();
                } else if (cmd == 3) {
                    resetInput();
                    send();
                    System.exit(0);
                } else if (cmd == 4) {
                    // 全量复位（不退出）：控件窗口被移除/重建时 App 会发，防止按住状态残留
                    resetInput();
                    send();
                } else if (cmd == 5) {
                    // 触摸转发：[5][action][pid][x:short][y:short]，x/y ∈ 0..32767
                    int action = in.read();
                    int pid = in.read();
                    int x = in.readShort() & 0xFFFF;
                    int y = in.readShort() & 0xFFFF;
                    if (pid >= 0 && pid < 5) {
                        synchronized (LOCK) {
                            TOUCH[pid][0] = x;
                            TOUCH[pid][1] = y;
                            TOUCH[pid][2] = action == 2 ? 0 : 1;
                        }
                        sendTouchReport();
                    }
                } else if (cmd == 7) {
                    // 订阅/退订物理触摸屏原始触摸流
                    int on = in.read();
                    if (on != 0) {
                        synchronized (TOUCH_OUT_LOCK) { touchOut = out; }
                        touchStreamOn = true;
                    } else {
                        touchStreamOn = false;
                        synchronized (TOUCH_OUT_LOCK) { if (touchOut == out) touchOut = null; }
                    }
                } else {
                    // 未知指令，忽略
                }
            }
        } catch (Exception e) {
            log("client error: " + e);
        } finally {
            if (authed) {
                resetInput();
                send();
            }
            synchronized (TOUCH_OUT_LOCK) {
                if (touchOut == out) touchOut = null;
            }
            try { c.close(); } catch (Exception e) { /* ignore */ }
        }
    }

    // ------------------------------------------------------------ 物理触摸屏原始事件流（evdev）

    private static void startTouchMon() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { touchMonLoop(); } catch (Throwable e) { log("touchmon: " + e); }
            }
        }, "vpad-touch");
        t.setDaemon(true);
        t.start();
    }

    private static void touchMonLoop() {
        String node = null;
        int maxX = 0, maxY = 0;
        for (String c : findTouchCandidates()) {
            int[] r = probeAbsRange(c);
            if (r != null) { node = c; maxX = r[0]; maxY = r[1]; break; }
        }
        if (node == null) { log("touchmon: no touchscreen found"); return; }
        touchMaxX = maxX;
        touchMaxY = maxY;
        log("touchmon: listening " + node + " x[0.." + maxX + "] y[0.." + maxY + "]");

        FileDescriptor fd;
        try { fd = Os.open(node, OsConstants.O_RDONLY, 0); }
        catch (Throwable e) { log("touchmon open fail: " + e); return; }

        boolean[] active = new boolean[10];
        int[] sx = new int[10];
        int[] sy = new int[10];
        int cur = 0;
        boolean lastAny = false;
        byte[] buf = new byte[24 * 64];
        int fill = 0;
        try {
            while (true) {
                int n = Os.read(fd, buf, fill, buf.length - fill);
                if (n <= 0) break;
                fill += n;
                int recs = fill / 24;
                for (int r = 0; r < recs; r++) {
                    int o = r * 24;
                    int type = (buf[o + 16] & 0xff) | ((buf[o + 17] & 0xff) << 8);
                    int code = (buf[o + 18] & 0xff) | ((buf[o + 19] & 0xff) << 8);
                    int val = (buf[o + 20] & 0xff) | ((buf[o + 21] & 0xff) << 8)
                            | ((buf[o + 22] & 0xff) << 16) | ((buf[o + 23] & 0xff) << 24);
                    if (type == 3) {                       // EV_ABS
                        if (code == 0x2f) {                // ABS_MT_SLOT
                            cur = val;
                            if (cur < 0 || cur > 9) cur = 0;
                        } else if (code == 0x39) {         // ABS_MT_TRACKING_ID
                            active[cur] = (val >= 0);
                        } else if (code == 0x35) {         // ABS_MT_POSITION_X
                            sx[cur] = val;
                        } else if (code == 0x36) {         // ABS_MT_POSITION_Y
                            sy[cur] = val;
                        }
                    } else if (type == 0 && code == 0) {   // SYN_REPORT
                        boolean any = false;
                        for (int i = 0; i < 10; i++) if (active[i]) { any = true; break; }
                        if (any || lastAny) {
                            pushFingers(active, sx, sy);
                            lastAny = any;
                        }
                    }
                }
                int used = recs * 24;
                int rem = fill - used;
                if (rem > 0) System.arraycopy(buf, used, buf, 0, rem);
                fill = rem;
            }
        } catch (Throwable e) {
            log("touchmon read end: " + e);
        }
        try { Os.close(fd); } catch (Throwable ignored) { }
    }

    private static void pushFingers(boolean[] active, int[] sx, int[] sy) {
        if (!touchStreamOn) return;
        if (touchMaxX <= 0 || touchMaxY <= 0) return;
        int cnt = 0;
        for (int i = 0; i < 10; i++) if (active[i]) cnt++;
        byte[] pkt = new byte[3 + cnt * 5];
        pkt[0] = 6;
        pkt[1] = (byte) (cnt >> 8);
        pkt[2] = (byte) (cnt & 0xff);
        int p = 3;
        for (int i = 0; i < 10; i++) {
            if (!active[i]) continue;
            int x = Math.max(0, Math.min(touchMaxX, sx[i]));
            int y = Math.max(0, Math.min(touchMaxY, sy[i]));
            int nx = (int) ((long) x * 32767 / touchMaxX);
            int ny = (int) ((long) y * 32767 / touchMaxY);
            pkt[p++] = (byte) i;
            pkt[p++] = (byte) (nx >> 8);
            pkt[p++] = (byte) nx;
            pkt[p++] = (byte) (ny >> 8);
            pkt[p++] = (byte) ny;
        }
        synchronized (TOUCH_OUT_LOCK) {
            DataOutputStream out = touchOut;
            if (out == null) return;
            try {
                out.write(pkt);
                out.flush();
            } catch (Exception e) {
                if (touchOut == out) touchOut = null;
            }
        }
    }

    private static String[] findTouchCandidates() {
        java.util.List<String> list = new java.util.ArrayList<>();
        try {
            String all = new String(readFile(new java.io.File("/proc/bus/input/devices")), "UTF-8");
            String[] blocks = all.split("\\n\\s*\\n");
            for (String blk : blocks) {
                String name = "";
                String handlers = "";
                for (String line : blk.split("\n")) {
                    if (line.startsWith("N: Name=")) name = line.substring(8).trim();
                    else if (line.startsWith("H: Handlers=")) handlers = line.substring(12).trim();
                }
                if (name.isEmpty()) continue;
                String low = name.toLowerCase();
                if (low.contains("xbox") || low.contains("virtual") || low.contains("kpd")) continue;
                if (!(low.contains("touch") || low.contains("panel") || low.contains("tp") || low.contains("ts"))) continue;
                for (String p : handlers.split("\\s+")) {
                    if (p.startsWith("event")) { list.add("/dev/input/" + p); break; }
                }
            }
        } catch (Throwable ignored) { }
        if (list.isEmpty()) {
            java.io.File[] files = new java.io.File("/dev/input").listFiles();
            if (files != null) {
                java.util.Arrays.sort(files);
                for (java.io.File f : files) {
                    if (f.getName().startsWith("event")) list.add(f.getAbsolutePath());
                }
            }
        }
        return list.toArray(new String[0]);
    }

    /** 用 getevent -p 读某节点的 ABS_MT_POSITION_X/Y 最大值；不是多点触摸屏返回 null。 */
    private static int[] probeAbsRange(String node) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{
                    "/system/bin/sh", "-c",
                    "timeout 1 /system/bin/getevent -p " + node + " 2>&1"});
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream()));
            int maxX = -1, maxY = -1;
            String line;
            while ((line = r.readLine()) != null) {
                int mx = line.indexOf("max ");
                if (mx < 0) continue;
                String tail = line.substring(mx + 4);
                int end = 0;
                while (end < tail.length() && tail.charAt(end) >= '0' && tail.charAt(end) <= '9') end++;
                if (end == 0) continue;
                int v;
                try { v = Integer.parseInt(tail.substring(0, end)); } catch (Exception e) { continue; }
                if (line.trim().startsWith("0035")) maxX = v;
                else if (line.trim().startsWith("0036")) maxY = v;
            }
            try { r.close(); } catch (Exception ignored) { }
            p.waitFor();
            if (maxX > 0 && maxY > 0) return new int[]{maxX, maxY};
        } catch (Throwable t) { /* ignore */ }
        return null;
    }

    private static byte[] readFile(java.io.File f) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            return b;
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
    }

    private static void closeQuietly(FileDescriptor fd) {
        if (fd == null) return;
        try { Os.close(fd); } catch (Throwable ignored) { /* ignore */ }
    }

    private static void log(String s) {
        try { System.out.println("[PadServer] " + s); } catch (Throwable t) { /* ignore */ }
    }
}
