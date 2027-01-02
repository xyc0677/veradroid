'use strict';
/* global vd */
const $ = (id) => document.getElementById(id);
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
let DEV = { state: 'none' };
let MODELS = null;
let PAGE = 'home';
let variantSel = null;
let installDone = null;
let installing = false;
let wifiState = null;
const PAGES = {};   // 0.3 新页面（ui/tools.js 里登记）：页面 id → 渲染函数

function fmtSize(n) {
  if (n == null || isNaN(n)) return '未知';
  if (n >= 1 << 30) return (n / (1 << 30)).toFixed(2) + ' GB';
  if (n >= 1 << 20) return (n / (1 << 20)).toFixed(1) + ' MB';
  if (n >= 1024) return Math.round(n / 1024) + ' KB';
  return n + ' B';
}
function fmtTime(ts) { return ts ? new Date(ts).toLocaleString('zh-CN', { hour12: false }) : ''; }
async function call(ch, ...a) {
  const r = await vd.call(ch, ...a);
  if (!r.ok) { const e = new Error(r.msg); e.login = r.login; throw e; }
  return r.data;
}
function toast(msg, err) {
  const t = $('toast'); t.textContent = msg; t.className = 'toast on' + (err ? ' err' : '');
  clearTimeout(toast.t); toast.t = setTimeout(() => { t.className = 'toast'; }, err ? 6000 : 3000);
}
function modal(title, html, buttons) {
  return new Promise((resolve) => {
    $('mTitle').textContent = title; $('mBody').innerHTML = html; $('mBtns').innerHTML = '';
    for (const [label, val, cls] of buttons) {
      const b = document.createElement('button'); b.className = 'btn ' + (cls || ''); b.textContent = label;
      b.onclick = () => { $('modal').className = 'modal'; resolve(val); };
      $('mBtns').appendChild(b);
    }
    $('modal').className = 'modal on';
  });
}
const confirmBox = (title, html, okText, danger) => modal(title, html, [['取消', false, 'ghost'], [okText || '确定', true, danger ? 'red' : '']]);
const connected = () => DEV.state === 'usb' || DEV.state === 'mtp';

// 简单的 Kindle 外形（不同家族画得略有不同）
function kindleSvg(kind, w) {
  w = w || 64;
  const h = Math.round(w * 1.4);
  if (/^oa/.test(kind)) {
    return `<svg width="${w}" height="${h}" viewBox="0 0 64 90"><rect x="2" y="4" width="60" height="82" rx="6" fill="#2b2b27"/><rect x="2" y="4" width="16" height="82" rx="6" fill="#3d3d38"/><rect x="20" y="10" width="37" height="70" rx="2" fill="#eceae2"/></svg>`;
  }
  if (/^ks/.test(kind)) {
    return `<svg width="${w}" height="${h}" viewBox="0 0 64 90"><rect x="1" y="1" width="62" height="88" rx="5" fill="#9a9a94"/><rect x="10" y="5" width="50" height="80" rx="2" fill="#eceae2"/><rect x="3" y="20" width="4" height="40" rx="2" fill="#7a7a74"/></svg>`;
  }
  if (kind === 'cs' || kind === 'ksc') {
    return `<svg width="${w}" height="${h}" viewBox="0 0 64 90"><rect x="4" y="2" width="56" height="86" rx="6" fill="#2b2b27"/><rect x="9" y="8" width="46" height="66" rx="2" fill="#f3e9d6"/><circle cx="20" cy="22" r="4" fill="#e8a0a0"/><circle cx="32" cy="22" r="4" fill="#9ec7e8"/><circle cx="44" cy="22" r="4" fill="#b6dca0"/></svg>`;
  }
  return `<svg width="${w}" height="${h}" viewBox="0 0 64 90"><rect x="4" y="2" width="56" height="86" rx="6" fill="#2b2b27"/><rect x="9" y="8" width="46" height="66" rx="2" fill="#eceae2"/><rect x="14" y="16" width="30" height="3" fill="#bbb"/><rect x="14" y="24" width="36" height="3" fill="#bbb"/><rect x="14" y="32" width="33" height="3" fill="#bbb"/></svg>`;
}
const CABLE_SVG = `<svg width="170" height="150" viewBox="0 0 170 150"><rect x="8" y="10" width="78" height="112" rx="8" fill="#2b2b27"/><rect x="15" y="18" width="64" height="88" rx="2" fill="#eceae2"/>
<path d="M47 122 C47 145, 110 145, 120 110" stroke="#888" stroke-width="5" fill="none"/><rect x="104" y="40" width="60" height="70" rx="6" fill="#d7d3c6"/><rect x="112" y="50" width="44" height="40" rx="2" fill="#fff"/><rect x="114" y="104" width="12" height="10" fill="#888"/></svg>`;

// ------------------------------------------------------------------ 导航
document.querySelectorAll('#nav a').forEach((a) => { a.onclick = () => go(a.dataset.page); });
function go(page) {
  PAGE = page;
  document.querySelectorAll('#nav a').forEach((a) => a.classList.toggle('on', a.dataset.page === page));
  document.querySelectorAll('.page').forEach((p) => p.classList.toggle('on', p.id === 'page-' + page));
  render();
}
document.addEventListener('click', (e) => {
  const u = e.target.closest('[data-url]');
  if (u) { e.preventDefault(); call('open:url', u.dataset.url).catch((er) => toast(er.message, true)); }
  const g = e.target.closest('[data-go]');
  if (g) go(g.dataset.go);
});
// 整个窗口都不接受“拖进来就打开文件”，只有传书区域处理
window.addEventListener('dragover', (e) => e.preventDefault());
window.addEventListener('drop', (e) => e.preventDefault());

function render(sideOnly) {
  const s = $('sideStatus');
  if (connected()) { s.className = 'side-status ok'; s.textContent = '已连接（' + DEV.mode + '）' + (model() ? '：' + model().name : ''); }
  else { s.className = 'side-status'; s.textContent = DEV.state === 'busy' ? 'Kindle 打不开' : '未连接 Kindle'; }
  if (sideOnly) return;
  if (PAGE === 'home') renderHome();
  if (PAGE === 'install') renderInstall();
  if (PAGE === 'jb') renderJb();
  if (PAGE === 'books') renderBooks();
  if (PAGE === 'progress') renderProgress();
  if (PAGE === 'wifi') renderWifi();
  if (PAGES[PAGE]) PAGES[PAGE]();
}
const model = () => DEV.info && DEV.info.model;

function notConnectedHtml(what) {
  if (DEV.state === 'busy' || DEV.state === 'error') {
    return `<div class="card warn"><h2>发现了 Kindle，但是打不开</h2><p>${esc(DEV.msg || '')}</p><div class="btns"><button class="btn ghost" id="btnRetry">重试</button></div></div>`;
  }
  return `<div class="card"><div class="hero">${CABLE_SVG}<div><h2>请用数据线把 Kindle 连到这台电脑</h2>
  <ol class="steps"><li>用能传数据的 USB 线连接 Kindle 和电脑。</li><li>解锁 Kindle 屏幕（老机型会显示“USB 驱动器模式”，这是正常的）。</li>
  <li>等几秒，这里会自动认出来${what ? '，然后就能' + what : ''}。</li></ol>
  <p class="muted"><span class="spin"></span>正在等待 Kindle…</p>
  ${DEV.platform === 'darwin' ? '<p class="muted">Mac 用户：新款 Kindle（PW5 及以后）不会出现在“访达”里，这是正常的，本工具可以直接读写。请先关掉 Android File Transfer、OpenMTP 等程序。</p>' : ''}
  </div></div></div>`;
}
// 正在读 Kindle：显示读了多久，久了给提示和重试
function readingHtml() {
  const sec = DEV.readingSince ? Math.max(0, Math.round((Date.now() - DEV.readingSince) / 1000)) : 0;
  return `<div class="card"><p><span class="spin"></span>已连接 Kindle（${esc(DEV.mode)}），正在读取信息…<span class="muted" id="readSec">${sec ? sec + ' 秒' : ''}</span></p>
    <div id="readSlow" style="display:${sec >= 15 ? '' : 'none'}"><p class="muted">读得比较慢。Windows 上请先关掉打开着 Kindle 的资源管理器窗口；书很多时第一次要多等一会儿。最多等一分多钟，读不出来会告诉你原因。</p>
    <div class="btns"><button class="btn ghost" id="btnRetry">重新连接</button></div></div></div>`;
}
setInterval(() => {
  const e = document.getElementById('readSec');
  if (!e || !DEV.readingSince) return;
  const sec = Math.round((Date.now() - DEV.readingSince) / 1000);
  e.textContent = sec + ' 秒';
  const slow = document.getElementById('readSlow'); if (slow && sec >= 15) slow.style.display = '';
}, 1000);
function bindRetry() { const b = $('btnRetry'); if (b) b.onclick = async () => { b.disabled = true; DEV = await call('device:refresh'); render(); }; }

