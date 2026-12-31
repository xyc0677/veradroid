'use strict';
// 找插着的 Kindle：U 盘（任何系统）→ MTP（macOS 用 vdmtp，Windows 用 PowerShell）。
const fs = require('fs');
const path = require('path');
const { execFile } = require('child_process');
const { FsDevice, MacMtpDevice, WinMtpDevice } = require('./device');

function isKindleRoot(dir) {
  try {
    const st = fs.statSync(path.join(dir, 'documents'));
    if (!st.isDirectory()) return false;
  } catch (_) { return false; }
  const name = path.basename(dir);
  // Linux 的 gvfs 把 MTP 的 Kindle 挂在 /run/user/<uid>/gvfs/mtp:host=Amazon_Kindle_<序列号>/Internal Storage（名字随语言变）：
  // 只有上一级是这种 mtp:host=…Kindle/Amazon 时才看上一级的名字（以前任何上一级带 kindle 都算，用户名带 kindle 时 /media/<用户>/<任意 U 盘> 都会命中）
  const parent = path.basename(path.dirname(dir));
  return fs.existsSync(path.join(dir, 'system')) || /kindle/i.test(name) || (/^mtp:/i.test(parent) && /(kindle|amazon|1949)/i.test(parent));
}

/** Linux：/proc/mounts 解析成 [{ dev, mnt, type }]（挂载点里的空格等是 \040 这样的八进制转义） */
function linuxMounts(text) {
  let t = text;
  if (t == null) { try { t = fs.readFileSync('/proc/mounts', 'utf8'); } catch (_) { return []; } }
  const un = (x) => String(x || '').replace(/\\([0-7]{3})/g, (_, o) => String.fromCharCode(parseInt(o, 8)));
  const out = [];
  for (const l of String(t).split('\n')) {
    const f = l.split(' ');
    if (f.length >= 3 && f[1]) out.push({ dev: un(f[0]), mnt: un(f[1]), type: f[2] });
  }
  return out;
}
/** 包含 p 的最深的挂载点（找不到返回 null） */
function mountOf(p, mounts) {
  const abs = path.resolve(p);
  let best = null;
  for (const m of mounts || linuxMounts()) {
    const mp = m.mnt.replace(/\/+$/, '') || '/';
    if (abs === mp || abs.startsWith(mp === '/' ? '/' : mp + '/')) { if (!best || mp.length > best.mnt.length) best = Object.assign({}, m, { mnt: mp }); }
  }
  return best;
}

/** Linux：手动挂的 Kindle（mount 到 /mnt/kindle、jmtpfs ~/kindle 等）。只认 /proc/mounts 里真正的挂载点：
 *  以前把家目录、/mnt 下名字带 kindle 的文件夹都算（~/Kindle-backup 这种备份会被当成插着的 Kindle，安装 / 卸载往备份里写），
 *  还每 2.5 秒同步扫一遍里面的文件。挂载点自己或下一层（jmtpfs 的“Internal Storage”）有 documents 才算。 */
function linuxManualMounts(mounts, home) {
  const out = [];
  const h = home != null ? home : (() => { try { return require('os').homedir(); } catch (_) { return ''; } })();
  for (const m of mounts || linuxMounts()) {
    const mp = m.mnt;
    const under = path.dirname(mp) === '/mnt' || (h && path.dirname(mp) === path.resolve(h));
    const mtpfs = /^fuse\.(jmtpfs|simple-mtpfs|go-mtpfs|mtpfs)$/i.test(m.type);
    if (!(mtpfs || (under && /kindle/i.test(path.basename(mp))))) continue;
    if (isKindleRoot(mp) || (fs.existsSync(path.join(mp, 'documents')) && /kindle/i.test(path.basename(mp)))) { out.push(mp); continue; }
    try {
      for (const e of fs.readdirSync(mp, { withFileTypes: true })) {
        if (!e.isDirectory()) continue;
        const d = path.join(mp, e.name);
        if (fs.existsSync(path.join(d, 'documents'))) out.push(d);
      }
    } catch (_) { }
  }
  return out;
}

/** Linux：gvfs 挂出来的 MTP 设备（文件管理器里点开 Kindle 后才有）。返回 Kindle 存储根目录列表 */
function linuxGvfsMtp() {
  const out = [];
  const bases = [];
  try { bases.push('/run/user/' + process.getuid() + '/gvfs'); } catch (_) { }
  try { bases.push(path.join(require('os').homedir(), '.gvfs')); } catch (_) { }
  for (const b of bases) {
    let hosts = [];
    try { hosts = fs.readdirSync(b); } catch (_) { continue; }
    for (const h of hosts) {
      if (!/^mtp:/i.test(h) || !/(kindle|amazon|1949)/i.test(h)) continue;
      const hd = path.join(b, h);
      if (isKindleRoot(hd)) { out.push(hd); continue; }
      try { for (const n of fs.readdirSync(hd)) { const d = path.join(hd, n); if (fs.existsSync(path.join(d, 'documents'))) out.push(d); } } catch (_) { }
    }
  }
  return out;
}

