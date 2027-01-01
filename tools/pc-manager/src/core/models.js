'use strict';
// Kindle 机型识别和安装方案。
// 序列号规则：
//   序列号以 B 或 9 开头（老格式）取第 3–4 位；否则（G 开头等新格式）取第 4–6 位。
// 家族（和官网安装教程 / bootstrap.sh 一致）：
//   pw6    = PW6、Colorsoft、Scribe 3 / Scribe Colorsoft、PW7、入门款 2026（KT7）—— VeraDroid.zip
//   k49    = PW5、KT5、KT6、Scribe 1 / 2 —— VeraDroid-Experimental.zip
//   legacy = PW2 / PW3 / PW4、Voyage、Oasis 1/2/3、KT4（3.0 / 4.1 内核）—— VeraDroid-Legacy.zip

const TABLE = [
  // id, 名称, 家族, 内存 MB（大约，用来推荐 Mini）, 代码
  ['pw2', 'Paperwhite 2', 'legacy', 256, 'D4 5A D5 D6 D7 D8 F2 17 60 F4 F9 62 61 5F'],
  ['kt2', '入门款 7 代（KT2）', 'legacy', 512, 'C6 DD', '官网未列出，可能装不上'],
  ['kv', 'Voyage', 'legacy', 512, '13 54 2A 4F 52 53'],
  ['pw3', 'Paperwhite 3', 'legacy', 512, '0G1 0G2 0G4 0G5 0G6 0G7 0KB 0KC 0KD 0KE 0KF 0KG 0LK 0LL'],
  ['oa1', 'Oasis 1', 'legacy', 512, '0GC 0GD 0GR 0GS 0GT 0GU'],
  ['kt3', '入门款 8 代（KT3）', 'legacy', 512, '0K9 0KA 0DU', '官网未列出，可能装不上'],
  ['oa2', 'Oasis 2', 'legacy', 512, '0LM 0LN 0LP 0LQ 0P1 0P2 0P6 0P7 0P8 0S1 0S2 0S3 0S4 0S7 0SA'],
  ['oa3', 'Oasis 3', 'legacy', 512, '11L 0WQ 0WP 0WN 0WM 0WL'],
  ['pw4', 'Paperwhite 4', 'legacy', 512, '0PP 0T1 0T2 0T3 0T4 0T5 0T6 0T7 0TJ 0TK 0TL 0TM 0TN 102 103 16Q 16R 16S 16T 16U 16V'],
  ['kt4', '入门款 2019（KT4）', 'legacy', 512, '10L 0WF 0WG 0WH 0WJ 0VB'],
  ['pw5', 'Paperwhite 5', 'k49', 512, '1Q0 1PX 1VD 21A 2BJ 2DK 1LG 219 2BH'],
  ['kt5', '入门款 2022（KT5）', 'k49', 512, '22D 25T 23A 2AQ 2AP 1XH 22C'],
  ['ks', 'Scribe', 'k49', 1024, '27J 2BL 263 227 2BM 23L 23M 270'],
  ['kt6', '入门款 2024（KT6）', 'k49', 512, 'A89 3L2 3L3 3L4 3L5 3L6 3KM'],
  ['ks2', 'Scribe 2', 'k49', 1024, '3V0 3V1 3X5 3UV 3X4 3X3 41E 410 3XE'],
  ['pw6', 'Paperwhite 6', 'pw6', 1024, '33W 33X 346 349 3H3 3H5 3H8 3HA 3J5 3JS'],
  ['cs', 'Colorsoft', 'pw6', 1024, '3H2 3H4 3H6 3H7 3H9 3JT 3J6 455 456 4EP 34X 3HB'],
  ['ks3', 'Scribe 3', 'pw6', 1024, '4PG 4PE 4PL 4F8 4FA 454'],
  ['ksc', 'Scribe Colorsoft', 'pw6', 1024, '4VX 4PF 4PH 4F9 4FB 46P'],
  ['pw7', 'Paperwhite 7', 'pw6', 1024, '5R0 5R1 5R2 5R3 5R4 5R5 65N 65P 65Q', '新机型，支持还在完善'],
  ['kt7', '入门款 2026（KT7）', 'pw6', 1024, '6HQ 6HR 6HN 6HP 5W6 5W5 56T 56S 56U 56V', '新机型，支持还在完善'],
];

const MODELS = {};
const BY_CODE = {};
for (const [id, name, family, ram, codes, note] of TABLE) {
  MODELS[id] = { id, name, family, ram, note: note || '' };
  for (const c of codes.split(/\s+/)) BY_CODE[c] = id;
}