// ------------------------------------------------------------------ 首页
function renderHome() {
  const body = $('homeBody');
  if (!connected()) { body.innerHTML = notConnectedHtml('安装 VeraDroid、传书'); bindRetry(); return; }
  const i = DEV.info;
  if (!i) { body.innerHTML = readingHtml(); bindRetry(); return; }
  const m = i.model;
  const sp = i.space;
  const used = sp && sp.total ? Math.round(100 * (sp.total - sp.free) / sp.total) : 0;
  const vdLine = i.partial ? '读不到' : i.full ? `<span class="tag ok">已安装</span> ${esc(i.full.version || '')}` : '<span class="tag">没装</span>';
  const miniLine = i.partial ? '读不到' : i.mini ? '<span class="tag ok">已安装</span>' : '<span class="tag">没装</span>';
  let html = `<div class="card ok"><div class="hero">${kindleSvg(m ? m.id : '', 80)}<div style="flex:1">
    <h2>${m ? esc(m.name) : '认不出是哪款 Kindle'} ${m && m.note ? '<span class="tag warn">' + esc(m.note) + '</span>' : ''}</h2>
    <dl class="kv">
      <dt>机型</dt><dd>${m ? esc(m.name) : '未知'} <a id="changeModel">${m ? '不对？点这里改' : '请在下面点选'}</a></dd>
      <dt>连接方式</dt><dd>${esc(DEV.mode)}${DEV.label ? '（' + esc(DEV.label) + '）' : ''}</dd>
      ${i.firmware ? `<dt>固件</dt><dd>${esc(i.firmware)}</dd>` : ''}
      <dt>剩余空间</dt><dd>${sp ? fmtSize(sp.free) + ' / 共 ' + fmtSize(sp.total) + `<div class="bar"><span style="width:${used}%"></span></div>` : '读不到（不影响使用）'}</dd>
      <dt>VeraDroid</dt><dd>${vdLine}</dd>
      <dt>Mini 极简版</dt><dd>${miniLine}</dd>
    </dl></div></div>
    ${homeCta(i)}</div>`;
  if (i.partial) html = `<div class="card warn"><h2>Kindle 里的文件没读出来</h2><p>${esc(DEV.msg || '')}${m ? '机型已按序列号认出是 <b>' + esc(m.name) + '</b>。' : ''}</p>
    <ul class="steps"><li>Windows：先关掉打开着 Kindle 的“此电脑 / 资源管理器”窗口，再拔掉数据线重新插上。</li><li>换一个 USB 口或换一根线（有的线只能充电）。</li><li>Kindle 正在后台同步 / 建索引时会很慢，等它屏幕安静下来再试。</li></ul>
    <div class="btns"><button class="btn" id="btnRetry">重试</button></div></div>` + html;
  if (!m || homeBody.showPicker) html += pickerHtml(m);
  body.innerHTML = html;
  $('changeModel').onclick = () => { homeBody.showPicker = true; renderHome(); };
  bindPicker();
  bindRetry();
}
const homeBody = {};

// 首页的主按钮：装了 VeraDroid → 更新；看得出已越狱 → 安装；看不出 → 先越狱（也能直接去安装）
function homeCta(i) {
  if (i.partial) return `<div class="next"><b>下一步：先让工具读到 Kindle 里的文件</b><span>读不到文件就不知道装没装、有没有越狱。点上面的“重试”；确定已经越狱了，也可以直接去安装。</span></div>
    <div class="btns"><button class="btn big ghost" data-go="install">已经越狱了，直接安装</button></div>`;
  const jb = i.jb || {};
  if (i.full || i.mini) {
    return `<div class="btns"><button class="btn big" data-go="install">更新 VeraDroid</button><button class="btn big ghost" data-go="books">传书</button><button class="btn big ghost" data-go="health">体检</button></div>`;
  }
  if (jb.jailbroken) {
    return `<div class="next"><b>下一步：第一次安装 VeraDroid</b><span>这台 Kindle 还没装 VeraDroid，看起来已经越狱（发现 ${esc(jb.signs.slice(0, 2).map((x) => x.name).join('、'))}）。</span></div>
    <div class="btns"><button class="btn big" data-go="install">安装 VeraDroid</button><button class="btn big ghost" data-go="jb">其实还没越狱？一键越狱</button><button class="btn big ghost" data-go="health">体检</button></div>`;
  }
  return `<div class="next"><b>下一步：先越狱，再安装 VeraDroid</b><span>这台 Kindle 还没装 VeraDroid，USB 里也看不出越狱的痕迹。没越狱的话先用“一键越狱”向导；已经越狱过的直接点“安装”。</span></div>
    <div class="btns"><button class="btn big" data-go="jb">一键越狱</button><button class="btn big ghost" data-go="install">已经越狱了，直接安装</button><button class="btn big ghost" data-go="health">体检</button></div>`;
}

function pickerHtml(cur) {
  if (!MODELS) return '<div class="card"><span class="spin"></span>加载机型列表…</div>';
  const items = MODELS.list.map((m) => `<div class="pick ${cur && cur.id === m.id ? 'on' : ''}" data-model="${m.id}">${kindleSvg(m.id, 48)}<div>${esc(m.name)}</div><small>${esc(MODELS.families[m.family].name.split('（')[0])}</small></div>`).join('');
  return `<div class="card"><h2>点选你的 Kindle</h2><p class="muted">不知道是哪款？在 Kindle 上打开“设置 → 设备选项 → 设备信息”看型号；或者看 Kindle 背面 / 包装盒。</p><div class="picker">${items}</div></div>`;
}
function bindPicker() {
  document.querySelectorAll('[data-model]').forEach((el) => {
    el.onclick = async () => {
      DEV = await call('device:pickModel', el.dataset.model);
      homeBody.showPicker = false; variantSel = null;
      toast('已选：' + model().name);
      render();
    };
  });
}

