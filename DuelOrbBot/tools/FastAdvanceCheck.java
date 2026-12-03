package com.duelorb.bot;

/** Pure-Java regression checks for the requested quick-advance tap policy. */
public final class FastAdvanceCheck {

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS: " + message);
    }

    private static StateDetector.Detection detection(StateDetector.State state) {
        return new StateDetector.Detection(state, 0, 0, false,
                Double.NaN, Double.NaN, null);
    }

    private static void checkRepeatedPoint(BotBrain.Action action, int count,
                                           double x, double y, String label) {
        check(action != null && action.pts.length == count, label + " tap count = " + count);
        for (double[] point : action.pts) {
            check(point[0] == x && point[1] == y, label + " all taps use original target");
        }
    }

    public static void main(String[] args) {
        // An UNKNOWN screen before a recognized duel end must never be tapped.
        BotBrain preDuel = new BotBrain();
        BotBrain.Decision unknownBefore = preDuel.decide(
                detection(StateDetector.State.UNKNOWN), 1000);
        check(unknownBefore.tap == null, "UNKNOWN before duel end stays tap-free");

        // Result and victory screens act on the first recognized frame, not after stabilization.
        BotBrain flow = new BotBrain();
        BotBrain.Decision victory = flow.decide(detection(StateDetector.State.VICTORY), 1000);
        checkRepeatedPoint(victory.tap, 5, 323, 1337, "victory/experience");

        BotBrain.Decision result = flow.decide(detection(StateDetector.State.RESULT), 1400);
        checkRepeatedPoint(result.tap, 5, 324, 1326, "duel result next-button zone");

        // If the animation frame temporarily becomes UNKNOWN, keep tapping only
        // the result-next target while the post-duel phase is armed.
        BotBrain.Decision resultMotion = flow.decide(
                detection(StateDetector.State.UNKNOWN), 1800);
        checkRepeatedPoint(resultMotion.tap, 5, 324, 1326, "UNKNOWN result transition");

        // The level-up state takes priority over result-next and sends exactly two
        // taps at screen center. Repeated frames of the same level-up screen do not
        // send a third or fourth tap.
        BotBrain.Decision levelUp = flow.decide(detection(StateDetector.State.LEVEL_UP), 2200);
        checkRepeatedPoint(levelUp.tap, 2, 324, 702, "level-up reward center");
        check(levelUp.tap.delayBeforeMs == 500,
                "level-up taps wait 500ms after screen recognition");
        check(levelUp.tap.gapMs == 250,
                "two center taps are separated by 250ms");
        BotBrain.Decision levelUpAgain = flow.decide(
                detection(StateDetector.State.LEVEL_UP), 3200);
        check(levelUpAgain.tap == null, "same level-up screen is not tapped a second time");

        BotBrain.Decision levelUpTransition = flow.decide(
                detection(StateDetector.State.UNKNOWN), 3300);
        check(levelUpTransition.tap == null,
                "brief UNKNOWN immediately after level-up waits for transition");

        // A regular dialogue screen also uses five short taps at the existing location.
        BotBrain.Decision dialog = flow.decide(detection(StateDetector.State.DIALOG), 3700);
        checkRepeatedPoint(dialog.tap, 5, 324, 1170, "dialogue");

        // The level-up result must remain isolated from ordinary duel UNKNOWN frames.
        BotBrain duel = new BotBrain();
        duel.decide(detection(StateDetector.State.DUEL_SELECT), 0);
        duel.decide(detection(StateDetector.State.UNKNOWN), 4000);
        BotBrain.Decision inDuel = duel.decide(detection(StateDetector.State.UNKNOWN), 4500);
        check(inDuel.tap == null, "UNKNOWN during duel remains tap-free");

        System.out.println("All fast-advance checks passed.");
    }
}
