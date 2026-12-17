package com.example.volcfaas;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * veFaaS 控制面 + 数据面的本地模型：
 *  - deploy() 按配置拉起预置实例（部署期完成初始化，不占请求耗时）
 *  - invoke() 优先找有空闲并发槽位的就绪实例；没有就按配额扩容（触发冷启动）；再没有就排队等超时
 *  - 按量实例空闲超过 idleTtlMs 被回收，下次请求重新冷启动；预置实例不回收
 */
public final class FaasPlatform {
    private final PlatformConfig cfg;
    private final Object lock = new Object();
    private final List<FunctionInstance> instances = new ArrayList<>();
    private final List<FunctionInstance> history = new ArrayList<>();
    private int seq = 1;
    private final AtomicInteger coldStarts = new AtomicInteger();
    private final AtomicInteger reclaims = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();

    public FaasPlatform(PlatformConfig cfg) { this.cfg = cfg; }

    public PlatformConfig config() { return cfg; }
    public int coldStarts() { return coldStarts.get(); }
    public int reclaims() { return reclaims.get(); }
    public int calls() { return calls.get(); }
    public int instanceCount() { synchronized (lock) { return instances.size(); } }

    public long delivered() {
        synchronized (lock) {
            long s = 0;
            for (FunctionInstance i : history) s += i.delivered();
            return s;
        }
    }

    /** 部署：预置实例并行冷启动并进入就绪态（真实场景由平台在发布/扩容时完成） */
    public void deploy() {
        if (cfg.provisioned <= 0) return;
        List<FunctionInstance> provs = new ArrayList<>();
        for (int i = 0; i < cfg.provisioned; i++) {
            FunctionInstance fi = new FunctionInstance(seq++, cfg);
            fi.provisioned = true;
            provs.add(fi);
        }
        Thread[] ts = new Thread[provs.size()];
        for (int i = 0; i < provs.size(); i++) {
            final FunctionInstance fi = provs.get(i);
            ts[i] = new Thread(fi::boot, "faas-provision-" + fi.id);
            ts[i].start();
        }
        for (Thread t : ts) {
            try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        synchronized (lock) {
            long now = System.currentTimeMillis();
            for (FunctionInstance fi : provs) {
                fi.markReady();
                fi.lastUsedMs = now;
                instances.add(fi);
                history.add(fi);
            }
            lock.notifyAll();
        }
    }

    public Result invoke(Event ev, long timeoutMs) {
        calls.incrementAndGet();
        long startNs = System.nanoTime();
        long deadline = timeoutMs > 0 ? startNs + timeoutMs * 1_000_000L : Long.MAX_VALUE;
        FunctionInstance inst = null;
        boolean creator = false;

        synchronized (lock) {
            while (true) {
                reclaimIdle();
                FunctionInstance best = null;
                for (FunctionInstance i : instances) {
                    if (i.isReady() && i.active < cfg.concurrency) {
                        if (best == null || i.active < best.active) best = i;
                    }
                }
                if (best != null) {
                    best.active++;
                    inst = best;
                    break;
                }
                if (instances.size() < cfg.maxInstances) {
                    FunctionInstance ni = new FunctionInstance(seq++, cfg);
                    instances.add(ni);
                    history.add(ni);
                    inst = ni;
                    creator = true;
                    break;
                }
                long remainNs = deadline - System.nanoTime();
                if (remainNs <= 0) return Result.timeout(timeoutMs, false, -1);
                try {
                    lock.wait(Math.max(1L, remainNs / 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return Result.timeout(elapsedMs(startNs), false, -1);
                }
            }
        }

        if (creator) {
            inst.boot(); // 冷启动在锁外进行，允许并发扩多个实例
            synchronized (lock) {
                inst.markReady();
                inst.active++;
                coldStarts.incrementAndGet();
                lock.notifyAll();
            }
            if (timeoutMs > 0 && elapsedMs(startNs) > timeoutMs) {
                release(inst);
                return Result.timeout(timeoutMs, true, inst.id); // 客户端已超时放弃，但实例留温
            }
        }

        try {
            inst.handle(ev);
            double elapsed = elapsedMs(startNs);
            if (timeoutMs > 0 && elapsed > timeoutMs) {
                return Result.timeout(timeoutMs, creator, inst.id);
            }
            return Result.ok(elapsed, creator, inst.id);
        } finally {
            release(inst);
        }
    }

    private void release(FunctionInstance inst) {
        synchronized (lock) {
            inst.active--;
            inst.lastUsedMs = System.currentTimeMillis();
            lock.notifyAll();
        }
    }

    /** 仅在持有 lock 时调用 */
    private void reclaimIdle() {
        if (cfg.idleTtlMs <= 0) return;
        long now = System.currentTimeMillis();
        Iterator<FunctionInstance> it = instances.iterator();
        while (it.hasNext()) {
            FunctionInstance i = it.next();
            if (!i.provisioned && i.isReady() && i.active == 0 && now - i.lastUsedMs > cfg.idleTtlMs) {
                it.remove();
                reclaims.incrementAndGet();
            }
        }
    }

    private static double elapsedMs(long startNs) {
        return (System.nanoTime() - startNs) / 1e6;
    }
}
