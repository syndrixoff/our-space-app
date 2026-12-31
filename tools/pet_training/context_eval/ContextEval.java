import app.pocketcalc.pet.ChatMood;
import app.pocketcalc.pet.Felt;
import java.nio.file.*;
import java.util.*;

/** Offline diagnostic against compiled app classes. Only synthetic case IDs appear in output. */
class ContextEval {
    public static void main(String[] args) throws Exception {
        var seen = new HashSet<String>();
        var labels = Set.of("neutral", "cheerful", "loving", "low", "tense");
        var byLanguage = new TreeMap<String, int[]>();
        int matches = 0, flagged = 0, falseFlags = 0, missed = 0;
        for (String line : Files.readAllLines(Path.of(args[0]))) {
            var f = line.split("[|]", -1);
            if (f.length != 6 || !seen.add(f[0]) || !labels.contains(f[1])
                    || Arrays.stream(f).anyMatch(String::isBlank)) throw new IllegalArgumentException(f[0]);
            var messages = new ArrayList<Felt>();
            for (int i = 2; i < 6; i++) messages.add(Felt.Companion.of(i % 2 == 0, i * 1000L, f[i]));
            String actual = Objects.requireNonNullElse(ChatMood.INSTANCE.of(messages, 6000L), "neutral");
            var counts = byLanguage.computeIfAbsent(f[0].split("[.]")[0], k -> new int[2]);
            counts[1]++;
            if (actual.equals("tense")) flagged++;
            if (actual.equals(f[1])) {
                counts[0]++;
                matches++;
            } else {
                if (actual.equals("tense")) falseFlags++;
                if (f[1].equals("tense")) missed++;
                System.out.printf("%s expected=%s got=%s%n", f[0], f[1], actual);
            }
        }
        if (seen.isEmpty()) throw new IllegalArgumentException("Empty evaluation");
        byLanguage.forEach((lang, n) -> System.out.printf("%s %d/%d%n", lang, n[0], n[1]));
        System.out.printf("Matched %d/%d. Tension flags %d, false flags %d, missed %d.%n",
                matches, seen.size(), flagged, falseFlags, missed);
    }
}
