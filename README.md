# VeraDroid

[![Sponsor](https://img.shields.io/badge/Sponsor-%E8%B5%9E%E5%8A%A9%E6%94%AF%E6%8C%81-1E3A5F?style=flat-square&logo=stripe&logoColor=white)](https://donate.stripe.com/4gM28t88D9zY4pRgTy3ZK09?prefilled_email=pay%40wenjin.jp)

**简体中文** · [English](README.en.md) · [日本語](README.ja.md)

在越狱的 Kindle 上运行精简版 Android 7.1 的独立开源项目：Android 和 Kindle 共用同一个 Linux 内核，跑在独立的 rootfs 和容器里，不替换、不改写 Kindle 的系统分区，随时一键回到原来的 Kindle。

官网与安装向导：<https://veradroid.wenjin.jp>

> 本项目为独立开源项目，与 Amazon 没有任何关联，也未获得其认可或赞助；同时与 Véra 越狱项目及其作者无任何关联。“Kindle”是 Amazon.com, Inc. 或其关联公司的商标。仓库中不包含任何 Amazon 固件、内核镜像、内核模块或从 Amazon 软件中提取的文件。

## 能做什么

- **方块桌面 VeraHome**：为墨水屏设计的桌面、设置、书库、内置阅读器（EPUB / MOBI / AZW3 / TXT）、阅读统计、生词本。
- **墨水屏显示引擎**：四档刷新（均衡 / 灰度最准 / 最快 / 极速 A2）、局部无闪刷新、按应用单独的漂白加黑和刷新设置。
- **应用与字体商店**：微信读书墨水屏版、KOReader、Legado 等墨水屏应用，21 款 SIL OFL 开源字体。
- **传书**：局域网网页传书、邮件传书、USB 直传；手机扫码绑定，一个账号最多 5 台 Kindle。
- **VeraIME 输入法**：大按键、不闪烁的墨水屏拼音输入法。
- **省电**：空闲 30 秒自动冻结 Android；回到 Kindle 时容器完全静止，不在后台耗电。
- **增量更新**：系统内 OTA 增量更新，数据、书库、已装应用都保留。
- **多语言**：界面支持简体中文、English、日本語（设置 → 模式 → 语言）。

## 支持的机型

| 系列 | 机型 | 安装包 |
|---|---|---|
| 5.x 内核（pw6） | KPW6、KPW7、Kindle 2026（KT7）、Colorsoft、Scribe 3 / Scribe Colorsoft | `VeraDroid.zip` |
| 4.9 内核（k49） | KPW5、KT5（2022）、KT6（2024）、Scribe 1 / 2 | `VeraDroid-Experimental.zip` |
| 3.0 / 4.1 老机型（legacy） | KPW2 / 3 / 4、Voyage、KT4（2019）、Oasis 1 / 2 / 3 | `VeraDroid-Legacy.zip` |

内存 256 MB / 512 MB 的老机型、只看微信读书的话，可以用更轻的 **VeraDroid Mini**。

## 安装

前提：Kindle 已越狱（Véra、WinterBreak 等，见官网的越狱指南）。

1. 在官网选你的机型，下载安装包，解压出 `.sh` 脚本。
2. 用数据线连电脑，把脚本放进 Kindle 的 `documents/`（老版 KUAL 越狱放 `extensions/`）。
3. 拔线、连 Wi-Fi，在 Kindle 书库里点 “VeraDroid”，约 2 分钟装完并进入桌面。

国内网络下载慢时，用官网的离线整包（`.tar.gz` 原样放 Kindle 根目录，不要解压）。详细步骤和常见问题见 <https://veradroid.wenjin.jp/install>。

## 安全原则

- 不覆盖 Kindle 系统分区，不改启动分区，不刷未经验证的内核。
- 系统修改前先备份；提供完整的卸载脚本。
- 启动失败会自动恢复 Kindle 界面。
- 所有操作都能通过 SSH 或 Kindle 终端诊断。

## 仓库结构

| 目录 | 内容 |
|---|---|
| `host/` | Kindle 上运行的宿主程序（三个系列各一份：`pw6` / `k49` / `legacy`）：容器启动停止、冻结恢复、显示、输入、网络、更新 |
| `android/` | AOSP 7.1 设备配置与补丁；`android/packages/VeraHome`（桌面）、`VeraIME`（输入法） |
| `display/` | 显示桥：SurfaceFlinger 画面输出到墨水屏（格式转换、抖动、局部刷新、旋转） |
| `input/` | 触摸、按键接入 Android，全局手势 |
| `kual/` | KUAL 菜单入口 |
| `cloud/` | 官网与更新服务（FastAPI） |
| `tools/` | 编译、打包、测试工具 |
| `tests/` | 测试脚本 |
| `docs/` | 设计和开发文档（中文） |

## 许可证

VeraDroid 自己的代码以 GNU GPL v3 或更新版本发布，见 `LICENSE`；第三方组件及其许可证见 `NOTICE` 和 `THIRD_PARTY.md`。本仓库只含源代码，不含预编译程序、APK、字体和系统镜像。

---

## 赞助支持 / Sponsor

如果这个项目对你有帮助，欢迎请作者喝杯咖啡，支持后续维护与新功能开发：

- **Stripe 全球聚合赞助**（支持微信支付 / 支付宝 / Apple Pay / 信用卡，自定义金额）：[点击赞助](https://donate.stripe.com/4gM28t88D9zY4pRgTy3ZK09?prefilled_email=pay%40wenjin.jp)
- **官网赞助与鸣谢墙**：[veradroid.wenjin.jp/sponsor](https://veradroid.wenjin.jp/sponsor)
