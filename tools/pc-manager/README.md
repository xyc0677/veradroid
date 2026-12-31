# VeraDroid 电脑助手（tools/pc-manager）

给不懂技术的用户用的电脑端管理工具（Windows / macOS）：插上数据线，跟着按钮点。Electron + 纯 JS 界面，界面全部简体中文。

## 功能（0.1–0.2）

| 页面 | 做什么 |
|---|---|
| 我的 Kindle | 插线自动识别（U 盘 / MTP），显示机型、连接方式、固件、剩余空间、完整版 / Mini 是否已装和版本；认不出机型时让用户点选机型图 |
| 一键越狱 | 见下面“一键越狱向导”。首页按情况给主按钮：没装 VeraDroid 且看不出越狱 → 「一键越狱」（旁边“已经越狱了，直接安装”）；看得出越狱 → 「安装 VeraDroid」；已装 → 「更新」 |
| 安装 / 更新 | 按机型给默认（老机型推荐 Mini，其余推荐完整版），显示官网最新版本；“一键安装”从官网下载对应脚本包，取出安装脚本写进 `documents`，写完读回核对；然后图文提示“推出 → 拔线 → 连 Wi-Fi → 在书库点「脚本的 # Name:」”，老机型提示点两次；U 盘模式有“帮我推出 Kindle”按钮 |
| 卸载 / KUAL 菜单 | 安装页“其他操作”：**卸载…** 把卸载入口（优先用 Kindle 上 `veradroid/VeraDroid-Uninstall.sh` / `veradroid-mini/entries/VeraDroid-Mini-Uninstall.sh`，没有才从官网取）放进 `documents`，用户在书库里点两次才卸；**装 / 更新 KUAL 菜单插件** 在有 `extensions` 文件夹时写入 VeraDroid + 管理器两个插件（Mini：VeraDroid-Mini + Mini 管理器），zip 里的路径先核对，不许 `..` | `kindle.prepareUninstall`、`kindle.installKual` |
| 传书 | 拖拽或选择文件放进 `documents`（检查空间、显示进度）；列出 `documents` 里的书，删除时连同 `<书名>.sdr` 一起删 |
| 阅读进度 | 按 `docs/progress-sync.md` 读 `documents/.vdsync/progress.json`，表格显示每本书进度 / 章节 / 片段 / 时间；导出 CSV（带 BOM，Excel 直接打开）、备份 JSON；“从备份恢复”把备份写进 `documents/.vdsync/inbox/pc-<ts>.json`（`source:"pc"`，先写 `.tmp` 再改名），从不改 `progress.json` |
| 无线管理 | 扫本机所在的各个 /24 网段的 8080 端口（`/api/state` 回 `401 {"login":true}` 的就是 VeraDroid），或手动输 IP；输 PIN 登录（`POST /login`）；“打开完整管理网页”在独立窗口里打开 Kindle 的管理网页（把会话 cookie 直接放进窗口的独立 session，网址里不带 PIN）；大按钮：截屏（存桌面并显示）、上传诊断（`/api/diag/upload` + 轮询 `/api/diag/result`，显示编号）、重启 VeraDroid（`/api/sys/restart`，有确认框） |
| 遇到问题 | 一键收集 `veradroid/logs`、`veradroid-mini/logs`、`veradroid/survey`、`TEST-RESULT.txt`、`version`/`model`、`*-diag-report.txt`、`system/version.txt` 打成 zip 放桌面，附一份“说明.txt”（机型、固件、空间、documents 里的 VeraDroid 脚本名）；不收书、不收文件名带 key/password/cookie/token/wpa 的文件；常见问题 |

### 一键越狱向导（`src/core/jailbreak.js` + `ui/app.js` 的 jb 页）

规则来自 kindlemodding.org（2026-12-13 核对），和手机端 `core/Jailbreak.java` 是同一套（改一边要同步另一边）。**不打包、不镜像任何越狱文件**：越狱用的书运行时从官方地址下载，界面上写明来源；下载失败（离线）给出中文错误和地址。

