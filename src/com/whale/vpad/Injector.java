package com.whale.vpad;

import android.content.Context;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.ArrayBlockingQueue;

/**
 * App 侧客户端：连本机 127.0.0.1:47832 上的核心服务（PadServer），
 * 把摇杆轴与按键状态发过去，由核心服务写入 /dev/uhid 的虚拟手柄。
 *
 * 注意：所有 socket 写入都必须在本类的发送线程里做（Android 禁止主线程网络操作）。
 */
public final class Injector {
    private Injector() {}

    public static final int PORT = 47832;

    private static volatile boolean running = false;
    private static volatile boolean connected = false;
    private static volatile boolean uhidOk = false;
    private static volatile Socket sock;
    private static volatile DataOutputStream out;
    private static volatile String token = "";
    private static volatile String lastErr = "未启动";

    /** 待发送指令队列：每条为 int[]，格式见 sendAxis / sendButton / stop。 */
    private static final ArrayBlockingQueue<int[]> QUEUE = new ArrayBlockingQueue<>(512);
    private static volatile boolean writerStarted = false;
    private static Thread writer;

    public static synchronized void start(Context ctx) {
        if (running) return;
        token = Prefs.token(ctx);
        running = true;
        startWriter();
        startConnector();
    }

    private static void startWriter() {
        if (writerStarted) return;
        writerStarted = true;
        writer = new Thread(new Runnable() {
            @Override public void run() {
                while (true) {
                    int[] cmd;
                    try {
                        cmd = QUEUE.take();
                    } catch (InterruptedException e) {
                        continue;
                    }
                    DataOutputStream o = out;
                    if (o == null || !connected) continue;
                    try {
                        if (cmd[0] == 1) {
                            o.writeByte(1);
                            o.writeByte(cmd[1]);
                            o.writeShort(cmd[2]);
                            o.writeShort(cmd[3]);
                            o.flush();
                        } else if (cmd[0] == 2) {
                            o.writeByte(2);
                            o.writeByte(cmd[1]);
                            o.writeByte(cmd[2]);
                            o.flush();
                        } else if (cmd[0] == 3) {
                            o.writeByte(3);
                            o.flush();
                            synchronized (Injector.class) {
                                connected = false;
                                out = null;
                            }
                            try { if (sock != null) sock.close(); } catch (Exception e) { /* ignore */ }
                        } else if (cmd[0] == 4) {
                            o.writeByte(4);
                            o.flush();
                        } else if (cmd[0] == 5) {
                            // 触摸转发：[5][action][pid][x:short][y:short]
                            o.writeByte(5);
                            o.writeByte(cmd[1]);
                            o.writeByte(cmd[2] & 0x0f);
                            o.writeShort(cmd[3]);
                            o.writeShort(cmd[4]);
                            o.flush();
                        } else if (cmd[0] == 7) {
                            // 原始触摸流开关（核心读取物理触摸屏 evdev 后推送快照）
                            o.writeByte(7);
                            o.writeByte(cmd[1]);
                            o.flush();
                        }
                    } catch (Exception e) {
                        android.util.Log.w("vpad", "send fail: " + e);
                    }
                }
            }
        }, "vpad-writer");
        writer.setDaemon(true);
        writer.start();
    }

    private static Thread connector;

