package com.example.volcfaas;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 全部实验：一次只改一个参数，量冷启动 / 首次懒加载 / 单实例并发 / 内存规格 / 超时重试的代价 */
public final class Bench {
    static final int TIMEOUT_INF = 0;

    public static void main(String[] args) throws Exception {
        String only = args.length > 0 ? args[0] : "all";
        if (only.equals("all") || only.equals("s0")) s0Breakdown();
        if (only.equals("all") || only.equals("s1")) s1OnDemand();
        if (only.equals("all") || only.equals("s2")) s2Provisioned();
        if (only.equals("all") || only.equals("s3")) s3Prewarm();
        if (only.equals("all") || only.equals("s4")) s4Memory();
        if (only.equals("all") || only.equals("s5")) s5Concurrency();
        if (only.equals("all") || only.equals("s6")) s6ThreadSafety();
        if (only.equals("all") || only.equals("s7")) s7IdleReclaim();
        if (only.equals("all") || only.equals("s8")) s8TimeoutRetry();
        if (only.equals("all") || only.equals("s9")) s9JvmBoot();
    }

    // ---------------------------------------------------------------- S0
    static void s0Breakdown() {
        System.out.println("=== [S0] 冷启动分解（512MB / 5 个实例均值 / prewarm=on）===");
        PlatformConfig cfg = new PlatformConfig();
        int n = 5;
        double[] avg = new double[5];
        double total = 0;
        for (int i = 0; i < n; i++) {
            FunctionInstance fi = new FunctionInstance(i + 1, cfg);
            fi.boot();
            for (int p = 0; p < 5; p++) avg[p] += fi.phasesMs[p] / n;
            total += fi.coldStartMs / n;
        }
        System.out.printf("  运行时启动 %.1f ms | 框架/Bean 初始化 %.1f ms | 连接池 %.1f ms | 模板配置 %.1f ms | 启动预热 %.1f ms | 合计 %.1f ms%n",
                avg[0], avg[1], avg[2], avg[3], avg[4], total);
        System.out.printf("  去掉启动预热（prewarm=off）的纯冷启动 = %.1f ms；预热部分 %.1f ms 只是从首请求挪到了初始化阶段%n",
                avg[0] + avg[1] + avg[2] + avg[3], avg[4]);
    }

    // ---------------------------------------------------------------- S1
    static void s1OnDemand() throws Exception {
        System.out.println("\n=== [S1] 按量实例 · 无预置 · 单实例并发 1 · 最大 20 实例 · 100 并发突发 ===");
        PlatformConfig cfg = new PlatformConfig().provisioned(0).concurrency(1).maxInstances(20);
        FaasPlatform p = new FaasPlatform(cfg);
        p.deploy();
        Burst b = burst(p, 100, 10000);
        System.out.println("  " + cfg.desc());
        System.out.printf("  ok=%d timeout=%d 冷启动=%d 实例数=%d | P50=%.0f ms P99=%.0f ms max=%.0f ms | 总耗时=%.0f ms%n",
                b.ok, b.timeout, b.coldStarts, p.instanceCount(), b.p50, b.p99, b.max, b.elapsedMs);
    }

    // ---------------------------------------------------------------- S2
    static void s2Provisioned() throws Exception {
        System.out.println("\n=== [S2] 预置 4 实例 + 单实例并发 10 · 最大实例数=4 · 100 并发突发 ===");
        PlatformConfig cfg = new PlatformConfig().provisioned(4).concurrency(10).maxInstances(4);
        FaasPlatform p = new FaasPlatform(cfg);
        long t0 = System.nanoTime();
        p.deploy();
        double deployMs = (System.nanoTime() - t0) / 1e6;
        Burst b = burst(p, 100, 10000);
        System.out.println("  " + cfg.desc());
        System.out.printf("  部署期预置完成耗时=%.0f ms | ok=%d timeout=%d 冷启动=%d | P50=%.1f ms P99=%.1f ms max=%.1f ms | 总耗时=%.1f ms QPS=%.0f%n",
                deployMs, b.ok, b.timeout, b.coldStarts, b.p50, b.p99, b.max, b.elapsedMs, b.qps);
    }

