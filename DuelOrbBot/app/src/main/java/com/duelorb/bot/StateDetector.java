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
        RESULT,         // 사진8·9: 상단 결과 배너(다음 버튼 표시 전에도 판정)
        LEVEL_UP,       // 경험치가 가득 차면 나오는 레벨업 연출
        EVENT_ITEM,     // 사진10: 이벤트 아이템 획득
        POPUP_OK,       // 높이/구성이 달라진 흰색 팝업: 파란 확인 버튼 위치를 직접 찾음
        DIALOG          // 사진11: 하단 흰색 대화창, 듀얼 중 말풍선
    }

    public static final class Detection {
        public final State state;
        public final int litSlots;
        public final double score;
        public final boolean bubble;
        public final double popupX;
        public final double popupY;
        public final String hint;

        Detection(State state, int litSlots, double score, boolean bubble,
                  double popupX, double popupY, String hint) {
            this.state = state;
            this.litSlots = litSlots;
            this.score = score;
            this.bubble = bubble;
            this.popupX = popupX;
            this.popupY = popupY;
            this.hint = hint;
        }

        @Override
        public String toString() {
            String extra = "";
            if (bubble) extra += " bubble";
            if (state == State.POPUP_OK) extra += " btn=(" + (int) popupX + "," + (int) popupY + ")";
            if (hint != null) extra += " nearest=" + hint;
            return state + " lit=" + litSlots + " score=" + String.format("%.1f", score) + extra;
        }
    }

    static final double REF_W = 648.0;
    static final double REF_H = 1404.0;

    private static final double[] SLOT_RECT = {55, 100, 272, 140};
    private static final int SLOT_COUNT = 10;
    private static final double SLOT_LIT_LUM = 130.0;
    private static final double WHITE_LUM = 215.0;

    private static final double[] DIALOG_BOX_RECT = {10, 1300, 590, 1395};
    private static final double DIALOG_BOX_RATIO = 0.85;
    private static final double[] DIALOG_BUBBLE_RECT = {60, 1140, 590, 1290};
    private static final double DIALOG_BUBBLE_RATIO = 0.60;

    private static final int POPUP_Y0 = 470, POPUP_Y1 = 1020, POPUP_MAX_GAP = 8;

    private static State stateOf(String templateName) {
        switch (templateName) {
            case "HOME": return State.HOME;
            case "ITEM": return State.ITEM_POPUP;
            case "CONFIRM": return State.CONFIRM_POPUP;
            case "USED": return State.USED_POPUP;
            case "SELECT": return State.DUEL_SELECT;
            case "VICTORY": return State.VICTORY;
            case "RESULT": return State.RESULT;
            case "LEVELUP": return State.LEVEL_UP;
            case "EVENT": return State.EVENT_ITEM;
            default: return State.UNKNOWN;
        }
    }

    /** @param px ARGB 픽셀(행 우선, 길이 w*h) */
    public Detection detect(int[] px, int w, int h) {
        int lit = countLitSlots(px, w, h);

        Template best = null;
        double bestNorm = Double.MAX_VALUE;
        double bestRaw = 0;
        String nearest = null;
        double nearestNorm = Double.MAX_VALUE;
        Boolean whitePanel = null;

        for (Template t : TemplateData.ALL) {
            // 저장소의 원본 RESULT 템플릿은 배너와 하단 버튼을 함께 비교했다.
            // 버튼이 나타나기 전에도 결과 모션을 인식하도록 상단 배너만 비교한다.
            double raw = t.name.equals("RESULT")
                    ? score(t, px, w, h, 1) : score(t, px, w, h);
            double norm = raw / t.threshold;
            if (norm < nearestNorm) {
                nearestNorm = norm;
                nearest = t.name;
            }
            if (norm < 1.0 && norm < bestNorm) {
                bestNorm = norm;
                best = t;
                bestRaw = raw;
            }
        }

        // main에 포함된 예전 TemplateData와 독립적으로 레벨업 타이틀을 판정한다.
        Template levelTemplate = LevelUpTemplateData.TEMPLATE;
        double levelRaw = score(levelTemplate, px, w, h);
        double levelNorm = levelRaw / levelTemplate.threshold;
        if (levelNorm < nearestNorm) {
            nearestNorm = levelNorm;
            nearest = levelTemplate.name;
        }
        if (levelNorm < 1.0 && levelNorm < bestNorm) {
            if (whitePanel == null) whitePanel = hasWhitePanel(px, w, h);
            if (!whitePanel) {
                bestNorm = levelNorm;
                best = levelTemplate;
                bestRaw = levelRaw;
            }
        }

        if (best != null) {
            return new Detection(stateOf(best.name), lit, bestRaw,
                    false, Double.NaN, Double.NaN, null);
        }

        boolean box = whiteRatio(px, w, h, DIALOG_BOX_RECT) >= DIALOG_BOX_RATIO;
        boolean bubble = !box
                && whiteRatio(px, w, h, DIALOG_BUBBLE_RECT) >= DIALOG_BUBBLE_RATIO;
        if (box || bubble) {
            return new Detection(State.DIALOG, lit, 0,
                    bubble, Double.NaN, Double.NaN, null);
        }

        double[] btn = findPopupButton(px, w, h);
        if (btn != null) {
            return new Detection(State.POPUP_OK, lit, 0,
                    false, btn[0], btn[1], null);
        }

        String hint = nearest == null ? null
                : nearest + " " + String.format("%.1f", nearestNorm);
        return new Detection(State.UNKNOWN, lit, 0,
                false, Double.NaN, Double.NaN, hint);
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

    private static double score(Template t, int[] px, int w, int h) {
        return score(t, px, w, h, t.rects.length);
    }

    private static double score(Template t, int[] px, int w, int h, int maxRects) {
        double worst = 0;
        for (int i = 0; i < Math.min(t.rects.length, maxRects); i++) {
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
                    double sumLum = 0;
                    for (int y = ya; y < yb; y++) {
                        int row = y * w;
                        for (int x = xa; x < xb; x++) sumLum += lum(px[row + x]);
                    }
                    double mean = sumLum / ((double) (yb - ya) * (xb - xa));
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
            if (meanLum(px, w, h,
                    new double[]{x0, SLOT_RECT[1], x1, SLOT_RECT[3]}) > SLOT_LIT_LUM) {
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
                if (lum(px[row + x]) > WHITE_LUM) white++;
                total++;
            }
        }
        return total == 0 ? 0 : (double) white / total;
    }

    /** 기준 좌표 한 줄(yRef)의 x0~x1 구간에서 밝거나 어두운 픽셀 비율 */
    private static double rowFrac(int[] px, int w, int h, int yRef,
                                  double x0, double x1, boolean white, double th) {
        int y = clamp((int) ((yRef + 0.5) / REF_H * h), 0, h - 1);
        int xa = clamp((int) (x0 / REF_W * w), 0, w - 1);
        int xb = clamp(Math.max(xa + 1, (int) (x1 / REF_W * w)), xa + 1, w);
        int n = 0;
        int row = y * w;
        for (int x = xa; x < xb; x++) {
            float l = lum(px[row + x]);
            if (white ? l > th : l < th) n++;
        }
        return (double) n / (xb - xa);
    }

    private static double rowsFrac(int[] px, int w, int h, int y0, int y1,
                                   double x0, double x1, boolean white, double th) {
        double s = 0;
        for (int y = y0; y < y1; y++) {
            s += rowFrac(px, w, h, y, x0, x1, white, th);
        }
        return s / (y1 - y0);
    }

    private static boolean hasWhitePanel(int[] px, int w, int h) {
        int run = 0;
        for (int y = 400; y < 1100; y++) {
            if (rowFrac(px, w, h, y, 44, 66, true, 225) >= 0.9) {
                if (++run >= 40) return true;
            } else {
                run = 0;
            }
        }
        return false;
    }

    private static double[] findPopupButton(int[] px, int w, int h) {
        int start = -1;
        int last = -1;
        int gap = 0;
        for (int y = POPUP_Y0; y <= POPUP_Y1 + POPUP_MAX_GAP + 1; y++) {
            boolean ok = y < POPUP_Y1
                    && rowFrac(px, w, h, y, 60, 170, true, 225) >= 0.9
                    && rowFrac(px, w, h, y, 480, 590, true, 225) >= 0.9
                    && rowFrac(px, w, h, y, 215, 430, false, 110) >= 0.35;
            if (ok) {
                if (start < 0) start = y;
                last = y;
                gap = 0;
            } else if (start >= 0 && ++gap > POPUP_MAX_GAP) {
                double[] result = checkButtonBlock(px, w, h, start, last);
                if (result != null) return result;
                start = -1;
            }
        }
        return null;
    }

    private static double[] checkButtonBlock(int[] px, int w, int h, int a, int b) {
        int len = b - a + 1;
        if (len < 40 || len > 110 || b >= POPUP_Y1 - 8) return null;
        double above = rowsFrac(px, w, h, a - 7, a - 3, 215, 430, true, 225);
        double below = rowsFrac(px, w, h, b + 4, b + 8, 215, 430, true, 225);
        if (above < 0.8 || below < 0.8) return null;
        return new double[]{REF_W / 2, (a + b) / 2.0};
    }
}
