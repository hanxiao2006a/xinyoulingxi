package com.xingyoulingqi.remote;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 中继 HTTP JSON 客户端。协议（base 可填，如 http://192.168.1.10:8787 或 https://域名）：
 *   POST /api/account/login   {username,password}            -> {token}
 *   POST /api/device/enroll   Bearer账号token {name,platform:"android"} -> {device_id,device_token}
 *   POST /api/device/heartbeat {device_token}
 *   GET  /api/devices         Bearer -> {devices:[{device_id,name,platform,online}]}
 *   POST /api/session/open    Bearer {device_id}              -> {session_id}
 *   POST /api/command         Bearer {session_id,type,payload}
 *   GET  /api/session/frame?session_id=  Bearer -> {image(base64),w,h}
 *   POST /api/device/frame    {device_token,session_id,image,w,h}
 *   GET  /api/device/commands?device_id=&device_token= -> {commands:[{id,type,payload}]}
 *   POST /api/file/upload     Bearer {session_id,name,data(base64)}
 *   GET  /api/version         -> {version,android_url,notes}
 * 无第三方依赖：HttpURLConnection + org.json。
 */
public final class ApiClient {

    public interface Callback {
        void onOk(JSONObject json);
        void onErr(String message);
    }

    private static final ExecutorService POOL = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ApiClient() {
    }

    public static String normalizeBase(String base) {
        if (base == null) return "";
        String b = base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (!b.isEmpty() && !b.startsWith("http://") && !b.startsWith("https://")) {
            b = "http://" + b;
        }
        return b;
    }

    public static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    public static void post(String base, String path, String bearerToken, JSONObject body, Callback cb) {
        POOL.execute(() -> {
            try {
                JSONObject r = postSync(base, path, bearerToken, body);
                MAIN.post(() -> cb.onOk(r));
            } catch (Exception e) {
                String m = friendly(e);
                MAIN.post(() -> cb.onErr(m));
            }
        });
    }

    public static void get(String base, String path, String bearerToken, Callback cb) {
        POOL.execute(() -> {
            try {
                JSONObject r = getSync(base, path, bearerToken);
                MAIN.post(() -> cb.onOk(r));
            } catch (Exception e) {
                String m = friendly(e);
                MAIN.post(() -> cb.onErr(m));
            }
        });
    }

    public static JSONObject postSync(String base, String path, String bearerToken, JSONObject body) throws Exception {
        return requestSync("POST", base, path, bearerToken, body);
    }

    public static JSONObject getSync(String base, String path, String bearerToken) throws Exception {
        return requestSync("GET", base, path, bearerToken, null);
    }

    private static JSONObject requestSync(String method, String base, String path,
                                          String bearerToken, JSONObject body) throws Exception {
        String b = normalizeBase(base);
        if (b.isEmpty()) throw new IllegalArgumentException("请先填写中继服务器地址");
        HttpURLConnection conn = (HttpURLConnection) new URL(b + path).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Accept", "application/json");
        if (bearerToken != null && !bearerToken.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if ("POST".equals(method)) {
            byte[] bytes = (body == null ? "{}" : body.toString()).getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String text = readAll(in);
        conn.disconnect();
        JSONObject json;
        if (text == null || text.trim().isEmpty()) {
            json = new JSONObject();
        } else {
            try {
                json = new JSONObject(text);
            } catch (Exception notJson) {
                throw new IllegalStateException("服务器返回非 JSON（HTTP " + code + "）：" + trim(text, 200));
            }
        }
        if (code >= 400) {
            String msg = json.optString("error", "");
            if (msg.isEmpty()) msg = json.optString("message", "");
            if (msg.isEmpty()) msg = "HTTP " + code;
            throw new IllegalStateException(msg);
        }
        return json;
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
        }
        return sb.toString();
    }

    private static String trim(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static String friendly(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        return m;
    }
}
