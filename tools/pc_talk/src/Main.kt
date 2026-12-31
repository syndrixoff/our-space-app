import app.pocketcalc.pet.LfmTalk
import com.google.ai.edge.litertlm.*
import java.io.File
import java.util.concurrent.CountDownLatch
import org.json.JSONObject

/**
 * Asks a model the talks of couples it never learned from, with the prompt and settings the app uses:
 *   ./gradlew -p tools/pc_talk run --args="<model file> <talks.jsonl> <answers.jsonl> [CPU|GPU] [part/of]"
 * The processor is the default: the graphics card failed to load a model on the PC this was written on.
 * Every question comes after the written answers to the ones before it, so all models are asked exactly the same.
 */
fun main(args: Array<String>) {
    val (model, talks, out) = args
    val backend = if (args.getOrNull(3) == "GPU") Backend.GPU() else Backend.CPU()
    // "0/3" is the first of three parts, to run side by side: every third talk.
    val (part, of) = (args.getOrNull(4) ?: "0/1").split("/").map(String::toInt)
    Engine.setNativeMinLogSeverity(LogSeverity.ERROR)
    val cache = File("tools/pc_talk/build/cache/${File(model).nameWithoutExtension}-$part").apply { mkdirs() }
    val engine = Engine(EngineConfig(modelPath = model, backend = backend, maxNumTokens = 2048, cacheDir = cache.path))
    engine.initialize()
    File(out).delete()
    File(talks).readLines().forEachIndexed { row, line ->
        if (row % of != part) return@forEachIndexed
        val talk = JSONObject(line)
        val said = talk.getJSONArray("messages").let { m -> List(m.length()) { m.getJSONObject(it).run { getString("role") to getString("content") } } }
        for (at in talk.getInt("fixed") until said.size) {
            if (said[at].first != "assistant") continue
            val words = said[at - 1].second
            val fixed = LfmTalk.fixedAnswer(words)
            val began = System.nanoTime()
            var first = 0L
            val answer = fixed ?: ask(engine, said.subList(0, at - 1), words, 7 + at) { if (first == 0L) first = System.nanoTime() - began }
            File(out).appendText(
                JSONObject().put("row", row).put("at", at).put("said", words).put("answer", answer).put("wanted", said[at].second)
                    .put("fixed", fixed != null).put("firstMs", first / 1_000_000).put("ms", (System.nanoTime() - began) / 1_000_000).toString() + "\n",
            )
        }
    }
    engine.close()
}

/** As LfmModel.talk in the app does it. */
private fun ask(engine: Engine, before: List<Pair<String, String>>, words: String, seed: Int, onFirst: () -> Unit): String {
    val config = ConversationConfig(
        systemInstruction = Contents.of(before.first().second),
        initialMessages = before.drop(1).map { (who, text) -> if (who == "user") Message.user(text) else Message.model(text) },
        samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.7, seed = seed),
        maxOutputToken = 80,
        thinkingConfig = ThinkingConfig(false),
    )
    return engine.createConversation(config).use { talk ->
        val over = CountDownLatch(1)
        val raw = StringBuilder()
        var failed: Throwable? = null
        talk.sendMessageStream(Contents.of(words), object : MessageCallback {
            override fun onMessage(message: Message) {
                if (message.toString().isNotEmpty()) onFirst()
                raw.append(message.toString())
            }
            override fun onDone() = over.countDown()
            override fun onError(throwable: Throwable) { failed = throwable; over.countDown() }
        })
        over.await()
        failed?.let { throw it }
        LfmTalk.tidy(raw.toString(), true, "Mochi").first
    }
}
