package app.pocketcalc.pet

import app.pocketcalc.pet3d.MochiActor
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/*
 * Audit harness, not part of the app. Runs only with MOCHI_AUDIT_DIR set.
 * The decision layer below restates PetScreen's glue (react(), float(), hearts(), idle choice) because that code lives
 * inside a Composable; everything it calls is the production code. It is a simulation of the animation logic, not a
 * check of pixels on a screen.
 */
class MochiAnimationAudit {
    private val cues = PetCue.entries
    private val chats = listOf<String?>(null, "tense", "low", "loving", "cheerful", "pause")
    private val celebratory = setOf(Anim.DANCE, Anim.SPIN, Anim.JUMP, Anim.BOUNCE)
    private val warm = setOf(Anim.HEART_EYES, Anim.BLUSH)
    private val clips3d = mapOf(Anim.JUMP to "Jump", Anim.WAVE to "Wave", Anim.EAT to "Eat", Anim.SLEEP to "Sleep", Anim.DANCE to "Dance")

    private fun byFor(cue: PetCue, pick: Int): By = when (cue) {
        PetCue.FED, PetCue.PLAYED, PetCue.HUGGED, PetCue.PETTED -> if (pick % 2 == 0) By.YOU else By.PARTNER
        PetCue.OPENED_APP, PetCue.POKED, PetCue.TICKLED, PetCue.LONG_ABSENCE, PetCue.SOS_SENT -> By.YOU
        PetCue.MESSAGE_RECEIVED, PetCue.PARTNER_CAME_ONLINE, PetCue.SOS_RECEIVED -> By.PARTNER
        PetCue.GOODNIGHT, PetCue.GOOD_MORNING -> if (pick % 2 == 0) By.YOU else By.PARTNER
        else -> By.NONE
    }

    /** One moment as PetScreen plays it: the cue's built-in move first, through react(). */
    private class Outcome(
        val petMood: Mood, val reaction: ChatReaction, val face: BunnyFace, val request: Anim, val played: Anim?,
        val render: String, val hearts: Boolean, val zzz: Boolean, val stars: Boolean, val idle: Idle?, val rareAllowed: Boolean,
        val line: PetLine, val spoken: Boolean,
    )

    private fun decide(
        cue: PetCue, by: By, hour: Int, hunger: Int, energy: Int, happiness: Int, bond: Int, species: Species, stage: Stage,
        sos: Boolean, notices: Boolean, chat: String?, still: Boolean, mode3d: Boolean, seed: Int,
    ): Outcome {
        val state = PetState("Mochi", species, 0L, hunger, happiness, energy, bond, 10, 3, true, true, xp = PetLogic.xpForLevel(stage.fromLevel))
        val petMood = state.mood(hour)
        // PetScreen.reaction(): the chat word only while noticing it and not after an SOS (chatMood() returns null then).
        val atmosphere = if (notices && !sos) chat else null
        val reaction = ChatReaction.of(if (notices) atmosphere else null, sos, energy, hour)
        val line = RuleBrain(Random(seed)).react(state, cue, by, hour, emptyList())
        val request = line.anim
        // react(): resolve, SOS gate, 3D clip or 2D move, quiet face, hearts / Zzz.
        val anim = reaction.resolve(request)
        // PetScreen.speak checks the chat cue before immediate animation or voice.
        val eligible = ChatWatch.fits(cue, atmosphere)
        val blocked = !eligible || (reaction == ChatReaction.SOS && !SosCalm.allows(request))
        val spoken = eligible && reaction.allowsWords(cue)
        val played = if (blocked) null else anim
        val is3d = mode3d && species == Species.BUNNY
        val render = when {
            played == null -> "none"
            still -> "face_only:" + (BunnyActs.face(Move.of(played))?.name ?: "own")
            is3d && played in clips3d -> "3d_clip:" + clips3d.getValue(played)
            is3d -> "3d_live_move:" + played.id
            else -> "2d_move:" + played.id
        }
        val shown = reaction.mood ?: petMood
        val face = when {
            played != null && reaction.quiet && (played == Anim.LOOK_AROUND || played == Anim.NUZZLE) -> BunnyFace.of(reaction.mood ?: Mood.CALM)
            played != null && !still && BunnyActs.face(Move.of(played)) != null -> BunnyActs.face(Move.of(played))!!
            else -> BunnyFace.of(shown)
        }
        val quiet = reaction.quiet
        val hearts = played != null && played in setOf(Anim.NUZZLE, Anim.HEART_EYES, Anim.BLUSH) && !still && !quiet
        val zzz = played != null && played in setOf(Anim.YAWN, Anim.SLEEP) && !still && !sos && !(quiet && false)
        // LEVEL_UP floats stars through float(), which is closed while quiet or after an SOS.
        val stars = cue == PetCue.LEVEL_UP && !still && !sos && !quiet
        val idle = if (quiet || still) null else PetWhims(Random(seed)).idle(hour, energy, reaction.mood ?: petMood)
        return Outcome(petMood, reaction, face, request, played, render, hearts, zzz, stars, idle, !quiet && !still, line, spoken)
    }