// ------------------------------------------------------------------ 安装
let planCache = {};
async function renderInstall() {
  const body = $('installBody');
  if (installDone) {
    if (body.dataset.done === '1' && $('btnAgain')) return;   // 推出后设备状态变了，不要把说明页刷掉
    body.innerHTML = installDoneHtml(installDone); body.dataset.done = '1';
    $('btnAgain').onclick = () => { installDone = null; body.dataset.done = ''; renderInstall(); };
    const ej = $('btnEject');
    if (ej) ej.onclick = async () => {
      ej.disabled = true;
      try { await call('device:eject'); ej.remove(); $('ejectSt').className = 'status ok'; $('ejectSt').textContent = '已推出，现在可以拔掉数据线了。'; }
      catch (e) { ej.disabled = false; $('ejectSt').className = 'status err'; $('ejectSt').textContent = e.message; }
    };
    return;
  }
  if (installing) return;
  if (!connected()) { body.innerHTML = notConnectedHtml('一键安装'); bindRetry(); return; }
  if (!DEV.info) { body.innerHTML = '<div class="card"><span class="spin"></span>正在读取 Kindle 信息…</div>'; return; }
  const m = model();
  if (!m) { body.innerHTML = '<div class="card warn"><h2>先告诉我你的 Kindle 是哪款</h2><p>认不出机型，请点选（不同机型要装的东西不一样）。</p></div>' + pickerHtml(null); bindPicker(); return; }
  const rec = m.family === 'legacy' ? 'mini' : 'full';
  if (!variantSel) variantSel = rec;
  const i = DEV.info;
  const key = m.family;
  body.innerHTML = `<div class="card"><div class="row">${kindleSvg(m.id, 40)}<div><b>${esc(m.name)}</b> <span class="muted">${esc(MODELS ? MODELS.families[m.family].name : '')}</span><br><a data-go="home">机型不对？</a></div></div></div>
  <div class="variants">
    <div class="variant ${variantSel === 'full' ? 'on' : ''}" data-v="full"><h3>完整版 ${rec === 'full' ? '<span class="tag rec">推荐</span>' : ''}</h3>
      <p>完整的安卓 7.1：能装各种阅读 App、自带阅读器、传书、网页管理。</p>
      <p>已装：${i.full ? '<b>' + esc(i.full.version || '是') + '</b>' : '没装'}　最新：<b id="lv-full">…</b></p></div>
    <div class="variant ${variantSel === 'mini' ? 'on' : ''}" data-v="mini"><h3>Mini 极简版 ${rec === 'mini' ? '<span class="tag rec">推荐</span>' : ''}</h3>
      <p>只跑微信读书，占内存最少，适合老款 / 小内存 Kindle。可以和完整版共存。</p>
      <p>已装：${i.mini ? '<b>是</b>' : '没装'}　最新：<b id="lv-mini">…</b></p></div>
  </div>
  <div class="card" style="margin-top:16px"><h2>装之前确认一下</h2>
    <ul class="steps"><li>Kindle <b>已经越狱</b>（没越狱请先用 <a data-go="jb">一键越狱向导</a>，或看 <a data-url="https://veradroid.wenjin.jp/guide/docs/jailbreak">官网越狱指南</a>）。</li>
    <li>电量 30% 以上；安装时 Kindle 要能连 <b>Wi-Fi</b>。</li>
    <li>剩余空间：${i.space ? fmtSize(i.space.free) : '未知'}（完整版要 1 GB 以上，老机型和 Mini 要 1.5 GB 以上）。</li></ul>
    <div class="btns"><button class="btn big" id="btnInstall">一键${(variantSel === 'full' ? i.full : i.mini) ? '更新' : '安装'}到 Kindle</button></div>
    <div id="instStatus" class="status"></div><div class="bar" id="instBar" style="display:none;max-width:100%"><span style="width:0"></span></div>
  </div>
  <div class="card" style="margin-top:16px"><h2>其他操作（${variantSel === 'full' ? '完整版' : 'Mini'}）</h2>
    <p class="muted">KUAL 菜单里能检查更新、回到上一版、上传诊断日志、停止和卸载，不用每次插电脑。</p>
    <div class="btns"><button class="btn" id="btnKual">装 / 更新 KUAL 菜单插件</button>
    ${(variantSel === 'full' ? i.full : i.mini) ? '<button class="btn ghost" id="btnUninst">卸载…</button>' : ''}</div>
    <div id="otherStatus" class="status"></div>
  </div>`;
  document.querySelectorAll('.variant').forEach((v) => { v.onclick = () => { variantSel = v.dataset.v; renderInstall(); }; });
  $('btnInstall').onclick = doInstall;
  $('btnKual').onclick = doKual;
  if ($('btnUninst')) $('btnUninst').onclick = doUninstall;
  for (const v of ['full', 'mini']) {
    const ck = key + v;
    if (planCache[ck] != null) { $('lv-' + v).textContent = planCache[ck] || '查不到'; continue; }
    call('install:plan', v).then((p) => { planCache[ck] = p.latest || ''; const el = $('lv-' + v); if (el) el.textContent = p.latest || '查不到（电脑没联网？）'; })
      .catch(() => { const el = $('lv-' + v); if (el) el.textContent = '查不到'; });
  }
}
async function doInstall() {
  const st = $('instStatus'), bar = $('instBar');
  installing = true;
  $('btnInstall').disabled = true;
  bar.style.display = 'block';
  st.className = 'status'; st.innerHTML = '<span class="spin"></span>准备…';
  try {
    const r = await call('install:run', variantSel);
    installDone = r;
    installing = false;
    renderInstall();
  } catch (e) {
    installing = false;
    st.className = 'status err'; st.textContent = '没装成：' + e.message;
    bar.style.display = 'none';
    $('btnInstall').disabled = false;
  }
}
async function doKual() {
  const st = $('otherStatus'), b = $('btnKual');
  b.disabled = true; st.className = 'status'; st.innerHTML = '<span class="spin"></span>准备…';
  kualing = true;
  try {
    const r = await call('kual:install', variantSel);
    st.className = 'status ok';
    st.textContent = '已装好（' + r.plugins.join('、') + '）。拔线后打开 KUAL 就能看到；菜单没变的话在 KUAL 里点一次刷新。';
  } catch (e) { st.className = 'status err'; st.textContent = '没装成：' + e.message; }
  kualing = false; b.disabled = false;
}
async function doUninstall() {
  const full = variantSel === 'full';
  const ok = await confirmBox('卸载' + (full ? '完整版' : ' Mini') + '？',
    '会在 Kindle 的书库里放一个卸载入口。<b>拔线后在书库里点它</b>，按屏幕提示 10 秒后、2 分钟内<b>再点一次</b>才会真正卸载。<br>'
    + (full ? 'Android 里的书和账号会留在 veradroid/backup，重新安装时放回去；Kindle 自己的书不动。'
      : 'Kindle 自己的书不动；Mini 里微信读书的下载和登录会一起删。想保留的话改用 KUAL 里 Mini 管理器的“卸载（书和账号会保留）”。'),
    '放入卸载入口', true);
  if (!ok) return;
  const st = $('otherStatus');
  st.className = 'status'; st.innerHTML = '<span class="spin"></span>正在写入…';
  try {
    const r = await call('uninstall:prepare', variantSel);
    st.className = 'status ok';
    st.innerHTML = '已放好。拔线后到书库找<b>「' + esc(r.tapName) + '」</b>，点一次看说明，<b>10 秒后、2 分钟内再点一次</b>开始卸载。不想卸了：不点它就行，或在电脑上删掉 documents/' + esc(r.script) + '。';
  } catch (e) { st.className = 'status err'; st.textContent = '没放成：' + e.message; }
}
let kualing = false;
vd.on('install:step', (s) => {
  const ost = $('otherStatus');
  if (ost && kualing) { ost.innerHTML = '<span class="spin"></span>' + esc(s.t) + ' ' + (s.pct || 0) + '%'; return; }
  const st = $('instStatus'), bar = $('instBar');
  if (st && installing) { st.innerHTML = '<span class="spin"></span>' + esc(s.t); bar.firstChild.style.width = (s.pct || 0) + '%'; }
});
function installDoneHtml(r) {
  const eject = DEV.state !== 'usb' ? '新款 Kindle 不用推出'
    : (DEV.platform === 'darwin' ? '点下面的“帮我推出 Kindle”（或在“访达”侧栏点 Kindle 旁边的推出按钮）' : '点下面的“帮我推出 Kindle”（或任务栏右下角“安全删除硬件”）');
  return `<div class="card ok"><h2>文件已经放好了，接下来在 Kindle 上点一下</h2>
  <div class="done-steps"><div class="kbook">${esc(r.tapName)}</div>
  <ol class="steps" style="flex:1">
    <li>${eject}，然后<b>拔掉数据线</b>。</li>
    <li>让 Kindle <b>连上 Wi-Fi</b>（安装时要从官网下载系统）。</li>
    <li>回到 Kindle 书库，找到左边这本“书”：<b>「${esc(r.tapName)}」</b>，点它。${r.twoTap ? '<br><b>老机型要点两次：</b>第一次只显示提示，<b>等 10 秒后、2 分钟内再点一次</b>才会开始安装。' : ''}</li>
    <li>等大约 <b>${esc(r.minutes)} 分钟</b>，看到 VeraDroid 桌面就装好了。中途不要关机、不要拔电。</li>
  </ol></div>
  <p class="muted">书库里找不到它？拔线后等十几秒再看；还是没有，说明书库不显示 .sh 脚本，请看 <a data-url="https://veradroid.wenjin.jp/install">官网安装页</a> 的 KUAL 方式。出问题可以插回数据线，到“遇到问题”里收集日志。</p>
  <div class="btns">${DEV.state === 'usb' ? '<button class="btn" id="btnEject">帮我推出 Kindle</button>' : ''}<button class="btn ghost" id="btnAgain">返回</button></div><div id="ejectSt" class="status"></div></div>`;
}

// ------------------------------------------------------------------ 传书
let booksCache = null, booksLoading = false, uploading = false;
async function renderBooks(force) {
  const body = $('booksBody');
  if (!connected()) { body.innerHTML = notConnectedHtml('传书'); bindRetry(); booksCache = null; return; }
  if (!body.querySelector('#drop')) {
    body.innerHTML = `<div class="drop" id="drop"><b>把书拖到这里</b>支持 epub、mobi、azw3、pdf、txt 等，可以一次拖很多本。<div class="btns" style="justify-content:center"><button class="btn" id="btnPick">选择文件…</button></div><div id="upStatus" class="status"></div></div>
    <div class="card" style="margin-top:16px"><div class="row" style="justify-content:space-between"><h2 style="margin:0">Kindle 上的书（documents）</h2><button class="btn sm ghost" id="btnReload">刷新</button></div><div id="bookList"></div></div>`;
    const drop = $('drop');
    drop.ondragover = (e) => { e.preventDefault(); drop.classList.add('over'); };
    drop.ondragleave = () => drop.classList.remove('over');
    drop.ondrop = (e) => {
      e.preventDefault(); drop.classList.remove('over');
      const paths = Array.from(e.dataTransfer.files).map((f) => vd.filePath(f)).filter(Boolean);
      if (paths.length) upload(paths);
    };
    $('btnPick').onclick = async () => { const p = await call('books:pick'); if (p.length) upload(p); };
    $('btnReload').onclick = () => renderBooks(true);
    force = true;
  }
  if (force || !booksCache) loadBooks();
  else drawBooks();
}
async function loadBooks() {
  if (booksLoading) return;
  booksLoading = true;
  const l = $('bookList'); if (l) l.innerHTML = '<p class="muted"><span class="spin"></span>正在读取…（MTP 模式书多的话要等一会儿）</p>';
  try { booksCache = await call('books:list'); } catch (e) { if ($('bookList')) $('bookList').innerHTML = '<p class="status err">' + esc(e.message) + '</p>'; booksLoading = false; return; }
  booksLoading = false;
  drawBooks();
}
function drawBooks() {
  const l = $('bookList'); if (!l || !booksCache) return;
  if (!booksCache.length) { l.innerHTML = '<p class="muted">documents 里还没有书。</p>'; return; }
  l.innerHTML = `<p class="muted">共 ${booksCache.length} 项</p><table><tr><th>名字</th><th style="width:90px">大小</th><th style="width:150px">时间</th><th style="width:60px"></th></tr>` +
    booksCache.map((b, i) => `<tr><td class="name">${b.folder ? '[文件夹] ' : ''}${esc(b.name)}</td><td>${b.folder ? '' : fmtSize(b.size)}</td><td>${b.mtime ? fmtTime(b.mtime * 1000) : ''}</td><td><button class="btn sm red" data-del="${i}">删除</button></td></tr>`).join('') + '</table>';
  l.querySelectorAll('[data-del]').forEach((b) => {
    b.onclick = async () => {
      const book = booksCache[+b.dataset.del];
      if (!(await confirmBox('删除这本书？', '<p><b>' + esc(book.name) + '</b></p><p class="muted">从 Kindle 上删除，删了就没了（电脑上的原文件不受影响）。</p>', '删除', true))) return;
      try { await call('books:delete', book.name); toast('已删除'); loadBooks(); } catch (e) { toast(e.message, true); }
    };
  });
}
async function upload(paths) {
  if (uploading) return toast('上一批还没传完', true);
  uploading = true;
  const st = $('upStatus'); st.className = 'status'; st.innerHTML = '<span class="spin"></span>开始传…';
  try {
    const r = await call('books:add', paths);
    st.className = 'status ' + (r.failed.length ? 'err' : 'ok');
    st.innerHTML = (r.done.length ? '已传 ' + r.done.length + ' 本。' : '') + (r.failed.length ? '<br>没传成：' + r.failed.map(esc).join('<br>') : '') +
      (r.done.length ? '<br><span class="muted">拔线后 Kindle 书库会出现这些书；VeraDroid 的书库也会自动扫描到。</span>' : '');
    loadBooks();
  } catch (e) { st.className = 'status err'; st.textContent = e.message; }
  uploading = false;
}
vd.on('books:progress', (p) => {
  const st = $('upStatus'); if (!st || !uploading) return;
  const pct = p.t ? Math.round(100 * p.s / p.t) : 0;
  st.innerHTML = `<span class="spin"></span>正在传第 ${p.i + 1}/${p.n} 本：${esc(p.name)}（${pct}%）`;
});

