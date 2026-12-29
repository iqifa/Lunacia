package cn.qingyan.chat;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.SAXParserFactory;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

/** Extracts local text only. The caller owns the stream. No HTML is executed or loaded. */
final class BookReader {
    private static final int MIB = 1024 * 1024;
    private static final int MAX_CHARS = 1_200_000;
    private static final String LARGE = "文件过大，请拆成较小的文件再导入。";
    private static final String BAD = "EPUB 结构不完整，请使用无 DRM 的文字版 EPUB。";
    private static final String ENCRYPTED = "无法读取加密的章节，请使用无 DRM 的 EPUB。";
    private static final String ENCODING = "无法识别文字编码，请另存为 UTF-8 后导入。";

    private static final class Problem extends IOException {
        Problem(String text) { super(text); }
    }

    static String friendly(Exception e) {
        if (e instanceof Problem) return e.getMessage();
        if (e instanceof SecurityException) return "没有文件读取权限，请重新选择文件。";
        if (e instanceof ZipException || e instanceof SAXException) return BAD;
        return "文件读取失败，请检查文件后重试。";
    }

    static String read(InputStream source, String displayName) throws Exception {
        String name = displayName == null ? "" : displayName.trim().toLowerCase(Locale.ROOT);
        if (source == null) throw new Problem("无法打开文件，请重新选择。");
        Text out = new Text();
        if (name.endsWith(".epub")) {
            epub(source, out);
        } else if (name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".markdown")) {
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = source.read(buffer)) != -1) {
                if (data.size() + n > 5 * MIB) throw new Problem(LARGE);
                data.write(buffer, 0, n);
            }
            plain(decode(data.toByteArray()), !name.endsWith(".txt"), out);
        } else {
            throw new Problem("请选择 TXT、Markdown 或 EPUB 文件。");
        }
        if (out.value.length() == 0) throw new Problem("文件里没有可读取的正文。");
        return out.value.toString();
    }

    private static String decode(byte[] data) throws IOException {
        Charset charset = StandardCharsets.UTF_8;
        int offset = 0;
        if (data.length >= 3 && data[0] == (byte)0xef && data[1] == (byte)0xbb && data[2] == (byte)0xbf) offset = 3;
        else if (data.length >= 2 && data[0] == (byte)0xff && data[1] == (byte)0xfe) {
            charset = StandardCharsets.UTF_16LE;
            offset = 2;
        } else if (data.length >= 2 && data[0] == (byte)0xfe && data[1] == (byte)0xff) {
            charset = StandardCharsets.UTF_16BE;
            offset = 2;
        }
        String text;
        try {
            text = charset.newDecoder().decode(ByteBuffer.wrap(data, offset, data.length - offset)).toString();
        } catch (CharacterCodingException malformed) {
            if (offset != 0) throw new Problem(ENCODING);
            try {
                text = Charset.forName("GB18030").newDecoder().decode(ByteBuffer.wrap(data)).toString();
            } catch (CharacterCodingException | IllegalArgumentException invalid) {
                throw new Problem(ENCODING);
            }
        }
        if (text.indexOf('\0') >= 0) throw new Problem(ENCODING);
        return text;
    }

    private static final class Text {
        final StringBuilder value = new StringBuilder();
        int lines;
        boolean space;
        void line(int count) { lines = Math.max(lines, count); }
        void append(char c) throws IOException {
            if (c == '\ufeff' || c == '\u200b' || c == '\u00ad') return;
            if (Character.isWhitespace(c) || c == '\u00a0') { space = true; return; }
            if (Character.isISOControl(c)) return;
            if (value.length() != 0) {
                if (lines > 0) value.append(lines == 2 ? "\n\n" : "\n");
                else if (space) value.append(' ');
            }
            lines = 0;
            space = false;
            value.append(c);
            if (value.length() > MAX_CHARS) throw new Problem("正文超过 120 万字符，请拆分后导入。");
        }
    }

    private static final Pattern LINK = Pattern.compile("!?\\[([^\\]]{0,500})\\]\\([^()]{0,2000}\\)");
    private static final Pattern PREFIX = Pattern.compile("^(?:#{1,6}|>|[-+*])\\s+");

    private static void plain(String text, boolean markdown, Text out) throws IOException {
        boolean code = false;
        int start = 0;
        while (start < text.length()) {
            int end = start;
            while (end < text.length() && text.charAt(end) != '\n' && text.charAt(end) != '\r') end++;
            String line = text.substring(start, end).trim();
            start = end + 1;
            if (start < text.length() && text.charAt(end) == '\r' && text.charAt(start) == '\n') start++;
            if (line.isEmpty()) { out.line(2); continue; }
            if (markdown) {
                if (line.startsWith("```") || line.startsWith("~~~")) { code = !code; continue; }
                if (!code) {
                    line = PREFIX.matcher(line).replaceFirst("");
                    line = LINK.matcher(line).replaceAll("$1").replace("**", "").replace("__", "")
                            .replace("~~", "").replace("`", "");
                }
            }
            for (int i = 0; i < line.length(); i++) out.append(line.charAt(i));
            out.line(1);
        }
    }

    /** Bound compressed input too, including ZIP headers and long streams of empty blocks. */
    private static final class Limited extends FilterInputStream {
        int remaining = 48 * MIB;
        Limited(InputStream source) { super(source); }
        private int count(int n) throws IOException {
            if (n > 0 && (remaining -= n) < 0) throw new Problem(LARGE);
            return n;
        }
        @Override public int read() throws IOException {
            int c = in.read();
            if (c != -1) count(1);
            return c;
        }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            return count(in.read(b, off, len));
        }
        @Override public void close() { /* The caller closes the original stream. */ }
    }

    private static Map<String,byte[]> unzip(InputStream source) throws Exception {
        Map<String,byte[]> files = new HashMap<>();
        int count = 0, unpacked = 0, retained = 0;
        byte[] buffer = new byte[16384];
        try (ZipInputStream zip = new ZipInputStream(new Limited(source))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++count > 4096) throw new Problem("EPUB 文件项超过 4096 个，请拆分后导入。");
                String path = entry.getName();
                if (path.length() > 1024) throw new Problem(BAD);
                String lower = path.toLowerCase(Locale.ROOT);
                boolean markup = lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml")
                        || lower.endsWith(".xht") || lower.endsWith(".opf") || lower.endsWith(".xml");
                ByteArrayOutputStream data = markup ? new ByteArrayOutputStream() : null;
                int n;
                while ((n = zip.read(buffer)) != -1) {
                    if ((unpacked += n) > 48 * MIB) throw new Problem(LARGE);
                    if (markup) {
                        if ((retained += n) > 12 * MIB || data.size() + n > 5 * MIB) throw new Problem(LARGE);
                        data.write(buffer, 0, n);
                    }
                }
                if (markup && files.put(path, data.toByteArray()) != null) throw new Problem(BAD);
            }
        }
        return files;
    }

    // Parse small EPUB metadata as characters only. DTDs and all external resolution are rejected.
    private interface Tag { void open(String name, Attributes attrs) throws SAXException; }
    private static void metadata(byte[] data, Tag tag) throws Exception {
        if (data == null) throw new Problem(BAD);
        if (data.length > MIB) throw new Problem(LARGE);
        String xml = decode(data);
        if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY")) throw new Problem(BAD);
        SAXParserFactory factory = SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setValidating(false);
        XMLReader reader = factory.newSAXParser().getXMLReader();
        reader.setEntityResolver((publicId, systemId) -> { throw new SAXException("External reference"); });
        DefaultHandler handler = new DefaultHandler() {
            int depth;
            @Override public void startElement(String uri, String name, String q, Attributes attrs) throws SAXException {
                if (++depth > 64) throw new SAXException("Nesting");
                tag.open(name, attrs);
            }
            @Override public void endElement(String uri, String name, String q) { depth--; }
        };
        reader.setContentHandler(handler);
        reader.setErrorHandler(handler);
        reader.parse(new InputSource(new StringReader(xml)));
    }

    /** Resolve manifest paths against the package directory inside the in-memory archive only. */
    private static String resolve(String dir, String href) throws Exception {
        if (href == null || href.length() > 2048) throw new Problem(BAD);
        int end = href.indexOf('#');
        String raw = end < 0 ? href : href.substring(0, end);
        String rel;
        try { rel = URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8"); }
        catch (IllegalArgumentException badEscape) { throw new Problem(BAD); }
        if (rel.startsWith("/") || rel.contains(":") || rel.contains("\\")) throw new Problem(BAD);
        List<String> parts = new ArrayList<>();
        for (String part : (dir + rel).split("/")) {
            if (part.equals(".") || part.isEmpty()) continue;
            if (part.equals("..")) {
                if (parts.isEmpty()) throw new Problem(BAD);
                parts.remove(parts.size() - 1);
            } else parts.add(part);
        }
        return String.join("/", parts);
    }

    private static void epub(InputStream source, Text out) throws Exception {
        Map<String,byte[]> files = unzip(source);
        List<String> roots = new ArrayList<>();
        metadata(files.get("META-INF/container.xml"), (tag, a) -> {
            if (tag.equals("rootfile")) roots.add(a.getValue("full-path"));
        });
        if (roots.isEmpty()) throw new Problem(BAD);
        String opf = resolve("", roots.get(0));
        String dir = opf.substring(0, opf.lastIndexOf('/') + 1);
        Set<String> encrypted = new HashSet<>();
        byte[] encryption = files.get("META-INF/encryption.xml");
        if (encryption != null) {
            List<String> refs = new ArrayList<>();
            metadata(encryption, (tag, a) -> {
                if (tag.equals("CipherReference")) refs.add(a.getValue("URI"));
            });
            for (String ref : refs) encrypted.add(resolve("", ref));
            if (encrypted.contains(opf)) throw new Problem(ENCRYPTED);
        }
        Map<String,String> manifest = new HashMap<>();
        List<String> spine = new ArrayList<>();
        metadata(files.get(opf), (tag, a) -> {
            if (tag.equals("item")) {
                String type = a.getValue("media-type");
                if (type == null || type.equals("application/xhtml+xml") || type.equals("text/html"))
                    manifest.put(a.getValue("id"), a.getValue("href"));
            } else if (tag.equals("itemref") && !"no".equals(a.getValue("linear"))) {
                if (spine.size() >= 4096) throw new SAXException("Spine too large");
                spine.add(a.getValue("idref"));
            }
        });
        Set<String> visited = new HashSet<>();
        for (String id : spine) {
            if (!manifest.containsKey(id)) continue;
            String path = resolve(dir, manifest.get(id));
            if (!visited.add(path)) continue;
            if (encrypted.contains(path)) throw new Problem(ENCRYPTED);
            byte[] item = files.get(path);
            if (item == null) throw new Problem(BAD);
            out.line(2);
            html(decode(item), out);
        }
        if (visited.isEmpty()) throw new Problem(BAD);
    }

    // Tolerate HTML void elements. Never instantiate a browser, resolve a DTD, or fetch linked assets.
    private static final String HIDDEN = " head script style noscript template svg math rt rp nav iframe ";
    private static final String BLOCK = " p div br li ul ol section article h1 h2 h3 h4 h5 h6 pre hr tr td blockquote figcaption ";

    private static void html(String text, Text out) throws IOException {
        int i = 0;
        String skip = null;
        while (i < text.length()) {
            char c = text.charAt(i++);
            if (c == '<') {
                if (text.startsWith("!--", i)) {
                    int end = text.indexOf("-->", i + 3);
                    if (end < 0) throw new Problem(BAD);
                    i = end + 3;
                    continue;
                }
                boolean closing = i < text.length() && text.charAt(i) == '/';
                if (skip != null && !closing) continue;
                if (closing) i++;
                int start = i;
                while (i < text.length() && (Character.isLetterOrDigit(text.charAt(i))
                        || text.charAt(i) == ':' || text.charAt(i) == '-')) i++;
                if (i - start > 128) throw new Problem(BAD);
                String tag = text.substring(start, i).toLowerCase(Locale.ROOT);
                tag = tag.substring(tag.lastIndexOf(':') + 1);
                if (skip != null && !skip.equals(tag)) continue;
                char quote = 0;
                while (i < text.length()) {
                    c = text.charAt(i++);
                    if (quote != 0) { if (c == quote) quote = 0; }
                    else if (c == '"' || c == '\'') quote = c;
                    else if (c == '>') break;
                }
                if (skip != null) { skip = null; continue; }
                if (!closing && HIDDEN.contains(" " + tag + " ") && text.charAt(i - 2) != '/') skip = tag;
                if (BLOCK.contains(" " + tag + " ")) out.line(1);
            } else if (skip == null) {
                if (c == '&') {
                    int end = i;
                    while (end < text.length() && end - i < 14 && text.charAt(end) != ';') end++;
                    if (end < text.length() && text.charAt(end) == ';') {
                        int cp = entity(text.substring(i, end));
                        if (cp >= 0) {
                            for (char ch : Character.toChars(cp)) out.append(ch);
                            i = end + 1;
                            continue;
                        }
                    }
                }
                out.append(c);
            }
        }
    }

    private static int entity(String name) {
        switch (name) {
            case "amp": return '&';
            case "lt": return '<';
            case "gt": return '>';
            case "quot": return '"';
            case "apos": return '\'';
            case "nbsp": case "ensp": case "emsp": return ' ';
            case "ldquo": return '“';
            case "rdquo": return '”';
            case "lsquo": return '‘';
            case "rsquo": return '’';
            case "hellip": return '…';
            case "mdash": return '—';
            case "ndash": return '–';
            default:
                if (!name.startsWith("#")) return -1;
                try {
                    boolean hex = name.startsWith("#x") || name.startsWith("#X");
                    int cp = Integer.parseInt(name.substring(hex ? 2 : 1), hex ? 16 : 10);
                    return Character.isValidCodePoint(cp) && (cp < 0xd800 || cp > 0xdfff) ? cp : -1;
                } catch (NumberFormatException invalid) { return -1; }
        }
    }
}
