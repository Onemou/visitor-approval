package com.example.keepalive;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

/**
 * 循环引擎：一条独立的后台线程 + 固定间隔的自我调度。
 *
 * 为什么不用 Timer / ScheduledExecutor：
 *   这两个在进程被系统冻结时会把时间算错，醒来后一次性补发一串任务。
 *   用 SystemClock 对齐"下一拍的绝对时刻"，被冻结醒来只会补一拍，不会雪崩。
 */
public final class LoopEngine {

    private static final long INTERVAL_MS = 5_000L;

    public interface Listener {
        void onChanged();
    }

    private static LoopEngine instance;

    public static synchronized LoopEngine get(Context c) {
        if (instance == null) {
            instance = new LoopEngine(c.getApplicationContext());
        }
        return instance;
    }

    private final Context app;
    private HandlerThread thread;
    private Handler handler;
    private volatile boolean running;
    private volatile String phase = "未启动";
    private volatile int beats;
    private Listener listener;

    private LoopEngine(Context c) {
        this.app = c;
        this.beats = Prefs.beats(c);
    }

    public boolean isRunning() { return running; }

    public String phase() { return phase; }

    public int beats() { return beats; }

    public void addListener(Listener l) { this.listener = l; }

    public void removeListener(Listener l) {
        if (this.listener == l) { this.listener = null; }
    }

    public synchronized void start() {
        if (running) { return; }
        running = true;
        phase = "运行中";
        if (thread == null) {
            thread = new HandlerThread("loop-engine");
            thread.start();
            handler = new Handler(thread.getLooper());
        }
        schedule(0L);
        notifyChanged();
    }

    public synchronized void stop() {
        running = false;
        phase = "已停止";
        if (handler != null) { handler.removeCallbacks(tick); }
        notifyChanged();
    }

    private void schedule(long delayMs) {
        if (!running || handler == null) { return; }
        handler.postDelayed(tick, Math.max(0L, delayMs));
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) { return; }
            long startedAt = SystemClock.elapsedRealtime();

            // ── 这里就是业务插槽 ────────────────────
            // Demo 只做一件事：心跳 +1。换掉这一段就是你的业务。
            beats++;
            Prefs.setBeats(app, beats);
            phase = "运行中 · 第 " + beats + " 拍";
            // ────────────────────────────────────────

            notifyChanged();
            long cost = SystemClock.elapsedRealtime() - startedAt;
            schedule(Math.max(500L, INTERVAL_MS - cost));
        }
    };

    private void notifyChanged() {
        Listener l = listener;
        if (l != null) {
            try { l.onChanged(); } catch (Throwable ignored) { }
        }
    }
}
