'use strict';
// 三种连接方式，统一成同一组方法（路径都用 Kindle 根目录下的相对路径，用 / 分隔，如 "documents/.vdsync/progress.json"）：
//   FsDevice      U 盘模式（老机型）：直接读写挂载出来的盘
//   MacMtpDevice  macOS + MTP：调用打包进来的 vdmtp（libmtp）
//   WinMtpDevice  Windows + MTP：调用 PowerShell 脚本 mtp-win.ps1（Shell.Application，系统自带，无需驱动）
// 方法：list(dir) / readFile(path) / writeFile(path, buf) / putFile(local, dir, name, onProgress) / getFile(path, local)
//       remove(path) / mkdirp(dir) / rename(path, newName) / space() / exists(path)
const fs = require('fs');
const path = require('path');
const os = require('os');
const { execFile, spawn } = require('child_process');

function tmpFile(name) {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'vdpc-'));
  return path.join(d, name || 'f');
}
function cleanTmp(p) {
  try { fs.rmSync(path.dirname(p), { recursive: true, force: true }); } catch (_) { }
}
function safeName(n) {
  return String(n).replace(/[\\/:*?"<>|\x00-\x1f]/g, '_').slice(0, 200);
}

// macOS 往 FAT 盘写文件会顺手生成 "._名字"（AppleDouble，存扩展属性）。Kindle 书库会把 ._xxx.sh 当成一本书 / 一个脚本，
// 必须删掉。
function dropAppleDouble(file) {
  if (process.platform !== 'darwin') return;
  const ad = path.join(path.dirname(file), '._' + path.basename(file));
  try { fs.unlinkSync(ad); } catch (_) { }
}

// ------------------------------------------------------------------ U 盘
/** rename 覆盖同名文件。Linux 上 gvfs 的 MTP 后端（当成普通文件夹用）改名时不能覆盖已有文件（EEXIST / EIO / ENOTSUP），
 *  第二次装 KUAL、第二次放卸载入口会失败：这时先删目标再改名（普通磁盘上第一次 rename 就成功，不受影响） */
async function renameOver(from, to) {
  try { await fs.promises.rename(from, to); } catch (e) {
    let exists = false;
    try { await fs.promises.lstat(to); exists = true; } catch (_) { }
    if (!exists) throw e;
    await fs.promises.unlink(to);
    await fs.promises.rename(from, to);
  }
}

function rootPrefix(rootAbs, pathMod = path) {
  return rootAbs.endsWith(pathMod.sep) ? rootAbs : rootAbs + pathMod.sep;
}

class FsDevice {
  constructor(root, pathMod) { this.kind = 'usb'; this.root = root; this._path = pathMod || path; }
  p(rel) {
    const P = this._path;
    const rootAbs = P.resolve(this.root);
    const prefix = rootPrefix(rootAbs, P);
    const parts = String(rel || '').split(/[\\/]/).filter(Boolean);
    if (parts.some((x) => x === '..')) throw new Error('路径不对');
    const full = P.resolve(rootAbs, ...parts);
    if (full !== rootAbs && !full.startsWith(prefix)) throw new Error('路径不对');
    return full;
  }
  /** 删掉这条路径上每一级的 ._ 文件（mkdir -p 新建的文件夹也会带） */
  cleanAD(file) {
    if (process.platform !== 'darwin') return;
    const P = this._path;
    const rootAbs = P.resolve(this.root);
    const prefix = rootPrefix(rootAbs, P);
    for (let f = file; f !== rootAbs && f.startsWith(prefix); ) {
      dropAppleDouble(f);
      const next = P.dirname(f);
      if (next === f) break;
      f = next;
    }
  }
  async list(dir) {
    const d = this.p(dir);
    let names;
    try { names = await fs.promises.readdir(d); } catch (e) { if (e.code === 'ENOENT') return null; throw e; }
    const out = [];
    for (const name of names) {
      try {
        const st = await fs.promises.stat(path.join(d, name));
        out.push({ name, size: st.size, folder: st.isDirectory(), mtime: Math.floor(st.mtimeMs / 1000) });
      } catch (_) { }
    }
    return out;
  }
  async exists(rel) { try { await fs.promises.access(this.p(rel)); return true; } catch (_) { return false; } }
  async readFile(rel) { try { return await fs.promises.readFile(this.p(rel)); } catch (e) { if (e.code === 'ENOENT') return null; throw e; } }
  async writeFile(rel, buf) {
    const f = this.p(rel);
    await fs.promises.mkdir(path.dirname(f), { recursive: true });
    await fs.promises.writeFile(f + '.tmp', buf);
    await renameOver(f + '.tmp', f);
    dropAppleDouble(f + '.tmp'); this.cleanAD(f);
  }
  async putFile(local, dir, name, onProgress) {
    const d = this.p(dir);
    await fs.promises.mkdir(d, { recursive: true });
    const dest = path.join(d, safeName(name));
    const total = (await fs.promises.stat(local)).size;
    await new Promise((resolve, reject) => {
      const rs = fs.createReadStream(local, { highWaterMark: 1 << 20 });
      const ws = fs.createWriteStream(dest + '.part');
      let sent = 0;
      rs.on('data', (c) => { sent += c.length; if (onProgress) onProgress(sent, total); });
      rs.on('error', reject); ws.on('error', reject);
      ws.on('finish', resolve);
      rs.pipe(ws);
    });
    await renameOver(dest + '.part', dest);
    dropAppleDouble(dest + '.part'); this.cleanAD(dest);
  }
  async getFile(rel, local) { await fs.promises.copyFile(this.p(rel), local); }
  async remove(rel) { await fs.promises.rm(this.p(rel), { recursive: true, force: true }); }
  async mkdirp(dir) { await fs.promises.mkdir(this.p(dir), { recursive: true }); this.cleanAD(this.p(dir)); }
  async rename(rel, newName) {
    const f = this.p(rel), to = path.join(path.dirname(f), safeName(newName));
    await fs.promises.rename(f, to);
    dropAppleDouble(f); dropAppleDouble(to);
  }
  async space() {
    try { const s = fs.statfsSync(this.root); return { free: s.bavail * s.bsize, total: s.blocks * s.bsize }; } catch (_) { return null; }
  }
}

// ------------------------------------------------------------------ macOS MTP（vdmtp）
let VDMTP = null;
function vdmtpPath() {
  if (VDMTP) return VDMTP;
  const cands = [];
  if (process.resourcesPath) cands.push(path.join(process.resourcesPath, 'bin', 'vdmtp'));
  cands.push(path.join(__dirname, '..', '..', 'vendor', 'mac', 'vdmtp'));
  VDMTP = cands.find((c) => fs.existsSync(c)) || cands[cands.length - 1];
  return VDMTP;
}

// 同一时间只让一个 vdmtp 进程碰设备（MTP 一次只能有一个会话）
let mtpQueue = Promise.resolve();
function runVdmtp(args, onProgress, timeoutMs) {
  const job = mtpQueue.then(() => new Promise((resolve) => {
    const child = spawn(vdmtpPath(), args, { env: Object.assign({}, process.env, { LANG: 'en_US.UTF-8', LC_ALL: 'en_US.UTF-8' }) });
    let out = '', err = '';
    const timer = setTimeout(() => { try { child.kill('SIGKILL'); } catch (_) { } }, Math.ceil(timeoutMs || 60000));
    child.stdout.on('data', (d) => { out += d; });
    child.stderr.on('data', (d) => {
      err += d;
      if (err.length > 65536) err = err.slice(-8192);
      if (onProgress) {
        const m = String(d).match(/P (\d+) (\d+)\s*$/m);
        if (m) onProgress(+m[1], +m[2]);
      }
    });
    child.on('error', (e) => { clearTimeout(timer); resolve({ ok: false, error: 'spawn', msg: '找不到 MTP 组件 vdmtp：' + e.message }); });
    child.on('close', () => {
      clearTimeout(timer);
      const line = out.trim().split('\n').reverse().find((l) => l.trim().startsWith('{'));
      if (!line) return resolve({ ok: false, error: 'io', msg: '和 Kindle 通讯超时或中断' });
      try { resolve(JSON.parse(line)); } catch (_) { resolve({ ok: false, error: 'io', msg: '读不懂 vdmtp 的输出' }); }
    });
  }));
  mtpQueue = job.catch(() => { });
  return job;
}

function mtpErr(r) {
  const e = new Error(r.msg || r.error || 'MTP 出错');
  e.code = r.error;
  return e;
}

class MacMtpDevice {
  constructor(info) { this.kind = 'mtp'; this.info = info || {}; }
  static async probe() { return runVdmtp(['info'], null, 30000); }
  rp(rel) { return '/' + String(rel || '').split('/').filter(Boolean).join('/'); }
  async list(dir) {
    const r = await runVdmtp(['ls', this.rp(dir)]);
    if (!r.ok) { if (r.error === 'notfound') return null; throw mtpErr(r); }
    return r.items.map((i) => ({ name: i.name, size: i.size, folder: i.folder, mtime: i.mtime }));
  }
  async exists(rel) {
    const parts = String(rel).split('/').filter(Boolean);
    const name = parts.pop();
    const l = await this.list(parts.join('/'));
    return !!(l && l.find((i) => i.name === name));
  }
  async getFile(rel, local) {
    const r = await runVdmtp(['get', this.rp(rel), local], null, 600000);
    if (!r.ok) throw mtpErr(r);
  }
  async readFile(rel) {
    const t = tmpFile('read');
    try {
      const r = await runVdmtp(['get', this.rp(rel), t], null, 120000);
      if (!r.ok) { if (r.error === 'notfound') return null; throw mtpErr(r); }
      return fs.readFileSync(t);
    } finally { cleanTmp(t); }
  }
  async putFile(local, dir, name, onProgress) {
    const size = fs.statSync(local).size;
    const r = await runVdmtp(['put', local, this.rp(dir), safeName(name)], onProgress, Math.ceil(120000 + size / 200));
    if (!r.ok) throw mtpErr(r);
  }
  async writeFile(rel, buf) {
    const parts = String(rel).split('/').filter(Boolean);
    const name = parts.pop();
    const t = tmpFile(name);
    try {
      fs.writeFileSync(t, buf);
      // 先写 .tmp 再改名（规格要求：避免对方读到半个文件）
      await this.putFile(t, parts.join('/'), name + '.tmp');
      if (await this.exists(rel)) await this.remove(rel);
      const r = await runVdmtp(['rename', this.rp(parts.concat(name + '.tmp').join('/')), name]);
      if (!r.ok) throw mtpErr(r);
    } finally { cleanTmp(t); }
  }
  async remove(rel) { const r = await runVdmtp(['rm', this.rp(rel)]); if (!r.ok && r.error !== 'notfound') throw mtpErr(r); }
  async mkdirp(dir) { const r = await runVdmtp(['mkdir', this.rp(dir)]); if (!r.ok) throw mtpErr(r); }
  async rename(rel, newName) { const r = await runVdmtp(['rename', this.rp(rel), safeName(newName)]); if (!r.ok) throw mtpErr(r); }
  /** 重新读一次设备信息（剩余空间会变，space() 默认用的是连上时读到的值） */
  async refresh() {
    const r = await runVdmtp(['info'], null, 30000);
    if (r && r.ok) this.info = Object.assign({}, this.info, r);
    return r;
  }
  async space() {
    const s = (this.info.storages || [])[0];
    return s ? { free: s.free, total: s.max } : null;
  }
}

// ------------------------------------------------------------------ Windows MTP（PowerShell）
let PS1 = null;
function ps1Path() {
  if (PS1) return PS1;
  const cands = [];
  if (process.resourcesPath) cands.push(path.join(process.resourcesPath, 'bin', 'mtp-win.ps1'));
  cands.push(path.join(__dirname, 'mtp-win.ps1'));
  PS1 = cands.find((c) => fs.existsSync(c)) || cands[cands.length - 1];
  return PS1;
}
let psQueue = Promise.resolve();
let psGen = 0;              // abortPs() 加一：排着队还没开始的请求直接放弃
let psChild = null;
/** 放弃正在跑和排队的 PowerShell 请求（读 Kindle 卡住时用） */
function abortPs() { psGen++; if (psChild) { try { psChild.kill(); } catch (_) { } } }
function runPs(req, timeoutMs) {
  const arg = Buffer.from(JSON.stringify(req), 'utf8').toString('base64');
  const gen = psGen;
  const job = psQueue.then(() => new Promise((resolve) => {
    if (gen !== psGen) return resolve({ ok: false, error: 'aborted', msg: '已取消' });
    psChild = execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-STA', '-ExecutionPolicy', 'Bypass', '-File', ps1Path(), arg],
      { windowsHide: true, timeout: Math.ceil(timeoutMs || 120000), maxBuffer: 32 << 20, encoding: 'utf8' },
      (err, stdout) => {
        psChild = null;
        const line = String(stdout || '').trim().split(/\r?\n/).reverse().find((l) => l.trim().startsWith('{'));
        if (!line) return resolve({ ok: false, error: 'io', msg: err ? ('PowerShell 出错：' + err.message) : '没有输出' });
        try { resolve(JSON.parse(line)); } catch (_) { resolve({ ok: false, error: 'io', msg: '读不懂 PowerShell 的输出' }); }
      });
  }));
  psQueue = job.catch(() => { });
  return job;
}

class WinMtpDevice {
  constructor(info) { this.kind = 'mtp'; this.info = info || {}; this.dev = info.name; }
  static async probe() { return runPs({ cmd: 'scan' }, 60000); }
  req(cmd, extra, t) { return runPs(Object.assign({ cmd, dev: this.dev }, extra), t); }
  /** 一次读完首页要的东西（根目录、documents 的名字、几个小文件、空间）。files：要读的小文件路径 */
  async gather(files) {
    const r = await this.req('probe', { files }, 90000);
    if (!r.ok) throw mtpErr(r);
    const buf = {};
    for (const [k, v] of Object.entries(r.files || {})) buf[k] = Buffer.from(v, 'base64');
    return { root: r.root || [], docs: r.docs, files: buf, space: r.free != null ? { free: r.free, total: r.total } : null };
  }
  async list(dir, opts) {
    let r = await this.req('ls', { path: dir || '', fast: !!(opts && opts.fast) });
    // 快速列表出错（新代码路径）就按老办法再列一次
    if (!r.ok && opts && opts.fast && r.error !== 'notfound' && r.error !== 'aborted') r = await this.req('ls', { path: dir || '' });
    if (!r.ok) { if (r.error === 'notfound') return null; throw mtpErr(r); }
    return r.items || [];
  }
  async exists(rel) {
    const parts = String(rel).split('/').filter(Boolean);
    const name = parts.pop();
    const l = await this.list(parts.join('/'));
    return !!(l && l.find((i) => i.name === name));
  }
  async getFile(rel, local) {
    const r = await this.req('get', { path: rel, local }, 900000);
    if (!r.ok) throw mtpErr(r);
  }
  async readFile(rel) {
    const t = tmpFile(path.basename(rel));
    try {
      const r = await this.req('get', { path: rel, local: t });
      if (!r.ok) { if (r.error === 'notfound') return null; throw mtpErr(r); }
      return fs.readFileSync(t);
    } finally { cleanTmp(t); }
  }
  async putFile(local, dir, name, onProgress) {
    // Shell 的 CopyHere 只能用源文件自己的名字：名字不同就先复制一份临时文件
    let src = local, t = null;
    if (path.basename(local) !== safeName(name)) { t = tmpFile(safeName(name)); fs.copyFileSync(local, t); src = t; }
    try {
      const size = fs.statSync(src).size;
      if (onProgress) onProgress(0, size);
      const r = await this.req('put', { local: src, dir, size }, Math.ceil(300000 + size / 100));
      if (!r.ok) throw mtpErr(r);
      if (onProgress) onProgress(size, size);
    } finally { if (t) cleanTmp(t); }
  }
  async writeFile(rel, buf) {
    const parts = String(rel).split('/').filter(Boolean);
    const name = parts.pop();
    const t = tmpFile(name + '.tmp');
    try {
      fs.writeFileSync(t, buf);
      await this.putFile(t, parts.join('/'), name + '.tmp');
      if (await this.exists(rel)) await this.remove(rel);
      await this.rename(parts.concat(name + '.tmp').join('/'), name);
    } finally { cleanTmp(t); }
  }
  async remove(rel) { const r = await this.req('rm', { path: rel }); if (!r.ok && r.error !== 'notfound') throw mtpErr(r); }
  async mkdirp(dir) { const r = await this.req('mkdir', { path: dir }); if (!r.ok) throw mtpErr(r); }
  async rename(rel, newName) { const r = await this.req('rename', { path: rel, name: safeName(newName) }); if (!r.ok) throw mtpErr(r); }
  async space() {
    const r = await this.req('info', {});
    if (r.ok && r.free != null) return { free: r.free, total: r.total };
    return null;
  }
}

module.exports = { renameOver, rootPrefix, FsDevice, MacMtpDevice, WinMtpDevice, runVdmtp, runPs, abortPs, vdmtpPath, ps1Path, tmpFile, cleanTmp, safeName };
