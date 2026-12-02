package com.duelorb.bot;

/**
 * 화면 캡처(ARGB int 배열)를 보고 지금이 어떤 화면인지 판정한다.
 * 모든 좌표는 648x1404 기준 비율로 환산하므로 캡처 해상도가 달라도 동작한다.
 * 안드로이드 API를 쓰지 않아 PC에서도 테스트할 수 있다.
 */
public final class StateDetector {

    public enum State {
        UNKNOWN,        // 듀얼 진행 중, 화면 전환 중 등 아무 것도 하지 않을 화면
        HOME,           // 홈(게이트) 화면
        ITEM_POPUP,     // 사진2: 아이템 창
        CONFIRM_POPUP,  // 사진3: 듀얼 오브를 사용하시겠습니까?
        USED_POPUP,     // 사진4: 듀얼 오브를 사용했습니다
        DUEL_SELECT,    // 사진6: 러시 듀얼 / 자동 듀얼 선택
        VICTORY,        // 사진7: 승리 화면(확인 버튼)
        RESULT,         // 사진8·9: 듀얼 결과(다음 버튼)
        EVENT_ITEM,     // 사진10: 이벤트 아이템 획득
        DIALOG          // 사진11: 하단 흰색 대화창
    }

    public static final class Detection {
        public final State state;
        public final int litSlots;   // 홈 화면 좌상단 10칸 중 불이 들어온 칸 수
        public final double score;   // 선택된 템플릿의 평균 밝기 차이(작을수록 확실)

        Detection(State state, int litSlots, double score) {
            this.state = state;
            this.litSlots = litSlots;
            this.score = score;
        }

        @Override
        public String toString() {
            return state + " lit=" + litSlots + " score=" + String.format("%.1f", score);
        }
    }

    static final double REF_W = 648.0;
    static final double REF_H = 1404.0;

    // 홈 화면 잔여 듀얼리스트 칸(10개)이 있는 영역
    private static final double[] SLOT_RECT = {55, 100, 272, 140};
    private static final int SLOT_COUNT = 10;
    private static final double SLOT_LIT_LUM = 130.0;   // 켜짐≈165, 꺼짐≈100

    // 대화창 판정: 하단이 거의 전부 흰색
    private static final double[] DIALOG_RECT = {10, 1300, 590, 1395};
    private static final double DIALOG_WHITE_LUM = 215.0;
    private static final double DIALOG_WHITE_RATIO = 0.85;

    private static State stateOf(String templateName) {
        switch (templateName) {
            case "HOME": return State.HOME;
            case "ITEM": return State.ITEM_POPUP;
            case "CONFIRM": return State.CONFIRM_POPUP;
            case "USED": return State.USED_POPUP;
            case "SELECT": return State.DUEL_SELECT;
            case "VICTORY": return State.VICTORY;
            case "RESULT": return State.RESULT;
            case "EVENT": return State.EVENT_ITEM;
            default: return State.UNKNOWN;
        }
    }

    /** @param px ARGB 픽셀(행 우선, 길이 w*h) */
    public Detection detect(int[] px, int w, int h) {
        int lit = countLitSlots(px, w, h);

        // 임계값으로 정규화한 점수가 가장 낮고 1 미만인 템플릿을 고른다.
        Template best = null;
        double bestNorm = Double.MAX_VALUE;
        double bestRaw = 0;
        for (Template t : TemplateData.ALL) {
            double raw = score(t, px, w, h);
            double norm = raw / t.threshold;
            if (norm < 1.0 && norm < bestNorm) {
                bestNorm = norm;
                best = t;
                bestRaw = raw;
            }
        }
        if (best != null) return new Detection(stateOf(best.name), lit, bestRaw);

        if (whiteRatio(px, w, h, DIALOG_RECT) >= DIALOG_WHITE_RATIO) {
            return new Detection(State.DIALOG, lit, 0);
        }
        return new Detection(State.UNKNOWN, lit, 0);
    }

