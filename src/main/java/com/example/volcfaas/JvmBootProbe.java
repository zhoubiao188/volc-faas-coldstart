package com.example.volcfaas;

import java.util.HashMap;
import java.util.regex.Pattern;

/** 被父进程拉起的真实 JVM：加载一批常用类、编译正则、建一个小 Map 后打印 BOOT_OK 退出 */
public final class JvmBootProbe {
    public static void main(String[] args) throws Exception {
        String[] classes = {
                "java.sql.DriverManager", "javax.xml.parsers.DocumentBuilderFactory",
                "java.util.regex.Pattern", "java.net.http.HttpClient",
                "java.util.zip.Deflater", "java.util.logging.Logger",
                "java.text.SimpleDateFormat", "java.util.concurrent.ConcurrentHashMap"
        };
        for (String c : classes) Class.forName(c);
        Pattern p = Pattern.compile("^order-(\\d{1,8})-(\\w+)$");
        for (int i = 0; i < 20; i++) {
            if (!p.matcher("order-123-abc").find()) throw new IllegalStateException();
        }
        HashMap<String, Integer> m = new HashMap<>();
        for (int i = 0; i < 5000; i++) m.put("k" + i, i);
        System.out.println("BOOT_OK " + m.size());
    }
}
