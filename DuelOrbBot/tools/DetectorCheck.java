package com.duelorb.bot;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * PC에서 판정기·행동 로직을 스크린샷으로 검증하는 도구.
 *   javac -d /tmp/out app/src/main/java/com/duelorb/bot/{Template,TemplateData,StateDetector,BotBrain}.java tools/DetectorCheck.java
 *   java -cp /tmp/out com.duelorb.bot.DetectorCheck <스크린샷_폴더>
 */
public final class DetectorCheck {

    static final String[][] SHOTS = {
        // 파일, 기대 상태, 기대 불 켜진 칸(-1이면 확인 안 함)
        {"KakaoTalk_20261202_190609373.jpg", "HOME", "0"},
        {"KakaoTalk_20261202_190609373_01.jpg", "ITEM_POPUP", "-1"},
        {"KakaoTalk_20261202_190609373_02.jpg", "CONFIRM_POPUP", "-1"},
        {"KakaoTalk_20261202_190609373_03.jpg", "USED_POPUP", "-1"},
        {"KakaoTalk_20261202_190609373_04.jpg", "HOME", "10"},
        {"KakaoTalk_20261202_194107588.jpg", "DUEL_SELECT", "-1"},
        {"KakaoTalk_20261202_194107588_01.jpg", "VICTORY", "-1"},
        {"KakaoTalk_20261202_194107588_02.jpg", "RESULT", "-1"},
        {"KakaoTalk_20261202_194107588_03.jpg", "RESULT", "-1"},
        {"KakaoTalk_20261202_194107588_04.jpg", "EVENT_ITEM", "-1"},
        {"KakaoTalk_20261202_194107588_05.jpg", "DIALOG", "-1"},
    };

