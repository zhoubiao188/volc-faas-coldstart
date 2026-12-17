# volc-faas-coldstart

用 Java 把「API 网关 → 火山引擎 veFaaS 函数计算（Java 运行时）」这条链路的行为自己实现一遍：冷启动分阶段耗时、预置实例、启动预热、单实例多并发、内存规格对应的 CPU 配额、暖实例回收、超时重试，然后一次只改一个参数，把每个参数的代价量出来。

一句话结论：**按量实例 100 并发突发 P99 2023 ms（触发 20 次冷启动）→ 预置 4 实例 + 单实例并发 10 + 启动预热后 P99 29.6 ms；但并发度开大后，handler 里一个普通 `long++` 在 16000 次调用里丢了 90 次。**

| 场景 | 结果 |
|---|---|
| 冷启动分解（512MB，5 实例均值） | 运行时 343 ms + 框架/Bean 613 ms + 连接池 163 ms + 模板 234.5 ms + 启动预热 627 ms = **1981 ms** |
| 真实 JVM 子进程跑到 BOOT_OK（默认 / C1 / C1+SerialGC） | 67 / 66 / **63 ms** —— JVM 启动参数只占零头 |
| S1 按量实例（无预置，并发 1，上限 20 实例）100 并发 | 20 次冷启动，P50 **1992 ms** / P99 **2023 ms** |
| S2 预置 4 实例 + 单实例并发 10（上限 4 实例）100 并发 | 0 次冷启动，P50 **18.8 ms** / P99 **29.6 ms**，QPS 3307（部署期预置耗时 2015 ms） |
| S3 只开预置、关掉启动预热 | 首请求懒加载 627 ms → P99 **659.7 ms**；开启预热后 30.6 ms |
| S4 内存 = CPU 配额（按量首次请求） | 128MB **7894 ms** / 256MB 3951 ms / 512MB 1993 ms / 1024MB **999 ms** |
| S4 热调用 200 并发（4 实例 × 并发 10） | 128MB P99 179.9 ms / 1092 QPS → 1024MB P99 **25.5 ms** / **7433 QPS** |
| S5 单实例并发度 1 / 5 / 10 / 20 / 50（200 并发） | P99 502.9 / 102.0 / 49.7 / 31.8 / **10.8 ms**；QPS 392 → **13493** |
| S6 并发 10 下的 handler 计数（16000 次） | 普通 `long++` 计数 15910，**丢 90 次（0.56%）**；`AtomicLong` 16000，丢 0 |
| S7 暖实例回收（间隔 600ms，阈值 400ms） | 按量：4 次请求 **4 次冷启动**；预置 1 实例：0 次冷启动，8~12 ms |
| S8 timeout=800ms 重试 1 次 | 成功率 **20%**，平台 200 次调用；重试 2 次成功率 100% 但 **280 次调用（2.8 倍）**；timeout=3000ms 不重试 100 次调用 100% |
| S10 HTTP `/notify`（预置 4 + 并发 10） | 三次 curl 分别 13.09 / 8.65 / 9.14 ms，`X-Faas-Cold: 0` |

数据来自 Apple M1 Pro（8 核）/ JDK 19.0.2，全部本机回环。完整原始输出见 `logs/bench-*.txt`。

## 说明：本地模型测的是什么

真实的 veFaaS 冷启动包含平台调度、容器/运行时拉起、函数初始化等环节。本工程用纯 JDK 写了一个函数平台模型（`FaasPlatform` + `FunctionInstance`），把每个环节的耗时显式建模，并按「内存规格 = CPU 配额」线性缩放；handler 是真实 Java 代码，线程安全实验用的是真实的并发竞态。绝对毫秒数不必照搬，同一台机器上改一个参数前后的相对差距是可比的。

```
Bench S0~S9
   ├─ FunctionInstance.boot()   冷启动：运行时 340 + 框架 600 + 连接池 160 + 模板 230 (+ 预热 620) ms，按 cpu=mem/512 缩放
   ├─ FaasPlatform.invoke()     就绪实例有空槽 → 直接用；否则按 maxInstances 扩（冷启动）；满额排队/超时
   ├─ FunctionInstance.handle() 未预热实例首请求承担懒加载；业务 8ms / cpuFactor
   └─ Handler                    safe=false: long++ ；safe=true: AtomicLong
AppServer  GET /notify  GET /stats   （JDK HttpServer，18560 端口）
JvmBootProbe  真实子进程启动耗时
```

## 目录

```
src/main/java/com/example/volcfaas/
  PlatformConfig.java   内存规格 / 预置数 / 单实例并发度 / 最大实例数 / 回收阈值 / 预热开关 / 线程安全开关
  Event.java            订单通知事件
  Handler.java          业务 handler：普通 long++ 与 AtomicLong 两种写法
  FunctionInstance.java 单实例：冷启动分阶段耗时 + 首请求懒加载 + 业务处理
  FaasPlatform.java     控制面：预置部署、按配额扩容、排队、超时、空闲回收
  AppServer.java        JDK HttpServer：/notify /stats
  Bench.java            S0~S9
  JvmBootProbe.java     被父进程拉起的真实 JVM
bench/bench.sh          编译 + 全部实验 + curl 实测，输出写入 logs/
scripts/start.sh        单起服务（18560）
scripts/stop.sh
```

## 跑起来

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 19)
./bench/bench.sh                       # 约 75 秒，输出写入 logs/bench-<时间>.txt

# 只跑某一节
java -cp out com.example.volcfaas.Bench s5

./scripts/start.sh                     # 默认 预置4 + 并发10 + 预热，部署约 2s
curl -s -D - 'http://127.0.0.1:18560/notify?order=1' | grep -i x-faas
curl -s 'http://127.0.0.1:18560/stats'
./scripts/stop.sh

# 切配置复现
PROVISIONED=0 MAX=20 CONC=1 ./scripts/start.sh     # 按量实例：请求会看到 X-Faas-Cold: 1
PREWARM=false ./scripts/start.sh                   # 预置但无预热：首批请求 ~650ms
CONC=50 SAFE=false ./scripts/start.sh              # 并发 50 + 非线程安全 handler
```

## 能直接搬走的五条

1. **1.98 秒冷启动里 JVM 只占几十毫秒**。真实子进程实测 63~67 ms，C1/SerialGC 参数无显著差异；大头是框架/Bean 初始化（613 ms）和启动预热（627 ms）。优化方向是「不让它冷」而不是调 JVM 参数。
2. **预置实例消除的是「创建」成本，启动预热消除的是「首请求」成本**。只开预置不预热，P99 仍要 659.7 ms；两个都开才是 30 ms 级别。预置的代价是部署期 2 秒 + 按实例时长计费（以官网计费为准）。
3. **内存规格就是 CPU 配额**。128MB 冷启动 7.9 秒、热调用 P99 179.9 ms；1024MB 分别是 1.0 秒和 25.5 ms。Java 函数从 512MB 起步通常比抠 128MB 划算。
4. **单实例并发度是免费吞吐，但有前提**。并发度 1→50，200 并发下 P99 502.9→10.8 ms、QPS 392→13493；这是 I/O 等待型 handler 的结果，CPU 密集型不会线性涨。并发度开大后必须检查 handler 的共享可变状态：16000 次调用普通 `long++` 丢了 90 次。
5. **客户端超时要大于函数冷启动，重试要有预算**。800 ms 超时下重试 1 次成功率只有 20%；重试 2 次能到 100% 但平台调用放大 2.8 倍；把超时放到 3000 ms 反而 100 次调用就够。
