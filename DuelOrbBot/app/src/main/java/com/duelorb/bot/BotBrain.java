package com.duelorb.bot;

/**
 * 판정된 화면 상태를 받아 다음 동작을 결정한다.
 * OCR 결과가 "레벨 업"과 일치할 때만 보상 화면 중앙을 누른다.
 *
 * 좌표는 648x1404 기준이며 실제 화면 크기에 비례해 변환된다.
 */
public final class BotBrain {

    public static final class Action {
        public final String name;
        public final double x;
        public final double y;
        public final long cooldownMs;
        public final int maxRepeat;

        Action(String name, double x, double y, long cooldownMs, int maxRepeat) {
            this.name = name;
            this.x = x;
            this.y = y;
            this.cooldownMs = cooldownMs;
            this.maxRepeat = maxRepeat;
        }
    }

    static final Action OPEN_ITEM = new Action("① 아이템 창 열기(+ 왼쪽)", 200, 121, 1500, 6);
    static final Action USE_ORB = new Action("① 듀얼 오브 사용", 396, 463, 1500, 6);
    static final Action CONFIRM_YES = new Action("② 예", 455, 763, 1500, 6);
    static final Action USED_OK = new Action("③ 확인", 323, 790, 1500, 6);
    static final Action PICK_NORMAL = new Action("④ 일반 듀얼리스트 선택", 597, 745, 2500, 6);
    static final Action AUTO_DUEL = new Action("④ 자동 듀얼", 487, 1255, 3000, 6);

    // Existing fast advance zones. The next screen is rechecked between taps.
    static final Action VICTORY_OK = new Action("승리/경험치 화면 넘기기", 323, 1337, 300, 5);
    static final Action RESULT_NEXT = new Action("듀얼 결과 다음", 323, 1345, 300, 5);
    static final Action REWARD_CENTER_TAP = new Action("레벨 업 문구 확인 · 화면 중앙", 324, 702, 350, 1);
    static final Action EVENT_OK = new Action("이벤트 아이템 확인", 323, 865, 1500, 6);
    static final Action DIALOG_TAP = new Action("대화창 넘기기", 324, 1230, 300, 5);

    static final int STABLE_FRAMES = 2;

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

    private StateDetector.State lastState = StateDetector.State.UNKNOWN;
    private int sameCount = 0;
    private long nextAllowedMs = 0;
    private String lastActionName = null;
    private int repeat = 0;

    // OCR is armed only after a duel victory/result sequence. It never causes a
    // center tap unless the Korean OCR engine explicitly finds the phrase "레벨 업".
    private boolean levelUpOcrArmed = false;
    private boolean levelUpCenterTapped = false;

    private int duelsDone = 0;
    private int orbsUsed = 0;

    public int getDuelsDone() { return duelsDone; }
    public int getOrbsUsed() { return orbsUsed; }

    public boolean shouldCheckLevelUpText() {
        return levelUpOcrArmed && !levelUpCenterTapped;
    }

    public void reset() {
        lastState = StateDetector.State.UNKNOWN;
        sameCount = 0;
        nextAllowedMs = 0;
        lastActionName = null;
        repeat = 0;
        levelUpOcrArmed = false;
        levelUpCenterTapped = false;
    }

    public Decision decide(StateDetector.Detection d, long nowMs) {
        return decide(d, nowMs, false);
    }

    public Decision decide(StateDetector.Detection d, long nowMs, boolean levelUpTextDetected) {
        if (d.state == lastState) {
            sameCount++;
        } else {
            lastState = d.state;
            sameCount = 1;
        }

        // Arm OCR after a victory/result. Keep it armed across the post-duel
        // dialogue and event confirmation screens; disarm on return to regular menus.
        if (d.state == StateDetector.State.VICTORY
                || d.state == StateDetector.State.RESULT) {
            levelUpOcrArmed = true;
        }

        // Exact OCR match takes priority over every normal button action.
        // It is the only condition allowed to use the screen-center coordinate.
        if (levelUpOcrArmed && levelUpTextDetected && !levelUpCenterTapped
                && nowMs >= nextAllowedMs) {
            levelUpCenterTapped = true;
            levelUpOcrArmed = false;
            nextAllowedMs = nowMs + REWARD_CENTER_TAP.cooldownMs;
            lastActionName = REWARD_CENTER_TAP.name;
            repeat = 1;
            return new Decision(REWARD_CENTER_TAP, null,
                    "\"레벨 업\" 문구 확인 · 화면 중앙 탭");
        }

        if (d.state == StateDetector.State.UNKNOWN) {
            return new Decision(null, null,
                    levelUpOcrArmed
                            ? "\"레벨 업\" 문구 OCR 확인 중"
                            : "대기 중(듀얼 진행/화면 전환)");
        }

        // Ordinary unknown screens do not use any fallback tap.
        // Only recognized next/confirm/dialog buttons are processed below.
        if (d.state != StateDetector.State.VICTORY
                && d.state != StateDetector.State.RESULT
                && d.state != StateDetector.State.DIALOG
                && d.state != StateDetector.State.EVENT_ITEM) {
            levelUpOcrArmed = false;
            levelUpCenterTapped = false;
        }

        int requiredFrames = isFastAdvanceState(d.state) ? 1 : STABLE_FRAMES;
        if (sameCount < requiredFrames) {
            return new Decision(null, null, "화면 확인 중: " + d.state);
        }
        if (nowMs < nextAllowedMs) {
            return new Decision(null, null, "대기: " + d.state);
        }

        Action a = actionFor(d);
        if (a == null) return new Decision(null, null, "대기");

        if (a.name.equals(lastActionName)) repeat++;
        else {
            lastActionName = a.name;
            repeat = 1;
        }

        if (repeat > a.maxRepeat) {
            return new Decision(null,
                    "'" + a.name + "' 을(를) " + a.maxRepeat + "번 눌러도 화면이 바뀌지 않아 멈췄습니다."
                            + (a == USE_ORB || a == CONFIRM_YES
                            ? " (듀얼 오브가 부족할 수 있습니다)" : ""),
                    "막힘");
        }

        nextAllowedMs = nowMs + a.cooldownMs;
        if (a == VICTORY_OK || a == RESULT_NEXT) {
            levelUpOcrArmed = true;
        }
        if (a == VICTORY_OK && repeat == 1) duelsDone++;
        if (a == CONFIRM_YES) orbsUsed++;

        return new Decision(a, null, a.name);
    }

    private static boolean isFastAdvanceState(StateDetector.State state) {
        return state == StateDetector.State.DIALOG
                || state == StateDetector.State.VICTORY
                || state == StateDetector.State.RESULT;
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
            case EVENT_ITEM: return EVENT_OK;
            case DIALOG: return DIALOG_TAP;
            default: return null;
        }
    }
}