const FAMILIES = {
  pw6: { name: '新款（PW6 / Colorsoft / Scribe 3）', usb: 'mtp' },
  k49: { name: '4.9 内核（PW5 / KT5 / KT6 / Scribe）', usb: 'mtp' },
  legacy: { name: '老机型（PW2–PW4 / Voyage / Oasis / KT4）', usb: 'disk' },
};

function codeOf(serial) {
  const s = String(serial || '').replace(/[^0-9A-Za-z]/g, '').toUpperCase();
  if (s.length < 6) return '';
  if (s[0] === 'B' || s[0] === '9') return s.slice(2, 4);
  return s.slice(3, 6);
}

/** 序列号 → 机型对象（找不到返回 null） */
function fromSerial(serial) {
  const id = BY_CODE[codeOf(serial)];
  return id ? MODELS[id] : null;
}

/** 从 VeraDroid 自己写的 veradroid/model（如 "pw6"、"kt5"）或 progress.json 的 device（"... (pw6)"）推机型 */
function fromId(text) {
  const t = String(text || '').toLowerCase();
  const m = t.match(/\(([a-z0-9]+)\)\s*$/);
  const id = (m ? m[1] : t).replace(/[^a-z0-9]/g, '');
  if (MODELS[id]) return MODELS[id];
  if (id === 'colorsoft') return MODELS.cs;
  if (id === 'ko3') return MODELS.oa3;
  if (id === 'legacy' || id === 'imx41') return { id: 'legacy', name: '老机型', family: 'legacy', ram: 512, note: '' };
  return null;
}

/** 从设备名（MTP 的 friendly name / model，或 U 盘卷名）里尽量猜 */
function fromName(name) {
  const n = String(name || '').toLowerCase();
  if (/colorsoft/.test(n)) return /scribe/.test(n) ? MODELS.ksc : MODELS.cs;
  if (/scribe/.test(n)) return null; // 分不清几代
  return null;
}

const SITE = 'https://veradroid.wenjin.jp';

/**
 * 安装方案。variant = 'full' | 'mini'。
 * zip：官网的安装脚本包；script：包里要放进 documents 的那个脚本；twoTap：老机型脚本要点两次。
 */
function plan(family, variant) {
  if (variant === 'mini') {
    return {
      variant, family,
      title: 'VeraDroid Mini（极简版，只跑微信读书）',
      zip: SITE + '/static/VeraDroid-Mini.zip',
      script: 'VeraDroid-Mini-Install.sh',
      tapName: 'VeraDroid Mini 安装',
      latest: SITE + '/static/mini-latest.json',
      twoTap: false,
      // 和 Kindle 上安装器的最低要求一致：最小系统盘 640 + 余量 120 + 安装包 170（小分区由安装器按剩余空间定盘）。
      // 以前写死 1536：KO1、2 GB 版 PW2 这类只剩约 1 GB 的机器，安装器装得上，却被这里拦住
      needFreeMB: 930,
      minutes: '3–10',
    };
  }
  const p = {
    pw6: { zip: SITE + '/VeraDroid.zip', script: 'VeraDroid.sh', tapName: 'VeraDroid 安装（在线）', latest: SITE + '/static/bootstrap.json', minutes: '3–5', needFreeMB: 1024 },
    k49: { zip: SITE + '/static/VeraDroid-Experimental.zip', script: 'VeraDroid-Experimental.sh', tapName: 'VeraDroid 安装（在线，实验机型）', latest: SITE + '/static/bootstrap-k49.json', minutes: '5–8', needFreeMB: 1024 },
    legacy: { zip: SITE + '/static/VeraDroid-Legacy.zip', script: 'VeraDroid-Legacy.sh', tapName: 'VeraDroid 安装（在线，老机型）', latest: SITE + '/static/bootstrap-legacy.json', minutes: '15–30', needFreeMB: 1536, twoTap: true },
  }[family];
  if (!p) return null;
  return Object.assign({ variant: 'full', family, title: 'VeraDroid 完整版', twoTap: false }, p);
}

/** 推荐哪个版本：老机型（256/512 MB 内存）推荐 Mini，其余推荐完整版 */
function recommend(model) {
  if (!model) return 'full';
  return model.family === 'legacy' ? 'mini' : 'full';
}

/** 给“点选机型”界面用的列表 */
function pickList() {
  return TABLE.map(([id]) => MODELS[id]);
}

module.exports = { MODELS, FAMILIES, codeOf, fromSerial, fromId, fromName, plan, recommend, pickList, SITE };
