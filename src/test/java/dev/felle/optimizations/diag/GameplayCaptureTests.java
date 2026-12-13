package dev.felle.optimizations.diag;

import static dev.felle.optimizations.TestSupport.check;
import static dev.felle.optimizations.TestSupport.near;

import dev.felle.optimizations.TestSupport;
import java.util.Locale;

public final class GameplayCaptureTests {
    private static final long MS = 1_000_000L, SECOND = 1_000_000_000L;

    public static void main(String[] args) {
        TestSupport t = new TestSupport("GameplayCapture");
        t.test("FPS lows use the worst complete intervals, with no outlier removal", () -> {
            GameplayCapture c = new GameplayCapture(0, 60);
            long now = 0;
            for (int i = 0; i < 999; i++) { now += MS; c.frame(now, MS, false, false, false); }
            now += 200 * MS;
            c.frame(now, 200 * MS, false, false, false);
            c.close(now);
            var s = c.result().frames();
            check(s.count() == 1000, "all intervals retained");
            near(s.meanMs(), 1.199, 1e-9, "mean includes the stall");
            near(s.onePercentLowFps(), 10000.0 / 209.0, 1e-9, "worst ten intervals");
            near(s.pointOnePercentLowFps(), 5, 1e-9, "worst single interval");
            near(s.p99Ms(), 1, 1e-9, "nearest-rank p99");
            near(s.maxMs(), 200, 1e-9, "worst frame");
            check(s.over50Ms() == 1 && s.over100Ms() == 1, "stall counts");
        });
        t.test("partial first frames and ticks are excluded", () -> {
            GameplayCapture c = new GameplayCapture(SECOND, 5);
            c.frame(SECOND + MS, 2 * MS, false, false, false);
            c.tick(GameplayCapture.Metric.CLIENT_TICK, SECOND + MS, 2 * MS);
            c.frame(SECOND + 3 * MS, 2 * MS, false, false, false);
            c.close(SECOND + 4 * MS);
            var s = c.result();
            check(s.frames().count() == 1 && s.clientTicks().count() == 0, "only complete intervals are measured");
        });
        t.test("deadline keeps a stalled final frame and extends the last CSV bucket", () -> {
            GameplayCapture c = new GameplayCapture(0, 5);
            check(!c.due(5 * SECOND - 1), "not complete early");
            c.frame(7 * SECOND, 4 * SECOND, false, false, false);
            check(c.due(7 * SECOND), "complete after the stalled frame");
            c.close(7 * SECOND);
            var s = c.result();
            near(s.seconds(), 7, 0, "actual wall time");
            near(s.frames().maxMs(), 4000, 0, "stall was not clipped at the deadline");
            near(s.buckets()[4].duration(), 3, 0, "last bucket extends to actual completion");
        });
        t.test("client tick work, server tick work and observed rates stay separate", () -> {
            GameplayCapture c = new GameplayCapture(0, 5);
            for (int i = 1; i <= 100; i++) {
                c.tick(GameplayCapture.Metric.CLIENT_TICK, i * 50 * MS, 2 * MS);
                c.tick(GameplayCapture.Metric.SERVER_TICK, i * 50 * MS, 7 * MS);
            }
            c.close(5 * SECOND);
            var s = c.result();
            near(s.rate(s.clientTicks()), 20, 0, "observed client tick rate");
            near(s.clientTicks().meanMs(), 2, 0, "client work excludes the 50 ms tick spacing");
            near(s.serverTicks().meanMs(), 7, 0, "server work is independent");
        });
        t.test("pause/menu/focus tags keep their frames and may overlap", () -> {
            GameplayCapture c = new GameplayCapture(0, 5);
            c.frame(20 * MS, 20 * MS, true, true, true);
            c.frame(40 * MS, 20 * MS, false, true, false);
            c.close(40 * MS);
            var s = c.result();
            check(s.frames().count() == 2, "tagged frames retained");
            near(s.pausedSeconds(), .02, 1e-9, "paused time");
            near(s.menuSeconds(), .04, 1e-9, "menu time");
            near(s.unfocusedSeconds(), .02, 1e-9, "focus time");
        });
        t.test("CSV has consistent columns, independent of locale, and no invented server samples", () -> {
            Locale original = Locale.getDefault();
            try {
                Locale.setDefault(Locale.GERMANY);
                GameplayCapture c = new GameplayCapture(0, 5);
                c.frame(10 * MS, 10 * MS, false, false, false);
                c.context(10 * MS, 128 * 1048576L);
                c.chunk(20 * MS, true);
                c.chunk(30 * MS, false);
                c.close(SECOND);
                var s = c.result();
                String[] row = s.csv(false).lines().skip(1).findFirst().orElseThrow().split(",", -1);
                check(row.length == 20, "20 consistent columns: " + row.length);
                check(row[9].isEmpty() && row[10].isEmpty() && row[11].isEmpty(), "remote server columns are empty");
                check(row[12].equals("128.000"), "decimal point stays locale neutral");
                check(s.loadedChunks() == 1 && s.unloadedChunks() == 1, "chunk events captured");
                check(s.peakHeap() == 128 * 1048576L, "sampled heap peak");
            } finally { Locale.setDefault(original); }
        });
        t.test("late callbacks after close cannot contaminate a finished report", () -> {
            GameplayCapture c = new GameplayCapture(0, 5);
            c.frame(MS, MS, false, false, false);
            c.close(SECOND);
            c.frame(2 * SECOND, SECOND, false, false, false);
            c.tick(GameplayCapture.Metric.SERVER_TICK, 2 * SECOND, MS);
            c.chunk(2 * SECOND, true);
            check(c.result().frames().count() == 1, "late frame ignored");
            check(c.result().serverTicks().count() == 0 && c.result().loadedChunks() == 0, "late server/chunk events ignored");
        });
        t.test("client and integrated server may sample concurrently", () -> {
            GameplayCapture c = new GameplayCapture(0, 5);
            Thread server = new Thread(() -> { for (int i = 1; i <= 2000; i++) c.tick(GameplayCapture.Metric.SERVER_TICK, i * MS, MS); });
            server.start();
            for (int i = 1; i <= 2000; i++) c.frame(i * MS, MS, false, false, false);
            server.join();
            c.close(2 * SECOND);
            var s = c.result();
            check(s.frames().count() == 2000 && s.serverTicks().count() == 2000, "both streams retained without races");
        });
        t.test("empty and tiny runs produce finite summaries", () -> {
            GameplayCapture c = new GameplayCapture(0, 5);
            c.close(0);
            var s = c.result();
            check(s.frames().fps() == 0 && s.rate(s.serverTicks()) == 0, "no divisions by zero");
            check(s.csv(true).lines().count() == 1, "empty CSV is header only");
        });
        t.test("foreground timing excludes menus and the first interval on resume", () -> {
            GameplayCapture c = new GameplayCapture(0, 5);
            c.frame(10, 10, false, false, false);
            c.frame(20, 10, false, true, true);
            c.frame(170_000_020, 170_000_000, false, false, false);
            c.frame(180_000_020, 10_000_000, false, false, false);
            c.close(180_000_020);
            var result = c.result();
            check(result.frames().over100Ms() == 1, "all-frame stall retained");
            check(result.foregroundFrames().count() == 2, "two foreground intervals");
            var out = new java.io.StringWriter();
            c.writeFrames(out);
            check(out.toString().contains("20,10,0,1,1"), "raw timeline retained the flags");
        });
        t.finish();
    }
}
