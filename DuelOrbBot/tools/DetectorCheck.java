package com.duelorb.bot;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Checks two supplied screenshots:
 *   java ... com.duelorb.bot.DetectorCheck <level-up-image> <result-image>
 */
public final class DetectorCheck {

    private static StateDetector.Detection detect(String path) throws Exception {
        BufferedImage source = ImageIO.read(new File(path));
        if (source == null) throw new IllegalArgumentException("Cannot read image: " + path);
        BufferedImage normalized = new BufferedImage(648, 1404, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = normalized.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(source, 0, 0, 648, 1404, null);
        graphics.dispose();
        int[] pixels = normalized.getRGB(0, 0, 648, 1404, null, 0, 648);
        return new StateDetector().detect(pixels, 648, 1404);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        System.out.println("PASS: " + message);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException(
                    "Usage: DetectorCheck <level-up-image> <result-image>");
        }

        StateDetector.Detection level = detect(args[0]);
        StateDetector.Detection result = detect(args[1]);
        System.out.println("Level-up screenshot: " + level);
        System.out.println("Result screenshot:   " + result);

        check(level.state == StateDetector.State.LEVEL_UP,
                "level-up screenshot is recognized as LEVEL_UP");

        // A dragged overlay can cover the result banner and make the frame UNKNOWN.
        // Once VICTORY was recognized, either RESULT or UNKNOWN must use the same
        // next-button target rather than waiting for the button to appear.
        BotBrain brain = new BotBrain();
        brain.decide(new StateDetector.Detection(StateDetector.State.VICTORY,
                0, 0, false, Double.NaN, Double.NaN, null), 0);
        BotBrain.Decision resultDecision = brain.decide(result, 500);
        check(resultDecision.tap == BotBrain.RESULT_NEXT
                        || (result.state == StateDetector.State.UNKNOWN
                        && resultDecision.tap == BotBrain.RESULT_NEXT),
                "post-duel result frame taps the next-button target");
        check(resultDecision.tap.pts.length == 5,
                "result next-button target receives five quick taps");
        for (double[] point : resultDecision.tap.pts) {
            check(point[0] == 324 && point[1] == 1326,
                    "all result taps stay on the original next-button target");
        }

        BotBrain levelBrain = new BotBrain();
        levelBrain.decide(new StateDetector.Detection(StateDetector.State.RESULT,
                0, 0, false, Double.NaN, Double.NaN, null), 0);
        BotBrain.Decision levelDecision = levelBrain.decide(level, 500);
        check(levelDecision.tap == BotBrain.LEVEL_UP_TAP,
                "level-up state uses the dedicated center action");
        check(levelDecision.tap.pts.length == 2,
                "level-up reward sends exactly two taps");
        for (double[] point : levelDecision.tap.pts) {
            check(point[0] == 324 && point[1] == 702,
                    "both level-up taps use screen center");
        }
        check(levelBrain.decide(level, 1500).tap == null,
                "same level-up screen does not send more than two taps");

        System.out.println("All screenshot checks passed.");
    }
}
