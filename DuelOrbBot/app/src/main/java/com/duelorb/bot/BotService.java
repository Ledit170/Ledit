package com.duelorb.bot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 화면을 인식하고 접근성 서비스로 탭을 보내는 포그라운드 서비스.
 * Android 11+ 접근성 스크린샷을 사용하므로 삼성 기본 화면 녹화와
 * MediaProjection 세션을 공유하지 않는다. 캡처 실패 시 자동화만 멈추고
 * 조작 오버레이 서비스는 유지한다.
 */
public class BotService extends Service {

    static final String ACTION_STOP = "com.duelorb.bot.STOP";

    private static final String TAG = "DuelOrbBot";
    private static final String CHANNEL_ID = "duelorb_bot";
    private static final int NOTI_ID = 1;
    private static final int CAP_WIDTH = 648;
    private static final long ACTIVE_POLL_MS = 350L;
    private static final long IDLE_POLL_MS = 1200L;
    private static final double MAX_ASPECT_DEVIATION = 0.12;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean capturePending = new AtomicBoolean(false);
    private final AtomicInteger levelUpDelayGeneration = new AtomicInteger(0);
    private volatile StateDetector.State latestDetectedState = StateDetector.State.UNKNOWN;

    private HandlerThread workThread;
    private Handler workHandler;
    private Executor workExecutor;

    private int realW;
    private int realH;
    private int capW;
    private int capH;
    private int[] frame;

    private int captureFailures = 0;
    private boolean aspectAccepted = true;

    private final StateDetector detector = new StateDetector();
    private final BotBrain brain = new BotBrain();
    private volatile boolean running = false;
    private volatile boolean destroyed = false;
    private volatile String warning = null;