| 方法 | 固件 | 机型 | 本工具自动做的 | 用户在 Kindle 上做的 |
|---|---|---|---|---|
| SpiderCat（≤5.19.5 优先） | 5.16.3–5.19.5 | KT5/KT6、PW5、PW6、Scribe 1/2、Colorsoft；PW4/KT4/Oasis 3 标“有限支持” | 删根目录 `*.bin` 和 `update.bin.tmp.partial`（先列出、确认）；写占位文件到剩约 70 MB；下载 `https://kindlemodding.org/spidercat/spidercat.azw3` 放进 documents | 拔线、开 Wi-Fi、打开书，等“Restarting Kindle” |
| Véra（5.19.6–5.20.2.0.1 用它） | 5.17.1–5.20.2.0.1 | 同上，不含 PW4/KT4/Oasis 3 | 同上，放的是 `https://kindlemodding.org/vera/books/fontcal.azw3` | 在 Kindle 浏览器打开 kindlemodding.org/vera 选机型 + 固件下载 Véra 书（只能在 Kindle 上生成）；Font Calibration 里按步骤设字体 / 保存主题；打开 Véra 书 |
| Shadow（5.19.4–5.19.6 备选）、Sanctuary（5.16.4–5.18.3）、WinterBreak（≤5.18.0.2）、≤5.6 老方法 | | | 不自动，只给说明和教程链接 | 照教程 |
| Scribe 3 / Scribe Colorsoft、PW7 / KT7 | | | 告诉用户目前没有可用越狱 | |

- 流程：识别（机型 + 固件 + 是否已越狱 / 已装）→ 选方法（推荐 + 可改）→ 自动准备（确认框列出要删 / 要写的东西，进度条，可取消）→ Kindle 上的分步说明 → 等拔线重启再插回（自动检测重新连接）→ 检查 → 删 .bin 和占位文件 → 直接进“安装”页。越狱前的根目录 / documents 清单存在 `userData/jb-state.json`，重启后对比。
- 固件：读 `system/version.txt`（U 盘模式的老机型一般有；MTP 机型不一定看得到），读不到让用户照“⋮ → 设置 → 设备选项 → 设备信息”填；支持全角数字。上限按前缀比（5.19.5 包含 5.19.5.x）。
- 占位文件：根目录 `VeraDroid-越狱占位.dat`、`-2.dat`…（不以 .bin 结尾），每个最多 1 GB（FAT32 单文件 4 GB 限制、方便取消）。剩余 > 90 MB 才写，目标 70 MB，最多调整 4 轮，低于 50 MB 会删掉最后一块重算；本来不到 50 MB 就让用户先删书。U 盘模式直接分块写（随时取消）；MTP 在电脑临时目录建一个**稀疏文件**再整块传（取消要等当前这一块传完）。
- 判断已越狱 / 越狱成功（启发式）：根目录有 `extensions`、`mkk`/`kmc`/`libkh`、`kpm`、`koreader`、`mrpackages`、带 hotfix 的文件，documents 里有非 VeraDroid 的 `.sh`、hotfix / KPM / KUAL 入口。新越狱方法不一定在 USB 存储留下文件，所以看不出来时问用户“屏幕上是否出现过 Restarting Kindle（Véra：界面是否自己重启）”。

### 机型规则（`src/core/models.js`）

- 序列号取机型代码：B / 9 开头取第 3–4 位，否则取第 4–6 位（表来自 `docs/prior-art.md` 1.2，含我们补的 `3XE`）。
- 家族和安装包（与官网教程、`bootstrap.sh` 一致）：
  - `pw6`（PW6、Colorsoft、Scribe 3、Scribe Colorsoft、PW7、KT7）→ `https://veradroid.wenjin.jp/VeraDroid.zip` 里的 `VeraDroid.sh`
  - `k49`（PW5、KT5、KT6、Scribe 1/2）→ `/static/VeraDroid-Experimental.zip` 里的 `VeraDroid-Experimental.sh`
  - `legacy`（PW2/3/4、Voyage、Oasis 1/2/3、KT4；KT2/KT3 标“官网未列出”）→ `/static/VeraDroid-Legacy.zip` 里的 `VeraDroid-Legacy.sh`（点两次）
  - Mini（任何机型）→ `/static/VeraDroid-Mini.zip` 里的 `VeraDroid-Mini-Install.sh`
  - 只放安装脚本本身（它也支持覆盖升级），不放 Factory / Uninstall，免得用户误点。
  - 最新版本号：`/static/bootstrap.json`、`bootstrap-k49.json`、`bootstrap-legacy.json`、`mini-latest.json`。