/** Linux：/sys 里有没有插着的 Amazon（VID 1949）USB 设备，返回序列号（可能是空串）；没有返回 null */
function linuxAmazonUsb(sysRoot) {
  const base = (sysRoot || '') + '/sys/bus/usb/devices';
  let names = [];
  try { names = fs.readdirSync(base); } catch (_) { return null; }
  for (const n of names) {
    try {
      if (fs.readFileSync(path.join(base, n, 'idVendor'), 'utf8').trim().toLowerCase() !== '1949') continue;
      let serial = '';
      try { serial = fs.readFileSync(path.join(base, n, 'serial'), 'utf8').trim(); } catch (_) { }
      return serial;
    } catch (_) { }
  }
  return null;
}
const LINUX_MTP_HINT = 'Kindle 插着，但用的是 MTP 方式，还没有挂载。请先解锁 Kindle 屏幕，再在文件管理器（Nautilus / Dolphin 等）左侧点一下 Kindle，打开它的存储，本工具就能认出来。'
  + '没有图形文件管理器时可以运行：gio mount -li 查看，或安装 jmtpfs 后 jmtpfs ~/kindle 挂载到某个文件夹（挂载点名字里带 kindle）。';

function usbVolumes() {
  const out = [];
  const tryDir = (d) => { if (isKindleRoot(d)) out.push(d); };
  if (process.platform === 'darwin') {
    try { for (const n of fs.readdirSync('/Volumes')) tryDir(path.join('/Volumes', n)); } catch (_) { }
  } else if (process.platform === 'win32') {
    for (let c = 67; c <= 90; c++) tryDir(String.fromCharCode(c) + ':\\');
  } else {
    for (const base of ['/media', '/run/media']) {
      try {
        for (const u of fs.readdirSync(base)) {
          const ud = path.join(base, u);
          tryDir(ud);
          try { for (const n of fs.readdirSync(ud)) tryDir(path.join(ud, n)); } catch (_) { }
        }
      } catch (_) { }
    }
  }
  return out;
}

