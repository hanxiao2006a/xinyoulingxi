package com.xinyoulingxi.remote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.graphics.Typeface;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 心有灵犀 v1.0.1 安卓端主界面（主控 + 被控一体）。
 * 主控：登录记住（token 授权一次直连）-> 设备列表（无上限）-> 点设备开会话看画面
 *       -> 触摸按比例发 tap/swipe、key、text 命令 -> 文件选择上传。
 * 被控：注册本机 -> 开无障碍 -> 开始被控（系统截屏确认）-> CaptureService 上传帧+执行命令。
 * 热更新：GET /api/version 比对版本，有新版弹窗打开下载地址。
 * 按钮全部等分对称：每行 LinearLayout weight 均分，单按钮行拉满整行。
 * 界面用代码构建，无布局 XML，无假按钮：每个按钮都接真实功能。
 */
public class MainActivity extends Activity {

    private static final String VERSION = "1.0.1";
    private static final int REQ_PROJECTION = 1001;
    private static final int REQ_FILE = 1002;
    private static final int REQ_NOTIFICATION = 2001;
    private static final long MAX_UPLOAD_BYTES = 20L * 1024 * 1024;

    private Store store;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private LinearLayout mainPanel;
    private LinearLayout controlPanel;
    private EditText baseInput;
    private EditText userInput;
    private EditText passInput;
    private EditText deviceNameInput;
    private EditText sessionInput;
    private EditText sendTextInput;
    private TextView stateText;
    private TextView statusText;
    private LinearLayout deviceListLayout;
    private TextView controlTitle;
    private TextView frameInfo;
    private ImageView frameView;

    private String currentSessionId = "";
    private String currentDeviceName = "";
    private int frameW = 0;
    private int frameH = 0;
    private boolean framePolling = false;
    private float touchDownX = 0;
    private float touchDownY = 0;
    private long touchDownAt = 0;

    private final Runnable heartbeatRunnable = new Runnable() {
        @Override
        public void run() {
            sendHeartbeat(false);
            handler.postDelayed(this, 15000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);
        buildUi();
        loadSaved();
        requestNotificationPermission();
        handler.postDelayed(heartbeatRunnable, 3000);
        if (!store.getToken().isEmpty()) {
            setStatus("已记住登录，正在直连刷新设备…");
            refreshDevices();
        } else {
            setStatus("请填写中继地址、账号、密码后登录。登录一次后会记住，下次打开直连。");
        }
        checkUpdate(false);
        updateState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateState();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(heartbeatRunnable);
        framePolling = false;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (controlPanel.getVisibility() == View.VISIBLE) {
            disconnectSession();
        } else {
            super.onBackPressed();
        }
    }

    /** 外接键盘快捷键（真实可用）：F5 刷新设备，Ctrl+U 检查更新，Ctrl+L 聚焦账号框。 */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_F5) {
            refreshDevices();
            return true;
        }
        if (event.isCtrlPressed() && keyCode == KeyEvent.KEYCODE_U) {
            checkUpdate(true);
            return true;
        }
        if (event.isCtrlPressed() && keyCode == KeyEvent.KEYCODE_L) {
            userInput.requestFocus();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------- 界面构建（按钮等分对称） ----------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private Button btn(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        // 金光描边特效
        GradientDrawable gold = new GradientDrawable();
        gold.setColor(Color.parseColor("#2A2F5E"));
        gold.setCornerRadius(dp(12));
        gold.setStroke(dp(2), Color.parseColor("#FFD700"));
        b.setBackground(gold);
        b.setTextColor(Color.parseColor("#FFE98A"));
        b.setOnClickListener(v -> { coinSound(); listener.onClick(v); });
        return b;
    }

    // 金币音效 S9
    private void coinSound() {
        new Thread(() -> {
            try {
                ToneGenerator tg = new ToneGenerator(AudioManager.STREAM_MUSIC, 80);
                tg.startTone(ToneGenerator.TONE_PROP_BEEP, 90);
                Thread.sleep(100);
                tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 320);
                Thread.sleep(340);
                tg.release();
            } catch (Exception ignored) {}
        }).start();
    }