    // ---------------------------------------------------------------- S3
    static void s3Prewarm() throws Exception {
        System.out.println("\n=== [S3] 启动预热开关（预置 4 实例 + 并发 10 · 100 并发突发）===");
        for (boolean prewarm : new boolean[]{false, true}) {
            PlatformConfig cfg = new PlatformConfig().provisioned(4).concurrency(10).maxInstances(4).prewarm(prewarm);
            FaasPlatform p = new FaasPlatform(cfg);
            p.deploy();
            Burst b = burst(p, 100, 10000);
            System.out.printf("  prewarm=%-5s | ok=%d 冷启动=%d | P50=%.1f ms P99=%.1f ms max=%.1f ms%n",
                    prewarm, b.ok, b.coldStarts, b.p50, b.p99, b.max);
        }
    }

    // ---------------------------------------------------------------- S4
    static void s4Memory() throws Exception {
        System.out.println("\n=== [S4] 内存规格 = CPU 配额（128 / 256 / 512 / 1024 MB）===");
        System.out.println("  A) 按量实例单请求：冷启动 + 首个业务调用");
        for (int mem : new int[]{128, 256, 512, 1024}) {
            PlatformConfig cfg = new PlatformConfig().provisioned(0).concurrency(1).maxInstances(1).memory(mem);
            FaasPlatform p = new FaasPlatform(cfg);
            Burst b = burst(p, 1, 60000);
            System.out.printf("     mem=%-4dMB cpu=%.2f | 首次请求 P50=%.0f ms 冷启动=%d%n", mem, cfg.cpuFactor(), b.p50, b.coldStarts);
        }
        System.out.println("  B) 预置 4 实例 + 并发 10 + 预热：200 并发热调用");
        for (int mem : new int[]{128, 256, 512, 1024}) {
            PlatformConfig cfg = new PlatformConfig().provisioned(4).concurrency(10).maxInstances(4).memory(mem);
            FaasPlatform p = new FaasPlatform(cfg);
            p.deploy();
            Burst b = burst(p, 200, 60000);
            System.out.printf("     mem=%-4dMB cpu=%.2f | ok=%d P50=%.1f ms P99=%.1f ms | 总耗时=%.0f ms QPS=%.0f%n",
                    mem, cfg.cpuFactor(), b.ok, b.p50, b.p99, b.elapsedMs, b.qps);
        }
    }

    // ---------------------------------------------------------------- S5
    static void s5Concurrency() throws Exception {
        System.out.println("\n=== [S5] 单实例并发度 1 / 5 / 10 / 20 / 50（预置 4 实例 · 512MB · 200 并发突发）===");
        for (int conc : new int[]{1, 5, 10, 20, 50}) {
            PlatformConfig cfg = new PlatformConfig().provisioned(4).concurrency(conc).maxInstances(4);
            FaasPlatform p = new FaasPlatform(cfg);
            p.deploy();
            Burst b = burst(p, 200, 10000);
            System.out.printf("  conc=%-2d | ok=%d 冷启动=%d | P50=%.1f ms P99=%.1f ms max=%.1f ms | 总耗时=%.0f ms QPS=%.0f%n",
                    conc, b.ok, b.coldStarts, b.p50, b.p99, b.max, b.elapsedMs, b.qps);
        }
    }