- 机型来源优先级：USB 序列号 → `veradroid/model` → `progress.json` 的 `device` → MTP 设备名 → 用户点选。
- 序列号怎么拿：macOS 从 IORegistry（`ioreg -p IOUSB`，Amazon VID 0x1949）拿，U 盘和 MTP 都适用；Windows 从 PnP 设备 ID（`USB\VID_1949&PID_xxxx\<序列号>`）和 MTP 设备路径里拿。
- 空间要求：全新安装完整版 ≥1 GB，老机型 / Mini ≥1.5 GB（官网写的）；已装过再更新只要 ≥400 MB。

### 三种连接方式（`src/core/device.js`，接口统一）

- **U 盘**（老机型）：直接读写挂载的盘（macOS `/Volumes/*`、Windows 盘符、Linux `/media`）；认法：根目录有 `documents/` 且有 `system/` 或卷名含 Kindle。macOS 写 FAT 盘会生成 `._xxx`（AppleDouble），Kindle 书库会把 `._VeraDroid.sh` 当成一本“书”，所以每次写完都删掉。
- **macOS + MTP**：自带一个小工具 `vdmtp`（`native/vdmtp.c`，静态链接 libmtp 1.1.23 + libusb 1.0.27，arm64 + x86_64 通用二进制，最低 macOS 11，不依赖 Homebrew）。每次调用打开设备 → 做一件事 → 输出一行 JSON → 关闭；同一时间只跑一个。设备被别的程序占着（Android File Transfer、OpenMTP、图像捕捉等）时界面会提示关掉再拔插。关设备时不重置 USB：libmtp 给 PW6（1949:9981）和自报 android.com 的设备都带 `FORCE_RESET_ON_CLOSE`，在 macOS 上会让 Kindle 不停断开重连（#548），`vdmtp.c` 对 1949 厂商的设备在打开前后各清一次；`native/test-vdmtp-reset.sh` 用假 libusb 验证，编译脚本会自动跑。
- **Windows + MTP**：`src/core/mtp-win.ps1`，用系统自带的 `Shell.Application`（资源管理器同一套 WPD），不用装驱动。复制是异步的，脚本轮询到大小一致才返回；删除用“移到临时文件夹再删”避免确认框。

## 0.3 新功能

侧栏按 **开始 / 书与阅读 / 个性化 / 维护** 分组：开始 = 我的 Kindle、体检、一键越狱、安装 / 更新；书与阅读 = 传书、书库整理、阅读进度、笔记导出、词典；个性化 = 屏保、字体、应用；维护 = 备份与恢复、无线管理、遇到问题。首页只多了一个“体检”按钮。
所有写入 / 删除 Kindle 的操作都会先弹框列出要动的文件（覆盖的标红），确认后才做。读写都走 `device.js` 的统一接口，U 盘 / Mac MTP / Windows MTP 通用。设备读写在 `src/core/features.js`，纯逻辑各自一个模块（有单元测试）。

