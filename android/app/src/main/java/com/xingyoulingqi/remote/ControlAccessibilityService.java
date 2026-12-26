package com.xingyoulingqi.remote;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Path;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 被控执行：把中继下发的命令在本机真正执行。
 *   tap   {x,y}        x/y 为 0~1 比例（也兼容 >1 的像素坐标）
 *   swipe {x1,y1,x2,y2,duration_ms}
 *   key   {key:"back"|"home"|"recents"|"notifications"|"quick_settings"|"power_dialog"}
 *   text  {text}       填入当前焦点输入框（无焦点时走剪贴板粘贴）
 * 必须由用户在系统「无障碍」设置里手动开启，App 无法自行开启；
 * 用户关掉开关，本服务立即失效，远程操作随之停止。
 */
public class ControlAccessibilityService extends AccessibilityService {

    private static volatile ControlAccessibilityService instance;

    public static ControlAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isEnabled() {
        return instance != null;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 只执行命令，不采集/不上报屏幕内容。
    }

    @Override
    public void onInterrupt() {
    }

    private float toPxX(double v) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return v <= 1.0 ? (float) (v * dm.widthPixels) : (float) v;
    }

    private float toPxY(double v) {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return v <= 1.0 ? (float) (v * dm.heightPixels) : (float) v;
    }

    public boolean tap(double x, double y) {
        Path path = new Path();
        path.moveTo(toPxX(x), toPxY(y));
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60))
                .build();
        return dispatchGesture(gesture, null, null);
    }

    public boolean swipe(double x1, double y1, double x2, double y2, long durationMs) {
        long dur = Math.max(80, Math.min(2000, durationMs <= 0 ? 300 : durationMs));
        Path path = new Path();
        path.moveTo(toPxX(x1), toPxY(y1));
        path.lineTo(toPxX(x2), toPxY(y2));
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, dur))
                .build();
        return dispatchGesture(gesture, null, null);
    }

    public boolean globalKey(String key) {
        if (key == null) return false;
        switch (key) {
            case "back":
                return performGlobalAction(GLOBAL_ACTION_BACK);
            case "home":
                return performGlobalAction(GLOBAL_ACTION_HOME);
            case "recents":
                return performGlobalAction(GLOBAL_ACTION_RECENTS);
            case "notifications":
                return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
            case "quick_settings":
                return performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS);
            case "power_dialog":
                return performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
            default:
                return false;
        }
    }

    public boolean inputText(String text) {
        if (text == null) return false;
        AccessibilityNodeInfo focus = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focus != null) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            boolean ok = focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            if (!ok) {
                // 某些输入框不支持直接设文本：走剪贴板 + 粘贴。
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("xingyoulingqi", text));
                    ok = focus.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                }
            }
            focus.recycle();
            return ok;
        }
        return false;
    }
}
