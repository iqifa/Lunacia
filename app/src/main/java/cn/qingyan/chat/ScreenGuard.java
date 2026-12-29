package cn.qingyan.chat;

import java.util.Locale;

/** Loop and time bounds for personal screen tasks. No privacy or content censorship. */
final class ScreenGuard {
    static final int MAX_ROUNDS = 24;
    static final long DURATION_MS = 300_000;

    static boolean allowedPackage(String name) {
        if (name == null || !name.contains(".")) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return !lower.equals("cn.qingyan.chat") && !lower.startsWith("cn.qingyan.chat.");
    }

    private final long start;
    private final boolean actions;
    private int rounds, repeats;
    private boolean pending, finished;
    private String last;

    ScreenGuard(long start, boolean actions) {
        this.start = start;
        this.actions = actions;
    }

    boolean expired(long now) { return now < start || now - start >= DURATION_MS; }

    boolean beginRound(long now) {
        if (pending || finished || expired(now) || rounds >= (actions ? MAX_ROUNDS : 1)) return false;
        pending = true;
        ++rounds;
        return true;
    }

    void retryRound() {
        if (pending && rounds > 0) {
            pending = false;
            --rounds;
        }
    }

    int round() { return rounds; }

    boolean allowStep(String action, String frame, long now) {
        if (!pending || expired(now)) return false;
        pending = false;
        finished = true;
        if ("done".equals(action) || "manual".equals(action)) return true;
        if (!actions || rounds >= MAX_ROUNDS || !("wait".equals(action) || "click".equals(action)
                || "tap".equals(action) || "input".equals(action) || "back".equals(action)
                || "home".equals(action) || "open_app".equals(action)
                || "scroll_forward".equals(action) || "scroll_backward".equals(action))) return false;
        String attempt = action + ":" + frame;
        repeats = attempt.equals(last) ? repeats + 1 : 0;
        last = attempt;
        finished = repeats >= ("wait".equals(action) ? 4 : 3);
        return !finished;
    }
}
