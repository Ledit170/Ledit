#!/usr/bin/env python3
"""스크린샷(648x1404 기준)에서 고정 UI 영역을 잘라 저해상도 밝기 격자로 만들고
app/src/main/java/com/duelorb/bot/TemplateData.java 를 생성한다.

사용법:  python3 gen_templates.py <스크린샷_폴더> <출력_TemplateData.java>
스크린샷 파일명은 NAMES 에 적힌 것을 사용한다.
"""
import sys
from PIL import Image
import numpy as np

RW, RH = 648, 1404
CELL = 6  # 격자 한 칸의 기준 크기(px, 648x1404 기준)

NAMES = {
    'home':    'KakaoTalk_20261202_190609373_04.jpg',  # 사진5 (듀얼리스트가 있는 홈)
    'item':    'KakaoTalk_20261202_190609373_01.jpg',  # 사진2
    'confirm': 'KakaoTalk_20261202_190609373_02.jpg',  # 사진3
    'used':    'KakaoTalk_20261202_190609373_03.jpg',  # 사진4
    'select':  'KakaoTalk_20261202_194107588.jpg',     # 사진6
    'victory': 'KakaoTalk_20261202_194107588_01.jpg',  # 사진7
    'result':  'KakaoTalk_20261202_194107588_02.jpg',  # 사진8
    'event':   'KakaoTalk_20261202_194107588_04.jpg',  # 사진10
}

# (자바 상수명, 원본, 임계값, [영역(x0,y0,x1,y1)])
TEMPLATES = [
    ('HOME',    'home',    12, [(564, 785, 632, 799)]),                       # '일반' 라벨판
    ('ITEM',    'item',    25, [(40, 188, 610, 228), (195, 1135, 455, 1205)]),  # 아이템 창 제목 + 닫기
    ('CONFIRM', 'confirm', 40, [(36, 640, 612, 810)]),                        # '듀얼 오브를 사용하시겠습니까?'
    ('USED',    'used',    50, [(36, 565, 612, 850)]),                        # '듀얼 오브를 사용했습니다'
    ('SELECT',  'select',  20, [(330, 1215, 640, 1300), (5, 1215, 330, 1300)]),  # 러시/자동 듀얼 버튼
    ('VICTORY', 'victory', 17, [(12, 1188, 200, 1232), (196, 1318, 450, 1358)]),  # 리플레이 저장 + 확인
    ('RESULT',  'result',  30, [(20, 225, 400, 385), (196, 1310, 452, 1382)]),   # 듀얼 결과 제목 + 다음
    ('EVENT',   'event',   30, [(36, 486, 612, 526), (195, 830, 455, 900)]),     # 이벤트 아이템 획득 + 확인
]


def lum(path):
    a = np.asarray(Image.open(path).convert('RGB')).astype(np.float64)
    return 0.299 * a[:, :, 0] + 0.587 * a[:, :, 1] + 0.114 * a[:, :, 2]


def grid(L, rect, gw, gh):
    x0, y0, x1, y1 = rect
    h, w = L.shape
    out = np.zeros(gw * gh)
    for gy in range(gh):
        ya = int((y0 + (y1 - y0) * gy / gh) / RH * h)
        yb = max(ya + 1, int((y0 + (y1 - y0) * (gy + 1) / gh) / RH * h))
        for gx in range(gw):
            xa = int((x0 + (x1 - x0) * gx / gw) / RW * w)
            xb = max(xa + 1, int((x0 + (x1 - x0) * (gx + 1) / gw) / RW * w))
            out[gy * gw + gx] = L[ya:yb, xa:xb].mean()
    return out


def main():
    src_dir, out_path = sys.argv[1].rstrip('/') + '/', sys.argv[2]
    cache = {}
    lines = []
    lines.append('package com.duelorb.bot;\n')
    lines.append('/** tools/gen_templates.py 가 생성한 파일. 직접 수정하지 마세요. */')
    lines.append('final class TemplateData {')
    lines.append('    private TemplateData() {}\n')
    lines.append('    /** name, 임계값, 영역들, 격자 가로/세로, 격자 값 */')
    lines.append('    static final Template[] ALL = new Template[] {')
    for name, srcname, thr, rects in TEMPLATES:
        if srcname not in cache:
            cache[srcname] = lum(src_dir + NAMES[srcname])
        L = cache[srcname]
        rect_src, gws, ghs, vals = [], [], [], []
        for r in rects:
            gw = max(1, int((r[2] - r[0]) / CELL + 0.5))
            gh = max(1, int((r[3] - r[1]) / CELL + 0.5))
            g = grid(L, r, gw, gh)
            rect_src.append('{%d, %d, %d, %d}' % r)
            gws.append(str(gw))
            ghs.append(str(gh))
            vals.append('"' + ','.join(str(int(round(v))) for v in g) + '"')
        lines.append('        new Template("%s", %d,' % (name, thr))
        lines.append('            new double[][] {%s},' % ', '.join(rect_src))
        lines.append('            new int[] {%s}, new int[] {%s},' % (', '.join(gws), ', '.join(ghs)))
        lines.append('            new String[] {%s}),' % ',\n                '.join(vals))
    lines.append('    };')
    lines.append('}')
    open(out_path, 'w').write('\n'.join(lines) + '\n')
    print('wrote', out_path)


if __name__ == '__main__':
    main()