    private fun violations(o: Outcome, cue: PetCue, hour: Int, energy: Int, sos: Boolean, notices: Boolean, chat: String?, still: Boolean): List<String> {
        val v = ArrayList<String>()
        val p = o.played
        if (o.reaction == ChatReaction.TENSE && p in celebratory) v += "celebration_during_tension"
        if (o.reaction == ChatReaction.TENSE && (o.hearts || p in warm)) v += "hearts_during_tension"
        if (sos && (o.hearts || p in warm || o.stars)) v += "hearts_during_emergency"
        if (sos && p != null && p != Anim.LOOK_AROUND) v += "sos_non_calm_move"
        if (o.reaction == ChatReaction.LOW && (p in celebratory || o.stars)) v += "celebration_during_low"
        if (energy <= 20 && p in celebratory) v += "jumping_when_exhausted"
        if (energy <= 20 && o.idle == Idle.HOP_ABOUT) v += "hop_idle_when_exhausted"
        if ((hour in 7..20) && energy >= 40 && (p == Anim.SLEEP) && cue != PetCue.GOODNIGHT && cue != PetCue.SLEEPY) v += "sleeping_in_daytime"
        if ((hour in 7..20) && energy >= 40 && o.face == BunnyFace.SLEEPY && cue != PetCue.GOODNIGHT && cue != PetCue.SLEEPY && p != Anim.YAWN) v += "sleepy_face_in_daytime"
        if (o.reaction == ChatReaction.TENSE && o.face in setOf(BunnyFace.EXCITED, BunnyFace.LOVING, BunnyFace.PLAYFUL)) v += "happy_face_during_tension"
        if (sos && o.face in setOf(BunnyFace.EXCITED, BunnyFace.LOVING, BunnyFace.PLAYFUL, BunnyFace.HAPPY)) v += "happy_face_during_emergency"
        if (!notices && o.reaction in setOf(ChatReaction.TENSE, ChatReaction.LOW, ChatReaction.LOVING, ChatReaction.JOY, ChatReaction.PAUSE)) v += "chat_reaction_while_off"
        if (o.reaction == ChatReaction.PAUSE) {
            if (p in celebratory || p in warm || o.hearts || o.stars || o.idle != null || o.rareAllowed) v += "play_during_pause"
            if (o.spoken && cue != PetCue.SOS_RECEIVED && cue != PetCue.SOS_SENT) v += "speech_during_pause"
        }
        if (still && o.render.startsWith("2d_move") || still && o.render.startsWith("3d")) v += "motion_while_reduced"
        if (cue == PetCue.MADE_UP && o.reaction == ChatReaction.TENSE && (p != null || o.spoken)) v += "made_up_while_tense"
        // PetScreen.speak: during the SOS calm, SosCalm.mutes(cue) keeps every non-SOS event wordless (MOCHI_AUDIT_PRE_FIX restates the old screen).
        val spoken = o.spoken || System.getenv("MOCHI_AUDIT_PRE_FIX") != null
        if (sos && spoken && cue != PetCue.SOS_RECEIVED && cue != PetCue.SOS_SENT && o.line.say.contains("!")) v += "exclaiming_line_during_emergency"
        return v
    }