| 功能 | 做什么 | 代码 |
|---|---|---|
| 体检 | 剩余空间、型号、固件、VeraDroid 版本对比官网（`/static/bootstrap-<家族>.json` 的 `version`，pw6 线查不到时退回 `bootstrap.json`；离线只显示“查不到最新版”）、根目录升级包（`*.bin` / `update.bin.tmp.partial`，一键删）、越狱占位文件残留（一键删）、空间占用分类（documents / veradroid / system/veradroid / veradroid/backup / 其他 = 已用 − 前几项）；每项“正常 / 建议处理 / 提示”+ 一句话。MTP 下为了快只统计有限个文件夹，界面标“≥” | `core/health.js`（判断）、`features.healthScan` |
| 备份与恢复 | 勾选 书 / 标注 / 阅读进度 / VeraDroid 设置备份 / 屏保 / 字体 / 词典，打成一个 zip（只存不压，带 `manifest.json`）存到电脑；恢复时读 zip 列出内容，按类勾选，同名文件选“跳过 / 覆盖”，确认框列出每个要写的文件。zip 读写是自己写的流式实现（不把几 GB 的书读进内存），不做 ZIP64，总大小限制 4 GB；恢复只接受分类规则认得的路径（挡住 `..`、绝对路径、别的目录） | `core/backup.js`、`features.backup*` |
| 屏保制作 | 选图片 → 按机型分辨率（`saver.js` 的表；认不准的机型默认 1264x1680 并让用户在 1072x1448 / 1236x1648 / 1264x1680 / 1860x2480 / 758x1024 / 600x800 里选）居中铺满或完整显示加白边 → 可旋转 → 8 位灰度 → 亮度 / 对比度 → 灰度 PNG 写进 `veradroid/screensaver/`；实时预览；列出已有屏保（缩略图）、勾选删除。图片解码用 Electron 自带 `nativeImage`，缩放 / 灰度 / PNG 编码是纯 JS，不加原生依赖 | `core/saver.js`、`main.js` 的 saver:* |
| 字体 | 列出 `veradroid/fonts`（VeraDroid 应用用，绑定为 Android 的 `/sdcard/Fonts`）和 `fonts`（Kindle 自带阅读器用）里的 TTF / OTF / TTC；添加时选放哪；删除 | `features.font*` |
| 词典 | 选文件夹或 .zip / .tar.gz / .tgz / .tar.bz2（tar 自己解析，bz2 用纯 JS 的 `seek-bzip`），找出每本 StarDict 词典，校验 `.ifo` 文件头、`.idx` 存在且大小和 `idxfilesize` 一致、`.dict` 或 `.dict.dz` 存在，读出 bookname 和词条数，放进 `documents/dict/<书名>/`（VeraHome `Dict.java` 支持一层子文件夹）；列出、删除 | `core/stardict.js`、`features.dict*` |
| 应用 | 数据线：APK 放进 `veradroid/apps/`（下次启动 VeraDroid 由 `afterboot.sh` 自动安装、装好即删），列出排队中的、可取消；放之前检查是 zip 格式（防止没下完的 APK 每次开机重试）。Wi-Fi：在“无线管理”页登录后可直接装（`POST /api/upload?to=books` multipart 流式上传，VeraHome 收到 .apk 自动安装） | `features.app*`、`wifi.js` 的 `uploadApk` |
| 书籍工具 | **书库列表**：documents（含三层子文件夹）按时间 / 大小 / 格式 / 书名排序、按格式筛选、勾选批量删（连同 `.sdr`）；**重复书**：同大小的先算 SHA-1，内容相同的一组默认勾上多余的几份（一组不允许全删），同名不同格式的另列一组不默认勾；**TXT 乱码修复**：识别 GBK / GB18030 / Big5 / UTF-16（有无 BOM）/ UTF-8，转 UTF-8 写回，默认先把原文件改名为 `书名.txt.orig`（Kindle 书库不显示），也可以从电脑选 TXT 自动转码后再传 | `core/encoding.js`（用纯 JS 的 `iconv-lite`）、`core/booktools.js`、`features.library / duplicates / deleteBooks / txt*` |
| 笔记导出 | `documents/My Clippings.txt`（中英文界面格式都认，去掉重复条目）解析成每本书一个 Markdown（书名、作者、页码 / 位置、时间、标注 / 笔记）；VeraDroid 自带阅读器导出的笔记（`BookNotes.java` 写到 `/sdcard/VeraDroid/notes/`，USB 上是 `system/veradroid/data/media/0/VeraDroid/notes/*.md`）一起拷出；存到电脑上选的文件夹里的 `Kindle笔记-<时间>/` | `core/clippings.js`、`features.notes*` |

界面：`src/ui/tools.js`（新页面，和 `app.js` 共用工具函数，`app.js` 里的 `PAGES` 登记）。
自测开关：`VDPC_FAKE_ROOT=<假 Kindle 根目录>` 把一个普通文件夹当成插着的 U 盘模式 Kindle（配合 `VDPC_SELFTEST_STEPS` 自动点界面截图）。

## 开发

