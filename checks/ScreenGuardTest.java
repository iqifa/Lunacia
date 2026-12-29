package cn.qingyan.chat;

/** Pure JVM checks for ScreenGuard bounds and loop protection. */
public final class ScreenGuardTest {
    private static final long START = 4_000_000_000L;
    private static int checks;

    private static void expect(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static void timeLimit() {
        ScreenGuard guard = new ScreenGuard(START,true);
        long end = START + ScreenGuard.DURATION_MS;
        expect(guard.expired(START-1) && !guard.beginRound(START-1),"clock rollback");
        expect(!guard.expired(START) && !guard.expired(end-1),"valid time range");
        expect(guard.round() == 0 && !guard.allowStep("done","page",START),"no frame yet");
        expect(guard.beginRound(end-1),"last valid millisecond");
        expect(!guard.allowStep("click","page",end),"late response");
        expect(guard.expired(end) && guard.expired(Long.MAX_VALUE),"deadline");
    }

    private static void modes() {
        String[] all = {"wait","click","tap","input","back","home","open_app","scroll_forward","scroll_backward","done","manual"};
        for (String action : all) {
            ScreenGuard read = new ScreenGuard(START,false);
            expect(read.beginRound(START),"observe once");
            boolean answer = "done".equals(action) || "manual".equals(action);
            expect(read.allowStep(action,"one",START+1)==answer,"observe " + action);
            expect(!read.beginRound(START+2) && read.round()==1,"no second observation");
            ScreenGuard run = new ScreenGuard(START,true);
            expect(run.beginRound(START) && run.allowStep(action,"one",START+1),"task " + action);
        }
        for (String action : new String[]{null,"","CLICK","unknown","swipe"}) {
            ScreenGuard run = new ScreenGuard(START,true);
            run.beginRound(START);
            expect(!run.allowStep(action,"one",START+1),"unknown " + action);
            expect(!run.beginRound(START+2),"unknown step ends task");
        }
    }

    private static void roundLimit() {
        ScreenGuard run = new ScreenGuard(START,true);
        for (int i=1; i<=ScreenGuard.MAX_ROUNDS; ++i) {
            expect(run.beginRound(START+i) && run.round()==i,"frame " + i);
            boolean ok = i < ScreenGuard.MAX_ROUNDS;
            expect(run.allowStep("click","frame"+i,START+i)==ok,"round " + i);
        }
        expect(!run.beginRound(START+100),"max rounds reached");
    }

    private static void repetitions() {
        for (String action : new String[]{"click","tap","input","scroll_forward","wait"}) {
            ScreenGuard guard = new ScreenGuard(START,true);
            int limit = "wait".equals(action) ? 4 : 3;
            for (int i=0; i<=limit; ++i) {
                expect(guard.beginRound(START+i) && guard.allowStep(action,"same",START+i)==(i<limit),
                        "repeat " + action + " " + i);
            }
            expect(!guard.beginRound(START+20),"repetition ends task");
        }
    }

    private static void packages() {
        expect(!ScreenGuard.allowedPackage(null),"null pkg");
        expect(!ScreenGuard.allowedPackage(""),"empty pkg");
        expect(!ScreenGuard.allowedPackage("cn.qingyan.chat"),"self pkg blocked");
        expect(!ScreenGuard.allowedPackage("cn.qingyan.chat.preview"),"self preview blocked");
        for (String name : new String[]{"com.tencent.mm","tv.danmaku.bili","com.coloros.weather2",
                "com.hupu.shihuo","com.android.settings","com.eg.android.AlipayGphone"})
            expect(ScreenGuard.allowedPackage(name),"allowed personal app " + name);
    }

    public static void main(String[] args) {
        timeLimit();
        modes();
        roundLimit();
        repetitions();
        packages();
        System.out.println("PASS: " + checks + " offline screen guard checks");
    }
}
