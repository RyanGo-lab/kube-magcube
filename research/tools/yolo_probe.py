#!/usr/bin/env python3
"""P0: 用 app/src/main/assets/cube_detector.tflite 做探针，验证
 (1) 输出张量形状/数值范围(归一化 vs 像素)；
 (2) 纯墙面/无魔方输入是否产生 conf >= 0.25 的误检（LOCKED 维持阈值）/ >= 0.50（进入阈值）。
只输出数字，不落盘图像。素材：合成墙面；可选 --sheet 传入录屏拼图，仅截取无叠加层的墙面区域。
"""
import sys, json, argparse
import numpy as np
from PIL import Image, ImageFilter
from ai_edge_litert.interpreter import Interpreter

MODEL = '../../app/src/main/assets/cube_detector.tflite'

def letterbox(img, size=320):
    w, h = img.size; s = min(size / w, size / h)
    nw, nh = round(w * s), round(h * s)
    canvas = Image.new('RGB', (size, size), (114, 114, 114))
    canvas.paste(img.resize((nw, nh), Image.BILINEAR), ((size - nw) // 2, (size - nh) // 2))
    return canvas

def run(it, img):
    inp = it.get_input_details()[0]; out = it.get_output_details()[0]
    x = (np.asarray(letterbox(img), dtype=np.float32) / 255.0)[None]
    it.set_tensor(inp['index'], x); it.invoke()
    o = it.get_tensor(out['index'])[0]
    return o

def summarize(o, name):
    conf = o[:, 4]; i = int(conf.argmax())
    return {'name': name, 'max_conf': round(float(conf[i]), 3), 'n_ge_0.25': int((conf >= 0.25).sum()),
            'n_ge_0.50': int((conf >= 0.50).sum()), 'best_box_cxcywh': [round(float(v), 3) for v in o[i, :4]]}

def main():
    ap = argparse.ArgumentParser(); ap.add_argument('--sheet', nargs='*', default=[])
    a = ap.parse_args()
    it = Interpreter(model_path=MODEL); it.allocate_tensors()
    print('input', it.get_input_details()[0]['shape'], it.get_input_details()[0]['dtype'],
          'output', it.get_output_details()[0]['shape'], file=sys.stderr)
    rng = np.random.default_rng(7); res = []
    def arr(a_): return Image.fromarray(np.clip(a_, 0, 255).astype(np.uint8))
    H = W = 480
    for name, base in [('wall_white', (235, 232, 226)), ('wall_warm_gray', (190, 180, 170)), ('wall_dim', (120, 116, 110))]:
        img = np.ones((H, W, 3)) * np.array(base)
        gx = np.linspace(-1, 1, W)[None, :, None]; gy = np.linspace(-1, 1, H)[:, None, None]
        img = img * (1 + 0.08 * gx + 0.05 * gy) + rng.normal(0, 2.0, img.shape)
        res.append(summarize(run(it, arr(img)), name))
        # 3x3 网格状浅灰/白格线（窗帘、瓷砖、墙纸误检诱因）
        g = img.copy(); g[::160, :, :] *= 0.85; g[:, ::160, :] *= 0.85
        res.append(summarize(run(it, arr(g)), name + '_grid_lines'))
    for p in a.sheet:
        im = Image.open(p).convert('RGB'); W_, H_ = im.size
        for k in range(3):
            x0 = int(k * W_ / 3)
            # 取景区右下无叠加层墙面 (1x 坐标 x150..330, y(113+120)..(113+290))
            crop = im.crop((x0 + 150, 113 + 120, x0 + 330, 113 + 290)).resize((480, 453), Image.BICUBIC)
            res.append(summarize(run(it, crop), f'{p.split("/")[-1][-12:-4]}_col{k}_real_wall_crop'))
    print(json.dumps(res, ensure_ascii=False, indent=1))

if __name__ == '__main__':
    main()
