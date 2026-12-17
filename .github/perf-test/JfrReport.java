import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * CI-only (the performance test): reads a Java Flight Recording of the test server and prints, as Markdown, where
 * the CPU went - for the whole run and for each phase the test harness logged (a file of "name start-ms end-ms"
 * lines): the server's main thread and the other threads (chunk generation) apart, by the method on top of the stack
 * (self) and by the plugins' and the world generator's methods anywhere on the stack (inclusive).
 *
 * Usage: java JfrReport.java <recording.jfr> <phases.txt> [phase-name-regex]
 */
public final class JfrReport {

    record Sample(long ms, boolean main, String thread, List<String> frames) {
    }

    /** what the inclusive column counts: the plugins and the world generation (the thread pools around them not) */
    private static final Pattern INTERESTING = Pattern.compile(
            "^(cz\\.realmshift|cz\\.ai|net\\.minecraft\\.world\\.level\\.levelgen|net\\.minecraft\\.world\\.level\\.chunk\\.status"
                    + "|net\\.minecraft\\.world\\.level\\.lighting|net\\.minecraft\\.world\\.level\\.biome"
                    + "|net\\.minecraft\\.world\\.level\\.chunk\\.(Proto|Level)Chunk|net\\.minecraft\\.server\\.level\\.WorldGenRegion"
                    + "|org\\.bukkit\\.craftbukkit|ca\\.spottedleaf\\.moonrise\\.patches\\.(starlight|chunk_gen)).*");