// ------------------------------------------------------------------ 阅读进度
let progCache = null;
async function renderProgress(force) {
  const body = $('progressBody');
  if (!connected()) { body.innerHTML = notConnectedHtml('查看阅读进度'); bindRetry(); progCache = null; return; }
  if (!force && progCache !== null) return drawProgress();
  body.innerHTML = '<div class="card"><span class="spin"></span>正在读取 Kindle 上的阅读进度…</div>';
  try { progCache = await call('progress:read'); } catch (e) { body.innerHTML = '<div class="card err">' + esc(e.message) + '</div>'; return; }
  drawProgress();
}
function drawProgress() {
  const body = $('progressBody');
  const p = progCache;
  if (!p || !p.books.length) {
    body.innerHTML = `<div class="card"><h2>还没有阅读进度</h2><p>用 VeraDroid 自带的阅读器读过书以后，Kindle 会把进度写到 <code>documents/.vdsync/progress.json</code>，这里就能看到每本书读到哪了。</p>
    <p class="muted">需要较新版本的 VeraDroid（带“阅读进度同步”的版本）。</p><div class="btns"><button class="btn ghost" id="btnProgReload">刷新</button><button class="btn ghost" id="btnRestore">从备份恢复到 Kindle…</button></div></div>`;
  } else {
    body.innerHTML = `<div class="card"><div class="row" style="justify-content:space-between"><div><b>${p.books.length}</b> 本书 <span class="muted">${esc(p.device)} · 更新于 ${fmtTime(p.updated)}</span></div>
      <div class="row"><button class="btn sm ghost" id="btnProgReload">刷新</button></div></div>
      <div class="btns"><button class="btn" id="btnCsv">导出成表格（Excel 能打开）</button><button class="btn ghost" id="btnBackup">备份进度</button><button class="btn ghost" id="btnRestore">从备份恢复到 Kindle…</button></div></div>
      <div class="card"><table><tr><th>书</th><th style="width:150px">读到</th><th>位置</th><th style="width:150px">时间</th></tr>` +
      p.books.map((b) => {
        const pct = b.percent == null ? null : Math.max(0, Math.min(100, b.percent * 100));
        return `<tr><td class="name"><b>${esc(b.title || b.name)}</b>${b.title && b.name && b.title !== b.name ? '<br><span class="muted">' + esc(b.name) + '</span>' : ''}</td>
        <td>${pct == null ? '—' : `<div class="pct"><div class="bar"><span style="width:${pct}%"></span></div>${pct.toFixed(1)}%</div>`}</td>
        <td>${esc(b.chapterTitle)}${b.snippet ? '<br><span class="muted">“' + esc(b.snippet.slice(0, 40)) + '…”</span>' : ''}</td><td>${fmtTime(b.ts)}</td></tr>`;
      }).join('') + '</table></div>';
    $('btnCsv').onclick = () => exportProg('csv');
    $('btnBackup').onclick = () => exportProg('json');
  }
  $('btnProgReload').onclick = () => renderProgress(true);
  $('btnRestore').onclick = async () => {
    if (!(await confirmBox('把备份的进度恢复到 Kindle？', '<p>选一个之前“备份进度”存下的文件。Kindle 上用 VeraDroid 阅读器打开对应的书时，会跳到备份里的位置（只在备份比 Kindle 上的进度新时才跳）。</p>', '选择文件'))) return;
    try { const n = await call('progress:restore'); if (n) toast('已写入 ' + n + ' 本书的进度'); } catch (e) { toast(e.message, true); }
  };
}
async function exportProg(kind) {
  try { const p = await call('progress:export', kind); if (p) { toast('已保存'); call('open:path', p); } } catch (e) { toast(e.message, true); }
}

