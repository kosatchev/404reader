package app.reader404.fixtures;

import android.graphics.Bitmap;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Original test-only 5.0 and 6.3 archives with a stored cluster, a redirect and nested assets. */
public final class ZimFixture {
    public static final String SECOND = "dir/Тест + 50% #1.html";

    private static final class Item {
        final String title;
        final int type;
        final byte[] bytes;

        Item(String title, int type, byte[] bytes) {
            this.title = title;
            this.type = type;
            this.bytes = bytes;
        }
    }

    private static Item text(String title, int type, String content) {
        return new Item(title, type, content.getBytes(UTF_8));
    }

    private static byte[] image() {
        Bitmap bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(0xff39994b);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes);
        bitmap.recycle();
        return bytes.toByteArray();
    }

    public static void write(File file, boolean modern, boolean home) throws IOException {
        write(file, modern, home, true);
    }

    public static void write(File file, boolean modern, boolean home, boolean indexed) throws IOException {
        write(file, modern, home, indexed, false);
    }

    public static void write(File file, boolean modern, boolean home, boolean indexed, boolean oversize) throws IOException {
        write(file, modern, home, indexed, oversize, false);
    }

    public static void write(File file, boolean modern, boolean home, boolean indexed, boolean oversize,
            boolean searchable) throws IOException {
        Map<String, Item> items = new TreeMap<>();
        String ns = modern ? "C/" : "A/";
        String css = modern ? "C/-/style.css" : "-/style.css";
        String picture = modern ? "C/I/pic.png" : "I/pic.png";
        String up = modern ? "../" : "../../";
        String start = "<html><head><title>ZIM home</title><script>document.title='unsafe'</script>"
            + "<meta http-equiv='refresh' content='0;url=https://example.invalid'>"
            + "<link rel='stylesheet' href='" + up + "-/style.css'></head><body>"
            + "<p><a id='local' style='position:absolute;left:0;top:0;width:100%;height:64px;z-index:2' href='../alias#part'>ZimNextArticle</a></p>"
            + "<a id='hash' href='#bottom'>Anchor</a><a href='file:///android_asset/x'>Outside</a>"
            + "<a href='content://other/id'>Provider</a><a href='https://example.invalid/'>Remote</a>"
            + "<iframe src='https://example.invalid/'></iframe>"
            + "<img src='" + up + "I/pic.png'><img src='absent.png'>"
            + "<p style='height:2400px'>ZimHomeNeedle</p><p id='bottom'>ZimEndNeedle</p></body></html>";
        items.put(ns + "dir/home.html", text("Home", 0, start));
        items.put(ns + SECOND, text("Second <&>", 0, "<title>ZIM second</title>"
            + "<p style='height:2400px'>ZimSecondNeedle</p><p id='part'>Target</p>"
            + "<p style='height:1200px'>After</p><p>Кав'ярня near the target</p>"));
        items.put(ns + "alias", new Item("Статья по ссылке", -1, null));
        items.put(ns + "cafe", text("Café", 0, "<title>Café</title>"
            + "<style>@media(max-width:640px){.nowrap{white-space:nowrap}"
            + ".wikitable td{min-width:900px}}</style>"
            + (searchable ? "<nav>Wrong temperature</nav><div hidden>Hidden degrees</div>"
                + "<p>Water <b>temperature</b> is 96 &amp; rising by two degrees.</p>" : "")
            + "<table class='infobox' style='width:23em;float:right'>"
            + "<tr><th colspan='2'>Café</th></tr><tr><th scope='row' style='min-width:10.5em'>"
            + "Температура воды</th><td><span class='nowrap'>From 90 to 96 degrees Celsius</span></td></tr></table>"
            + "<table class='wikitable'><caption>Sizes</caption>"
            + "<tr><td>Small</td><td>WideTableEnd</td></tr></table>"
            + "<ol class='mw-references'><li><span class='nowrap'>"
            + "This long reference should wrap inside the article even on a narrow phone screen."
            + "</span></li></ol>"
            + "<div class='navbox' role='navigation'><table style='min-width:900px'>"
            + "<tr><td><a href='alias'>NavigationLink</a></td></tr></table></div>"
            + "<figure class='noresize' style='width:480px'><img width='480' usemap='#diagram' src='"
            + (modern ? "" : "../") + "I/pic.png'><map name='diagram'>"
            + "<area shape='rect' coords='400,0,480,80' href='alias'>"
            + "<area shape='rect' coords='0,0,80,80' href='https://example.invalid/'>"
            + "</map><figcaption>Diagram</figcaption></figure>"));
        if (oversize) {
            byte[] large = new byte[4 * 1024 * 1024 + 1];
            java.util.Arrays.fill(large, (byte) ' ');
            byte[] marker = "<title>Large</title><p>Large page</p>".getBytes(UTF_8);
            System.arraycopy(marker, 0, large, 0, marker.length);
            items.put(ns + "oversize", new Item("Large", 0, large));
        }
        items.put(ns + "empty", text("", 0, "<title>Empty</title>"));
        items.put(ns + "alpha", text("Ёлка", 0, "<title>Ёлка</title>"));
        items.put(css, text("", 1, "body{padding:10px}#local{display:block;font-size:26px}"));
        items.put(picture, new Item("", 2, image()));
        items.put(ns + "font.woff2", new Item("", 3, new byte[] {1, 2, 3}));
        items.put(ns + "bad.js", text("", 4, "document.title='unsafe'"));
        items.put("M/Title", text("", 5, "ZIM тест"));
        items.put("M/Creator", text("", 5, "404reader QA"));
        items.put("M/Illustration_48x48@1", new Item("", 2, image()));
        if (!home) {
            for (int i = 0; i < 140; i++) items.put(ns + "sample" + i, text("Item " + i, 0,
                    "<p>A signal from orbit in sample " + i + ".</p>"));
        }

        if (searchable && modern && !home) {
            items.put("C/sample79", text("Orbit", 0, "<p>Orbit</p>"));
            items.put("C/sample20", text("Star map", 0, "<p>Star map</p>"));
            items.put("C/sample30", text("sie", 0, "<p>sie</p>"));
            items.put("C/sample31", text("Sie", 0, "<p>Sie</p>"));
            items.put("X/fulltext/xapian", new Item("", 7, GlassFixture.ranking()));
        } else if (searchable) {
            items.put("X/fulltext/xapian", new Item("", 7, GlassFixture.create(ns + "alias", ns + "cafe")));
        }
        List<String> keys = new ArrayList<>(items.keySet());
        List<String> order = new ArrayList<>(keys);
        if (modern) order.removeIf(k -> items.get(k).type > 0);
        order.sort((a, b) -> {
            int nsOrder = Character.compare(a.charAt(0), b.charAt(0));
            if (nsOrder != 0) return nsOrder;
            String left = items.get(a).title;
            String right = items.get(b).title;
            return (left.isEmpty() ? a.substring(2) : left)
                    .compareTo(right.isEmpty() ? b.substring(2) : right);
        });
        ByteBuffer titles = ByteBuffer.allocate(order.size() * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (String key : order) titles.putInt(keys.indexOf(key));
        if (indexed && modern) {
            String listing = "X/listing/titleOrdered/v1";
            items.put(listing, new Item("", 6, titles.array()));
            keys.add(listing);
        }
        ByteBuffer b = ByteBuffer.allocate(oversize ? 5 * 1024 * 1024 : 256 * 1024).order(ByteOrder.LITTLE_ENDIAN);
        b.position(80);
        b.put("text/html\0text/css\0image/png\0font/woff2\0application/javascript\0text/plain\0application/octet-stream+zimlisting\0application/octet-stream+xapian\0\0".getBytes(UTF_8));
        int cluster = b.position();
        b.put((byte) 1);
        int startOfTable = b.position();
        int blobs = items.size() - 1;
        b.position(startOfTable + (blobs + 1) * 4);
        int count = 0;
        for (Item item : items.values()) {
            if (item.bytes == null) continue;
            b.putInt(startOfTable + 4 * count++, b.position() - startOfTable);
            b.put(item.bytes);
        }
        b.putInt(startOfTable + 4 * count, b.position() - startOfTable);
        List<Integer> positions = new ArrayList<>();
        count = 0;
        for (String key : keys) {
            Item item = items.get(key);
            positions.add(b.position());
            b.putShort((short) item.type).put((byte) 0).put((byte) key.charAt(0)).putInt(0);
            if (item.type < 0) b.putInt(keys.indexOf(ns + SECOND));
            else b.putInt(0).putInt(count++);
            b.put(key.substring(2).getBytes(UTF_8)).put((byte) 0).put(item.title.getBytes(UTF_8)).put((byte) 0);
        }
        int paths = b.position();
        for (int pos : positions) b.putLong(pos);
        long titleIndex = -1;
        if (indexed && !modern) {
            titleIndex = b.position();
            b.put(titles.array());
        }
        int clusters = b.position();
        b.putLong(cluster);
        int end = b.position();
        b.position(0);
        b.putInt(0x044d495a).putShort((short) (modern ? 6 : 5)).putShort((short) (modern ? 3 : 0));
        b.putLong(1).putLong(2).putInt(items.size()).putInt(1);
        b.putLong(paths).putLong(titleIndex).putLong(clusters).putLong(80);
        b.putInt(home ? keys.indexOf(ns + "dir/home.html") : -1).putInt(-1).putLong(end);
        try {
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            md5.update(b.array(), 0, end);
            b.position(end);
            b.put(md5.digest());
            Files.write(file.toPath(), java.util.Arrays.copyOf(b.array(), b.position()));
        } catch (NoSuchAlgorithmException missing) {
            throw new IOException(missing);
        }
    }
}
