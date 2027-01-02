package com.whale.vpad;

import android.content.Context;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * App 侧与核心服务（PadServer）的唯一连接。
 *
 * 协议（TCP 127.0.0.1:47832，大端）：
 *   握手：App 发 writeUTF(token)；服务回 1 字节（1 = 虚拟手柄已就绪，0 = 失败）。
 *   App → 服务（一字节指令 + 参数）：
 *     1 AXIS   [id][x:i16][y:i16]   id 0 = 转向摇杆，1 = 表情摇杆；-32767..32767
 *     2 BTN    [bit][down]          手柄按钮位（0=A 3=X 4=Y ...）
 *     3 RESET                       全量复位（按键/摇杆全部归位）
 *     4 STREAM [on]                 订阅 / 退订物理触摸屏原始触点流
 *     5 QUIT                        复位并让核心退出
 *   服务 → App（握手后）：触点帧
 *     0x06 [count:u16] 每指 [slot:u8][u:u16][v:u16]（u/v 归一化 0..32767）
 */
public final class PadLink {
    private PadLink() {}

    public static final int PORT = 47832;

    private static final byte OP_AXIS = 1;
    private static final byte OP_BTN = 2;
    private static final byte OP_RESET = 3;
    private static final byte OP_STREAM = 4;
    private static final byte OP_QUIT = 5;
    private static final int FRAME = 0x06;

    /**
     * 握手用的令牌（带协议版本前缀 v3）。
     * 带版本前缀是为了让升级后的新 App 不会跟仍在跑的旧版核心进程（旧协议）握手成功：
     * 旧核心校验收到的 token 与自己的不一致会直接断开，于是健康探测失败、旧进程被杀、重建新版。
     */
    public static String authToken(Context ctx) {
        return "v3:" + Prefs.token(ctx);
    }

    /** 触摸帧回调（在连接线程上调用，使用方自己切线程）。 */
    public interface TouchListener {
        void onFrame(int[] ids, float[] u, float[] v);
    }

    private static volatile boolean running = false;
    private static volatile boolean connected = false;
    private static volatile boolean uhidOk = false;
    private static volatile DataOutputStream out;
    private static volatile String token = "";
    private static volatile String lastErr = "未启动";
    private static volatile TouchListener touchListener;
    private static volatile boolean streamWanted = false;

    private static final ArrayBlockingQueue<byte[]> QUEUE = new ArrayBlockingQueue<>(512);
    private static Thread writer;
    private static Thread connector;

    /** 开始连接（幂等）。重复调用不会重建已存活的线程。 */
    public static synchronized void start(Context ctx) {
        if (running) return;
        token = authToken(ctx);
        running = true;
        if (writer == null) {
            writer = new Thread(new Runnable() {
                @Override public void run() { writerLoop(); }
            }, "vpad-writer");
            writer.setDaemon(true);
            writer.start();
        }
        if (connector == null || !connector.isAlive()) {
            connector = new Thread(new Runnable() {
                @Override public void run() { connectorLoop(); }
            }, "vpad-connector");
            connector.setDaemon(true);
            connector.start();
        }
    }