// ------------------------------------------------------------------ 无线
let scanning = false, foundList = [];
function renderWifi() {
  const body = $('wifiBody');
  if (wifiState) return drawWifiConnected();
  body.innerHTML = `<div class="card"><h2>第 1 步：在 Kindle 上打开“手机管理网页”</h2>
    <p>在 Kindle 的 VeraDroid 里打开 <b>设置</b>，找到 <b>「手机管理网页」</b>，打开开关（也可以点“从手机管理 VeraDroid”全屏显示）。屏幕上会显示一个地址（像 <code>http://192.168.1.23:8080</code>）和 <b>4 位 PIN</b>。电脑和 Kindle 要连同一个 Wi-Fi。</p>
    <p class="muted">注意：插着数据线时 Kindle 的 Wi-Fi 可能不通，无线管理请先拔线。这个服务 30 分钟没人用会自动关，关了再打开一次就行（PIN 会变）。</p></div>
  <div class="card"><h2>第 2 步：找到 Kindle</h2>
    <div class="row"><button class="btn" id="btnScan">自动查找</button><span id="scanSt" class="muted"></span></div>
    <div class="found" id="found"></div>
    <p class="muted" style="margin-top:14px">找不到？直接输入 Kindle 屏幕上显示的 IP：</p>
    <div class="row"><input type="text" id="ip" placeholder="例如 192.168.1.23"> <input type="text" id="pin" placeholder="4 位 PIN" maxlength="4" style="width:110px"> <button class="btn" id="btnLogin">连接</button></div>
    <div id="loginSt" class="status"></div></div>`;
  drawFound();
  $('btnScan').onclick = doScan;
  $('btnLogin').onclick = doLogin;
  $('pin').onkeydown = (e) => { if (e.key === 'Enter') doLogin(); };
  if (scanning) $('scanSt').innerHTML = '<span class="spin"></span>正在查找…';
}
function drawFound() {
  const f = $('found'); if (!f) return;
  f.innerHTML = foundList.map((d) => `<button class="btn ghost" data-ip="${esc(d.ip)}">${esc(d.ip)}${d.name ? ' · ' + esc(d.name) : ''}</button>`).join('');
  f.querySelectorAll('[data-ip]').forEach((b) => { b.onclick = () => { $('ip').value = b.dataset.ip; $('pin').focus(); }; });
}
async function doScan() {
  if (scanning) return;
  scanning = true; foundList = []; drawFound();
  const st = $('scanSt'); st.innerHTML = '<span class="spin"></span>正在查找局域网里的 Kindle…';
  try {
    const r = await call('wifi:scan');
    foundList = r.found;
    const s2 = $('scanSt');
    if (s2) s2.textContent = r.found.length ? '找到 ' + r.found.length + ' 台，点一下再输入 PIN' : '没找到（查了 ' + r.subnets.join('、') + '）。确认 Kindle 上“手机管理网页”开着，或者手动输入 IP。';
    if (r.found.length === 1 && $('ip')) { $('ip').value = r.found[0].ip; $('pin').focus(); }
  } catch (e) { toast(e.message, true); }
  scanning = false; drawFound();
}
vd.on('wifi:found', (f) => { if (!foundList.find((x) => x.ip === f.ip)) foundList.push(f); drawFound(); });
vd.on('wifi:scanProgress', (p) => { const st = $('scanSt'); if (st && scanning) st.innerHTML = `<span class="spin"></span>正在查找…（${Math.round(100 * p.d / p.t)}%）`; });
async function doLogin() {
  const st = $('loginSt'); st.className = 'status'; st.innerHTML = '<span class="spin"></span>正在连接…';
  try {
    wifiState = await call('wifi:login', $('ip').value, $('pin').value);
    renderWifi();
  } catch (e) { st.className = 'status err'; st.textContent = e.message; }
}
function drawWifiConnected() {
  const s = wifiState.state || {};
  $('wifiBody').innerHTML = `<div class="card ok"><div class="row" style="justify-content:space-between"><div><h2 style="margin:0">已连接 ${esc(wifiState.ip)}</h2>
    <span class="muted">${esc(s.name || '')} · 桌面 ${esc(s.home || '')} · 剩余空间 ${fmtSize(s.free)}${s.locked ? ' · <b>已锁屏</b>' : ''}</span></div><button class="btn sm ghost" id="btnLogout">断开</button></div>
    <div class="btns"><button class="btn big" id="btnWeb">打开完整管理网页</button></div></div>
  <div class="card"><h2>常用</h2><div class="btns">
    <button class="btn big ghost" id="btnShot">截屏</button>
    <button class="btn big ghost" id="btnDiag">上传诊断日志</button>
    <button class="btn big ghost" id="btnRestart">重启 VeraDroid</button></div>
    <div id="wifiSt" class="status"></div><div id="shotBox"></div></div>`;
  $('btnLogout').onclick = () => { wifiState = null; renderWifi(); };
  $('btnWeb').onclick = () => wcall('wifi:open');
  $('btnShot').onclick = async () => {
    const st = $('wifiSt'); st.className = 'status'; st.innerHTML = '<span class="spin"></span>正在截屏…';
    const r = await wcall('wifi:screenshot');
    if (r) { st.className = 'status ok'; st.textContent = '已保存到桌面：' + r.path; $('shotBox').innerHTML = `<img class="shot" src="${r.dataUrl}">`; }
    else st.textContent = '';
  };
  $('btnDiag').onclick = async () => {
    if (!(await confirmBox('上传诊断日志？', '<p>Kindle 会把 VeraDroid 的日志和系统状态上传到 VeraDroid 服务器（不含你的书和账号密码），给维护者排查问题用。</p>', '上传'))) return;
    const st = $('wifiSt'); st.className = 'status'; st.innerHTML = '<span class="spin"></span>正在收集并上传，要一两分钟…';
    const r = await wcall('wifi:diag');
    if (!r) { st.textContent = ''; return; }
    if (r.ok) { st.className = 'status ok'; st.innerHTML = '已上传。编号：<b>' + esc(r.id) + '</b>（把这个编号告诉维护者）'; }
    else { st.className = 'status err'; st.textContent = '上传失败：' + r.msg; }
  };
  $('btnRestart').onclick = async () => {
    if (!(await confirmBox('重启 VeraDroid？', '<p>Kindle 上的 VeraDroid 会关掉再重新打开（大约半分钟），正在用的 App 会被关掉。重启后要在 Kindle 上重新打开“手机管理网页”才能再连。</p>', '重启', true))) return;
    if (await wcall('wifi:restart')) { toast('已发送重启命令'); wifiState = null; renderWifi(); }
  };
}
async function wcall(ch) {
  try { return await call(ch); }
  catch (e) { toast(e.message, true); if (e.login) { wifiState = null; renderWifi(); } return null; }
}

// ------------------------------------------------------------------ 日志
$('btnLogs').onclick = async () => {
  const st = $('logsStatus');
  if (!connected()) { st.className = 'status err'; st.textContent = '请先用数据线连上 Kindle（看“我的 Kindle”页）。'; return; }
  $('btnLogs').disabled = true;
  st.className = 'status'; st.innerHTML = '<span class="spin"></span>正在收集…';
  try {
    const r = await call('logs:collect');
    st.className = 'status ok';
    st.innerHTML = `已打包 ${r.count} 个文件（${fmtSize(r.total)}），放在桌面：<br><code>${esc(r.path)}</code>` + (r.count === 0 ? '<br>Kindle 上没找到 VeraDroid 的日志（可能还没装过），说明文件里有设备信息，也可以发给维护者。' : '');
  } catch (e) { st.className = 'status err'; st.textContent = '收集失败：' + e.message; }
  $('btnLogs').disabled = false;
};
vd.on('logs:step', (t) => { const st = $('logsStatus'); if (st && $('btnLogs').disabled) st.innerHTML = '<span class="spin"></span>' + esc(t); });

// ------------------------------------------------------------------ 一键越狱向导
// 步骤：start（识别机型 / 固件 / 是否已越狱）→ method（选方法）→ prep（自动准备）→ device（在 Kindle 上操作）→ wait（等重启插回）→ check → after（删占位，接着安装）
let JB = { step: 'start', scan: null, loading: false, fwInput: '', method: null, busy: false, prep: null, check: null, sawGone: false, answer: null, err: '' };
const GUIDE_JB = 'https://veradroid.wenjin.jp/guide/docs/jailbreak';
const AUTO_TEXT = { full: '自动准备，你只要在 Kindle 上点开一本书', partial: '半自动：电脑做准备，另一本书要在 Kindle 浏览器里下载', guide: '不能自动，照教程手动做' };

function jbReset() { JB = { step: 'start', scan: null, loading: false, fwInput: '', method: null, busy: false, prep: null, check: null, sawGone: false, answer: null, err: '' }; }
function jbGo(step) { JB.step = step; JB.err = ''; renderJb(); document.querySelector('main').scrollTop = 0; }
function jbHelp() { return `<p class="muted" style="margin-top:14px">遇到问题看教程：<a data-url="${GUIDE_JB}">VeraDroid 官网越狱指南</a>　·　<a data-url="https://kindlemodding.org/jailbreaking/">kindlemodding.org（越狱工具的官方站，英文）</a></p>`; }
function jbBar(n) {
  const names = ['识别', '选方法', '自动准备', '在 Kindle 上操作', '检查', '收尾'];
  return `<div class="jbsteps">${names.map((t, i) => `<span class="${i < n ? 'done' : i === n ? 'on' : ''}">${i + 1}. ${t}</span>`).join('')}</div>`;
}
function jbOnDevice() {
  if (JB.step === 'wait' && !connected()) JB.sawGone = true;
}

async function jbLoad(fw) {
  if (JB.loading) return;
  JB.loading = true;
  try { JB.scan = await call('jb:scan', fw == null ? JB.fwInput : fw); JB.err = ''; }
  catch (e) { JB.err = e.message; }
  JB.loading = false;
  if (PAGE === 'jb') renderJb();
}

function renderJb() {
  const body = $('jbBody');
  if (JB.busy) return;   // 正在写 Kindle：不要重画
  if (JB.step === 'wait') return jbWait(body);
  if (JB.step === 'device' && JB.scan && DEV.state === 'none') return jbDevice(body);
  if (!connected()) { body.innerHTML = notConnectedHtml('开始越狱向导') + jbHelp(); bindRetry(); JB.scan = null; return; }
  if (!DEV.info) { body.innerHTML = '<div class="card"><span class="spin"></span>正在读取 Kindle 信息…</div>'; return; }
  if (JB.step === 'check' || JB.step === 'after') return JB.step === 'check' ? jbCheck(body) : jbAfter(body);
  if (JB.scan && model() && (!JB.scan.model || JB.scan.model.id !== model().id)) JB.scan = null;   // 刚改了机型：重新算
  if (!JB.scan) {
    if (JB.err) {
      body.innerHTML = `<div class="card err"><p>读取 Kindle 出错：${esc(JB.err)}</p><div class="btns"><button class="btn ghost" id="jbRetryScan">重试</button></div></div>` + jbHelp();
      $('jbRetryScan').onclick = () => { JB.err = ''; renderJb(); };
      return;
    }
    body.innerHTML = `<div class="card"><span class="spin"></span>正在查看 Kindle 的固件和存储…</div>`;
    jbLoad();
    return;
  }
  if (JB.step === 'start') return jbStart(body);
  if (JB.step === 'method') return jbMethod(body);
  if (JB.step === 'prep') return jbPrep(body);
  if (JB.step === 'device') return jbDevice(body);
}

