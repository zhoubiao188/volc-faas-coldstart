package com.example.volcfaas;

/** 单次调用结果（客户端视角） */
public final class Result {
    public boolean ok;
    public boolean timeout;
    public boolean coldStart;
    public int instanceId;
    public double latencyMs;

    public static Result timeout(double latencyMs, boolean coldStart, int instanceId) {
        Result r = new Result();
        r.ok = false;
        r.timeout = true;
        r.coldStart = coldStart;
        r.instanceId = instanceId;
        r.latencyMs = latencyMs;
        return r;
    }

    public static Result ok(double latencyMs, boolean coldStart, int instanceId) {
        Result r = new Result();
        r.ok = true;
        r.timeout = false;
        r.coldStart = coldStart;
        r.instanceId = instanceId;
        r.latencyMs = latencyMs;
        return r;
    }
}
