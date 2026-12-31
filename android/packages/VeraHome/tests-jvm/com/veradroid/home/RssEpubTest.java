package com.veradroid.home;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 批 A2：EpubWriter（含 HTML 清洗）+ Rss（解析、全文、图片、打包、留 N 期、OPML）。
 * 本机假 HTTP 服务器上放：RSS 2.0（UTF-8、CDATA、content:encoded、相对链接 / 图片、追踪像素、脚本）、Atom（xml:base、html / xhtml / text）、
 * GBK 编码的 RSS、只有摘要的源（按链接抓全文）、慢源（超时）、HTML 页（不是源）。生成的 EPUB 用现有 Epub.load 读回来对内容。
 * 不连公网。tests/calibre-rss-test.sh 跑。
 */
public class RssEpubTest {
    static int fails;
    static void check(boolean ok, String what) { System.out.println((ok ? "ok   " : "FAIL ") + what); if (!ok) fails++; }

    static final Map<String, byte[]> PAGES = new HashMap<String, byte[]>();
    static final Map<String, String> TYPES = new HashMap<String, String>();
    static int port;
    static int hits;

    static void page(String path, String type, byte[] body) { PAGES.put(path, body); TYPES.put(path, type); }
    static void page(String path, String type, String body) throws Exception { page(path, type, body.getBytes("UTF-8")); }

    static void server() throws Exception {
        final ServerSocket ss = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        port = ss.getLocalPort();
        Thread t = new Thread(new Runnable() { public void run() {
            while (true) {
                try {
                    final Socket s = ss.accept();
                    Thread h = new Thread(new Runnable() { public void run() { try { serve(s); } catch (Exception e) { } finally { try { s.close(); } catch (Exception e) { } } } });
                    h.setDaemon(true); h.start();
                } catch (Exception e) { return; }
            }
        } });
        t.setDaemon(true); t.start();
    }