// ---- 1. 识别
function jbStart(body) {
  const s = JB.scan, m = model(), i = DEV.info;
  if (!m) {
    body.innerHTML = jbBar(0) + '<div class="card warn"><h2>先告诉我你的 Kindle 是哪款</h2><p>认不出机型。不同机型能用的越狱方法不一样，请点选。</p></div>' + pickerHtml(null);
    bindPicker(); return;
  }
  let html = jbBar(0);
  if (s.state.veradroid || i.full || i.mini) {
    html += `<div class="card ok"><h2>这台 Kindle 已经装了 VeraDroid</h2><p>装得上 VeraDroid 说明已经越狱了，不用再越狱。</p><div class="btns"><button class="btn big" data-go="install">去安装 / 更新</button></div></div>`;
  } else if (s.state.jailbroken) {
    html += `<div class="card ok"><h2>看起来已经越狱了</h2><p>在 Kindle 里发现了越狱留下的东西：</p><ul>${s.state.signs.slice(0, 6).map((x) => `<li><code>${esc((x.where === 'documents' ? 'documents/' : '') + x.name)}</code>（${esc(x.why)}）</li>`).join('')}</ul>
      <p>可以直接第一次安装 VeraDroid。如果你确定还没越狱，也可以继续下面的向导。</p><div class="btns"><button class="btn big" data-go="install">直接安装 VeraDroid</button></div></div>`;
  }
  const fw = s.fwUsed;
  html += `<div class="card"><h2>你的 Kindle</h2><dl class="kv">
    <dt>机型</dt><dd>${esc(m.name)} <a data-go="home">不对？去首页改</a></dd>
    <dt>固件</dt><dd>${fw ? '<b>' + esc(fw) + '</b>' + (s.fwFromDevice && fw === s.firmware ? ' <span class="muted">（从 Kindle 里的 system/version.txt 读到）</span>' : ' <span class="muted">（你填的）</span>') : '<span class="tag warn">读不到，请在下面填</span>'}</dd>
    <dt>剩余空间</dt><dd>${s.free != null ? fmtSize(s.free) : '读不到'}</dd></dl>
    <p style="margin-top:14px"><b>${fw ? '固件不对？改一下：' : '请填固件版本：'}</b></p>
    <div class="row"><input type="text" id="jbFw" placeholder="例如 5.18.1 或 5.19.6" value="${esc(JB.fwInput || fw || '')}" style="width:220px"><button class="btn" id="jbFwOk">${fw ? '更新' : '确定'}</button></div>
    <p class="muted">在哪看：Kindle 主页右上角 <b>⋮</b> → <b>设置</b> → <b>设备选项</b> → <b>设备信息</b>，“固件版本”那一行（例如 Kindle 5.18.1）。要填全，比如 5.20.2.0.1。</p>
    <div id="jbFwSt" class="status"></div>
    <div class="btns"><button class="btn big" id="jbNext" ${fw ? '' : 'disabled'}>开始一键越狱</button></div></div>` + jbHelp();
  body.innerHTML = html;
  const apply = () => {
    const v = $('jbFw').value.trim();
    call('jb:recommend', v).then((r) => {
      if (!r.fw) { $('jbFwSt').className = 'status err'; $('jbFwSt').textContent = '看不懂这个版本号，请照着设备信息里的写，例如 5.18.1'; return; }
      JB.fwInput = r.fw; JB.scan.fwUsed = r.fw; JB.scan.rec = r.rec; jbStart(body);
    });
  };
  $('jbFwOk').onclick = apply;
  $('jbFw').onkeydown = (e) => { if (e.key === 'Enter') apply(); };
  $('jbNext').onclick = () => {
    const r = JB.scan.rec || {};
    if (r.kind === 'auto' && r.primary) { JB.method = r.primary; jbLoad().then(() => jbGo('prep')); return; }   // 推荐的方法能自动准备：直接进准备
    JB.method = null; jbGo('method');
  };
}

// ---- 2. 选方法
function jbMethod(body) {
  const s = JB.scan, r = s.rec, M = s.methods;
  let html = jbBar(1);
  if (r.kind === 'none' || r.kind === 'needFw' || r.kind === 'needModel') {
    body.innerHTML = html + `<div class="card warn"><h2>暂时没有能用的越狱方法</h2><p>${esc(r.reason)}</p><div class="btns"><button class="btn ghost" id="jbBack">返回</button><button class="btn ghost" data-url="${GUIDE_JB}">看官网越狱指南</button></div></div>` + jbHelp();
    $('jbBack').onclick = () => jbGo('start');
    return;
  }
  if (!JB.method) JB.method = r.primary;
  const card = (id, rec) => {
    const mt = M[id];
    return `<div class="variant ${JB.method === id ? 'on' : ''}" data-jbm="${id}"><h3>${esc(mt.name)} ${rec ? '<span class="tag rec">推荐</span>' : ''}</h3>
      <p>适用固件 ${esc(mt.lo === '0' ? '' : mt.lo + ' – ')}${esc(mt.hi)}</p><p><b>${esc(id === 'vera' ? '自动准备（两本书都替你放好），你在 Kindle 上调一次字体、再点开书' : AUTO_TEXT[mt.auto])}</b></p>${mt.desc ? '<p>' + esc(mt.desc) + '</p>' : ''}</div>`;
  };
  html += `<div class="card"><p>按 <b>${esc(model().name)}</b> + 固件 <b>${esc(r.fw)}</b>，能用的方法：</p>${r.limited ? '<p class="status err">注意：SpiderCat 对这个机型只是“有限支持”，可能不成功。</p>' : ''}</div>
    <div class="variants">${r.options.map((id, k) => card(id, k === 0)).join('')}</div>`;
  const others = ['spidercat', 'vera'].filter((id) => !r.options.includes(id));
  if (others.length) html += `<details style="margin-top:12px"><summary>我想用别的方法（按你的固件可能不适用）</summary><div class="variants" style="margin-top:8px">${others.map((id) => card(id, false)).join('')}</div></details>`;
  const mt = M[JB.method];
  html += `<div class="card" style="margin-top:16px">`;
  if (mt.auto === 'guide') {
    html += `<h2>${esc(mt.name)}：请照教程手动做</h2><p>${esc(mt.desc || '')}</p><p>这个方法需要的步骤本工具没法替你做。做完越狱以后，回到这里点“我已经越狱了”，接着安装 VeraDroid。</p>
      <div class="btns"><button class="btn" data-url="${GUIDE_JB}">官网越狱指南（中文）</button><button class="btn ghost" data-url="${esc(mt.page)}">${esc(mt.name)} 原版教程（英文）</button><button class="btn ghost" data-go="install">我已经越狱了，去安装</button></div>`;
  } else {
    const outOfRange = !r.options.includes(JB.method);
    html += `<h2>用 ${esc(mt.name)}</h2>${outOfRange ? '<p class="status err">按你填的固件，这个方法可能不适用。确定固件填对了再继续。</p>' : ''}
      <p>接下来电脑会：检查根目录的系统更新包、把空间填到只剩约 70 MB、从官方网站下载越狱用的书放进 Kindle。每一步写入前都会先问你。</p>
      <div class="btns"><button class="btn ghost" id="jbBack">上一步</button><button class="btn big" id="jbNext">下一步：准备 Kindle</button></div>`;
  }
  html += '</div>' + jbHelp();
  body.innerHTML = html;
  document.querySelectorAll('[data-jbm]').forEach((el) => { el.onclick = () => { JB.method = el.dataset.jbm; jbMethod(body); }; });
  if ($('jbBack')) $('jbBack').onclick = () => jbGo('start');
  if ($('jbNext')) $('jbNext').onclick = () => { jbLoad().then(() => jbGo('prep')); };
}