    @Test
    fun decisions() {
        val dir = System.getenv("MOCHI_AUDIT_DIR")?.let(::File)
        assumeTrue("set MOCHI_AUDIT_DIR to run", dir != null)
        // 1) Exhaustive sweep of the decision layer over bounded values.
        val counts = HashMap<String, Int>()
        val examples = HashMap<String, String>()
        var total = 0L
        val hungers = listOf(0, 50, 74, 75, 100)
        val energies = listOf(0, 19, 20, 21, 50, 80, 100)
        val happys = listOf(0, 25, 26, 65, 85, 100)
        val bonds = listOf(0, 59, 60, 100)
        for (cue in cues) for (pick in 0..1) for (hour in 0..23) for (hunger in hungers) for (energy in energies)
            for (happy in happys) for (bond in bonds) for (sos in listOf(false, true)) for (notices in listOf(false, true))
                for (chat in chats) for (still in listOf(false, true)) for (mode3d in listOf(false, true)) {
                    val by = byFor(cue, pick)
                    if (pick == 1 && by == byFor(cue, 0)) continue
                    val o = decide(cue, by, hour, hunger, energy, happy, bond, Species.BUNNY, Stage.KID, sos, notices, chat, still, mode3d, (total % 997).toInt())
                    total++
                    for (x in violations(o, cue, hour, energy, sos, notices, chat, still)) {
                        counts[x] = (counts[x] ?: 0) + 1
                        examples.putIfAbsent(x, "cue=${cue.id} by=${by.id} hour=$hour hunger=$hunger energy=$energy happy=$happy bond=$bond sos=$sos notices=$notices chat=$chat still=$still 3d=$mode3d -> reaction=${o.reaction} request=${o.request.id} played=${o.played?.id} face=${o.face} hearts=${o.hearts} stars=${o.stars} idle=${o.idle} say=\"${o.line.say}\"")
                    }
                }
        // Mood coverage: every Mood reachable from PetState.mood?
        val moods = HashSet<Mood>()
        for (hour in 0..23) for (h in 0..100 step 5) for (e in 0..100 step 5) for (hp in 0..100 step 5) for (b in listOf(0, 59, 60, 100))
            moods += PetState("x", Species.BUNNY, 0, h, hp, e, b, 0, 0, false, false).mood(hour)

        // 2) Pairwise (greedy) + boundary rows for the CSV, each with a motion run at its frame rate.
        val params = linkedMapOf<String, List<Any?>>(
            "species" to Species.entries, "stage" to Stage.entries, "cue" to cues, "pick" to listOf(0, 1), "hour" to (0..23).toList(),
            "hunger" to listOf(0, 30, 74, 75, 100), "energy" to listOf(0, 20, 21, 50, 100), "happiness" to listOf(0, 25, 26, 85, 100),
            "bond" to listOf(0, 59, 60, 100), "sos" to listOf(false, true), "notices" to listOf(false, true), "chat" to chats,
            "still" to listOf(false, true), "mode3d" to listOf(false, true), "fps" to listOf(15, 30, 60, 120),
        )
        val rows = pairwise(params, Random(20261228))
        val boundary = ArrayList<Map<String, Any?>>()
        for (e in listOf(19, 20, 21)) for (h in listOf(5, 6, 22, 23)) for (c in chats) boundary += mapOf("species" to Species.BUNNY, "stage" to Stage.KID,
            "cue" to PetCue.PLAYED, "pick" to 0, "hour" to h, "hunger" to 40, "energy" to e, "happiness" to 70, "bond" to 50, "sos" to false,
            "notices" to true, "chat" to c, "still" to false, "mode3d" to true, "fps" to 60)
        for (cue in cues) for (sos in listOf(false, true)) boundary += mapOf("species" to Species.BUNNY, "stage" to Stage.ADULT, "cue" to cue, "pick" to 0,
            "hour" to 14, "hunger" to 30, "energy" to 70, "happiness" to 70, "bond" to 70, "sos" to sos, "notices" to true, "chat" to "tense",
            "still" to false, "mode3d" to false, "fps" to 30)
        val clips = loadClips()
        val csv = StringBuilder("row,kind,species,stage,cue,by,hour,hunger,energy,happiness,bond,sos,notices,chat,reduced_motion,mode,fps,pet_mood,reaction,face,request_anim,played_anim,render,hearts,zzz,stars,idle,rare_allowed,line,motion_finite,returned_to_idle_s,max_step_lift,max_step_tilt,violations\n")
        var n = 0
        for ((kind, list) in listOf("pairwise" to rows, "boundary" to boundary)) for (r in list) {
            val cue = r["cue"] as PetCue
            val by = byFor(cue, r["pick"] as Int)
            val species = r["species"] as Species
            val o = decide(cue, by, r["hour"] as Int, r["hunger"] as Int, r["energy"] as Int, r["happiness"] as Int, r["bond"] as Int,
                species, r["stage"] as Stage, r["sos"] as Boolean, r["notices"] as Boolean, r["chat"] as String?, r["still"] as Boolean,
                r["mode3d"] as Boolean, n)
            val fps = r["fps"] as Int
            val sim = simulate(o.played, r["still"] as Boolean, fps, n, clips.takeIf { (r["mode3d"] as Boolean) && species == Species.BUNNY && o.played in clips3d })
            val v = violations(o, cue, r["hour"] as Int, r["energy"] as Int, r["sos"] as Boolean, r["notices"] as Boolean, r["chat"] as String?, r["still"] as Boolean) +
                (if (!sim.finite) listOf("non_finite_pose") else emptyList()) + (if (sim.idleAt < 0) listOf("no_return_to_idle") else emptyList())
            csv.append(listOf(++n, kind, species.id, (r["stage"] as Stage).id, cue.id, by.id, r["hour"], r["hunger"], r["energy"], r["happiness"], r["bond"],
                r["sos"], r["notices"], r["chat"] ?: "none", r["still"], if (r["mode3d"] as Boolean) "3d" else "2d", fps, o.petMood.id, o.reaction.name,
                o.face.name, o.request.id, o.played?.id ?: "none", o.render, o.hearts, o.zzz, o.stars, o.idle?.name ?: "none", o.rareAllowed,
                "\"" + o.line.say.replace("\"", "'") + "\"", sim.finite, "%.2f".format(sim.idleAt), "%.2f".format(sim.maxLift), "%.2f".format(sim.maxTilt),
                v.joinToString(";")).joinToString(",")).append('\n')
        }
        File(dir, "ANIMATION_MATRIX.csv").writeText(csv.toString())
        // reaction x request lookup for the conversation -> behaviour mapping
        val table = JSONArray()
        for (reaction in ChatReaction.entries) for (anim in Anim.entries) {
            val resolved = reaction.resolve(anim)
            table.put(JSONObject().put("reaction", reaction.name).put("request", anim.id).put("resolved", resolved.id)
                .put("blocked_by_sos", reaction == ChatReaction.SOS && !SosCalm.allows(anim))
                .put("move_face", BunnyActs.face(Move.of(resolved))?.name ?: JSONObject.NULL)
                .put("clip3d", clips3d[resolved] ?: JSONObject.NULL).put("entry", reaction.entry?.id ?: JSONObject.NULL)
                .put("quiet", reaction.quiet).put("reaction_face", BunnyFace.of(reaction.mood ?: Mood.CALM).name))
        }
        File(dir, "data/anim_decisions.json").writeText(JSONObject().put("combinations", total).put("violations", JSONObject(counts as Map<*, *>))
            .put("examples", JSONObject(examples as Map<*, *>)).put("moods_reachable_from_state", JSONArray(moods.map { it.id }.sorted()))
            .put("moods_total", Mood.entries.size).put("csv_rows", n).put("pairwise_rows", rows.size).put("resolve_table", table).toString(1))
    }