    public static void main(String[] args) throws Exception {
        List<Sample> samples = new ArrayList<>();
        Map<String, Integer> threads = new HashMap<>();
        // the main thread waiting (parked, on a lock): total ms and count by where (the stack, plugin frames first)
        Map<String, long[]> blocked = new HashMap<>();
        for (RecordedEvent e : RecordingFile.readAllEvents(Path.of(args[0]))) {
            String type = e.getEventType().getName();
            if (type.equals("jdk.ThreadPark") || type.equals("jdk.JavaMonitorEnter") || type.equals("jdk.JavaMonitorWait")) {
                RecordedThread t = e.getThread("eventThread");
                long ms = e.getDuration().toMillis();
                if (t != null && "Server thread".equals(t.getJavaName()) && ms >= 100 && e.getStackTrace() != null) {
                    StringBuilder where = new StringBuilder();
                    int n = 0;
                    for (RecordedFrame f : e.getStackTrace().getFrames()) {
                        if (f.isJavaFrame() && f.getMethod() != null && n < 40) {
                            String m = f.getMethod().getType().getName() + "." + f.getMethod().getName();
                            if (!m.startsWith("java.") && !m.startsWith("jdk.")) {
                                where.append("\n    ").append(m).append(':').append(f.getLineNumber());
                                n++;
                            }
                        }
                    }
                    long[] v = blocked.computeIfAbsent(type + where, k -> new long[2]);
                    v[0] += ms;
                    v[1]++;
                }
                continue;
            }
            if (!type.equals("jdk.ExecutionSample")) {
                continue;
            }
            RecordedStackTrace st = e.getStackTrace();
            RecordedThread t = e.getThread("sampledThread");
            if (st == null || t == null) {
                continue;
            }
            String name = t.getJavaName() == null ? "?" : t.getJavaName();
            List<String> frames = new ArrayList<>();
            for (RecordedFrame f : st.getFrames()) {
                if (f.isJavaFrame() && f.getMethod() != null) {
                    frames.add(f.getMethod().getType().getName() + "." + f.getMethod().getName());
                }
            }
            if (frames.isEmpty()) {
                continue;
            }
            threads.merge(name.replaceAll("[0-9]+", "#"), 1, Integer::sum);
            samples.add(new Sample(e.getStartTime().toEpochMilli(), name.equals("Server thread"), name, frames));
        }
        Map<String, long[]> phases = new LinkedHashMap<>();
        phases.put("whole run", new long[]{Long.MIN_VALUE, Long.MAX_VALUE});
        Pattern only = Pattern.compile(args.length > 2 ? args[2] : ".*");
        for (String line : Files.readAllLines(Path.of(args[1]))) {
            String[] p = line.trim().split("\\s+");
            if (p.length == 3 && only.matcher(p[0]).matches()) {
                phases.put(p[0], new long[]{Long.parseLong(p[1]), Long.parseLong(p[2])});
            }
        }
        PrintStream out = System.out;
        out.println("Samples by thread (all of the run): " + top(threads, 8));
        out.println();
        out.println("Main thread blocked (parked or waiting for a lock 100 ms or longer), by where - the 6 longest in total:");
        out.println();
        out.println("```");
        blocked.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue()[0], x.getValue()[0])).limit(6).forEach(en ->
                out.println(en.getValue()[0] + " ms in " + en.getValue()[1] + " waits: " + en.getKey() + "\n"));
        out.println("```");
        out.println();
        for (Map.Entry<String, long[]> ph : phases.entrySet()) {
            long a = ph.getValue()[0], b = ph.getValue()[1];
            List<Sample> in = samples.stream().filter(s -> s.ms >= a && s.ms <= b).toList();
            out.println("#### " + ph.getKey() + " (" + in.size() + " samples)");
            for (boolean main : new boolean[]{true, false}) {
                List<Sample> group = in.stream().filter(s -> s.main == main).toList();
                if (group.isEmpty()) {
                    continue;
                }
                Map<String, Integer> self = new HashMap<>(), incl = new HashMap<>();
                for (Sample s : group) {
                    self.merge(s.frames.getFirst(), 1, Integer::sum);
                    Set<String> seen = new HashSet<>();
                    for (String f : s.frames) {
                        if (INTERESTING.matcher(f).matches() && seen.add(f)) {
                            incl.merge(f, 1, Integer::sum);
                        }
                    }
                }
                out.println();
                out.println("**" + (main ? "main thread" : "other threads") + "**, " + group.size() + " samples");
                out.println();
                // who calls the hottest method: the first frames below it outside its own class's package
                String hottest = sorted(self).getFirst().getKey();
                String pkg = hottest.substring(0, hottest.lastIndexOf('.', hottest.lastIndexOf('.') - 1) + 1);
                Map<String, Integer> callers = new HashMap<>();
                for (Sample s : group) {
                    if (s.frames.getFirst().equals(hottest)) {
                        List<String> below = s.frames.stream().filter(f -> !f.startsWith(pkg)).limit(3).toList();
                        callers.merge(String.join(" <- ", below), 1, Integer::sum);
                    }
                }
                out.println("Callers of `" + hottest + "`: " + String.join("; ", sorted(callers).stream().limit(5)
                        .map(e -> e.getKey().replace("net.minecraft.world.level.levelgen.", "") + " (" + e.getValue() + ")").toList()));
                out.println();
                out.println("| self (top of stack) | % | inclusive (plugins, world generation) | % |");
                out.println("|---|---:|---|---:|");
                List<Map.Entry<String, Integer>> s1 = sorted(self), s2 = sorted(incl);
                int rows = ph.getKey().equals("whole run") ? 40 : 20;
                for (int i = 0; i < rows && (i < s1.size() || i < s2.size()); i++) {
                    out.println("| " + cell(s1, i, group.size()) + " | " + cell(s2, i, group.size()) + " |");
                }
            }
            out.println();
        }
    }

    private static List<Map.Entry<String, Integer>> sorted(Map<String, Integer> m) {
        return m.entrySet().stream().sorted((x, y) -> y.getValue() - x.getValue()).toList();
    }

    private static String cell(List<Map.Entry<String, Integer>> l, int i, int total) {
        if (i >= l.size()) {
            return " | ";
        }
        String name = l.get(i).getKey().replace("net.minecraft.world.level.levelgen.", "levelgen.")
                .replace("net.minecraft.", "mc.").replace("|", "\\|");
        return "`" + name + "` | " + String.format(java.util.Locale.ROOT, "%.1f", 100.0 * l.get(i).getValue() / total);
    }

    private static String top(Map<String, Integer> m, int n) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : sorted(m).subList(0, Math.min(n, m.size()))) {
            sb.append(sb.isEmpty() ? "" : ", ").append(e.getKey()).append(' ').append(e.getValue());
        }
        return sb.toString();
    }
}