    static void serve(Socket s) throws Exception {
        InputStream in = s.getInputStream();
        StringBuilder req = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) { req.append((char) c); if (req.toString().endsWith("\r\n\r\n")) break; }
        String path = req.toString().split(" ")[1];
        synchronized (RssEpubTest.class) { hits++; }
        OutputStream o = s.getOutputStream();
        if (path.equals("/slow.xml")) { Thread.sleep(4000); return; }
        if (path.equals("/moved.xml")) { o.write(("HTTP/1.1 301 Moved\r\nLocation: /rss.xml\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes("US-ASCII")); return; }
        byte[] b = PAGES.get(path);
        if (b == null) { o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes("US-ASCII")); return; }
        o.write(("HTTP/1.1 200 OK\r\nContent-Type: " + TYPES.get(path) + "\r\nContent-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
        o.write(b);
        o.flush();
    }

    static byte[] png(int n) {
        byte[] b = new byte[200 + n];
        b[0] = (byte) 0x89; b[1] = 'P'; b[2] = 'N'; b[3] = 'G';
        for (int i = 4; i < b.length; i++) b[i] = (byte) (i * 7 + n);
        return b;
    }

    static String U() { return "http://127.0.0.1:" + port; }

    static boolean wellFormed(String xml) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);
            f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes("UTF-8")));
            return true;
        } catch (Exception e) { System.out.println("   not well-formed: " + e.getMessage()); return false; }
    }

    static String all(Epub.Book b) { StringBuilder s = new StringBuilder(); for (Epub.Chapter c : b.chapters) s.append(c.text).append('\n'); return s.toString(); }

    public static void main(String[] args) throws Exception {
        File tmp = new File(args.length > 0 ? args[0] : System.getProperty("java.io.tmpdir"), "rsstest-" + System.nanoTime());
        tmp.mkdirs();
        server();
        clean();
        writerRoundTrip(tmp);
        feeds();
        parsing();
        dates();
        opml(tmp);
        fetchToEpub(tmp);
        System.out.println(fails == 0 ? "RssEpubTest: all ok" : "RssEpubTest: " + fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }

    // ---------------------------------------------------------------- 清洗

    static void clean() {
        final List<String> asked = new ArrayList<String>();
        EpubWriter.Images im = new EpubWriter.Images() { public String put(String src, String alt) { asked.add(src); return src.contains("drop") ? null : "images/x" + asked.size() + ".jpg"; } };
        String dirty = "<div class=a><p>Hi &amp; <b>bold <i>both</b> tail</i> &nbsp;&copy;&#x4e2d;&#25991;&unknown;</p>"
            + "<script>alert('x')</script><style>p{}</style><iframe src=x>if</iframe><noscript>ns</noscript>"
            + "<img src=\"/a.png\" alt=\"A\"><img src=\"http://feeds.feedburner.com/~r/x/~4/abc\"><img src=\"t.gif\" width=1 height=1>"
            + "<img src=drop.jpg alt=\"Dropped pic\"><img src=\"data:image/png;base64,AAA\">"
            + "<p>unclosed <a href=\"rel/page.html?x=1&amp;y=2\" onclick=\"evil()\">link</a> <a href=\"javascript:alert(1)\">js</a>"
            + "<ul><li>one<li>two</ul><table><tr><td>c1<td colspan=2>c2</table><br><hr>"
            + "<h2 style=color:red>Sub</h2><blockquote><p>q</p></blockquote><pre>  a\n  b</pre><svg><text>no</text></svg>"
            + "<o:p>office</o:p><font color=red>font</font></div></p></b><![CDATA[cdata & text]]><!-- c -->";
        String x = EpubWriter.Clean.xhtml(dirty, "http://ex.com/dir/post.html", im);
        check(wellFormed("<div xmlns=\"http://www.w3.org/1999/xhtml\">" + x + "</div>"), "clean: output is well-formed XML");
        check(!x.contains("alert") && !x.contains("p{}") && !x.contains(">if<") && !x.contains("ns") && !x.contains(">no<") && !x.contains("onclick"), "clean: script/style/iframe/noscript/svg/handlers gone");
        check(x.contains("Hi &amp; ") && x.contains("©中文") && x.contains("&amp;unknown;"), "clean: entities decoded and re-escaped");
        check(asked.size() == 2 && asked.get(0).equals("http://ex.com/a.png") && asked.get(1).equals("http://ex.com/dir/drop.jpg"), "clean: images resolved; tracker/1x1/data: skipped " + asked);
        check(x.contains("<img src=\"images/x1.jpg\" alt=\"A\"/>") && x.contains("[Dropped pic]"), "clean: kept image rewritten, dropped one leaves alt");
        check(x.contains("href=\"http://ex.com/dir/rel/page.html?x=1&amp;y=2\"") && !x.contains("javascript"), "clean: relative link resolved, javascript: links dropped");
        check(x.contains("<li>one</li><li>two</li>") && x.contains("<td>c1</td><td colspan=\"2\">c2</td>"), "clean: auto-closed li / td");
        check(x.contains("<pre>  a\n  b</pre>") && x.contains("<h2>Sub</h2>") && x.contains("office") && x.contains("font") && x.contains("cdata &amp; text"), "clean: pre kept, unknown tags unwrapped, CDATA text");
        String y = EpubWriter.Clean.xhtml("<p>a<p>b<div>c<p>d</div>e", "", null);
        check(wellFormed("<div>" + y + "</div>") && y.contains("a") && y.contains("e"), "clean: p inside p, stray closers: " + y);
        check(EpubWriter.Clean.text("<p>A&nbsp;&lt;b&gt;</p>\n<script>x</script> B").equals("A <b> B"), "text(): tags/entities/space");
        check(EpubWriter.Clean.resolve("http://a.com/x/y.xml", "../i.png").equals("http://a.com/i.png") && EpubWriter.Clean.resolve("https://a.com/x", "//cdn.b.com/p.jpg").equals("https://cdn.b.com/p.jpg"), "resolve(): .. and protocol-relative");
    }

    // ---------------------------------------------------------------- EpubWriter 往返

    static void writerRoundTrip(File tmp) throws Exception {
        EpubWriter w = new EpubWriter("测试 <期刊> & 杂志", "编辑部", "zh", null);
        w.subtitle = "3 篇";
        String img = w.image(png(1), "image/png");
        w.chapter("第一篇：Hello & 你好", "<p>第一段正文内容，足够长的一段话。</p><p><img src=\"" + img + "\" alt=\"\"/></p><p>后记。</p>", "作者 · 2026-12-18");
        w.chapter("Second <article>", "<p>English body text for the second chapter.</p><ul><li>item</li></ul>", "");
        w.chapter("", "<p>没有标题的一篇，正文也够长。</p>", null);
        File f = new File(tmp, "rt.epub");
        w.write(f);
        ZipFile z = new ZipFile(f);
        Enumeration<? extends ZipEntry> en = z.entries();
        ZipEntry first = en.nextElement();
        check(first.getName().equals("mimetype") && first.getMethod() == ZipEntry.STORED, "epub: mimetype first and stored");
        boolean allXml = true;
        for (Enumeration<? extends ZipEntry> e2 = z.entries(); e2.hasMoreElements();) {
            ZipEntry e = e2.nextElement();
            if (e.getName().matches(".*\\.(xhtml|opf|ncx|xml)$")) allXml &= wellFormed(new String(CalibreLink.readFile(tmpCopy(z, e, tmp), 1 << 22), "UTF-8"));
        }
        check(allXml, "epub: every XML part well-formed");
        check(z.getEntry("OEBPS/" + img) != null, "epub: image stored");
        z.close();
        Epub.Book b = Epub.load(f);
        String text = all(b);
        check(b.chapters.size() == 4, "Epub.load: title page + 3 chapters (" + b.chapters.size() + ")");
        check(text.contains("第一段正文内容") && text.contains("English body text") && text.contains("没有标题的一篇"), "Epub.load: bodies readable");
        check(text.contains("测试 <期刊> & 杂志") && text.contains("2026") || text.contains("测试"), "Epub.load: title page");
        List<String> toc = new ArrayList<String>();
        for (Epub.TocItem t : b.toc) toc.add(t.title);
        check(("nav".equals(b.tocSource) || "ncx".equals(b.tocSource)) && toc.contains("第一篇：Hello & 你好") && toc.contains("Second <article>") && toc.contains("—"), "Epub.load: TOC from nav/ncx " + b.tocSource + " " + toc);
        boolean imgOk = false;
        for (Epub.Chapter c : b.chapters) for (Epub.Img g : c.imgs) if (g.src.endsWith(img)) imgOk = true;
        check(imgOk, "Epub.load: picture found in chapter");
        String[] meta = { null };
        BookMeta.Meta m = BookMeta.read(f);
        check(m != null && "测试 <期刊> & 杂志".equals(m.title) && "编辑部".equals(m.author), "BookMeta reads title/author: " + (m == null ? null : m.title + "/" + m.author));
    }

    static File tmpCopy(ZipFile z, ZipEntry e, File tmp) throws Exception {
        File f = new File(tmp, "part.tmp");
        InputStream in = z.getInputStream(e);
        java.io.FileOutputStream o = new java.io.FileOutputStream(f);
        byte[] b = new byte[8192]; int r;
        while ((r = in.read(b)) > 0) o.write(b, 0, r);
        o.close(); in.close();
        return f;
    }

    // ---------------------------------------------------------------- 假源

    static String rss(int n) {
        StringBuilder b = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<rss version=\"2.0\" xmlns:content=\"http://purl.org/rss/1.0/modules/content/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n<channel>\n"
            + "<title><![CDATA[示例博客 & 新闻]]></title><link>" + U() + "/</link><description>d</description>\n");
        for (int i = n; i >= 1; i--) {
            b.append("<item><title>第 ").append(i).append(" 篇 &amp; 更多</title><link>/posts/").append(i).append(".html</link>")
                .append("<guid isPermaLink=\"false\">post-").append(i).append("</guid><pubDate>Tue, ").append(10 + i).append(" Dec 2026 08:00:00 +0800</pubDate>")
                .append("<dc:creator>作者").append(i).append("</dc:creator>")
                .append("<description>摘要 ").append(i).append("</description>")
                .append("<content:encoded><![CDATA[<p>正文 ").append(i).append(" 的内容，带<a href=\"../rel/").append(i).append("\">相对链接</a>。</p>")
                .append("<p><img src=\"/img/").append(i).append(".png\" alt=\"图").append(i).append("\"></p><img src=\"/pixel.gif\" width=\"1\" height=\"1\">")
                .append("<script>document.write('bad')</script>]]></content:encoded></item>\n");
        }
        b.append("</channel></rss>\n");
        return b.toString();
    }

    static void feeds() throws Exception {
        page("/rss.xml", "application/rss+xml", rss(3));
        for (int i = 1; i <= 9; i++) page("/img/" + i + ".png", "image/png", png(i));
        page("/pixel.gif", "image/gif", "GIF89a.....".getBytes("US-ASCII"));
        page("/atom.xml", "application/atom+xml; charset=utf-8", "<?xml version=\"1.0\"?>\n<feed xmlns=\"http://www.w3.org/2005/Atom\" xml:base=\"" + U() + "/blog/\">"
            + "<title type=\"text\">Atom 示例</title><link rel=\"self\" href=\"/atom.xml\"/><link href=\"./\"/><id>urn:feed</id><updated>2026-12-18T01:02:03Z</updated>"
            + "<entry><title type=\"html\">A &amp;lt;one&amp;gt;</title><link rel=\"alternate\" type=\"text/html\" href=\"one.html\"/><id>urn:1</id>"
            + "<published>2026-12-17T10:00:00.123456+08:00</published><author><name>Ann</name></author>"
            + "<content type=\"html\">&lt;p&gt;Atom html body with &lt;img src=\"pics/a.png\"&gt;&lt;/p&gt;</content></entry>"
            + "<entry><title>Two</title><link href=\"two.html\"/><id>urn:2</id><updated>2026-12-16T10:00:00Z</updated>"
            + "<content type=\"xhtml\"><div xmlns=\"http://www.w3.org/1999/xhtml\"><p>XHTML <b>body</b> two</p></div></content></entry>"
            + "<entry><title>Three</title><link href=\"three.html\"/><id>urn:3</id><updated>2026-12-15</updated><summary>Plain text &amp; summary\n\nsecond para</summary></entry>"
            + "</feed>");
        page("/blog/pics/a.png", "image/png", png(20));
        String gbk = "<?xml version=\"1.0\" encoding=\"GBK\"?><rss version=\"2.0\"><channel><title>中文编码源</title><link>http://x/</link>"
            + "<item><title>国内新闻标题</title><link>" + U() + "/g1.html</link><description>&lt;p&gt;这是用 GBK 编码的正文内容。&lt;/p&gt;</description>"
            + "<pubDate>Wed, 16 Dec 2026 12:00:00 GMT</pubDate></item></channel></rss>";
        page("/gbk.xml", "text/xml", gbk.getBytes("GBK"));
        page("/summary.xml", "application/rss+xml", "<rss version=\"2.0\"><channel><title>Only summaries</title>"
            + "<item><title>Long read</title><link>" + U() + "/article1.html</link><description>Short teaser.</description><guid>s1</guid></item>"
            + "<item><title>Long read 2</title><link>" + U() + "/article2.html</link><description>Short teaser 2.</description><guid>s2</guid></item></channel></rss>");
        StringBuilder para = new StringBuilder();
        for (int i = 0; i < 8; i++) para.append("<p>This is the real article paragraph number ").append(i).append(", with enough words to count as content in the extractor.</p>");
        page("/article1.html", "text/html; charset=utf-8", "<html><head><title>x</title><script>var x=1;</script></head><body><div class=\"nav menu\"><p>Home</p><p>About</p></div>"
            + "<article><h1>Long read</h1>" + para + "<img src=\"/img/9.png\"></article><div id=\"comments\"><p>First!</p></div></body></html>");
        page("/article2.html", "text/html", "<html><body><div class=\"sidebar\"><p>Ads ads ads ads ads ads ads ads ads ads ads ads ads ads ads.</p></div>"
            + "<div class=\"wrap\"><div class=\"post-content\">" + para.toString().replace("real article", "second article") + "</div></div><div class=\"footer\"><p>(c) site</p></div></body></html>");
        page("/notfeed.html", "text/html", "<!DOCTYPE html><html><body>hi</body></html>");
    }

    static Rss.Feed get(String path) throws Exception {
        Rss.Got g = Rss.HTTP.get(U() + path, Rss.MAX_FEED, 3000);
        return Rss.parse(Rss.decode(g.body, Rss.charsetOf(g.type)), g.url);
    }

    static void parsing() throws Exception {
        Rss.Feed r = get("/rss.xml");
        check(r.title.equals("示例博客 & 新闻") && r.items.size() == 3, "rss2: title (CDATA) + items");
        Rss.Item i3 = r.items.get(0);
        check(i3.title.equals("第 3 篇 & 更多") && i3.link.equals(U() + "/posts/3.html") && i3.id.equals("post-3") && i3.author.equals("作者3"), "rss2: title/link(relative→abs)/guid/author");
        check(i3.html.contains("<p>正文 3") && i3.html.contains("<script>"), "rss2: content:encoded preferred, raw HTML from CDATA");
        check(i3.date == Rss.date("2026-12-13T00:00:00Z"), "rss2: pubDate with +0800");
        Rss.Feed a = get("/atom.xml");
        check(a.title.equals("Atom 示例") && a.items.size() == 3 && a.link.equals(U() + "/blog/"), "atom: title, alternate link via xml:base");
        Rss.Item a1 = a.items.get(0);
        check(a1.title.equals("A <one>") && a1.link.equals(U() + "/blog/one.html") && a1.id.equals("urn:1") && a1.author.equals("Ann"), "atom: escaped html title, relative link, id, author");
        check(a1.html.contains("<p>Atom html body") && a1.date == Rss.date("2026-12-17T02:00:00Z") + 123, "atom: type=html content, published w/ microseconds");
        check(a.items.get(1).html.contains("<p>XHTML <b>body</b> two</p>"), "atom: type=xhtml content unwrapped");
        check(a.items.get(2).html.contains("<p>Plain text &amp; summary</p><p>second para</p>"), "atom: plain text summary escaped into paragraphs");
        Rss.Feed g = get("/gbk.xml");
        check(g.title.equals("中文编码源") && g.items.get(0).title.equals("国内新闻标题") && g.items.get(0).html.contains("这是用 GBK 编码的正文内容"), "rss2: GBK declared in XML");
        Rss.Feed mv = get("/moved.xml");
        check(mv.items.size() == 3, "redirect followed");
        boolean e = false;
        try { get("/notfeed.html"); } catch (java.io.IOException x) { e = x.getMessage().contains("网页"); }
        check(e, "html page → friendly error");
        String rdf = "<?xml version=\"1.0\"?><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\" xmlns=\"http://purl.org/rss/1.0/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
            + "<channel rdf:about=\"http://r/\"><title>RDF</title><link>http://r/</link></channel><item rdf:about=\"http://r/1\"><title>R1</title><link>http://r/1</link><dc:date>2026-12-01T00:00:00+00:00</dc:date><description>d1</description></item></rdf:RDF>";
        Rss.Feed rf = Rss.parse(rdf, "http://r/feed");
        check(rf.title.equals("RDF") && rf.items.size() == 1 && rf.items.get(0).link.equals("http://r/1") && rf.items.get(0).date > 0, "rss1.0 (RDF)");
        check(Rss.decode(new byte[] { (byte) 0xef, (byte) 0xbb, (byte) 0xbf, 'a' }, null).equals("a") && Rss.decode("中文".getBytes("GB18030"), null).equals("中文") && Rss.decode("中文".getBytes("UTF-8"), "gbk").equals("中文".getBytes("UTF-8").length == 6 ? new String("中文".getBytes("UTF-8"), "GB18030") : ""), "decode: BOM, undeclared GBK sniffed, HTTP charset obeyed");
    }

    static void dates() {
        long base = Rss.date("2026-12-18T00:00:00Z");
        check(base > 0, "iso Z");
        check(Rss.date("Fri, 18 Dec 2026 08:00:00 +0800") == base, "rfc822 +0800");
        check(Rss.date("Fri, 18 Dec 2026 00:00:00 GMT") == base, "rfc822 GMT");
        check(Rss.date("18 Dec 2026 00:00:00 UT") == base, "rfc822 no weekday, UT");
        check(Rss.date("2026-12-18T08:00:00+0800") == base, "iso +0800 without colon");
        check(Rss.date("2026-12-18T00:00:00.5Z") == base + 500, "iso fractional .5");
        check(Rss.date("2026-12-18") == base, "date only");
        check(Rss.date("yesterday") == 0, "garbage → 0");
    }

    static void opml(File tmp) throws Exception {
        String o = "<?xml version=\"1.0\"?><opml version=\"1.0\"><body><outline text=\"Tech\"><outline text=\"A &amp; B\" type=\"rss\" xmlUrl=\"https://a.example/feed?x=1&amp;y=2\"/>"
            + "<outline title=\"中文\" xmlurl=\"http://b.example/rss\"></outline></outline><outline text=\"bad\" xmlUrl=\"javascript:x\"/></body></opml>";
        List<Rss.Outline> l = Rss.parseOpml(o);
        check(l.size() == 2 && l.get(0).url.equals("https://a.example/feed?x=1&y=2") && l.get(0).title.equals("A & B") && l.get(1).title.equals("中文"), "opml import (nested, lowercase xmlurl, bad url skipped)");
        Rss.Store st = new Rss.Store(new File(tmp, "opml"));
        for (Rss.Outline x : l) st.add(x.url, x.title);
        st.add("https://a.example/feed?x=1&y=2", "dup");
        check(st.subs.size() == 2, "duplicate url not added twice");
        String out = Rss.toOpml(st.subs);
        check(wellFormed(out) && Rss.parseOpml(out).size() == 2 && Rss.parseOpml(out).get(0).url.equals("https://a.example/feed?x=1&y=2"), "opml export round trip");
        st.save();
        check(new Rss.Store(new File(tmp, "opml")).subs.size() == 2, "feeds persisted");
    }

    // ---------------------------------------------------------------- 抓取 → EPUB

    static void fetchToEpub(File tmp) throws Exception {
        File books = new File(tmp, "Books");
        Rss.Store st = new Rss.Store(new File(tmp, "rss"));
        st.settings.keep = 2;
        Rss.Sub sr = st.add(U() + "/rss.xml", "");
        Rss.Sub sa = st.add(U() + "/atom.xml", "我的 Atom");
        Rss.Sub sg = st.add(U() + "/gbk.xml", "");
        Rss.Sub ss = st.add(U() + "/summary.xml", ""); ss.fullText = true;
        Rss.Sub slow = st.add(U() + "/slow.xml", "慢");
        Rss.Sub dead = st.add(U() + "/404.xml", "");
        Rss.Fetcher f = new Rss.Fetcher(st, books, Rss.HTTP, Rss.AS_IS);
        f.feedTimeoutMs = 1500;
        f.allowLocal = true;   // 假服务器就在 127.0.0.1
        check(Rss.local("http://127.0.0.1:8080/x") && Rss.local("http://localhost/x") && !Rss.local("http://192.168.1.2/x"), "local(): loopback detected");
        f.now = Rss.date("2026-12-18T01:00:00Z");
        List<Rss.Result> rs = f.fetchAll(null);
        check(rs.size() == 6, "six results");
        check(sr.title.equals("示例博客 & 新闻") && sr.lastError.isEmpty(), "feed title learned");
        check(slow.lastError.length() > 0 && dead.lastError.contains("404"), "timeout / 404 recorded silently: " + slow.lastError + " | " + dead.lastError);
        File log = new File(tmp, "rss/rss.log");
        check(log.isFile() && new String(CalibreLink.readFile(log, 1 << 20), "UTF-8").contains("fail " + U() + "/slow.xml"), "failures logged");
        File dir = new File(books, "新闻/示例博客 & 新闻");
        File[] eps = dir.listFiles();
        check(eps != null && eps.length == 1 && eps[0].getName().equals("示例博客 & 新闻 2026-12-18 " + new java.text.SimpleDateFormat("HHmm").format(new java.util.Date(f.now)) + ".epub"), "issue file in Books/新闻/<feed>/");
        Epub.Book b = Epub.load(eps[0]);
        String text = all(b);
        check(CalibreLinkTest.othersCanRead(eps[0]) && CalibreLinkTest.othersCanRead(dir), "issue readable by other apps");
        check(b.chapters.size() == 4 && text.contains("正文 3 的内容") && text.contains("正文 1 的内容") && !text.contains("bad"), "issue: 3 articles, scripts stripped");
        List<String> toc = new ArrayList<String>();
        for (Epub.TocItem t : b.toc) toc.add(t.title);
        check(toc.size() >= 3 && toc.get(0).equals("第 3 篇 & 更多") && toc.get(2).equals("第 1 篇 & 更多"), "issue: newest first in TOC " + toc);
        ZipFile z = new ZipFile(eps[0]);
        int imgs = 0; boolean pixel = false;
        for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements();) { String n = e.nextElement().getName(); if (n.startsWith("OEBPS/images/")) imgs++; }
        String a1 = new String(CalibreLink.readFile(tmpCopy(z, z.getEntry("OEBPS/a001.xhtml"), tmp), 1 << 20), "UTF-8");
        pixel = a1.contains("pixel");
        z.close();
        check(imgs == 3 && !pixel, "images downloaded (3), tracking pixel skipped");
        check(a1.contains("href=\"" + U() + "/rel/3\""), "relative link inside article resolved against the article URL");
        check(a1.contains("作者3 · 2026-12-13") , "article meta line: author · date");
        Epub.Book ab = Epub.load(new File(books, "新闻/我的 Atom").listFiles()[0]);
        check(all(ab).contains("Atom html body") && all(ab).contains("XHTML body two") && all(ab).contains("second para"), "atom issue readable");
        Epub.Book gb = Epub.load(new File(books, "新闻/中文编码源").listFiles()[0]);
        check(all(gb).contains("这是用 GBK 编码的正文内容"), "gbk issue readable");
        Epub.Book sb = Epub.load(new File(books, "新闻/Only summaries").listFiles()[0]);
        String st2 = all(sb);
        check(st2.contains("real article paragraph number 7") && st2.contains("second article paragraph number 7") && !st2.contains("First!") && !st2.contains("Ads ads") && !st2.contains("(c) site"),
            "full text: <article> and densest block extracted, comments/sidebar/footer left out");
        check(!new File(books, "新闻/慢").exists(), "no empty issue for failed feed");

        // 再抓：没有新文章 → 不出新的一期
        f.now += 3600_000L;
        f.fetchAll(null);
        check(dir.listFiles().length == 1, "no new items → no new issue");
        // 来了新文章：只收新的；留最近 2 期
        page("/rss.xml", "application/rss+xml", rss(4));
        f.now += 3600_000L;
        f.fetchAll(null);
        File[] two = dir.listFiles();
        check(two.length == 2, "new item → second issue");
        File newest = null;
        for (File x : two) if (newest == null || x.getName().compareTo(newest.getName()) > 0) newest = x;
        Epub.Book nb = Epub.load(newest);
        check(nb.chapters.size() == 2 && all(nb).contains("正文 4 的内容") && !all(nb).contains("正文 3 的内容"), "second issue has only the new article");
        page("/rss.xml", "application/rss+xml", rss(5));
        f.now += 3600_000L;
        for (File x : two) x.setLastModified(System.currentTimeMillis() + 86400_000L);  // mtime 乱了也按文件名里的时间删
        f.fetchAll(null);
        File[] kept = dir.listFiles();
        boolean hasOldest = false;
        for (File x : kept) if (x.getName().contains(new java.text.SimpleDateFormat("HHmm").format(new java.util.Date(Rss.date("2026-12-18T01:00:00Z"))) + ".epub")) hasOldest = true;
        check(kept.length == 2 && !hasOldest, "keep = 2: oldest issue deleted");
        Rss.Store again = new Rss.Store(new File(tmp, "rss"));
        check(again.subs.size() == 6 && again.get(sr.id).seen.contains("post-5") && again.get(ss.id).fullText && again.settings.keep == 2, "store + seen + settings persisted");
    }
}
