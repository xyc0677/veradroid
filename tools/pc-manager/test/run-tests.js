'use strict';
// 不用真 Kindle 的自测：用一个假的 Kindle 根目录（U 盘模式）跑一遍识别、安装、传书、进度、日志；
// 再起一个模仿 VeraHome 传书服务的本地 HTTP 服务测 Wi-Fi 登录 / 截屏 / 诊断 / 重启。
// 用法：node test/run-tests.js [--no-net]（--no-net 跳过需要访问官网的安装测试）
const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');
const http = require('http');
const AdmZip = require('adm-zip');
const models = require('../src/core/models');
const kindle = require('../src/core/kindle');
const wifi = require('../src/core/wifi');
const { FsDevice, MacMtpDevice, renameOver, rootPrefix } = require('../src/core/device');
const { isKindleRoot, serialFromPnp, linuxAmazonUsb, linuxMounts, mountOf, linuxManualMounts } = require('../src/core/detect');

const NONET = process.argv.includes('--no-net');
let pass = 0, fail = 0;
async function t(name, fn) {
  try { await fn(); pass++; console.log('  ok  ' + name); }
  catch (e) { fail++; console.log('  FAIL ' + name + '\n       ' + (e.stack || e).toString().split('\n').slice(0, 3).join('\n       ')); }
}

function fakeKindle(opts) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fake-kindle-'));
  fs.mkdirSync(path.join(root, 'documents'));
  fs.mkdirSync(path.join(root, 'system'));
  fs.writeFileSync(path.join(root, 'system', 'version.txt'), 'Kindle 5.16.2.1.1 (4182990002)\n');
  fs.writeFileSync(path.join(root, 'documents', '三体.epub'), Buffer.alloc(12345, 1));
  fs.mkdirSync(path.join(root, 'documents', '三体.sdr'));
  fs.writeFileSync(path.join(root, 'documents', 'VeraDroid-Launch.sh'), '#!/bin/sh\n');
  if (opts && opts.installed) {
    fs.mkdirSync(path.join(root, 'veradroid', 'logs'), { recursive: true });
    fs.writeFileSync(path.join(root, 'veradroid', 'version'), '0.9.106\n');
    fs.writeFileSync(path.join(root, 'veradroid', 'model'), 'pw3\n');
    fs.writeFileSync(path.join(root, 'veradroid', 'logs', 'install.log'), 'install ok\n');
    fs.writeFileSync(path.join(root, 'veradroid', 'logs', 'start.log'), 'start\n');
    fs.mkdirSync(path.join(root, 'veradroid', 'ssh'), { recursive: true });
    fs.writeFileSync(path.join(root, 'veradroid', 'ssh', 'authorized_keys'), 'secret');
  }
  return root;
}

