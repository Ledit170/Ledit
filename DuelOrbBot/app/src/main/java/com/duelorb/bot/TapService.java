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
 * Accessibility bridge:
 * - dispatches taps
 * - captures the default display using the Android 11+ accessibility screenshot API
 *
 * No MediaProjection token/session is used. This keeps the bot's capture lifecycle
 * separate from Android/Samsung's built-in screen recorder.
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

    /**
     * Request a one-shot display screenshot. Callback is delivered on executor.
     * The HardwareBuffer is always closed after converting it to a software bitmap.
     */
    public static boolean requestScreenshot(Executor executor, ScreenshotCallback callback) {
        TapService service = instance;
        if (service == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false;
        }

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
                        softwareBitmap = null; // ownership transferred to callback
                    } catch (Exception e) {
                        callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR);
                    } finally {
                        if (softwareBitmap != null && !softwareBitmap.isRecycled()) {
                            softwareBitmap.recycle();
                        }
                        if (hardwareBitmap != null && !hardwareBitmap.isRecycled()) {
                            hardwareBitmap.recycle();
                        }
                        if (buffer != null) {
                            buffer.close();
                        }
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
        // The service does not inspect UI text or view hierarchy.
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
