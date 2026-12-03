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

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions;

/**
 * Persistent control overlay and automation loop.
 *
 * API 30+ screenshots come from TapService.takeScreenshot(), not MediaProjection.
 * A screenshot failure pauses automation but deliberately does NOT destroy this
 * service, so the control overlay stays available.
 */
public class BotService extends Service {

    static final String ACTION_STOP = "com.duelorb.bot.STOP";

    private static final String TAG = "DuelOrbBot";
    private static final String CHANNEL_ID = "duelorb_bot";
    private static final int NOTI_ID = 1;
    private static final int CAP_WIDTH = 648;
    private static final long ACTIVE_POLL_MS = 350L;
    private static final long IDLE_POLL_MS = 1200L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean capturePending = new AtomicBoolean(false);
    private final AtomicBoolean levelUpOcrPending = new AtomicBoolean(false);
    private TextRecognizer koreanTextRecognizer;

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

        // Bundle the Korean ML Kit model in the APK so first-run recognition
        // does not depend on downloading a model from Google Play Services.
        try {
            koreanTextRecognizer = TextRecognition.getClient(
                    new KoreanTextRecognizerOptions.Builder().build());
        } catch (RuntimeException e) {
            Log.e(TAG, "한국어 OCR 초기화 실패", e);
            koreanTextRecognizer = null;
        }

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
                // Faster recognition only while automation is active; keep idle load low.
                long interval = running ? ACTIVE_POLL_MS : IDLE_POLL_MS;
                workHandler.postDelayed(this, interval);
            }
        }
    };

    /**
     * Resize to the detector's fixed reference width while preserving aspect ratio.
     * Common portrait phone ratios (roughly 18:9 to 21:9) are accepted. Devices
     * outside that range fail closed instead of issuing potentially unsafe taps.
     */
    private boolean copyScreenshotToFrame(Bitmap source) {
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) {
            handleCaptureFailure(-1);
            return false;
        }

        realW = source.getWidth();
        realH = source.getHeight();

        // Normalize every captured display to the detector's portrait reference canvas.
        // This keeps detector rectangles and tap coordinates proportional on the Y700
        // (16:10 panel) as well as on taller phones. Touches are mapped back independently
        // on X and Y, so the center tap always means the physical display center.
        aspectAccepted = true;
        capW = CAP_WIDTH;
        capH = (int) StateDetector.REF_H;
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

    private void step() {
        if (frame == null || !aspectAccepted) return;

        StateDetector.Detection detection = detector.detect(frame, capW, capH);
        if (!running) {
            updateUi(warning != null ? "⚠ 일시 정지" : "정지됨",
                    "화면: " + detection.state + " (불 " + detection.litSlots + ")");
            return;
        }

        // After a victory/result, inspect each following screen for the exact
        // level-up label before allowing its recognized button action. UNKNOWN
        // screens remain tap-free unless Korean OCR explicitly finds "레벨 업".
        if (brain.shouldCheckLevelUpText()
                && detection.state != StateDetector.State.VICTORY
                && detection.state != StateDetector.State.RESULT) {
            requestLevelUpTextCheck(detection);
            return;
        }

        BotBrain.Decision decision =
                brain.decide(detection, SystemClock.uptimeMillis(), false);
        applyDecision(detection, decision);
    }

    private void requestLevelUpTextCheck(StateDetector.Detection detection) {
        if (koreanTextRecognizer == null || workExecutor == null) {
            if (detection.state != StateDetector.State.UNKNOWN) {
                BotBrain.Decision fallback =
                        brain.decide(detection, SystemClock.uptimeMillis(), false);
                applyDecision(detection, fallback);
            } else {
                brain.decide(detection, SystemClock.uptimeMillis(), false);
                updateUi("OCR 준비 안 됨", "레벨 업 문구 미확인 · 화면은 누르지 않음");
            }
            return;
        }
        if (!levelUpOcrPending.compareAndSet(false, true)) {
            updateUi("레벨 업 문구 확인 중", "화면: UNKNOWN · OCR 처리 중");
            return;
        }

        final Bitmap ocrBitmap;
        try {
            // Copy the current normalized frame so the next capture cannot mutate
            // pixels while ML Kit is processing this image asynchronously.
            ocrBitmap = Bitmap.createBitmap(
                    frame, 0, capW, capW, capH, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            levelUpOcrPending.set(false);
            Log.e(TAG, "OCR 이미지 생성 실패", e);
            if (detection.state != StateDetector.State.UNKNOWN) {
                BotBrain.Decision fallback =
                        brain.decide(detection, SystemClock.uptimeMillis(), false);
                applyDecision(detection, fallback);
            } else {
                brain.decide(detection, SystemClock.uptimeMillis(), false);
                updateUi("레벨 업 문구 확인 실패", "자동 입력 없이 재시도");
            }
            return;
        }

        try {
            InputImage inputImage = InputImage.fromBitmap(ocrBitmap, 0);
            koreanTextRecognizer.process(inputImage)
                    .addOnSuccessListener(workExecutor, visionText -> {
                        try {
                            if (destroyed || !running) return;

                            String rawText = visionText.getText();
                            String normalized = rawText
                                    .replaceAll("\\s+", "")
                                    .replaceAll("[^가-힣]", "");
                            boolean levelUpFound = normalized.contains("레벨업");

                            BotBrain.Decision decision = brain.decide(
                                    detection, SystemClock.uptimeMillis(), levelUpFound);
                            if (levelUpFound) {
                                Log.i(TAG, "OCR matched level-up label: " + rawText);
                            }
                            // If OCR does not find the level-up phrase, continue with
                            // the previously recognized dialogue/event button as usual.
                            applyDecision(detection, decision);
                            if (!levelUpFound && detection.state == StateDetector.State.UNKNOWN) {
                                String preview = rawText.replace('\n', ' ').trim();
                                if (preview.length() > 34) {
                                    preview = preview.substring(0, 34) + "…";
                                }
                                updateUi("레벨 업 문구 확인 중",
                                        preview.isEmpty() ? "OCR: 글자 없음" : "OCR: " + preview);
                            }
                        } catch (Exception e) {
                            Log.e(TAG, "OCR 결과 처리 실패", e);
                            BotBrain.Decision fallback = brain.decide(
                                    detection, SystemClock.uptimeMillis(), false);
                            applyDecision(detection, fallback);
                            if (detection.state == StateDetector.State.UNKNOWN) {
                                updateUi("레벨 업 문구 확인 실패", "자동 입력 없이 재시도");
                            }
                        } finally {
                            if (!ocrBitmap.isRecycled()) ocrBitmap.recycle();
                            levelUpOcrPending.set(false);
                        }
                    })
                    .addOnFailureListener(workExecutor, error -> {
                        try {
                            if (!destroyed && running) {
                                BotBrain.Decision fallback = brain.decide(
                                        detection, SystemClock.uptimeMillis(), false);
                                Log.w(TAG, "Korean OCR failed", error);
                                applyDecision(detection, fallback);
                                if (detection.state == StateDetector.State.UNKNOWN) {
                                    updateUi("레벨 업 문구 인식 재시도", "인식 실패 · 화면은 누르지 않음");
                                }
                            }
                        } finally {
                            if (!ocrBitmap.isRecycled()) ocrBitmap.recycle();
                            levelUpOcrPending.set(false);
                        }
                    });
        } catch (Exception e) {
            if (!ocrBitmap.isRecycled()) ocrBitmap.recycle();
            levelUpOcrPending.set(false);
            Log.e(TAG, "OCR 요청 실패", e);
            updateUi("레벨 업 문구 확인 실패", "자동 입력 없이 재시도");
        }
    }

    private void applyDecision(StateDetector.Detection detection,
                               BotBrain.Decision decision) {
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
            float x = (float) (decision.tap.x / StateDetector.REF_W * realW);
            float y = (float) (decision.tap.y / StateDetector.REF_H * realH);
            boolean ok = TapService.tap(x, y);
            Log.d(TAG, "탭 " + decision.tap.name + " (" + (int) x + "," + (int) y
                    + ") ok=" + ok + " / " + detection);

            if (!ok) {
                running = false;
                warning = "접근성 서비스가 꺼져 있어 탭할 수 없습니다.";
                mainHandler.post(() -> {
                    if (toggleButton != null) toggleButton.setText("▶");
                    Toast.makeText(BotService.this, warning, Toast.LENGTH_LONG).show();
                });
                return;
            }
        }

        String diagnostic = "화면: " + detection.state + " (" + realW + "×" + realH + ")";
        if (detection.state == StateDetector.State.UNKNOWN && detection.score > 0) {
            diagnostic += " · EVENT 점수 " + Math.round(detection.score) + "/55";
        }
        updateUi(decision.note, diagnostic);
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
                toggleButton.setText("▶");
                statusView.setText("정지됨");
            } else {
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
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);

        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.x = 0;
        panelParams.y = Math.round(realH * (402f / 1404f));

        texts.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private int startX, startY;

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

        if (workHandler != null) workHandler.removeCallbacksAndMessages(null);
        try {
            if (panel != null && wm != null) wm.removeView(panel);
        } catch (Exception ignored) {
        }
        panel = null;

        if (workThread != null) workThread.quitSafely();
        if (koreanTextRecognizer != null) {
            koreanTextRecognizer.close();
            koreanTextRecognizer = null;
        }
        super.onDestroy();
    }
}
