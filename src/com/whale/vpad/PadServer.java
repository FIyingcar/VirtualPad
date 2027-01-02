package com.whale.vpad;

import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * root / shell 侧的独立进程：把 App 的控件操作变成一只 Xbox 360 虚拟手柄。
 *
 * 启动：CLASSPATH=<apk> app_process /system/bin com.whale.vpad.PadServer <appUid> <token> <port>
 *
 * 职责：
 *   1. 在 /dev/uhid 上创建 VID=045E PID=028E 的 Xbox 360 手柄，按 App 指令写 13 字节输入报告；
 *   2. 监听 127.0.0.1:<port>，校验 token 后接收指令，并把物理触摸屏的原始触点流推给 App；
 *   3. 看门狗：手柄设备坏了原地重建（不重启进程）；App 被系统清掉时把它拉起来；
 *      从未被使用过的游离实例（App 早死了）自行退出。
 *
 * 协议（与 PadLink 对应，大端）：
 *   握手 App → 服务：writeUTF(token)；服务 → App：1 字节（1=手柄就绪）
 *   指令 App → 服务：1 AXIS [id][x:i16][y:i16] / 2 BTN [bit][down] / 3 RESET /
 *                    4 STREAM [on] / 5 QUIT
 *   触点帧 服务 → App：0x06 [count:u16] 每指 [slot:u8][u:u16][v:u16]（u/v 归一化 0..32767）
 */
public class PadServer {
    private static final int UHID_CREATE2 = 11;
    private static final int UHID_INPUT2 = 12;
    private static final int REPORT_LEN = 13;

    private static final byte OP_AXIS = 1;
    private static final byte OP_BTN = 2;
    private static final byte OP_RESET = 3;
    private static final byte OP_STREAM = 4;
    private static final byte OP_QUIT = 5;
    private static final int FRAME = 0x06;

    /** Xbox 360 手柄 HID 报告描述符（97 字节：15 按钮 + 4 轴 + 2 扳机 + hat）。 */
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

    private static volatile FileDescriptor ufd;
    private static volatile boolean uhidOk = false;

    /** 手柄状态：15 个按钮位 + X/Y/RX/RY 四轴。 */
    private static final Object LOCK = new Object();
    private static int buttons = 0;
    private static final int[] AX = new int[4];
    private static final ByteBuffer REPORT = ByteBuffer.allocate(4 + 2 + REPORT_LEN).order(ByteOrder.LITTLE_ENDIAN);

    /** 物理触摸屏原始触点流：订阅了就推。 */
    private static final Object OUT_LOCK = new Object();
    private static volatile DataOutputStream touchOut = null;
    private static volatile boolean touchStreamOn = false;
    private static volatile int touchMaxX = 0, touchMaxY = 0;

    private static volatile boolean clientSeen = false;

