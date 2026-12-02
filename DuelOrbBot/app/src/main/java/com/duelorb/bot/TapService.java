package com.duelorb.bot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;

/**
 * 접근성 서비스. 화면 내용은 읽지 않고, 오직 지정한 좌표를 탭하는 데에만 쓴다.
 * 설정 > 접근성 에서 켜야 한다.
 */
public class TapService extends AccessibilityService {

    private static volatile TapService instance;

    public static boolean isRunning() {
        return instance != null;
    }

    /** 실제 화면 픽셀 좌표를 탭한다. 서비스가 꺼져 있으면 false. */
    public static boolean tap(float x, float y) {
        TapService s = instance;
        if (s == null) return false;
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60))
                .build();
        return s.dispatchGesture(gesture, null, null);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 화면 내용은 사용하지 않는다.
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }
}