    private class Sim(val finite: Boolean, val idleAt: Float, val maxLift: Float, val maxTilt: Float)

    /** Plays [anim] on a fresh body at [fps] and runs until she's back to rest (or 8 s). */
    private fun simulate(anim: Anim?, still: Boolean, fps: Int, seed: Int, clips: Pair<List<String>, FloatArray>?): Sim {
        val m = BunnyMotion(Random(seed))
        m.still = still
        val dt = 1f / fps
        repeat(fps) { m.advance(dt) }
        if (anim != null) m.play(anim)
        val actor = clips?.let { (names, lengths) -> MochiActor(Random(seed)).also { a -> a.bindClips(names, lengths, 1f); a.pose = m.pose; a.play(anim!!) } }
        var finite = true
        var idleAt = -1f
        var lift = m.pose.lift
        var tilt = m.pose.tilt
        var maxLift = 0f
        var maxTilt = 0f
        var t = 0f
        while (t < 8f) {
            m.advance(dt)
            actor?.advance(dt)
            t += dt
            val p = m.pose
            val values = floatArrayOf(p.lift, p.shiftX, p.tilt, p.flip, p.spin, p.squashX, p.squashY, p.headTilt, p.headNod, p.earLeft, p.earRight, p.tail, p.lookX, p.blink, p.mouthOpen)
            if (values.any { !it.isFinite() } || (actor != null && (!actor.clipTime.isFinite() || actor.fade !in 0f..1f))) finite = false
            maxLift = maxOf(maxLift, abs(p.lift - lift) / (dt * 120f))
            maxTilt = maxOf(maxTilt, abs(p.tilt - tilt) / (dt * 120f))
            lift = p.lift
            tilt = p.tilt
            if (idleAt < 0f && m.playing == null && (actor == null || actor.playing == null)) idleAt = t
        }
        return Sim(finite, idleAt, maxLift, maxTilt)
    }

