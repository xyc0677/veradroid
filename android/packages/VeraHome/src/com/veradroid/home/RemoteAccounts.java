package com.veradroid.home;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 云盘账号（批 A）：WebDAV / FTP 的地址、用户名、密码。存在 VeraHome 私有目录（user_de/…/files/remote，目录 700、文件 600），
 * 不进 SharedPreferences（设置云备份 SettingsSync 只备份 prefs）、不进 /data/media、不进诊断包。
 * 密码用 AES-GCM 加密后才落盘，钥匙是同目录里另一个随机文件（key，600）：账号文件单独被拷走（备份、诊断）也看不到密码。
 * 删除账号 = 从文件里去掉这一行；删光后连钥匙一起删。纯 Java（tests-jvm 测）。
 */
final class RemoteAccounts {
    static final String WEBDAV = "webdav", FTP = "ftp";

    static final class Account {
        String id = "", type = WEBDAV, name = "", url = "", user = "", pass = "", enc = "auto";
        Account copy() { Account a = new Account(); a.id = id; a.type = type; a.name = name; a.url = url; a.user = user; a.pass = pass; a.enc = enc; return a; }
        String label() { return name.length() > 0 ? name : url; }
        RemoteFs open() {
            return FTP.equals(type) ? new Ftp(url, user, pass, enc) : new WebDav(url, user, pass);
        }
        /** 起始目录：FTP 地址里的路径；WebDAV 的路径已经算在 base 里，从 / 开始。 */
        String start() { return FTP.equals(type) ? Ftp.startPath(url) : "/"; }
    }

    final File dir;
    RemoteAccounts(File dir) { this.dir = dir; }

    private File file() { return new File(dir, "accounts.txt"); }
    private File keyFile() { return new File(dir, "key"); }

    synchronized List<Account> all() {
        List<Account> out = new ArrayList<Account>();
        File f = file();
        if (!f.isFile()) return out;
        String txt;
        try { txt = new String(readFile(f), "UTF-8"); } catch (Exception e) { return out; }
        byte[] key = null;
        for (String l : txt.split("\n")) {
            if (l.trim().length() == 0 || l.startsWith("#")) continue;
            String[] p = l.split("\t", -1);
            if (p.length < 7) continue;
            Account a = new Account();
            a.id = unesc(p[0]); a.type = unesc(p[1]); a.name = unesc(p[2]); a.url = unesc(p[3]); a.user = unesc(p[4]); a.enc = unesc(p[6]);
            String ep = p[5];
            if (ep.length() > 0) {
                try { if (key == null) key = key(false); a.pass = key == null ? "" : decrypt(key, ep); } catch (Exception e) { a.pass = ""; }
            }
            out.add(a);
        }
        return out;
    }

    synchronized Account get(String id) { for (Account a : all()) if (a.id.equals(id)) return a; return null; }

    /** 新增（id 空）或按 id 替换。返回保存后的 id。 */
    synchronized String save(Account a) throws Exception {
        List<Account> l = all();
        Account c = a.copy();
        if (c.id.length() == 0) c.id = MiniHttp.hex(MiniHttp.random(6));
        boolean put = false;
        for (int i = 0; i < l.size(); i++) if (l.get(i).id.equals(c.id)) { l.set(i, c); put = true; }
        if (!put) l.add(c);
        write(l);
        return c.id;
    }

    synchronized void delete(String id) throws Exception {
        List<Account> l = all(), n = new ArrayList<Account>();
        for (Account a : l) if (!a.id.equals(id)) n.add(a);
        if (n.isEmpty()) { file().delete(); keyFile().delete(); return; }
        write(n);
    }

