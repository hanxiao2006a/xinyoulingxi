package com.xingyoulingqi.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 被控截屏服务（前台服务，通知栏常驻，用户随时可见可停）。
 * 职责：
 *   1. MediaProjection 截屏 -> 缩到宽<=720 -> JPEG -> base64
 *      POST /api/device/frame {device_token,session_id,image,w,h}（约 2 帧/秒）
 *   2. 轮询 GET /api/device/commands?device_id=&device_token=
 *      -> 交 ControlAccessibilityService 执行 tap/swipe/key/text
 *   3. 每 15 秒 POST /api/device/heartbeat {device_token} 保持在线
 *
 * session_id 说明：协议里被控端没有专门接口得知当前会话 id，
 * 本服务从命令的 session_id 字段或 payload.session_id 里学习并记住；
 * 还没学到时先传空字符串，由中继按 device_token 路由（见 README 诚实限制）。
 * 主界面也可手动填 session_id 传入。
 */
public class CaptureService extends Service {

    public static final String EXTRA_BASE = "base";
    public static final String EXTRA_DEVICE_ID = "device_id";
    public static final String EXTRA_DEVICE_TOKEN = "device_token";
    public static final String EXTRA_SESSION_ID = "session_id";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_PROJECTION_DATA = "projection_data";

    private static final String CHANNEL_ID = "xingyoulingqi_capture";
    private static final int NOTIFY_ID = 1001;
    private static final long FRAME_INTERVAL_MS = 500;
    private static final int MAX_WIDTH = 720;
    private static final int JPEG_QUALITY = 60;

    public static volatile boolean running = false;
    public static volatile String lastStatus = "未启动";

    private String base = "";
    private String deviceId = "";
    private String deviceToken = "";
    private volatile String sessionId = "";

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private Handler readerHandler;
    private PowerManager.WakeLock wakeLock;

    private final ExecutorService uploadPool = Executors.newSingleThreadExecutor();
    private final AtomicBoolean uploading = new AtomicBoolean(false);
    private volatile boolean loopAlive = false;
    private Thread commandThread;
    private long lastFrameAt = 0;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        base = str(intent.getStringExtra(EXTRA_BASE));
        deviceId = str(intent.getStringExtra(EXTRA_DEVICE_ID));
        deviceToken = str(intent.getStringExtra(EXTRA_DEVICE_TOKEN));
        sessionId = str(intent.getStringExtra(EXTRA_SESSION_ID));
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = intent.getParcelableExtra(EXTRA_PROJECTION_DATA);

        startForegroundWithNotification();

