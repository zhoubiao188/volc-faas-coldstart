package com.example.volcfaas;

import java.util.Random;
import java.util.concurrent.locks.LockSupport;

/**
 * 一个函数实例：负责冷启动（运行时 + 应用初始化 + 可选启动预热）与业务调用。
 * 耗时按内存规格对应的 CPU 配额缩放：memoryMb / 512 为系数。
 */
public final class FunctionInstance {
    /** 冷启动各阶段基准耗时（512MB / 1 核），毫秒 */
    public static final double RUNTIME_MS = 340;   // 运行时启动、加载类
    public static final double FRAMEWORK_MS = 600; // 应用框架扫描、Bean 初始化
    public static final double DEPS_MS = 160;      // 连接池建立与校验
    public static final double TEMPLATE_MS = 230;  // 模板/配置解析

    public final int id;
    public final PlatformConfig cfg;
    private final Handler handler;
    private volatile boolean ready;
    public boolean provisioned;
    /** 以下三个字段只在平台锁内修改 */
    public int active;
    public long lastUsedMs;
    /** 首请求懒加载是否已完成 */
    public volatile boolean lazyDone;
    public volatile double coldStartMs;
    /** runtime / framework / deps / templates / warmup */
    public final double[] phasesMs = new double[5];

    FunctionInstance(int id, PlatformConfig cfg) {
        this.id = id;
        this.cfg = cfg;
        this.handler = new Handler(cfg.safe);
    }

    public boolean isReady() { return ready; }
    void markReady() { ready = true; }
    public long delivered() { return handler.delivered(); }

    /** 冷启动：初始化完成后实例才可接流量 */
    public void boot() {
        Random rnd = new Random(7919L * (id + 1));
        double cpu = cfg.cpuFactor();
        long t0 = System.nanoTime();
        phasesMs[0] = sleepScaled(RUNTIME_MS, cpu, rnd);
        phasesMs[1] = sleepScaled(FRAMEWORK_MS, cpu, rnd);
        phasesMs[2] = sleepScaled(DEPS_MS, cpu, rnd);
        phasesMs[3] = sleepScaled(TEMPLATE_MS, cpu, rnd);
        if (cfg.prewarm) {
            phasesMs[4] = sleepScaled(cfg.lazyInitMs, cpu, rnd);
            lazyDone = true;
        }
        coldStartMs = (System.nanoTime() - t0) / 1e6;
    }

    /** 处理一次事件：未预热实例的首个请求承担懒加载；业务处理 8ms（按 CPU 配额缩放） */
    public void handle(Event ev) {
        if (!lazyDone) {
            synchronized (this) {
                if (!lazyDone) {
                    sleepExact(cfg.lazyInitMs / cfg.cpuFactor());
                    lazyDone = true;
                }
            }
        }
        sleepExact(8.0 / cfg.cpuFactor());
        handler.handle(ev);
    }

    private static double sleepScaled(double baseMs, double cpu, Random rnd) {
        double ms = baseMs / cpu * (0.94 + rnd.nextDouble() * 0.12);
        long t0 = System.nanoTime();
        sleepExact(ms);
        return (System.nanoTime() - t0) / 1e6;
    }

    static void sleepExact(double ms) {
        long ns = (long) (ms * 1_000_000L);
        if (ns <= 0) return;
        long end = System.nanoTime() + ns;
        long rem;
        while ((rem = end - System.nanoTime()) > 0) {
            LockSupport.parkNanos(rem);
            if (Thread.interrupted()) { Thread.currentThread().interrupt(); return; }
        }
    }
}
