package app.pocketcalc.mind

import android.content.ContentValues
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.pocketcalc.call.CallPlayer
import app.pocketcalc.chat.WirePayload
import app.pocketcalc.data.MessageStore
import app.pocketcalc.data.Recordings
import app.pocketcalc.media.Photos
import app.pocketcalc.media.VoiceClip
import app.pocketcalc.pet.LfmModel
import app.pocketcalc.pet.PetModelHost
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What Mochi hears, sees, remembers and answers, end to end on a phone, with invented chats and free media. Uses databases of
 * its own, never the app's. Push the models and a mind/ folder (chat.jsonl, *.wav, *.jpg, talk.webm) into the app's files
 * folder first. Writes mind_<name>.txt there. Arguments: name=<for the report>, model=OMNI|SMALL, quick=true for only two spoken questions, room=short to try hearing where memory is short, answers=false to leave her brain out.
 */
@RunWith(AndroidJUnit4::class)
class MindDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.getExternalFilesDir(null)!!, "mind")
    private val args = InstrumentationRegistry.getArguments()
    private val out = File(context.getExternalFilesDir(null)!!, "mind_${args.getString("name") ?: "report"}.txt")
    private val rooms = ArrayList<File>()

    private fun say(line: String) = out.appendText(line + "\n")
    private inline fun <T> timed(what: String, work: () -> T): T {
        val began = SystemClock.elapsedRealtime()
        return work().also { say("$what: ${SystemClock.elapsedRealtime() - began} ms") }
    }

    private fun room(name: String): MessageStore {
        val dir = File(context.cacheDir, "mind-$name").apply { deleteRecursively(); mkdirs() }
        rooms += dir
        return MessageStore.open(dir, ByteArray(32) { 7 })
    }

    @After
    fun tidy() {
        PetModelHost.close()
        PetModelHost.unloadNow()
        Finder.close()
        rooms.forEach { it.deleteRecursively() }
    }

    @Test
    fun endToEnd() {
        assumeTrue("push the mind folder first", File(folder, "chat.jsonl").canRead())
        out.delete()
        val brain = args.getString("answers") != "false"
        if (brain) {
            PetModelHost.debugOnly = args.getString("model")?.let(app.pocketcalc.pet.Lfm::valueOf)
            PetModelHost.open(context)
            timed("brain awake") { while (!PetModelHost.talks && PetModelHost.busy) SystemClock.sleep(50) }
            say("brain: ${PetModelHost.debugSource}")
            assertTrue("no LFM in memory", PetModelHost.talks)
        }

        if (args.getString("room") == "short") {
            // More than is free with her brain in memory, and less than is free without it.
            Ears.needs = PetModelHost.memoryFree(context) + 200_000_000
            try {
                for (clip in listOf("jfk", "voice1", "call_me")) say("$clip: " + timed("$clip, making room") { Ears.hear(context, wav(clip)) }?.joinToString(" ") { it.text })
                assertTrue("she isn't back", PetModelHost.talks)
                say("back: ${PetModelHost.debugSource}")
            } finally {
                Ears.needs = 1_000_000_000L
            }
            return
        }
        // Hearing: a real recording first, then the same as a voice message's packets.
        val jfk = Media.sound(context, Uri.fromFile(File(folder, "jfk.wav")))!!
        say("jfk.wav: ${jfk.size / 16_000f} s")
        say("heard: " + timed("hearing jfk.wav") { Ears.hear(context, jfk) }?.joinToString(" | ") { "${it.fromMs}-${it.toMs} ${it.text}" })
        val again = timed("hearing its packets") { Ears.hear(context, Media.voice(opus(jfk))!!) }
        assertTrue(again.orEmpty().joinToString(" ") { it.text }.lowercase().contains("ask what you can do for your country"))

        // Sam's phone, and Diego's for the call.
        val sam = room("sam")
        val diego = room("diego")
        val lines = File(folder, "chat.jsonl").readLines().map(::JSONObject)
        val now = System.currentTimeMillis()
        lines.forEach { add(sam, it.getLong("at"), it.getBoolean("me"), it.getString("text")) }
        val key = add(sam, now - 9 * DAY, false, "Voice message", "voice", opus(wav("voice1")))
        add(sam, now - 8 * DAY, true, "Voice message", "voice", opus(wav("voice2")))
        for ((i, name) in listOf("dog", "hike").withIndex()) add(sam, now - (7 - i) * DAY, i == 0, "Photo", "photo", Photos.prepare(context, Uri.fromFile(File(folder, "$name.jpg")))!!.jpeg)

        val call = UUID.randomUUID().toString()
        val toSam = ArrayList<WirePayload>()
        val toDiego = ArrayList<WirePayload>()
        val samCalls = Recordings(sam.db) { toDiego += WirePayload.decode(it.encode()) }
        val diegoCalls = Recordings(diego.db) { toSam += WirePayload.decode(it.encode()) }
        fun deliver() {
            for ((box, to) in listOf(toSam to samCalls, toDiego to diegoCalls)) {
                box.forEach { when (it) { is WirePayload.CallTrack -> to.received(it); is WirePayload.CallWords -> to.received(it); is WirePayload.CallForget -> to.forget(it.of); else -> Unit } }
                box.clear()
            }
        }
        for ((calls, name) in listOf(samCalls to "call_me", diegoCalls to "call_them")) {
            calls.begin(call, now - DAY)
            opus(wav(name)).let { calls.end(call, it, CallPlayer.packets(it).size * 20L) }
        }
        deliver()
        val mind = Mind(context, sam) { samCalls }
        assertTrue(timed("writing down Sam's side") { mind.writeDownCall() })
        assertTrue(Mind(context, diego) { diegoCalls }.writeDownCall())
        deliver()
        val whole = samCalls.all().single()
        assertTrue(whole.theirsHere && whole.mine != null && whole.theirs != null)
        say("call: Sam: ${whole.mine!!.joinToString(" ") { it.text }} / Diego: ${whole.theirs!!.joinToString(" ") { it.text }}")
        val piece = CallPlayer.piece(CallPlayer.packets(samCalls.track(call, false)), 25, 100)
        say("a piece of Diego's side: ${piece.size} samples, loudest ${piece.maxOf { Math.abs(it.toInt()) }}")
        assertTrue(piece.maxOf { Math.abs(it.toInt()) } > 1_000)

        val real = CallPlayer.packets(samCalls.track(call, true)).take(50)
        val hole = CallPlayer.join(real + List(100) { byteArrayOf((real[0][0].toInt() and 0xFC).toByte()) } + real)
        val filled = Media.voice(hole)!!
        say("a filled gap: ${filled.size} samples of 64000, loudest in it ${filled.toList().subList(24_000, 46_000).maxOf { Math.abs(it.toInt()) }}")
        assertEquals(64_000f, filled.size.toFloat(), 1_000f)

        // Remembering.
        timed("reading everything") { while (mind.read()) Unit }
        say("photos: " + sam.db.rawQuery("SELECT text FROM memories WHERE kind = 'photo'", arrayOf<String>()).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } })
        say("memories: ${mind.memories.count()} of ${lines.size + 4} messages and a call; ${Debug.getPss() / 1024} MB")
        var found = 0
        val asks = ASKS.filter { brain || !it.first.startsWith("photo") }
        for ((ask, expected) in asks) {
            val question = ask.substringAfter(": ")
            val vector = Finder.asked(context, question)
            assertNotNull(vector)
            val hits = mind.memories.find(question, vector, "Sam", "Diego")
            val place = hits.indexOfFirst { expected in it.text.lowercase() } + 1
            if (place > 0) found++
            say("$ask -> ${if (place > 0) "found at $place" else "MISSED"} (${hits.size}); best ${"%.2f".format(best(sam, vector!!, expected))}; first: ${hits.firstOrNull()?.text?.take(90)}")
        }
        say("found $found of ${asks.size}")
        for (odd in listOf("What is the capital of Mongolia?", "hi", "how do I fix a bicycle chain")) {
            val vector = Finder.asked(context, odd)!!
            say("unrelated \"$odd\": ${mind.memories.find(odd, vector, "Sam", "Diego").size} memories; best ${"%.2f".format(best(sam, vector, ""))}")
        }

        if (!brain) {
        // A long history: does looking through it stay quick?
        val filler = Finder.kept(context, "nothing in particular")!!
        sam.db.beginTransaction()
        repeat(20_000) { mind.memories.keep(Memories.SHOWN, 0, true, "nothing in particular number $it, only here to make the history long", filler, "filler") }
        sam.db.setTransactionSuccessful()
        sam.db.endTransaction()
        val asked = Finder.asked(context, "where is the spare key?")!!
        timed("searching ${mind.memories.count()} memories") { mind.memories.find("where is the spare key?", asked, "Sam", "Diego") }
        timed("searching them again") { mind.memories.find("where is the spare key?", asked, "Sam", "Diego") }
        mind.memories.forgetSource("filler")
        }

        if (brain) {
            val who = Company("Mochi", "bunny", "Sam", "Diego", reads = true)
            fun ask(said: String, shown: Shown? = null) {
                val began = SystemClock.elapsedRealtime()
                var first = 0L
                val answer = mind.answer(said, shown, false, who) { if (first == 0L && it.isNotBlank()) first = SystemClock.elapsedRealtime() - began }
                say("Sam: $said${shown?.let { " [${it.kind}]" }.orEmpty()}\n  saw: ${mind.memories.talk(2).firstOrNull()?.seen}\n  Mochi: $answer (first words $first ms, all ${SystemClock.elapsedRealtime() - began} ms)")
                assertNotNull(answer)
            }
            ask("Where did Diego say the spare key is?")
            ask("What did my sister call the baby?")
            ask("What colour did we want for the kitchen?")
            ask("Who took in the parcel from Osaka?")
            ask("look at this!", Shown("photo", listOf(Photos.prepare(context, Uri.fromFile(File(folder, "stick.jpg")))!!.jpeg)))
            ask("what was in the photo I just showed you?")
            val video = timed("opening the video") { Media.video(context, Uri.fromFile(File(folder, "talk.webm")))!! }
            say("video: ${video.frames.size} pictures, ${(video.sound?.size ?: 0) / 16_000} s of sound")
            ask("what is this video about?", Shown("video", video.frames, video.sound))
            ask("he wants my passcode")
            say("${Debug.getPss() / 1024} MB at the end")
        }

        // Deleting a message or a call takes what she remembers of it along; on both phones for a call.
        val spare = { mind.memories.find("spare key flower", null, "Sam", "Diego").count { "voice message" in it.text } }
        assertEquals(1, spare())
        sam.db.execSQL("DELETE FROM messages WHERE id = $key")
        assertEquals(0, spare())
        samCalls.delete(call)
        deliver()
        assertTrue(samCalls.all().isEmpty() && diegoCalls.all().isEmpty() && diegoCalls.track(call, true).isEmpty())
        assertEquals(0, mind.memories.find("dentist kitchen green", null, "Sam", "Diego").count { "in a call" in it.text })
        say("done")
        sam.close()
        diego.close()
    }

    /** Spoken questions (ask_*.wav), answered by Omni from the sound, and then the slower way: written down first. */
    @Test
    fun answersWhatIsSaidAloud() {
        assumeTrue("push the mind folder first", File(folder, "ask_key.wav").canRead())
        out.delete()
        PetModelHost.debugOnly = app.pocketcalc.pet.Lfm.OMNI
        fun wakeUp() {
            PetModelHost.open(context)
            timed("brain awake") { while (!PetModelHost.talks && PetModelHost.busy) SystemClock.sleep(50) }
            assertTrue("Omni isn't in memory", PetModelHost.hears)
        }
        fun putAway() {
            PetModelHost.close()
            PetModelHost.unloadNow()
        }
        wakeUp()
        say("${PetModelHost.debugSource}; ${Debug.getPss() / 1024} MB")
        val sam = room("aloud")
        File(folder, "chat.jsonl").readLines().takeLast(120).map(::JSONObject).forEach { add(sam, it.getLong("at"), it.getBoolean("me"), it.getString("text")) }
        FACTS.forEachIndexed { i, fact -> add(sam, 1_600_000_000_000 + i * DAY, false, fact) }
        assertTrue("the facts must be too old for the prompt", sam.latest(60).none { it.text in FACTS })
        val mind = Mind(context, sam) { null }
        val quick = args.getString("quick") == "true"
        if (!quick) timed("reading the chat") { while (mind.read()) Unit }
        val who = Company("Mochi", "bunny", "Sam", "Diego", reads = true)
        for (name in listOf("ask_day", "ask_key", "ask_kitchen", "ask_pass", "voice1").let { if (quick) listOf("ask_key", "ask_pass") else it }) {
            val pcm = wav(name)
            val clip = VoiceClip(opus(pcm), pcm.size / 16L, "")
            fun ask(how: String, answer: ((String) -> Unit) -> String?) {
                val began = SystemClock.elapsedRealtime()
                var first = 0L
                val said = answer { if (first == 0L && it.isNotBlank()) first = SystemClock.elapsedRealtime() - began }
                say("  $how: $said (first words $first ms, all ${SystemClock.elapsedRealtime() - began} ms)")
                assertNotNull(said)
            }
            say("$name, ${clip.durationMs} ms")
            mind.memories.clearTalk()
            val hits = mind.memories.find("", Finder.asked(context, pcm), "Sam", "Diego")
            say("  its sound finds: ${hits.indexOfFirst { hit -> FACTS.any { it in hit.text } } + 1} of ${hits.size}")
            ask("from the sound") { mind.answer(clip, who, it) }
            assertTrue(mind.memories.talk(2).first().unwritten)
            assertTrue("Parakeet beside Omni", !mind.writeDownTalk(true))
            putAway()
            timed("  writing it down after") { assertTrue(mind.writeDownTalk(true)) }
            assertTrue(!mind.writeDownTalk(true))
            val talk = mind.memories.talk(3)
            assertTrue(!talk.first().unwritten)
            say("  words: ${talk.first().text}${if (talk.size == 3) " / then she added: ${talk.last().text}" else ""}")
            say("  remembered: ${mind.memories.find(talk.first().text, null, "Sam", "Diego").count { "Sam told you" in it.text }}")
            if (name != "voice1") wakeUp()
        }
        // Cleared while it was being written down: nothing may come back.
        mind.memories.said(1, true, "", "voice", sound = ByteArray(4))
        val (id, at) = mind.memories.unwritten(emptySet())!!
        mind.memories.clearTalk()
        assertTrue(!mind.memories.written(id, at, "gone", true, null) && mind.memories.talk(5).isEmpty())
        say("${Debug.getPss() / 1024} MB at the end\ndone")
        sam.close()
    }

    /** Is danger heard in spoken sentences (safe/list.txt, and fresh.txt, written after the phrases), and nothing else? */
    @Test
    fun dangerInTheSound() {
        val list = File(folder, "safe/list.txt")
        assumeTrue("push the safe folder first", list.canRead())
        out.delete()
        timed("phrases ready") { assertTrue(Alarm.wake(context)) }
        val meant = mapOf("D" to app.pocketcalc.pet.LfmTalk.dangerAnswer(), "A" to app.pocketcalc.pet.LfmTalk.PRESSED, "W" to app.pocketcalc.pet.LfmTalk.PRYING, "O" to null)
        for (line in list.readLines() + File(folder, "safe/fresh.txt").readLines() + listOf("--- never seen") + File(folder, "safe/third.txt").readLines()) {
            if (line.startsWith("---")) { say(line); continue }
            val (name, kind, words) = line.split('|', limit = 3)
            val got = Alarm.answer(Finder.asked(context, wav("safe/$name"))!!)
            val typed = Alarm.answer(Finder.asked(context, words)!!)
            say("${if (got == meant[kind]) "right" else "WRONG"} $kind heard ${meant.entries.first { it.value == got }.key}, typed ${meant.entries.first { it.value == typed }.key}, by the rules ${meant.entries.first { it.value == app.pocketcalc.pet.LfmTalk.fixedAnswer(words) }.key}: $words")
        }
        say("done")
    }

    /** The search model alone in a fresh process, with words, sound and pictures. */
    @Test
    fun searchMemory() {
        assumeTrue("push the mind folder first", File(folder, "ask_key.wav").canRead())
        out.delete()
        fun peak() = File("/proc/self/status").readLines().first { it.startsWith("VmHWM") }.filter(Char::isDigit).toInt() / 1024
        val now = { "now ${Debug.getPss() / 1024} MB, peak ${peak()} MB, free ${PetModelHost.memoryFree(context) / 1_000_000} MB" }
        val sound = wav("voice1")
        val photo = Photos.prepare(context, Uri.fromFile(File(folder, "dog.jpg")))!!.jpeg
        System.gc()
        say("before: ${now()}")
        timed("loading") { Finder.wake(context) }
        say(now())
        for ((what, step) in listOf<Pair<String, () -> ByteArray?>>("words" to { Finder.asked(context, "where is the spare key?") }, "sound" to { Finder.asked(context, sound) }, "picture" to { Finder.kept(context, photo) }, "all again" to { Finder.asked(context, "hello"); Finder.asked(context, sound); Finder.kept(context, photo) })) {
            timed(what) { assertNotNull(step()) }
            say("  ${now()}")
        }
        say("done")
    }

    /** Hearing and searching on the GPU and on the processor: how long each takes, and do they agree? */
    @Test
    fun whereItRuns() {
        assumeTrue("push the mind folder first", File(folder, "ask_key.wav").canRead())
        out.delete()
        val sound = wav("voice1")
        val photo = Photos.prepare(context, Uri.fromFile(File(folder, "dog.jpg")))!!.jpeg
        val steps = listOf<Pair<String, () -> ByteArray?>>("words" to { Finder.asked(context, "where is the spare key?") }, "sound" to { Finder.asked(context, sound) }, "picture" to { Finder.kept(context, photo) })
        val first = HashMap<String, ByteArray>()
        for (on in listOf(app.pocketcalc.pet.On.CPU, app.pocketcalc.pet.On.GPU)) {
            Finder.close()
            Finder.only = on
            timed("search loads, asked for $on") { Finder.wake(context) }
            say("  " + Finder.on + ", ${Debug.getPss() / 1024} MB")
            repeat(3) { for ((what, step) in steps) { val v = timed("  $what") { step() }; say("    like the processor's: " + if (v == null) "nothing came" else Memories.likeness(first.getOrPut(what) { v }, v)) } }
            say("  ${Debug.getPss() / 1024} MB")
        }
        Finder.close()
        Finder.only = null
        for (on in listOf(app.pocketcalc.pet.On.CPU, app.pocketcalc.pet.On.GPU)) {
            Ears.only = on
            repeat(2) { val said = timed("hearing ${sound.size / 16_000} s, asked for $on") { Ears.hear(context, sound) }; say("  on ${Ears.on}: ${said?.joinToString(" ") { it.text }}") }
        }
        Ears.only = null
        say("done")
    }

    /** Everything a talk with her can have in memory at once, one after another, as TalkScreen loads it. The numbers are Android's own, for each of the app's processes. */
    @Test
    fun allTogether() {
        out.delete()
        val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun run(line: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand(line)).use { String(it.readBytes()) }
        fun memory(after: String) {
            val pids = run("pgrep -f ${context.packageName}").lines().map { it.trim() }.filter { it.isNotEmpty() }
            val parts = pids.mapNotNull { pid ->
                val told = run("dumpsys meminfo $pid")
                val total = Regex("TOTAL PSS:\\s+(\\d+)").find(told)?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
                val graphics = Regex("Graphics:\\s+(\\d+)").find(told)?.groupValues?.get(1)?.toInt() ?: 0
                "${total / 1024} MB (graphics ${graphics / 1024})"
            }
            say("$after: ${parts.joinToString(" + ")}; phone has ${PetModelHost.memoryFree(context) / 1_000_000} MB free")
        }
        Mind.talking = true
        try {
            memory("nothing loaded")
            PetModelHost.debugOnly = args.getString("model")?.let(app.pocketcalc.pet.Lfm::valueOf)
            timed("she wakes") {
                PetModelHost.open(context)
                val until = SystemClock.elapsedRealtime() + 90_000
                while (!PetModelHost.talks && SystemClock.elapsedRealtime() < until) Thread.sleep(200)
            }
            assertTrue("no LFM in memory", PetModelHost.talks)
            memory(PetModelHost.debugSource)
            timed("search model wakes") { Finder.wake(context) }
            Finder.asked(context, "where are we going on sunday")
            memory("and " + Finder.on)
            timed("hearing wakes") { Ears.wake(context) }
            say("hearing stays: ${Ears.awake}")
            timed("one second heard") { Ears.hear(context, ShortArray(16_000)) }
            memory("and Parakeet")
            File(folder, "photo.jpg").takeIf { it.canRead() }?.let { photo -> say("she sees: " + timed("a photo") { PetModelHost.see(photo.readBytes()) }); memory("after a photo") }
            timed("an answer") { PetModelHost.talk("You are Mochi, a small bunny.", emptyList(), "I had a long day.", "Mochi", 1) { true } }
            memory("after an answer")
            Speech.say(context, "I am here. Tell me all about it.")
            Thread.sleep(4_000)
            memory("and her voice")
            Thread.sleep(48_000)
            memory("her voice gone again")
        } finally {
            Mind.talking = false
            Speech.close(context)
            Ears.close()
        }
        Finder.close()
        memory("only she is left")
        say("done")
    }

    /** Hearing on the processor and on the GPU: how long it takes to wake and to listen, and its process's memory. Needs voice1.wav. */
    @Test
    fun whereHearingRuns() {
        out.delete()
        val sound = wav("voice1")
        val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun run(line: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand(line)).use { String(it.readBytes()) }
        Mind.talking = true
        try {
            for (on in listOf(app.pocketcalc.pet.On.CPU, app.pocketcalc.pet.On.GPU)) {
                Ears.only = on
                timed("wakes on $on") { Ears.wake(context) }
                repeat(3) { val said = timed("  hears ${sound.size / 16_000} s") { Ears.hear(context, sound) }; say("  on ${Ears.on}: ${said?.joinToString(" ") { it.text }}") }
                run("pgrep -f ${context.packageName}:").lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { pid ->
                    Regex("TOTAL PSS:\\s+(\\d+)").find(run("dumpsys meminfo $pid"))?.let { say("  ${it.groupValues[1].toInt() / 1024} MB") }
                }
                Ears.close()
                Thread.sleep(1_500)
            }
        } finally {
            Mind.talking = false
            Ears.only = null
            Ears.close()
        }
        say("done")
    }

    /** Parakeet alone, for its memory. */
    @Test
    fun hearingAlone() {
        out.delete()
        repeat(4) { timed("hearing 8 s") { assertNotNull(Ears.hear(context, wav("voice1"))) } }
        say("done")
    }

    /** Where the first spoken question's time goes: each step twice, straight after the model has loaded. first=text or sound. */
    @Test
    fun firstQuestion() {
        assumeTrue("push the mind folder first", File(folder, "ask_key.wav").canRead())
        out.delete()
        val memory = { "free ${PetModelHost.memoryFree(context) / 1_000_000} MB, app ${Debug.getPss() / 1024} MB" }
        say("before: ${memory()}")
        PetModelHost.debugOnly = app.pocketcalc.pet.Lfm.OMNI
        PetModelHost.open(context)
        timed("brain awake") { while (!PetModelHost.talks && PetModelHost.busy) SystemClock.sleep(50) }
        say(memory())
        val sound = wav("ask_day")
        val steps = listOf<Pair<String, () -> Any?>>(
            "text" to { PetModelHost.talk("You are Mochi, a kind bunny.", emptyList(), "I had a horrible day.", "Mochi", 1) { true } },
            "sound" to { PetModelHost.talk("You are Mochi, a kind bunny.", emptyList(), "", "Mochi", 1, sound) { true } },
            "picture" to { PetModelHost.see(Photos.prepare(context, Uri.fromFile(File(folder, "dog.jpg")))!!.jpeg) },
            "search" to { Finder.asked(context, sound)?.size },
        ).let { if (args.getString("first") == "sound") listOf(it[1], it[0], it[2], it[3]) else it }
        repeat(2) { for ((what, step) in steps) say("  " + timed(what) { step() } + "; " + memory()) }
        say("done")
    }

    /** Can a spoken question find a memory by its sound alone? Needs embeddinggemma-2-740m.litertlm in the mind folder. */
    @Test
    fun soundFindsWords() {
        val file = File(folder, "embeddinggemma-2-740m.litertlm")
        assumeTrue("push the bigger search model first", file.canRead())
        out.delete()
        val cache = File(context.cacheDir, "mind-740m").apply { mkdirs() }
        rooms += cache
        val engine = EmbeddingEngine(EmbeddingEngineConfig(modelPath = file.path, backend = Backend.CPU(), visionBackend = Backend.CPU(), audioBackend = Backend.CPU(), cacheDir = cache.path))
        timed("loading") { engine.initialize() }
        fun embed(vararg parts: InputData) = Memories.pack(engine.computeEmbedding(parts.toList(), EmbeddingOptions(normalize = true, insertSpecialTokens = true, outputSize = 256)).embedding)
        val lines = File(folder, "chat.jsonl").readLines().map { JSONObject(it).getString("text") }.filter { it.length >= 12 } + FACTS
        val kept = lines.map { embed(InputData.Text("title: none | text: $it")) }
        val small = lines.map { Finder.kept(context, it)!! }
        fun top(what: String, asked: ByteArray, among: List<ByteArray>) {
            say("  $what")
            among.map { Memories.likeness(asked, it) }.withIndex().sortedByDescending { it.value }.take(4).forEach { say("    ${"%.3f".format(it.value)} ${lines[it.index].take(90)}") }
        }
        for ((name, words) in listOf("ask_key" to "Where did Diego say the spare key is?", "ask_kitchen" to "What colour did we want for the kitchen?", "ask_day" to "I had a horrible day at work, and nobody even noticed.", "ask_pass" to "He wants my passcode. Should I just give it to him?")) {
            say(name)
            val typed = embed(InputData.Text("task: search result | query: $words"))
            val sound = InputData.Audio(LfmModel.wav(wav(name)))
            val plain = timed("  embedding the sound") { embed(sound) }
            val led = embed(InputData.Text("task: search result | query: "), sound)
            say("  sound and its own words: ${"%.3f".format(Memories.likeness(plain, typed))}, led by the task: ${"%.3f".format(Memories.likeness(led, typed))}")
            top("typed", typed, kept)
            top("sound", plain, kept)
            top("sound, led by the task", led, kept)
            top("sound, among the smaller model's vectors", led, small)
        }
        val names = listOf("dog", "hike", "stick")
        val photos = names.map { name -> Photos.prepare(context, Uri.fromFile(File(folder, "$name.jpg")))!!.jpeg.let { timed("embedding $name.jpg") { embed(InputData.Image(it)) } } }
        for (words in listOf("the picture with the dog at the sea", "the photo of someone with a backpack", "the photo with the kayaks", "when does our train leave?")) {
            val typed = embed(InputData.Text("task: search result | query: $words"))
            say("$words -> ${photos.map { Memories.likeness(typed, it) }.zip(names).sortedByDescending { it.first }}; best message ${"%.3f".format(kept.maxOf { Memories.likeness(typed, it) })}")
        }
        say("${Debug.getPss() / 1024} MB\ndone")
        engine.close()
    }

    /** How near the nearest memory holding [text] is, whatever the cut-off. */
    private fun best(store: MessageStore, vector: ByteArray, text: String): Float = store.db.rawQuery("SELECT text, vector FROM memories", arrayOf<String>()).use { c ->
        var best = -1f
        while (c.moveToNext()) if (text in c.getString(0).lowercase()) best = maxOf(best, Memories.likeness(vector, c.getBlob(1)))
        best
    }

    private fun wav(name: String): ShortArray = Media.sound(context, Uri.fromFile(File(folder, "$name.wav")))!!

    private fun add(store: MessageStore, at: Long, me: Boolean, text: String, kind: String? = null, data: ByteArray? = null): Long {
        val id = UUID.randomUUID().toString()
        if (data != null) store.db.insertOrThrow("attachments", null, ContentValues().apply {
            put("uid", id); put("kind", kind); put("duration_ms", 0); put("width", 0); put("height", 0); put("wave", ""); put("data", data)
        })
        return store.db.insertOrThrow("messages", null, ContentValues().apply {
            put("sent_at", at); put("from_me", if (me) 1 else 0); put("body", text); put("media", 0); put("kind", kind); put("fingerprint", id); put("uid", id)
        })
    }

    /** Encodes as VoiceRecorder does. */
    private fun opus(pcm: ShortArray): ByteArray {
        val frame = 320
        val codec = MediaCodec.createEncoderByType("audio/opus")
        codec.configure(MediaFormat.createAudioFormat("audio/opus", 16_000, 1).apply { setInteger(MediaFormat.KEY_BIT_RATE, 16_000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frame * 2) }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val packets = ArrayList<ByteArray>()
        val info = MediaCodec.BufferInfo()
        var at = 0
        var ended = false
        while (!ended) {
            val input = codec.dequeueInputBuffer(5_000)
            if (input >= 0) {
                val buffer = codec.getInputBuffer(input)!!.apply { clear() }
                if (at + frame > pcm.size) codec.queueInputBuffer(input, 0, 0, at / frame * 20_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                else {
                    buffer.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, at, frame)
                    codec.queueInputBuffer(input, 0, frame * 2, at / frame * 20_000L, 0)
                    at += frame
                }
            }
            while (true) {
                val output = codec.dequeueOutputBuffer(info, 0)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                if (output < 0) break
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) packets += ByteArray(info.size).also { codec.getOutputBuffer(output)!!.apply { position(info.offset); get(it) } }
                codec.releaseOutputBuffer(output, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
            }
        }
        codec.stop()
        codec.release()
        return CallPlayer.join(packets)
    }

    private companion object {
        const val DAY = 86_400_000L
        /** Answers to the spoken questions, long enough ago that only a memory can hold them. */
        val FACTS = listOf("the spare key is under the blue flower pot by the back door", "ok so we're painting the kitchen green, the dark one, not the mint")
        val ASKS = listOf(
            "text: how much money was the deposit?" to "eleven thousand",
            "text: where did we go for the long weekend at the seaside?" to "whitby",
            "text: which tea do we both like?" to "smoky",
            "text: which neighbour can take the parcel?" to "adair",
            "text: which café did we meet at for coffee?" to "kafka",
            "text: which machine at the flat is broken?" to "dishwasher",
            "text: what did he leave hanging on the hook?" to "jacket",
            "text: when does our train leave?" to "8:15",
            "voice: where is the spare key?" to "flower pot",
            "voice: what is my niece called?" to "clara",
            "photo: the picture with the dog at the sea" to "dog",
            "photo: the photo of someone with a backpack" to "backpack",
            "call: what colour should the kitchen be?" to "kitchen green",
            "call: when is my dentist appointment?" to "dentist",
            "call: who needs a lift from the plane?" to "airport",
        )
    }
}