    /** 断开并让核心复位退出（幂等）。 */
    public static synchronized void stop() {
        running = false;
        QUEUE.clear();
        QUEUE.offer(new byte[]{OP_QUIT});
        if (out == null || !connected) {
            // 没有活跃连接时（应用被杀后重启、核心游离在跑）另开一次连接直发退出
            Thread k = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        Socket s = new Socket();
                        try {
                            s.connect(new InetSocketAddress("127.0.0.1", PORT), 800);
                            DataOutputStream d = new DataOutputStream(s.getOutputStream());
                            d.writeUTF(token);
                            d.writeByte(OP_QUIT);
                            d.flush();
                            try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                        } finally {
                            try { s.close(); } catch (Exception ignored) { }
                        }
                    } catch (Exception ignored) {
                        // 核心不在，无需处理
                    }
                }
            }, "vpad-quit");
            k.setDaemon(true);
            k.start();
        }
    }

    public static boolean isConnected() { return connected; }
    public static boolean isUhidOk() { return uhidOk; }
    public static String lastError() { return lastErr; }

    public static void setTouchListener(TouchListener l) { touchListener = l; }

    /** 开启/关闭核心的物理触摸屏原始触点流（只在控件显示期间开启）。 */
    public static void setTouchStream(boolean on) {
        streamWanted = on;
        if (connected) QUEUE.offer(new byte[]{OP_STREAM, (byte) (on ? 1 : 0)});
    }

    /** 全量复位：释放所有按键与摇杆（控件窗口被撤掉时调用，防止按住状态残留）。 */
    public static void sendReset() {
        if (connected) QUEUE.offer(new byte[]{OP_RESET});
    }

    /** id: 0 = 转向摇杆，1 = 表情摇杆。x/y ∈ [-1, 1]。 */
    public static void sendAxis(int id, float x, float y) {
        if (!connected) return;
        int ix = Math.round(clamp(x) * 32767f);
        int iy = Math.round(clamp(y) * 32767f);
        QUEUE.offer(new byte[]{OP_AXIS, (byte) id,
                (byte) (ix >> 8), (byte) ix, (byte) (iy >> 8), (byte) iy});
    }

    /** bit：Xbox 手柄按钮位（0=A, 3=X, 4=Y ...），只用低 4 位（0..14 中的常用位）。 */
    public static void sendButton(int bit, boolean down) {
        if (!connected) return;
        QUEUE.offer(new byte[]{OP_BTN, (byte) (bit & 0x0f), (byte) (down ? 1 : 0)});
    }

    private static float clamp(float v) {
        if (v > 1f) return 1f;
        if (v < -1f) return -1f;
        return v;
    }

    // ------------------------------------------------------------ 后台线程

    private static void writerLoop() {
        while (true) {
            byte[] cmd;
            try {
                cmd = QUEUE.take();
            } catch (InterruptedException e) {
                continue;
            }
            DataOutputStream o = out;
            if (o == null || !connected) continue;
            try {
                o.write(cmd);
                o.flush();
            } catch (Exception e) {
                Log.w("vpad", "pad write: " + e);
            }
        }
    }

    private static void connectorLoop() {
        while (running) {
            Socket s = null;
            try {
                s = new Socket();
                s.connect(new InetSocketAddress("127.0.0.1", PORT), 800);
                s.setTcpNoDelay(true);
                DataOutputStream o = new DataOutputStream(s.getOutputStream());
                o.writeUTF(token);
                o.flush();
                DataInputStream in = new DataInputStream(s.getInputStream());
                int ok = in.read();
                if (ok < 0) throw new IOException("握手无响应");
                synchronized (PadLink.class) {
                    out = o;
                    connected = true;
                    uhidOk = (ok == 1);
                    lastErr = uhidOk ? "" : "核心服务未创建虚拟手柄";
                }
                Log.i("vpad", "pad connected, uhid=" + uhidOk);
                if (streamWanted) QUEUE.offer(new byte[]{OP_STREAM, 1});
                while (running) {
                    int tag = in.read();
                    if (tag < 0) break;
                    if (tag != FRAME) continue;
                    int n = in.readUnsignedShort();
                    if (n < 0 || n > 16) continue;
                    int[] ids = new int[n];
                    float[] u = new float[n];
                    float[] v = new float[n];
                    for (int i = 0; i < n; i++) {
                        ids[i] = in.readUnsignedByte();
                        u[i] = in.readUnsignedShort() / 32767f;
                        v[i] = in.readUnsignedShort() / 32767f;
                    }
                    TouchListener l = touchListener;
                    if (l != null) l.onFrame(ids, u, v);
                }
            } catch (Exception e) {
                lastErr = (e.getMessage() == null || e.getMessage().isEmpty())
                        ? e.toString() : e.getMessage();
            } finally {
                synchronized (PadLink.class) {
                    connected = false;
                    uhidOk = false;
                    out = null;
                    try { if (s != null) s.close(); } catch (Exception ignored) { }
                }
                QUEUE.clear();
            }
            if (!running) break;
            try { Thread.sleep(1200); } catch (InterruptedException e) { break; }
        }
    }
}