    private static void startConnector() {
        if (connector != null && connector.isAlive()) return;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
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
                        if (ok < 0) throw new IOException("握手失败");
                        synchronized (Injector.class) {
                            sock = s;
                            out = o;
                            connected = true;
                            uhidOk = (ok == 1);
                            lastErr = uhidOk ? "" : "核心服务未创建虚拟手柄";
                        }
                        android.util.Log.i("vpad", "injector connected uhid=" + uhidOk);
                        // 重连后恢复原始触摸流订阅（若有）
                        if (touchWanted) {
                            QUEUE.offer(new int[]{7, 1});
                        }
                        // 核心服务会异步推原始触摸快照帧：[6][u16 n][u8 id][u16 x][u16 y]...
                        while (running) {
                            int tag = in.read();
                            if (tag < 0) break;
                            if (tag != 6) continue;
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
                            if (l != null) l.onFingers(ids, u, v);
                        }
                    } catch (Exception e) {
                        lastErr = (e.getMessage() == null || e.getMessage().isEmpty()) ? e.toString() : e.getMessage();
                    } finally {
                        synchronized (Injector.class) {
                            connected = false;
                            uhidOk = false;
                            out = null;
                            try { if (s != null) s.close(); } catch (Exception e) { /* ignore */ }
                            sock = null;
                        }
                        QUEUE.clear();
                    }
                    if (!running) break;
                    try { Thread.sleep(1200); } catch (InterruptedException e) { break; }
                }
            }
        }, "vpad-connector");
        t.setDaemon(true);
        connector = t;
        t.start();
    }

    /**
     * 断开并让核心服务释放所有按键/轴后退出。
     * 若当前没有活跃连接（应用被杀后重拉、或核心服务游离），额外起一次性连接直发终止指令，
     * 确保独立的 PadServer 进程也能收到并退出，避免虚拟手柄残留在系统里。
     */
    public static synchronized void stop() {
        running = false;
        QUEUE.clear();
        QUEUE.offer(new int[]{3});
        DataOutputStream o = out;
        if (o == null || !connected) {
            Thread k = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        Socket s = new Socket();
                        s.connect(new InetSocketAddress("127.0.0.1", PORT), 800);
                        DataOutputStream d = new DataOutputStream(s.getOutputStream());
                        d.writeUTF(token);
                        d.writeByte(3);
                        d.flush();
                        try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                        try { s.close(); } catch (Exception ignored) { }
                    } catch (Exception e) {
                        // 核心服务不在，忽略
                    }
                }
            }, "vpad-killer");
            k.setDaemon(true);
            k.start();
        }
    }

    public static boolean isConnected() { return connected; }
    public static boolean isUhidOk() { return uhidOk; }
    public static String lastError() { return lastErr; }

    /** 物理触摸屏原始触点快照回调（在 Injector 读线程回调，使用方请自行切回主线程）。 */
    public interface TouchListener { void onFingers(int[] ids, float[] u, float[] v); }
    private static volatile TouchListener touchListener = null;
    private static volatile boolean touchWanted = false;

    public static void setTouchListener(TouchListener l) {
        touchListener = l;
    }

    /** 开启/关闭核心的原始触摸流推送（只在游戏悬浮层显示时开启）。 */
    public static void setTouchStream(boolean on) {
        touchWanted = on;
        if (connected) QUEUE.offer(new int[]{7, on ? 1 : 0});
    }

    /**
     * 全量复位：释放所有按键与轴（控件窗口被移除/重建时调用，防止按住状态残留）。
     */
    public static void sendReset() {
        if (!connected) return;
        QUEUE.offer(new int[]{4});
    }

    /**
     * 转发触摸到核心服务的虚拟触摸屏（未落在悬浮控件上的触摸原样还原给游戏）。
     * nx/ny ∈ [0,1]，为屏幕归一化坐标；action：0=down 1=move 2=up。
     */
    public static void sendTouch(int action, int pointerId, float nx, float ny) {
        if (!connected) return;
        QUEUE.offer(new int[]{5, action, pointerId, scale01(nx), scale01(ny)});
    }

    private static int scale01(float v) {
        if (v > 1f) v = 1f;
        if (v < 0f) v = 0f;
        return Math.round(v * 32767f);
    }

    /** id: 0 = 左摇杆(转向)，1 = 右摇杆(表情)。x/y ∈ [-1, 1]。 */
    public static void sendAxis(int id, float x, float y) {
        if (!connected) return;
        QUEUE.offer(new int[]{1, id, scale(x), scale(y)});
    }

    /** bit：HID 按钮位（0=A, 1=B, 3=X, 4=Y ...）。 */
    public static void sendButton(int bit, boolean down) {
        if (!connected) return;
        QUEUE.offer(new int[]{2, bit & 0x1f, down ? 1 : 0});
    }

    private static int scale(float v) {
        if (v > 1f) v = 1f;
        if (v < -1f) v = -1f;
        return Math.round(v * 32767f);
    }
}