    private void write(List<Account> l) throws Exception {
        mkdir();
        byte[] key = key(true);
        StringBuilder b = new StringBuilder("# VeraDroid remote accounts; passwords are AES-GCM encrypted\n");
        for (Account a : l) {
            b.append(esc(a.id)).append('\t').append(esc(a.type)).append('\t').append(esc(a.name)).append('\t').append(esc(a.url)).append('\t')
             .append(esc(a.user)).append('\t').append(a.pass.length() == 0 ? "" : encrypt(key, a.pass)).append('\t').append(esc(a.enc)).append('\n');
        }
        File tmp = new File(dir, "accounts.txt.tmp");
        writePrivate(tmp, b.toString().getBytes("UTF-8"));
        if (!tmp.renameTo(file())) { tmp.delete(); throw new Exception("保存账号失败"); }
        priv(file());
    }

    private void mkdir() {
        dir.mkdirs();
        dir.setReadable(false, false); dir.setWritable(false, false); dir.setExecutable(false, false);
        dir.setReadable(true, true); dir.setWritable(true, true); dir.setExecutable(true, true);
    }

    private byte[] key(boolean create) throws Exception {
        File k = keyFile();
        if (k.isFile() && k.length() == 32) return readFile(k);
        if (!create) return null;
        byte[] b = MiniHttp.random(32);
        writePrivate(k, b);
        return b;
    }

    static String encrypt(byte[] key, String plain) throws Exception {
        byte[] iv = MiniHttp.random(12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
        return "g1:" + MiniHttp.hex(iv) + ":" + MiniHttp.hex(ct);
    }

    static String decrypt(byte[] key, String s) throws Exception {
        String[] p = s.split(":");
        if (p.length != 3 || !p[0].equals("g1")) throw new Exception("bad");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, unhex(p[1])));
        return new String(c.doFinal(unhex(p[2])), "UTF-8");
    }

    static byte[] unhex(String h) {
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    static String unesc(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                b.append(n == 't' ? '\t' : n == 'n' ? '\n' : n == 'r' ? '\r' : n);
            } else b.append(c);
        }
        return b.toString();
    }

    static byte[] readFile(File f) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try { return MiniHttp.readAll(in, 1 << 20); } finally { in.close(); }
    }

    static void writePrivate(File f, byte[] b) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        try { o.write(b); o.getFD().sync(); } finally { o.close(); }
        priv(f);
    }

    static void priv(File f) {
        f.setReadable(false, false); f.setWritable(false, false); f.setExecutable(false, false);
        f.setReadable(true, true); f.setWritable(true, true);
    }

    /** 常见服务的地址模板（添加账号时一点就填上）。{名字, 类型, 地址, 说明} */
    static final String[][] TEMPLATES = {
        { "坚果云", WEBDAV, "https://dav.jianguoyun.com/dav/", "用户名是坚果云登录邮箱；密码要用“第三方应用管理”里生成的应用密码，不是登录密码" },
        { "Alist / OpenList", WEBDAV, "http://192.168.1.2:5244/dav", "把 IP 换成装 Alist / OpenList 的电脑或 NAS；用户名密码是 Alist 的账号（要有 WebDAV 读取权限）" },
        { "群晖 NAS", WEBDAV, "http://192.168.1.2:5005/", "群晖要先在套件中心装“WebDAV Server”并启用 HTTP（5005）或 HTTPS（5006）；用户名密码是 DSM 账号" },
        { "Nextcloud / ownCloud", WEBDAV, "https://NEXTCLOUD/remote.php/dav/files/USER/", "Nextcloud 开了两步验证时，要在“安全”里生成应用密码" },
        { "飞牛 / 威联通 / 其它 WebDAV", WEBDAV, "http://192.168.1.2:5005/", "填 NAS 设置里显示的 WebDAV 地址和端口" },
        { "FTP", FTP, "ftp://192.168.1.1:21/", "路由器 U 盘、手机 FTP 服务器、NAS 的 FTP；没有账号就空着（匿名登录）" },
    };

    static String typeName(String t) { return FTP.equals(t) ? "FTP" : "WebDAV"; }

    static String normalizeUrl(String type, String u) {
        String s = u == null ? "" : u.trim();
        if (FTP.equals(type)) { if (!s.toLowerCase(Locale.US).startsWith("ftp://")) s = "ftp://" + s; return s; }
        if (!s.matches("(?i)(https?|davs?)://.*")) s = "http://" + s;
        return s;
    }
}
