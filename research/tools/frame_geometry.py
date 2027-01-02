#!/usr/bin/env python3
"""P0 逐帧几何量化：从录屏抽帧拼图（私有素材，不入库）中量化 检测框 vs 魔方面 的偏移。
用法: python3 frame_geometry.py <sheetA.jpg> <sheetB.jpg>
sheetA = 10.2/10.6/12.0s 三联图, sheetB = 14.6/19.2/20.0s 三联图。
输出仅为数值（JSON/表格），不保存/不输出任何图像像素。
素材边界：拼图本身是 App UI 屏幕录制的抽帧(约 340x300 的取景区)，分辨率有限，数值误差约 ±3px。
"""
import sys, json
import numpy as np
from PIL import Image

PANE_Y0, PANE_Y1 = 113, 413  # 取景区在拼图中的纵向范围(1x)
SHEETS = {0: [10.2, 10.6, 12.0], 1: [14.6, 19.2, 20.0]}
FACE = {10.2: 'green', 10.6: 'green', 12.0: 'green', 14.6: 'yellow', 19.2: 'yellow', 20.0: 'yellow'}

def masks(rgb):
    r, g, b = [rgb[..., i].astype(int) for i in range(3)]
    orange = (r > 225) & (g > 100) & (g < 175) & (b < 60)
    green = (g > r + 35) & (g > b + 35)
    yellow = (r > 170) & (g > 150) & (b < 100) & (abs(r - g) < 70)
    return orange, green, yellow

def bbox(mask, x0=0, y0=0):
    ys, xs = np.nonzero(mask)
    if len(xs) < 30:
        return None
    return [int(np.percentile(xs, 1)) + x0, int(np.percentile(ys, 1)) + y0,
            int(np.percentile(xs, 99)) + x0, int(np.percentile(ys, 99)) + y0]

def iou(a, b):
    if a is None or b is None: return 0.0
    ix = max(0, min(a[2], b[2]) - max(a[0], b[0])); iy = max(0, min(a[3], b[3]) - max(a[1], b[1]))
    inter = ix * iy
    ua = (a[2]-a[0])*(a[3]-a[1]) + (b[2]-b[0])*(b[3]-b[1]) - inter
    return inter / ua if ua > 0 else 0.0

def main():
    out = []
    for si, path in enumerate(sys.argv[1:3]):
        im = np.array(Image.open(path).convert('RGB'))
        H, W, _ = im.shape
        for i, t in enumerate(SHEETS[si]):
            x0, x1 = int(i * W / 3), int((i + 1) * W / 3)
            pane = im[PANE_Y0:PANE_Y1, x0:x1]
            ph, pw, _ = pane.shape
            orange, green, yellow = masks(pane)
            orange[:42, :] = False           # 屏蔽左上角「进度胶囊」
            orange[:, int(pw * 0.78):][:50] = False  # 屏蔽右上「6面校准」
            box = bbox(orange)
            face_mask = green if FACE[t] == 'green' else yellow
            face_mask = face_mask.copy(); face_mask[:42, :] = False
            face = bbox(face_mask)
            rec = {'t': t, 'pane_wh': [pw, ph], 'box': box, 'face_px': face}
            if box and face:
                bw, bh = box[2]-box[0], box[3]-box[1]; fw, fh = face[2]-face[0], face[3]-face[1]
                rec.update({
                    'box_wh': [bw, bh], 'face_wh': [fw, fh],
                    'center_offset_px': [round((box[0]+box[2])/2-(face[0]+face[2])/2, 1), round((box[1]+box[3])/2-(face[1]+face[3])/2, 1)],
                    'center_offset_in_cell_w': [round(((box[0]+box[2])/2-(face[0]+face[2])/2)/(bw/3), 2), round(((box[1]+box[3])/2-(face[1]+face[3])/2)/(bh/3), 2)],
                    'iou_box_vs_visible_face': round(iou(box, face), 3),
                    'face_pixel_fraction_inside_box': round(float(face_mask[box[1]:box[3], box[0]:box[2]].sum()) / max(1, (bw*bh)), 3),
                })
            out.append(rec)
    print(json.dumps(out, ensure_ascii=False, indent=1))

if __name__ == '__main__':
    main()