```sh
cd tools/pc-manager
npm install                 # 依赖装在本目录 node_modules（已 .gitignore）
sh native/build-vdmtp-mac.sh   # 只在 macOS 上需要：编出 vendor/mac/vdmtp（下载 libusb/libmtp 源码，约 1 分钟）
npm start                   # 开发模式运行
npm test                    # 自测（假 Kindle 根目录 + 模拟的传书服务；会访问官网下载安装脚本，离线用 node test/run-tests.js --no-net）
npx electron scripts/make-icon.js   # 重新生成 build/icon.png（可选）
```

如果 `npm install` 后 `electron` 报 “failed to install correctly”（解压 Electron 时被中断），用缓存里的 zip 手动解：
`ditto -x -k ~/Library/Caches/electron/*/electron-v33*-darwin-arm64.zip node_modules/electron/dist && printf 'Electron.app/Contents/MacOS/Electron' > node_modules/electron/path.txt`。

自检开关（命令行验证打包后的程序能启动，不需要人点）：
`VDPC_SELFTEST=/tmp/shot.png VDPC_SELFTEST_STEPS=steps.json "<App>/Contents/MacOS/VeraDroid 电脑助手"`，
`steps.json` 是 `[{js, wait, shot}]`，在界面里执行 JS、等待、截图；`VDPC_DESKTOP=<目录>` 把“存到桌面”的文件改存到别处。

## 打包

```sh
npm run dist:mac    # dist/VeraDroid-PC-<版本>-mac-arm64.dmg/.zip 和 -mac-x64.dmg/.zip（先要有 vendor/mac/vdmtp）
npm run dist:win    # dist/VeraDroid-PC-<版本>-win-x64.exe（安装包）和 -win-portable.exe（便携版），在 Mac 上就能打
```

macOS 没有开发者证书：`scripts/after-pack.js` 做 ad-hoc 临时签名（不签的话 Apple 芯片会报“已损坏”）。Windows 包没有签名。

## 验证情况（2026-12-13，越狱向导）

- `npm test` 30 项全过（原 21 项 + 新增 9 项：固件解析、版本区间、方法选择表、占位大小计算、.bin 清单、越狱痕迹 / 重启后判断、假 Kindle 上填满 / 取消 / 写多了自动调小 / 删 .bin / 放书（假下载函数）、MTP 稀疏临时文件、info 带越狱状态）。
- 在 `hdiutil` 挂的 300 MB FAT32 “KINDLE” 盘上：真的填到剩 70.8 MB（3 个 100 MB 分块的测试配置），删除后恢复；界面自动点击走通 首页主按钮 → 识别 → 选方法 → 准备页 → 确认框 → Kindle 操作说明（SpiderCat / Véra）→ 检查（答“没有”的排查）→ 收尾、以及 5.20.3 “没有可用方法”。**没有在测试里真正下载越狱书**（下载用假函数测；官方两个地址用 HEAD 确认存在：spidercat.azw3 约 484 KB，fontcal.azw3 约 10 KB）。
- 发现：macOS 挂载的 FAT 盘删文件后剩余空间要过一两秒才更新 → 每轮调整前等 1.5 秒。
- 没验证：真 Kindle（MTP 写几 GB 占位文件的速度和 Kindle 报告的剩余空间是否及时、MTP 删文件夹 `update.bin.tmp.partial`）、Windows、越狱后 USB 里到底会出现哪些痕迹（kindlemodding.org 没写，判断规则是推的，看不出来时有“问用户”兜底）。

## 验证情况（2026-12-13）

