package com.duelorb.bot;

/**
 * 화면 판정 결과를 다음 터치로 변환한다.
 * 좌표는 648x1404 기준이며 BotService가 실제 화면 크기에 맞춰 환산한다.
 */
public final class BotBrain {

    static final int STABLE_FRAMES = 2;
    static final double CX = 324, CY = 702;

    public static final class Action {
        public final String name;
        public final double x;
        public final double y;
        public final double[][] pts;
        public final long delayBeforeMs;
        public final long gapMs;
        public final long cooldownMs;
        public final int maxRepeat;
        public final int stable;

        Action(String name, double x, double y, long cooldownMs, int maxRepeat) {
            this(name, new double[][]{{x, y}}, 0, 0, cooldownMs, maxRepeat, STABLE_FRAMES);
        }

        Action(String name, double[][] pts, long gapMs, long cooldownMs,
               int maxRepeat, int stable) {
            this(name, pts, 0, gapMs, cooldownMs, maxRepeat, stable);
        }

        Action(String name, double[][] pts, long delayBeforeMs, long gapMs,
               long cooldownMs, int maxRepeat, int stable) {
            if (pts == null || pts.length == 0) {
                throw new IllegalArgumentException("Action needs at least one tap point");
            }
            this.name = name;
            this.pts = pts;
            this.x = pts[0][0];
            this.y = pts[0][1];
            this.delayBeforeMs = delayBeforeMs;
            this.gapMs = gapMs;
            this.cooldownMs = cooldownMs;
            this.maxRepeat = maxRepeat;
            this.stable = stable;
        }
    }

    private static Action repeatedTap(String name, double x, double y, int count,
                                      long gapMs, long cooldownMs, int maxRepeat) {
        double[][] pts = new double[count][2];
        for (int i = 0; i < count; i++) {
            pts[i][0] = x;
            pts[i][1] = y;
        }
        // One recognized frame is enough for fast post-duel screens.
        return new Action(name, pts, gapMs, cooldownMs, maxRepeat, 1);
    }

    // ---- 일반 메뉴 동작 ----------------------------------------------------
    static final Action OPEN_ITEM = new Action("① 아이템 창 열기(+ 왼쪽)", 200, 121, 1500, 6);
    static final Action USE_ORB = new Action("① 듀얼 오브 사용", 396, 463, 1500, 6);
    static final Action CONFIRM_YES = new Action("② 예", 455, 763, 1500, 6);
    static final Action USED_OK = new Action("③ 확인", 323, 790, 1500, 6);
    static final Action PICK_NORMAL = new Action("④ 일반 듀얼리스트 선택", 597, 745, 2500, 6);
    static final Action AUTO_DUEL = new Action("④ 자동 듀얼", 487, 1255, 3000, 6);

    // Five quick taps at the original confirmation/next/dialogue locations.
    static final Action VICTORY_OK = repeatedTap("승리/경험치 화면 빠르게 넘기기",
            323, 1337, 5, 60, 350, 20);
    static final Action RESULT_NEXT = repeatedTap("듀얼 결과 다음 자리 5연타",
            324, 1326, 5, 60, 350, 80);
    static final Action DIALOG_TAP = repeatedTap("대화창 빠르게 넘기기",
            324, 1170, 5, 60, 350, 60);

    /**
     * Level-up animations need time to finish before the input is accepted.
     * Wait 500ms after recognition, then tap the exact center twice with a
     * 250ms interval. The delay is scheduled by BotService, not busy-waited here.
     */
    static final Action LEVEL_UP_TAP = new Action("레벨업 화면 · 0.5초 대기 후 정중앙 2회",
            new double[][]{{CX, CY}, {CX, CY}}, 500, 250, 1200, 1, 1);

    static final Action EVENT_OK = new Action("이벤트 아이템 확인", 323, 865, 1200, 6);

    static Action popupOk(double x, double y) {
        return new Action("팝업 확인 버튼", x, y, 1500, 6);
    }

    public static final class Decision {
        public final Action tap;
        public final String stopReason;
        public final String note;

        Decision(Action tap, String stopReason, String note) {
            this.tap = tap;
            this.stopReason = stopReason;
            this.note = note;
        }
    }

    private static final int PH_NONE = 0, PH_DUEL = 1, PH_POST = 2;

    private StateDetector.State lastState = StateDetector.State.UNKNOWN;
    private int sameCount = 0;
    private long nextAllowedMs = 0;
    private String lastActionName = null;
    private int repeat = 0;
    private int phase = PH_NONE;

    private boolean levelUpCenterTapped = false;
    private long levelUpTapTimeMs = 0;

    private int duelsDone = 0;
    private int orbsUsed = 0;