        if (data == null) {
            lastStatus = "启动失败：没有截屏授权数据";
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(resultCode, data);
            // Android 14 要求创建 VirtualDisplay 前先注册回调。
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    lastStatus = "系统已停止截屏授权";
                    stopSelf();
                }
            }, new Handler(Looper.getMainLooper()));
            startCapture();
        } catch (Exception e) {
            lastStatus = "截屏启动失败：" + e.getMessage();
            stopSelf();
            return START_NOT_STICKY;
        }

        acquireWakeLock();
        running = true;
        lastStatus = "被控运行中（截屏上传+命令轮询）";
        startCommandLoop();
        return START_NOT_STICKY;
    }

    private void startCapture() {
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        int sw = dm.widthPixels;
        int sh = dm.heightPixels;
        float scale = sw > MAX_WIDTH ? (float) MAX_WIDTH / sw : 1f;
        int w = Math.max(2, Math.round(sw * scale)) & ~1;
        int h = Math.max(2, Math.round(sh * scale)) & ~1;

        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        readerHandler = new Handler(Looper.getMainLooper());
        imageReader.setOnImageAvailableListener(reader -> {
            long now = System.currentTimeMillis();
            if (now - lastFrameAt < FRAME_INTERVAL_MS) {
                Image skip = reader.acquireLatestImage();
                if (skip != null) skip.close();
                return;
            }
            Image image = reader.acquireLatestImage();
            if (image == null) return;
            lastFrameAt = now;
            try {
                Bitmap bmp = imageToBitmap(image);
                if (bmp != null) uploadFrame(bmp);
            } catch (Exception e) {
                lastStatus = "截帧失败：" + e.getMessage();
            } finally {
                image.close();
            }
        }, readerHandler);

        virtualDisplay = projection.createVirtualDisplay(
                "xingyoulingqi", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, readerHandler);
    }

    private Bitmap imageToBitmap(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int rowPadding = rowStride - pixelStride * image.getWidth();
        int bmpWidth = image.getWidth() + rowPadding / pixelStride;
        Bitmap full = Bitmap.createBitmap(bmpWidth, image.getHeight(), Bitmap.Config.ARGB_8888);
        full.copyPixelsFromBuffer(buffer);
        if (bmpWidth == image.getWidth()) return full;
        Bitmap cropped = Bitmap.createBitmap(full, 0, 0, image.getWidth(), image.getHeight());
        full.recycle();
        return cropped;
    }

    private void uploadFrame(Bitmap bmp) {
        if (!uploading.compareAndSet(false, true)) {
            bmp.recycle();
            return; // 上一帧还没传完就丢弃本帧，保证画面新鲜不堆积。
        }
        uploadPool.execute(() -> {
            try {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos);
                String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                JSONObject body = new JSONObject();
                body.put("device_token", deviceToken);
                body.put("session_id", sessionId);
                body.put("image", b64);
                body.put("w", bmp.getWidth());
                body.put("h", bmp.getHeight());
                ApiClient.postSync(base, "/api/device/frame", null, body);
                lastStatus = "被控运行中，画面上传正常";
            } catch (Exception e) {
                lastStatus = "画面上传失败：" + e.getMessage();
            } finally {
                bmp.recycle();
                uploading.set(false);
            }
        });
    }

    private void startCommandLoop() {
        loopAlive = true;
        commandThread = new Thread(() -> {
            int tick = 0;
            while (loopAlive) {
                try {
                    String path = "/api/device/commands?device_id=" + ApiClient.enc(deviceId)
                            + "&device_token=" + ApiClient.enc(deviceToken);
                    JSONObject r = ApiClient.getSync(base, path, null);
                    JSONArray cmds = r.optJSONArray("commands");
                    if (cmds != null) {
                        for (int i = 0; i < cmds.length(); i++) {
                            executeCommand(cmds.optJSONObject(i));
                        }
                    }
                    if (tick % 15 == 0) heartbeat();
                    tick++;
                } catch (Exception e) {
                    lastStatus = "命令轮询失败：" + e.getMessage();
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "xingyoulingqi-commands");
        commandThread.start();
    }

    private void heartbeat() {
        try {
            JSONObject body = new JSONObject();
            body.put("device_token", deviceToken);
            ApiClient.postSync(base, "/api/device/heartbeat", null, body);
        } catch (Exception ignored) {
            // 心跳失败不打断命令轮询，下一轮再试。
        }
    }

    private void executeCommand(JSONObject cmd) {
        if (cmd == null) return;
        JSONObject payload = cmd.optJSONObject("payload");
        if (payload == null) payload = new JSONObject();
        // 学习当前会话 id，供帧上传使用。
        String sid = cmd.optString("session_id", "");
        if (sid.isEmpty()) sid = payload.optString("session_id", "");
        if (!sid.isEmpty()) sessionId = sid;

        String type = cmd.optString("type", "");
        ControlAccessibilityService svc = ControlAccessibilityService.getInstance();
        switch (type) {
            case "tap":
            case "mouse": // 兼容主控端 mouse 类型，按点击执行
                if (svc != null) svc.tap(payload.optDouble("x", 0), payload.optDouble("y", 0));
                else lastStatus = "收到点击命令但无障碍未开启，无法执行";
                break;
            case "swipe":
                if (svc != null) {
                    svc.swipe(payload.optDouble("x1", 0), payload.optDouble("y1", 0),
                            payload.optDouble("x2", 0), payload.optDouble("y2", 0),
                            payload.optLong("duration_ms", 300));
                } else {
                    lastStatus = "收到滑动命令但无障碍未开启，无法执行";
                }
                break;
            case "key":
                if (svc != null) svc.globalKey(payload.optString("key", ""));
                else lastStatus = "收到按键命令但无障碍未开启，无法执行";
                break;
            case "text":
                if (svc != null) svc.inputText(payload.optString("text", ""));
                else lastStatus = "收到文字命令但无障碍未开启，无法执行";
                break;
            case "session_start":
                // 仅用于学习 session_id（上面已处理），无其它动作。
                lastStatus = "会话已建立，等待操作";
                break;
            default:
                lastStatus = "收到未知命令类型：" + type;
                break;
        }
    }

    private void startForegroundWithNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "星有灵奇被控截屏", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("被控截屏运行期间常驻显示，点开可回到 App 停止");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("星有灵奇被控运行中")
                .setContentText("正在上传本机画面并等待远程操作，点开可停止")
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFY_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFY_ID, notification);
        }
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "xingyoulingqi:capture");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(4 * 60 * 60 * 1000L); // 最长 4 小时，防忘记停止耗电
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        loopAlive = false;
        running = false;
        if (commandThread != null) commandThread.interrupt();
        if (virtualDisplay != null) virtualDisplay.release();
        if (imageReader != null) imageReader.close();
        if (projection != null) projection.stop();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        uploadPool.shutdownNow();
        lastStatus = "已停止被控";
        super.onDestroy();
    }

    private static String str(String s) {
        return s == null ? "" : s;
    }
}
