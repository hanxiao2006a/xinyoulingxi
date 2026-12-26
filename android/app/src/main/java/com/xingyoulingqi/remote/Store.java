package com.xingyoulingqi.remote;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 本机持久化（SharedPreferences 私有模式）。
 * 登录记住 = 记住账号 token，授权一次后打开直连，不再输密码；
 * 不保存明文密码。token 失效时需重新登录。
 * device_id / device_token = 本机被控身份，注册一次长期复用。
 */
public final class Store {
    private static final String FILE = "xingyoulingqi";

    private final SharedPreferences sp;

    public Store(Context ctx) {
        sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public String getBase() { return sp.getString("base", ""); }
    public String getUsername() { return sp.getString("username", ""); }
    public String getToken() { return sp.getString("token", ""); }
    public String getDeviceId() { return sp.getString("device_id", ""); }
    public String getDeviceToken() { return sp.getString("device_token", ""); }
    public String getDeviceName() { return sp.getString("device_name", ""); }

    public void saveBase(String v) { sp.edit().putString("base", v).apply(); }
    public void saveUsername(String v) { sp.edit().putString("username", v).apply(); }
    public void saveToken(String v) { sp.edit().putString("token", v).apply(); }
    public void saveDeviceName(String v) { sp.edit().putString("device_name", v).apply(); }

    public void saveDevice(String deviceId, String deviceToken) {
        sp.edit().putString("device_id", deviceId)
                .putString("device_token", deviceToken).apply();
    }

    public void clearToken() { sp.edit().remove("token").apply(); }
}