    public static void main(String[] args) {
        String token = args.length > 1 ? args[1] : "vpad";
        int port = args.length > 2 ? Integer.parseInt(args[2]) : 47832;

        // 先抢端口：抢不到说明可能有同端口实例在跑——先握手探测，健康就安静退出（不拆台），
        // 不健康（死了/假死）才杀掉重建。以前每次拉起都无条件 killOld，把刚建好的手柄连人带设备
        // 杀掉重来，游戏里就是手柄反复断连。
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

        uhidOpen();
        startWatchdog();
        startTouchMonitor();
        log("pad server ready, uhid=" + uhidOk + ", port=" + port);

        while (true) {
            try {
                final Socket c = ss.accept();
                final String tk = token;
                Thread t = new Thread(new Runnable() {
                    @Override public void run() { handle(c, tk); }
                }, "vpad-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                log("accept: " + e);
                try { Thread.sleep(200); } catch (Exception ignored) { /* ignore */ }
            }
        }
    }

    // ------------------------------------------------------------ 连接处理

    private static void handle(Socket c, String token) {
        boolean authed = false;
        DataOutputStream out = null;
        try {
            c.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(c.getInputStream());
            out = new DataOutputStream(c.getOutputStream());
            if (!token.equals(in.readUTF())) return;
            out.writeByte(uhidOk ? 1 : 0);
            out.flush();
            authed = true;
            clientSeen = true;

            while (true) {
                int cmd = in.read();
                if (cmd < 0) break;
                if (cmd == OP_AXIS) {
                    int id = in.read();
                    int x = in.readShort();
                    int y = in.readShort();
                    synchronized (LOCK) {
                        if (id == 0) { AX[0] = x; AX[1] = y; }
                        else { AX[2] = x; AX[3] = y; }
                    }
                    sendReport();
                } else if (cmd == OP_BTN) {
                    int bit = in.read() & 0x0f;
                    int down = in.read();
                    synchronized (LOCK) {
                        if (down != 0) buttons |= (1 << bit);
                        else buttons &= ~(1 << bit);
                    }
                    sendReport();
                } else if (cmd == OP_RESET) {
                    resetInput();
                } else if (cmd == OP_STREAM) {
                    int on = in.read();
                    if (on != 0) {
                        synchronized (OUT_LOCK) { touchOut = out; }
                        touchStreamOn = true;
                    } else {
                        touchStreamOn = false;
                        synchronized (OUT_LOCK) { if (touchOut == out) touchOut = null; }
                    }
                } else if (cmd == OP_QUIT) {
                    resetInput();
                    System.exit(0);
                }
                // 未知指令忽略
            }
        } catch (Exception e) {
            log("client: " + e);
        } finally {
            if (authed) resetInput();
            synchronized (OUT_LOCK) { if (touchOut == out) touchOut = null; }
            try { c.close(); } catch (Exception ignored) { /* ignore */ }
        }
    }

    // ------------------------------------------------------------ 手柄

    private static void uhidOpen() {
        ufd = createDevice("Xbox 360 Controller", DESC, 0x045e, 0x028e);
        uhidOk = ufd != null;
        if (!uhidOk) log("gamepad create failed");
    }

    private static FileDescriptor createDevice(String name, int[] desc, int vid, int pid) {
        try {
            FileDescriptor fd = Os.open("/dev/uhid", OsConstants.O_RDWR, 0);
            byte[] d = new byte[desc.length];
            for (int i = 0; i < desc.length; i++) d[i] = (byte) desc[i];

            // struct uhid_event + create2 数据：type(4) name(128) phys(64) uniq(64)
            // rd_size(2) bus(2) vendor(4) product(4) version(4) country(4) rd_data(rd_size)
            ByteBuffer b = ByteBuffer.allocate(4 + 128 + 64 + 64 + 2 + 2 + 16 + d.length)
                    .order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(UHID_CREATE2);
            b.put(name.getBytes());
            b.position(4 + 128);
            b.position(4 + 128 + 64);
            b.position(4 + 128 + 64 + 64);
            b.putShort((short) d.length);
            b.putShort((short) 3);          // bus = BUS_USB
            b.putInt(vid);
            b.putInt(pid);
            b.putInt(0x0110);               // version
            b.putInt(0);                    // country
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
                    } catch (Exception ignored) { /* 设备被销毁时退出 */ }
                }
            }, "uhid-read");
            rd.setDaemon(true);
            rd.start();
            return fd;
        } catch (Throwable t) {
            log("uhid create failed (" + name + "): " + t);
            return null;
        }
    }

    /** 写一份 13 字节输入报告（按钮 u16 + hat u8 + X/Y/RX/RY + LT + RT）。 */
    private static void sendReport() {
        FileDescriptor fd = ufd;
        if (fd == null || !uhidOk) return;
        synchronized (LOCK) {
            try {
                REPORT.clear();
                REPORT.putInt(UHID_INPUT2);
                REPORT.putShort((short) REPORT_LEN);
                REPORT.putShort((short) (buttons & 0x7FFF));
                REPORT.put((byte) 0);               // hat 居中
                for (int i = 0; i < 4; i++) REPORT.putShort((short) AX[i]);
                REPORT.put((byte) 0);               // LT
                REPORT.put((byte) 0);               // RT
                Os.write(fd, REPORT.array(), 0, REPORT.position());
            } catch (Exception e) {
                uhidOk = false;
                log("report fail: " + e);
            }
        }
    }

    private static void resetInput() {
        synchronized (LOCK) {
            buttons = 0;
            for (int i = 0; i < 4; i++) AX[i] = 0;
        }
        sendReport();
    }

    // ------------------------------------------------------------ 看门狗

    private static void startWatchdog() {
        final long bornAt = SystemClock.elapsedRealtime();
        Thread wd = new Thread(new Runnable() {
            @Override public void run() {
                while (true) {
                    try { Thread.sleep(3000); } catch (Exception e) { return; }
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
            int pid;
            try { pid = Integer.parseInt(n); } catch (Exception e) { continue; }
            if (pid == me) continue;
            java.io.BufferedReader r = null;
            try {
                r = new java.io.BufferedReader(new java.io.FileReader(new java.io.File(d, "cmdline")));
                String c = r.readLine();
                if (c != null && c.contains("com.whale.vpad")
                        && !c.contains("app_process") && !c.contains("PadServer")) {
                    return true;
                }
            } catch (Exception ignored) {
                // 无权限读的进程跳过
            } finally {
                try { if (r != null) r.close(); } catch (Exception ignored) { }
            }
        }
        return false;
    }

    /** 结束旧实例，避免两个进程同时占端口或抢 /dev/uhid。 */
    private static void killOld() {
        try {
            String full = PadServer.class.getName();
            String pat = full.substring(0, full.length() - 1) + "[r]";
            String me = String.valueOf(android.os.Process.myPid());
            String cmd = "for p in $(pgrep -f '" + pat + "'); do [ \"$p\" != \"" + me + "\" ] && kill -9 $p 2>/dev/null; done; true";
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            p.waitFor();
            Thread.sleep(250);
        } catch (Throwable ignored) { /* ignore */ }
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

    // ------------------------------------------------------------ 物理触摸屏原始触点流（evdev）

    private static void startTouchMonitor() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { touchMonitorLoop(); } catch (Throwable e) { log("touchmon: " + e); }
            }
        }, "vpad-touchmon");
        t.setDaemon(true);
        t.start();
    }

    private static void touchMonitorLoop() {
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
        try {
            fd = Os.open(node, OsConstants.O_RDONLY, 0);
        } catch (Throwable e) {
            log("touchmon open fail: " + e);
            return;
        }

        // 协议 B：ABS_MT_SLOT 选槽，TRACKING_ID >= 0 表示该槽有手指
        boolean[] active = new boolean[10];
        int[] sx = new int[10];
        int[] sy = new int[10];
        int slot = 0;
        boolean lastAny = false;
        byte[] buf = new byte[24 * 64];
        int fill = 0;
        try {
            while (true) {
                int n = Os.read(fd, buf, fill, buf.length - fill);
                if (n <= 0) break;
                fill += n;
                int recs = fill / 24;   // struct input_event = 24 字节（64 位内核）
                for (int r = 0; r < recs; r++) {
                    int o = r * 24;
                    int type = (buf[o + 16] & 0xff) | ((buf[o + 17] & 0xff) << 8);
                    int code = (buf[o + 18] & 0xff) | ((buf[o + 19] & 0xff) << 8);
                    int val = (buf[o + 20] & 0xff) | ((buf[o + 21] & 0xff) << 8)
                            | ((buf[o + 22] & 0xff) << 16) | ((buf[o + 23] & 0xff) << 24);
                    if (type == 3) {                    // EV_ABS
                        if (code == 0x2f) {             // ABS_MT_SLOT
                            slot = val;
                            if (slot < 0 || slot > 9) slot = 0;
                        } else if (code == 0x39) {      // ABS_MT_TRACKING_ID
                            active[slot] = (val >= 0);
                        } else if (code == 0x35) {      // ABS_MT_POSITION_X
                            sx[slot] = val;
                        } else if (code == 0x36) {      // ABS_MT_POSITION_Y
                            sy[slot] = val;
                        }
                    } else if (type == 0 && code == 0) { // SYN_REPORT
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
        synchronized (OUT_LOCK) {
            DataOutputStream out = touchOut;
            if (out == null) return;
            try {
                out.writeByte(FRAME);
                out.writeShort(cnt);
                for (int i = 0; i < 10; i++) {
                    if (!active[i]) continue;
                    int x = Math.max(0, Math.min(touchMaxX, sx[i]));
                    int y = Math.max(0, Math.min(touchMaxY, sy[i]));
                    int nx = (int) ((long) x * 32767 / touchMaxX);
                    int ny = (int) ((long) y * 32767 / touchMaxY);
                    out.writeByte(i);
                    out.writeShort(nx);
                    out.writeShort(ny);
                }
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
        } catch (Throwable ignored) { /* ignore */ }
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
        try { Os.close(fd); } catch (Throwable ignored) { }
    }

    private static void log(String s) {
        try { System.out.println("[PadServer] " + s); } catch (Throwable ignored) { }
    }
}
