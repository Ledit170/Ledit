package com.duelorb.bot;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** Prepares overlay/accessibility permissions, then starts the on-device bot service. */
public class MainActivity extends Activity {

    private static final int REQ_NOTI = 101;
    private TextView statusOverlay;
    private TextView statusAccess;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        root.setPadding(pad, pad * 2, pad, pad);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("듀얼 오브 자동화");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("듀얼링크스 화면을 인식해 듀얼 오브 사용과 자동 듀얼 진행을 보조합니다.\n\n"
                + "Android 11 이상에서는 접근성 화면 캡처를 사용하므로 갤럭시 기본 화면 녹화와 별도 MediaProjection 세션을 공유하지 않습니다.\n\n"
                + "아래 권한을 준비한 뒤 3번을 누르고 게임 홈 화면에서 패널의 ▶를 누르세요.");
        desc.setPadding(0, dp(12), 0, dp(12));
        root.addView(desc);

        statusOverlay = new TextView(this);
        root.addView(statusOverlay);
        root.addView(button("1. 다른 앱 위에 표시 권한 설정", view -> {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        }));

        statusAccess = new TextView(this);
        statusAccess.setPadding(0, dp(12), 0, 0);
        root.addView(statusAccess);
        root.addView(button("2. 접근성 설정 열기 (듀얼 오브 자동화 켜기)", view ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));

        TextView startLabel = new TextView(this);
        startLabel.setText("3. 자동화 서비스 시작");
        startLabel.setPadding(0, dp(12), 0, 0);
        root.addView(startLabel);
        root.addView(button("3. 시작", view -> startBotService()));

        setContentView(scroll);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (statusOverlay != null) {
            statusOverlay.setText("오버레이 권한: "
                    + (Settings.canDrawOverlays(this) ? "✔ 허용됨" : "✘ 필요"));
        }
        if (statusAccess != null) {
            statusAccess.setText("접근성 서비스: "
                    + (isAccessibilityOn() ? "✔ 켜짐" : "✘ 꺼짐"));
        }
    }

    private boolean isAccessibilityOn() {
        if (TapService.isRunning()) return true;

        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;

        String mine = new ComponentName(this, TapService.class).flattenToString();
        for (String component : enabled.split(":")) {
            if (component.equalsIgnoreCase(mine)) return true;
        }
        return false;
    }

    private void startBotService() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Toast.makeText(this, "이 버전은 Android 11 이상이 필요합니다.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "먼저 1번 오버레이 권한을 허용하세요.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (!isAccessibilityOn()) {
            Toast.makeText(this, "먼저 2번 접근성 서비스를 켜세요.",
                    Toast.LENGTH_LONG).show();
            return;
        }

        Intent service = new Intent(this, BotService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
        else startService(service);

        Toast.makeText(this,
                "게임 홈 화면으로 이동한 뒤 패널의 ▶ 시작을 누르세요.",
                Toast.LENGTH_LONG).show();
        moveTaskToBack(true);
    }

    private Button button(String text, android.view.View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(listener);
        return button;
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
