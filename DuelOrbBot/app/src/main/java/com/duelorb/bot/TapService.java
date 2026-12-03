package com.duelorb.bot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

import java.util.concurrent.Executor;

/**
 * Accessibility bridge for taps and Android 11+ screenshots.
 * The screenshot API is independent of the MediaProjection token used by the
 * system screen recorder.
 */
public class TapService extends AccessibilityService {

    public interface ScreenshotCallback {
        void onSuccess(Bitmap bitmap);
        void onFailure(int errorCode);
    }

    private static volatile TapService instance;

    public static boolean isRunning() {
        return instance != null;
    }

    public static boolean tap(float x, float y) {
        TapService service = instance;
        if (service == null) return false;
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60))
                .build();
        return service.dispatchGesture(gesture, null, null);
    }

    /** Sends several distinct short taps as one accessibility gesture. */
    public static boolean tapSequence(float[] xs, float[] ys, long gapMs) {
        TapService service = instance;
        if (service == null || xs == null || ys == null || xs.length == 0 || ys.length == 0) {
            return false;
        }
        int count = Math.min(Math.min(xs.length, ys.length), GestureDescription.getMaxStrokeCount());
        GestureDescription.Builder builder = new GestureDescription.Builder();
        for (int i = 0; i < count; i++) {
            Path path = new Path();
            path.moveTo(xs[i], ys[i]);
            builder.addStroke(new GestureDescription.StrokeDescription(
                    path, Math.max(0, i * gapMs), 50));
        }
        return service.dispatchGesture(builder.build(), null, null);
    }

    /** Capture the default display without requesting MediaProjection permission. */
    public static boolean requestScreenshot(Executor executor, ScreenshotCallback callback) {
        TapService service = instance;
        if (service == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false;

        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, executor,
                    new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    HardwareBuffer buffer = null;
                    Bitmap hardwareBitmap = null;
                    Bitmap softwareBitmap = null;
                    try {
                        buffer = result.getHardwareBuffer();
                        hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, result.getColorSpace());
                        if (hardwareBitmap == null) {
                            callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR);
                            return;
                        }
                        softwareBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false);
                        if (softwareBitmap == null) {
                            callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR);
                            return;
                        }
                        callback.onSuccess(softwareBitmap);
                        softwareBitmap = null; // callback now owns this bitmap
                    } catch (Exception e) {
                        callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR);
                    } finally {
                        if (softwareBitmap != null && !softwareBitmap.isRecycled()) {
                            softwareBitmap.recycle();
                        }
                        if (hardwareBitmap != null && !hardwareBitmap.isRecycled()) {
                            hardwareBitmap.recycle();
                        }
                        if (buffer != null) buffer.close();
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    callback.onFailure(errorCode);
                }
            });
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // The service does not inspect the UI hierarchy or screen text.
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
