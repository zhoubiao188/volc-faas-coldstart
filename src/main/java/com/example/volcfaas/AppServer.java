package com.example.volcfaas;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 本地 HTTP 入口，模拟「API 网关 → veFaaS 函数」：
 *   GET /notify?order=123  → 返回 coldStart / instance / latencyMs，响应头带 X-Faas-Cold
 *   GET /stats             → 平台统计
 * 启动参数（-D）：port=18560 mem=512 provisioned=4 conc=10 max=4 prewarm=true safe=true
 */
public final class AppServer {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getProperty("port", "18560"));
        PlatformConfig cfg = new PlatformConfig()
                .memory(Integer.parseInt(System.getProperty("mem", "512")))
                .provisioned(Integer.parseInt(System.getProperty("provisioned", "4")))
                .concurrency(Integer.parseInt(System.getProperty("conc", "10")));
        cfg.maxInstances = Integer.parseInt(System.getProperty("max", String.valueOf(cfg.provisioned)));
        cfg.prewarm = Boolean.parseBoolean(System.getProperty("prewarm", "true"));
        cfg.safe = Boolean.parseBoolean(System.getProperty("safe", "true"));

        FaasPlatform platform = new FaasPlatform(cfg);
        long t0 = System.nanoTime();
        platform.deploy();
        double deployMs = (System.nanoTime() - t0) / 1e6;
        AtomicLong seq = new AtomicLong();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.setExecutor(Executors.newFixedThreadPool(128));

        server.createContext("/notify", ex -> {
            long id = seq.incrementAndGet();
            Result r = platform.invoke(new Event(id, "u" + id, "o" + id, 1999), 10000);
            String json = String.format(
                    "{\"ok\":%s,\"coldStart\":%s,\"instance\":%d,\"latencyMs\":%.2f,\"delivered\":%d}",
                    r.ok, r.coldStart, r.instanceId, r.latencyMs, platform.delivered());
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.getResponseHeaders().set("X-Faas-Cold", r.coldStart ? "1" : "0");
            ex.getResponseHeaders().set("X-Faas-Instance", String.valueOf(r.instanceId));
            reply(ex, 200, json);
        });

        server.createContext("/stats", ex -> {
            String json = String.format(
                    "{\"config\":\"%s\",\"deployMs\":%.1f,\"instances\":%d,\"coldStarts\":%d,\"calls\":%d,\"delivered\":%d}",
                    cfg.desc(), deployMs, platform.instanceCount(), platform.coldStarts(),
                    platform.calls(), platform.delivered());
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            reply(ex, 200, json);
        });

        server.start();
        System.out.printf("faas app server listening on 127.0.0.1:%d | %s | deploy %.0f ms%n",
                port, cfg.desc(), deployMs);
    }

    private static void reply(HttpExchange ex, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
