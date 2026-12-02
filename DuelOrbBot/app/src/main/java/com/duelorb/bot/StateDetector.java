package com.duelorb.bot;

/**
 * 화면 캡처(ARGB int 배열)를 보고 지금이 어떤 화면인지 판정한다.
 * 모든 좌표는 648x1404 기준 비율로 환산하므로 캡처 해상도가 달라도 동작한다.
 * 안드로이드 API를 쓰지 않아 PC에서도 테스트할 수 있다.
 */
public final class StateDetector {

    public enum State {
        UNKNOWN,
        HOME,
        ITEM_POPUP,
        CONFIRM_POPUP,
        USED_POPUP,
        DUEL_SELECT,
        VICTORY,
        RESULT,
        EVENT_ITEM,
        DIALOG
    }

    public static final class Detection {
        public final State state;
        public final int litSlots;
        public final double score;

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

    private static final double[] SLOT_RECT = {55, 100, 272, 140};
    private static final int SLOT_COUNT = 10;
    private static final double SLOT_LIT_LUM = 130.0;

    private static final double[] DIALOG_RECT = {10, 1300, 590, 1395};
    private static final double DIALOG_WHITE_LUM = 215.0;
    private static final double DIALOG_WHITE_RATIO = 0.85;

    /**
     * Accessibility screenshot color conversion can differ slightly from the old
     * MediaProjection ImageReader path. EVENT is a two-region match (popup banner
     * AND confirm-button region), so allow a wider luminance tolerance only after
     * no normal template has matched. Other states retain their original thresholds.
     */
    private static final double EVENT_FALLBACK_MAX_SCORE = 55.0;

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

    /** @param px ARGB pixels in row-major order, length w*h */
    public Detection detect(int[] px, int w, int h) {
        int lit = countLitSlots(px, w, h);

        Template best = null;
        double bestNorm = Double.MAX_VALUE;
        double bestRaw = 0;
        Template eventTemplate = null;

        for (Template template : TemplateData.ALL) {
            if ("EVENT".equals(template.name)) {
                eventTemplate = template;
            }
            double raw = score(template, px, w, h);
            double norm = raw / template.threshold;
            if (norm < 1.0 && norm < bestNorm) {
                bestNorm = norm;
                best = template;
                bestRaw = raw;
            }
        }

        if (best != null) {
            return new Detection(stateOf(best.name), lit, bestRaw);
        }

        // Narrow fallback: only EVENT is relaxed, and both event template regions
        // must still match. This prevents broad color-only matching.
        double eventScore = Double.MAX_VALUE;
        if (eventTemplate != null) {
            eventScore = score(eventTemplate, px, w, h);
            if (eventScore <= EVENT_FALLBACK_MAX_SCORE) {
                return new Detection(State.EVENT_ITEM, lit, eventScore);
            }
        }

        if (whiteRatio(px, w, h, DIALOG_RECT) >= DIALOG_WHITE_RATIO) {
            return new Detection(State.DIALOG, lit, 0);
        }

        // Preserve the EVENT candidate score for on-device diagnosis.
        return new Detection(State.UNKNOWN, lit,
                eventScore == Double.MAX_VALUE ? 0 : eventScore);
    }

    private static float lum(int argb) {
        int r = (argb >> 16) & 0xFF;
        int g = (argb >> 8) & 0xFF;
        int b = argb & 0xFF;
        return 0.299f * r + 0.587f * g + 0.114f * b;
    }

    private static int clamp(int value, int low, int high) {
        return value < low ? low : (value > high ? high : value);
    }

    /** Returns the largest mean luminance difference across all template regions. */
    private static double score(Template template, int[] px, int w, int h) {
        double worst = 0;
        for (int i = 0; i < template.rects.length; i++) {
            double[] rect = template.rects[i];
            int gridW = template.gw[i];
            int gridH = template.gh[i];
            float[] reference = template.values[i];
            double sum = 0;

            for (int gy = 0; gy < gridH; gy++) {
                int ya = (int) ((rect[1] + (rect[3] - rect[1]) * gy / gridH) / REF_H * h);
                int yb = (int) ((rect[1] + (rect[3] - rect[1]) * (gy + 1) / gridH) / REF_H * h);
                ya = clamp(ya, 0, h - 1);
                yb = clamp(Math.max(ya + 1, yb), ya + 1, h);

                for (int gx = 0; gx < gridW; gx++) {
                    int xa = (int) ((rect[0] + (rect[2] - rect[0]) * gx / gridW) / REF_W * w);
                    int xb = (int) ((rect[0] + (rect[2] - rect[0]) * (gx + 1) / gridW) / REF_W * w);
                    xa = clamp(xa, 0, w - 1);
                    xb = clamp(Math.max(xa + 1, xb), xa + 1, w);

                    double luminanceSum = 0;
                    for (int y = ya; y < yb; y++) {
                        int row = y * w;
                        for (int x = xa; x < xb; x++) {
                            luminanceSum += lum(px[row + x]);
                        }
                    }

                    double mean = luminanceSum / ((double) (yb - ya) * (xb - xa));
                    sum += Math.abs(mean - reference[gy * gridW + gx]);
                }
            }

            double difference = sum / (gridW * gridH);
            if (difference > worst) worst = difference;
        }
        return worst;
    }

    private static int countLitSlots(int[] px, int w, int h) {
        int count = 0;
        double slotW = (SLOT_RECT[2] - SLOT_RECT[0]) / SLOT_COUNT;
        for (int i = 0; i < SLOT_COUNT; i++) {
            double x0 = SLOT_RECT[0] + slotW * i;
            double x1 = x0 + slotW;
            if (meanLum(px, w, h, new double[]{x0, SLOT_RECT[1], x1, SLOT_RECT[3]})
                    > SLOT_LIT_LUM) {
                count++;
            }
        }
        return count;
    }

    private static double meanLum(int[] px, int w, int h, double[] rect) {
        int xa = clamp((int) (rect[0] / REF_W * w), 0, w - 1);
        int xb = clamp(Math.max(xa + 1, (int) (rect[2] / REF_W * w)), xa + 1, w);
        int ya = clamp((int) (rect[1] / REF_H * h), 0, h - 1);
        int yb = clamp(Math.max(ya + 1, (int) (rect[3] / REF_H * h)), ya + 1, h);
        double sum = 0;
        for (int y = ya; y < yb; y++) {
            int row = y * w;
            for (int x = xa; x < xb; x++) sum += lum(px[row + x]);
        }
        return sum / ((double) (yb - ya) * (xb - xa));
    }

    private static double whiteRatio(int[] px, int w, int h, double[] rect) {
        int xa = clamp((int) (rect[0] / REF_W * w), 0, w - 1);
        int xb = clamp(Math.max(xa + 1, (int) (rect[2] / REF_W * w)), xa + 1, w);
        int ya = clamp((int) (rect[1] / REF_H * h), 0, h - 1);
        int yb = clamp(Math.max(ya + 1, (int) (rect[3] / REF_H * h)), ya + 1, h);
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