/** macOS：从 IORegistry 找 Amazon（VID 0x1949 = 6473）的 USB 设备，拿序列号 */
function macAmazonUsb() {
  return new Promise((resolve) => {
    execFile('ioreg', ['-p', 'IOUSB', '-l', '-w0'], { maxBuffer: 16 << 20 }, (err, stdout) => {
      if (err) return resolve([]);
      const devs = [];
      let cur = null;
      for (const line of String(stdout).split('\n')) {
        if (/\+-o /.test(line)) { cur = {}; devs.push(cur); continue; }
        if (!cur) continue;
        let m;
        if ((m = line.match(/"idVendor" = (\d+)/))) cur.vid = +m[1];
        else if ((m = line.match(/"idProduct" = (\d+)/))) cur.pid = +m[1];
        else if ((m = line.match(/"USB Serial Number" = "([^"]*)"/))) cur.serial = m[1];
        else if ((m = line.match(/"kUSBSerialNumberString" = "([^"]*)"/))) cur.serial = cur.serial || m[1];
        else if ((m = line.match(/"USB Product Name" = "([^"]*)"/))) cur.product = m[1];
      }
      resolve(devs.filter((d) => d.vid === 6473));
    });
  });
}

function serialFromPnp(id) {
  // USB\VID_1949&PID_0004\G090XXXXXXXXXXXX
  const m = String(id || '').match(/VID_1949&PID_[0-9A-F]{4}\\([^\\&]+)$/i);
  return m ? m[1].toUpperCase() : '';
}

const BUSY_HINT_MAC = '请关掉可能占用 Kindle 的程序：Android File Transfer、OpenMTP、MacDroid、“图像捕捉”、“照片”，然后拔掉数据线重新插上。';
const BUSY_HINT_WIN = '请关掉正在打开 Kindle 的资源管理器窗口和其它手机助手软件，然后拔掉数据线重新插上。';

let last = { key: '' };

/** macOS 的识别。deps 只给测试用：{ usb: 列 Amazon USB 设备, probe: 打开一次读信息 } */
async function detectMac(vols, deps) {
  const amz = await (deps.usb || macAmazonUsb)();
  const serial = (amz.find((d) => d.serial) || {}).serial || '';
  if (vols.length) {
    return keep({ state: 'usb', mode: 'U 盘', device: new FsDevice(vols[0]), root: vols[0], serial, label: path.basename(vols[0]) });
  }
  if (!amz.length) {
    // USB 上刚好看不见一次不算拔掉（#548）：设备重新枚举要一两秒，马上当成拔了就会重新 probe。以前 vdmtp 一关设备就让 Kindle 重新枚举，
    // 于是“看不见 → 又出现 → 再 probe → 再重新枚举”没完没了；busy 时 10 秒一次的限制也这样被绕过。连着两次看不见才算拔掉。
    if ((last.state === 'mtp' || last.state === 'busy') && !last.missed) { last.missed = true; return last; }
    return keep({ state: 'none' });
  }
  if (last.missed) last.missed = false;
  const key = 'mtp:' + serial;
  if (last.key === key && last.state === 'mtp') return last;
  // 打不开时别每 2.5 秒去抢一次设备（会干扰正占着它的程序），10 秒试一次
  if (last.state === 'busy' && last.serial === serial && Date.now() - (last.at || 0) < 10000) return last;
  const r = await (deps.probe || MacMtpDevice.probe)();
  if (r.ok) return keep({ state: 'mtp', mode: 'MTP', device: new MacMtpDevice(r), serial: r.serial || serial, label: r.friendly || r.model || 'Kindle', mtpModel: r.model }, key);
  if (r.error === 'nodevice') {
    return keep({ state: 'busy', serial, msg: 'Kindle 插着，但没有以 MTP 方式连上。请在 Kindle 上解锁屏幕；如果 Kindle 屏幕上出现“USB 驱动器模式”提示，请按提示操作。' });
  }
  return keep({ state: 'busy', serial, msg: (r.error === 'busy' ? BUSY_HINT_MAC : (r.msg || '打不开 Kindle')) });
}

/**
 * 返回 { state, device, serial, label, mode, msg }
 * state: none（没插）/ usb / mtp / busy（插了但打不开）/ error
 */
async function detect() {
  // 自测用：VDPC_FAKE_ROOT=<假 Kindle 根目录> 时当成插了一台 U 盘模式的 Kindle（不影响正常使用）
  if (process.env.VDPC_FAKE_ROOT) {
    const r = process.env.VDPC_FAKE_ROOT;
    if (last.state === 'usb' && last.root === r) return last;
    return keep({ state: 'usb', mode: 'U 盘', device: new FsDevice(r), root: r, serial: process.env.VDPC_FAKE_SERIAL || '', label: 'Kindle（测试）' });
  }
  const vols = usbVolumes();
  if (process.platform === 'darwin') return detectMac(vols, {});
  if (process.platform === 'win32') {
    if (vols.length && last.state === 'usb' && last.root === vols[0]) return last;
    const r = await WinMtpDevice.probe();
    const pnpSerial = r.ok ? (r.pnp || []).map((p) => serialFromPnp(p.id)).find(Boolean) || '' : '';
    if (vols.length) {
      return keep({ state: 'usb', mode: 'U 盘', device: new FsDevice(vols[0]), root: vols[0], serial: pnpSerial, label: vols[0] });
    }
    if (!r.ok) return keep({ state: 'error', msg: r.msg || 'PowerShell 不可用' });
    const d = (r.devices || [])[0];
    if (!d) {
      if ((r.pnp || []).length) return keep({ state: 'busy', serial: pnpSerial, msg: 'Kindle 插着，但资源管理器里还看不到它。请解锁 Kindle 屏幕，稍等几秒。' + BUSY_HINT_WIN });
      return keep({ state: 'none' });
    }
    const key = 'mtp:' + d.name + ':' + (d.serial || pnpSerial);
    if (last.key === key && last.state === 'mtp') return last;
    return keep({ state: 'mtp', mode: 'MTP', device: new WinMtpDevice(d), serial: d.serial || pnpSerial, label: d.name }, key);
  }
  const amzSerial = linuxAmazonUsb();
  if (vols.length) return keep({ state: 'usb', mode: 'U 盘', device: new FsDevice(vols[0]), root: vols[0], serial: amzSerial || '', label: path.basename(vols[0]) });
  // 手动挂载（jmtpfs 等）只在确实插着 Amazon 的 USB 设备时才找
  const mtp = linuxGvfsMtp().concat(amzSerial !== null ? linuxManualMounts() : []);
  if (mtp.length) {
    const hm = path.basename(path.dirname(mtp[0])).match(/_([A-Z0-9]{12,20})$/i);
    return keep({ state: 'usb', mode: 'MTP（gvfs）', device: new FsDevice(mtp[0]), root: mtp[0], serial: amzSerial || (hm ? hm[1].toUpperCase() : ''), label: 'Kindle' });
  }
  if (amzSerial !== null) return keep({ state: 'busy', serial: amzSerial, msg: LINUX_MTP_HINT });
  return keep({ state: 'none' });
}

function keep(r, key) {
  r.key = key || (r.state + ':' + (r.root || r.serial || ''));
  r.at = Date.now();
  last = r;
  return r;
}
function forget() { last = { key: '' }; }

module.exports = { detect, detectMac, forget, usbVolumes, isKindleRoot, macAmazonUsb, serialFromPnp, linuxGvfsMtp, linuxAmazonUsb, linuxMounts, mountOf, linuxManualMounts };
