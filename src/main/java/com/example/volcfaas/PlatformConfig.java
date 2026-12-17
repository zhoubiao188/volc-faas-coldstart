package com.example.volcfaas;

/** 与 veFaaS 函数配置一一对应的参数（本地复现用） */
public final class PlatformConfig {
    /** 内存规格 MB：128 / 256 / 512 / 1024，CPU 配额按 512MB = 1 核 线性折算 */
    public int memoryMb = 512;
    /** 预置实例数（部署时已启动并执行完初始化） */
    public int provisioned = 0;
    /** 单实例多并发度：一个实例同时处理的请求数上限 */
    public int concurrency = 1;
    /** 最大实例数（账号并发配额 / 函数上限） */
    public int maxInstances = 20;
    /** 按量实例空闲回收时间；0 表示不回收（便于基准测试） */
    public long idleTtlMs = 0;
    /** 实例初始化阶段是否执行启动预热（把懒加载前移） */
    public boolean prewarm = true;
    /** handler 是否线程安全（AtomicLong / 无共享可变状态） */
    public boolean safe = true;
    /** 首请求懒加载耗时（应用级初始化：规则表 / 正则 / 缓存预热），512MB 基准 */
    public long lazyInitMs = 620;

    /** CPU 配额系数：512MB 为 1.0，128MB 为 0.25，1024MB 为 2.0 */
    public double cpuFactor() { return memoryMb / 512.0; }

    public PlatformConfig memory(int mb) { this.memoryMb = mb; return this; }
    public PlatformConfig provisioned(int n) { this.provisioned = n; this.maxInstances = Math.max(this.maxInstances, n); return this; }
    public PlatformConfig concurrency(int n) { this.concurrency = n; return this; }
    public PlatformConfig maxInstances(int n) { this.maxInstances = n; return this; }
    public PlatformConfig idleTtlMs(long ms) { this.idleTtlMs = ms; return this; }
    public PlatformConfig prewarm(boolean b) { this.prewarm = b; return this; }
    public PlatformConfig safe(boolean b) { this.safe = b; return this; }

    public String desc() {
        return String.format("mem=%dMB prov=%d conc=%d max=%d prewarm=%s idleTtl=%sms",
                memoryMb, provisioned, concurrency, maxInstances, prewarm ? "on" : "off", idleTtlMs);
    }
}