(async () => {
  console.log('机型识别');
  await t('老格式序列号 B0/90 取第 3–4 位', () => {
    assert.strictEqual(models.fromSerial('B05A22XXXXXXXXXX').id, 'pw2');
    assert.strictEqual(models.fromSerial('905A1234567890AB').id, 'pw2');
    assert.strictEqual(models.fromSerial('B013XXXXXXXXXXXX').id, 'kv');
  });
  await t('新格式序列号 G 开头取第 4–6 位', () => {
    assert.strictEqual(models.fromSerial('G090G1XXXXXXXXXX').id, 'pw3');
    assert.strictEqual(models.fromSerial('G000PPXXXXXXXXXX').id, 'pw4');
    assert.strictEqual(models.fromSerial('G001LGXXXXXXXXXX').id, 'pw5');
    assert.strictEqual(models.fromSerial('GXX33WXXXXXXXXXX').id, 'pw6');
    assert.strictEqual(models.fromSerial('G0X3XEXXXXXXXXXX').id, 'ks2');
    assert.strictEqual(models.fromSerial('G0X3H9XXXXXXXXXX').family, 'pw6');
    assert.strictEqual(models.fromSerial('G0X999XXXXXXXXXX'), null);
  });
  await t('家族与推荐', () => {
    assert.strictEqual(models.MODELS.kt6.family, 'k49');
    assert.strictEqual(models.MODELS.oa3.family, 'legacy');
    assert.strictEqual(models.recommend(models.MODELS.pw3), 'mini');
    assert.strictEqual(models.recommend(models.MODELS.pw6), 'full');
    assert.strictEqual(models.plan('legacy', 'full').twoTap, true);
    for (const f of ['pw6', 'k49', 'legacy']) assert.strictEqual(models.plan(f, 'mini').needFreeMB, 640 + 120 + 170);
    assert.strictEqual(models.plan('k49', 'full').script, 'VeraDroid-Experimental.sh');
    assert.strictEqual(models.fromId('VeraDroid 2.0.102 (pw6)').id, 'pw6');
    assert.strictEqual(models.fromId('kt5').id, 'kt5');
  });
  await t('Windows PnP 序列号', () => {
    assert.strictEqual(serialFromPnp('USB\\VID_1949&PID_0004\\user-device'), 'G090G1ABCD123456');
    assert.strictEqual(serialFromPnp('USB\\VID_1949&PID_0004&MI_00\\6&1'), '');
  });

  console.log('U 盘模式（假 Kindle 根目录）');
  const root = fakeKindle({ installed: true });
  const dev = new FsDevice(root);
  const det = { state: 'usb', mode: 'U 盘', device: dev, serial: 'G090G1XXXXXXXXXX', label: 'Kindle' };
  await t('认出 Kindle 根目录', () => { assert.ok(isKindleRoot(root)); assert.ok(!isKindleRoot(os.tmpdir())); });
  await t('Linux：gvfs / jmtpfs 的“Internal Storage”算 Kindle 根目录，sysfs 认出 Amazon 设备', () => {
    const b = fs.mkdtempSync(path.join(os.tmpdir(), 'vdpc-lx-'));
    const st = path.join(b, 'mtp:host=Amazon_Kindle_G0911234567890AB', 'Internal Storage');
    fs.mkdirSync(path.join(st, 'documents'), { recursive: true });
    assert.ok(isKindleRoot(st));
    const other = path.join(b, 'mtp:host=Some_Phone', 'Internal Storage');
    fs.mkdirSync(path.join(other, 'documents'), { recursive: true });
    assert.ok(!isKindleRoot(other));
    const sys = path.join(b, 'sysroot');
    assert.strictEqual(linuxAmazonUsb(sys), null);
    const u = path.join(sys, 'sys/bus/usb/devices');
    fs.mkdirSync(path.join(u, '1-1'), { recursive: true }); fs.writeFileSync(path.join(u, '1-1', 'idVendor'), '05ac\n');
    assert.strictEqual(linuxAmazonUsb(sys), null);
    fs.mkdirSync(path.join(u, '1-2'), { recursive: true }); fs.writeFileSync(path.join(u, '1-2', 'idVendor'), '1949\n');
    assert.strictEqual(linuxAmazonUsb(sys), '');
    fs.writeFileSync(path.join(u, '1-2', 'serial'), 'G0911234567890AB\n');
    assert.strictEqual(linuxAmazonUsb(sys), 'G0911234567890AB');
    fs.rmSync(b, { recursive: true, force: true });
  });
  await t('Linux：家目录里的 Kindle 备份不算插着的 Kindle，只认真正的挂载点；挂载点解析', async () => {
    const b = fs.mkdtempSync(path.join(os.tmpdir(), 'vdpc-lx2-'));
    const home = path.join(b, 'home');
    // 备份：名字带 kindle，有 documents / system，但不是挂载点
    fs.mkdirSync(path.join(home, 'Kindle-backup', 'documents'), { recursive: true });
    fs.mkdirSync(path.join(home, 'Kindle-backup', 'system'), { recursive: true });
    fs.mkdirSync(path.join(home, 'kindle-books', '2026-12-01', 'documents'), { recursive: true });
    // jmtpfs 挂在 ~/kindle，里面一层 Internal Storage
    fs.mkdirSync(path.join(home, 'kindle', 'Internal Storage', 'documents'), { recursive: true });
    const mounts = linuxMounts('/dev/sda2 / ext4 rw 0 0\njmtpfs ' + path.join(home, 'kindle').replace(/ /g, '\\040') + ' fuse.jmtpfs rw 0 0\n');
    const got = linuxManualMounts(mounts, home);
    assert.deepStrictEqual(got, [path.join(home, 'kindle', 'Internal Storage')]);
    // 用户名带 kindle：/media/<kindleuser>/<普通 U 盘> 不算
    const usb = path.join(b, 'media', 'kindlefan', 'USBDISK');
    fs.mkdirSync(path.join(usb, 'documents'), { recursive: true });
    assert.ok(!isKindleRoot(usb));
    // 挂载点名字里的空格（\040）和最深挂载点
    const ms = linuxMounts('/dev/sdb1 /media/u/Kindle\\040PW /vfat rw 0 0\n/dev/sda2 / ext4 rw 0 0\n');
    assert.strictEqual(ms[0].mnt, '/media/u/Kindle PW');
    assert.strictEqual(mountOf('/media/u/Kindle PW/documents', ms).dev, '/dev/sdb1');
    assert.strictEqual(mountOf('/home/x', ms).mnt, '/');
    fs.rmSync(b, { recursive: true, force: true });
  });
  await t('FsDevice 路径校验：Windows 盘符根 E:\\、win32 子路径与防目录穿越', () => {
    assert.strictEqual(rootPrefix('E:\\', path.win32), 'E:\\');
    assert.strictEqual(rootPrefix('E:\\Kindle', path.win32), 'E:\\Kindle\\');
    assert.strictEqual(rootPrefix('/', path.posix), '/');
    assert.strictEqual(rootPrefix('/Volumes/Kindle', path.posix), '/Volumes/Kindle/');

    const winDrive = new FsDevice('E:\\', path.win32);
    assert.strictEqual(winDrive.p(''), 'E:\\');
    assert.strictEqual(winDrive.p('/'), 'E:\\');
    assert.strictEqual(winDrive.p('documents'), 'E:\\documents');
    assert.strictEqual(winDrive.p('documents/三体.epub'), 'E:\\documents\\三体.epub');
    assert.strictEqual(winDrive.p('veradroid/model'), 'E:\\veradroid\\model');
    for (const bad of ['../evil', 'documents/../../secret', '..\\evil', 'C:\\Windows\\system32', 'D:foo']) {
      assert.throws(() => winDrive.p(bad), /路径不对/, 'winDrive should reject ' + bad);
    }

    const winSub = new FsDevice('E:\\Kindle', path.win32);
    assert.strictEqual(winSub.p(''), 'E:\\Kindle');
    assert.strictEqual(winSub.p('documents/a..b.epub'), 'E:\\Kindle\\documents\\a..b.epub');
    for (const bad of ['../Kindle2/x', 'documents/../../other', '..\\Kindle2\\x', 'C:\\Windows']) {
      assert.throws(() => winSub.p(bad), /路径不对/, 'winSub should reject ' + bad);
    }

    const posixRoot = new FsDevice('/', path.posix);
    assert.strictEqual(posixRoot.p(''), '/');
    assert.strictEqual(posixRoot.p('documents/a.epub'), '/documents/a.epub');
    assert.throws(() => posixRoot.p('../etc/passwd'), /路径不对/);

    // cleanAD 在根路径下不会无限循环
    posixRoot.cleanAD('/documents/a.epub');
    dev.cleanAD(path.join(root, 'documents', 'a.epub'));
  });
  await t('改名覆盖：目标已存在而 rename 不能覆盖时先删再改', async () => {
    const b = fs.mkdtempSync(path.join(os.tmpdir(), 'vdpc-rn-'));
    const a = path.join(b, 'x.part'), z = path.join(b, 'x');
    fs.writeFileSync(a, 'new'); fs.writeFileSync(z, 'old');
    const orig = fs.promises.rename; let first = true;
    fs.promises.rename = async (f, to) => { if (first) { first = false; const e = new Error('EEXIST'); e.code = 'EEXIST'; throw e; } return orig(f, to); };
    try { await renameOver(a, z); } finally { fs.promises.rename = orig; }
    assert.strictEqual(fs.readFileSync(z, 'utf8'), 'new');
    assert.ok(!fs.existsSync(a));
    fs.rmSync(b, { recursive: true, force: true });
  });
  let info;
  await t('读机型 / 空间 / 已装版本 / 固件', async () => {
    info = await kindle.info(det);
    assert.strictEqual(info.model.id, 'pw3');
    assert.strictEqual(info.modelFrom, 'serial');
    assert.strictEqual(info.full.version, '0.9.106');
    assert.strictEqual(info.mini, null);
    assert.ok(info.space && info.space.free > 0);
    assert.ok(/5\.16/.test(info.firmware));
    assert.deepStrictEqual(info.scripts, ['VeraDroid-Launch.sh']);
  });
  await t('序列号认不出时用 veradroid/model', async () => {
    const i2 = await kindle.info(Object.assign({}, det, { serial: '' }));
    assert.strictEqual(i2.model.id, 'pw3'); assert.strictEqual(i2.modelFrom, 'veradroid');
  });
  await t('没装 VeraDroid 的 Kindle', async () => {
    const r2 = fakeKindle();
    fs.unlinkSync(path.join(r2, 'documents', 'VeraDroid-Launch.sh'));
    const i3 = await kindle.info({ state: 'usb', device: new FsDevice(r2), serial: '' });
    assert.strictEqual(i3.full, null); assert.strictEqual(i3.model, null);
  });

  if (!NONET) {
    for (const [fam, variant, script] of [['legacy', 'full', 'VeraDroid-Legacy.sh'], ['legacy', 'mini', 'VeraDroid-Mini-Install.sh'], ['pw6', 'full', 'VeraDroid.sh'], ['k49', 'full', 'VeraDroid-Experimental.sh']]) {
      await t(`一键安装（官网下载）${fam}/${variant} → documents/${script}`, async () => {
        const steps = [];
        const r = await kindle.install(dev, fam, variant, (s, p) => steps.push(p));
        const f = path.join(root, 'documents', script);
        assert.ok(fs.existsSync(f));
        assert.ok(fs.readFileSync(f, 'utf8').startsWith('#!'));
        assert.ok(r.tapName.includes('VeraDroid'));
        assert.strictEqual(r.twoTap, fam === 'legacy' && variant === 'full');
        assert.strictEqual(steps[steps.length - 1], 100);
        console.log('       书库里显示：' + r.tapName);
      });
    }
    await t('官网最新版本号', async () => {
      const v = await kindle.latest('pw6', 'full');
      const m = await kindle.latest('legacy', 'mini');
      assert.ok(/^\d+\.\d+\.\d+/.test(v), v); assert.ok(/^\d+\.\d+/.test(m), m);
      console.log('       完整版 pw6 ' + v + '，Mini ' + m);
    });
  }
  // 卸载入口 / KUAL 插件（假官网，不联网）
  {
    const site = {};
    const zipOf = (files) => { const z = new AdmZip(); for (const [n, d] of Object.entries(files)) { if (n.endsWith('/')) z.addFile(n, Buffer.alloc(0)); else z.addFile(n, Buffer.from(d)); } return z.toBuffer(); };
    site['/VeraDroid.zip'] = zipOf({ 'VeraDroid.sh': '#!/bin/sh\n', 'VeraDroid-Uninstall.sh': '#!/bin/sh\n# Name: VeraDroid 卸载（站点）\n' });
    site['/static/VeraDroid-Mini-Uninstall.sh'] = Buffer.from('#!/bin/sh\n# Name: VeraDroid Mini 卸载\n');
    site['/static/veradroid-kual.zip'] = zipOf({ 'extensions/': '', 'extensions/VeraDroid/': '', 'extensions/VeraDroid/menu.json': '{}', 'extensions/VeraDroid/rollback.sh': '#!/bin/sh\n' });
    site['/static/veradroid-manager-kual.zip'] = zipOf({ 'veradroid-manager/bin/veradroid-manager.sh': '#!/bin/sh\n', 'veradroid-manager/menu.json': '{}' });
    site['/static/VeraDroid-Mini-KUAL.zip'] = zipOf({ 'extensions/VeraDroid-Mini/uninstall.sh': '#!/bin/sh\n' });
    site['/static/veradroid-mini-manager-kual.zip'] = zipOf({ 'veradroid-mini-manager/menu.json': '{}' });
    const fetched = [];
    const fetch = async (u) => { const p = u.replace(models.SITE, '').replace(/\?.*$/, ''); fetched.push(p); if (!site[p]) throw new Error('404 ' + p); return site[p]; };

    await t('卸载入口：优先用 Kindle 上已有的那份，没有才从官网取', async () => {
      const r1 = fakeKindle({ installed: true }); const d1 = new FsDevice(r1);
      fs.writeFileSync(path.join(r1, 'veradroid', 'VeraDroid-Uninstall.sh'), '#!/bin/sh\n# Name: VeraDroid 卸载\n# local\n');
      fetched.length = 0;
      const a = await kindle.prepareUninstall(d1, 'pw6', 'full', { fetch });
      assert.strictEqual(a.from, 'kindle'); assert.strictEqual(fetched.length, 0);
      assert.ok(fs.readFileSync(path.join(r1, 'documents', 'VeraDroid-Uninstall.sh'), 'utf8').includes('# local'));
      assert.strictEqual(a.tapName, 'VeraDroid 卸载');
      const r2 = fakeKindle({ installed: true }); const d2 = new FsDevice(r2);
      const b = await kindle.prepareUninstall(d2, 'pw6', 'full', { fetch });
      assert.strictEqual(b.from, 'site'); assert.strictEqual(b.tapName, 'VeraDroid 卸载（站点）');
      const c = await kindle.prepareUninstall(d2, 'legacy', 'mini', { fetch });
      assert.ok(fs.existsSync(path.join(r2, 'documents', 'VeraDroid-Mini-Uninstall.sh'))); assert.strictEqual(c.tapName, 'VeraDroid Mini 卸载');
    });
    await t('KUAL 插件：没有 extensions 时说明先装 KUAL；有就把两个插件都写进 extensions/', async () => {
      const r = fakeKindle(); const d = new FsDevice(r);
      await assert.rejects(() => kindle.installKual(d, 'full', null, { fetch }), (e) => e.noKual && /KUAL/.test(e.message));
      fs.mkdirSync(path.join(r, 'extensions'));
      const k = await kindle.installKual(d, 'full', null, { fetch });
      assert.deepStrictEqual(k.plugins.sort(), ['VeraDroid', 'veradroid-manager']);
      assert.ok(fs.existsSync(path.join(r, 'extensions', 'VeraDroid', 'rollback.sh')));
      assert.ok(fs.existsSync(path.join(r, 'extensions', 'veradroid-manager', 'bin', 'veradroid-manager.sh')));
      const km = await kindle.installKual(d, 'mini', null, { fetch });
      assert.deepStrictEqual(km.plugins.sort(), ['VeraDroid-Mini', 'veradroid-mini-manager']);
    });
    await t('KUAL 插件包里有 ../ 之类的路径时拒绝', async () => {
      const evil = new AdmZip(); evil.addFile('a/x.sh', Buffer.from('#!')); evil.getEntries()[0].entryName = 'extensions/../../documents/x.sh';
      assert.throws(() => kindle.kualEntries(evil.toBuffer()), /路径/);
      assert.throws(() => kindle.kualEntries(zipOf({ 'top.sh': '#!' })), /路径/);
    });
  }
  await t('空间不够时拒绝安装', async () => {
    const small = Object.create(dev); small.space = async () => ({ free: 100 << 20, total: 1 << 30 });
    await assert.rejects(() => kindle.install(small, 'pw6', 'full'), (e) => /剩余空间/.test(e.message) || /连不上/.test(e.message));
  });

  await t('传书 / 列书 / 删书（连 .sdr）', async () => {
    const src = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'b-')), '活着.epub');
    fs.writeFileSync(src, Buffer.alloc(300000, 7));
    let last = 0;
    await kindle.addBook(dev, src, (s) => { last = s; });
    assert.strictEqual(last, 300000);
    let list = await kindle.listBooks(dev);
    assert.ok(list.find((b) => b.name === '活着.epub' && b.size === 300000));
    assert.ok(!list.find((b) => /\.sdr$|\.sh$/.test(b.name)));
    await kindle.deleteBook(dev, '三体.epub');
    assert.ok(!fs.existsSync(path.join(root, 'documents', '三体.epub')));
    assert.ok(!fs.existsSync(path.join(root, 'documents', '三体.sdr')));
    await assert.rejects(() => kindle.deleteBook(dev, '../veradroid'));
    await assert.rejects(() => kindle.deleteBook(dev, 'VeraDroid-Launch.sh'));
  });

  await t('阅读进度：没有文件时返回 null', async () => { assert.strictEqual(await kindle.readProgress(dev), null); });
  await t('阅读进度：读取 / 导出 CSV / 写 inbox', async () => {
    const p = { v: 1, device: 'VeraDroid 2.0.102 (pw6)', updated: 1797100000000, books: [
      { key: 's123456-1a2b3c4d5e6f7a8b', name: '三体.epub', title: '三体', percent: 0.4215, chapter: 12, offset: 3456, chapterTitle: '第十二章', snippet: '他说，"你好"', ts: 1797100000000 },
      { key: 's9-aaaa', name: 'b.txt', title: 'B', percent: 0.1, ts: 1797200000000 }, { bad: 1 }] };
    fs.mkdirSync(path.join(root, 'documents', '.vdsync'), { recursive: true });
    fs.writeFileSync(path.join(root, 'documents', '.vdsync', 'progress.json'), JSON.stringify(p));
    const r = await kindle.readProgress(dev);
    assert.strictEqual(r.books.length, 2);
    assert.strictEqual(r.books[0].title, 'B'); // 新的在前
    const csv = kindle.progressCsv(r);
    assert.ok(csv.startsWith('﻿书名'));
    assert.ok(/,42\.[12],/.test(csv), csv);
    assert.ok(csv.includes('"他说，""你好"""'));
    const n = await kindle.pushProgress(dev, p.books);
    assert.strictEqual(n, 2);
    const inbox = fs.readdirSync(path.join(root, 'documents', '.vdsync', 'inbox'));
    assert.strictEqual(inbox.length, 1);
    assert.ok(/^pc-\d+\.json$/.test(inbox[0]));
    const j = JSON.parse(fs.readFileSync(path.join(root, 'documents', '.vdsync', 'inbox', inbox[0]), 'utf8'));
    assert.strictEqual(j.source, 'pc'); assert.strictEqual(j.books.length, 2);
    // progress.json 不能被改
    assert.deepStrictEqual(JSON.parse(fs.readFileSync(path.join(root, 'documents', '.vdsync', 'progress.json'), 'utf8')), p);
  });

  await t('收集日志 zip（不带密钥、不带书）', async () => {
    const out = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'z-')), 'logs.zip');
    const r = await kindle.collectLogs(det, info, out, '0.1.0');
    const names = new AdmZip(out).getEntries().map((e) => e.entryName);
    assert.ok(names.includes('veradroid/logs/install.log'));
    assert.ok(names.includes('veradroid/version'));
    assert.ok(names.includes('说明.txt'));
    assert.ok(!names.some((n) => /authorized_keys|\.epub/.test(n)), names.join(','));
    assert.ok(r.count >= 3);
  });

  console.log('一键越狱向导（core/jailbreak.js）');
  const jb = require('../src/core/jailbreak');
  const MBy = jb.MB;
  await t('固件号解析', () => {
    assert.strictEqual(jb.parseFirmware('Kindle 5.16.2.1.1 (4182990002)\n'), '5.16.2.1.1');
    assert.strictEqual(jb.parseFirmware('5.18.1'), '5.18.1');
    assert.strictEqual(jb.parseFirmware('固件版本：Kindle 5.20.2.0.1（123）'), '5.20.2.0.1');
    assert.strictEqual(jb.parseFirmware('５．１９．６'), '5.19.6');
    assert.strictEqual(jb.parseFirmware(' 5.17 '), '5.17');
    assert.strictEqual(jb.parseFirmware('2026.12'), '');
    assert.strictEqual(jb.parseFirmware('abc'), '');
    assert.strictEqual(jb.parseFirmware(''), '');
  });
  await t('版本比较 / 区间（上限按前缀算）', () => {
    assert.strictEqual(jb.cmpVer('5.19.5', '5.19.5.0.0'), 0);
    assert.strictEqual(jb.cmpVer('5.19.10', '5.19.9'), 1);
    assert.ok(jb.inRange('5.19.5.0.1', '5.16.3', '5.19.5'));
    assert.ok(!jb.inRange('5.19.6', '5.16.3', '5.19.5'));
    assert.ok(jb.inRange('5.16.3', '5.16.3', '5.19.5'));
    assert.ok(!jb.inRange('5.16.2.1.1', '5.16.3', '5.19.5'));
    assert.ok(jb.inRange('5.20.2.0.1', '5.17.1', '5.20.2.0.1'));
    assert.ok(!jb.inRange('5.20.2.0.2', '5.17.1', '5.20.2.0.1'));
    assert.ok(!jb.inRange('5.20.3', '5.17.1', '5.20.2.0.1'));
  });
  await t('Véra 书地址 / 固件表解析 / 越狱书识别', () => {
    const b = jb.veraBook('pw6', 'Kindle 5.20.3 (123)');
    assert.strictEqual(b.url, 'https://kindlemodding.org/vera/books/pw6-5.20.3-jb.azw3');
    assert.strictEqual(b.exact, true);
    const n = jb.veraBook('kt6', '5.19.4');            // 表里没有 → 用比它旧的最近一个
    assert.strictEqual(n.fw, '5.19.3.0.2'); assert.strictEqual(n.exact, false);
    assert.strictEqual(jb.veraBook('pw6', '5.20.4'), null);
    assert.strictEqual(jb.veraBook('pw4', '5.18.1'), null);
    const html = "<script>const resolutions = {\n '1272x1696': {\n  PW6: {\n   name: 'x',\n   firmwares: [\n    '5.20.9',\n    '5.20.3',\n   ],\n  },\n  KS3: {\n   // name: 'y',\n   // firmwares: [\n   //  '5.20.3',\n   // ],\n  },\n },\n};\nconst result = 1;</script>";
    const t2 = jb.parseVeraPage(html);
    assert.deepStrictEqual(t2.pw6, { code: 'pw6', fws: ['5.20.9', '5.20.3'] });
    assert.ok(!t2.ks3);
    assert.strictEqual(jb.parseVeraPage('<html>nothing</html>'), null);
    for (const ok of ['spidercat.azw3', 'fontcal.azw3', 'pw6-5.20.3-jb.azw3', 'kt6-5.19.3.0.2-jb.azw3']) assert.ok(jb.isJbBook(ok), ok);
    for (const no of ['三体.azw3', 'pw6.azw3', 'my-5-book.azw3']) assert.ok(!jb.isJbBook(no), no);
  });
  await t('越狱方法选择表', () => {
    const r = (m, fw) => jb.recommend(m, fw);
    // ≤5.19.5 优先 SpiderCat，Véra / Shadow 备选
    assert.deepStrictEqual(r('pw6', '5.18.1').options.slice(0, 2), ['spidercat', 'vera']);
    assert.strictEqual(r('pw6', '5.18.1').primary, 'spidercat');
    assert.strictEqual(r('pw5', '5.16.3').primary, 'spidercat');
    assert.deepStrictEqual(r('pw5', '5.16.3').options, ['spidercat', 'winterbreak']);   // Véra 从 5.17.1 起；WinterBreak 只给教程
    assert.deepStrictEqual(r('kt5', '5.19.4').options, ['spidercat', 'shadow']);   // KT5 的 Véra 书只到 5.19.2.0.1
    assert.deepStrictEqual(r('ks2', '5.19.5.0.1').options, ['spidercat', 'vera', 'shadow']);
    // 5.19.6–5.20.2.0.1 用 Véra，5.19.6 还有 Shadow
    assert.strictEqual(r('cs', '5.19.6').primary, 'vera');
    assert.deepStrictEqual(r('cs', '5.19.6').options, ['vera', 'shadow']);
    assert.strictEqual(r('kt6', '5.20.2.0.1').primary, 'vera');
    assert.strictEqual(r('kt6', '5.20.2.0.1').kind, 'auto');
    assert.strictEqual(r('ks', '5.20.1').primary, 'vera');
    // Véra 按下载页的固件表：PW6 到 5.20.3；再新就是太新
    assert.strictEqual(r('pw6', '5.20.3').primary, 'vera');
    assert.strictEqual(r('pw6', '5.20.4').kind, 'none');
    assert.ok(/5\.20\.3/.test(r('pw6', '5.20.4').reason));
    // PW4 / KT4 / Oasis 3：SpiderCat 有限支持，没有 Véra
    assert.strictEqual(r('pw4', '5.17.0').primary, 'spidercat');
    assert.strictEqual(r('pw4', '5.17.0').limited, true);
    assert.ok(!r('oa3', '5.18.1').options.includes('vera'));
    assert.strictEqual(r('kt4', '5.19.6').kind, 'none');
    // 老固件：只能看教程
    assert.strictEqual(r('pw3', '5.16.2.1.1').kind, 'guide');
    assert.strictEqual(r('pw3', '5.16.2.1.1').primary, 'winterbreak');
    assert.ok(r('pw5', '5.17.0').options.includes('sanctuary'));
    assert.strictEqual(r('pw2', '5.4.3').primary, 'legacy');
    // 没越狱方法的机型 / 缺信息
    assert.strictEqual(r('ks3', '5.18.1').kind, 'none');
    assert.strictEqual(r('ksc', '').kind, 'none');
    assert.strictEqual(r('pw7', '5.19.0').kind, 'none');
    assert.strictEqual(r('pw6', '').kind, 'needFw');
    assert.strictEqual(r('', '5.18.1').kind, 'needModel');
    // 用户输入原文也能直接用
    assert.strictEqual(r('pw6', 'Kindle 5.19.6 (123)').primary, 'vera');
  });
  await t('占位文件大小计算', () => {
    assert.strictEqual(jb.fillerPlan(null).action, 'unknown');
    assert.strictEqual(jb.fillerPlan(49 * MBy).action, 'low');
    assert.strictEqual(jb.fillerPlan(50 * MBy).action, 'skip');
    assert.strictEqual(jb.fillerPlan(90 * MBy).action, 'skip');
    let p = jb.fillerPlan(90 * MBy + 1);
    assert.strictEqual(p.action, 'fill'); assert.strictEqual(p.bytes, 20 * MBy); assert.deepStrictEqual(p.parts, [20 * MBy]);
    p = jb.fillerPlan(3000 * MBy + 123456);
    assert.strictEqual(p.bytes, 2930 * MBy);
    assert.deepStrictEqual(p.parts, [1024 * MBy, 1024 * MBy, 882 * MBy]);   // 分块不超过 1 GB（FAT32 单文件 4 GB 上限）
    assert.ok(p.after >= 70 * MBy && p.after < 71 * MBy);
    for (const f of [91, 100, 500, 4096, 30000]) {
      const q = jb.fillerPlan(f * MBy + 777);
      assert.ok(q.after >= 50 * MBy && q.after <= 90 * MBy, f);
      assert.strictEqual(q.parts.reduce((a, b) => a + b, 0), q.bytes);
    }
    assert.strictEqual(jb.fillerName(1), 'VeraDroid-越狱占位.dat');
    assert.strictEqual(jb.fillerName(3), 'VeraDroid-越狱占位-3.dat');
    assert.ok(!/\.bin$/.test(jb.fillerName(1)));
    assert.ok(jb.isFiller('VeraDroid-越狱占位-12.dat') && !jb.isFiller('VeraDroid-越狱占位.bin'));
    assert.deepStrictEqual(jb.nextFillerNames(['VeraDroid-越狱占位.dat', 'x'], 2), ['VeraDroid-越狱占位-2.dat', 'VeraDroid-越狱占位-3.dat']);
  });
  await t('.bin 清理清单', () => {
    const items = [
      { name: 'update.bin', size: 10 }, { name: 'Update_KT6_5.18.1.bin', size: 20 }, { name: 'update.bin.tmp.partial', folder: true },
      { name: 'documents', folder: true }, { name: 'bin', folder: true }, { name: 'x.BIN', size: 1 }, { name: 'binfolder.bin', folder: true },
      { name: 'VeraDroid-越狱占位.dat', size: 5 }, { name: 'notes.bin.txt', size: 1 },
    ];
    assert.deepStrictEqual(jb.binCleanupList(items).map((i) => i.name), ['update.bin', 'Update_KT6_5.18.1.bin', 'update.bin.tmp.partial', 'x.BIN']);
    assert.deepStrictEqual(jb.binCleanupList([]), []);
  });
  await t('越狱痕迹 / 重启后判断', () => {
    const plain = jb.detectState([{ name: 'documents', folder: true }, { name: 'system', folder: true }], [{ name: '三体.epub' }, { name: 'VeraDroid.sh' }], null);
    assert.strictEqual(plain.jailbroken, false); assert.strictEqual(plain.veradroid, false);
    const jbd = jb.detectState([{ name: 'documents', folder: true }, { name: 'extensions', folder: true }], [{ name: 'Run Hotfix.sh' }], null);
    assert.strictEqual(jbd.jailbroken, true); assert.strictEqual(jbd.signs.length, 2);
    assert.strictEqual(jb.detectState([{ name: 'veradroid', folder: true }], [], null).veradroid, true);
    const before = { root: ['documents', 'system'], docs: ['spidercat.azw3'] };
    assert.strictEqual(jb.judgeAfter(before, [{ name: 'documents' }, { name: 'system' }, { name: 'mkk', folder: true }], []).verdict, 'yes');
    assert.strictEqual(jb.judgeAfter(before, [{ name: 'documents' }, { name: 'system' }, { name: 'VeraDroid-越狱占位.dat' }], []).verdict, 'unknown');
    assert.strictEqual(jb.judgeAfter(before, [{ name: 'documents' }, { name: 'weird', folder: true }], []).verdict, 'maybe');
    const after = jb.judgeAfter(before, [{ name: 'documents' }, { name: 'update.bin' }, { name: 'VeraDroid-越狱占位.dat', size: 9 }], []);
    assert.deepStrictEqual(after.bins.map((b) => b.name), ['update.bin']);
    assert.strictEqual(after.fillers.length, 1);
  });
  await t('读信息：一次收集 / 读不出来时的最少信息', async () => {
    const r5 = fakeKindle();
    fs.mkdirSync(path.join(r5, 'veradroid')); fs.writeFileSync(path.join(r5, 'veradroid', 'version'), '2.0.105\n');
    const g = await kindle.gather(new FsDevice(r5));
    assert.ok(g.files['system/version.txt'] && g.files['veradroid/version']);
    assert.ok(!g.files['documents/.vdsync/progress.json']);
    const i5 = await kindle.info({ state: 'usb', device: new FsDevice(r5), serial: 'G0033W0012345678' });
    assert.strictEqual(i5.full.version, '2.0.105'); assert.strictEqual(i5.model.id, 'pw6'); assert.ok(!i5.partial);
    const m = kindle.minimalInfo({ mode: 'MTP', serial: 'G0033W0012345678', label: 'Kindle' }, 'timeout');
    assert.strictEqual(m.partial, true); assert.strictEqual(m.model.id, 'pw6'); assert.strictEqual(m.full, null);
  });
  await t('越狱后收尾：只删越狱用的书（假 Kindle）', async () => {
    const r4 = fakeKindle();
    const docs = path.join(r4, 'documents');
    for (const n of ['spidercat.azw3', 'fontcal.azw3', 'pw6-5.20.3-jb.azw3', '活着.azw3', 'notes.txt']) fs.writeFileSync(path.join(docs, n), 'x');
    fs.mkdirSync(path.join(docs, 'fontcal.sdr')); fs.mkdirSync(path.join(docs, '活着.sdr'));
    const gone = await jb.removeJbBooks(new FsDevice(r4));
    assert.deepStrictEqual(gone.sort(), ['fontcal.azw3', 'fontcal.sdr', 'pw6-5.20.3-jb.azw3', 'spidercat.azw3']);
    const left = fs.readdirSync(docs);
    for (const n of ['notes.txt', '三体.epub', '三体.sdr', '活着.azw3', '活着.sdr']) assert.ok(left.includes(n), n);
    assert.ok(!left.some((n) => jb.isJbBook(n) || n === 'fontcal.sdr'));
  });
  await t('填满空间 / 删 .bin / 放书（假 Kindle，U 盘模式）', async () => {
    const r3 = fakeKindle();
    fs.writeFileSync(path.join(r3, 'update.bin'), 'x');
    fs.mkdirSync(path.join(r3, 'update.bin.tmp.partial'));
    fs.writeFileSync(path.join(r3, 'keep.txt'), 'x');
    const d3 = new FsDevice(r3);
    // 假装 Kindle 只有 300 MB 剩余：剩余 = 300 MB - 根目录占位文件大小
    const VIRT = 300 * MBy;
    d3.space = async () => {
      let used = 0;
      for (const n of fs.readdirSync(r3)) if (jb.isFiller(n)) used += fs.statSync(path.join(r3, n)).size;
      return { free: VIRT - used, total: 1 << 30 };
    };
    const oldPart = jb.FILL.part;
    jb.FILL.part = 100 * MBy;   // 测试里用 100 MB 一块，测多文件
    jb.FILL.settleMs = 0;
    try {
      const s = await jb.scan(d3, null);
      assert.strictEqual(s.firmware, '5.16.2.1.1');
      assert.strictEqual(s.plan.action, 'fill');
      assert.deepStrictEqual(s.bins.map((b) => b.name).sort(), ['update.bin', 'update.bin.tmp.partial']);
      const removed = await jb.removeBins(d3, ['update.bin', 'update.bin.tmp.partial', 'keep.txt', '../x']);
      assert.deepStrictEqual(removed.sort(), ['update.bin', 'update.bin.tmp.partial']);
      assert.ok(fs.existsSync(path.join(r3, 'keep.txt')));
      const prog = [];
      const fr = await jb.fill(d3, (p) => prog.push(p.written));
      assert.ok(fr.free >= 50 * MBy && fr.free <= 90 * MBy, fr.free);
      const fillers = fs.readdirSync(r3).filter(jb.isFiller).sort();
      assert.deepStrictEqual(fillers, ['VeraDroid-越狱占位-2.dat', 'VeraDroid-越狱占位-3.dat', 'VeraDroid-越狱占位.dat']);
      assert.ok(!fs.readdirSync(r3).some((n) => /\.part$/.test(n)));
      assert.strictEqual(prog[prog.length - 1], 230 * MBy);
      // 已经在 50–90 MB：再填一次什么都不做
      const again = await jb.fill(d3);
      assert.strictEqual(again.plan.action, 'skip');
      // 取消：先删掉，再开始填，立刻取消
      await jb.removeFillers(d3);
      await assert.rejects(() => jb.fill(d3, null, () => true), /取消/);
      assert.ok(!fs.readdirSync(r3).some((n) => jb.isFiller(n) || /\.part$/.test(n)));
      // 写多了（低于 50 MB）会自动调小
      fs.writeFileSync(path.join(r3, jb.fillerName(1)), Buffer.alloc(0));
      fs.truncateSync(path.join(r3, jb.fillerName(1)), 260 * MBy);
      const fixd = await jb.fill(d3);
      assert.ok(fixd.free >= 50 * MBy && fixd.free <= 90 * MBy, fixd.free);
      const names = await jb.removeFillers(d3);
      assert.ok(names.length >= 1);
      assert.strictEqual((await d3.space()).free, VIRT);
    } finally { jb.FILL.part = oldPart; }
    // 放书：用假的下载函数（不访问网络）；下载到网页时报错
    const fakeFetch = async () => Buffer.concat([Buffer.alloc(60), Buffer.from('BOOKMOBI'), Buffer.alloc(5000, 1)]);
    const b = await jb.putBook(d3, 'spidercat', fakeFetch);
    assert.strictEqual(b.name, 'spidercat.azw3');
    assert.ok(fs.existsSync(path.join(r3, 'documents', 'spidercat.azw3')));
    await assert.rejects(() => jb.putBook(d3, 'fontcal', async () => Buffer.from('<html>blocked</html>' + ' '.repeat(3000))), /不对/);
    await assert.rejects(() => jb.putBook(d3, 'fontcal', async () => { throw new Error('ENOTFOUND'); }), /kindlemodding\.org/);
  });
  await t('MTP 写占位：电脑上用稀疏临时文件、传完就删', async () => {
    let got = null;
    const fake = { kind: 'mtp', async putFile(local, dir, name) { got = { size: fs.statSync(local).size, dir, name, local }; } };
    await jb.writeFillerPart(fake, jb.fillerName(2), 2048 * MBy);
    assert.strictEqual(got.size, 2048 * MBy); assert.strictEqual(got.dir, ''); assert.strictEqual(got.name, 'VeraDroid-越狱占位-2.dat');
    assert.ok(!fs.existsSync(got.local));
  });
  await t('kindle.info 带上越狱状态和固件号', async () => {
    const r4 = fakeKindle();
    fs.mkdirSync(path.join(r4, 'extensions'));
    const i4 = await kindle.info({ state: 'usb', device: new FsDevice(r4), serial: '' });
    assert.strictEqual(i4.firmwareVersion, '5.16.2.1.1');
    assert.strictEqual(i4.jb.jailbroken, true);
  });

  // ================================================================== 0.3 新功能
  const iconv = require('iconv-lite');
  const enc = require('../src/core/encoding');
  const clip = require('../src/core/clippings');
  const sd = require('../src/core/stardict');
  const sv = require('../src/core/saver');
  const bk = require('../src/core/backup');
  const hl = require('../src/core/health');
  const bt = require('../src/core/booktools');
  const ft = require('../src/core/features');
  const zlib = require('zlib');
  const crypto = require('crypto');

  console.log('编码识别（TXT 乱码修复）');
  const SIMP = '第一章 风起云涌\n他说：“我们这个时代的人，都在等待一个机会。”天色已经很晚了，城里的灯一盏一盏亮起来，她还没有回家。';
  const TRAD = '第一章 風起雲湧\n他說：「我們這個時代的人，都在等待一個機會。」天色已經很晚了，城裡的燈一盞一盞亮起來，她還沒有回家。';
  await t('GBK / GB18030 / Big5 / UTF-8 / 纯英文', () => {
    assert.strictEqual(enc.detect(iconv.encode(SIMP, 'gbk')).enc, 'gb18030');
    assert.strictEqual(enc.detect(iconv.encode(SIMP + '𠀀', 'gb18030')).enc, 'gb18030');
    assert.strictEqual(enc.detect(iconv.encode(TRAD, 'big5')).enc, 'big5');
    assert.strictEqual(enc.detect(Buffer.from(SIMP, 'utf8')).enc, 'utf8');
    assert.strictEqual(enc.detect(Buffer.from('hello world\n', 'utf8')).enc, 'ascii');
    assert.strictEqual(enc.detect(Buffer.from('﻿' + SIMP, 'utf8')).enc, 'utf8bom');
  });
  await t('UTF-16：有 BOM、无 BOM（中英混排 / 纯中文）', () => {
    assert.strictEqual(enc.detect(Buffer.concat([Buffer.from([0xff, 0xfe]), iconv.encode(SIMP, 'utf16le')])).enc, 'utf16le');
    assert.strictEqual(enc.detect(Buffer.concat([Buffer.from([0xfe, 0xff]), iconv.encode(SIMP, 'utf16be')])).enc, 'utf16be');
    assert.strictEqual(enc.detect(iconv.encode('Chapter 1 hello ' + SIMP, 'utf16le')).enc, 'utf16le');
    assert.strictEqual(enc.detect(iconv.encode(SIMP, 'utf16le')).enc, 'utf16le');
    assert.strictEqual(enc.detect(iconv.encode(SIMP, 'utf16be')).enc, 'utf16be');
  });
  await t('转 UTF-8：内容不变、去掉 BOM、UTF-8 原样返回', () => {
    for (const [txt, e] of [[SIMP, 'gbk'], [TRAD, 'big5'], [SIMP, 'utf16le']]) {
      const r = enc.toUtf8(iconv.encode(txt, e));
      assert.ok(r.changed); assert.strictEqual(r.buf.toString('utf8'), txt);
    }
    const bom = enc.toUtf8(Buffer.from('﻿' + SIMP, 'utf8'));
    assert.ok(bom.changed); assert.strictEqual(bom.buf.toString('utf8'), SIMP);
    const u = Buffer.from(SIMP, 'utf8');
    assert.strictEqual(enc.toUtf8(u).changed, false);
    // 大文件：只拿前面一段判断，截断在一个字中间也不误判
    const big = Buffer.from(SIMP.repeat(20000), 'utf8');
    assert.strictEqual(enc.detect(big).enc, 'utf8');
  });

  console.log('My Clippings.txt 解析');
  const CLIP = '﻿三体 (刘慈欣)\r\n- 您在第 12 页（位置 #170-172）的标注 | 添加于 2023年1月1日星期日 下午1:23:45\r\n\r\n宇宙就是一座黑暗森林。\r\n==========\r\n' +
    '三体 (刘慈欣)\r\n- 您在位置 #172 的笔记 | 添加于 2023年1月1日星期日 下午1:24:00\r\n\r\n这句很重要\r\n==========\r\n' +
    'The Little Prince (Antoine de Saint-Exupéry)\r\n- Your Highlight on page 5 | Location 70-71 | Added on Sunday, January 1, 2023 1:23:45 PM\r\n\r\nWhat is essential is invisible to the eye.\r\n==========\r\n' +
    'The Little Prince (Antoine de Saint-Exupéry)\r\n- Your Bookmark on Location 80 | Added on Sunday, January 1, 2023 1:30:00 PM\r\n\r\n\r\n==========\r\n' +
    '三体 (刘慈欣)\r\n- 您在第 12 页（位置 #170-172）的标注 | 添加于 2023年1月1日星期日 下午1:23:45\r\n\r\n宇宙就是一座黑暗森林。\r\n==========\r\n' +
    '论语（译注） (杨伯峻)\r\n- 您在位置 #5-6 的标注 | 添加于 2024年2月2日\r\n\r\n学而时习之\r\n==========\r\n';
  await t('中英文条目、类型、页码、位置、时间、去重', () => {
    const e = clip.parse(CLIP);
    assert.strictEqual(e.length, 5);
    assert.deepStrictEqual([e[0].title, e[0].author, e[0].type, e[0].page, e[0].location], ['三体', '刘慈欣', 'highlight', '12', '170-172']);
    assert.strictEqual(e[0].time, '2023年1月1日星期日 下午1:23:45');
    assert.strictEqual(e[1].type, 'note'); assert.strictEqual(e[1].location, '172');
    assert.deepStrictEqual([e[2].type, e[2].page, e[2].location], ['highlight', '5', '70-71']);
    assert.strictEqual(e[2].time, 'Sunday, January 1, 2023 1:23:45 PM');
    assert.strictEqual(e[3].type, 'bookmark');
    assert.deepStrictEqual([e[4].title, e[4].author], ['论语（译注）', '杨伯峻']);
  });
  await t('每本书一个 Markdown', () => {
    const out = clip.exportAll(CLIP);
    assert.strictEqual(out.length, 3);
    assert.strictEqual(out[0].name, '三体.md');
    assert.ok(out[0].content.startsWith('# 三体\n'));
    assert.ok(out[0].content.includes('> 宇宙就是一座黑暗森林。'));
    assert.ok(out[0].content.includes('**笔记**：这句很重要'));
    assert.ok(out[0].content.includes('第 12 页 · 位置 170-172'));
    assert.strictEqual(clip.mdFileName('a/b:c?'), 'a_b_c_.md');
    assert.deepStrictEqual(clip.splitTitle('没有作者的书'), { title: '没有作者的书', author: '' });
  });

  console.log('StarDict 词典');
  function mkDict(name, words, opts) {
    opts = opts || {};
    const idx = Buffer.concat(words.map((w, i) => { const b = Buffer.alloc(Buffer.byteLength(w) + 9); b.write(w); b.writeUInt32BE(i * 4, Buffer.byteLength(w) + 1); b.writeUInt32BE(4, Buffer.byteLength(w) + 5); return b; }));
    const dict = Buffer.from(words.map(() => 'mean').join(''));
    const ifo = "StarDict's dict ifo file\nversion=2.4.2\nwordcount=" + words.length + '\nidxfilesize=' + (opts.badSize ? idx.length + 1 : idx.length) + '\nbookname=' + name + '\nsametypesequence=m\n';
    return { ifo: Buffer.from(ifo), idx, dict };
  }
  await t('解析 .ifo、校验文件齐全 / 缺文件 / 大小不对', () => {
    const d = mkDict('简明英汉', ['apple', 'book', 'cat']);
    const info = sd.parseIfo(d.ifo.toString());
    assert.deepStrictEqual([info.magic, info.bookname, info.wordcount], [true, '简明英汉', 3]);
    let r = sd.findDicts([{ path: 'x/a.ifo', data: d.ifo }, { path: 'x/a.idx', data: d.idx }, { path: 'x/a.dict.dz', data: zlib.gzipSync(d.dict) }]);
    assert.strictEqual(r.length, 1); assert.ok(r[0].ok, r[0].problems.join());
    assert.deepStrictEqual(r[0].files.map((f) => f.name), ['a.ifo', 'a.idx', 'a.dict.dz']);
    r = sd.findDicts([{ path: 'a.ifo', data: d.ifo }, { path: 'a.dict', data: d.dict }]);
    assert.ok(!r[0].ok && /缺少 \.idx/.test(r[0].problems.join()));
    const bad = mkDict('坏', ['a'], { badSize: true });
    r = sd.findDicts([{ path: 'b.ifo', data: bad.ifo }, { path: 'b.idx', data: bad.idx }, { path: 'b.dict', data: bad.dict }]);
    assert.ok(!r[0].ok && /大小/.test(r[0].problems.join()));
    r = sd.findDicts([{ path: 'c.ifo', data: Buffer.from('hello') }, { path: 'c.idx', data: d.idx }, { path: 'c.dict', data: d.dict }]);
    assert.ok(!r[0].ok);
    assert.strictEqual(sd.folderName('a/b:c'), 'a_b_c');
  });
  // 手搓一个 tar（ustar）
  function mkTar(files) {
    const parts = [];
    for (const f of files) {
      const h = Buffer.alloc(512);
      h.write(f.path, 0); h.write('0000644\0', 100); h.write('0000000\0', 108); h.write('0000000\0', 116);
      h.write(f.data.length.toString(8).padStart(11, '0') + '\0', 124); h.write('00000000000\0', 136);
      h.write('        ', 148); h[156] = 48; h.write('ustar\0', 257); h.write('00', 263);
      let sum = 0; for (const b of h) sum += b; h.write(sum.toString(8).padStart(6, '0') + '\0 ', 148);
      parts.push(h, f.data, Buffer.alloc((512 - (f.data.length % 512)) % 512));
    }
    parts.push(Buffer.alloc(1024));
    return Buffer.concat(parts);
  }
  await t('读文件夹 / zip / tar.gz / tar.bz2', () => {
    const d = mkDict('牛津', ['x', 'y']);
    const files = [{ path: 'oxford/ox.ifo', data: d.ifo }, { path: 'oxford/ox.idx', data: d.idx }, { path: 'oxford/ox.dict', data: d.dict }];
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'sd-'));
    fs.mkdirSync(path.join(dir, 'oxford'));
    for (const f of files) fs.writeFileSync(path.join(dir, f.path), f.data);
    const check = (entries) => { const r = sd.findDicts(entries); assert.strictEqual(r.length, 1); assert.ok(r[0].ok, r[0].problems.join()); assert.strictEqual(r[0].bookname, '牛津'); assert.strictEqual(r[0].wordcount, 2); };
    check(sd.readSource(dir));
    const z = new AdmZip(); for (const f of files) z.addFile(f.path, f.data); z.writeZip(path.join(dir, 'd.zip'));
    check(sd.readSource(path.join(dir, 'd.zip')));
    const tar = mkTar(files);
    assert.strictEqual(sd.untar(tar).length, 3);
    fs.writeFileSync(path.join(dir, 'd.tar.gz'), zlib.gzipSync(tar));
    check(sd.readSource(path.join(dir, 'd.tar.gz')));
    // bzip2：系统有 bzip2 命令时才测
    try {
      fs.writeFileSync(path.join(dir, 'd.tar'), tar);
      require('child_process').execFileSync('bzip2', ['-k', path.join(dir, 'd.tar')]);
      check(sd.readSource(path.join(dir, 'd.tar.bz2')));
    } catch (e) { if (e.code !== 'ENOENT') throw e; }
    assert.throws(() => sd.readSource(path.join(dir, 'oxford', 'ox.dict')), /不认识/);
  });

  console.log('屏保制作');
  await t('裁切尺寸：铺满 / 完整显示', () => {
    let p = sv.cropPlan(4000, 3000, 1264, 1680, 'cover');
    assert.strictEqual(p.rh, 1680); assert.strictEqual(p.rw, 2240); assert.strictEqual(p.ox, -488); assert.strictEqual(p.oy, 0);
    p = sv.cropPlan(4000, 3000, 1264, 1680, 'contain');
    assert.strictEqual(p.rw, 1264); assert.strictEqual(p.rh, 948); assert.strictEqual(p.ox, 0); assert.strictEqual(p.oy, 366);
    p = sv.cropPlan(1072, 1448, 1072, 1448, 'cover');
    assert.deepStrictEqual([p.rw, p.rh, p.ox, p.oy], [1072, 1448, 0, 0]);
    p = sv.cropPlan(100, 100, 1236, 1648, 'cover');   // 小图放大
    assert.ok(p.rw >= 1236 && p.rh >= 1648);
    assert.throws(() => sv.cropPlan(0, 10, 10, 10), /尺寸/);
  });
  await t('分辨率：认识的机型 / 不认识的让用户选', () => {
    assert.deepStrictEqual(sv.resolutionFor('pw5'), { w: 1236, h: 1648, sure: true });
    assert.deepStrictEqual(sv.resolutionFor('kt5'), { w: 1072, h: 1448, sure: true });
    assert.deepStrictEqual(sv.resolutionFor('pw6'), { w: 1264, h: 1680, sure: true });
    assert.strictEqual(sv.resolutionFor('kt7').sure, false);
    assert.strictEqual(sv.resolutionFor(undefined).sure, false);
  });
  await t('灰度、提亮 / 对比度、旋转、PNG 编码能被解回来', () => {
    // 2x1 BGRA：纯红、半透明
    const g = sv.toGray(Buffer.from([0, 0, 255, 255, 0, 0, 0, 0]), 2, 1);
    assert.deepStrictEqual(Array.from(g), [76, 255]);
    assert.deepStrictEqual(Array.from(sv.adjust(Uint8Array.from([0, 128, 255]), 0, 2)), [0, 128, 255]);
    assert.deepStrictEqual(Array.from(sv.adjust(Uint8Array.from([100]), 0.1, 1)), [126]);
    const r = sv.rotate(Uint8Array.from([1, 2, 3, 4, 5, 6]), 3, 2, 90);
    assert.deepStrictEqual([r.w, r.h, Array.from(r.g)], [2, 3, [4, 1, 5, 2, 6, 3]]);
    // 300x200 渐变图做成 120x160 的屏保
    const W = 300, H = 200, px = Buffer.alloc(W * H * 4);
    for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) { const o = (y * W + x) * 4; px[o] = px[o + 1] = px[o + 2] = Math.round(255 * x / (W - 1)); px[o + 3] = 255; }
    for (const mode of ['cover', 'contain']) {
      const png = sv.makeSaver(px, W, H, { w: 120, h: 160, mode, brightness: 0, contrast: 1 });
      assert.deepStrictEqual(sv.pngInfo(png), { w: 120, h: 160, depth: 8, color: 0 });
      // 自己解一遍：IDAT 解压 + Up 过滤还原
      let off = 8, idat = [];
      while (off < png.length) { const len = png.readUInt32BE(off); const type = png.toString('latin1', off + 4, off + 8); if (type === 'IDAT') idat.push(png.subarray(off + 8, off + 8 + len)); assert.strictEqual(png.readUInt32BE(off + 8 + len), sv.crc32(png.subarray(off + 4, off + 8 + len))); off += 12 + len; }
      const raw = zlib.inflateSync(Buffer.concat(idat));
      assert.strictEqual(raw.length, 121 * 160);
      const rows = []; for (let y = 0; y < 160; y++) { const row = []; for (let x = 0; x < 120; x++) { const v = raw[y * 121 + 1 + x]; row.push(y ? (v + rows[y - 1][x]) & 255 : v); } rows.push(row); }
      if (mode === 'contain') { assert.strictEqual(rows[0][60], 255); assert.ok(rows[80][0] < 10 && rows[80][119] > 245); }   // 上下白边，中间左黑右白
      else { assert.ok(rows[0][0] > 40 && rows[0][119] < 215); }                                                          // 两边被裁掉
    }
    assert.ok(/^saver-\d{8}-\d{6}-3\.png$/.test(sv.saverName(2)));
  });

  console.log('备份与恢复');
  await t('分类规则挡住奇怪路径', () => {
    assert.strictEqual(bk.categoryOf('documents/三体.epub'), 'books');
    assert.strictEqual(bk.categoryOf('documents/科幻/三体.azw3'), 'books');
    assert.strictEqual(bk.categoryOf('documents/My Clippings.txt'), 'clippings');
    assert.strictEqual(bk.categoryOf('documents/.vdsync/progress.json'), 'progress');
    assert.strictEqual(bk.categoryOf('veradroid/backup/user-backup-20261201-101010.tgz'), 'vdbackup');
    assert.strictEqual(bk.categoryOf('veradroid/backup/documents-backup.tgz'), '');
    assert.strictEqual(bk.categoryOf('veradroid/screensaver/a.png'), 'saver');
    assert.strictEqual(bk.categoryOf('fonts/思源宋体.otf'), 'fonts');
    assert.strictEqual(bk.categoryOf('documents/dict/oxford/ox.ifo'), 'dict');
    for (const bad of ['../etc/passwd', '/etc/passwd', 'documents/../veradroid/bin/x.txt', 'veradroid/bin/run.sh', 'documents/a.sh', 'documents/x.sdr/a.txt', 'documents\\a.epub']) assert.strictEqual(bk.categoryOf(bad), '', bad);
  });
  await t('manifest、恢复清单标出同名文件', () => {
    const m = bk.buildManifest([{ path: 'documents/a.epub', size: 10, cat: 'books' }, { path: 'fonts/a.ttf', size: 5, cat: 'fonts' }], { model: 'Paperwhite 6' });
    const j = bk.parseManifest(JSON.stringify(m));
    assert.strictEqual(j.files.length, 2); assert.deepStrictEqual(j.cats.books, { count: 1, size: 10 }); assert.strictEqual(j.model, 'Paperwhite 6');
    assert.throws(() => bk.parseManifest('{"a":1}'), /不是/);
    const plan = bk.planRestore([{ name: 'manifest.json', size: 1 }, { name: 'documents/a.epub', size: 10 }, { name: 'fonts/a.ttf', size: 5 }, { name: '../evil', size: 1 }],
      new Set(['documents/a.epub']), ['books', 'fonts']);
    assert.deepStrictEqual(plan.map((p) => [p.path, p.exists]), [['documents/a.epub', true], ['fonts/a.ttf', false]]);
    assert.strictEqual(bk.planRestore([{ name: 'fonts/a.ttf', size: 5 }], null, ['books']).length, 0);
  });
  await t('流式 zip：写出来能被 adm-zip 和自己的读取器读回；也能读 deflate 的 zip', async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'zip-'));
    const a = path.join(dir, 'a.bin'); fs.writeFileSync(a, crypto.randomBytes(3 << 20));
    const zp = path.join(dir, 'b.zip');
    const zw = await new bk.ZipWriter(zp).open();
    await zw.addFile('documents/三体.epub', a);
    await zw.addBuffer('manifest.json', Buffer.from('{"x":1}'));
    await zw.close();
    const z = new AdmZip(zp);
    assert.ok(z.getEntry('documents/三体.epub').getData().equals(fs.readFileSync(a)));
    const zr = await new bk.ZipReader(zp).open();
    assert.strictEqual((await zr.read('manifest.json')).toString(), '{"x":1}');
    const out = path.join(dir, 'out.bin');
    await zr.extractTo(zr.find('documents/三体.epub'), out);
    assert.ok(fs.readFileSync(out).equals(fs.readFileSync(a)));
    await zr.close();
    const z2 = new AdmZip(); z2.addFile('fonts/x.ttf', Buffer.from('hello hello hello hello hello')); z2.writeZip(path.join(dir, 'c.zip'));
    const zr2 = await new bk.ZipReader(path.join(dir, 'c.zip')).open();
    assert.strictEqual(zr2.entries[0].method, 8);
    await zr2.extractTo(zr2.entries[0], out);
    assert.strictEqual(fs.readFileSync(out, 'utf8'), 'hello hello hello hello hello');
    await zr2.close();
    await assert.rejects(() => new bk.ZipReader(a).open(), /不是 zip/);
  });
  await t('整套：备份假 Kindle → 恢复到另一台（跳过 / 覆盖同名）', async () => {
    const src = fakeKindle({ installed: true });
    fs.writeFileSync(path.join(src, 'documents', 'My Clippings.txt'), CLIP);
    fs.mkdirSync(path.join(src, 'documents', '.vdsync'), { recursive: true });
    fs.writeFileSync(path.join(src, 'documents', '.vdsync', 'progress.json'), '{"v":1,"books":[]}');
    fs.mkdirSync(path.join(src, 'veradroid', 'backup'), { recursive: true });
    fs.writeFileSync(path.join(src, 'veradroid', 'backup', 'user-backup-20261201-101010.tgz'), 'tgz');
    fs.mkdirSync(path.join(src, 'veradroid', 'fonts'), { recursive: true });
    fs.writeFileSync(path.join(src, 'veradroid', 'fonts', 'a.ttf'), 'font');
    fs.mkdirSync(path.join(src, 'documents', 'dict', 'ox'), { recursive: true });
    fs.writeFileSync(path.join(src, 'documents', 'dict', 'ox', 'ox.ifo'), 'ifo');
    fs.mkdirSync(path.join(src, 'documents', '科幻'));
    fs.writeFileSync(path.join(src, 'documents', '科幻', '球状闪电.mobi'), 'mobi');
    const d = new FsDevice(src);
    const files = await ft.backupList(d, bk.CAT_IDS);
    const paths = files.map((f) => f.path).sort();
    assert.deepStrictEqual(paths, ['documents/My Clippings.txt', 'documents/.vdsync/progress.json', 'documents/dict/ox/ox.ifo', 'documents/三体.epub', 'documents/科幻/球状闪电.mobi',
      'veradroid/backup/user-backup-20261201-101010.tgz', 'veradroid/fonts/a.ttf'].sort());
    const zp = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'bk-')), 'b.zip');
    const r = await ft.backupCreate(d, files, zp, { model: 'x' });
    assert.strictEqual(r.count, 7); assert.deepStrictEqual(r.failed, []);
    const dst = fakeKindle();
    fs.writeFileSync(path.join(dst, 'documents', '三体.epub'), 'other');
    const dd = new FsDevice(dst);
    const ins = await ft.backupInspect(dd, zp);
    assert.strictEqual(ins.files.length, 7);
    assert.strictEqual(ins.files.find((f) => f.path === 'documents/三体.epub').exists, true);
    let res = await ft.backupRestore(dd, zp, ins.files.map((f) => ({ path: f.path, overwrite: false })));
    assert.strictEqual(res.written.length, 6); assert.deepStrictEqual(res.skipped, ['documents/三体.epub']);
    assert.strictEqual(fs.readFileSync(path.join(dst, 'documents', '三体.epub'), 'utf8'), 'other');
    assert.strictEqual(fs.readFileSync(path.join(dst, 'documents', '科幻', '球状闪电.mobi'), 'utf8'), 'mobi');
    res = await ft.backupRestore(dd, zp, [{ path: 'documents/三体.epub', overwrite: true }, { path: '../evil', overwrite: true }]);
    assert.strictEqual(res.written.length, 1); assert.strictEqual(res.failed.length, 1);
    assert.ok(fs.readFileSync(path.join(dst, 'documents', '三体.epub')).equals(Buffer.alloc(12345, 1)));
  });

  console.log('体检');
  await t('版本比较、最新版地址', () => {
    assert.ok(hl.cmpVer('0.9.106', '0.9.110') < 0);
    assert.ok(hl.cmpVer('1.0', '0.9.999') > 0);
    assert.strictEqual(hl.cmpVer('v0.9.1', '0.9.1'), 0);
    assert.deepStrictEqual(hl.latestUrls('k49'), ['https://veradroid.wenjin.jp/static/bootstrap-k49.json']);
    assert.strictEqual(hl.latestUrls('pw6')[0], 'https://veradroid.wenjin.jp/static/bootstrap-pw6.json');
  });
  await t('判断：空间少、有升级包、占位残留、可更新、离线', () => {
    const GB = 1 << 30;
    const items = hl.judge({
      space: { free: 200 << 20, total: 8 * GB }, firmware: 'Kindle 5.16.2.1.1 (4182990002)', model: { name: 'PW3', note: '' },
      vd: { version: '0.9.100' }, latest: '0.9.110', rootItems: [{ name: 'update_kindle_5.18.bin', size: 300 }, { name: 'VeraDroid-越狱占位.dat', size: GB }, { name: 'documents', folder: true }],
      sizes: { books: GB, vdprog: GB, vddata: 2 * GB, backups: 2 * GB },
    });
    const by = Object.fromEntries(items.map((i) => [i.id, i]));
    assert.strictEqual(by.space.status, 'warn');
    assert.strictEqual(by.firmware.value, '5.16.2.1.1');
    assert.deepStrictEqual([by.vd.status, by.vd.action], ['warn', 'update']);
    assert.deepStrictEqual([by.bins.status, by.bins.action], ['warn', 'delBins']);
    assert.deepStrictEqual([by.fillers.status, by.fillers.action], ['warn', 'delFillers']);
    assert.strictEqual(by.usage.status, 'warn');   // 备份超过 1 GB
    const other = by.usage.breakdown.find((x) => x.id === 'other');
    assert.strictEqual(other.size, 8 * GB - (200 << 20) - 6 * GB);
    const ok = hl.judge({ space: { free: 3 * GB, total: 8 * GB }, model: null, vd: { version: '1.0' }, latest: '', latestError: true, rootItems: [] });
    const b2 = Object.fromEntries(ok.map((i) => [i.id, i]));
    assert.strictEqual(b2.space.status, 'ok'); assert.strictEqual(b2.model.action, 'pickModel');
    assert.ok(/查不到最新版/.test(b2.vd.text)); assert.strictEqual(b2.bins.status, 'ok'); assert.strictEqual(b2.firmware.status, 'info');
    const cur = hl.judge({ space: null, vd: { version: '0.9.110' }, latest: '0.9.110', rootItems: [] });
    assert.strictEqual(cur.find((i) => i.id === 'vd').status, 'ok');
  });
  await t('在假 Kindle 上体检（离线：查不到最新版不报错）', async () => {
    const r5 = fakeKindle({ installed: true });
    fs.writeFileSync(path.join(r5, 'update_kindle_all_new.bin'), 'x');
    fs.mkdirSync(path.join(r5, 'system', 'veradroid', 'data'), { recursive: true });
    fs.writeFileSync(path.join(r5, 'system', 'veradroid', 'data', 'a'), Buffer.alloc(1000));
    const d = new FsDevice(r5);
    const ki = await kindle.info({ state: 'usb', device: d, serial: '' });
    const r = await ft.healthScan(d, ki, models.MODELS.pw3, async () => { throw new Error('offline'); });
    const by = Object.fromEntries(r.items.map((i) => [i.id, i]));
    assert.strictEqual(by.bins.status, 'warn');
    assert.deepStrictEqual(r.junk.bins.map((b) => b.name), ['update_kindle_all_new.bin']);
    assert.ok(/查不到/.test(by.vd.text));
    assert.strictEqual(by.usage.breakdown.find((x) => x.id === 'vddata').size, 1000);
    assert.ok(by.usage.breakdown.find((x) => x.id === 'books').size >= 12345);
    assert.deepStrictEqual(await ft.removeBins(d, ['update_kindle_all_new.bin', 'documents']), ['update_kindle_all_new.bin']);
  });

  await t('体检：书库入口不见了时一键写回（不覆盖已有入口）', async () => {
    const r6 = fakeKindle({ installed: true });
    fs.mkdirSync(path.join(r6, 'veradroid'), { recursive: true });
    fs.writeFileSync(path.join(r6, 'veradroid', 'VeraDroid-Launch.sh'), '#!/bin/sh\n# Name: VeraDroid\n# Author: x\nexec sh /mnt/base-us/veradroid/boot/veradroid.sh launch\n');
    for (const f of ['VeraDroid.sh', 'VeraDroid 启动.sh']) { try { fs.unlinkSync(path.join(r6, 'documents', f)); } catch (_) { } }
    const d = new FsDevice(r6);
    const ki = await kindle.info({ state: 'usb', device: d, serial: '' });
    let r = await ft.healthScan(d, ki, models.MODELS.pw3, async () => { throw new Error('offline'); });
    let by = Object.fromEntries(r.items.map((i) => [i.id, i]));
    assert.strictEqual(by.launch.action, 'fixLaunch');
    assert.deepStrictEqual(await ft.fixLaunch(d), { written: 'documents/VeraDroid.sh' });
    const s = fs.readFileSync(path.join(r6, 'documents', 'VeraDroid.sh'), 'utf8');
    assert.ok(/^# Name: VeraDroid 启动$/m.test(s) && s.includes("trap '' PIPE") && s.indexOf("trap '' PIPE") > s.indexOf('# Author'));
    r = await ft.healthScan(d, ki, models.MODELS.pw3, async () => { throw new Error('offline'); });
    by = Object.fromEntries(r.items.map((i) => [i.id, i]));
    assert.strictEqual(by.launch.status, 'ok');
    fs.writeFileSync(path.join(r6, 'documents', 'VeraDroid.sh'), 'mine');
    assert.deepStrictEqual(await ft.fixLaunch(d), { already: true });
    assert.strictEqual(fs.readFileSync(path.join(r6, 'documents', 'VeraDroid.sh'), 'utf8'), 'mine');
  });

  console.log('书库工具 / 字体 / 词典 / 应用 / 屏保 / 笔记（假 Kindle）');
  await t('重复书：内容一样 / 同名不同格式；排序；删书连 .sdr', async () => {
    const books = [
      { path: 'documents/三体.epub', name: '三体.epub', size: 100, mtime: 1 }, { path: 'documents/科幻/三体 (1).epub', name: '三体 (1).epub', size: 100, mtime: 2 },
      { path: 'documents/三体.azw3', name: '三体.azw3', size: 300, mtime: 3 }, { path: 'documents/球状闪电.mobi', name: '球状闪电.mobi', size: 100, mtime: 4 },
    ];
    assert.strictEqual(bt.sizeCandidates(books).length, 3);
    const g = bt.findDuplicates(books, { 'documents/三体.epub': 'h1', 'documents/科幻/三体 (1).epub': 'h1', 'documents/球状闪电.mobi': 'h2' });
    assert.strictEqual(g.length, 2);
    assert.strictEqual(g[0].reason, 'same');
    assert.deepStrictEqual(g[0].items.map((i) => [i.path, i.suggest]), [['documents/三体.epub', false], ['documents/科幻/三体 (1).epub', true]]);
    assert.strictEqual(g[1].reason, 'name'); assert.strictEqual(g[1].items.length, 3);
    assert.deepStrictEqual(bt.sortBooks(books, 'size', 'desc').map((b) => b.size), [300, 100, 100, 100]);
    assert.strictEqual(bt.sortBooks(books, 'ext', 'asc')[0].name, '三体.azw3');
    assert.ok(!bt.deletablePath('documents/.vdsync/progress.json')); assert.ok(!bt.deletablePath('documents/x.sh')); assert.ok(!bt.deletablePath('veradroid/a.epub'));
    assert.strictEqual(bt.origName('a.txt', ['a.txt.orig']), 'a.txt.orig-2');
    const r6 = fakeKindle();
    fs.writeFileSync(path.join(r6, 'documents', '三体 (1).epub'), Buffer.alloc(12345, 1));
    fs.mkdirSync(path.join(r6, 'documents', '三体 (1).sdr'));
    const d = new FsDevice(r6);
    const dup = await ft.duplicates(d);
    assert.strictEqual(dup.groups[0].reason, 'same');
    const del = await ft.deleteBooks(d, ['documents/三体 (1).epub', 'documents/VeraDroid-Launch.sh']);
    assert.deepStrictEqual(del.deleted, ['documents/三体 (1).epub']); assert.strictEqual(del.failed.length, 1);
    assert.ok(!fs.existsSync(path.join(r6, 'documents', '三体 (1).sdr')));
    assert.ok(fs.existsSync(path.join(r6, 'documents', '三体.sdr')));
  });
  await t('TXT 修复：留 .orig、写回 UTF-8', async () => {
    const r7 = fakeKindle();
    fs.writeFileSync(path.join(r7, 'documents', '老书.txt'), iconv.encode(SIMP, 'gbk'));
    const d = new FsDevice(r7);
    const c = await ft.txtCheck(d, 'documents/老书.txt');
    assert.strictEqual(c.enc, 'gb18030'); assert.ok(c.needsFix); assert.ok(c.preview.startsWith('第一章'));
    const r = await ft.txtFix(d, 'documents/老书.txt', true);
    assert.ok(r.changed); assert.strictEqual(r.orig, 'documents/老书.txt.orig');
    assert.strictEqual(fs.readFileSync(path.join(r7, 'documents', '老书.txt'), 'utf8'), SIMP);
    assert.ok(fs.readFileSync(path.join(r7, 'documents', '老书.txt.orig')).equals(iconv.encode(SIMP, 'gbk')));
    assert.strictEqual((await ft.txtFix(d, 'documents/老书.txt', true)).changed, false);
    await assert.rejects(() => ft.txtFix(d, 'veradroid/x.txt', false), /只能/);
  });
  await t('字体 / 词典 / 应用排队 / 屏保 增删', async () => {
    const r8 = fakeKindle({ installed: true });
    const d = new FsDevice(r8);
    const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'up-'));
    const font = path.join(tmp, '霞鹜文楷.ttf'); fs.writeFileSync(font, 'ttf');
    await ft.fontAdd(d, font, 'vd'); await ft.fontAdd(d, font, 'kindle');
    let fl = await ft.fontList(d);
    assert.deepStrictEqual(fl.map((f) => f.path).sort(), ['fonts/霞鹜文楷.ttf', 'veradroid/fonts/霞鹜文楷.ttf']);
    await assert.rejects(() => ft.fontAdd(d, path.join(tmp, 'x.txt'), 'vd'), /TTF/);
    assert.deepStrictEqual(await ft.fontDelete(d, ['fonts/霞鹜文楷.ttf', 'documents/三体.epub', 'fonts/../documents/a.ttf']), ['fonts/霞鹜文楷.ttf']);
    fl = await ft.fontList(d); assert.strictEqual(fl.length, 1);

    const dd = mkDict('简明', ['a', 'b']);
    const found = sd.findDicts([{ path: 'jm.ifo', data: dd.ifo }, { path: 'jm.idx', data: dd.idx }, { path: 'jm.dict', data: dd.dict }]);
    const where = await ft.dictInstall(d, found[0]);
    assert.strictEqual(where, 'documents/dict/简明');
    let dl = await ft.dictList(d);
    assert.deepStrictEqual([dl.length, dl[0].bookname, dl[0].wordcount, dl[0].ok, dl[0].folder], [1, '简明', 2, true, 'documents/dict/简明']);
    await assert.rejects(() => ft.dictDelete(d, { folder: 'documents' }), /路径/);
    await ft.dictDelete(d, dl[0]);
    dl = await ft.dictList(d); assert.strictEqual(dl.length, 0);
    assert.ok(fs.existsSync(path.join(r8, 'documents', '三体.epub')));

    const apk = path.join(tmp, 'weread.apk');
    const z = new AdmZip(); z.addFile('AndroidManifest.xml', Buffer.from('x')); z.writeZip(apk);
    await ft.appAdd(d, apk);
    assert.deepStrictEqual((await ft.appList(d)).map((a) => a.name), ['weread.apk']);
    const badApk = path.join(tmp, 'bad.apk'); fs.writeFileSync(badApk, '<html>');
    await assert.rejects(() => ft.appAdd(d, badApk), /坏了/);
    await assert.rejects(() => ft.appAdd(new FsDevice(fakeKindle()), apk), /还没装/);
    assert.deepStrictEqual(await ft.appCancel(d, ['weread.apk', '../x.apk']), ['weread.apk']);
    assert.strictEqual((await ft.appList(d)).length, 0);

    await ft.saverWrite(d, 'saver-1.png', Buffer.from('png'));
    assert.deepStrictEqual((await ft.saverList(d)).map((s) => s.path), ['veradroid/screensaver/saver-1.png']);
    assert.deepStrictEqual(await ft.saverDelete(d, ['saver-1.png', '../model']), ['saver-1.png']);
    // #335：只装了 Mini 写到 veradroid-mini/screensaver；两个都装了两个都写，列表不重复，删除两边都删
    const mini = { mini: { installed: true } }, both = { full: { installed: true }, mini: { installed: true } };
    await ft.saverWrite(d, 'saver-2.png', Buffer.from('png'), mini);
    assert.deepStrictEqual((await ft.saverList(d, mini)).map((s) => s.path), ['veradroid-mini/screensaver/saver-2.png']);
    await ft.saverWrite(d, 'saver-3.png', Buffer.from('png'), both);
    assert.deepStrictEqual((await ft.saverList(d, both)).map((s) => s.name).sort(), ['saver-2.png', 'saver-3.png']);
    assert.deepStrictEqual(await ft.saverDelete(d, ['saver-3.png'], both), ['saver-3.png']);
    assert.deepStrictEqual((await ft.saverList(d, both)).map((s) => s.name), ['saver-2.png']);
    assert.ok(fs.existsSync(path.join(r8, 'veradroid', 'model')));
  });
  await t('笔记导出：Kindle 标注 + VeraDroid 笔记', async () => {
    const r9 = fakeKindle();
    fs.writeFileSync(path.join(r9, 'documents', 'My Clippings.txt'), CLIP);
    const nd = path.join(r9, 'system', 'veradroid', 'data', 'media', '0', 'VeraDroid', 'notes');
    fs.mkdirSync(nd, { recursive: true });
    fs.writeFileSync(path.join(nd, '活着.md'), '# 活着\n');
    const d = new FsDevice(r9);
    const peek = await ft.notesPeek(d);
    assert.deepStrictEqual([peek.books.length, peek.vdNotes], [3, ['活着.md']]);
    const out = fs.mkdtempSync(path.join(os.tmpdir(), 'notes-'));
    const r = await ft.notesExport(d, out);
    assert.deepStrictEqual([r.books, r.vdNotes], [3, 1]);
    assert.ok(fs.readFileSync(path.join(out, 'Kindle标注', '三体.md'), 'utf8').includes('黑暗森林'));
    assert.strictEqual(fs.readFileSync(path.join(out, 'VeraDroid笔记', '活着.md'), 'utf8'), '# 活着\n');
  });

  console.log('macOS 识别与轮询（#548）');
  {
    const { detectMac, forget } = require('../src/core/detect');
    let plugged = true, probes = 0, answer = { ok: true, serial: 'G000TEST', model: 'Kindle' };
    const deps = { usb: async () => (plugged ? [{ vid: 6473, serial: 'G000TEST' }] : []), probe: async () => { probes++; return answer; } };
    const poll = () => detectMac([], deps);
    await t('认出来以后轮询不再打开设备', async () => {
      forget(); probes = 0;
      for (let i = 0; i < 20; i++) assert.strictEqual((await poll()).state, 'mtp');
      assert.strictEqual(probes, 1);
    });
    await t('USB 上短暂消失一次（重新枚举）不重新识别；连续两次才算拔掉，再插上重新识别', async () => {
      for (let i = 0; i < 5; i++) { plugged = false; assert.strictEqual((await poll()).state, 'mtp'); plugged = true; assert.strictEqual((await poll()).state, 'mtp'); }
      assert.strictEqual(probes, 1);
      plugged = false; await poll(); assert.strictEqual((await poll()).state, 'none');
      plugged = true; assert.strictEqual((await poll()).state, 'mtp'); assert.strictEqual(probes, 2);
    });
    await t('打不开时 10 秒内只试一次，中间消失一下也不提前重试', async () => {
      forget(); probes = 0; answer = { ok: false, error: 'busy' };
      for (let i = 0; i < 5; i++) { plugged = true; assert.strictEqual((await poll()).state, 'busy'); plugged = false; assert.strictEqual((await poll()).state, 'busy'); }
      assert.strictEqual(probes, 1); forget();
    });
  }

  console.log('macOS MTP（vdmtp）');
  if (process.platform === 'darwin') {
    await t('没插设备时 vdmtp 正常报 nodevice（不崩溃）', async () => {
      const r = await MacMtpDevice.probe();
      assert.strictEqual(r.ok, false);
      assert.ok(['nodevice', 'busy', 'connect'].includes(r.error), JSON.stringify(r));
    });
  }

  console.log('Wi-Fi（本地模拟的传书服务）');
  const srv = await fakeTransfer();
  await t('探测：没登录时认出是 VeraDroid', async () => {
    const r = await wifi.probe('127.0.0.1');
    assert.ok(r && r.needLogin);
  });
  await t('错 PIN / 对 PIN 登录、状态、截屏、诊断、重启', async () => {
    const s = new wifi.Session('127.0.0.1');
    await assert.rejects(() => s.login('0000'), /PIN 不对/);
    const st = await s.login('1234');
    assert.strictEqual(st.name, 'pw6');
    assert.ok(s.token);
    const png = await s.screenshot();
    assert.strictEqual(png.slice(1, 4).toString(), 'PNG');
    const d = await s.diagUpload();
    assert.deepStrictEqual(d, { ok: true, id: 'D-42' });
    const r = await s.restart();
    assert.ok(r.ok);
    assert.strictEqual(srv.restarted, 1);
  });
  await t('无线装 APK：multipart 上传到 /api/upload', async () => {
    const s = new wifi.Session('127.0.0.1');
    await s.login('1234');
    const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'apk-'));
    const apk = path.join(tmp, '微信读书.apk'); fs.writeFileSync(apk, Buffer.alloc(300000, 7));
    let prog = 0;
    const r = await s.uploadApk(apk, (a) => { prog = a; });
    assert.strictEqual(prog, 300000);
    assert.deepStrictEqual([r.ok, r.state], [true, 'installing']);
    assert.strictEqual(srv.uploaded.name, '微信读书.apk');
    assert.strictEqual(srv.uploaded.size, 300000);
  });
  await t('Windows 传文件：超时是整数（大小不是 100 的倍数时以前直接报错）', async () => {
    const cp = require('child_process');
    const orig = cp.execFile; const seen = [];
    cp.execFile = (file, args, opts, cb) => { seen.push(opts.timeout); assert.ok(Number.isInteger(opts.timeout), 'timeout=' + opts.timeout); setImmediate(() => cb(null, '{"ok":true}')); return { kill() { } }; };
    const key = require.resolve('../src/core/device');
    const saved = require.cache[key]; delete require.cache[key];
    try {
      const { WinMtpDevice } = require('../src/core/device');
      const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'put-'));
      const f = path.join(tmp, 'a.bin'); fs.writeFileSync(f, Buffer.alloc(13565, 1));
      await new WinMtpDevice({ name: 'Kindle' }).putFile(f, 'documents', 'a.bin');
      assert.strictEqual(seen.length, 1);
    } finally { cp.execFile = orig; require.cache[key] = saved; }
  });
  srv.close();

  console.log('界面 ↔ 主进程');
  await t('界面调用的每个通道都在 preload 白名单里、主进程都有处理（漏了界面只会显示 bad channel）', async () => {
    const src = (f) => fs.readFileSync(path.join(__dirname, '..', 'src', f), 'utf8');
    const CH = JSON.parse(src('preload.js').match(/const CH = (\[[\s\S]*?\]);/)[1].replace(/'/g, '"'));
    const handled = [...src('main.js').matchAll(/^handle\('([^']+)'/gm)].map((m) => m[1]);
    const calls = [...new Set([...(src('ui/app.js') + src('ui/tools.js')).matchAll(/call\('([^']+)'/g)].map((m) => m[1]))];
    assert.deepStrictEqual(calls.filter((c) => !CH.includes(c)), [], 'not in preload');
    assert.deepStrictEqual(calls.filter((c) => !handled.includes(c)), [], 'no handler');
    assert.deepStrictEqual(CH.filter((c) => !handled.includes(c)), [], 'preload channel without handler');
  });
  console.log(`\n${pass} 项通过，${fail} 项失败`);
  process.exit(fail ? 1 : 0);
})();

// 照 Transfer.java 的行为写的最小模拟：PIN 1234，cookie vdt，POST 要 X-VD-Token
function fakeTransfer() {
  return new Promise((resolve) => {
    const SESSION = 'sess123', TOKEN = 'tok456';
    let diagAt = 0;
    const s = http.createServer((req, res) => {
      const json = (code, o, extra) => { res.writeHead(code, Object.assign({ 'Content-Type': 'application/json; charset=utf-8' }, extra || {})); res.end(JSON.stringify(o)); };
      let body = '';
      req.on('data', (c) => { body += c.toString('latin1'); });
      req.on('end', () => {
        if (req.method === 'POST' && req.url === '/login') {
          const pin = body.replace(/^pin=/, '');
          if (pin === '1234') return json(200, { ok: true }, { 'Set-Cookie': 'vdt=' + SESSION + '; Path=/; HttpOnly; SameSite=Strict' });
          return json(401, { ok: false, msg: 'PIN 不对' });
        }
        if (!(req.headers.cookie || '').includes('vdt=' + SESSION)) return json(401, { ok: false, login: true });
        if (req.method === 'POST' && req.headers['x-vd-token'] !== TOKEN) return json(403, { ok: false, csrf: true });
        if (req.url === '/api/state') return json(200, { ok: true, name: 'pw6', free: 123456789, books: '/data/media/0/Books', token: TOKEN, home: '2.0.102', locked: false });
        if (req.url.startsWith('/api/screenshot')) { res.writeHead(200, { 'Content-Type': 'image/png' }); return res.end(Buffer.from('\x89PNG\r\n\x1a\nfake', 'binary')); }
        if (req.url === '/api/diag/upload') { diagAt = Date.now(); return json(200, { ok: true, since: diagAt }); }
        if (req.url === '/api/diag/result') return json(200, { ok: true, time: diagAt, r_ok: '1', r_id: 'D-42' });
        if (req.url === '/api/upload?to=books') {
          const raw = Buffer.from(body, 'latin1');
          const b = (req.headers['content-type'] || '').match(/boundary=(.+)$/);
          if (!b) return json(200, { ok: false, msg: '需要 multipart 上传' });
          const headEnd = raw.indexOf('\r\n\r\n');
          const fn = raw.subarray(0, headEnd).toString('utf8').match(/filename="([^"]+)"/);
          const end = raw.lastIndexOf('\r\n--' + b[1] + '--');
          s.uploaded = { name: fn && fn[1], size: end - headEnd - 4 };
          return json(200, { ok: true, results: [{ ok: true, name: fn && fn[1], task: 't1', state: 'installing', msg: '正在安装' }] });
        }
        if (req.url === '/api/sys/restart') { s.restarted = (s.restarted || 0) + 1; return json(200, { ok: true }); }
        json(404, { ok: false });
      });
    });
    s.listen(8080, '127.0.0.1', () => resolve(s));
  });
}