    // Overlay controls
    private WindowManager wm;
    private LinearLayout panel;
    private WindowManager.LayoutParams panelParams;
    private TextView statusView;
    private TextView screenView;
    private TextView statsView;
    private Button toggleButton;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (workThread != null) return START_NOT_STICKY;

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Toast.makeText(this,
                    "화면 녹화와 독립적인 화면 인식은 Android 11 이상에서 지원합니다.",
                    Toast.LENGTH_LONG).show();
            stopSelf();
            return START_NOT_STICKY;
        }

        startForegroundCompat();

        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(metrics);
        realW = metrics.widthPixels;
        realH = metrics.heightPixels;

        workThread = new HandlerThread("duelorb-work");
        workThread.start();
        workHandler = new Handler(workThread.getLooper());
        workExecutor = command -> {
            Handler handler = workHandler;
            if (handler != null) handler.post(command);
        };

        showOverlay();
        workHandler.post(pollLoop);
        return START_NOT_STICKY;
    }

    private void startForegroundCompat() {
        NotificationManager manager =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, "듀얼 오브 자동화", NotificationManager.IMPORTANCE_LOW));

        Notification notification = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("듀얼 오브 자동화 실행 중")
                .setContentText("화면 위 패널에서 시작/정지할 수 있습니다.")
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTI_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTI_ID, notification);
        }
    }

    // ---- 접근성 화면 캡처 ---------------------------------------------------

    private final Runnable pollLoop = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;

            if (capturePending.compareAndSet(false, true)) {
                boolean accepted = TapService.requestScreenshot(workExecutor,
                        new TapService.ScreenshotCallback() {
                    @Override
                    public void onSuccess(Bitmap bitmap) {
                        try {
                            if (destroyed) return;
                            if (copyScreenshotToFrame(bitmap)) {
                                captureFailures = 0;
                                step();
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "화면 처리 오류", e);
                            handleCaptureFailure(-1);
                        } finally {
                            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                            capturePending.set(false);
                        }
                    }

                    @Override
                    public void onFailure(int errorCode) {
                        try {
                            handleCaptureFailure(errorCode);
                        } finally {
                            capturePending.set(false);
                        }
                    }
                });

                if (!accepted) {
                    capturePending.set(false);
                    handleCaptureFailure(-2);
                }
            }

            if (!destroyed && workHandler != null) {
                long interval = running ? ACTIVE_POLL_MS : IDLE_POLL_MS;
                workHandler.postDelayed(this, interval);
            }
        }
    };

    /** Resize to the fixed 648-wide template canvas, preserving screen aspect ratio. */
    private boolean copyScreenshotToFrame(Bitmap source) {
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
            handleCaptureFailure(-1);
            return false;
        }

        realW = source.getWidth();
        realH = source.getHeight();
        double aspect = (double) realW / (double) realH;
        double referenceAspect = StateDetector.REF_W / StateDetector.REF_H;
        double deviation = Math.abs(aspect / referenceAspect - 1.0);
        if (deviation > MAX_ASPECT_DEVIATION) {
            aspectAccepted = false;
            running = false;
            warning = "지원 화면비 범위를 벗어났습니다. 이 기기용 화면 템플릿 보정이 필요합니다.";
            mainHandler.post(() -> {
                if (toggleButton != null) toggleButton.setText("▶");
            });
            updateUi("⚠ 화면비 보정 필요",
                    "기준 대비 화면비 차이 " + Math.round(deviation * 100) + "%");
            return false;
        }
        aspectAccepted = true;

        capW = CAP_WIDTH;
        capH = Math.max(1, Math.round((float) CAP_WIDTH * realH / realW));
        Bitmap scaled = Bitmap.createScaledBitmap(source, capW, capH, true);
        try {
            if (frame == null || frame.length != capW * capH) {
                frame = new int[capW * capH];
            }
            scaled.getPixels(frame, 0, capW, 0, 0, capW, capH);
        } finally {
            if (scaled != source && !scaled.isRecycled()) scaled.recycle();
        }
        return true;
    }

    private void handleCaptureFailure(int errorCode) {
        if (destroyed) return;
        captureFailures++;
        String detail = "화면 인식 오류 " + errorCode + " (" + captureFailures + "/3)";
        if (captureFailures >= 3) {
            running = false;
            warning = "화면 인식에 3회 연속 실패해 자동화를 일시 정지했습니다. 오버레이에서 다시 시작할 수 있습니다.";
            mainHandler.post(() -> {
                if (toggleButton != null) toggleButton.setText("▶");
                Toast.makeText(BotService.this, warning, Toast.LENGTH_LONG).show();
            });
            updateUi("⚠ 화면 인식 일시 정지", detail);
        } else {
            updateUi("화면 인식 재시도 중", detail);
        }
    }

    // ---- 화면 판정 및 동작 -------------------------------------------------

    private void step() {
        if (frame == null || !aspectAccepted) return;
        StateDetector.Detection detection = detector.detect(frame, capW, capH);
        StateDetector.State previousState = latestDetectedState;
        latestDetectedState = detection.state;

        // If a different screen replaces the reward screen while its delayed tap
        // is pending, invalidate that tap so it cannot land on the next screen.
        if (previousState == StateDetector.State.LEVEL_UP
                && detection.state != StateDetector.State.LEVEL_UP
                && detection.state != StateDetector.State.UNKNOWN) {
            levelUpDelayGeneration.incrementAndGet();
        }

        if (!running) {
            updateUi(warning != null ? "⚠ 일시 정지" : "정지됨", screenLabel(detection));
            return;
        }

        BotBrain.Decision decision = brain.decide(detection, SystemClock.uptimeMillis());
        if (decision.stopReason != null) {
            running = false;
            warning = decision.stopReason;
            Log.w(TAG, "중단: " + decision.stopReason);
            final String reason = decision.stopReason;
            mainHandler.post(() -> {
                if (toggleButton != null) toggleButton.setText("▶");
                Toast.makeText(BotService.this, reason, Toast.LENGTH_LONG).show();
            });
            return;
        }

        if (decision.tap != null) {
            if (decision.tap.delayBeforeMs > 0) {
                scheduleDelayedTap(decision.tap, detection);
            } else if (!dispatchTapAction(decision.tap, detection)) {
                return;
            }
        }

        updateUi(decision.note, screenLabel(detection));
    }

    /** Waits before a level-up tap while continuing normal screen polling. */
    private void scheduleDelayedTap(BotBrain.Action action,
                                    StateDetector.Detection detectedScreen) {
        Handler handler = workHandler;
        if (handler == null) return;

        final int generation = levelUpDelayGeneration.incrementAndGet();
        updateUi("레벨업 화면 · 0.5초 대기", screenLabel(detectedScreen));
        handler.postDelayed(() -> {
            if (destroyed || !running
                    || generation != levelUpDelayGeneration.get()) {
                return;
            }

            StateDetector.State current = latestDetectedState;
            if (current != StateDetector.State.LEVEL_UP
                    && current != StateDetector.State.UNKNOWN) {
                Log.i(TAG, "레벨업 화면이 바뀌어 지연 중앙 탭을 취소함: " + current);
                return;
            }

            if (dispatchTapAction(action, detectedScreen)) {
                updateUi("레벨업 중앙 2회 터치", "화면: " + latestDetectedState);
            }
        }, action.delayBeforeMs);
    }

    /** Sends a tap batch immediately; delayBeforeMs is handled by the scheduler above. */
    private boolean dispatchTapAction(BotBrain.Action action,
                                      StateDetector.Detection detection) {
        double[][] points = action.pts;
        float[] xs = new float[points.length];
        float[] ys = new float[points.length];
        for (int i = 0; i < points.length; i++) {
            xs[i] = (float) (points[i][0] / StateDetector.REF_W * realW);
            ys[i] = (float) (points[i][1] / StateDetector.REF_H * realH);
        }

        boolean ok = TapService.tapSequence(xs, ys, action.gapMs);
        Log.d(TAG, "탭 " + action.name + " x" + points.length
                + " (" + (int) xs[0] + "," + (int) ys[0] + ") ok=" + ok
                + " / " + detection);
        if (!ok) {
            running = false;
            warning = "접근성 서비스가 꺼져 있어 탭할 수 없습니다.";
            levelUpDelayGeneration.incrementAndGet();
            mainHandler.post(() -> {
                if (toggleButton != null) toggleButton.setText("▶");
                Toast.makeText(BotService.this, warning, Toast.LENGTH_LONG).show();
            });
            return false;
        }
        return true;
    }

    private String screenLabel(StateDetector.Detection detection) {
    }

    private String screenLabel(StateDetector.Detection detection) {
        String label = "화면: " + detection.state;
        if (detection.state == StateDetector.State.HOME) {
            return label + " (불 " + detection.litSlots + ")";
        }
        if (detection.state == StateDetector.State.UNKNOWN && detection.hint != null) {
            return label + " (≈" + detection.hint + ")";
        }
        if (detection.state == StateDetector.State.DIALOG && detection.bubble) {
            return label + " (말풍선)";
        }
        return label;
    }

    private void updateUi(String status, String screen) {
        final String stats = "듀얼 " + brain.getDuelsDone() + "판 · 오브 "
                + brain.getOrbsUsed() + "회 · +" + (brain.getDuelsDone() * 500) + "xp";
        mainHandler.post(() -> {
            if (panel == null) return;
            statusView.setText(status);
            screenView.setText(screen);
            statsView.setText(stats);
        });
    }

    // ---- 오버레이 패널 ---------------------------------------------------

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private TextView makeText(String text, float sp, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        return view;
    }

    private void showOverlay() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(6), dp(3), dp(4), dp(3));

        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.argb(215, 10, 20, 40));
        background.setCornerRadius(dp(8));
        background.setStroke(dp(1), Color.argb(255, 0, 170, 255));
        panel.setBackground(background);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        statusView = makeText("정지됨", 11, Color.WHITE);
        screenView = makeText("화면: -", 9, Color.LTGRAY);
        statsView = makeText("듀얼 0판 · 오브 0회", 9, Color.LTGRAY);
        for (TextView view : new TextView[]{statusView, screenView, statsView}) {
            view.setSingleLine(true);
            view.setEllipsize(android.text.TextUtils.TruncateAt.END);
            view.setIncludeFontPadding(false);
            texts.addView(view);
        }
        panel.addView(texts,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        toggleButton = smallButton("▶");
        toggleButton.setOnClickListener(view -> {
            if (running) {
                running = false;
                levelUpDelayGeneration.incrementAndGet();
                toggleButton.setText("▶");
                statusView.setText("정지됨");
            } else {
                levelUpDelayGeneration.incrementAndGet();
                brain.reset();
                warning = null;
                captureFailures = 0;
                running = true;
                toggleButton.setText("■");
                statusView.setText("실행 중");
            }
        });

        Button quitButton = smallButton("✕");
        quitButton.setOnClickListener(view -> stopSelf());
        panel.addView(toggleButton, new LinearLayout.LayoutParams(dp(40), dp(36)));
        panel.addView(quitButton, new LinearLayout.LayoutParams(dp(40), dp(36)));

        panelParams = new WindowManager.LayoutParams(
                Math.min(dp(190), Math.round(realW * 0.45f)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.x = 0;
        panelParams.y = Math.round(realH * (388f / 1404f));

        // The text area can be dragged without interfering with the two control buttons.
        texts.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private int startX;
            private int startY;

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getRawX();
                        downY = event.getRawY();
                        startX = panelParams.x;
                        startY = panelParams.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        panelParams.x = startX + (int) (event.getRawX() - downX);
                        panelParams.y = startY + (int) (event.getRawY() - downY);
                        try {
                            wm.updateViewLayout(panel, panelParams);
                        } catch (Exception e) {
                            Log.w(TAG, "오버레이 위치 변경 실패", e);
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });

        wm.addView(panel, panelParams);
    }

    private Button smallButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        button.setPadding(0, 0, 0, 0);
        return button;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        running = false;
        levelUpDelayGeneration.incrementAndGet();
        if (workHandler != null) workHandler.removeCallbacksAndMessages(null);
        try {
            if (panel != null && wm != null) wm.removeView(panel);
        } catch (Exception ignored) {
        }
        panel = null;
        if (workThread != null) workThread.quitSafely();
        super.onDestroy();
    }
}