已验证（本机 macOS 27 / Apple 芯片）：
- `npm test` 21 项全过：序列号 → 机型（老 / 新格式、3XE、未知）、PnP 序列号解析；假 Kindle 根目录上的机型 / 空间 / 版本 / 固件读取；四种安装方案都真的从官网下载并写入（书库名分别是「VeraDroid 安装（在线，老机型）」「VeraDroid Mini 安装」「VeraDroid 安装（在线）」「VeraDroid 安装（在线，实验机型）」）；官网最新版本号（完整版 pw6 2.0.102、Mini 0.4.76）；空间不足拒绝；传书 / 列书 / 删书连 .sdr；拒绝删脚本和 `../`；进度读取 / CSV 转义 / 写 inbox 且不动 progress.json；日志 zip 里有日志、没有 `authorized_keys` 和书；vdmtp 没设备时正常报 `nodevice`；Wi-Fi 探测、错 PIN、对 PIN、CSRF token、截屏、诊断上传轮询、重启（对着照 `Transfer.java` 写的本地模拟服务）。
- 用 `hdiutil` 挂了一个卷名 KINDLE 的 FAT32 盘当 U 盘模式 Kindle：开发版和打包后的 arm64 / x64（Rosetta）程序都能自动认出、显示信息；界面自动点击走通：点选机型 → 一键安装（写入 + 完成说明页）→ “帮我推出 Kindle”（真的推出了卷，界面回到“请连接”）→ 传书 → 进度表 → 收集日志；空间不够时给出中文提示。发现并修了 macOS 在 FAT 盘上生成 `._*.sh` 的问题。
- `vdmtp` 通用二进制：arm64 和 x86_64（Rosetta）都能跑，没设备时输出 `{"ok":false,"error":"nodevice"}`；打包后在 `.app/Contents/Resources/bin/vdmtp`。
- 打包后的 `.app` 通过 `codesign --verify --deep --strict`。

没验证 / 有风险：
- **没有真 Kindle**：MTP 读写（macOS vdmtp 的 ls/get/put/rm/mkdir/rename，Windows 的 PowerShell 脚本）都没在真机上跑过；U 盘模式只在模拟的盘上跑过。真机上要先测：PW5/PW6（MTP）插 Mac 和 Windows 各一次，跑“识别 → 一键安装 → 传书 → 进度 → 收集日志”。
- **Windows 全部没跑过**（没有 Windows 机器可用）：`mtp-win.ps1` 没有执行过，连语法检查都没做；Windows 包只是在 Mac 上打出来了。重点风险：WPD 存储根的名字和 `System.FreeSpace` 是否可读、`CopyHere` 异步复制的完成判断、`System.FileName` 是否带扩展名、`FolderItem.Name` 改名在 MTP 上是否可用（只影响“从备份恢复进度”）。
- 无线管理没在真 Kindle 的 Wi-Fi 上测过（见上面模拟器结果）：自动扫描 /24 网段只对着本机模拟服务测过；“上传诊断日志”只在模拟服务上测（不想让模拟器日志进真反馈箱）。
- 真 Kindle 的 MTP 序列号格式、U 盘根目录的 `system/version.txt` 是否每个固件都有，都是按资料推的；推不出机型时有点选兜底。

## 已知限制

- macOS 包没有签名 / 公证：第一次打开要在“访达”里**右键 → 打开**，或“系统设置 → 隐私与安全性 → 仍要打开”。Windows 会出现 SmartScreen“已保护你的电脑”，点“更多信息 → 仍要运行”。
- 一键安装只做“在线安装”（Kindle 安装时要连 Wi-Fi）；离线整包（约 150 MB）还没接；也不处理 KUAL 方式（书库不显示 .sh 的老越狱），只提示去看官网。
- 没越狱的 Kindle 装不了，工具只能提醒，判断不了是否越狱。
- 插着数据线时 Kindle 上的 Wi-Fi 可能不通，无线管理要拔线后用。
- MTP 模式每个操作都要重新打开一次设备（1–2 秒），书很多时列表要等一会儿。
- 无线扫描只扫本机各网卡所在的 /24 网段；Kindle 上“手机管理网页”30 分钟没人用会自动关，PIN 每次打开都变。
- Linux（没打包，`npm start` 跑）：U 盘模式；MTP 机型要先在文件管理器里点开 Kindle，让 gvfs 挂出来（`/run/user/<uid>/gvfs/mtp:host=Amazon_Kindle_*`），或用 jmtpfs / simple-mtpfs 挂载（或 mount 到 `/mnt/kindle`、`~/kindle`），工具按普通文件夹读写。手动挂载只在插着 Amazon 设备（`/sys/bus/usb/devices/*/idVendor` = 1949）时才找，而且只认 `/proc/mounts` 里真正的挂载点，所以家目录里的 Kindle 备份不会被当成 Kindle；插着没挂上时界面会提示怎么挂。推出：gvfs 用 `gio mount -u`，jmtpfs 等 FUSE 用 `fusermount -u`，U 盘依次试 `gio`、`umount`、`udisksctl unmount`。gvfs 改名不能覆盖同名文件，写文件时会先删再改。
