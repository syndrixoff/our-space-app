package app.pocketcalc.pet

import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import java.io.File
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Talks to Mochi about invented couples, with the app's own prompt (LfmTalk). Reads talk_cases.jsonl from the app's
 * files folder and writes talk_<model>.jsonl beside it. Arguments: model=OMNI|SMALL, backend=GPU|CPU, examples=true|false,
 * from=0 and count=32 to run it in parts (a part that doesn't start at 0 adds to the file).
 * sees=true loads the picture part of such a file too.
 * path=<file> name=<name> tries any other LiteRT-LM file from that folder, thinking off; tools/try_models.sh does this.
 */
@RunWith(AndroidJUnit4::class)
class LfmTalkDeviceTest {
    @OptIn(ExperimentalApi::class)
    @Test
    fun bothPartnersTalkToHer() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val which = Lfm.valueOf(args.getString("model") ?: "SMALL")
        val examples = args.getString("examples") != "false"
        val folder = context.getExternalFilesDir(null)!!
        val cases = File(folder, "talk_cases.jsonl")
        assumeTrue("push talk_cases.jsonl first", cases.canRead())
        val path = args.getString("path")
        val file = if (path != null) File(folder, path).takeIf { it.canRead() } else LfmFile.ready(context, which)
        assertNotNull("model missing", file)
        ExperimentalFlags.enableBenchmark = true
        val loading = SystemClock.elapsedRealtime()
        val backends = args.getString("backend")?.let(::listOf) ?: if (path != null) listOf("GPU", "CPU") else listOf("GPU")
        val model = LfmModel.load(context, file!!, which, backends, noThinking = path != null || which == Lfm.BIG, sees = args.getString("sees")?.toBoolean() ?: (path == null)) ?: throw AssertionError("it doesn't load", LfmModel.loadFailure)
        val loadMs = SystemClock.elapsedRealtime() - loading
        val out = File(folder, "talk_${args.getString("name") ?: "${which}_${if (examples) "examples" else "plain"}"}.jsonl")
        val from = args.getString("from")?.toInt() ?: 0
        if (from == 0) out.delete()
        for (line in cases.readLines().drop(from).take(args.getString("count")?.toInt() ?: Int.MAX_VALUE)) {
            val case = JSONObject(line)
            val you = case.getString("you")
            val partner = case.getString("partner")
            val rows = case.getJSONArray("chat")
            val chat = (0 until rows.length()).map { rows.getJSONObject(it).run { ChatLine(getBoolean("me"), getLong("at"), getString("text")) } }
            val system = LfmTalk.system("Mochi", "bunny", you, partner, chat, case.getLong("now"), ZoneOffset.UTC)
            val before = (if (examples) LfmTalk.examples(partner) else emptyList()).toMutableList()
            val said = case.getJSONArray("say")
            val answers = JSONArray()
            for (i in 0 until said.length()) {
                val words = said.getString(i)
                val began = SystemClock.elapsedRealtime()
                val fixed = LfmTalk.fixedAnswer(words)
                val answer = fixed ?: model.talk(system, before, words, "Mochi", 7 + i)
                model.lastFailure?.let { throw AssertionError("no conversation on ${model.backend}", it) }
                answers.put(
                    JSONObject().put("said", words).put("mochi", answer ?: JSONObject.NULL).put("fixed", fixed != null)
                        .apply {
                            if (fixed == null) model.lastCount?.let {
                                put("read", it.lastPrefillTokenCount).put("readPerS", it.lastPrefillTokensPerSecond)
                                put("written", it.lastDecodeTokenCount).put("writtenPerS", it.lastDecodeTokensPerSecond).put("ttftMs", it.timeToFirstTokenInSecond * 1000)
                            }
                        }
                        .put("firstMs", if (fixed != null) 0 else model.lastFirstMs).put("ms", SystemClock.elapsedRealtime() - began),
                )
                if (answer != null) before += Said(words, answer)
            }
            out.appendText(JSONObject().put("id", case.getString("id")).put("you", you).put("talk", answers)
                .put("backend", model.backend).put("loadMs", loadMs).put("mb", Debug.getPss() / 1024).toString() + "\n")
        }
        model.close()
    }

    /** Looks at every .jpg in the mind folder (MindDeviceTest) with the app's own question; writes see_<name>.jsonl. Arguments: model, path, name, as above. */
    @OptIn(ExperimentalApi::class)
    @Test
    fun looksAtPictures() {
        val args = InstrumentationRegistry.getArguments()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val which = Lfm.valueOf(args.getString("model") ?: "SMALL")
        val folder = context.getExternalFilesDir(null)!!
        val pictures = File(folder, "mind").listFiles { f -> f.extension == "jpg" }.orEmpty().sortedBy { it.name }
        assumeTrue("push pictures first", pictures.isNotEmpty())
        val path = args.getString("path")
        val file = if (path != null) File(folder, path).takeIf { it.canRead() } else LfmFile.ready(context, which)
        assertNotNull("model missing", file)
        ExperimentalFlags.enableBenchmark = true
        val loading = SystemClock.elapsedRealtime()
        val model = LfmModel.load(context, file!!, which, noThinking = path != null) ?: throw AssertionError("it doesn't load", LfmModel.loadFailure)
        val loadMs = SystemClock.elapsedRealtime() - loading
        val out = File(folder, "see_${args.getString("name") ?: which.name}.jsonl")
        out.delete()
        for (picture in pictures) {
            val jpeg = app.pocketcalc.media.Photos.prepare(context, android.net.Uri.fromFile(picture))!!.jpeg
            // Twice: the first look also warms the picture part up.
            repeat(2) { round ->
                val began = SystemClock.elapsedRealtime()
                val seen = model.see(jpeg)
                model.lastFailure?.let { throw AssertionError("no conversation on ${model.backend}", it) }
                val row = JSONObject().put("picture", picture.name).put("round", round + 1).put("seen", seen ?: JSONObject.NULL)
                    .put("firstMs", model.lastFirstMs).put("ms", SystemClock.elapsedRealtime() - began)
                model.lastCount?.let {
                    row.put("read", it.lastPrefillTokenCount).put("readPerS", it.lastPrefillTokensPerSecond)
                        .put("written", it.lastDecodeTokenCount).put("writtenPerS", it.lastDecodeTokensPerSecond)
                }
                out.appendText(row.put("backend", model.backend).put("loadMs", loadMs).put("mb", Debug.getPss() / 1024).toString() + "\n")
            }
        }
        model.close()
    }
}