    // ---------------------------------------------------------------- S6
    static void s6ThreadSafety() throws Exception {
        System.out.println("\n=== [S6] 单实例并发 10 下的 handler 线程安全（预置 4 实例 × 4000 次 = 16000 次调用）===");
        int threads = 40, perThread = 400;
        int sent = threads * perThread;
        for (boolean safe : new boolean[]{false, true}) {
            PlatformConfig cfg = new PlatformConfig().provisioned(4).concurrency(10).maxInstances(4).safe(safe);
            FaasPlatform p = new FaasPlatform(cfg);
            p.deploy();
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch ready = new CountDownLatch(threads), go = new CountDownLatch(1);
            final int[] okCnt = {0};
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                pool.submit(() -> {
                    ready.countDown();
                    try { go.await(); } catch (InterruptedException ignored) {}
                    for (int i = 0; i < perThread; i++) {
                        Result r = p.invoke(new Event((long) tid * perThread + i, "u" + tid, "o" + tid + "-" + i, 1000), 60000);
                        if (r.ok) synchronized (okCnt) { okCnt[0]++; }
                    }
                });
            }
            ready.await();
            long t0 = System.nanoTime();
            go.countDown();
            pool.shutdown();
            pool.awaitTermination(180, TimeUnit.SECONDS);
            double ms = (System.nanoTime() - t0) / 1e6;
            long delivered = p.delivered();
            long lost = sent - delivered;
            System.out.printf("  safe=%-5s | 发送=%d 成功=%d 计数=%d 丢失=%d (%.2f%%) | 耗时=%.0f ms%n",
                    safe, sent, okCnt[0], delivered, lost, lost * 100.0 / sent, ms);
        }
    }

    // ---------------------------------------------------------------- S7
    static void s7IdleReclaim() throws Exception {
        System.out.println("\n=== [S7] 暖实例回收：每 600ms 一次请求，空闲回收阈值 400ms（4 次请求）===");
        PlatformConfig cfgA = new PlatformConfig().provisioned(0).concurrency(1).maxInstances(4).idleTtlMs(400);
        FaasPlatform pa = new FaasPlatform(cfgA);
        pa.deploy();
        List<String> a = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Result r = pa.invoke(new Event(i + 1, "u" + i, "o" + i, 1000), 10000);
            a.add(String.format("%.0fms%s", r.latencyMs, r.coldStart ? "(冷)" : ""));
            if (i < 3) Thread.sleep(600);
        }
        System.out.printf("  按量实例 idleTtl=400ms | 每次请求: %s | 冷启动=%d 回收次数=%d%n", String.join(" ", a), pa.coldStarts(), pa.reclaims());

        PlatformConfig cfgB = new PlatformConfig().provisioned(1).concurrency(1).maxInstances(1).idleTtlMs(400);
        FaasPlatform pb = new FaasPlatform(cfgB);
        pb.deploy();
        List<String> b = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Result r = pb.invoke(new Event(i + 1, "u" + i, "o" + i, 1000), 10000);
            b.add(String.format("%.1fms%s", r.latencyMs, r.coldStart ? "(冷)" : ""));
            if (i < 3) Thread.sleep(600);
        }
        System.out.printf("  预置 1 实例 idleTtl=400ms   | 每次请求: %s | 冷启动=%d 回收次数=%d%n", String.join(" ", b), pb.coldStarts(), pb.reclaims());
    }

    // ---------------------------------------------------------------- S8
    static void s8TimeoutRetry() throws Exception {
        System.out.println("\n=== [S8] 超时与重试（按量实例 · 并发 10 · 最大 20 实例 · 100 个用户）===");
        int[][] variants = {{800, 1}, {800, 2}, {3000, 0}};
        String[] names = {"timeout=800ms 重试 1 次(共 2 次尝试)", "timeout=800ms 重试 2 次(共 3 次尝试)", "timeout=3000ms 不重试"};
        for (int vi = 0; vi < variants.length; vi++) {
            long timeout = variants[vi][0];
            int retries = variants[vi][1];
            int maxAttempts = retries + 1;
            PlatformConfig cfg = new PlatformConfig().provisioned(0).concurrency(10).maxInstances(20);
            FaasPlatform p = new FaasPlatform(cfg);
            p.deploy();
            int users = 100;
            ExecutorService pool = Executors.newFixedThreadPool(users);
            CountDownLatch ready = new CountDownLatch(users), go = new CountDownLatch(1);
            boolean[] userOk = new boolean[users];
            double[] userMs = new double[users];
            ConcurrentLinkedQueue<Result> all = new ConcurrentLinkedQueue<>();
            for (int u = 0; u < users; u++) {
                final int uid = u;
                pool.submit(() -> {
                    ready.countDown();
                    try { go.await(); } catch (InterruptedException ignored) {}
                    long t0 = System.nanoTime();
                    for (int a = 0; a < maxAttempts; a++) {
                        Result r = p.invoke(new Event(uid + 1, "u" + uid, "o" + uid + "-" + a, 1000 + uid), timeout);
                        all.add(r);
                        if (r.ok) { userOk[uid] = true; break; }
                    }
                    userMs[uid] = (System.nanoTime() - t0) / 1e6;
                });
            }
            ready.await();
            go.countDown();
            pool.shutdown();
            pool.awaitTermination(180, TimeUnit.SECONDS);
            int succ = 0;
            double sumUser = 0;
            List<Double> okUserMs = new ArrayList<>();
            for (int u = 0; u < users; u++) {
                if (userOk[u]) { succ++; sumUser += userMs[u]; okUserMs.add(userMs[u]); }
            }
            long attemptOk = all.stream().filter(r -> r.ok).count();
            System.out.printf("  %-34s | 用户成功率=%d%% 平台调用=%d 次(成功%d) 实例=%d 冷启动=%d | 成功用户端到端 P50=%.0f ms%n",
                    names[vi], succ, all.size(), attemptOk, p.instanceCount(), p.coldStarts(),
                    okUserMs.isEmpty() ? -1 : percentile(okUserMs.stream().mapToDouble(Double::doubleValue).toArray(), 50));
        }
    }

    // ---------------------------------------------------------------- S9
    static void s9JvmBoot() throws Exception {
        System.out.println("\n=== [S9] 真实 JVM 进程启动实测（子进程跑到 BOOT_OK，各 5 次取中位数）===");
        String java = System.getProperty("java.home") + "/bin/java";
        String cp = System.getProperty("java.class.path");
        String[][] variants = {
                {"默认", ""},
                {"TieredStopAtLevel=1", "-XX:TieredStopAtLevel=1"},
                {"C1 + SerialGC", "-XX:TieredStopAtLevel=1 -XX:+UseSerialGC"},
        };
        for (String[] v : variants) {
            List<Double> times = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                List<String> cmd = new ArrayList<>();
                cmd.add(java);
                cmd.add("-Xmx256m");
                if (!v[1].isEmpty()) cmd.addAll(Arrays.asList(v[1].split(" ")));
                cmd.add("-cp");
                cmd.add(cp);
                cmd.add("com.example.volcfaas.JvmBootProbe");
                long t0 = System.nanoTime();
                Process pr = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                pr.getInputStream().readAllBytes();
                int code = pr.waitFor();
                double ms = (System.nanoTime() - t0) / 1e6;
                if (code != 0) throw new IllegalStateException("probe failed " + v[0]);
                if (i > 0) times.add(ms); // 第 1 次是预热（页缓存/类数据），不计
            }
            double[] arr = times.stream().mapToDouble(Double::doubleValue).sorted().toArray();
            System.out.printf("  %-22s | 中位数=%.0f ms 最小=%.0f ms 最大=%.0f ms%n",
                    v[0], percentile(arr, 50), arr[0], arr[arr.length - 1]);
        }
    }

    // ---------------------------------------------------------------- helpers
    static final class Burst {
        int ok, timeout, coldStarts;
        double p50, p99, max, elapsedMs, qps;
    }

    static Burst burst(FaasPlatform p, int n, long timeoutMs) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch ready = new CountDownLatch(n), go = new CountDownLatch(1);
        Result[] rs = new Result[n];
        int cs0 = p.coldStarts();
        for (int i = 0; i < n; i++) {
            final int idx = i;
            pool.submit(() -> {
                ready.countDown();
                try { go.await(); } catch (InterruptedException ignored) {}
                rs[idx] = p.invoke(new Event(idx + 1, "u" + (idx % 100), "o" + idx, 1000 + idx), timeoutMs);
            });
        }
        ready.await();
        long t0 = System.nanoTime();
        go.countDown();
        pool.shutdown();
        if (!pool.awaitTermination(300, TimeUnit.SECONDS)) throw new IllegalStateException("burst timeout");
        double elapsed = (System.nanoTime() - t0) / 1e6;
        Burst b = new Burst();
        double[] lats = new double[n];
        for (int i = 0; i < n; i++) {
            Result r = rs[i];
            lats[i] = r.latencyMs;
            if (r.ok) b.ok++; else b.timeout++;
        }
        Arrays.sort(lats);
        b.p50 = percentile(lats, 50);
        b.p99 = percentile(lats, 99);
        b.max = lats[n - 1];
        b.elapsedMs = elapsed;
        b.coldStarts = p.coldStarts() - cs0;
        b.qps = b.ok / (elapsed / 1000.0);
        return b;
    }

    static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) return 0;
        int idx = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        idx = Math.max(0, Math.min(sorted.length - 1, idx));
        return sorted[idx];
    }
}
