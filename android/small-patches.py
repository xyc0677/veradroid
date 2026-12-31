#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""VeraDroid 对 AOSP 7.1.1 的小改动：精确字符串替换，找不到旧文本就报错（说明源码版本变了）。"""
import sys, os
PATCHES = [
    # 没有 GPU：所有应用用 CPU 绘制（不走 hwui 的 GLES2），系统界面合成用 libagl（GLES1 软件）
    ("frameworks/base/core/java/android/view/ThreadedRenderer.java",
     "    public static boolean isAvailable() {\n        return DisplayListCanvas.isAvailable();\n    }",
     "    public static boolean isAvailable() {\n        return false; // VeraDroid: no GPU, software rendering only\n    }"),
    ("frameworks/base/core/java/android/view/ThreadedRenderer.java",
     "        if (DisplayListCanvas.isAvailable()) {\n            renderer = new ThreadedRenderer(context, translucent);",
     "        if (false && DisplayListCanvas.isAvailable()) { // VeraDroid: software rendering only\n            renderer = new ThreadedRenderer(context, translucent);"),
    # 软件绘制时 7.1 的“脏区不透明”优化：不透明子 View（如书封 ImageView）单独重绘时，祖先全部标 PFLAG_DIRTY_OPAQUE、跳过自己的背景；
    # 但途经 clipChildren=false 的 ViewGroup（多看书城的 SmartRefreshLayout）时脏区被扩成整个 ViewGroup，而跳过背景的标记还在 →
    # 整块区域被 drawSoftware 清成透明（我们的窗口缓冲区是 RGBA，层是不透明的）= 黑底，只剩子 View 的字和图（多看书城黑底）。
    # 硬件绘制不走这里，AOSP 8.0 起也删了这个优化。这里永远画背景。
    ("frameworks/base/core/java/android/view/View.java",
     "        final boolean dirtyOpaque = (privateFlags & PFLAG_DIRTY_MASK) == PFLAG_DIRTY_OPAQUE &&\n                (mAttachInfo == null || !mAttachInfo.mIgnoreDirtyState);",
     "        final boolean dirtyOpaque = false; // VeraDroid: software rendering, never skip the background (PFLAG_DIRTY_OPAQUE)"),
    # 宿主内核编进了 SELinux 但没加载策略：给属性文件设 security.selinux 会失败。N 里 init 把这个失败当致命错误（返回 -2 -> exit(1)），
    # 这里让它不致命——我们本来就不用 SELinux。
    ("bionic/libc/bionic/system_properties.cpp",
     "    return fsetxattr_failed ? -2 : 0;\n}",
     "    (void)fsetxattr_failed; // VeraDroid: no SELinux policy on the host kernel, setting labels is expected to fail\n    return 0;\n}"),
    # 没有 vold：init 的 init_user0 内建命令会 exec vdc 并一直等 vold，开机卡死
    ("system/core/rootdir/init.rc",
     "\n    init_user0\n",
     "\n    # VeraDroid: no vold, skip init_user0\n"),
    # 宿主内核编进了 SELinux 但没加载策略，系统里一律当作“未启用”：init 起服务时会 getfilecon / getcon，没有策略必然失败
    ("external/selinux/libselinux/src/enabled.c",
     "#ifdef ANDROID\n\treturn (selinux_mnt ? 1 : 0);",
     "#ifdef ANDROID\n\treturn 0; /* VeraDroid: SELinux is never enabled inside the container */"),
    # init 起服务时无条件计算 SELinux 上下文（getcon / getfilecon / security_compute_create），没有策略必然失败：只在启用时做
    ("system/core/init/service.cpp",
     "    } else {\n        char* mycon = nullptr;\n        char* fcon = nullptr;",
     "    } else if (is_selinux_enabled() > 0) {   // VeraDroid: never in the container\n        char* mycon = nullptr;\n        char* fcon = nullptr;"),
    ("system/core/init/service.cpp",
     "                !si.socketcon.empty() ? si.socketcon.c_str() : scon.c_str();",
     "                !si.socketcon.empty() ? si.socketcon.c_str() : (scon.empty() ? nullptr : scon.c_str());"),
    ("system/core/init/service.cpp",
     "        if (!seclabel_.empty()) {\n            if (setexeccon(seclabel_.c_str()) < 0) {",
     "        if (!seclabel_.empty() && is_selinux_enabled() > 0) {\n            if (setexeccon(seclabel_.c_str()) < 0) {"),
    # 没有 GPU：EGL 加载器默认使用软件渲染器 libGLES_android.so；仅对白名单进程（且系统安装了 SwiftShader）
    # 按需分流到 CPU GLES 2.0（SwiftShader Subzero），非白名单进程 100% 保持原 libGLES_android + libGLESv2_vdnull 路径。
    ("frameworks/native/opengl/libs/EGL/Loader.cpp",
     "#include <dirent.h>\n",
     "#include <dirent.h>\n#include <pthread.h>\n#include <unistd.h> // VeraDroid: vdUseSwiftShader\n"),
    ("frameworks/native/opengl/libs/EGL/Loader.cpp",
     "namespace android {\n// ----------------------------------------------------------------------------\n",
     "namespace android {\n// ----------------------------------------------------------------------------\n\n"
     "// VeraDroid: per-process opt-in CPU GLES 2.0 (SwiftShader Subzero). Zero overhead for non-allowlisted processes.\n"
     "bool vdUseSwiftShader() {\n"
     "    static pthread_mutex_t s_swgl_mu = PTHREAD_MUTEX_INITIALIZER;\n"
     "    static pid_t cached_pid = -1;\n"
     "    static bool cached_val = false;\n"
     "    pid_t pid = getpid();\n"
     "    pthread_mutex_lock(&s_swgl_mu);\n"
     "    if (cached_pid == pid) {\n"
     "        bool res = cached_val;\n"
     "        pthread_mutex_unlock(&s_swgl_mu);\n"
     "        return res;\n"
     "    }\n"
     "    bool hit = false;\n"
     "#if defined(__LP64__)\n"
     "    const char* swgl_so = \"/system/lib64/egl/libGLESv2_swiftshader.so\";\n"
     "#else\n"
     "    const char* swgl_so = \"/system/lib/egl/libGLESv2_swiftshader.so\";\n"
     "#endif\n"
     "    if (access(swgl_so, R_OK) == 0) {\n"
     "        char proc[256] = {0};\n"
     "        FILE* cf = fopen(\"/proc/self/cmdline\", \"re\");\n"
     "        if (cf) {\n"
     "            size_t n = fread(proc, 1, sizeof(proc) - 1, cf);\n"
     "            proc[n] = '\\0';\n"
     "            fclose(cf);\n"
     "        }\n"
     "        if (proc[0] != '\\0') {\n"
     "            FILE* lf = fopen(\"/data/local/tmp/vd_swgl.list\", \"re\");\n"
     "            if (!lf) lf = fopen(\"/system/etc/vd_swgl.list\", \"re\");\n"
     "            if (lf) {\n"
     "                char line[256];\n"
     "                while (fgets(line, sizeof(line), lf)) {\n"
     "                    char* s = line;\n"
     "                    while (*s == ' ' || *s == '\\t') s++;\n"
     "                    size_t len = strlen(s);\n"
     "                    while (len > 0 && (s[len - 1] == '\\n' || s[len - 1] == '\\r' || s[len - 1] == ' ' || s[len - 1] == '\\t')) {\n"
     "                        s[--len] = '\\0';\n"
     "                    }\n"
     "                    if (len == 0 || s[0] == '#') continue;\n"
     "                    if (strcmp(proc, s) == 0 || (strncmp(proc, s, len) == 0 && proc[len] == ':')) {\n"
     "                        hit = true;\n"
     "                        break;\n"
     "                    }\n"
     "                }\n"
     "                fclose(lf);\n"
     "            }\n"
     "        }\n"
     "    }\n"
     "    cached_val = hit;\n"
     "    cached_pid = pid;\n"
     "    pthread_mutex_unlock(&s_swgl_mu);\n"
     "    if (hit) ALOGI(\"VeraDroid: SwiftShader GLES 2.0 enabled for pid %d\", (int)pid);\n"
     "    return hit;\n"
     "}\n"),
    ("frameworks/native/opengl/libs/EGL/Loader.cpp",
     "            int emulationStatus = 0; // VeraDroid: always the software renderer (libGLES_android)",
     "            if (vdUseSwiftShader()) {\n"
     "                if (!strcmp(kind, \"GLES\")) {\n"
     "                    result.clear();\n"
     "                    return result;\n"
     "                }\n"
     "#if defined(__LP64__)\n"
     "                result.appendFormat(\"/system/lib64/egl/lib%s_swiftshader.so\", kind);\n"
     "#else\n"
     "                result.appendFormat(\"/system/lib/egl/lib%s_swiftshader.so\", kind);\n"
     "#endif\n"
     "                return result;\n"
     "            }\n"
     "            int emulationStatus = 0; // VeraDroid: default software renderer (libGLES_android)", "optional"),
    ("frameworks/native/opengl/libs/EGL/Loader.cpp",
     "            int emulationStatus = checkGlesEmulationStatus();",
     "            if (vdUseSwiftShader()) {\n"
     "                if (!strcmp(kind, \"GLES\")) {\n"
     "                    result.clear();\n"
     "                    return result;\n"
     "                }\n"
     "#if defined(__LP64__)\n"
     "                result.appendFormat(\"/system/lib64/egl/lib%s_swiftshader.so\", kind);\n"
     "#else\n"
     "                result.appendFormat(\"/system/lib/egl/lib%s_swiftshader.so\", kind);\n"
     "#endif\n"
     "                return result;\n"
     "            }\n"
     "            int emulationStatus = 0; // VeraDroid: default software renderer (libGLES_android)"),
    # AlarmManagerService 的 ALARM_EVENT 处理对没有 PendingIntent 的（监听器型）闹钟直接 send()，NPE 会让 system_server 反复崩溃
    ("frameworks/base/services/core/java/com/android/server/AlarmManagerService.java",
     "                        try {\n                            alarm.operation.send();\n                        } catch (PendingIntent.CanceledException e) {\n                            if (alarm.repeatInterval > 0) {",
     "                        try {\n                            if (alarm.operation != null) alarm.operation.send(); // VeraDroid: listener alarms have no PendingIntent\n                        } catch (PendingIntent.CanceledException e) {\n                            if (alarm.repeatInterval > 0) {"),
    # netd (Android N) 用 Android 专有的 FRA_UID_START/FRA_UID_END (18/19) 建按 UID 路由的规则；主线内核 4.10+ 的 18/19 另有含义，
    # 5.15 内核会返回 EINVAL，结果 netd 加不了网络接口、没有路由。改用主线的 FRA_UID_RANGE (20，{start,end} 一个属性)。
    ("system/netd/server/RouteController.cpp",
     "rtattr FRATTR_UID_START = { U16_RTA_LENGTH(sizeof(uid_t)),    FRA_UID_START };\nrtattr FRATTR_UID_END   = { U16_RTA_LENGTH(sizeof(uid_t)),    FRA_UID_END };",
     "rtattr FRATTR_UID_RANGE = { U16_RTA_LENGTH(2 * sizeof(uint32_t)), 20 /* mainline FRA_UID_RANGE */ };   // VeraDroid"),
    ("system/netd/server/RouteController.cpp",
     "const uint16_t FRA_UID_START = 18;\nconst uint16_t FRA_UID_END   = 19;\nstatic_assert(FRA_UID_START > FRA_MAX,\n             \"Android-specific FRA_UID_{START,END} values also assigned in Linux uapi. \"\n             \"Check that these values match what the kernel does and then update this assertion.\");\n",
     "// VeraDroid: the kernel here is mainline 5.15, uid rules use FRA_UID_RANGE (20) instead of Android's FRA_UID_START/END\n"),
    ("system/netd/server/RouteController.cpp",
     "    rtattr fraIifName = { U16_RTA_LENGTH(iifLength), FRA_IIFNAME };\n    rtattr fraOifName = { U16_RTA_LENGTH(oifLength), FRA_OIFNAME };\n\n    iovec iov[] = {",
     "    rtattr fraIifName = { U16_RTA_LENGTH(iifLength), FRA_IIFNAME };\n    rtattr fraOifName = { U16_RTA_LENGTH(oifLength), FRA_OIFNAME };\n    uint32_t uidRange[2] = { (uint32_t) uidStart, (uint32_t) uidEnd };\n\n    iovec iov[] = {"),
    ("system/netd/server/RouteController.cpp",
     "        { &FRATTR_UID_START, isUidRule ? sizeof(FRATTR_UID_START) : 0 },\n        { &uidStart,         isUidRule ? sizeof(uidStart) : 0 },\n        { &FRATTR_UID_END,   isUidRule ? sizeof(FRATTR_UID_END) : 0 },\n        { &uidEnd,           isUidRule ? sizeof(uidEnd) : 0 },\n",
     "        { &FRATTR_UID_RANGE, isUidRule ? sizeof(FRATTR_UID_RANGE) : 0 },\n        { uidRange,          isUidRule ? sizeof(uidRange) : 0 },\n"),
    # 属性服务的权限检查完全靠 SELinux：先 getpeercon() 取对端上下文，取不到就拒绝。PW6 等内核编进了 SELinux（没加载策略），
    # getpeercon 能返回东西，selinux_check_access 在“未启用”时放行；3.0.35 的老 Kindle（PW2 / PW3）内核根本没有 SELinux，
    # getpeercon 失败 → 所有 setprop 都被拒（dmesg "sys_prop: permission denied"），包括 sys.boot_completed：
    # 宿主等不到开机完成，显示桥一直挡着（PW3 白屏），init.kindle.rc 里 boot_completed 触发的设置也不跑。
    # 容器里 SELinux 一律“未启用”，这时直接放行（PW6 上结果和以前一样，因为 selinux_check_access 本来就放行）。
    ("system/core/init/property_service.cpp",
     "    property_audit_data audit_data;\n\n    if (!sctx)\n        goto err;",
     "    property_audit_data audit_data;\n\n    if (is_selinux_enabled() <= 0)\n        return 1;   // VeraDroid: no SELinux in the container (3.0 kernels: getpeercon fails)\n\n    if (!sctx)\n        goto err;"),
    # 老 Kindle 内核（3.0.35 / 4.1.15）没有 /proc/sys/vm/mmap_rnd_bits（4.5 才有）：N 的 init 把“文件打不开”当安全失败，
    # 直接重启进 recovery。内核没有这个设置就没有可调的，按成功处理；文件存在时行为不变。
    ("system/core/init/init.cpp",
     "    std::ifstream inf(path, std::fstream::in);\n    if (!inf) {\n        return false;\n    }",
     "    std::ifstream inf(path, std::fstream::in);\n    if (!inf) {\n        return access(path.c_str(), F_OK) != 0; // VeraDroid: kernel < 4.5 has no such knob, nothing to raise\n    }"),
    # 宿主命名空间（chroot）模式：3.0 内核没有 PID / mount 命名空间，reboot() 会重启整台 Kindle，
    # remount_ro 会把 Kindle 的分区改成只读。宿主在这种模式下建 /dev/vdchroot：这时不碰内核，改为请宿主停掉 VeraDroid。
    # PW6 等有命名空间的机型没有这个文件，行为不变（命名空间里的 reboot() 只结束容器）。
    ("system/core/libcutils/android_reboot.c",
     "    int ret;\n    remount_ro(cb_on_remount);\n    switch (cmd) {",
     "    int ret;\n    if (access(\"/dev/vdchroot\", F_OK) == 0) { /* VeraDroid: never reboot / remount the Kindle itself */\n        int fd = open(\"/dev/kfb/ctl/cmd\", O_WRONLY | O_NONBLOCK | O_CLOEXEC);\n        if (fd >= 0) {\n            const char *c = (cmd == (int)ANDROID_RB_RESTART) ? \"restart\\n\" : \"stop\\n\";\n            if (write(fd, c, strlen(c)) < 0) { /* the host may be gone */ }\n            close(fd);\n        }\n        return -1;\n    }\n    remount_ro(cb_on_remount);\n    switch (cmd) {"),
    # 共用宿主网络（hostnet）模式：3.0 内核的老 Kindle 没有 net 命名空间，Android 和 Kindle 用同一个网络栈。
    # 宿主在 cmdline 里给 androidboot.vdhostnet=1。这时 netd 不许碰 Kindle 的网络：iptables / iptables-restore、
    # 策略路由、网卡地址和开关全部变成空操作（DNS 代理等照常）。有 net 命名空间的机型没有这个属性，行为不变。
    ("system/netd/server/NetdConstants.cpp",
     "#include <cutils/log.h>\n#include <logwrap/logwrap.h>\n",
     "#include <cutils/log.h>\n#include <cutils/properties.h>\n#include <logwrap/logwrap.h>\n"),
    ("system/netd/server/NetdConstants.cpp",
     "static int execIptablesCommand(int argc, const char *argv[], bool silent) {\n    int res;\n    int status;\n",
     "// VeraDroid: true when Android shares the Kindle's own network stack (no net namespace, see small-patches.py)\nbool vdHostNet() {\n    static int cached = -1;\n    if (cached < 0) {\n        char v[PROPERTY_VALUE_MAX];\n        property_get(\"ro.boot.vdhostnet\", v, \"0\");\n        cached = !strcmp(v, \"1\");\n    }\n    return cached;\n}\n\nstatic int execIptablesCommand(int argc, const char *argv[], bool silent) {\n    if (vdHostNet()) return 0;  // VeraDroid: never touch the Kindle's firewall\n    int res;\n    int status;\n"),
    ("system/netd/server/NetdConstants.cpp",
     "static int execIptablesRestoreCommand(const char *cmd, const std::string& commands) {\n",
     "static int execIptablesRestoreCommand(const char *cmd, const std::string& commands) {\n    if (vdHostNet()) return 0;  // VeraDroid: never touch the Kindle's firewall\n"),
    ("system/netd/server/NetdConstants.h",
     "bool isIfaceName(const char *name);\n",
     "bool isIfaceName(const char *name);\nbool vdHostNet();  // VeraDroid: Android shares the Kindle's network stack\n"),
    ("system/netd/server/RouteController.cpp",
     "int RouteController::Init(unsigned localNetId) {\n    if (int ret = flushRules()) {",
     "int RouteController::Init(unsigned localNetId) {\n    if (vdHostNet()) return 0;  // VeraDroid: leave the Kindle's routing alone\n    if (int ret = flushRules()) {"),
    ("system/netd/server/RouteController.cpp",
     "                                    const char* oif, uid_t uidStart, uid_t uidEnd) {\n    // Ensure that if you set a bit in the fwmark",
     "                                    const char* oif, uid_t uidStart, uid_t uidEnd) {\n    if (vdHostNet()) return 0;  // VeraDroid: leave the Kindle's routing alone\n    // Ensure that if you set a bit in the fwmark"),
    ("system/netd/server/RouteController.cpp",
     "                                     const char* destination, const char* nexthop) {\n    // At least the destination must be non-null.",
     "                                     const char* destination, const char* nexthop) {\n    if (vdHostNet()) return 0;  // VeraDroid: leave the Kindle's routing alone\n    // At least the destination must be non-null."),
    # hostnet：上面把 modifyIpRule 改成了“什么都不做、返回 0”，可 clearTetheringRules 是 while (ret == 0) 一直删到 ENOENT 为止——
    # 永远等不到，死循环，而且拿着 netd 的全局锁。Kindle 的 wlan0 一断（关 Wi-Fi、休眠时驱动卸载、换网络），ConnectivityService
    # 让 netd 把它移出网络（network interface remove），netd 就卡死在这里、占满一个核：之后所有 netd 命令超时，网络注册不回来，
    # DNS 也不通，只有重启 Android 才好（用户：“休眠后网络没了，退出重进才好”、“读着读着断网”；pw5-516211 模拟器复现）。
    ("system/netd/server/RouteController.cpp",
     "WARN_UNUSED_RESULT int clearTetheringRules(const char* inputInterface) {\n    int ret = 0;\n",
     "WARN_UNUSED_RESULT int clearTetheringRules(const char* inputInterface) {\n    if (vdHostNet()) return 0;  // VeraDroid vdhostnet-v2: modifyIpRule is a no-op here, the loop below would never end\n    int ret = 0;\n"),
    ("system/netd/server/RouteController.cpp",
     "#include \"Fwmark.h\"\n",
     "#include \"Fwmark.h\"\n#include \"NetdConstants.h\"\n"),
    ("system/netd/server/CommandListener.cpp",
     "    if (!strcmp(argv[1], \"list\")) {\n        DIR *d;\n        struct dirent *de;\n",
     "    // VeraDroid hostnet: the interfaces are the Kindle's own (wlan0): reading is fine, changing is not\n    if (vdHostNet() && strcmp(argv[1], \"list\") && strcmp(argv[1], \"getcfg\")) {\n        cli->sendMsg(ResponseCode::CommandOkay, \"VeraDroid hostnet: interface left unchanged\", false);\n        return 0;\n    }\n\n    if (!strcmp(argv[1], \"list\")) {\n        DIR *d;\n        struct dirent *de;\n"),
    # 以太网服务：hostnet 时只跟踪宿主写在 /dev/kfb/hostnet 里的网卡，不跑 DHCP / 静态配置（那会改 Kindle 的网卡），
    # 直接用宿主写好的地址、网关、DNS 注册网络（VdHostNet.java）。
    ("frameworks/opt/net/ethernet/java/com/android/server/ethernet/EthernetNetworkFactory.java",
     "        mIfaceMatch = context.getResources().getString(\n                com.android.internal.R.string.config_ethernet_iface_regex);\n",
     "        mIfaceMatch = context.getResources().getString(\n                com.android.internal.R.string.config_ethernet_iface_regex);\n        final String vdHostIface = VdHostNet.iface();  // VeraDroid: shared Kindle network\n        if (vdHostIface != null) mIfaceMatch = java.util.regex.Pattern.quote(vdHostIface);\n"),
    # 以前的中间版本（只有 VdHostNet.linkProperties 那一行）打过的源码树：升级成最终版本。干净的源码树里没有这段，跳过。
    # 必须排在下面“原版 → 最终版”那一条前面：中间版本的树里没有原版那行，那一条会报 text not found。
    ('frameworks/opt/net/ethernet/java/com/android/server/ethernet/EthernetNetworkFactory.java',
     '                final LinkProperties vdHostLp = VdHostNet.linkProperties(mIface);  // VeraDroid\n                if (vdHostLp != null) {\n                    linkProperties = vdHostLp;\n                } else if (config.getIpAssignment() == IpAssignment.STATIC) {',
     '                final LinkProperties vdHostLp = VdHostNet.enabled() ? VdHostNet.waitForKindle(mIface) : null;  // VeraDroid: never DHCP in hostnet\n                if (VdHostNet.enabled() && vdHostLp == null) {\n                    Log.i(TAG, "VeraDroid hostnet: provisioning of " + mIface + " stopped before the Kindle configured it");\n                    synchronized(EthernetNetworkFactory.this) { mIpProvisioningThread = null; }\n                    return;\n                } else if (vdHostLp != null) {\n                    linkProperties = vdHostLp;\n                } else if (config.getIpAssignment() == IpAssignment.STATIC) {', "optional"),
    ('frameworks/opt/net/ethernet/java/com/android/server/ethernet/EthernetNetworkFactory.java',
     '                if (config.getIpAssignment() == IpAssignment.STATIC) {',
     '                final LinkProperties vdHostLp = VdHostNet.enabled() ? VdHostNet.waitForKindle(mIface) : null;  // VeraDroid: never DHCP in hostnet\n                if (VdHostNet.enabled() && vdHostLp == null) {\n                    Log.i(TAG, "VeraDroid hostnet: provisioning of " + mIface + " stopped before the Kindle configured it");\n                    synchronized(EthernetNetworkFactory.this) { mIpProvisioningThread = null; }\n                    return;\n                } else if (vdHostLp != null) {\n                    linkProperties = vdHostLp;\n                } else if (config.getIpAssignment() == IpAssignment.STATIC) {'),
    # 京东读书 / 京东读书专业版（com.jingdong.jdsdk.utils.NetUtils.getSummaryType、NetWorkUtils、jd.wjlogin_sdk）等国产应用
    # 硬编码只认 TYPE_WIFI(1) / TYPE_MOBILE(0) / TRANSPORT_WIFI，看到 TYPE_ETHERNET(9) 直接判离线（"一直没网络，登录不上"）。
    # Kindle 本身就是 Wi-Fi 设备，以太网工厂对外统一上报 TYPE_WIFI / "WIFI" / TRANSPORT_WIFI（底层仍走 eth0/VdHostNet）。
    ('frameworks/opt/net/ethernet/java/com/android/server/ethernet/EthernetNetworkFactory.java',
     '    EthernetNetworkFactory(RemoteCallbackList<IEthernetServiceListener> listeners) {\n'
     '        mNetworkInfo = new NetworkInfo(ConnectivityManager.TYPE_ETHERNET, 0, NETWORK_TYPE, "");',
     '    EthernetNetworkFactory(RemoteCallbackList<IEthernetServiceListener> listeners) {\n'
     '        mNetworkInfo = new NetworkInfo(ConnectivityManager.TYPE_WIFI, 0, "WIFI", ""); // VeraDroid: report Wi-Fi to apps'),
    ('frameworks/opt/net/ethernet/java/com/android/server/ethernet/EthernetNetworkFactory.java',
     '            mNetworkAgent = null;\n'
     '            mNetworkInfo = new NetworkInfo(ConnectivityManager.TYPE_ETHERNET, 0, NETWORK_TYPE, "");',
     '            mNetworkAgent = null;\n'
     '            mNetworkInfo = new NetworkInfo(ConnectivityManager.TYPE_WIFI, 0, "WIFI", ""); // VeraDroid: report Wi-Fi to apps'),
    ('frameworks/opt/net/ethernet/java/com/android/server/ethernet/EthernetNetworkFactory.java',
     '        setInterfaceInfoLocked("", null);\n'
     '        mNetworkInfo = new NetworkInfo(ConnectivityManager.TYPE_ETHERNET, 0, NETWORK_TYPE, "");',
     '        setInterfaceInfoLocked("", null);\n'
     '        mNetworkInfo = new NetworkInfo(ConnectivityManager.TYPE_WIFI, 0, "WIFI", ""); // VeraDroid: report Wi-Fi to apps'),
    ('frameworks/opt/net/ethernet/java/com/android/server/ethernet/EthernetNetworkFactory.java',
     '        mNetworkCapabilities.addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET);',
     '        mNetworkCapabilities.addTransportType(NetworkCapabilities.TRANSPORT_WIFI); // VeraDroid: report Wi-Fi transport'),
    # 系统里没有 FusedLocation 应用：LocationManagerService.systemRunning() 在这里抛 IllegalStateException，
    # SystemServer 记一条 "BOOT FAILURE Notifying Location Service running"（每次开机一个 wtf + dropbox 记录），
    # 而且位置服务的初始化就停在半路（后面的 passive 之外的提供者、设置监听、用户切换监听都没装上），
    # 应用调 LocationManager 时可能在 system_server 里踩到没初始化的字段。阅读器不需要定位：记一行日志，接着初始化完。
    ("frameworks/base/services/core/java/com/android/server/LocationManagerService.java",
     "        throw new IllegalStateException(\"Unable to find a fused location provider that is in the \"",
     "        if (true) { Log.w(TAG, \"VeraDroid: no fused location provider in the system image, continuing without one\"); return; }\n        throw new IllegalStateException(\"Unable to find a fused location provider that is in the \""),
    # ---- 2026-11-13 事故（PW6 5.20.2 真机：/data/data 全部被删、Kindle 的 documents 被清空）----
    # 链条：PackageManager 开机时“距上次 fstrim 超过 3 天”就强制 fstrim → vold 的 TrimTask 读不到 fstab（容器里没有）解引用空指针、段错误
    # → vold 重启的几秒里 PackageManager 准备用户 0 的存储（prepareUserStorage）失败 "missing output stream"
    # → prepareUserDataLI 的 catch 调 destroyUserDataLI → installd destroy_user_data 递归删 /data/user_de/0（指向 /data/data 的链接）、
    #   /data/data、/data/misc/user/0、/data/media/0，并穿过 /data/media/0/KindleLibrary 上的 bind 挂载删光了 Kindle 的书。
    # 1. vold：没有 fstab 时不 trim（以前直接段错误）
    ("system/vold/TrimTask.cpp",
     "    fstab = fs_mgr_read_fstab(android::vold::DefaultFstabPath().c_str());\n    for (int i = 0; i < fstab->num_entries; i++) {",
     "    fstab = fs_mgr_read_fstab(android::vold::DefaultFstabPath().c_str());\n    if (fstab == NULL) { LOG(WARNING) << \"VeraDroid: no fstab, nothing to trim\"; return; }  // was a NULL dereference (SIGSEGV)\n    for (int i = 0; i < fstab->num_entries; i++) {"),
    # 2. PackageManager：准备用户存储失败（vold 暂时连不上等）绝不删用户的数据，只记下来、稍等再试一次
    ("frameworks/base/services/core/java/com/android/server/pm/PackageManagerService.java",
     "        } catch (Exception e) {\n            logCriticalInfo(Log.WARN, \"Destroying user \" + userId + \" on volume \" + volumeUuid\n                    + \" because we failed to prepare: \" + e);\n            destroyUserDataLI(volumeUuid, userId,\n                    StorageManager.FLAG_STORAGE_DE | StorageManager.FLAG_STORAGE_CE);\n\n            if (allowRecover) {\n                // Try one last time; if we fail again we're really in trouble\n                prepareUserDataLI(volumeUuid, userId, userSerial, flags, false);\n            }\n        }",
     "        } catch (Exception e) {\n            // VeraDroid: never wipe a user because preparing its storage failed (e.g. vold restarting): that wiped\n            // /data/data and, through a bind mount, the Kindle's own books (2026-11-13). Log it and try once more.\n            logCriticalInfo(Log.WARN, \"NOT destroying user \" + userId + \" on volume \" + volumeUuid\n                    + \" although we failed to prepare (VeraDroid): \" + e);\n            if (allowRecover) {\n                SystemClock.sleep(3000);\n                prepareUserDataLI(volumeUuid, userId, userSerial, flags, false);\n            }\n        }"),
    # 3. 序列号对不上 / 找不到用户时也不删用户 0（只有用户 0，删了就是全部应用数据）
    ("frameworks/base/services/core/java/com/android/server/pm/PackageManagerService.java",
     "            if (destroyUser) {\n                synchronized (mInstallLock) {",
     "            if (destroyUser && userId == UserHandle.USER_SYSTEM) {\n                logCriticalInfo(Log.WARN, \"VeraDroid: NOT destroying user 0 directory \" + file);\n                destroyUser = false;\n            }\n            if (destroyUser) {\n                synchronized (mInstallLock) {"),
    # 3b. 准备应用数据目录失败时（createAppData 出错）不删这个系统应用的数据再重建：线上 0.88 / 0.96 的 installd 在没有 SELinux 时
    #     restorecon 失败，于是每次开机都把所有系统应用（桌面、输入法、设置存储……）的数据目录删掉重建（uiderrors.txt 里的
    #     "Failed to create app data ... trying to recover" / "Recovery failed!"，模拟器 pw6bt-5202 上每次开机 38 个）。只记日志、原样重试一次。
    ("frameworks/base/services/core/java/com/android/server/pm/PackageManagerService.java",
     "                logCriticalInfo(Log.ERROR, \"Failed to create app data for \" + packageName\n                        + \", but trying to recover: \" + e);\n                destroyAppDataLeafLIF(pkg, userId, flags);\n",
     "                logCriticalInfo(Log.ERROR, \"Failed to create app data for \" + packageName\n                        + \", retrying WITHOUT destroying its data (VeraDroid): \" + e);\n"),
    # 4. installd：递归删除不进入挂载点（bind 挂载和 data 常在同一个文件系统上，st_dev 一样，只能查 mountinfo）
    ("frameworks/native/cmds/installd/utils.cpp",
     "#include <sys/statfs.h>\n",
     "#include <sys/statfs.h>\n#include <limits.h>   // VeraDroid: vd_is_mount_point\n#include <stdio.h>\n#include <string.h>\n#include <unistd.h>\n"),
    ("frameworks/native/cmds/installd/utils.cpp",
     "static int _delete_dir_contents(DIR *d,\n                                int (*exclusion_predicate)(const char *name, const int is_dir))\n{",
     "// VeraDroid: is the directory open on fd the root of a mount (e.g. the Kindle library bound into /data)?\nstatic bool vd_is_mount_point(int fd) {\n    char lnk[64], path[PATH_MAX];\n    snprintf(lnk, sizeof(lnk), \"/proc/self/fd/%d\", fd);\n    ssize_t n = readlink(lnk, path, sizeof(path) - 1);\n    if (n <= 0) return false;\n    path[n] = 0;\n    FILE* f = fopen(\"/proc/self/mountinfo\", \"re\");\n    if (f == NULL) return false;\n    char line[1024], mp[PATH_MAX];\n    bool hit = false;\n    while (!hit && fgets(line, sizeof(line), f)) {\n        if (sscanf(line, \"%*s %*s %*s %*s %4095s\", mp) == 1 && strcmp(mp, path) == 0) hit = true;\n    }\n    fclose(f);\n    return hit;\n}\n\nstatic int _delete_dir_contents(DIR *d,\n                                int (*exclusion_predicate)(const char *name, const int is_dir))\n{"),
    ("frameworks/native/cmds/installd/utils.cpp",
     "            subfd = openat(dfd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);\n            if (subfd < 0) {\n                ALOGE(\"Couldn't openat %s: %s\\n\", name, strerror(errno));\n                result = -1;\n                continue;\n            }\n            subdir = fdopendir(subfd);",
     "            subfd = openat(dfd, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);\n            if (subfd < 0) {\n                ALOGE(\"Couldn't openat %s: %s\\n\", name, strerror(errno));\n                result = -1;\n                continue;\n            }\n            if (vd_is_mount_point(subfd)) {   // VeraDroid: never delete through a mount point\n                ALOGE(\"VeraDroid: not deleting inside mount point %s\\n\", name);\n                close(subfd);\n                result = -1;\n                continue;\n            }\n            subdir = fdopendir(subfd);"),
    # ---- 没有 GPU 时让 Chromium WebView 能显示网页正文（docs/webview-nogpu.md）----
    # WebView 52 只有在它的 GPU 线程拿到 GLES2 上下文时才建“同步合成器”，View.onDraw 的软件绘制（DemandDrawSw）全靠它；
    # 拿不到（libagl 只有 GLES1，或 --disable-gpu）就退回浏览器专用的合成器，网页正文永远是空白。
    # 办法：libagl 多给两个“只支持 ES2”的 RGBA8888 配置；在这种配置上建的上下文用一个什么都不画的 GLES2
    # （device/veradroid/kindle/nullgles2）。网页内容仍由 CPU 画在应用的软件画布上；SurfaceFlinger 等一切 ES1 配置不受影响。
    ("frameworks/native/opengl/libagl/egl.cpp",
     "static configs_t const gConfigs[] = {",
     "// VeraDroid: ES2-only configs. Contexts on them get the null GLES2 table (libGLESv2_vdnull, see EGL/eglApi.cpp):\n"
     "// Chromium WebView needs a GLES2 context to exist, while it draws the page with the CPU on a software canvas.\n"
     "static config_pair_t const config_8_attribute_list[] = {\n"
     "        { EGL_BUFFER_SIZE,     32 },\n        { EGL_ALPHA_SIZE,       8 },\n        { EGL_BLUE_SIZE,        8 },\n"
     "        { EGL_GREEN_SIZE,       8 },\n        { EGL_RED_SIZE,         8 },\n        { EGL_DEPTH_SIZE,       0 },\n"
     "        { EGL_CONFIG_ID,        8 },\n        { EGL_NATIVE_VISUAL_ID, GGL_PIXEL_FORMAT_RGBA_8888 },\n"
     "        { EGL_SURFACE_TYPE,     EGL_WINDOW_BIT|EGL_PBUFFER_BIT|EGL_PIXMAP_BIT },\n"
     "        { EGL_RENDERABLE_TYPE,  EGL_OPENGL_ES2_BIT },\n};\n\n"
     "static config_pair_t const config_9_attribute_list[] = {\n"
     "        { EGL_BUFFER_SIZE,     32 },\n        { EGL_ALPHA_SIZE,       8 },\n        { EGL_BLUE_SIZE,        8 },\n"
     "        { EGL_GREEN_SIZE,       8 },\n        { EGL_RED_SIZE,         8 },\n        { EGL_DEPTH_SIZE,      16 },\n"
     "        { EGL_CONFIG_ID,        9 },\n        { EGL_NATIVE_VISUAL_ID, GGL_PIXEL_FORMAT_RGBA_8888 },\n"
     "        { EGL_SURFACE_TYPE,     EGL_WINDOW_BIT|EGL_PBUFFER_BIT|EGL_PIXMAP_BIT },\n"
     "        { EGL_RENDERABLE_TYPE,  EGL_OPENGL_ES2_BIT },\n};\n\n"
     "static configs_t const gConfigs[] = {"),
    ("frameworks/native/opengl/libagl/egl.cpp",
     "        { config_7_attribute_list, NELEM(config_7_attribute_list) },\n};",
     "        { config_7_attribute_list, NELEM(config_7_attribute_list) },\n"
     "        { config_8_attribute_list, NELEM(config_8_attribute_list) },  // VeraDroid: ES2-only (null GLES2)\n"
     "        { config_9_attribute_list, NELEM(config_9_attribute_list) },\n};"),
    ("frameworks/native/opengl/libagl/egl.cpp",
     "    case 7:\n        pixelFormat = GGL_PIXEL_FORMAT_A_8;\n        depthFormat = GGL_PIXEL_FORMAT_Z_16;\n        break;\n    default:",
     "    case 7:\n        pixelFormat = GGL_PIXEL_FORMAT_A_8;\n        depthFormat = GGL_PIXEL_FORMAT_Z_16;\n        break;\n"
     "    case 8:     // VeraDroid: ES2-only configs\n        pixelFormat = GGL_PIXEL_FORMAT_RGBA_8888;\n        depthFormat = 0;\n        break;\n"
     "    case 9:\n        pixelFormat = GGL_PIXEL_FORMAT_RGBA_8888;\n        depthFormat = GGL_PIXEL_FORMAT_Z_16;\n        break;\n    default:"),
    # 只有 ES2-only 配置上的上下文用 GLESv2 表（空 GLES2）；其余（libagl 原有配置，SurfaceFlinger 也在其中）一律用 GLESv1 表，
    # 两张表原来都从 libagl 按同一份函数名填，所以这些上下文的行为和以前完全一样。
    # 当白名单进程启用 SwiftShader 时跳过此降级，保留真正的 GLESv2 函数表。
    ("frameworks/native/opengl/libs/EGL/eglApi.cpp",
     "namespace android {\n",
     "namespace android {\nbool vdUseSwiftShader(); // VeraDroid: defined in Loader.cpp\n"),
    ("frameworks/native/opengl/libs/EGL/eglApi.cpp",
     "            if (version == egl_connection_t::GLESv2_INDEX) {\n"
     "                // VeraDroid: no GPU. GLESv2 table = null GLES2, only for libagl's ES2-only configs\n"
     "                EGLint rt = 0;\n"
     "                if (cnx->egl.eglGetConfigAttrib(dp->disp.dpy, config, EGL_RENDERABLE_TYPE, &rt) &&\n"
     "                        (rt & EGL_OPENGL_ES_BIT)) {\n"
     "                    version = egl_connection_t::GLESv1_INDEX;\n"
     "                }\n"
     "            }\n"
     "            egl_context_t* c = new egl_context_t(dpy, context, config, cnx,\n                    version);",
     "            if (version == egl_connection_t::GLESv2_INDEX && !vdUseSwiftShader()) {\n"
     "                // VeraDroid: no GPU. GLESv2 table = null GLES2, only for libagl's ES2-only configs\n"
     "                EGLint rt = 0;\n"
     "                if (cnx->egl.eglGetConfigAttrib(dp->disp.dpy, config, EGL_RENDERABLE_TYPE, &rt) &&\n"
     "                        (rt & EGL_OPENGL_ES_BIT)) {\n"
     "                    version = egl_connection_t::GLESv1_INDEX;\n"
     "                }\n"
     "            }\n"
     "            egl_context_t* c = new egl_context_t(dpy, context, config, cnx,\n                    version);", "optional"),
    ("frameworks/native/opengl/libs/EGL/eglApi.cpp",
     "            egl_context_t* c = new egl_context_t(dpy, context, config, cnx,\n                    version);",
     "            if (version == egl_connection_t::GLESv2_INDEX && !vdUseSwiftShader()) {\n"
     "                // VeraDroid: no GPU. GLESv2 table = null GLES2, only for libagl's ES2-only configs\n"
     "                EGLint rt = 0;\n"
     "                if (cnx->egl.eglGetConfigAttrib(dp->disp.dpy, config, EGL_RENDERABLE_TYPE, &rt) &&\n"
     "                        (rt & EGL_OPENGL_ES_BIT)) {\n"
     "                    version = egl_connection_t::GLESv1_INDEX;\n"
     "                }\n"
     "            }\n"
     "            egl_context_t* c = new egl_context_t(dpy, context, config, cnx,\n                    version);"),
    ("frameworks/native/opengl/libs/EGL/Loader.cpp",
     "    if (mask & GLESv2) {\n"
     "      // VeraDroid: no GPU. The GLESv2 table is a null GLES2 (libGLESv2_vdnull) when it is installed;\n"
     "      // eglCreateContext only gives it to contexts on libagl's ES2-only configs (Chromium WebView's GPU thread).\n"
     "      void* vdnull = dlopen(\"libGLESv2_vdnull.so\", RTLD_NOW | RTLD_LOCAL);\n"
     "      getProcAddressType vdget = vdnull ? (getProcAddressType)dlsym(vdnull, \"vdnull_gles2_get_proc\") : NULL;\n"
     "      init_api(vdget ? vdnull : dso, gl_names,\n            (__eglMustCastToProperFunctionPointerType*)\n"
     "                &cnx->hooks[egl_connection_t::GLESv2_INDEX]->gl,\n            vdget ? vdget : getProcAddress);\n    }",
     "    if (mask & GLESv2) {\n"
     "      // VeraDroid: when SwiftShader is active for this process, bind its real GLESv2 table;\n"
     "      // otherwise use null GLES2 (libGLESv2_vdnull) for libagl's ES2-only configs (Chromium WebView).\n"
     "      void* vdnull = vdUseSwiftShader() ? NULL : dlopen(\"libGLESv2_vdnull.so\", RTLD_NOW | RTLD_LOCAL);\n"
     "      getProcAddressType vdget = vdnull ? (getProcAddressType)dlsym(vdnull, \"vdnull_gles2_get_proc\") : NULL;\n"
     "      init_api(vdget ? vdnull : dso, gl_names,\n            (__eglMustCastToProperFunctionPointerType*)\n"
     "                &cnx->hooks[egl_connection_t::GLESv2_INDEX]->gl,\n            vdget ? vdget : getProcAddress);\n    }", "optional"),
    ("frameworks/native/opengl/libs/EGL/Loader.cpp",
     "    if (mask & GLESv2) {\n      init_api(dso, gl_names,\n            (__eglMustCastToProperFunctionPointerType*)\n"
     "                &cnx->hooks[egl_connection_t::GLESv2_INDEX]->gl,\n            getProcAddress);\n    }",
     "    if (mask & GLESv2) {\n"
     "      // VeraDroid: when SwiftShader is active for this process, bind its real GLESv2 table;\n"
     "      // otherwise use null GLES2 (libGLESv2_vdnull) for libagl's ES2-only configs (Chromium WebView).\n"
     "      void* vdnull = vdUseSwiftShader() ? NULL : dlopen(\"libGLESv2_vdnull.so\", RTLD_NOW | RTLD_LOCAL);\n"
     "      getProcAddressType vdget = vdnull ? (getProcAddressType)dlsym(vdnull, \"vdnull_gles2_get_proc\") : NULL;\n"
     "      init_api(vdget ? vdnull : dso, gl_names,\n            (__eglMustCastToProperFunctionPointerType*)\n"
     "                &cnx->hooks[egl_connection_t::GLESv2_INDEX]->gl,\n            vdget ? vdget : getProcAddress);\n    }"),
    # SurfaceFlinger 先找 ES2 配置：现在 libagl 有了 ES2-only（空 GLES2）配置，必须先要 ES1，否则合成什么都画不出来
    ("frameworks/native/services/surfaceflinger/RenderEngine/RenderEngine.cpp",
     "    // First try to get an ES2 config\n    err = selectEGLConfig(display, format, EGL_OPENGL_ES2_BIT, &config);\n    if (err != NO_ERROR) {\n"
     "        // If ES2 fails, try ES1\n        err = selectEGLConfig(display, format, EGL_OPENGL_ES_BIT, &config);",
     "    // VeraDroid: libagl's real configs are ES1; its ES2-only configs draw nothing (null GLES2 for WebView)\n"
     "    err = selectEGLConfig(display, format, EGL_OPENGL_ES_BIT, &config);\n    if (err != NO_ERROR) {\n"
     "        err = selectEGLConfig(display, format, EGL_OPENGL_ES2_BIT, &config);"),
    # ---- 早先只在构建机源码树里、没进 git 的两个补丁（2026-11-13 补进来，镜像要能从 git 重现）----
    # zygote 的 fd 白名单：5.17 等老内核会多出不认识的描述符（ashmem / binder），7.1 直接 abort zygote。跳过它们。
    # （线上包另外带一份打了这个补丁的 libandroid_runtime.so，安装器覆盖进镜像。）
    # installd：容器里没有 SELinux 策略，getfilecon / restorecon 失败不能让应用数据目录创建失败。
    ('frameworks/base/core/jni/fd_utils-inl.h',
     '\n      FileDescriptorInfo* info = FileDescriptorInfo::createFromFd(fd);\n      if (info == NULL) {\n        if (closedir(d) == -1) {\n          ALOGE("Unable to close directory : %s", strerror(errno));\n        }\n        return NULL;\n      }\n      open_fd_map[fd] = info;\n    }',
     '\n      FileDescriptorInfo* info = FileDescriptorInfo::createFromFd(fd);\n      if (info == NULL) {\n        // VeraDroid: old Kindle kernels expose extra fds (ashmem/binder)\n        // that Android 7.1\'s whitelist does not know. Skip them instead of\n        // aborting zygote, then let the child inherit them as before.\n        ALOGW("VeraDroid: skipping non-whitelisted zygote fd %d", fd);\n        continue;\n      }\n      open_fd_map[fd] = info;\n    }'),
    ('frameworks/base/core/jni/fd_utils-inl.h',
     "          delete it->second;\n          it->second = FileDescriptorInfo::createFromFd(*element);\n          if (it->second == NULL) {\n            // The descriptor no longer no longer refers to a whitelisted file.\n            // We flag an error and remove it from the list of files we're\n            // tracking.\n            error = true;\n            it = open_fd_map_.erase(it);\n          } else {\n            // Successfully restatted the file, move on to the next open FD.",
     '          delete it->second;\n          it->second = FileDescriptorInfo::createFromFd(*element);\n          if (it->second == NULL) {\n            ALOGW("VeraDroid: restat ignoring non-whitelisted fd %d", *element);\n            it = open_fd_map_.erase(it);\n          } else {\n            // Successfully restatted the file, move on to the next open FD.'),
    ('frameworks/base/core/jni/fd_utils-inl.h',
     '        const int fd = (*it);\n        FileDescriptorInfo* info = FileDescriptorInfo::createFromFd(fd);\n        if (info == NULL) {\n          // A newly opened file is not on the whitelist. Flag an error and\n          // continue.\n          error = true;\n        } else {\n          // Track the newly opened file.\n          open_fd_map_[fd] = info;',
     '        const int fd = (*it);\n        FileDescriptorInfo* info = FileDescriptorInfo::createFromFd(fd);\n        if (info == NULL) {\n          ALOGW("VeraDroid: restat ignoring new non-whitelisted fd %d", fd);\n          continue;\n        } else {\n          // Track the newly opened file.\n          open_fd_map_[fd] = info;'),
    ('frameworks/native/cmds/installd/commands.cpp',
     '    // libselinux. Not needed here.\n\n    if (lgetfilecon(path.c_str(), &before) < 0) {\n        PLOG(ERROR) << "Failed before getfilecon for " << path;\n        goto fail;\n    }\n    if (selinux_android_restorecon_pkgdir(path.c_str(), seinfo, uid, 0) < 0) {\n        PLOG(ERROR) << "Failed top-level restorecon for " << path;\n        goto fail;\n    }\n    if (lgetfilecon(path.c_str(), &after) < 0) {\n        PLOG(ERROR) << "Failed after getfilecon for " << path;\n        goto fail;\n    }\n\n    // If the initial top-level restorecon above changed the label, then go',
     '    // libselinux. Not needed here.\n\n    if (lgetfilecon(path.c_str(), &before) < 0) {\n        if (errno == ENODATA || errno == ENOTSUP || !is_selinux_enabled()) {\n            // VeraDroid: SELinux is disabled in the container; getfilecon\n            // returns ENOTSUP and must not fail app-data creation.\n            before = strdup("");\n        } else {\n            PLOG(ERROR) << "Failed before getfilecon for " << path;\n            goto fail;\n        }\n    }\n    if (selinux_android_restorecon_pkgdir(path.c_str(), seinfo, uid, 0) < 0) {\n        // This container has no SELinux policy mounted; restorecon cannot\n        // label anything. Treat that as a no-op instead of failing boot data.\n        if (is_selinux_enabled() > 0) {\n            PLOG(ERROR) << "Failed top-level restorecon for " << path;\n            goto fail;\n        }\n    }\n    if (lgetfilecon(path.c_str(), &after) < 0) {\n        if (errno == ENODATA || errno == ENOTSUP || !is_selinux_enabled()) {\n            after = strdup("");\n        } else {\n            PLOG(ERROR) << "Failed after getfilecon for " << path;\n            goto fail;\n        }\n    }\n\n    // If the initial top-level restorecon above changed the label, then go'),
    # 应用崩溃 / 无响应对话框：宿主写了 settings global hide_error_dialogs=1（afterboot.sh），但这个设置是 Android 8 才有的，
    # 7.1 的 AppErrors 只看 mShowDialogs（按键盘 / 触摸屏配置算）和 anr_show_background，于是多看阅读 :eink 进程反复崩溃时
    # 一直弹“屡次停止运行”。这里让 7.1 也认这个设置，语义同 Android 8+：不弹对话框，按“设备不能显示对话框”处理——
    # 崩溃照常记录、进程照常被杀 / 按原规则重启；无响应（ANR）照常记录 traces，然后直接结束该应用（相当于点了“关闭应用”）。
    ("frameworks/base/services/core/java/com/android/server/am/AppErrors.java",
     "            if ((mService.canShowErrorDialogs() || showBackground) && !crashSilenced) {\n                proc.crashDialog = new AppErrorDialog(mContext, mService, data);",
     "            if ((mService.canShowErrorDialogs() || showBackground) && !crashSilenced\n                    && Settings.Global.getInt(mContext.getContentResolver(), \"hide_error_dialogs\", 0) == 0) { // VeraDroid\n                proc.crashDialog = new AppErrorDialog(mContext, mService, data);"),
    ("frameworks/base/services/core/java/com/android/server/am/AppErrors.java",
     "            if (mService.canShowErrorDialogs() || showBackground) {\n                d = new AppNotRespondingDialog(mService,",
     "            if ((mService.canShowErrorDialogs() || showBackground)\n                    && Settings.Global.getInt(mContext.getContentResolver(), \"hide_error_dialogs\", 0) == 0) { // VeraDroid\n                d = new AppNotRespondingDialog(mService,"),
    # ANR 不再一律杀进程（#421 #389 #384 #391）：上面那条让 hide_error_dialogs=1 时不弹 ANR 框，可 7.1 在“弹不了框”时直接
    # killAppAtUsersRequest，后台 ANR 也是直接 kill("bg anr")。512 MB 机型上微信读书冷启动主线程因换页卡 10 秒以上，碰上整分钟的
    # TIME_TICK（闹钟发的有序广播，前台 10 秒超时）就被杀，用户看到“闪退回桌面”。traces 和 dropbox 照常写，之后：
    # - 广播超时（"Broadcast of ..."）、服务超时（"executing service ..."）：只记日志不杀，立刻清掉 notResponding（之后的输入 ANR
    #   照常处理）；同时后台复查主线程，连续 120 秒都不处理消息（真卡死）才按原逻辑处理；
    # - 输入分发超时（"Input dispatching timed out ..."）：先不杀，等最多 10 秒看主线程能不能处理消息，能就当恢复了，还不能才按原逻辑；
    # - 其他（ContentProvider 等）照旧。不弹任何对话框。
    # - 同一进程 10 分钟内再次 ANR 只记一行、不再抓 traces（下一条补丁）。
    # 复查办法：经 binder 给应用发一个 dumpActivity（oneway，在应用主线程上执行，token 为 null 时什么都不写、只关掉管道），
    # 管道读到 EOF = 主线程处理过消息了。复查出错一律按原逻辑处理。settings global vd_anr_grace=0 可退回原行为（不用重编）。
    ("frameworks/base/services/core/java/com/android/server/am/AppErrors.java",
     "        synchronized (mService) {\n"
     "            mService.mBatteryStatsService.noteProcessAnr(app.processName, app.uid);\n"
     "\n"
     "            if (isSilentANR) {\n"
     "                app.kill(\"bg anr\", true);\n"
     "                return;\n"
     "            }\n"
     "\n"
     "            // Set the app's notResponding state, and look up the errorReportReceiver\n"
     "            makeAppNotRespondingLocked(app,\n"
     "                    activity != null ? activity.shortComponentName : null,\n"
     "                    annotation != null ? \"ANR \" + annotation : \"ANR\",\n"
     "                    info.toString());\n",
     "        if (vdDeferAnr(app, activity, aboveSystem, annotation, isSilentANR, info.toString())) { // VeraDroid\n"
     "            return;\n"
     "        }\n"
     "        vdFinishAnr(app, activity, aboveSystem, annotation, isSilentANR, info.toString());\n"
     "    }\n"
     "\n"
     "    // VeraDroid: hide_error_dialogs=1 时广播 / 服务超时不杀，输入超时先复查 10 秒（见 android/small-patches.py）\n"
     "    private static final ArraySet<Integer> sVdAnrChecking = new ArraySet<>();\n"
     "\n"
     "    // 同一进程 10 分钟内再次 ANR（只看会被 vdDeferAnr 接手的三类）：不再整套抓 traces / 写 dropbox\n"
     "    private static final ArrayMap<Integer, Long> sVdLastAnr = new ArrayMap<>();\n"
     "\n"
     "    private boolean vdRecentAnr(ProcessRecord app, String annotation) {\n"
     "        if (annotation == null || app.pid <= 0 || app.pid == MY_PID) return false;\n"
     "        if (!annotation.startsWith(\"Input dispatching timed out\") && !annotation.startsWith(\"Broadcast of \")\n"
     "                && !annotation.startsWith(\"executing service \")) {\n"
     "            return false;\n"
     "        }\n"
     "        final android.content.ContentResolver cr = mContext.getContentResolver();\n"
     "        if (Settings.Global.getInt(cr, \"hide_error_dialogs\", 0) == 0\n"
     "                || Settings.Global.getInt(cr, \"vd_anr_grace\", 1) == 0) {\n"
     "            return false;\n"
     "        }\n"
     "        // 刚解冻 120 秒内的广播 / 服务超时是冻结期间积压下来的（宿主解冻时碰一下 /dev/kfb/thawed），不是应用卡死：\n"
     "        // 只记一行，不抓 traces（抓一次要给所有进程发 SIGQUIT、写文件，几十秒，正好拖慢解冻后的那一阵；性能数据 2026-12-22）\n"
     "        if (!annotation.startsWith(\"Input dispatching timed out\")) {\n"
     "            final long vdThaw = new java.io.File(\"/dev/kfb/thawed\").lastModified();\n"
     "            if (vdThaw > 0 && Math.abs(System.currentTimeMillis() - vdThaw) < 120000) return true;\n"
     "        }\n"
     "        final long now = SystemClock.elapsedRealtime();\n"
     "        synchronized (sVdLastAnr) {\n"
     "            for (int i = sVdLastAnr.size() - 1; i >= 0; i--) {\n"
     "                if (now - sVdLastAnr.valueAt(i) >= 600000) sVdLastAnr.removeAt(i);\n"
     "            }\n"
     "            if (sVdLastAnr.containsKey(app.pid)) return true;\n"
     "            sVdLastAnr.put(app.pid, now);\n"
     "            return false;\n"
     "        }\n"
     "    }\n"
     "\n"
     "    private boolean vdDeferAnr(final ProcessRecord app, final ActivityRecord activity,\n"
     "            final boolean aboveSystem, final String annotation, final boolean isSilentANR,\n"
     "            final String info) {\n"
     "        if (annotation == null) return false;\n"
     "        final android.content.ContentResolver cr = mContext.getContentResolver();\n"
     "        if (Settings.Global.getInt(cr, \"hide_error_dialogs\", 0) == 0\n"
     "                || Settings.Global.getInt(cr, \"vd_anr_grace\", 1) == 0) {\n"
     "            return false;\n"
     "        }\n"
     "        final boolean input = annotation.startsWith(\"Input dispatching timed out\");\n"
     "        if (!input && !annotation.startsWith(\"Broadcast of \")\n"
     "                && !annotation.startsWith(\"executing service \")) {\n"
     "            return false;\n"
     "        }\n"
     "        final android.app.IApplicationThread thread;\n"
     "        final int pid;\n"
     "        synchronized (mService) {\n"
     "            thread = app.thread;\n"
     "            pid = app.pid;\n"
     "            if (thread == null || pid <= 0 || pid == MY_PID || app.killed || app.crashing) {\n"
     "                return false;\n"
     "            }\n"
     "            if (!input) {\n"
     "                // 广播 / 服务：不杀，也不挡住之后的 ANR（输入超时要能照常处理）\n"
     "                app.notResponding = false;\n"
     "                app.notRespondingReport = null;\n"
     "            }\n"
     "        }\n"
     "        final long graceMs = input ? 10000 : 120000;\n"
     "        synchronized (sVdAnrChecking) {\n"
     "            if (!input && sVdAnrChecking.contains(pid)) {\n"
     "                Slog.w(TAG, \"VeraDroid: ANR in \" + app.processName + \" (pid \" + pid\n"
     "                        + \") not killed, main thread check already running: \" + annotation);\n"
     "                return true;\n"
     "            }\n"
     "            sVdAnrChecking.add(pid);\n"
     "        }\n"
     "        Slog.w(TAG, \"VeraDroid: ANR in \" + app.processName + \" (pid \" + pid + \") not killed\"\n"
     "                + (input ? \" yet\" : \"\") + \", checking its main thread for \" + (graceMs / 1000)\n"
     "                + \" s: \" + annotation);\n"
     "        new Thread(\"VdAnrCheck\") {\n"
     "            @Override\n"
     "            public void run() {\n"
     "                final long t0 = SystemClock.uptimeMillis();\n"
     "                boolean ok = vdMainThreadResponds(thread, graceMs);\n"
     "                synchronized (sVdAnrChecking) {\n"
     "                    sVdAnrChecking.remove(pid);\n"
     "                }\n"
     "                synchronized (mService) {\n"
     "                    if (app.pid != pid || app.thread != thread || app.killed) {\n"
     "                        return; // 进程已经没了 / 换了\n"
     "                    }\n"
     "                    if (ok) {\n"
     "                        if (input) {\n"
     "                            app.notResponding = false;\n"
     "                            app.notRespondingReport = null;\n"
     "                        }\n"
     "                        Slog.i(TAG, \"VeraDroid: \" + app.processName + \" (pid \" + pid\n"
     "                                + \") responsive again after \" + (SystemClock.uptimeMillis() - t0)\n"
     "                                + \" ms, ANR not acted on\");\n"
     "                        return;\n"
     "                    }\n"
     "                    if (!input && app.notResponding) {\n"
     "                        return; // 期间另一次 ANR（输入）已经在处理\n"
     "                    }\n"
     "                    app.notResponding = true;\n"
     "                }\n"
     "                Slog.w(TAG, \"VeraDroid: \" + app.processName + \" (pid \" + pid\n"
     "                        + \") main thread still stuck after \" + (graceMs / 1000) + \" s, handling ANR\");\n"
     "                vdFinishAnr(app, activity, aboveSystem, annotation, isSilentANR, info);\n"
     "            }\n"
     "        }.start();\n"
     "        return true;\n"
     "    }\n"
     "\n"
     "    // 主线程在 timeoutMs 内处理了我们发去的消息就返回 true；出错返回 false（按原逻辑处理）\n"
     "    private static boolean vdMainThreadResponds(android.app.IApplicationThread thread, long timeoutMs) {\n"
     "        android.os.ParcelFileDescriptor[] p = null;\n"
     "        try {\n"
     "            p = android.os.ParcelFileDescriptor.createPipe();\n"
     "            thread.dumpActivity(p[1].getFileDescriptor(), null, \"\", new String[0]);\n"
     "            p[1].close();\n"
     "            p[1] = null;\n"
     "            final long deadline = SystemClock.uptimeMillis() + timeoutMs;\n"
     "            android.system.StructPollfd[] fds = { new android.system.StructPollfd() };\n"
     "            fds[0].fd = p[0].getFileDescriptor();\n"
     "            fds[0].events = (short) android.system.OsConstants.POLLIN;\n"
     "            byte[] buf = new byte[256];\n"
     "            while (true) {\n"
     "                long left = deadline - SystemClock.uptimeMillis();\n"
     "                if (left <= 0) return false;\n"
     "                fds[0].revents = 0;\n"
     "                try {\n"
     "                    if (android.system.Os.poll(fds, (int) Math.min(left, 60000)) <= 0) continue;\n"
     "                    if (android.system.Os.read(p[0].getFileDescriptor(), buf, 0, buf.length) <= 0) {\n"
     "                        return true; // EOF：应用主线程关掉了管道\n"
     "                    }\n"
     "                } catch (android.system.ErrnoException e) {\n"
     "                    if (e.errno != android.system.OsConstants.EINTR) throw e;\n"
     "                }\n"
     "            }\n"
     "        } catch (Exception e) {\n"
     "            Slog.w(TAG, \"VeraDroid: main thread check failed\", e);\n"
     "            return false;\n"
     "        } finally {\n"
     "            if (p != null) {\n"
     "                for (android.os.ParcelFileDescriptor f : p) {\n"
     "                    if (f != null) try { f.close(); } catch (java.io.IOException ignored) {}\n"
     "                }\n"
     "            }\n"
     "        }\n"
     "    }\n"
     "\n"
     "    private void vdFinishAnr(ProcessRecord app, ActivityRecord activity, boolean aboveSystem,\n"
     "            String annotation, boolean isSilentANR, String info) {\n"
     "        synchronized (mService) {\n"
     "            mService.mBatteryStatsService.noteProcessAnr(app.processName, app.uid);\n"
     "\n"
     "            if (isSilentANR) {\n"
     "                app.kill(\"bg anr\", true);\n"
     "                return;\n"
     "            }\n"
     "\n"
     "            // Set the app's notResponding state, and look up the errorReportReceiver\n"
     "            makeAppNotRespondingLocked(app,\n"
     "                    activity != null ? activity.shortComponentName : null,\n"
     "                    annotation != null ? \"ANR \" + annotation : \"ANR\",\n"
     "                    info);\n"),
    # 同一进程 10 分钟内再次 ANR（输入 / 广播 / 服务，且上面的不杀逻辑开着）：只记一行（进程、pid、原因；logcat 带时间，
    # am_anr 事件照写），不再整套抓所有进程的堆栈写 traces / dropbox（512 MB 上每分钟一次太费 CPU 和读写）；之后照常走不杀 / 复查逻辑。
    ("frameworks/base/services/core/java/com/android/server/am/AppErrors.java",
     "        // Log the ANR to the main log.\n        StringBuilder info = new StringBuilder();\n",
     "        if (vdRecentAnr(app, annotation)) { // VeraDroid：10 分钟内同一进程再次 ANR，不再抓 traces\n"
     "            String line = \"ANR in \" + app.processName + \" (pid \" + app.pid\n"
     "                    + \") again within 10 min, traces skipped: \" + annotation;\n"
     "            Slog.w(TAG, \"VeraDroid: \" + line);\n"
     "            if (!vdDeferAnr(app, activity, aboveSystem, annotation, isSilentANR, line)) {\n"
     "                vdFinishAnr(app, activity, aboveSystem, annotation, isSilentANR, line);\n"
     "            }\n"
     "            return;\n"
     "        }\n"
     "        // Log the ANR to the main log.\n        StringBuilder info = new StringBuilder();\n"),
    # hostnet：Kindle 的 Wi-Fi 在 Android 开机时还没连上（真机 PW4 第一份报告），宿主写的 hostnet 里没有地址，上面那段返回 null，
    # 原来的代码就在 Kindle 自己的 wlan0 上跑 DHCP（拿到第二个租约，应用照样上不了网）。hostnet 模式下一律等 Kindle 自己把网卡配好
    # （VdHostNet.waitForKindle，地址 / 网关直接读内核），绝不跑 DHCP、不改网卡。
    # 老 Kindle 内核（3.0.35 / 4.1.15-lab126）没有 IPv6：java.net 的每个 socket 都按 AF_INET6 建（双栈），内核回 EAFNOSUPPORT，
    # 所有 Java 联网（HttpURLConnection / OkHttp：商店、在线更新、大多数应用）都失败，“Address family not supported by protocol”
    # （真机 PW4 第一份报告：商店的请求一个都没到服务器；PW4 模拟器复现）。浏览器内核（Chromium）用自己的 AF_INET socket，所以 EinkBro 能上网。
    # 没有 IPv6 时退回 AF_INET；connect / bind / sendto 的地址转换本来就在 EAFNOSUPPORT 时改用 IPv4 sockaddr（NET_IPV4_FALLBACK）。
    ("libcore/luni/src/main/java/libcore/io/IoBridge.java",
     "            fd = Libcore.os.socket(AF_INET6, stream ? SOCK_STREAM : SOCK_DGRAM, 0);\n",
     "            try {\n"
     "                fd = Libcore.os.socket(AF_INET6, stream ? SOCK_STREAM : SOCK_DGRAM, 0);\n"
     "            } catch (ErrnoException e) {\n"
     "                if (e.errno != EAFNOSUPPORT) throw e;\n"
     "                // VeraDroid: kernel without IPv6 (old Kindles): plain IPv4 socket\n"
     "                return Libcore.os.socket(AF_INET, stream ? SOCK_STREAM : SOCK_DGRAM, 0);\n"
     "            }\n"),
    ("libcore/luni/src/main/java/libcore/io/IoBridge.java",
     "            Libcore.os.setsockoptInt(fd, IPPROTO_IP, IP_TOS, (Integer) value);\n            Libcore.os.setsockoptInt(fd, IPPROTO_IPV6, IPV6_TCLASS, (Integer) value);\n",
     "            Libcore.os.setsockoptInt(fd, IPPROTO_IP, IP_TOS, (Integer) value);\n"
     "            try {\n                Libcore.os.setsockoptInt(fd, IPPROTO_IPV6, IPV6_TCLASS, (Integer) value);\n"
     "            } catch (ErrnoException e) {\n"
     "                if (e.errno != ENOPROTOOPT && e.errno != EOPNOTSUPP && e.errno != EINVAL) throw e;  // VeraDroid: IPv4-only socket\n"
     "            }\n"),
    ("libcore/luni/src/main/java/libcore/io/IoBridge.java",
     "            Libcore.os.setsockoptByte(fd, IPPROTO_IP, IP_MULTICAST_TTL, (Integer) value);\n            Libcore.os.setsockoptInt(fd, IPPROTO_IPV6, IPV6_MULTICAST_HOPS, (Integer) value);\n",
     "            Libcore.os.setsockoptByte(fd, IPPROTO_IP, IP_MULTICAST_TTL, (Integer) value);\n"
     "            try {\n                Libcore.os.setsockoptInt(fd, IPPROTO_IPV6, IPV6_MULTICAST_HOPS, (Integer) value);\n"
     "            } catch (ErrnoException e) {\n"
     "                if (e.errno != ENOPROTOOPT && e.errno != EOPNOTSUPP && e.errno != EINVAL) throw e;  // VeraDroid: IPv4-only socket\n"
     "            }\n"),
    # 上面 IoBridge 管的是 libcore 自己的 socket；java.net.Socket / DatagramSocket（ojluni PlainSocketImpl）按 ipv6_available() 选 AF_INET6 / AF_INET，
    # 而 Android 7.1 把 IPv6_supported() 里的探测全注释掉了、永远 TRUE：没有 IPv6 的内核上照样 EAFNOSUPPORT
    # （PW4 模拟器：只打 IoBridge 补丁后商店仍然“Address family not supported by protocol”）。这里真的探一次：内核不支持 AF_INET6 就是 FALSE。
    # 只在 EAFNOSUPPORT 时判 FALSE（没有联网权限的进程建 socket 是 EACCES，不能因此关掉 IPv6）。zygote 里算一次，所有应用共用。
    ("libcore/ojluni/src/main/native/net_util_md.c",
     "#include <errno.h>\n#include <string.h>\n",
     "#include <errno.h>\n#include <string.h>\n#include <unistd.h>  /* VeraDroid: close() for the IPv6 probe */\n"),
    ("libcore/ojluni/src/main/native/net_util_md.c",
     "    // This one below is problematic, will fail without proper permissions\n",
     "    /* VeraDroid: old Kindle kernels (3.0 / 4.1) have no IPv6 at all: say so, java.net then uses AF_INET sockets */\n"
     "    fd = socket(AF_INET6, SOCK_DGRAM | SOCK_CLOEXEC, 0);\n"
     "    if (fd < 0) {\n        if (errno == EAFNOSUPPORT) return JNI_FALSE;\n    } else {\n        close(fd);\n    }\n"
     "    // This one below is problematic, will fail without proper permissions\n"),
    # AlarmManager：7.1 的 zygote 不给 system_server CAP_WAKE_ALARM（8.0 才加），CLOCK_REALTIME_ALARM / CLOCK_BOOTTIME_ALARM 的
    # timerfd_create 返回 EPERM，整个 timerfd 实现放弃，退回“Falling back to a handler”：闹钟按 uptime 的 Handler 消息计时、
    # 唤醒和非唤醒共用一条消息（后排的顶掉前面的），TIME_TICK 晚几分钟到几小时（1.00 用户反馈“时间还是不对”，docs/host-settings.md 第 5 节“时钟”）。
    # 没有这个权限时换成不要权限的 REALTIME / BOOTTIME（休眠归 Kindle 的 powerd，Android 不需要叫醒机器），
    # epoll 也不加 EPOLLWAKEUP（Android 冻结时到期的定时器不在内核里挂着唤醒源）。宿主 container.sh 的 alarmfix 是同一个改法的二进制版。
    ("frameworks/base/services/core/jni/com_android_server_AlarmManagerService.cpp",
     "        fds[i] = timerfd_create(android_alarm_to_clockid[i], 0);\n        if (fds[i] < 0) {\n",
     "        fds[i] = timerfd_create(android_alarm_to_clockid[i], 0);\n"
     "        if (fds[i] < 0 && errno == EPERM) {   // VeraDroid: no CAP_WAKE_ALARM, use the clock without the wakeup\n"
     "            if (android_alarm_to_clockid[i] == CLOCK_REALTIME_ALARM) fds[i] = timerfd_create(CLOCK_REALTIME, 0);\n"
     "            else if (android_alarm_to_clockid[i] == CLOCK_BOOTTIME_ALARM) fds[i] = timerfd_create(CLOCK_BOOTTIME, 0);\n"
     "        }\n"
     "        if (fds[i] < 0) {\n"),
    ("frameworks/base/services/core/jni/com_android_server_AlarmManagerService.cpp",
     "        event.events = EPOLLIN | EPOLLWAKEUP;\n",
     "        event.events = EPOLLIN;   // VeraDroid: no wakeup source (Android may be frozen when a timer expires)\n"),
    # EventHub 同理（perf/battery，#427）：输入设备 fd 带 EPOLLWAKEUP 时，Android 冻结（屏保 / 回 Kindle）后进来一个事件，内核唤醒源就挂到解冻，
    # Kindle 一直不能休眠。宿主 container.sh 的 epwfix 是同一个改法的二进制版（movt r1,#0x2000 换成 nop.w）。
    ("frameworks/native/services/inputflinger/EventHub.cpp",
     "    if (mUsingEpollWakeup) {\n        eventItem.events |= EPOLLWAKEUP;\n    }\n",
     "    // VeraDroid: no EPOLLWAKEUP on input devices (a frozen Android must not hold a wakeup source and block the Kindle's suspend)\n"),
    # 卸载 / 安装应用时若 netd 短暂超时（NativeDaemonTimeoutException -> IllegalStateException），PermissionMonitor 只抓 RemoteException，
    # 未捕获异常直接击穿主线程拖垮整个 system_server（真实用户诊断 PW5 1.11 实录）。同时兜底 IllegalStateException。
    ("frameworks/base/services/core/java/com/android/server/connectivity/PermissionMonitor.java",
     "        } catch (RemoteException e) {\n            loge(\"Exception when updating permissions: \" + e);\n        }",
     "        } catch (RemoteException | IllegalStateException e) { // VeraDroid: never crash system_server on netd timeout\n            loge(\"Exception when updating permissions: \" + e);\n        }"),
    # Android 7.1 经典 Toast$TN.handleShow BadTokenException（微信读书等应用在真实用户诊断 中实录，AOSP 8.0+ 已官方修复）。
    ("frameworks/base/core/java/android/widget/Toast.java",
     "                mWM.addView(mView, mParams);\n                trySendAccessibilityEvent();",
     "                try {\n                    mWM.addView(mView, mParams);\n                    trySendAccessibilityEvent();\n                } catch (WindowManager.BadTokenException e) { // VeraDroid: backport Android 8.0+ Toast BadTokenException guard\n                    Log.w(TAG, \"Ignoring BadTokenException in Toast.handleShow\", e);\n                }"),
    # 墨水屏惯性滚动阻尼（借鉴文石/墨水屏阅读器）：支持通过 persist.vd.fling_friction（<=31字符，Android 7.1 SystemProperties 上限）调节滚动惯性，
    # 避免松手后列表长时间滑行拖慢刷新并留残影；未设置时保持 AOSP 默认 SCROLL_FRICTION (0.015f)。
    ("frameworks/base/core/java/android/view/ViewConfiguration.java",
     "    public static float getScrollFriction() {\n        return SCROLL_FRICTION;\n    }",
     "    public static float getScrollFriction() {\n"
     "        String s = android.os.SystemProperties.get(\"persist.vd.fling_friction\", \"\");\n"
     "        if (!s.isEmpty()) {\n"
     "            try {\n"
     "                float f = Float.parseFloat(s);\n"
     "                if (f >= 0.005f && f <= 0.25f) return f;\n"
     "            } catch (NumberFormatException ignored) {}\n"
     "        }\n"
     "        return SCROLL_FRICTION;\n"
     "    }"),
    # 墨水屏列表拉边光晕静音（文石/海信/大我标配）：列表滑到顶/底不再绘制半透明拉扯光晕，消除末尾 3-5 帧多余刷新与灰斑残影。
    ("frameworks/base/core/java/android/widget/EdgeEffect.java",
     "    public boolean draw(Canvas canvas) {\n        update();",
     "    public boolean draw(Canvas canvas) {\n"
     "        if (android.os.SystemProperties.getBoolean(\"persist.vd.no_edge_glow\", true)) { // VeraDroid e-ink\n"
     "            mState = STATE_IDLE;\n"
     "            return false;\n"
     "        }\n"
     "        update();"),
    # 按需进程级 CPU GLES 2.0（SwiftShader Subzero）：仅当调用方进程命中白名单（/data/local/tmp/vd_swgl.list 优先或 /system/etc/vd_swgl.list）
    # 且 /system/lib/egl/libGLESv2_swiftshader.so 存在时，向该进程上报 reqGlEsVersion = 0x20000；不改全局 ro.opengles.version，绝不误伤其他应用。
    ("frameworks/base/services/core/java/com/android/server/am/ActivityManagerService.java",
     "            config.reqGlEsVersion = GL_ES_VERSION;\n        }\n        return config;\n    }",
     "            config.reqGlEsVersion = GL_ES_VERSION;\n        }\n"
     "        if (config.reqGlEsVersion < 0x20000) {\n"
     "            String callingProc = null;\n"
     "            synchronized (mPidsSelfLocked) {\n"
     "                ProcessRecord proc = mPidsSelfLocked.get(Binder.getCallingPid());\n"
     "                if (proc != null) callingProc = proc.processName;\n"
     "            }\n"
     "            if (vdUseSwiftShaderForProcess(callingProc)) {\n"
     "                config.reqGlEsVersion = 0x20000;\n"
     "            }\n"
     "        }\n"
     "        return config;\n"
     "    }\n\n"
     "    private static boolean vdUseSwiftShaderForProcess(String procName) {\n"
     "        if (procName == null || procName.isEmpty()) return false;\n"
     "        if (!new File(\"/system/lib/egl/libGLESv2_swiftshader.so\").exists()) return false;\n"
     "        String[] paths = new String[] { \"/data/local/tmp/vd_swgl.list\", \"/system/etc/vd_swgl.list\" };\n"
     "        for (String path : paths) {\n"
     "            File listFile = new File(path);\n"
     "            if (!listFile.isFile() || !listFile.canRead()) continue;\n"
     "            java.io.BufferedReader br = null;\n"
     "            try {\n"
     "                br = new java.io.BufferedReader(new java.io.FileReader(listFile));\n"
     "                String line;\n"
     "                while ((line = br.readLine()) != null) {\n"
     "                    line = line.trim();\n"
     "                    if (line.isEmpty() || line.startsWith(\"#\")) continue;\n"
     "                    if (procName.equals(line) || procName.startsWith(line + \":\")) return true;\n"
     "                }\n"
     "                return false;\n"
     "            } catch (IOException ignored) {\n"
     "                // Fallback to next list path on permission denied / read failure.\n"
     "            } finally {\n"
     "                if (br != null) { try { br.close(); } catch (IOException ignored) {} }\n"
     "            }\n"
     "        }\n"
     "        return false;\n"
     "    }"),
    # 横屏模式下锁定 Android 自然方向（Surface.ROTATION_0），防止微信读书等声明 portrait/sensorPortrait 的应用
    # 强行把横屏画面转回竖屏或倒竖屏（docs/rotation.md 第 7 节）。
    # 宿主在 KFB_ROTATE=90/270 开机前同时写 persist.veradroid.lockrot=1 与 /dev/kfb/lockrot（LOCK_ROT=0 / KFB_LOCK_ROT=0 可关闭）；
    # 优先读 SystemProperties，兜底检查 /dev/kfb/lockrot 文件存在性（避免 SELinux/属性初始化竞态）。
    # Android 运行中可通过 settings put global vd_lock_rot 1（强制锁）/ -1（临时放行）/ 0（跟随属性/标记文件）动态覆写。
    ("frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java",
     "    public int rotationForOrientationLw(int orientation, int lastRotation) {\n"
     "        final int vdLockRot = (mContext != null)\n"
     "                ? Settings.Global.getInt(mContext.getContentResolver(), \"vd_lock_rot\", 0) : 0;\n"
     "        if (vdLockRot == 1 || (vdLockRot != -1\n"
     "                && android.os.SystemProperties.getInt(\"persist.veradroid.lockrot\", 0) == 1)) { // VeraDroid\n"
     "            return Surface.ROTATION_0;\n"
     "        }\n",
     "    public int rotationForOrientationLw(int orientation, int lastRotation) {\n"
     "        final int vdLockRot = (mContext != null)\n"
     "                ? Settings.Global.getInt(mContext.getContentResolver(), \"vd_lock_rot\", 0) : 0;\n"
     "        if (vdLockRot == 1 || (vdLockRot != -1\n"
     "                && (android.os.SystemProperties.getInt(\"persist.veradroid.lockrot\", 0) == 1\n"
     "                    || new java.io.File(\"/dev/kfb/lockrot\").exists()))) { // VeraDroid\n"
     "            return Surface.ROTATION_0;\n"
     "        }\n", "optional"),
    ("frameworks/base/services/core/java/com/android/server/policy/PhoneWindowManager.java",
     "    public int rotationForOrientationLw(int orientation, int lastRotation) {\n",
     "    public int rotationForOrientationLw(int orientation, int lastRotation) {\n"
     "        final int vdLockRot = (mContext != null)\n"
     "                ? Settings.Global.getInt(mContext.getContentResolver(), \"vd_lock_rot\", 0) : 0;\n"
     "        if (vdLockRot == 1 || (vdLockRot != -1\n"
     "                && (android.os.SystemProperties.getInt(\"persist.veradroid.lockrot\", 0) == 1\n"
     "                    || new java.io.File(\"/dev/kfb/lockrot\").exists()))) { // VeraDroid\n"
     "            return Surface.ROTATION_0;\n"
     "        }\n"),
]


def apply_patches(src, only=None):
    for patch in PATCHES:
        rel, old, new = patch[:3]
        if only is not None and rel != only:
            continue
        p = os.path.join(src, rel)
        s = open(p, encoding="utf-8").read()
        if new in s:
            print("already patched:", rel); continue
        if old not in s and len(patch) > 3:
            print("not needed:", rel); continue
        if old not in s:
            print("ERROR: text not found in", rel); sys.exit(1)
        open(p, "w", encoding="utf-8").write(s.replace(old, new, 1))
        print("patched:", rel)


if __name__ == "__main__":
    apply_patches(sys.argv[1])