    static int[] load(File f, int w, int h) throws Exception {
        BufferedImage src = ImageIO.read(f);
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        int[] px = new int[w * h];
        dst.getRGB(0, 0, w, h, px, 0, w);
        return px;
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        StateDetector det = new StateDetector();
        int fail = 0;

        // 1) 해상도 독립성: 648x1404(원본), 1080x2340(실기기), 540x1170, 432x936
        int[][] sizes = {{648, 1404}, {1080, 2340}, {540, 1170}, {432, 936}};
        for (int[] s : sizes) {
            System.out.println("== 해상도 " + s[0] + "x" + s[1]);
            for (String[] shot : SHOTS) {
                int[] px = load(new File(dir, shot[0]), s[0], s[1]);
                StateDetector.Detection d = det.detect(px, s[0], s[1]);
                boolean ok = d.state.name().equals(shot[1])
                        && (shot[2].equals("-1") || Integer.parseInt(shot[2]) == d.litSlots);
                if (!ok) fail++;
                System.out.printf("  %-40s -> %-14s lit=%2d score=%5.1f  %s%n",
                        shot[0], d.state, d.litSlots, d.score, ok ? "OK" : "**FAIL** (기대 " + shot[1] + ")");
            }
        }

        // 1-b) 오버레이 패널(기준 좌표 x 0~300, y 402~483)이 화면 위에 그려진 상태에서도 판정이 같아야 함
        System.out.println("== 오버레이 패널을 그린 상태");
        for (String[] shot : SHOTS) {
            int w = 648, h = 1404;
            int[] px = load(new File(dir, shot[0]), w, h);
            for (int y = 402; y < 483; y++) {
                for (int x = 0; x < 300; x++) {
                    boolean stripe = (y / 6) % 2 == 0 && x > 8 && x < 190;   // 글자 흉내
                    px[y * w + x] = stripe ? 0xFFFFFFFF : 0xFF0A1428;
                }
            }
            StateDetector.Detection d = det.detect(px, w, h);
            boolean ok = d.state.name().equals(shot[1])
                    && (shot[2].equals("-1") || Integer.parseInt(shot[2]) == d.litSlots);
            if (!ok) fail++;
            System.out.printf("  %-40s -> %-14s score=%5.1f  %s%n", shot[0], d.state, d.score, ok ? "OK" : "**FAIL**");
        }

        // 2) 듀얼 진행 중 같은 임의 화면(어두운 단색/노이즈)은 UNKNOWN이어야 함
        int[] dark = new int[648 * 1404];
        java.util.Arrays.fill(dark, 0xFF101830);
        StateDetector.Detection dd = det.detect(dark, 648, 1404);
        System.out.println("어두운 단색 -> " + dd + (dd.state == StateDetector.State.UNKNOWN ? "  OK" : "  **FAIL**"));
        if (dd.state != StateDetector.State.UNKNOWN) fail++;
        int[] rnd = new int[648 * 1404];
        java.util.Random rng = new java.util.Random(1);
        for (int i = 0; i < rnd.length; i++) rnd[i] = 0xFF000000 | rng.nextInt(0xFFFFFF);
        dd = det.detect(rnd, 648, 1404);
        System.out.println("랜덤 노이즈 -> " + dd + (dd.state == StateDetector.State.UNKNOWN ? "  OK" : "  **FAIL**"));
        if (dd.state != StateDetector.State.UNKNOWN) fail++;

        // 3) 전체 시나리오 시뮬레이션: 사용자가 설명한 순서대로 화면이 바뀌는 세계를 만들고 BotBrain이 맞게 누르는지
        String[][] flow = {
            // 프레임 파일(null=듀얼 진행 중), 기대하는 탭 이름
            {SHOTS[0][0], BotBrain.OPEN_ITEM.name},
            {SHOTS[1][0], BotBrain.USE_ORB.name},
            {SHOTS[2][0], BotBrain.CONFIRM_YES.name},
            {SHOTS[3][0], BotBrain.USED_OK.name},
            {SHOTS[4][0], BotBrain.PICK_NORMAL.name},
            {SHOTS[5][0], BotBrain.AUTO_DUEL.name},
            {null, null},
            {SHOTS[6][0], BotBrain.VICTORY_OK.name},
            {SHOTS[7][0], BotBrain.RESULT_NEXT.name},
            {SHOTS[8][0], BotBrain.RESULT_NEXT.name},
            {SHOTS[9][0], BotBrain.EVENT_OK.name},
            {SHOTS[10][0], BotBrain.DIALOG_TAP.name},
            {SHOTS[4][0], BotBrain.PICK_NORMAL.name},   // 남은 듀얼리스트가 있으면 바로 다음 판
        };
        BotBrain brain = new BotBrain();
        long t = 0;
        int idx = 0;
        int guard = 0;
        StringBuilder log = new StringBuilder();
        while (idx < flow.length && guard++ < 400) {
            int[] px = flow[idx][0] == null ? dark : load(new File(dir, flow[idx][0]), 648, 1404);
            StateDetector.Detection d = det.detect(px, 648, 1404);
            BotBrain.Decision dec = brain.decide(d, t);
            if (dec.stopReason != null) {
                log.append(String.format("t=%5d 중단: %s%n", t, dec.stopReason));
                fail++;
                break;
            }
            if (dec.tap != null) {
                boolean ok = dec.tap.name.equals(flow[idx][1]);
                log.append(String.format("t=%5d %-14s -> 탭 %-22s (%.0f,%.0f) %s%n",
                        t, d.state, dec.tap.name, dec.tap.x, dec.tap.y, ok ? "OK" : "**FAIL**"));
                if (!ok) { fail++; break; }
                idx++;                 // 올바르게 눌렸으니 다음 화면으로 넘어감
                t += 600;              // 화면 전환 지연
                continue;
            }
            if (flow[idx][0] == null) {   // 듀얼 진행 중: 일정 시간 지난 뒤 승리 화면으로
                if (t % 20000 < 500) { /* no-op */ }
                if (guard > 0 && d.state == StateDetector.State.UNKNOWN && ++unknownPolls >= 8) {
                    idx++;
                    log.append(String.format("t=%5d (듀얼 진행 중 → 4초 대기 후 승리 화면)%n", t));
                }
            }
            t += 500;                  // 폴링 간격
        }
        System.out.println("\n== 시나리오 시뮬레이션\n" + log);
        System.out.println("완료 듀얼=" + brain.getDuelsDone() + " 오브사용=" + brain.getOrbsUsed()
                + " (기대: 1, 1), 진행=" + idx + "/" + flow.length);
        if (idx != flow.length || brain.getDuelsDone() != 1 || brain.getOrbsUsed() != 1) fail++;

        // 4) 막힘 감지: 오브가 없어 아이템 창이 계속 떠 있는 경우
        BotBrain b2 = new BotBrain();
        int[] itemPx = load(new File(dir, SHOTS[1][0]), 648, 1404);
        StateDetector.Detection itemD = det.detect(itemPx, 648, 1404);
        long tt = 0;
        String stop = null;
        int taps = 0;
        for (int i = 0; i < 100 && stop == null; i++) {
            BotBrain.Decision dec = b2.decide(itemD, tt);
            if (dec.tap != null) taps++;
            stop = dec.stopReason;
            tt += 500;
        }
        System.out.println("막힘 감지: 탭 " + taps + "번 후 -> " + stop);
        if (stop == null || taps != BotBrain.USE_ORB.maxRepeat) fail++;

        System.out.println(fail == 0 ? "\n전부 통과" : "\n실패 " + fail + "건");
        System.exit(fail == 0 ? 0 : 1);
    }

    static int unknownPolls = 0;
}
