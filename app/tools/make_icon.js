// 生成 App 图标（纯 Node，不依赖任何图形库）。
//
// 为什么自己画：项目里没有任何位图素材，而 mipmap 必须有 PNG 才能覆盖 API 21~25；
// 装个 canvas 依赖又要联网编译原生模块，为一个圆角方块不值得。
// 这里 4 倍超采样后降采样，边缘足够干净。
//
// 用法：node tools/make_icon.js
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

const RES = path.join(__dirname, '..', 'app', 'src', 'main', 'res');
const DENS = [
  ['mdpi', 1], ['hdpi', 1.5], ['xhdpi', 2], ['xxhdpi', 3], ['xxxhdpi', 4]
];

const BG_TOP = [0x4a, 0x6f, 0xa5];
const BG_BOT = [0x2c, 0x44, 0x68];

function crc32(buf) {
  let c;
  const table = crc32.table || (crc32.table = (() => {
    const t = new Int32Array(256);
    for (let n = 0; n < 256; n++) {
      c = n;
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
      t[n] = c;
    }
    return t;
  })());
  let crc = -1;
  for (let i = 0; i < buf.length; i++) crc = (crc >>> 8) ^ table[(crc ^ buf[i]) & 0xff];
  return (crc ^ -1) >>> 0;
}

function chunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length, 0);
  const t = Buffer.from(type, 'ascii');
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(Buffer.concat([t, data])), 0);
  return Buffer.concat([len, t, data, crc]);
}

function writePng(file, rgba, w, h) {
  const raw = Buffer.alloc((w * 4 + 1) * h);
  for (let y = 0; y < h; y++) {
    raw[y * (w * 4 + 1)] = 0;
    rgba.copy(raw, y * (w * 4 + 1) + 1, y * w * 4, (y + 1) * w * 4);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0);
  ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8; ihdr[9] = 6; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
  const png = Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0))
  ]);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, png);
}

function inRoundRect(x, y, x0, y0, w, h, r) {
  if (x < x0 || y < y0 || x > x0 + w || y > y0 + h) return false;
  const cx = Math.min(Math.max(x, x0 + r), x0 + w - r);
  const cy = Math.min(Math.max(y, y0 + r), y0 + h - r);
  const dx = x - cx, dy = y - cy;
  return dx * dx + dy * dy <= r * r;
}

// 频率阶梯：四根上扬的柱子，越高越亮
const BAR_H = [0.30, 0.44, 0.58, 0.72];

function render(size, withBg) {
  const ss = 4;
  const S = size * ss;
  const acc = new Float32Array(size * size * 4);

  const pad = withBg ? S * 0.0 : S * 0.20;
  const innerW = S - pad * 2;
  // 前景图（自适应图标）只画中间 60%，剩下的留白是系统裁切安全区
  const contentScale = withBg ? 1 : 0.62;

  const barW = innerW * 0.115 * contentScale;
  const gap = innerW * 0.075 * contentScale;
  const totalW = barW * 4 + gap * 3;
  const baseY = pad + innerW * (withBg ? 0.70 : 0.66);
  const startX = pad + (innerW - totalW) / 2;
  const maxH = innerW * 0.56 * contentScale;

  for (let y = 0; y < S; y++) {
    for (let x = 0; x < S; x++) {
      let r = 0, g = 0, b = 0, a = 0;

      if (withBg) {
        const rad = S * 0.22;
        if (inRoundRect(x, y, 0, 0, S, S, rad)) {
          const t = y / S;
          r = BG_TOP[0] + (BG_BOT[0] - BG_TOP[0]) * t;
          g = BG_TOP[1] + (BG_BOT[1] - BG_TOP[1]) * t;
          b = BG_TOP[2] + (BG_BOT[2] - BG_TOP[2]) * t;
          a = 255;
        }
      }

      // 柱子（画在背景之上；前景图就是纯透明底 + 白柱）
      for (let i = 0; i < 4; i++) {
        const bx = startX + i * (barW + gap);
        const bh = maxH * BAR_H[i];
        const rad = barW * 0.34;
        if (inRoundRect(x, y, bx, baseY - bh, barW, bh, rad)) {
          const alpha = withBg ? 255 : 255;
          const shade = 1 - i * 0.06;
          r = 255 * shade; g = 255 * shade; b = 255 * shade; a = alpha;
        }
      }

      // 基线：一条细横线，视觉上把四根柱子"托"住
      if (withBg) {
        const lineH = Math.max(1, S * 0.012);
        const lineW = totalW + barW * 0.5;
        const lx = startX - barW * 0.25;
        if (inRoundRect(x, y, lx, baseY + S * 0.035, lineW, lineH, lineH / 2)) {
          r = 255; g = 255; b = 255; a = 255;
        }
      }

      // 超采样累加
      const idx = ((y / ss | 0) * size + (x / ss | 0)) * 4;
      const wsum = 1 / (ss * ss);
      acc[idx] += r * wsum;
      acc[idx + 1] += g * wsum;
      acc[idx + 2] += b * wsum;
      acc[idx + 3] += a * wsum;
    }
  }

  const out = Buffer.alloc(size * size * 4);
  for (let i = 0; i < size * size; i++) {
    out[i * 4] = Math.round(acc[i * 4]);
    out[i * 4 + 1] = Math.round(acc[i * 4 + 1]);
    out[i * 4 + 2] = Math.round(acc[i * 4 + 2]);
    out[i * 4 + 3] = Math.round(acc[i * 4 + 3]);
  }
  return out;
}

for (const [name, scale] of DENS) {
  const s = Math.round(48 * scale);
  writePng(path.join(RES, 'mipmap-' + name, 'ic_launcher.png'),
           render(s, true), s, s);
  const fg = Math.round(108 * scale);
  writePng(path.join(RES, 'mipmap-' + name, 'ic_fg.png'),
           render(fg, false), fg, fg);
  console.log('  ' + name + '  icon=' + s + '  fg=' + fg);
}
console.log('图标生成完成');
