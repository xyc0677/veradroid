VeraDroid 离线安装包（PaperWhite 5 / Kindle 入门款 2022、2024 / Kindle Scribe）

1. 请先按 docs/host-settings.md 配置 Kindle 宿主的可信离线入口、发布验证器和发布公钥。
2. 把 bootstrap.sh、veradroid-k49-版本号.tar.gz 及其 .release、.release.sig 放进 documents。不要解开 tar.gz。
3. 拔掉 USB 后从 KUAL 选择离线安装，或由管理员执行 sh /var/local/veradroid/VeraDroid-Offline.sh。
4. 安装器会核对签名、机型和文件内容。安装成功后，书库里出现“VeraDroid 启动”。