    private fun loadClips(): Pair<List<String>, FloatArray> {
        val bytes = ByteBuffer.wrap(File("src/main/assets/pet/mochi.glb").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        check(bytes.int == 0x46546c67 && bytes.int == 2 && bytes.int == bytes.capacity())
        val text = ByteArray(bytes.int)
        check(bytes.int == 0x4e4f534a)
        bytes.get(text)
        val gltf = JSONObject(text.decodeToString())
        val a = gltf.getJSONArray("animations")
        val names = List(a.length()) { a.getJSONObject(it).getString("name") }
        val lengths = FloatArray(names.size) { i ->
            val samplers = a.getJSONObject(i).getJSONArray("samplers")
            (0 until samplers.length()).maxOf { j -> gltf.getJSONArray("accessors").getJSONObject(samplers.getJSONObject(j).getInt("input")).getJSONArray("max").getDouble(0) }.toFloat()
        }
        return names to lengths
    }

    /** Greedy all-pairs: candidates drawn at random, the one covering most uncovered pairs kept, until every pair is covered. */
    private fun pairwise(params: Map<String, List<Any?>>, random: Random): List<Map<String, Any?>> {
        val keys = params.keys.toList()
        val uncovered = HashSet<List<Any?>>()
        for (i in keys.indices) for (j in i + 1 until keys.size) for (a in params.getValue(keys[i]).indices) for (b in params.getValue(keys[j]).indices) uncovered += listOf(i, a, j, b)
        val rows = ArrayList<Map<String, Any?>>()
        while (uncovered.isNotEmpty()) {
            var best: IntArray? = null
            var bestGain = -1
            repeat(60) {
                val pick = IntArray(keys.size) { k -> random.nextInt(params.getValue(keys[k]).size) }
                // Seed one uncovered pair so progress is guaranteed.
                val seedPair = uncovered.first()
                pick[seedPair[0] as Int] = seedPair[1] as Int
                pick[seedPair[2] as Int] = seedPair[3] as Int
                var gain = 0
                for (i in keys.indices) for (j in i + 1 until keys.size) if (listOf(i, pick[i], j, pick[j]) in uncovered) gain++
                if (gain > bestGain) { bestGain = gain; best = pick }
            }
            val b = best!!
            for (i in keys.indices) for (j in i + 1 until keys.size) uncovered -= listOf(i, b[i], j, b[j])
            rows += keys.indices.associate { keys[it] to params.getValue(keys[it])[b[it]] }
        }
        return rows
    }

    @Test
    fun dynamics() {
        val dir = System.getenv("MOCHI_AUDIT_DIR")?.let(::File)
        assumeTrue("set MOCHI_AUDIT_DIR to run", dir != null)
        val out = JSONObject()
        // Frame-rate independence: the same moves at 15/30/60/120 fps, compared at shared instants (every 1/15 s).
        val fpsDiff = JSONObject()
        val moves = Move.entries
        for (move in moves) {
            val traces = HashMap<Int, List<FloatArray>>()
            for (fps in listOf(15, 30, 60, 120)) {
                val m = BunnyMotion(Random(5))
                val dt = 1f / fps
                val samples = ArrayList<FloatArray>()
                var frame = 0
                repeat(fps) { m.advance(dt) }
                m.play(move)
                while (frame < fps * 4) {
                    m.advance(dt)
                    frame++
                    if (frame % (fps / 15) == 0) samples += m.pose.let { floatArrayOf(it.lift, it.tilt, it.squashY, it.earLeft, it.shiftX) }
                }
                traces[fps] = samples
            }
            var worst = 0f
            for (fps in listOf(30, 60, 120)) for (i in traces.getValue(15).indices) for (c in 0 until 5) worst = maxOf(worst, abs(traces.getValue(fps)[i][c] - traces.getValue(15)[i][c]))
            fpsDiff.put(move.name, worst.toDouble())
        }
        out.put("fps_max_abs_difference_vs_15fps", fpsDiff)
        // Per move: duration, return to rest, biggest change between two 1/120 s steps.
        val perMove = JSONObject()
        for (move in moves) {
            val m = BunnyMotion(Random(3))
            repeat(120) { m.advance(1f / 120) }
            m.play(move)
            var t = 0f
            var back = -1f
            var maxStep = 0f
            var lift = m.pose.lift
            var finite = true
            while (t < 6f) {
                m.advance(1f / 120); t += 1f / 120
                maxStep = maxOf(maxStep, abs(m.pose.lift - lift)); lift = m.pose.lift
                if (!m.pose.lift.isFinite() || !m.pose.tilt.isFinite() || !m.pose.squashY.isFinite()) finite = false
                if (back < 0 && m.playing == null) back = t
            }
            perMove.put(move.name, JSONObject().put("duration", BunnyActs.duration(move).toDouble()).put("back_to_rest_s", back.toDouble())
                .put("max_lift_step", maxStep.toDouble()).put("finite", finite))
        }
        out.put("moves", perMove)
        // Idle activities: finite and bounded over 3 minutes at 30 fps (the idle frame rate).
        val idles = JSONObject()
        for (idle in Idle.entries) {
            val m = BunnyMotion(Random(1))
            m.startIdle(idle)
            var finite = true
            var maxLift = 0f
            var minSquash = 9f
            var maxSquash = -9f
            repeat(30 * 180) {
                m.advance(1f / 30)
                val p = m.pose
                if (!p.lift.isFinite() || !p.tilt.isFinite() || !p.squashY.isFinite()) finite = false
                maxLift = maxOf(maxLift, p.lift); minSquash = minOf(minSquash, p.squashY); maxSquash = maxOf(maxSquash, p.squashY)
            }
            idles.put(idle.name, JSONObject().put("finite", finite).put("max_lift", maxLift.toDouble()).put("squash_range", "%.3f..%.3f".format(minSquash, maxSquash)))
        }
        out.put("idles", idles)
        // Interruptions: every move cut by every move after 50, 200 or 500 ms; no snap (step change) bigger than the move alone.
        var cases = 0
        var bad = 0
        var worstSnap = 0f
        val worstPair = StringBuilder()
        for (a in moves) for (b in moves) for (cut in listOf(0.05f, 0.2f, 0.5f)) {
            val m = BunnyMotion(Random(cases))
            repeat(60) { m.advance(1f / 60) }
            m.play(a)
            var t = 0f
            while (t < cut) { m.advance(1f / 60); t += 1f / 60 }
            val before = m.pose.lift
            m.play(b)
            m.advance(1f / 60)
            val snap = abs(m.pose.lift - before)
            if (snap > worstSnap) { worstSnap = snap; worstPair.setLength(0); worstPair.append("${a.name}->${b.name}@${cut}s") }
            var settled = false
            repeat(60 * 6) { m.advance(1f / 60); if (!m.pose.lift.isFinite()) bad++; if (m.playing == null) settled = true }
            if (!settled) bad++
            cases++
        }
        out.put("interruptions", JSONObject().put("cases", cases).put("failures", bad).put("largest_lift_change_in_one_frame_after_cut", worstSnap.toDouble()).put("at", worstPair.toString()))
        // Event storm: 60 random moves 80 ms apart at 60 fps, then 6 s of nothing.
        val storm = BunnyMotion(Random(11))
        val r = Random(12)
        var finite = true
        repeat(60) {
            storm.play(Move.entries[r.nextInt(Move.entries.size)])
            repeat(5) { storm.advance(1f / 60); if (!storm.pose.lift.isFinite()) finite = false }
        }
        var rest = -1f
        var t = 0f
        while (t < 6f) { storm.advance(1f / 60); t += 1f / 60; if (rest < 0 && storm.playing == null) rest = t }
        out.put("storm", JSONObject().put("moves", 60).put("finite", finite).put("back_to_rest_after_last_s", rest.toDouble()))
        // 3D: every native clip, interrupted by every animation, at each frame rate, plus a storm.
        val (names, lengths) = loadClips()
        var c3 = 0
        var f3 = 0
        for (fps in listOf(15, 30, 60, 120)) for (first in clips3d.keys) for (second in Anim.entries) for (cut in listOf(0.03f, 0.3f)) {
            val actor = MochiActor(Random(c3++))
            actor.bindClips(names, lengths, 1f)
            actor.play(first)
            var tt = 0f
            while (tt < cut) { actor.advance(1f / fps); tt += 1f / fps }
            if (actor.play(second) == 0f) actor.stopClip()
            var ok = true
            repeat(fps * 7) { actor.advance(1f / fps); if (!actor.clipTime.isFinite() || actor.fade !in 0f..1f) ok = false }
            if (!ok || actor.playing != null) f3++
        }
        val a3 = MochiActor(Random(99)).also { it.bindClips(names, lengths, 1f) }
        repeat(80) { a3.play(Anim.entries[r.nextInt(Anim.entries.size)]).let { s -> if (s == 0f) a3.stopClip() }; repeat(4) { a3.advance(1f / 60) } }
        var back3 = -1f
        t = 0f
        while (t < 8f) { a3.advance(1f / 60); t += 1f / 60; if (back3 < 0 && a3.playing == null) back3 = t }
        out.put("clips3d", JSONObject().put("names", JSONArray(names)).put("lengths", JSONArray(lengths.map { it.toDouble() }))
            .put("transition_cases", c3).put("failures", f3).put("storm_back_to_idle_s", back3.toDouble()))
        // Reduced motion: play() only shows the move's face; nothing moves.
        val calm = BunnyMotion(Random(2)).also { it.still = true }
        repeat(30) { calm.advance(1f / 30) }
        val liftBefore = calm.pose.lift
        for (a in Anim.entries) { calm.play(a); repeat(10) { calm.advance(1f / 30) } }
        out.put("reduced_motion", JSONObject().put("lift_change", (calm.pose.lift - liftBefore).toDouble()).put("playing", calm.playing?.name ?: JSONObject.NULL))
        File(dir, "data/anim_dynamics.json").writeText(out.toString(1))
    }
}