    // ---- 내부 계산 -------------------------------------------------------

    private static float lum(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return 0.299f * r + 0.587f * g + 0.114f * b;
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 템플릿의 모든 영역 중 가장 큰 평균 밝기 차이를 돌려준다(모든 영역이 맞아야 일치). */
    private static double score(Template t, int[] px, int w, int h) {
        double worst = 0;
        for (int i = 0; i < t.rects.length; i++) {
            double[] r = t.rects[i];
            int gw = t.gw[i];
            int gh = t.gh[i];
            float[] ref = t.values[i];
            double sum = 0;
            for (int gy = 0; gy < gh; gy++) {
                int ya = (int) ((r[1] + (r[3] - r[1]) * gy / gh) / REF_H * h);
                int yb = (int) ((r[1] + (r[3] - r[1]) * (gy + 1) / gh) / REF_H * h);
                ya = clamp(ya, 0, h - 1);
                yb = clamp(Math.max(ya + 1, yb), ya + 1, h);
                for (int gx = 0; gx < gw; gx++) {
                    int xa = (int) ((r[0] + (r[2] - r[0]) * gx / gw) / REF_W * w);
                    int xb = (int) ((r[0] + (r[2] - r[0]) * (gx + 1) / gw) / REF_W * w);
                    xa = clamp(xa, 0, w - 1);
                    xb = clamp(Math.max(xa + 1, xb), xa + 1, w);
                    double s = 0;
                    for (int y = ya; y < yb; y++) {
                        int row = y * w;
                        for (int x = xa; x < xb; x++) s += lum(px[row + x]);
                    }
                    double mean = s / ((double) (yb - ya) * (xb - xa));
                    sum += Math.abs(mean - ref[gy * gw + gx]);
                }
            }
            double d = sum / (gw * gh);
            if (d > worst) worst = d;
        }
        return worst;
    }

    private static int countLitSlots(int[] px, int w, int h) {
        int count = 0;
        double slotW = (SLOT_RECT[2] - SLOT_RECT[0]) / SLOT_COUNT;
        for (int i = 0; i < SLOT_COUNT; i++) {
            double x0 = SLOT_RECT[0] + slotW * i;
            double x1 = x0 + slotW;
            if (meanLum(px, w, h, new double[] {x0, SLOT_RECT[1], x1, SLOT_RECT[3]}) > SLOT_LIT_LUM) {
                count++;
            }
        }
        return count;
    }

    private static double meanLum(int[] px, int w, int h, double[] r) {
        int xa = clamp((int) (r[0] / REF_W * w), 0, w - 1);
        int xb = clamp(Math.max(xa + 1, (int) (r[2] / REF_W * w)), xa + 1, w);
        int ya = clamp((int) (r[1] / REF_H * h), 0, h - 1);
        int yb = clamp(Math.max(ya + 1, (int) (r[3] / REF_H * h)), ya + 1, h);
        double s = 0;
        for (int y = ya; y < yb; y++) {
            int row = y * w;
            for (int x = xa; x < xb; x++) s += lum(px[row + x]);
        }
        return s / ((double) (yb - ya) * (xb - xa));
    }

    private static double whiteRatio(int[] px, int w, int h, double[] r) {
        int xa = clamp((int) (r[0] / REF_W * w), 0, w - 1);
        int xb = clamp(Math.max(xa + 1, (int) (r[2] / REF_W * w)), xa + 1, w);
        int ya = clamp((int) (r[1] / REF_H * h), 0, h - 1);
        int yb = clamp(Math.max(ya + 1, (int) (r[3] / REF_H * h)), ya + 1, h);
        long white = 0;
        long total = 0;
        for (int y = ya; y < yb; y++) {
            int row = y * w;
            for (int x = xa; x < xb; x++) {
                if (lum(px[row + x]) > DIALOG_WHITE_LUM) white++;
                total++;
            }
        }
        return total == 0 ? 0 : (double) white / total;
    }
}