// ---- 3. 自动准备
function jbBooks() {
  const s = JB.scan;
  if (JB.method === 'vera') return [s.books.fontcal].concat(s.rec && s.rec.vera ? [s.rec.vera] : []);
  const mt = s.methods[JB.method];
  return mt && mt.book ? [s.books[mt.book]] : [];
}
function jbPlanText(p, free) {
  if (p.action === 'fill') return `现在剩 <b>${fmtSize(free)}</b>。要写入约 <b>${fmtSize(p.bytes)}</b> 的占位文件（${p.parts.length} 个，放在根目录，名字是 <code>VeraDroid-越狱占位….dat</code>），写完剩约 <b>70 MB</b>。`;
  if (p.action === 'skip') return `现在剩 <b>${fmtSize(free)}</b>，已经在 50–90 MB 之间，不用填。`;
  if (p.action === 'low') return `现在只剩 <b>${fmtSize(free)}</b>，<b>不到 50 MB</b>，越狱时空间太少也会失败。请先在“传书”页删掉几本书，让剩余空间在 60–80 MB，然后点“重新检查”。`;
  return '读不到剩余空间，没法自动填充。请自己确认 Kindle 剩余空间在 50–90 MB 之间（设置 → 设备选项 → 设备信息 里能看到）。';
}
function jbPrep(body) {
  const s = JB.scan, mt = s.methods[JB.method], book = s.books[mt.book];
  const p = s.plan;
  const bins = s.bins;
  let html = jbBar(2) + `<div class="card"><h2>准备 Kindle（${esc(mt.name)}）</h2><ol class="steps">
    <li><b>根目录的系统更新包：</b>${bins.length ? '发现 ' + bins.length + ' 个，会删掉：<br>' + bins.map((b) => `<code>${esc(b.name)}</code>${b.folder ? '（文件夹）' : ' ' + fmtSize(b.size)}`).join('<br>') : '没有，很好。'}</li>
    <li><b>剩余空间：</b>${jbPlanText(p, s.free)}<br><span class="muted">为什么要填满：越狱要求剩余空间只有 50–90 MB；同时让 Kindle 没地方下载系统更新，防止越狱前被自动升级。越狱成功后会帮你删掉占位文件。</span></li>
    <li><b>越狱用的书：</b>从官方地址下载 ${jbBooks().map((b) => '<code>' + esc(b.name) + '</code>').join(' 和 ')} 放进 <code>documents</code><br><span class="muted">来源：${jbBooks().map((b) => esc(b.url)).join('、')}（本工具不自带越狱文件，每次都从这里现下载）</span>${JB.method === 'vera' && s.rec.vera && !s.rec.vera.exact ? '<br><span class="muted" style="color:#b45309">官方没有为固件 ' + esc(s.fwUsed) + ' 单独做书，用最接近的 ' + esc(s.rec.vera.fw) + '，官方说不保证成功。</span>' : ''}</li>
  </ol>
  <div class="btns"><button class="btn ghost" id="jbBack">换个方法</button><button class="btn ghost" id="jbRescan">重新检查</button><button class="btn big" id="jbStart" ${p.action === 'low' ? 'disabled' : ''}>开始准备</button><button class="btn red" id="jbCancel" style="display:none">取消</button></div>
  <div id="jbSt" class="status"></div><div class="bar" id="jbBarP" style="display:none;max-width:100%"><span style="width:0"></span></div></div>`;
  if (s.state.fillers.length) html += `<div class="card warn"><p>根目录里已经有上次留下的占位文件（${s.state.fillers.length} 个，共 ${fmtSize(s.state.fillers.reduce((a, b) => a + b.size, 0))}），剩余空间已经算上了它们。</p><div class="btns"><button class="btn sm ghost" id="jbDelFill">删掉这些占位文件</button></div></div>`;
  body.innerHTML = html + jbHelp();
  $('jbBack').onclick = () => jbGo('method');
  $('jbRescan').onclick = () => { JB.scan = null; renderJb(); };
  if ($('jbDelFill')) $('jbDelFill').onclick = async () => {
    if (!(await confirmBox('删除占位文件？', '<p>删掉根目录里的 <code>VeraDroid-越狱占位*.dat</code>，空间会恢复。</p>', '删除', true))) return;
    try { await call('jb:removeFillers'); toast('已删除'); JB.scan = null; renderJb(); } catch (e) { toast(e.message, true); }
  };
  $('jbStart').onclick = async () => {
    const lines = [];
    if (bins.length) lines.push('<li>删除根目录里的 ' + bins.map((b) => '<code>' + esc(b.name) + '</code>').join('、') + '</li>');
    if (p.action === 'fill') lines.push(`<li>写入约 <b>${fmtSize(p.bytes)}</b> 的占位文件，写完剩约 70 MB（大约每 GB 要 1 分钟左右，中途可以取消）</li>`);
    lines.push(`<li>下载 ${jbBooks().map((b) => '<code>' + esc(b.name) + '</code>').join(' 和 ')}（kindlemodding.org）放进 <code>documents</code></li>`);
    if (!(await confirmBox('确认写入 Kindle？', '<p>会对 Kindle 做这些事：</p><ul>' + lines.join('') + '</ul><p class="muted">不会动你的书。</p>', '开始'))) return;
    jbRunPrep(body, bins.map((b) => b.name), p.action === 'fill');
  };
}
async function jbRunPrep(body, bins, doFill) {
  JB.busy = true;
  const st = $('jbSt'), bar = $('jbBarP');
  ['jbStart', 'jbBack', 'jbRescan'].forEach((id) => { if ($(id)) $(id).disabled = true; });
  $('jbCancel').style.display = '';
  $('jbCancel').onclick = () => { call('jb:cancel'); st.innerHTML = '<span class="spin"></span>正在取消（MTP 要等当前这一块写完）…'; };
  bar.style.display = 'block'; st.className = 'status'; st.innerHTML = '<span class="spin"></span>开始…';
  try {
    JB.prep = await call('jb:prepare', { method: JB.method, bins, fill: doFill, model: JB.scan.model && JB.scan.model.id, fw: JB.scan.fwUsed });
    JB.busy = false;
    toast('准备好了');
    jbGo('device');
  } catch (e) {
    JB.busy = false;
    st.className = 'status err';
    st.textContent = /取消/.test(e.message) ? '已取消。已经写进去的占位文件还在根目录，可以点“重新检查”后删掉，或者再点“开始准备”继续。' : '没做完：' + e.message;
    bar.style.display = 'none';
    $('jbCancel').style.display = 'none';
    ['jbStart', 'jbBack', 'jbRescan'].forEach((id) => { if ($(id)) $(id).disabled = false; });
  }
}
vd.on('jb:step', (s) => {
  const st = $('jbSt'), bar = $('jbBarP');
  if (st && JB.busy) { st.innerHTML = '<span class="spin"></span>' + esc(s.t); if (bar && bar.firstChild) bar.firstChild.style.width = (s.pct || 0) + '%'; }
});

// ---- 4. 在 Kindle 上操作
function jbDeviceSteps(method) {
  const unplug = DEV.state === 'usb' ? '先点下面的“帮我推出 Kindle”，再<b>拔掉数据线</b>。' : '<b>拔掉数据线</b>。';
  const wifi = '在 Kindle 上<b>打开 Wi-Fi 并连上网络</b>（关掉飞行模式）。整个过程都要保持联网。';
  if (method === 'spidercat') {
    return [unplug, wifi,
      '回到书库，打开刚放进去的书 <b>「spidercat」</b>（封面可能是空白的，正常）。',
      '页面可能空白几秒，然后文字会从上往下滚动。中途弹出 “application error”（应用程序错误）之类的提示，<b>不用管</b>。',
      '最后屏幕显示 <b>“Restarting Kindle”</b>，Kindle 会自己重启。',
      '重启完、回到书库后，<b>把数据线插回电脑</b>，这里会自动检查。'];
  }
  const fw = JB.scan.fwUsed;
  return [unplug, wifi,
    '在书库里打开 <b>「Font Calibration」</b>（fontcal）这本书。点屏幕上方调出菜单 → <b>Aa</b>：字体选 <b>Bookerly</b>，粗细（Bold）选 <b>0</b>，字号调到<b>最大</b>，行距（Spacing）选 <b>2</b>（没有这个选项就在“版式”里选<b>中等</b>）。',
    '还在 Aa 里，切到<b>主题</b> → <b>保存当前设置</b>（存成一个新主题）。',
    `回到书库，打开 <b>Véra</b> 这本书（文件名 <code>${esc((JB.scan.rec.vera || {}).name || '')}</code>，适用 ${esc((model() || JB.scan.model || {}).name || 'Kindle')} 固件 ${esc(fw)}）。几秒后左上角出现文字，然后显示 “RESTARTING GUI”，界面自己重新启动。`,
    '界面重启完、回到书库后，<b>把数据线插回电脑</b>，这里会自动检查。'];
}
function jbDevice(body) {
  const mt = JB.scan.methods[JB.method];
  const pr = JB.prep || {};
  body.innerHTML = jbBar(3) + `<div class="card ok"><h2>电脑这边准备好了，接下来在 Kindle 上操作</h2>
    <p class="muted">${pr.books && pr.books.length ? '已放进 documents：' + pr.books.map((b) => '<code>' + esc(b.name) + '</code>').join('、') + '（来自 kindlemodding.org）。' : ''}${pr.free != null ? '现在剩余空间：' + fmtSize(pr.free) + '。' : ''}${pr.removed && pr.removed.length ? '已删除：' + pr.removed.map(esc).join('、') + '。' : ''}</p>
    <ol class="steps">${jbDeviceSteps(mt.id).map((t) => '<li>' + t + '</li>').join('')}</ol>
    <p class="muted">根目录里的 <code>VeraDroid-越狱占位.dat</code> 是我们放的占位文件：它让 Kindle 没地方下载系统更新，防止越狱前被自动升级。越狱成功后这里会帮你删掉，<b>在那之前别删</b>。</p>
    ${mt.id === 'spidercat' ? '<p class="muted">如果书里最后一行显示 <b>abort:no-firm</b>，说明机型或固件对不上，回到这里换方法。打开书后什么都没发生：确认 Wi-Fi 连着，再打开一次。</p>' : '<p class="muted">Véra 的原版教程（英文）：<a data-url="https://kindlemodding.org/jailbreaking/Vera/">kindlemodding.org/jailbreaking/Vera</a></p>'}
    <div class="btns">${DEV.state === 'usb' ? '<button class="btn" id="jbEject">帮我推出 Kindle</button>' : ''}<button class="btn big" id="jbWait">我去 Kindle 上操作了，等它重启</button><button class="btn ghost" id="jbBack">返回准备</button></div><div id="jbEjSt" class="status"></div></div>` + jbHelp();
  $('jbBack').onclick = () => jbGo('prep');
  $('jbWait').onclick = () => { JB.sawGone = !connected(); jbGo('wait'); };
  const ej = $('jbEject');
  if (ej) ej.onclick = async () => {
    ej.disabled = true;
    try { await call('device:eject'); ej.remove(); $('jbEjSt').className = 'status ok'; $('jbEjSt').textContent = '已推出，现在可以拔线了。'; JB.sawGone = true; JB.step = 'wait'; }
    catch (e) { ej.disabled = false; $('jbEjSt').className = 'status err'; $('jbEjSt').textContent = e.message; }
  };
}

