package com.duelorb.bot;

/** 화면의 고정 UI 영역(들)을 저해상도 밝기 격자로 저장한 템플릿. 안드로이드 API를 쓰지 않는다. */
final class Template {
    final String name;
    final double threshold;   // 평균 밝기 차이가 이 값보다 작아야 "일치"
    final double[][] rects;   // 648x1404 기준 좌표 {x0, y0, x1, y1}
    final int[] gw;
    final int[] gh;
    final float[][] values;   // 영역별 격자 값(gh*gw)

    Template(String name, double threshold, double[][] rects, int[] gw, int[] gh, String[] csv) {
        this.name = name;
        this.threshold = threshold;
        this.rects = rects;
        this.gw = gw;
        this.gh = gh;
        this.values = new float[csv.length][];
        for (int i = 0; i < csv.length; i++) {
            String[] parts = csv[i].split(",");
            float[] v = new float[parts.length];
            for (int j = 0; j < parts.length; j++) v[j] = Float.parseFloat(parts[j]);
            if (v.length != gw[i] * gh[i]) {
                throw new IllegalStateException("template " + name + " rect " + i + " size mismatch");
            }
            this.values[i] = v;
        }
    }
}
