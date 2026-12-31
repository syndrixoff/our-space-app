package app.pocketcalc.pet

import app.pocketcalc.together.Insights
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/*
 * Audit harness, not part of the app: runs the production chat-tone code over the fictional scenarios in
 * reports/mochi-v2.3-audit/data and writes what each stage decided. Runs only with MOCHI_AUDIT_DIR set.
 *   A = ChatMood.of (keyword rules, Insights.feelings)
 *   B = LocalTone.predict on the last four turns, no gate (the classifier alone)
 *   C = LocalTone.analyze -> ChatReaction.of -> ChatWatch.next, as PetScreen calls them
 */
class MochiAuditEval {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val model by lazy {
        val candidate = System.getenv("MOCHI_EVAL_ONLY_MODEL")
        if (candidate == null) LocalTone.load { File("src/main/assets", LocalTone.ASSET).inputStream() }
        else LocalTone.read(File(candidate).inputStream())
    }

    private fun at(hour: Int, minute: Int = 0) = LocalDate.of(2026, 12, 28).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun scenarios() {
        val dir = System.getenv("MOCHI_AUDIT_DIR")?.let(::File)
        assumeTrue("set MOCHI_AUDIT_DIR to run", dir != null)
        val out = StringBuilder()
        File(dir, "data/scenarios.jsonl").forEachLine { line ->
            val s = JSONObject(line)
            val hour = s.getInt("hour")
            val now = at(hour, 30)
            val turns = s.getJSONArray("turns").let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map { t -> ToneTurn(t.getBoolean("me"), now - t.getLong("min_ago") * 60_000, t.getString("text")) }
            }
            val recent = turns.filter { it.at in (now - ChatMood.WINDOW_MS)..now && it.text.isNotBlank() }
            val rule = ChatMood.of(recent.map { Felt.of(it.mine, it.at, it.text) }, now)
            val last = recent.takeLast(4)
            val raw = if (last.isEmpty()) null else model.predict(last.joinToString(" ") {
                (if (it.mine == last.first().mine) "a" else "b") + ": " + java.text.Normalizer.normalize(it.text.trim(), java.text.Normalizer.Form.NFC)
            })
            val notices = s.getBoolean("notices")
            val sos = s.getBoolean("sos")
            val tone = if (!notices || sos) Tone(null, null) else LocalTone.analyze(turns, now) { model }
            val reaction = ChatReaction.of(if (notices) tone.mood else null, sos, s.getInt("energy"), hour)
            val cue = ChatWatch().next(tone.eventMood, now)
            val feelings = JSONArray(recent.map { t -> JSONArray(Insights.feelings(t.text).flatMap { (f, n) -> List(n) { f.id } }) })
            out.append(JSONObject()
                .put("id", s.getString("id"))
                .put("A", rule ?: "neutral")
                .put("B", raw?.first ?: "neutral").put("B_p", raw?.second ?: 0.0).put("B_window", last.size)
                .put("C", tone.mood ?: "neutral").put("C_event_mood", tone.eventMood ?: JSONObject.NULL)
                .put("C_source", when {
                    !notices -> "off"
                    sos -> "sos"
                    tone.mood == null -> "none"
                    rule != null || recent.takeLast(4).any { Felt.of(it.mine, it.at, it.text).directed } -> "rule"
                    else -> "model"
                })
                .put("reaction", reaction.name).put("cue", cue?.id ?: JSONObject.NULL)
                .put("feelings", feelings).toString()).append('\n')
        }
        File(dir, "data/predictions.jsonl").writeText(out.toString())
    }

    /** How long the classifier takes to load and to score a window, on this JVM (a PC, not a phone). */
    @Test
    fun timing() {
        val dir = System.getenv("MOCHI_AUDIT_DIR")?.let(::File)
        assumeTrue("set MOCHI_AUDIT_DIR to run", dir != null)
        val rt = Runtime.getRuntime()
        System.gc()
        val before = rt.totalMemory() - rt.freeMemory()
        val loads = (0 until 5).map {
            val t = System.nanoTime()
            File("src/main/assets", LocalTone.ASSET).inputStream().use { LocalTone.read(it) }
            (System.nanoTime() - t) / 1e6
        }
        val held = File("src/main/assets", LocalTone.ASSET).inputStream().use { LocalTone.read(it) }
        System.gc()
        val after = rt.totalMemory() - rt.freeMemory()
        val windows = File(dir, "data/scenarios.jsonl").readLines().take(500).map { line ->
            JSONObject(line).getJSONArray("turns").let { a -> (0 until a.length()).joinToString(" ") { "a: " + a.getJSONObject(it).getString("text") } }
        }
        repeat(2) { windows.forEach { held.predict(it) } }
        val t = System.nanoTime()
        repeat(4) { windows.forEach { held.predict(it) } }
        val perWindow = (System.nanoTime() - t) / 1e6 / (4 * windows.size)
        File(dir, "data/classifier_timing.json").writeText(JSONObject().put("load_ms", JSONArray(loads)).put("retained_heap_mb_approx", (after - before) / 1e6)
            .put("predict_ms_per_window", perWindow).put("windows", windows.size).put("note", "PC JVM, not a phone").toString(1))
    }

    /** The screen re-reads the chat every 30 s (and on every event); this replays that clock over each timeline. */
    @Test
    fun timelines() {
        val dir = System.getenv("MOCHI_AUDIT_DIR")?.let(::File)
        assumeTrue("set MOCHI_AUDIT_DIR to run", dir != null)
        val out = StringBuilder()
        File(dir, "data/timelines.jsonl").forEachLine { line ->
            val t = JSONObject(line)
            val start = at(14)
            val all = t.getJSONArray("turns").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                .map { ToneTurn(it.getString("spk") == "a", start + (it.getDouble("at_min") * 60_000).toLong(), it.getString("text")) }
            val checkpoints = t.getJSONArray("checkpoints").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            val end = start + (checkpoints.maxOf { it.getDouble("at_min") } * 60_000).toLong()
            val watch = ChatWatch()
            val events = JSONArray()
            val states = JSONArray()
            var lastReaction: ChatReaction? = null
            var flips = 0
            var now = start
            while (now <= end) {
                val seen = all.filter { it.at <= now }
                val tone = LocalTone.analyze(seen, now) { model }
                val cue = watch.next(tone.eventMood, now)
                if (cue != null) events.put(JSONObject().put("at_min", (now - start) / 60_000.0).put("cue", cue.id))
                val reaction = ChatReaction.of(tone.mood, false, 70, 14)
                if (lastReaction != null && reaction != lastReaction) flips++
                lastReaction = reaction
                states.put(JSONObject().put("at_min", (now - start) / 60_000.0).put("mood", tone.mood ?: "neutral")
                    .put("event_mood", tone.eventMood ?: JSONObject.NULL).put("reaction", reaction.name))
                now += 30_000
            }
            out.append(JSONObject().put("id", t.getString("id")).put("events", events).put("states", states).put("flips", flips).toString()).append('\n')
        }
        File(dir, "data/timeline_results.jsonl").writeText(out.toString())
    }
}