// ---- 5. 等重启、检查
function jbWait(body) {
  const back = connected() && DEV.info;
  if (back && JB.sawGone) { JB.sawGone = false; return jbDoCheck(); }
  body.innerHTML = jbBar(4) + `<div class="card"><h2><span class="spin"></span>等 Kindle 重启回来…</h2>
    <ol class="steps"><li>照上一页的步骤在 Kindle 上操作。</li><li>Kindle 重启完、回到书库后，把数据线插回电脑（新款 Kindle 要解锁屏幕）。</li><li>插上后这里会自动检查。</li></ol>
    <p class="muted">${connected() ? '现在 Kindle 还连着电脑。操作前请先拔线；如果你一直没拔线，等 Kindle 重启完点下面的按钮。' : '现在 Kindle 没连着电脑。'}</p>
    <div class="btns"><button class="btn" id="jbChk" ${connected() ? '' : 'disabled'}>Kindle 已经连回来了，检查</button><button class="btn ghost" id="jbBack">返回上一步</button></div></div>` + jbHelp();
  $('jbChk').onclick = () => jbDoCheck();
  $('jbBack').onclick = () => { JB.step = 'device'; renderJb(); };
}
async function jbDoCheck() {
  JB.step = 'check'; JB.check = null; JB.answer = null;
  $('jbBody').innerHTML = jbBar(4) + '<div class="card"><span class="spin"></span>正在检查越狱结果…</div>';
  try { JB.check = await call('jb:check'); }
  catch (e) { JB.check = { verdict: 'unknown', signs: [], fresh: [], newRoot: [], bins: [], fillers: [], err: e.message }; }
  if (JB.check.verdict === 'yes') JB.step = 'after';   // 看得出成功：直接收尾，不用再点
  renderJb();
}
function jbCheck(body) {
  const c = JB.check;
  if (!c) { body.innerHTML = jbBar(4) + '<div class="card"><span class="spin"></span>正在检查…</div>'; return; }
  let html = jbBar(4);
  if (c.verdict === 'yes') {
    html += `<div class="card ok"><h2>看起来越狱成功了</h2><p>重启后 Kindle 里多了越狱留下的东西：</p><ul>${c.fresh.map((x) => `<li><code>${esc((x.where === 'documents' ? 'documents/' : '') + x.name)}</code>（${esc(x.why)}）</li>`).join('')}</ul><div class="btns"><button class="btn big" id="jbOk">下一步</button></div></div>`;
  } else {
    html += `<div class="card"><h2>从电脑这边看不出来是否成功</h2>
      <p class="muted">新的越狱方法不一定会在 USB 存储里留下文件，所以要问你一下。${c.err ? '（读取出错：' + esc(c.err) + '）' : ''}${c.newRoot.length ? '重启后根目录多了：' + c.newRoot.map(esc).join('、') + '。' : ''}${c.signs.length ? '发现的越狱痕迹：' + c.signs.map((x) => esc(x.name)).join('、') + '。' : ''}</p>
      <p><b>${JB.method === 'vera' ? '打开 Véra 书以后，Kindle 的界面有没有自己重新启动？' : 'Kindle 屏幕上有没有出现过 “Restarting Kindle”，然后自己重启了？'}</b></p>
      <div class="btns"><button class="btn big" id="jbYes">有</button><button class="btn big ghost" id="jbNo">没有</button></div></div>`;
    if (JB.answer === 'no') {
      html += `<div class="card warn"><h2>没成功，可以这样排查</h2><ul>
        <li>Wi-Fi 要一直开着、能上网（打开书之前就要连上）。</li>
        <li>剩余空间要在 50–90 MB 之间（现在：${c.free != null ? fmtSize(c.free) : '读不到'}）。</li>
        <li>根目录不能有 .bin 更新包（现在：${c.bins.length ? c.bins.map((b) => esc(b.name)).join('、') : '没有'}）。</li>
        ${JB.method === 'spidercat' ? '<li>书里最后一行是 <b>abort:no-firm</b>：机型或固件不对，回去改固件或换方法。</li>' : '<li>Véra 书必须按你的机型和<b>准确固件</b>生成；Font Calibration 的设置和“保存主题”要做全。</li>'}
        </ul><div class="btns"><button class="btn" id="jbRetry">再试一次</button><button class="btn ghost" id="jbOther">换个方法</button><button class="btn ghost" id="jbGiveUp">先不越狱了（删掉占位文件）</button></div></div>`;
    }
  }
  body.innerHTML = html + jbHelp();
  if ($('jbOk')) $('jbOk').onclick = () => jbGo('after');
  if ($('jbYes')) $('jbYes').onclick = () => { JB.answer = 'yes'; jbGo('after'); };
  if ($('jbNo')) $('jbNo').onclick = () => { JB.answer = 'no'; jbCheck(body); };
  if ($('jbRetry')) $('jbRetry').onclick = () => { JB.scan = null; JB.step = 'prep'; renderJb(); };
  if ($('jbOther')) $('jbOther').onclick = () => { JB.scan = null; JB.step = 'method'; renderJb(); };
  if ($('jbGiveUp')) $('jbGiveUp').onclick = async () => {
    if (!(await confirmBox('删除占位文件？', '<p>删掉根目录里的 <code>VeraDroid-越狱占位*.dat</code>，空间会恢复。</p><p class="muted">注意：空间恢复后 Kindle 联网时可能会自动下载系统更新；还想越狱的话可以先打开飞行模式。</p>', '删除', true))) return;
    try { await call('jb:finish'); toast('已删除'); jbReset(); renderJb(); } catch (e) { toast(e.message, true); }
  };
}

// ---- 6. 收尾：删 .bin、删占位、接着安装
function jbAfter(body) {
  // 收尾只做一次：设备状态刷新会重画这一页，重画时显示第一次的结果
  if (JB.cleanup) return jbAfterShow(body, JB.cleanup);
  body.innerHTML = jbBar(5) + '<div class="card"><h2><span class="spin"></span>越狱成功，正在收尾…</h2><p class="muted">删掉根目录里的系统更新包、占位文件和越狱用的书（这些都是越狱时临时放的，你的书不会动）。</p></div>';
  if (JB.cleaning) return;
  JB.cleaning = true;
  call('jb:cleanup').then((r) => { JB.cleaning = false; JB.cleanup = r; if (PAGE === 'jb' && JB.step === 'after') jbAfterShow($('jbBody'), r); }).catch((e) => {
    JB.cleaning = false;
    body = $('jbBody');
    body.innerHTML = jbBar(5) + `<div class="card warn"><h2>越狱完成，但收尾没做完</h2><p>${esc(e.message)}</p><p class="muted">可以稍后在“体检”里一键删掉占位文件和更新包。</p>
      <div class="btns"><button class="btn" id="jbAgain">再试一次</button><button class="btn big" id="jbInstall">先去安装 VeraDroid</button></div></div>` + jbHelp();
    $('jbAgain').onclick = () => jbAfter(body);
    $('jbInstall').onclick = () => { jbReset(); go('install'); };
  });
}
function jbAfterShow(body, r) {
    const done = [].concat(r.bins, r.fillers, r.books);
    body.innerHTML = jbBar(5) + `<div class="card ok"><h2>越狱完成</h2>
      <p>${done.length ? '已清理：' + done.map((n) => '<code>' + esc(n) + '</code>').join('、') + '。' : '没有需要清理的文件。'}${r.free != null ? '现在剩余空间 ' + fmtSize(r.free) + '。' : ''}</p>
      <p>下一步第一次安装 VeraDroid，点下面的按钮就行。</p>
      <div class="btns"><button class="btn big" id="jbInstall">下一步：安装 VeraDroid</button></div></div>` + jbHelp();
    $('jbInstall').onclick = () => { jbReset(); go('install'); };
}
// ------------------------------------------------------------------ 启动
vd.on('device', (d) => {
  const was = DEV.state + (DEV.info ? 1 : 0);
  DEV = d;
  jbOnDevice();
  if (!connected()) { booksCache = null; progCache = null; }
  if (was !== DEV.state + (DEV.info ? 1 : 0)) {
    if (PAGE === 'books') { const b = $('booksBody'); if (b && !connected()) b.innerHTML = ''; }
    // 无线页和数据线无关：插拔线时不要重画，免得冲掉正在显示的截图和状态
    render(PAGE === 'wifi');
  }
});
(async () => {
  MODELS = await call('models:list');
  DEV = await call('device:get');
  render();
  // 电脑助手有新版本时在侧栏底部提示（点了用浏览器打开下载页）
  vd.call('app:update').then((r) => {
    const u = r && r.ok && r.data; const a = $('sideUpdate');
    if (!u || !a) return;
    a.dataset.url = u.url;
    a.innerHTML = '<b>电脑助手有新版本 ' + esc(u.version) + '</b>点这里下载';
    a.title = u.notes || '';
    a.hidden = false;
  }).catch(() => { });
})();