    public int getDuelsDone() { return duelsDone; }
    public int getOrbsUsed() { return orbsUsed; }

    public void reset() {
        lastState = StateDetector.State.UNKNOWN;
        sameCount = 0;
        nextAllowedMs = 0;
        lastActionName = null;
        repeat = 0;
        phase = PH_NONE;
        levelUpCenterTapped = false;
        levelUpTapTimeMs = 0;
    }

    public Decision decide(StateDetector.Detection d, long nowMs) {
        if (d.state == lastState) {
            sameCount++;
        } else {
            lastState = d.state;
            sameCount = 1;
        }

        updatePhase(d);

        // 한 번의 레벨업 화면에서 중앙 2회 터치는 딱 한 묶음만 보낸다.
        if (d.state != StateDetector.State.LEVEL_UP
                && d.state != StateDetector.State.UNKNOWN) {
            levelUpCenterTapped = false;
            levelUpTapTimeMs = 0;
        }

        Action action;
        if (d.state == StateDetector.State.UNKNOWN) {
            if (phase != PH_POST) {
                return new Decision(null, null, "대기 중(듀얼 진행/화면 전환)");
            }
            if (levelUpCenterTapped && nowMs - levelUpTapTimeMs < 1200) {
                return new Decision(null, null, "레벨업 중앙 2회 입력 · 화면 전환 대기");
            }
            // 승리/결과 이후 UNKNOWN 프레임에서만 '다음' 버튼 자리를 누른다.
            action = RESULT_NEXT;
        } else if (d.state == StateDetector.State.LEVEL_UP) {
            if (phase != PH_POST) {
                return new Decision(null, null, "대기: 레벨업 화면(듀얼 종료 확인 전)");
            }
            if (levelUpCenterTapped) {
                return new Decision(null, null, "레벨업 중앙 2회 입력 완료 · 화면 전환 대기");
            }
            action = LEVEL_UP_TAP;
        } else {
            action = actionFor(d);
            if (action == null) return new Decision(null, null, "대기: " + d.state);
        }

        if (sameCount < action.stable) {
            return new Decision(null, null, "화면 확인 중: " + d.state);
        }
        if (nowMs < nextAllowedMs) {
            return new Decision(null, null, "대기: " + d.state);
        }

        if (action.name.equals(lastActionName)) {
            repeat++;
        } else {
            lastActionName = action.name;
            repeat = 1;
        }

        if (repeat > action.maxRepeat) {
            return new Decision(null,
                    "'" + action.name + "' 동작이 " + action.maxRepeat + "회 반복되어 자동화를 멈췄습니다.",
                    "막힘");
        }

        nextAllowedMs = nowMs + action.cooldownMs;
        if (action == VICTORY_OK && repeat == 1) duelsDone++;
        if (action == CONFIRM_YES) orbsUsed++;
        if (action == AUTO_DUEL) phase = PH_DUEL;
        if (action == LEVEL_UP_TAP) {
            // Mark as scheduled immediately, so the 350ms poll cannot queue
            // another center-tap batch while the 500ms delay is counting down.
            levelUpCenterTapped = true;
            levelUpTapTimeMs = nowMs;
        }
        return new Decision(action, null,
                action.delayBeforeMs > 0 ? "레벨업 화면 · 0.5초 대기 후 중앙 터치" : action.name);
    }

    private void updatePhase(StateDetector.Detection d) {
        switch (d.state) {
            case VICTORY:
            case RESULT:
            case EVENT_ITEM:
                phase = PH_POST;
                break;
            case HOME:
            case ITEM_POPUP:
            case CONFIRM_POPUP:
            case USED_POPUP:
                if (sameCount >= 2) phase = PH_NONE;
                break;
            default:
                break;
        }
    }

    private Action actionFor(StateDetector.Detection d) {
        switch (d.state) {
            case HOME:
                return d.litSlots >= 1 ? PICK_NORMAL : OPEN_ITEM;
            case ITEM_POPUP: return USE_ORB;
            case CONFIRM_POPUP: return CONFIRM_YES;
            case USED_POPUP: return USED_OK;
            case DUEL_SELECT: return AUTO_DUEL;
            case VICTORY: return VICTORY_OK;
            case RESULT: return RESULT_NEXT;
            case LEVEL_UP: return phase == PH_POST ? LEVEL_UP_TAP : null;
            case EVENT_ITEM: return EVENT_OK;
            case POPUP_OK:
                return phase == PH_POST ? popupOk(d.popupX, d.popupY) : null;
            case DIALOG:
                if (d.bubble && phase == PH_NONE) return null;
                return DIALOG_TAP;
            default: return null;
        }
    }
}
