package com.duelorb.bot;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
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

/** 권한 3가지(오버레이, 접근성, 화면 캡처)를 준비시키고 봇 서비스를 시작하는 화면. */
public class MainActivity extends Activity {

    private static final int REQ_CAPTURE = 100;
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
        desc.setText("유희왕 듀얼링크스에서 듀얼 오브 사용 → 일반 듀얼리스트 자동 듀얼 → 결과 화면 넘기기를 반복합니다.\n\n"
                + "아래 1~2번 권한을 준비한 뒤 3번을 누르고, 게임 홈 화면으로 가서 화면 위 패널의 ▶ 시작을 누르세요.");
        desc.setPadding(0, dp(12), 0, dp(12));
        root.addView(desc);

        statusOverlay = new TextView(this);
        root.addView(statusOverlay);
        root.addView(button("1. 다른 앱 위에 표시 권한 설정", v -> {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        }));

        statusAccess = new TextView(this);
        statusAccess.setPadding(0, dp(12), 0, 0);
        root.addView(statusAccess);
        root.addView(button("2. 접근성 설정 열기 (듀얼 오브 자동화 켜기)", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));

        TextView s3 = new TextView(this);
        s3.setText("3. 화면 캡처를 허용하고 봇 시작");
        s3.setPadding(0, dp(12), 0, 0);
        root.addView(s3);
        root.addView(button("3. 시작 (화면 캡처 허용)", v -> startCapture()));

        setContentView(scroll);

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        statusOverlay.setText("오버레이 권한: " + (Settings.canDrawOverlays(this) ? "✔ 허용됨" : "✘ 필요"));
        statusAccess.setText("접근성 서비스: " + (isAccessibilityOn() ? "✔ 켜짐" : "✘ 꺼짐"));
    }

    private boolean isAccessibilityOn() {
        if (TapService.isRunning()) return true;
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        String mine = new ComponentName(this, TapService.class).flattenToString();
        for (String s : enabled.split(":")) {
            if (s.equalsIgnoreCase(mine)) return true;
        }
        return false;
    }

    private void startCapture() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "먼저 1번 오버레이 권한을 허용하세요.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!isAccessibilityOn()) {
            Toast.makeText(this, "먼저 2번 접근성 서비스를 켜세요.", Toast.LENGTH_LONG).show();
            return;
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "화면 캡처가 허용되지 않았습니다.", Toast.LENGTH_LONG).show();
            return;
        }
        Intent svc = new Intent(this, BotService.class);
        svc.putExtra(BotService.EXTRA_RESULT_CODE, resultCode);
        svc.putExtra(BotService.EXTRA_RESULT_DATA, data);
        startForegroundService(svc);
        Toast.makeText(this, "게임 홈 화면으로 이동한 뒤 패널의 ▶ 시작을 누르세요.", Toast.LENGTH_LONG).show();
        moveTaskToBack(true);
    }

    private Button button(String text, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
