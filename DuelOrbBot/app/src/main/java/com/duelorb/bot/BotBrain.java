package com.duelorb.bot;

/**
 * 판정된 화면 상태를 받아 "다음에 어디를 누를지" 결정한다.
 * 안드로이드 API를 쓰지 않으므로 PC에서 시나리오 시뮬레이션이 가능하다.
 *
 * 좌표는 648x1404 기준 스크린샷 좌표이며, 실제 탭 때 화면 비율로 환산된다.
 */
public final class BotBrain {

    public static final class Action {
        public final String name;
        public final double x;        // 648 기준
        public final double y;        // 1404 기준
        public final long cooldownMs; // 이 탭 후 다음 탭까지 최소 대기
        public final int maxRepeat;   // 같은 동작이 사이에 다른 동작 없이 이만큼 반복되면 "막힘"으로 간주

        Action(String name, double x, double y, long cooldownMs, int maxRepeat) {
            this.name = name;
            this.x = x;
            this.y = y;
            this.cooldownMs = cooldownMs;
            this.maxRepeat = maxRepeat;
        }
    }

    // ---- 탭 좌표(스크린샷 기준) : 필요하면 여기만 고치면 된다 -------------------
    static final Action OPEN_ITEM = new Action("① 아이템 창 열기(+ 왼쪽)", 200, 121, 1500, 6);
    static final Action USE_ORB = new Action("① 듀얼 오브 사용", 396, 463, 1500, 6);
    static final Action CONFIRM_YES = new Action("② 예", 455, 763, 1500, 6);
    static final Action USED_OK = new Action("③ 확인", 323, 790, 1500, 6);
    static final Action PICK_NORMAL = new Action("④ 일반 듀얼리스트 선택", 597, 745, 2500, 6);
    static final Action AUTO_DUEL = new Action("④ 자동 듀얼", 487, 1255, 3000, 6);
    static final Action VICTORY_OK = new Action("승리 확인", 323, 1337, 1500, 6);
    static final Action RESULT_NEXT = new Action("듀얼 결과 다음", 323, 1345, 1500, 8);
    static final Action EVENT_OK = new Action("이벤트 아이템 확인", 323, 865, 1500, 6);
    static final Action DIALOG_TAP = new Action("대화창 넘기기", 324, 1230, 1000, 40);

    /** 같은 화면이 연속으로 이만큼 관측돼야 탭한다(화면 전환 중 오탭 방지). */
    static final int STABLE_FRAMES = 2;

    // After a result screen, allow one guarded tap on an unrecognized reward screen.
    // Three consecutive UNKNOWN frames help avoid tapping during a brief transition.
    private static final int UNKNOWN_AFTER_RESULT_STABLE_FRAMES = 3;

    /** decide()가 돌려주는 결과 */
    public static final class Decision {
        public final Action tap;       // null이면 이번엔 탭하지 않음
        public final String stopReason; // null이 아니면 봇을 멈춰야 함
        public final String note;      // 오버레이에 보여줄 한 줄 상태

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

    private boolean allowUnknownResultAdvance = false;
    private int unknownResultAdvanceTaps = 0;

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
        allowUnknownResultAdvance = false;
        unknownResultAdvanceTaps = 0;
    }

    public Decision decide(StateDetector.Detection d, long nowMs) {
        if (d.state == lastState) sameCount++;
        else {
            lastState = d.state;
            sameCount = 1;
        }

        if (d.state == StateDetector.State.UNKNOWN) {
            /*
             * Level-up reward screens are not in the current template set.
             * The user confirmed that tapping anywhere advances that screen, so reuse
             * the existing bottom RESULT_NEXT coordinate, but only once and only after
             * the unknown screen has remained stable for three captures after RESULT.
             */
            if (allowUnknownResultAdvance
                    && unknownResultAdvanceTaps == 0
                    && sameCount >= UNKNOWN_AFTER_RESULT_STABLE_FRAMES
                    && nowMs >= nextAllowedMs) {
                unknownResultAdvanceTaps++;
                nextAllowedMs = nowMs + RESULT_NEXT.cooldownMs;
                return new Decision(RESULT_NEXT, null, "레벨업 보상 화면 넘기기");
            }
            return new Decision(null, null,
                    allowUnknownResultAdvance
                            ? "결과 후 보상/전환 화면 확인 중"
                            : "대기 중(듀얼 진행/화면 전환)");
        }

        // A known screen means the unrecognized post-result overlay has passed.
        if (d.state != StateDetector.State.RESULT) {
            allowUnknownResultAdvance = false;
            unknownResultAdvanceTaps = 0;
        }

        if (sameCount < STABLE_FRAMES) return new Decision(null, null, "화면 확인 중: " + d.state);
        if (nowMs < nextAllowedMs) return new Decision(null, null, "대기: " + d.state);

        Action a = actionFor(d);
        if (a == null) return new Decision(null, null, "대기");

        // 같은 동작이 반복되기만 하면 막힌 것(오브 소진, 좌표 불일치 등)
        if (a.name.equals(lastActionName)) repeat++;
        else {
            lastActionName = a.name;
            repeat = 1;
        }
        if (repeat > a.maxRepeat) {
            return new Decision(null,
                    "'" + a.name + "' 을(를) " + a.maxRepeat + "번 눌러도 화면이 바뀌지 않아 멈췄습니다."
                            + (a == USE_ORB || a == CONFIRM_YES ? " (듀얼 오브가 부족할 수 있습니다)" : ""),
                    "막힘");
        }

        nextAllowedMs = nowMs + a.cooldownMs;
        if (a == RESULT_NEXT) {
            allowUnknownResultAdvance = true;
            unknownResultAdvanceTaps = 0;
        }
        if (a == VICTORY_OK) duelsDone++;
        if (a == CONFIRM_YES) orbsUsed++;
        return new Decision(a, null, a.name);
    }

    private Action actionFor(StateDetector.Detection d) {
        switch (d.state) {
            case HOME:
                // 사진5처럼 불이 들어와 있으면 ④, 사진1·2처럼 비었으면 ①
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
