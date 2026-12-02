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
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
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

import java.nio.ByteBuffer;

/**
 * 화면을 캡처해 상태를 판정하고, 접근성 서비스로 탭을 보내는 포그라운드 서비스.
 * 화면 위에는 작은 오버레이 패널(시작/정지/종료)을 띄운다.
 */
public class BotService extends Service {

    static final String EXTRA_RESULT_CODE = "resultCode";
    static final String EXTRA_RESULT_DATA = "resultData";
    static final String ACTION_STOP = "com.duelorb.bot.STOP";

    private static final String TAG = "DuelOrbBot";
    private static final String CHANNEL_ID = "duelorb_bot";
    private static final int NOTI_ID = 1;

    private static final int CAP_WIDTH = 648;     // 캡처 가로(스크린샷 기준 해상도와 동일)
    private static final long POLL_MS = 500;      // 화면 확인 주기

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread workThread;
    private Handler workHandler;

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader reader;

    private int realW, realH, dpi;
    private int capW, capH;
    private Bitmap stride;          // 행 패딩 포함 임시 비트맵
    private int[] frame;            // 가장 최근 프레임(ARGB)
    private boolean haveFrame = false;

    private final StateDetector detector = new StateDetector();
    private final BotBrain brain = new BotBrain();
    private volatile boolean running = false;
    private volatile boolean destroyed = false;
    private volatile String warning = null;   // 멈춘 이유(정지 상태에서도 계속 표시)

    // 오버레이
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
        if (projection != null) return START_NOT_STICKY;   // 이미 실행 중

        startForegroundCompat();

