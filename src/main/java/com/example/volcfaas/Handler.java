package com.example.volcfaas;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 函数业务代码（每个实例各自持有一份）。
 *
 * safe = false：直接 long++（模拟开发者把普通成员变量当计数器/缓存的写法），
 *              单实例多并发下会丢更新；
 * safe = true ：AtomicLong，同一个 handler 被多线程并发调用仍然准确。
 */
public final class Handler {
    private final boolean safe;
    private final AtomicLong safeDelivered = new AtomicLong();
    private volatile long unsafeDelivered; // 故意非线程安全

    public Handler(boolean safe) { this.safe = safe; }

    public void handle(Event ev) {
        // 真实一点的工作：拼接通知内容（无共享状态）
        String msg = "order=" + ev.orderId + " user=" + ev.userId + " amount=" + ev.amountCents;
        if (msg.isEmpty()) throw new IllegalStateException();
        if (safe) {
            safeDelivered.incrementAndGet();
        } else {
            unsafeDelivered++; // 读-改-写三步，多线程下丢更新
        }
    }

    public long delivered() { return safe ? safeDelivered.get() : unsafeDelivered; }
}
