package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;

// Test-only stand-in for the Android storage boundary.
final class Vault {
    final Map<String, String> records = new HashMap<>();
    String failSlot;

    String read(String slot) { return records.getOrDefault(slot, ""); }
    void write(String slot, String value) throws IOException {
        if (slot.equals(failSlot)) throw new IOException("Simulated write failure");
        records.put(slot, value);
    }
    void remove(String slot) { records.remove(slot); }
}

public final class BookTest {
    private static JSONArray catalog;
    private static int assertions;
    private static final String URL_A = "https://a.example/v1/chat/completions";
    private static final String URL_B = "https://b.example/v1/chat/completions";

    private static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
        assertions++;
    }
    private interface Action { void run() throws Exception; }
    private static void rejected(Action action) throws Exception {
        try { action.run(); }
        catch (ChatBook.InputError expected) { assertions++; return; }
        throw new AssertionError("An invalid operation was accepted");
    }
    private static JSONObject config(String id, String model, String key, String endpoint) {
        return new JSONObject().put("id", id).put("model", model).put("key", key).put("endpoint", endpoint);
    }
    private static String repeat(int count) {
        return new String(new char[count]).replace('\0', '文');
    }
    private static void allProviders() throws Exception {
        Vault disk = new Vault();
        ChatBook book = new ChatBook(disk, catalog);
        check(book.snapshot().getString("active").isEmpty(), "Initial selection must be empty");
        check(book.snapshot().getJSONArray("chat").length() == 0, "Expected no initial turns");
        rejected(() -> book.select("deepseek"));
        rejected(() -> book.request("deepseek", "test"));
        rejected(() -> book.configure(config("unknown", "m", "abc", URL_A)));
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject service = catalog.getJSONObject(i);
            String id = service.getString("id");
            boolean custom = service.optBoolean("custom");
            String model = custom ? "my-model" : service.getString("model");
            String endpoint = custom ? URL_A : service.getString("endpoint");
            String key = "test-secret-" + id;
            if (!custom) rejected(() -> book.configure(config(id, model, "", URL_B)));
            book.configure(config(id, model, key, custom ? URL_A : URL_B));
            ChatBook.Request request = book.request(id, "ask-" + id);
            check(request.url.equals(endpoint), "Wrong destination for " + id);
            check(request.model.equals(model) && request.key.equals(key), "Wrong account for " + id);
            check(request.protocol.equals(id.equals("claude") ? "anthropic" : "openai"), "Wrong protocol");
            check(request.messages.length() == 1, "Another provider's turns reached " + id);
            check(book.snapshot().getJSONArray("chat").length() == 0, "Pending turn committed prematurely");
            book.commit(request, "answer-" + id, "private-context");
            check(!book.snapshot().toString().contains("test-secret-"), "Key leaked in snapshot");
            check(!book.snapshot().toString().contains("private-context"), "Reasoning leaked in snapshot");
        }
        ChatBook loaded = new ChatBook(disk, catalog);
        check(loaded.snapshot().getString("active").equals(book.snapshot().getString("active")), "Active provider lost");
        for (int i = 0; i < catalog.length(); i++) {
            String id = catalog.getJSONObject(i).getString("id");
            loaded.select(id);
            JSONArray turns = loaded.snapshot().getJSONArray("chat");
            check(turns.length() == 1 && turns.getJSONObject(0).getString("q").equals("ask-" + id), "Mixed history");
            ChatBook.Request next = loaded.request(id, "next");
            check(next.key.equals("test-secret-" + id), "Mixed keys");
            check(next.messages.length() == 3, "Wrong turn count");
            JSONObject user = next.messages.getJSONObject(0);
            JSONObject answer = next.messages.getJSONObject(1);
            check(user.getString("role").equals("user") && user.getString("content").equals("ask-" + id), "Lost question");
            check(answer.getString("role").equals("assistant") && answer.getString("content").equals("answer-" + id), "Lost answer");
            check(answer.has("reasoning_content") == id.equals("kimi"), "Incorrect private reasoning context");
            check(!next.messages.toString().contains("test-secret-"), "API key in message history");
        }
        loaded.select("deepseek");
        ChatBook.Request stale = loaded.request("deepseek", "pending");
        loaded.select("kimi");
        rejected(() -> loaded.clear("deepseek"));
        rejected(() -> loaded.request("deepseek", "stale"));
        rejected(() -> loaded.commit(stale, "bad", ""));
        loaded.clear("kimi");
        check(loaded.request("kimi", "next").messages.length() == 1, "Clear left context");
        loaded.select("deepseek");
        check(loaded.request("deepseek", "next").messages.length() == 3, "Another provider was cleared");
        loaded.forget("deepseek");
        check(!disk.records.containsKey("profile_deepseek"), "Forgotten profile still stored");
        check(!loaded.snapshot().getString("active").equals("deepseek"), "Forgotten provider active");
        rejected(() -> loaded.select("deepseek"));
        for (int i = 0; i < catalog.length(); i++) loaded.forget(catalog.getJSONObject(i).getString("id"));
        check(new ChatBook(disk, catalog).snapshot().getString("active").isEmpty(), "Forgotten provider restored");
    }

    private static void customService() throws Exception {
        Vault disk = new Vault();
        ChatBook b = new ChatBook(disk, catalog);
        for (String unsafe : new String[]{"http://a.example/v1", "", "file:///root", "https://user@a.example",
                URL_A + "?key=abc", URL_A + "#frag", "https://a.example:65536/x", "https://a.example:0/x"}) {
            rejected(() -> b.configure(config("custom", "model", "key", unsafe)));
        }
        for (String model : new String[]{"", "  ", repeat(181), "abc\ndef"}) {
            rejected(() -> b.configure(config("custom", model, "key", URL_A)));
        }
        for (String key : new String[]{"has space", "line\nbreak", "中文", repeat(4097)}) {
            rejected(() -> b.configure(config("custom", "model", key, URL_A)));
        }
        b.configure(config("custom", "m", "secret-A", URL_A));
        b.commit(b.request("custom", "first-A"), "answer-A", "");
        b.configure(config("custom", "m", "", URL_A));
        ChatBook.Request stale = b.request("custom", "again");
        check(stale.key.equals("secret-A") && stale.messages.length() == 3, "Blank edit erased key or turns");
        rejected(() -> b.configure(config("custom", "other", "", URL_A)));
        rejected(() -> b.configure(config("custom", "m", "", URL_B).put("reset", true)));
        rejected(() -> b.configure(config("custom", "m", "secret-B", URL_B)));
        check(b.request("custom", "again").url.equals(URL_A), "Rejected edit changed active endpoint");
        b.configure(config("custom", "m", "secret-B", URL_B).put("reset", true));
        rejected(() -> b.commit(stale, "late-A", ""));
        ChatBook.Request after = b.request("custom", "first-B");
        check(after.key.equals("secret-B") && after.url.equals(URL_B), "Wrong custom credentials");
        check(after.messages.length() == 1 && !disk.records.toString().contains("secret-A"), "Stale credentials or messages");
        b.commit(after, "answer-B", "");
        b.configure(config("custom", "other", "", URL_B).put("reset", true));
        rejected(() -> b.commit(after, "late-B", ""));
        check(b.request("custom", "test").messages.length() == 1, "Model change kept stale turns");
        b.configure(config("custom", "other", "", URL_B).put("dropKey", true));
        check(new ChatBook(disk, catalog).request("custom", "test").key.isEmpty(), "Dropped key persisted");
    }

    private static void boundsAndFailures() throws Exception {
        Vault disk = new Vault();
        ChatBook b = new ChatBook(disk, catalog);
        b.configure(config("custom", "model", "", URL_A));
        rejected(() -> b.request("custom", "  \n"));
        rejected(() -> b.request("custom", repeat(16001)));
        check(b.request("custom", repeat(16000)).question.length() == 16000, "Valid input rejected");
        for (int i = 0; i < 35; i++) b.commit(b.request("custom", "q" + i), "a" + i, "");
        JSONArray display = b.snapshot().getJSONArray("chat");
        check(display.length() == 30 && display.getJSONObject(0).getString("q").equals("q5"), "Display limit");
        JSONArray messages = b.request("custom", "next").messages;
        check(messages.length() == 25 && messages.getJSONObject(0).getString("content").equals("q23"), "Context limit");
        disk.failSlot = "profile_custom";
        try { b.clear("custom"); throw new AssertionError("Write failure swallowed"); }
        catch (IOException expected) { assertions++; }
        check(b.snapshot().getJSONArray("chat").length() == 30, "Failed save changed in-memory state");
        disk.failSlot = null;
        b.clear("custom");
        for (int i = 0; i < 9; i++) b.commit(b.request("custom", "q" + i), repeat(30000), "");
        check(b.request("custom", "next").messages.length() == 3, "Character bound not applied");
        check(b.snapshot().getJSONArray("chat").length() == 7, "Stored history too large");
    }

    private static void recovery() throws Exception {
        Vault disk = new Vault();
        ChatBook b = new ChatBook(disk, catalog);
        b.configure(config("deepseek","model","key-one",""));
        ChatBook.Request first=b.request("deepseek","original");
        b.commit(first,"answer","");
        rejected(() -> b.configure(config("deepseek","model","key-two","")));
        b.configure(config("deepseek","model","key-two","").put("reset",true));
        rejected(() -> b.commit(first,"late",""));
        check(b.request("deepseek","next").messages.length()==1,"Old key's chat exposed");
        disk.records.put("profile_qwen","corrupt");
        ChatBook loaded = new ChatBook(disk,catalog);
        check(loaded.snapshot().getString("active").equals("deepseek"),"Unreadable sibling blocked valid service");
        check(loaded.snapshot().getJSONArray("list").getJSONObject(1).getBoolean("unavailable"),"Missing recovery status");
        rejected(() -> loaded.configure(config("qwen","qwen-plus","test-key","")));
        check(disk.records.get("profile_qwen").equals("corrupt"),"Corrupt file overwritten without confirmation");
        loaded.forget("qwen");
        loaded.configure(config("qwen","qwen-plus","test-key",""));
        check(loaded.request("qwen","new").messages.length()==1,"Recreate failed");
    }

    public static void main(String[] args) throws Exception {
        catalog = new JSONArray(new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.UTF_8));
        allProviders();
        customService();
        boundsAndFailures();
        recovery();
        System.out.println("ChatBook passed " + assertions + " assertions across " + catalog.length() + " providers.");
    }
}