        int resultCode = intent == null ? 0 : intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data = intent == null ? null : (Intent) intent.getParcelableExtra(EXTRA_RESULT_DATA);
        if (data == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(resultCode, data);
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        workThread = new HandlerThread("duelorb-work");
        workThread.start();
        workHandler = new Handler(workThread.getLooper());

        // Android 14 이상: 캡처 시작 전에 콜백 등록이 필수
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                mainHandler.post(BotService.this::stopSelf);
            }
        }, mainHandler);

        setupCapture();
        showOverlay();
        workHandler.post(pollLoop);
        return START_NOT_STICKY;
    }

    // ---- 포그라운드 알림 ---------------------------------------------------

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, "듀얼 오브 자동화", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("듀얼 오브 자동화 실행 중")
                .setContentText("화면 위 패널에서 시작/정지할 수 있습니다.")
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTI_ID, n);
        }
    }

    // ---- 화면 캡처 -------------------------------------------------------

    @SuppressWarnings("deprecation")
    private void setupCapture() {
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        realW = dm.widthPixels;
        realH = dm.heightPixels;
        dpi = dm.densityDpi;

        capW = CAP_WIDTH;
        capH = Math.round((float) CAP_WIDTH * realH / realW);
        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        virtualDisplay = projection.createVirtualDisplay("duelorb-capture", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, workHandler);
        frame = new int[capW * capH];
    }

    /** 새 프레임이 있으면 frame 배열에 갱신한다(정지 화면에서는 프레임이 안 오므로 이전 것을 유지). */
    private void grabFrame() {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int bmpW = rowStride / pixelStride;
            if (stride == null || stride.getWidth() != bmpW || stride.getHeight() != capH) {
                if (stride != null) stride.recycle();
                stride = Bitmap.createBitmap(bmpW, capH, Bitmap.Config.ARGB_8888);
            }
            buf.rewind();
            stride.copyPixelsFromBuffer(buf);
            stride.getPixels(frame, 0, capW, 0, 0, capW, capH);   // 패딩 열은 잘라냄
            haveFrame = true;
        } catch (Exception e) {
            Log.w(TAG, "grabFrame 실패", e);
        } finally {
            if (image != null) image.close();
        }
    }

    // ---- 주기 처리 -------------------------------------------------------

    private final Runnable pollLoop = new Runnable() {
        @Override
        public void run() {
            if (destroyed) return;
            try {
                grabFrame();
                if (haveFrame) step();
            } catch (Exception e) {
                Log.e(TAG, "poll 오류", e);
            }
            if (!destroyed) workHandler.postDelayed(this, POLL_MS);
        }
    };

    private void step() {
        StateDetector.Detection d = detector.detect(frame, capW, capH);
        if (!running) {
            updateUi(warning != null ? "⚠ 멈춤 (알림 참고)" : "정지됨", "화면: " + d.state + " (불 " + d.litSlots + ")");
            return;
        }
        BotBrain.Decision dec = brain.decide(d, SystemClock.uptimeMillis());
        if (dec.stopReason != null) {
            running = false;
            warning = dec.stopReason;
            Log.w(TAG, "중단: " + dec.stopReason);
            final String reason = dec.stopReason;
            mainHandler.post(() -> {
                toggleButton.setText("▶");
                Toast.makeText(BotService.this, reason, Toast.LENGTH_LONG).show();
            });
            return;
        }
        if (dec.tap != null) {
            float x = (float) (dec.tap.x / StateDetector.REF_W * realW);
            float y = (float) (dec.tap.y / StateDetector.REF_H * realH);
            boolean ok = TapService.tap(x, y);
            Log.d(TAG, "탭 " + dec.tap.name + " (" + (int) x + "," + (int) y + ") ok=" + ok + " / " + d);
            if (!ok) {
                running = false;
                warning = "접근성 서비스가 꺼져 있어 탭할 수 없습니다.";
                mainHandler.post(() -> {
                    toggleButton.setText("▶");
                    Toast.makeText(BotService.this, "접근성 서비스가 꺼져 있어 탭할 수 없습니다.", Toast.LENGTH_LONG).show();
                });
                return;
            }
        }
        updateUi(dec.note, "화면: " + d.state + " (불 " + d.litSlots + ")");
    }

    private void updateUi(final String status, final String screen) {
        final String stats = "듀얼 " + brain.getDuelsDone() + "판 · 오브 " + brain.getOrbsUsed() + "회 · +"
                + (brain.getDuelsDone() * 500) + "xp";
        mainHandler.post(() -> {
            if (panel == null) return;
            statusView.setText(status);
            screenView.setText(screen);
            statsView.setText(stats);
        });
    }

    // ---- 오버레이 패널 ---------------------------------------------------

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private TextView makeText(String text, float sp, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        return tv;
    }

    /**
     * 오버레이는 가로로 얇게(≈45dp) 만들어 기준 좌표 y 400~470, x 0~290 띠에만 놓는다.
     * 이 띠는 어떤 판정 영역과도 겹치지 않고, 눌러야 하는 버튼(x≥323)도 가리지 않는다.
     */
    private void showOverlay() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(6), dp(3), dp(4), dp(3));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(215, 10, 20, 40));
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), Color.argb(255, 0, 170, 255));
        panel.setBackground(bg);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        statusView = makeText("정지됨", 11, Color.WHITE);
        screenView = makeText("화면: -", 9, Color.LTGRAY);
        statsView = makeText("듀얼 0판 · 오브 0회", 9, Color.LTGRAY);
        for (TextView tv : new TextView[] {statusView, screenView, statsView}) {
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setIncludeFontPadding(false);
            texts.addView(tv);
        }
        panel.addView(texts, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        toggleButton = smallButton("▶");
        toggleButton.setOnClickListener(v -> {
            if (running) {
                running = false;
                toggleButton.setText("▶");
                statusView.setText("정지됨");
            } else {
                brain.reset();
                warning = null;
                running = true;
                toggleButton.setText("■");
                statusView.setText("실행 중");
            }
        });
        Button quit = smallButton("✕");
        quit.setOnClickListener(v -> stopSelf());
        panel.addView(toggleButton, new LinearLayout.LayoutParams(dp(40), dp(36)));
        panel.addView(quit, new LinearLayout.LayoutParams(dp(40), dp(36)));

        panelParams = new WindowManager.LayoutParams(
                Math.min(dp(190), Math.round(realW * 0.45f)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,   // 장시간 실행 중 화면 꺼짐 방지
                PixelFormat.TRANSLUCENT);
        panelParams.gravity = Gravity.TOP | Gravity.START;
        panelParams.x = 0;
        panelParams.y = Math.round(realH * (402f / 1404f));

        // 글자 부분을 끌어서 이동(옮기면 판정 영역을 가릴 수 있으니 기본 위치 권장)
        texts.setOnTouchListener(new View.OnTouchListener() {
            private float downX, downY;
            private int startX, startY;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX();
                        downY = e.getRawY();
                        startX = panelParams.x;
                        startY = panelParams.y;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        panelParams.x = startX + (int) (e.getRawX() - downX);
                        panelParams.y = startY + (int) (e.getRawY() - downY);
                        wm.updateViewLayout(panel, panelParams);
                        return true;
                    default:
                        return false;
                }
            }
        });

        wm.addView(panel, panelParams);
    }

    private Button smallButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    // ---- 종료 ------------------------------------------------------------

    @Override
    public void onDestroy() {
        destroyed = true;
        running = false;
        if (workHandler != null) workHandler.removeCallbacksAndMessages(null);
        try {
            if (panel != null) wm.removeView(panel);
        } catch (Exception ignored) {
        }
        panel = null;
        try {
            if (virtualDisplay != null) virtualDisplay.release();
            if (reader != null) reader.close();
            if (projection != null) projection.stop();
        } catch (Exception ignored) {
        }
        if (workThread != null) workThread.quitSafely();
        if (stride != null) stride.recycle();
        super.onDestroy();
    }
}