    /** 一行按钮等宽等高均分；只有一个按钮时拉满整行大按钮。 */
    private LinearLayout row(Button... buttons) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(6);
        r.setLayoutParams(lp);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) blp.leftMargin = dp(6);
            buttons[i].setLayoutParams(blp);
            r.addView(buttons[i]);
        }
        return r;
    }

    private TextView label(String text, float size, boolean bold) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        t.setLayoutParams(lp);
        return t;
    }

    private EditText input(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(inputType);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(6);
        e.setLayoutParams(lp);
        return e;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F2F5FA"));

        // 主面板（可滚动）
        ScrollView scroll = new ScrollView(this);
        mainPanel = new LinearLayout(this);
        mainPanel.setOrientation(LinearLayout.VERTICAL);
        mainPanel.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll.addView(mainPanel);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView title = label("心有灵犀  v" + VERSION, 24, true);
        title.setGravity(Gravity.CENTER);
        mainPanel.addView(title);
        TextView sub = label("远程控制：主控看画面操作 / 被控截屏接受操作，设备数量无上限", 13, false);
        sub.setGravity(Gravity.CENTER);
        mainPanel.addView(sub);

        stateText = label("", 13, false);
        stateText.setTextIsSelectable(true);
        mainPanel.addView(stateText);
        statusText = label("", 13, false);
        statusText.setTextColor(Color.parseColor("#1565C0"));
        statusText.setTextIsSelectable(true);
        mainPanel.addView(statusText);

        mainPanel.addView(label("中继服务器与账号", 16, true));
        baseInput = input("中继地址，如 http://192.168.1.10:8787 或 https://域名",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        mainPanel.addView(baseInput);
        userInput = input("账号", InputType.TYPE_CLASS_TEXT);
        mainPanel.addView(userInput);
        passInput = input("密码（只在登录时发送，不保存在本机）",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        mainPanel.addView(passInput);
        mainPanel.addView(row(
                btn("登录", v -> login()),
                btn("退出登录", v -> logout()),
                btn("检查更新", v -> checkUpdate(true))));

        mainPanel.addView(label("本机被控", 16, true));
        deviceNameInput = input("本机设备名（显示在设备列表里）", InputType.TYPE_CLASS_TEXT);
        mainPanel.addView(deviceNameInput);
        sessionInput = input("被控会话 session_id（一般留空，自动学习；填了则帧上传用它）",
                InputType.TYPE_CLASS_TEXT);
        mainPanel.addView(sessionInput);
        mainPanel.addView(row(
                btn("注册本机", v -> enroll()),
                btn("心跳一次", v -> sendHeartbeat(true)),
                btn("刷新设备", v -> refreshDevices())));
        mainPanel.addView(row(
                btn("无障碍设置", v -> openAccessibilitySettings()),
                btn("开始被控", v -> startControlled()),
                btn("停止被控", v -> stopControlled())));
        TextView tip = label("被控顺序：先登录 → 注册本机 → 无障碍设置里开启「心有灵犀被控执行」"
                + " → 开始被控并同意系统截屏。只开截屏不开无障碍 = 对方只能看、不能操作。", 12, false);
        mainPanel.addView(tip);

        mainPanel.addView(label("设备列表（点一台开始控制，数量无上限）", 16, true));
        deviceListLayout = new LinearLayout(this);
        deviceListLayout.setOrientation(LinearLayout.VERTICAL);
        mainPanel.addView(deviceListLayout);

        Button contactBtn = btn("联系作者", v -> contactAuthor());
        contactBtn.setOnLongClickListener(v -> {
            // 开发者文档藏在「联系作者」长按里：可复制、可系统分享。
            new AlertDialog.Builder(this)
                    .setTitle("开发者文档")
                    .setMessage(developerDoc())
                    .setPositiveButton("分享文档", (d, w) -> {
                        Intent intent = new Intent(Intent.ACTION_SEND);
                        intent.setType("text/plain");
                        intent.putExtra(Intent.EXTRA_TEXT, developerDoc());
                        startActivity(Intent.createChooser(intent, "分享开发者文档"));
                    })
                    .setNeutralButton("复制文档", (d, w) -> {
                        ClipboardManager cm =
                                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("devdoc", developerDoc()));
                        }
                        toast("开发者文档已复制");
                    })
                    .setNegativeButton("关闭", null)
                    .show();
            return true;
        });
        mainPanel.addView(row(
                btn("帮助与权限", v -> showHelp()),
                contactBtn,
                btn("分享", v -> shareApp()),
                btn("复制信息", v -> copyInfo())));

        // 控制面板（开会话后显示，画面占满剩余高度）
        controlPanel = new LinearLayout(this);
        controlPanel.setOrientation(LinearLayout.VERTICAL);
        controlPanel.setPadding(dp(12), dp(12), dp(12), dp(12));
        controlPanel.setVisibility(View.GONE);
        root.addView(controlPanel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        controlTitle = label("正在控制", 17, true);
        controlTitle.setGravity(Gravity.CENTER);
        controlPanel.addView(controlTitle);
        frameInfo = label("等待画面…（在画面上点按=点击，拖动=滑动）", 12, false);
        frameInfo.setGravity(Gravity.CENTER);
        controlPanel.addView(frameInfo);

        frameView = new ImageView(this);
        frameView.setBackgroundColor(Color.BLACK);
        frameView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        frameView.setOnTouchListener(this::onFrameTouch);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        flp.topMargin = dp(8);
        frameView.setLayoutParams(flp);
        controlPanel.addView(frameView);

        sendTextInput = input("要发送到对方输入框的文字", InputType.TYPE_CLASS_TEXT);
        controlPanel.addView(sendTextInput);
        controlPanel.addView(row(
                btn("返回键", v -> sendKey("back")),
                btn("主页", v -> sendKey("home")),
                btn("最近任务", v -> sendKey("recents"))));
        controlPanel.addView(row(
                btn("发送文字", v -> sendText()),
                btn("上传文件", v -> pickFile()),
                btn("刷新画面", v -> fetchFrameOnce())));
        controlPanel.addView(row(btn("断开并返回设备列表", v -> disconnectSession())));

        setContentView(root);
    }

    private void loadSaved() {
        baseInput.setText(store.getBase());
        userInput.setText(store.getUsername());
        String name = store.getDeviceName();
        if (name.isEmpty()) name = (Build.MANUFACTURER + " " + Build.MODEL).trim();
        deviceNameInput.setText(name);
    }

    // ---------- 状态与通用 ----------

    private void setStatus(String s) {
        statusText.setText(s);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void updateState() {
        boolean logged = !store.getToken().isEmpty();
        boolean enrolled = !store.getDeviceToken().isEmpty();
        String s = "登录：" + (logged ? "已登录（已记住，打开直连）" : "未登录")
                + "\n本机设备：" + (enrolled ? store.getDeviceId() : "未注册")
                + "\n无障碍被控执行：" + (ControlAccessibilityService.isEnabled() ? "已开启" : "未开启")
                + "\n被控截屏：" + (CaptureService.running ? "运行中" : "未运行")
                + "（" + CaptureService.lastStatus + "）";
        stateText.setText(s);
    }

    private String currentBase() {
        String base = ApiClient.normalizeBase(baseInput.getText().toString());
        if (!base.isEmpty()) {
            store.saveBase(base);
            if (!base.equals(baseInput.getText().toString().trim())) baseInput.setText(base);
        }
        return base;
    }

    private boolean requireBaseAndToken() {
        if (currentBase().isEmpty()) {
            toast("请先填写中继服务器地址");
            return false;
        }
        if (store.getToken().isEmpty()) {
            toast("请先登录");
            return false;
        }
        return true;
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATION);
        }
    }

    // ---------- 登录 / 注册 / 心跳 ----------

    private void login() {
        String base = currentBase();
        String user = userInput.getText().toString().trim();
        String pass = passInput.getText().toString();
        if (base.isEmpty() || user.isEmpty() || pass.isEmpty()) {
            toast("中继地址、账号、密码都要填");
            return;
        }
        store.saveUsername(user);
        setStatus("正在登录…");
        try {
            JSONObject body = new JSONObject();
            body.put("username", user);
            body.put("password", pass);
            ApiClient.post(base, "/api/account/login", null, body, new ApiClient.Callback() {
                @Override
                public void onOk(JSONObject json) {
                    String token = json.optString("token", "");
                    if (token.isEmpty()) {
                        setStatus("登录失败：服务器没返回 token");
                        return;
                    }
                    store.saveToken(token);
                    passInput.setText("");
                    setStatus("登录成功，已记住（下次打开直连，不用再输密码）");
                    updateState();
                    if (store.getDeviceToken().isEmpty()) {
                        enroll();
                    } else {
                        sendHeartbeat(false);
                        refreshDevices();
                    }
                }

                @Override
                public void onErr(String message) {
                    setStatus("登录失败：" + message);
                }
            });
        } catch (Exception e) {
            setStatus("登录失败：" + e.getMessage());
        }
    }

    private void logout() {
        store.clearToken();
        deviceListLayout.removeAllViews();
        setStatus("已退出登录（本机设备注册保留，重新登录后可继续被控）");
        updateState();
    }

    private void enroll() {
        if (!requireBaseAndToken()) return;
        String name = deviceNameInput.getText().toString().trim();
        if (name.isEmpty()) name = (Build.MANUFACTURER + " " + Build.MODEL).trim();
        store.saveDeviceName(name);
        setStatus("正在注册本机为被控设备…");
        try {
            JSONObject body = new JSONObject();
            body.put("name", name);
            body.put("platform", "android");
            ApiClient.post(currentBase(), "/api/device/enroll", store.getToken(), body,
                    new ApiClient.Callback() {
                        @Override
                        public void onOk(JSONObject json) {
                            String deviceId = json.optString("device_id", "");
                            String deviceToken = json.optString("device_token", "");
                            if (deviceId.isEmpty() || deviceToken.isEmpty()) {
                                setStatus("注册失败：服务器没返回 device_id/device_token");
                                return;
                            }
                            store.saveDevice(deviceId, deviceToken);
                            setStatus("本机注册成功，设备ID：" + deviceId);
                            updateState();
                            sendHeartbeat(false);
                            refreshDevices();
                        }

                        @Override
                        public void onErr(String message) {
                            setStatus("注册本机失败：" + message);
                        }
                    });
        } catch (Exception e) {
            setStatus("注册本机失败：" + e.getMessage());
        }
    }

    private void sendHeartbeat(boolean manual) {
        String base = store.getBase();
        String deviceToken = store.getDeviceToken();
        if (base.isEmpty() || deviceToken.isEmpty()) {
            if (manual) toast("先登录并注册本机，才能发心跳");
            return;
        }
        try {
            JSONObject body = new JSONObject();
            body.put("device_token", deviceToken);
            ApiClient.post(base, "/api/device/heartbeat", null, body, new ApiClient.Callback() {
                @Override
                public void onOk(JSONObject json) {
                    if (manual) setStatus("心跳成功，本机在线");
                }

                @Override
                public void onErr(String message) {
                    if (manual) setStatus("心跳失败：" + message);
                }
            });
        } catch (Exception e) {
            if (manual) setStatus("心跳失败：" + e.getMessage());
        }
    }

    // ---------- 设备列表 / 会话 / 画面 ----------

    private void refreshDevices() {
        if (!requireBaseAndToken()) return;
        setStatus("正在刷新设备列表…");
        ApiClient.get(currentBase(), "/api/devices", store.getToken(), new ApiClient.Callback() {
            @Override
            public void onOk(JSONObject json) {
                JSONArray devices = json.optJSONArray("devices");
                deviceListLayout.removeAllViews();
                if (devices == null || devices.length() == 0) {
                    deviceListLayout.addView(label("暂无设备。先在被控设备上登录并注册本机。", 13, false));
                    setStatus("设备列表为空");
                    return;
                }
                for (int i = 0; i < devices.length(); i++) {
                    JSONObject d = devices.optJSONObject(i);
                    if (d == null) continue;
                    String deviceId = d.optString("device_id", "");
                    String name = d.optString("name", deviceId);
                    String platform = d.optString("platform", "");
                    boolean online = d.optBoolean("online", false);
                    String text = (online ? "● 在线  " : "○ 离线  ") + name
                            + (platform.isEmpty() ? "" : "  [" + platform + "]")
                            + "\n" + deviceId;
                    Button b = btn(text, v -> openSession(deviceId, name, online));
                    b.setGravity(Gravity.CENTER);
                    LinearLayout deviceRow = row(b);
                    deviceRow.getLayoutParams().height = dp(64);
                    deviceListLayout.addView(deviceRow);
                }
                setStatus("共 " + devices.length() + " 台设备（无上限），点一台开始控制");
            }

            @Override
            public void onErr(String message) {
                setStatus("刷新设备失败：" + message);
            }
        });
    }

    private void openSession(String deviceId, String name, boolean online) {
        if (!requireBaseAndToken()) return;
        if (!online) toast("该设备显示离线，仍尝试开会话");
        setStatus("正在打开与「" + name + "」的会话…");
        try {
            JSONObject body = new JSONObject();
            body.put("device_id", deviceId);
            ApiClient.post(currentBase(), "/api/session/open", store.getToken(), body,
                    new ApiClient.Callback() {
                        @Override
                        public void onOk(JSONObject json) {
                            String sessionId = json.optString("session_id", "");
                            if (sessionId.isEmpty()) {
                                setStatus("开会话失败：服务器没返回 session_id");
                                return;
                            }
                            currentSessionId = sessionId;
                            currentDeviceName = name;
                            controlTitle.setText("正在控制：" + name);
                            frameInfo.setText("会话已建立，等待画面…（点按=点击，拖动=滑动）");
                            frameView.setImageBitmap(null);
                            mainPanel.setVisibility(View.GONE);
                            // 主面板的父级是 ScrollView，一并隐藏/显示见 showControlPanel
                            ((View) mainPanel.getParent()).setVisibility(View.GONE);
                            controlPanel.setVisibility(View.VISIBLE);
                            startFramePolling();
                        }

                        @Override
                        public void onErr(String message) {
                            setStatus("开会话失败：" + message);
                        }
                    });
        } catch (Exception e) {
            setStatus("开会话失败：" + e.getMessage());
        }
    }

    private void disconnectSession() {
        framePolling = false;
        currentSessionId = "";
        controlPanel.setVisibility(View.GONE);
        ((View) mainPanel.getParent()).setVisibility(View.VISIBLE);
        mainPanel.setVisibility(View.VISIBLE);
        setStatus("已断开（协议无关闭会话接口，本机停止拉画面，服务器会话按其规则过期）");
        refreshDevices();
    }

    private void startFramePolling() {
        if (framePolling) return;
        framePolling = true;
        fetchFrameLoop();
    }

    private void fetchFrameLoop() {
        if (!framePolling || currentSessionId.isEmpty()) return;
        fetchFrame(() -> handler.postDelayed(this::fetchFrameLoop, 700));
    }

    private void fetchFrameOnce() {
        if (currentSessionId.isEmpty()) {
            toast("还没打开会话");
            return;
        }
        fetchFrame(null);
    }

    private void fetchFrame(Runnable done) {
        String path = "/api/session/frame?session_id=" + ApiClient.enc(currentSessionId);
        ApiClient.get(currentBase(), path, store.getToken(), new ApiClient.Callback() {
            @Override
            public void onOk(JSONObject json) {
                String image = json.optString("image", "");
                frameW = json.optInt("w", 0);
                frameH = json.optInt("h", 0);
                if (image.isEmpty()) {
                    frameInfo.setText("等待对方画面…（对方需点「开始被控」并同意截屏）");
                } else {
                    try {
                        String b64 = image;
                        int comma = b64.indexOf(',');
                        if (b64.startsWith("data:") && comma > 0) b64 = b64.substring(comma + 1);
                        byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                        Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                        if (bmp != null) {
                            if (frameW <= 0) frameW = bmp.getWidth();
                            if (frameH <= 0) frameH = bmp.getHeight();
                            frameView.setImageBitmap(bmp);
                            frameInfo.setText(currentDeviceName + " 画面 " + frameW + "x" + frameH
                                    + "（点按=点击，拖动=滑动）");
                        } else {
                            frameInfo.setText("画面解码失败");
                        }
                    } catch (Exception e) {
                        frameInfo.setText("画面解码失败：" + e.getMessage());
                    }
                }
                if (done != null) done.run();
            }

            @Override
            public void onErr(String message) {
                frameInfo.setText("拉画面失败：" + message);
                if (done != null) done.run();
            }
        });
    }

    // ---------- 触摸 -> 命令 ----------

    /** 把触摸点换算成画面内 0~1 比例（扣除 FIT_CENTER 的黑边），超界返回 null。 */
    private float[] toRatio(float x, float y) {
        int vw = frameView.getWidth();
        int vh = frameView.getHeight();
        if (vw <= 0 || vh <= 0 || frameW <= 0 || frameH <= 0) return null;
        float scale = Math.min((float) vw / frameW, (float) vh / frameH);
        float dw = frameW * scale;
        float dh = frameH * scale;
        float ox = (vw - dw) / 2f;
        float oy = (vh - dh) / 2f;
        float rx = (x - ox) / dw;
        float ry = (y - oy) / dh;
        if (rx < 0 || rx > 1 || ry < 0 || ry > 1) return null;
        return new float[]{rx, ry};
    }

    private boolean onFrameTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = event.getX();
                touchDownY = event.getY();
                touchDownAt = System.currentTimeMillis();
                return true;
            case MotionEvent.ACTION_UP: {
                float[] start = toRatio(touchDownX, touchDownY);
                float[] end = toRatio(event.getX(), event.getY());
                if (start == null || end == null) {
                    toast("请点在画面范围内");
                    return true;
                }
                double dist = Math.hypot(event.getX() - touchDownX, event.getY() - touchDownY);
                try {
                    JSONObject payload = new JSONObject();
                    if (dist < dp(24)) {
                        payload.put("x", (double) end[0]);
                        payload.put("y", (double) end[1]);
                        payload.put("px", Math.round(end[0] * frameW));
                        payload.put("py", Math.round(end[1] * frameH));
                        payload.put("frame_w", frameW);
                        payload.put("frame_h", frameH);
                        sendCommand("tap", payload);
                    } else {
                        payload.put("x1", (double) start[0]);
                        payload.put("y1", (double) start[1]);
                        payload.put("x2", (double) end[0]);
                        payload.put("y2", (double) end[1]);
                        payload.put("duration_ms",
                                Math.max(80, System.currentTimeMillis() - touchDownAt));
                        payload.put("frame_w", frameW);
                        payload.put("frame_h", frameH);
                        sendCommand("swipe", payload);
                    }
                } catch (Exception e) {
                    toast("发送操作失败：" + e.getMessage());
                }
                return true;
            }
            default:
                return true;
        }
    }

    private void sendCommand(String type, JSONObject payload) {
        if (currentSessionId.isEmpty()) {
            toast("还没打开会话");
            return;
        }
        try {
            JSONObject body = new JSONObject();
            body.put("session_id", currentSessionId);
            body.put("type", type);
            body.put("payload", payload);
            ApiClient.post(currentBase(), "/api/command", store.getToken(), body,
                    new ApiClient.Callback() {
                        @Override
                        public void onOk(JSONObject json) {
                            frameInfo.setText("已发送 " + type + " 命令");
                        }

                        @Override
                        public void onErr(String message) {
                            frameInfo.setText("命令发送失败：" + message);
                        }
                    });
        } catch (Exception e) {
            toast("命令发送失败：" + e.getMessage());
        }
    }

    private void sendKey(String key) {
        try {
            JSONObject payload = new JSONObject();
            payload.put("key", key);
            sendCommand("key", payload);
        } catch (Exception e) {
            toast("发送失败：" + e.getMessage());
        }
    }

    private void sendText() {
        String text = sendTextInput.getText().toString();
        if (text.isEmpty()) {
            toast("先输入要发送的文字");
            return;
        }
        try {
            JSONObject payload = new JSONObject();
            payload.put("text", text);
            sendCommand("text", payload);
        } catch (Exception e) {
            toast("发送失败：" + e.getMessage());
        }
    }

    // ---------- 文件上传 ----------

    private void pickFile() {
        if (currentSessionId.isEmpty()) {
            toast("先打开一个设备会话，再上传文件");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_FILE);
    }

    private void uploadFile(Uri uri) {
        String sessionId = currentSessionId;
        String base = currentBase();
        String token = store.getToken();
        frameInfo.setText("正在读取并上传文件…");
        new Thread(() -> {
            try {
                String name = queryDisplayName(uri);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IllegalStateException("打不开所选文件");
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    long total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_UPLOAD_BYTES) {
                            throw new IllegalStateException(
                                    "文件超过 20MB。协议是单次 JSON base64 上传，超大文件会爆内存，"
                                            + "请先压缩或拆分（诚实限制，见帮助）");
                        }
                        baos.write(buf, 0, n);
                    }
                }
                JSONObject body = new JSONObject();
                body.put("session_id", sessionId);
                body.put("name", name);
                body.put("data", Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP));
                ApiClient.post(base, "/api/file/upload", token, body,
                        new ApiClient.Callback() {
                            @Override
                            public void onOk(JSONObject json) {
                                frameInfo.setText("文件已上传：" + name);
                                toast("文件已上传：" + name);
                            }

                            @Override
                            public void onErr(String message) {
                                frameInfo.setText("文件上传失败：" + message);
                            }
                        });
            } catch (Exception e) {
                handler.post(() -> frameInfo.setText("文件上传失败：" + e.getMessage()));
            }
        }, "xinyoulingxi-upload").start();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = c.getString(idx);
                    if (name != null && !name.isEmpty()) return name;
                }
            }
        } catch (Exception ignored) {
        }
        return "upload.bin";
    }

    // ---------- 被控 ----------

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            toast("找到「心有灵犀被控执行」并开启，回来后状态会更新");
        } catch (Exception e) {
            toast("打不开无障碍设置：" + e.getMessage());
        }
    }

    private void startControlled() {
        if (currentBase().isEmpty()) {
            toast("请先填写中继服务器地址");
            return;
        }
        if (store.getDeviceToken().isEmpty()) {
            toast("请先登录并点「注册本机」");
            return;
        }
        if (CaptureService.running) {
            toast("被控已经在运行");
            return;
        }
        if (!ControlAccessibilityService.isEnabled()) {
            toast("提醒：无障碍未开启，对方只能看画面、不能操作。可先去无障碍设置开启");
        }
        MediaProjectionManager mpm =
                (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION);
    }

    private void stopControlled() {
        stopService(new Intent(this, CaptureService.class));
        setStatus("已停止被控截屏（无障碍开关仍在系统设置里，可自行关闭）");
        handler.postDelayed(this::updateState, 500);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PROJECTION) {
            if (resultCode != RESULT_OK || data == null) {
                setStatus("你取消了截屏授权，被控未启动");
                return;
            }
            Intent svc = new Intent(this, CaptureService.class);
            svc.putExtra(CaptureService.EXTRA_BASE, currentBase());
            svc.putExtra(CaptureService.EXTRA_DEVICE_ID, store.getDeviceId());
            svc.putExtra(CaptureService.EXTRA_DEVICE_TOKEN, store.getDeviceToken());
            svc.putExtra(CaptureService.EXTRA_SESSION_ID,
                    sessionInput.getText().toString().trim());
            svc.putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode);
            svc.putExtra(CaptureService.EXTRA_PROJECTION_DATA, data);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svc);
            } else {
                startService(svc);
            }
            setStatus("被控启动中：截屏上传 + 等待远程操作，通知栏可看到运行状态");
            handler.postDelayed(this::updateState, 1000);
        } else if (requestCode == REQ_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                uploadFile(data.getData());
            }
        }
    }

    // ---------- 热更新 ----------

    private void checkUpdate(boolean manual) {
        String base = store.getBase();
        if (base.isEmpty()) base = currentBase();
        if (base.isEmpty()) {
            if (manual) toast("先填写中继地址，才能检查更新");
            return;
        }
        ApiClient.get(base, "/api/version", null, new ApiClient.Callback() {
            @Override
            public void onOk(JSONObject json) {
                String latest = json.optString("version", "");
                String url = json.optString("android_url", "");
                String notes = json.optString("notes", "");
                if (latest.isEmpty()) {
                    if (manual) setStatus("检查更新：服务器没返回版本号");
                    return;
                }
                if (isNewer(latest, VERSION)) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("发现新版本 v" + latest + "（当前 v" + VERSION + "）")
                            .setMessage(notes.isEmpty() ? "有新版本可下载。" : notes)
                            .setPositiveButton("打开下载", (d, w) -> {
                                if (url.isEmpty()) {
                                    toast("服务器没给 android_url 下载地址");
                                } else {
                                    try {
                                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                                    } catch (Exception e) {
                                        toast("打开下载失败：" + e.getMessage());
                                    }
                                }
                            })
                            .setNegativeButton("稍后", null)
                            .show();
                } else if (manual) {
                    setStatus("已是最新版本 v" + VERSION + "（服务器 v" + latest + "）");
                    toast("已是最新版本");
                }
            }

            @Override
            public void onErr(String message) {
                if (manual) setStatus("检查更新失败：" + message);
            }
        });
    }

    private boolean isNewer(String latest, String current) {
        int[] a = parseVersion(latest);
        int[] b = parseVersion(current);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private int[] parseVersion(String v) {
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        String[] parts = s.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (Exception e) {
                out[i] = 0;
            }
        }
        return out;
    }

    // ---------- 帮助 / 联系作者 / 分享 ----------

    private void showHelp() {
        String text = "【怎么用】\n"
                + "主控：填中继地址 → 登录（记住后打开直连）→ 设备列表点一台 → 看画面，"
                + "点按=点击、拖动=滑动，底部按钮发返回/主页/最近任务/文字/文件。\n"
                + "被控：登录 → 注册本机 → 无障碍设置开启「心有灵犀被控执行」→ 开始被控并同意截屏。\n\n"
                + "【权限说明】\n"
                + "· 联网：连接中继服务器。\n"
                + "· 截屏（MediaProjection）：每次开始被控系统都会弹窗确认，App 不能偷偷截；"
                + "运行期间通知栏常驻。\n"
                + "· 无障碍：只用来执行远程点击/滑动/按键/填字，不采集屏幕文字上传；"
                + "在系统设置里关掉即立即停止远程操作。\n"
                + "· 通知：显示被控运行状态，可拒绝。\n"
                + "· 文件：只读你亲手选中的那个文件上传，不扫相册不扫存储。\n\n"
                + "【快捷键（外接键盘）】F5 刷新设备；Ctrl+U 检查更新；Ctrl+L 聚焦账号；返回键退出控制画面。\n\n"
                + "【诚实限制】\n"
                + "· 画面是 JPEG 帧轮询（约 2 帧/秒），不是 WebRTC 实时视频，有延迟，别指望打游戏。\n"
                + "· 文件单次 JSON base64 上传，上限 20MB。\n"
                + "· 中继填 http 时密码/token 明文传输，公网请用 https。\n"
                + "· 部分国产系统会杀后台，被控前请把本 App 设为电池不优化/自启动允许。\n"
                + "· 锁屏、银行类 App 的安全页面系统不让截屏/操作，这是安卓系统限制。";
        new AlertDialog.Builder(this)
                .setTitle("帮助与权限说明")
                .setMessage(text)
                .setPositiveButton("知道了", null)
                .show();
    }

    private void contactAuthor() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("qq", "710013903"));
        toast("作者 QQ 710013903 已复制（长按此按钮看开发者文档）");
    }

    private String developerDoc() {
        return "心有灵犀安卓端开发者文档\n"
                + "版本 v" + VERSION + "（纯 Java，免 Kotlin，无第三方依赖）\n\n"
                + "开发进度：\n"
                + "v1.0.1 改名版：软件名更正为心有灵犀（xinyoulingxi），功能同 v1.0.0：登录记住直连、设备注册/心跳、设备列表无上限、"
                + "开会话拉帧、触摸比例 tap/swipe、key/text 命令、文件上传(<=20MB)、"
                + "MediaProjection 截屏上传帧、无障碍执行命令、热更新检查、按钮等分对称。\n\n"
                + "协议：中继 HTTP JSON，base 可填，接口见 ApiClient 注释与 README。\n"
                + "作者 QQ：710013903";
    }

    private void shareApp() {
        String text = "心有灵犀 v" + VERSION + " 远程控制（安卓端）\n"
                + "中继地址：" + (store.getBase().isEmpty() ? "（未填写）" : store.getBase()) + "\n"
                + "作者 QQ：710013903";
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, text);
        startActivity(Intent.createChooser(intent, "分享心有灵犀"));
    }

    private void copyInfo() {
        String text = "心有灵犀 v" + VERSION
                + "\n中继地址：" + store.getBase()
                + "\n账号：" + store.getUsername()
                + "\n本机设备ID：" + store.getDeviceId()
                + "\n无障碍：" + (ControlAccessibilityService.isEnabled() ? "已开启" : "未开启")
                + "\n被控：" + CaptureService.lastStatus;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("xinyoulingxi", text));
        toast("信息已复制（不含密码/token）");
    }
}
