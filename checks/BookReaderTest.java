package cn.qingyan.chat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class BookReaderTest {
    private static int checks;
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Book extraction check " + (checks+1));
        checks++;
    }
    private static String read(String file, byte[] data) throws Exception {
        return BookReader.read(new ByteArrayInputStream(data),file);
    }
    private static void bad(String file, byte[] data) {
        try { read(file,data); throw new AssertionError("Unexpected acceptance"); }
        catch (Exception e) { check(!BookReader.friendly(e).isEmpty()); }
    }
    private static void entry(ZipOutputStream zip, String path, String text) throws Exception {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
    private static byte[] epub(String prefix, String href) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            entry(zip,"META-INF/container.xml",prefix+
                    "<container><rootfiles><rootfile full-path=\"Text/main.opf\"/></rootfiles></container>");
            entry(zip,"Text/main.opf","<package><manifest><item id=\"b\" href=\"second.xhtml\"/>"
                    +"<item id=\"a\" href=\""+href+"\"/></manifest>"
                    +"<spine><itemref idref=\"a\"/><itemref idref=\"b\"/></spine></package>");
            entry(zip,"Text/second.xhtml","<p>第二章</p>");
            entry(zip,"Text/first.xhtml","<head>隐藏</head><p>第一章 &amp; 文字</p>"
                    +"<script>ignore()</script><img src='https://test.invalid/no'/>");
        }
        return bytes.toByteArray();
    }
    public static void main(String[] args) throws Exception {
        check(read("阅读.TXT","\uFEFF第一行\r\n第二行".getBytes(StandardCharsets.UTF_8)).equals("第一行\n第二行"));
        check(read("gb.txt","中文示例".getBytes("GB18030")).equals("中文示例"));
        check(read("sample.md","# 标题\n\n**正文** [文字](https://test.invalid)".getBytes(StandardCharsets.UTF_8))
                .equals("标题\n\n正文 文字"));
        check(read("book.epub",epub("","first.xhtml")).equals("第一章 & 文字\n\n第二章"));
        bad("sample.pdf",new byte[0]);
        bad("sample.txt"," \n".getBytes(StandardCharsets.UTF_8));
        bad("sample.txt",new byte[5*1024*1024+1]);
        bad("sample.txt",new String(new char[1200001]).replace('\0','x').getBytes(StandardCharsets.UTF_8));
        bad("bad.epub",epub("<!DOCTYPE container>","first.xhtml"));
        bad("bad.epub",epub("","../../other.xhtml"));
        bad("bad.epub",epub("","https://test.invalid/other.xhtml"));
        System.out.println("PASS: "+checks+" book import checks");
    }
}
