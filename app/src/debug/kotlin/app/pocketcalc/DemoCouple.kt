package app.pocketcalc

import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import app.pocketcalc.chat.Messenger
import app.pocketcalc.data.MessageStore
import app.pocketcalc.data.Session
import app.pocketcalc.media.Waveform
import app.pocketcalc.pet.Care
import app.pocketcalc.pet.PetEvent
import app.pocketcalc.pet.PetNotes
import app.pocketcalc.pet.Hidden
import app.pocketcalc.pet.Species
import app.pocketcalc.together.Kinds
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Debug builds only: an invented couple, for the pictures and the film. It fills an unlocked space that isn't paired yet;
 * a paired one is left alone. Nothing here is sent to anyone.
 *
 *     adb shell am broadcast -n app.pocketcalc.debug/app.pocketcalc.DemoCouple --es do seed
 *     … --es do say --es text "On my way" --ez me false
 *     … --es do typing
 */
class DemoCouple : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Session.isUnlocked) return
        val app = context.applicationContext
        val waiting = goAsync()
        Thread {
            try {
                val chat = Session.messenger(app)
                val store = Session.store(app)
                val demo = store.meta(MARK) != null
                when (intent.getStringExtra("do")) {
                    "seed" -> if (chat.partner() == null) seed(store, chat)
                    "say" -> if (demo) say(store, chat, intent.getStringExtra("text").orEmpty(), intent.getBooleanExtra("me", false))
                    "typing" -> if (demo) live(chat, typing = true)
                    "here" -> if (demo) live(chat, typing = false)
                    "care" -> if (demo) care(store, chat, Care.of(intent.getStringExtra("text")) ?: Care.HUG)
                    "mood" -> if (demo) {
                        share(store, System.currentTimeMillis(), false, Kinds.MOOD, JSONObject().put("day", LocalDate.now().toString()).put("mood", "😄"))
                        bump(chat, "_shared")
                    }
                }
            } finally {
                waiting.finish()
            }
        }.start()
    }

    private fun seed(store: MessageStore, chat: Messenger) {
        val now = System.currentTimeMillis()
        val today = LocalDate.now()
        val db = store.db
        store.setMeta(MARK, "1")
        store.setMeta("my_name", "Bean")
        store.setMeta("contact_name", "Sunny")
        db.insert("partner", null, ContentValues().apply {
            put("singleton", 1)
            put("device_id", UUID.randomUUID().toString())
            put("registration_id", 4242)
            // Nobody's address: it has the right length and leads nowhere.
            put("onion", "a".repeat(55) + "d.onion")
            put("auth_key", Random.nextBytes(32))
            put("identity_key", Random.nextBytes(33))
            put("verified", 1)
            put("paired_at", now - 400 * DAY)
        })
        val lines = listOf(
            Triple(60 * 26L, false, "Found the little cinema you kept talking about"),
            Triple(60 * 26L - 1, true, "The one with the red seats??"),
            Triple(60 * 26L - 2, false, "The one with the red seats."),
            Triple(94L, true, "Survived the meeting. Barely."),
            Triple(92L, false, "Proud of you! Soup is on when you get home"),
            Triple(90L, true, "You're my favourite person"),
            Triple(41L, false, "Look what the sky is doing"),
            Triple(36L, true, "Save me a spot next to you"),
            Triple(12L, false, "Already did"),
        )
        for ((minutes, mine, text) in lines) message(store, now - minutes * MIN, mine, text)
        val sky = sky()
        media(store, now - 40 * MIN, false, "photo", jpeg(sky), 0, sky.width, sky.height, "")
        val wave = Waveform.encode(List(160) { i -> (abs(sin(i / 7.0)) * abs(sin(i / 23.0 + 1)) + 0.08).toFloat() })
        media(store, now - 30 * MIN, true, "voice", ByteArray(64), 14_000, 0, 0, wave)

        fun day(d: LocalDate) = JSONObject().put("day", d.toString())
        share(store, now - 399 * DAY, true, Kinds.SINCE, JSONObject().put("date", today.minusDays(823).toString()))
        val mine = listOf("😊", "😄", "😐", "😄", "😊", "😄", "😊")
        val theirs = listOf("😄", "😊", "😊", "😄", "😄", "😊")
        for (i in 6 downTo 0) {
            share(store, now - i * DAY - HOUR, true, Kinds.MOOD, day(today.minusDays(i.toLong())).put("mood", mine[6 - i]))
            if (i > 0) share(store, now - i * DAY - HOUR, false, Kinds.MOOD, day(today.minusDays(i.toLong())).put("mood", theirs[6 - i]))
        }
        fun date(title: String, on: LocalDate, yearly: Boolean) =
            share(store, now - 30 * DAY, true, Kinds.DATE, JSONObject().put("title", title).put("date", on.toString()).put("yearly", yearly))
        date("Trip to the sea", today.plusDays(12), false)
        date("The day we met", today.minusDays(823), true)
        share(store, now - 5 * DAY, false, Kinds.LETTER, JSONObject().put("text", "For a day that needs it.").put("opens", today.plusDays(2).toString()))
        val list = listOf("See the northern lights" to false, "Learn to make ramen" to true, "Sleep under the stars" to false)
        for ((text, done) in list) {
            val id = share(store, now - 20 * DAY, true, Kinds.BUCKET, JSONObject().put("text", text))
            if (done) share(store, now - 3 * DAY, false, Kinds.BUCKET_DONE, JSONObject().put("of", id).put("done", true))
        }
        share(store, now - HOUR, false, PetNotes.NOTE, PetNotes.data(Hidden.NOTE, "Look in your coat pocket"))
        db.execSQL(
            "INSERT OR REPLACE INTO places(who, lat, lon, accuracy, battery, at, until) VALUES('partner', ?, ?, 12, 74, ?, ?)",
            arrayOf<Any>(38.7223, -9.1393, now, now + 6 * HOUR),
        )
        pet(store, PetEvent(UUID.randomUUID().toString(), now - 20 * DAY, true, Care.ADOPT, Species.BUNNY, "Mochi"))
        // Twenty days of looking after her, by both.
        for (days in 19 downTo 0) for ((i, care) in listOf(Care.FEED, Care.PLAY, Care.HUG, Care.FEED, Care.PLAY, Care.HUG).withIndex()) {
            pet(store, PetEvent(UUID.randomUUID().toString(), now - days * DAY - (12 - 2 * i) * HOUR, (i + days) % 2 == 0, care, null, null))
        }
        live(chat, typing = false)
        for (flow in listOf("_changes", "_shared", "_pet", "_places")) bump(chat, flow)
    }

    /** The partner looks after Mochi, and she shows it. */
    @Suppress("UNCHECKED_CAST")
    private fun care(store: MessageStore, chat: Messenger, care: Care) {
        val event = PetEvent(UUID.randomUUID().toString(), System.currentTimeMillis(), false, care, null, null)
        pet(store, event)
        bump(chat, "_pet")
        val field = Messenger::class.java.getDeclaredField("_partnerPet").apply { isAccessible = true }
        (field.get(chat) as MutableSharedFlow<PetEvent>).tryEmit(event)
    }

    private fun pet(store: MessageStore, event: PetEvent) {
        store.db.insert("pet_events", null, ContentValues().apply {
            put("id", event.id)
            put("at", event.at)
            put("by_me", if (event.byMe) 1 else 0)
            put("care", event.care.id)
            put("species", event.species?.id)
            put("name", event.name)
        })
    }

    private fun say(store: MessageStore, chat: Messenger, text: String, mine: Boolean) {
        live(chat, typing = false)
        message(store, System.currentTimeMillis(), mine, text)
        bump(chat, "_changes")
    }

    private fun message(store: MessageStore, at: Long, mine: Boolean, text: String, id: String = UUID.randomUUID().toString(), kind: String? = null) {
        store.db.insert("messages", null, ContentValues().apply {
            put("sent_at", at)
            if (!mine) put("received_at", at + 1500)
            put("from_me", if (mine) 1 else 0)
            put("body", text)
            put("media", 0)
            put("kind", kind)
            put("fingerprint", id)
            put("uid", id)
            put("status", if (mine) "seen" else "received")
        })
    }

    private fun media(store: MessageStore, at: Long, mine: Boolean, kind: String, data: ByteArray, ms: Long, width: Int, height: Int, wave: String) {
        val id = UUID.randomUUID().toString()
        store.db.insert("attachments", null, ContentValues().apply {
            put("uid", id)
            put("kind", kind)
            put("duration_ms", ms)
            put("width", width)
            put("height", height)
            put("wave", wave)
            put("data", data)
        })
        message(store, at, mine, if (kind == "voice") "Voice message" else "Photo", id, kind)
    }

    private fun share(store: MessageStore, at: Long, mine: Boolean, kind: String, data: JSONObject): String {
        val id = UUID.randomUUID().toString()
        store.db.insert("shared", null, ContentValues().apply {
            put("id", id)
            put("at", at)
            put("by_me", if (mine) 1 else 0)
            put("kind", kind)
            put("data", data.toString())
        })
        return id
    }

    /** As if the partner's phone had just said that it is here, or typing. */
    private fun live(chat: Messenger, typing: Boolean) {
        Messenger::class.java.getDeclaredMethod("hearLive", ByteArray::class.java).apply { isAccessible = true }
            .invoke(chat, JSONObject().put("active", true).put("typing", typing).toString().encodeToByteArray())
    }

    @Suppress("UNCHECKED_CAST")
    private fun bump(chat: Messenger, flow: String) {
        val field = Messenger::class.java.getDeclaredField(flow).apply { isAccessible = true }
        (field.get(chat) as MutableStateFlow<Long>).let { it.value += 1 }
    }

    /** A drawn evening sky over the sea. */
    private fun sky(): Bitmap {
        val w = 1080
        val h = 810
        val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val horizon = h * 0.62f
        paint.shader = LinearGradient(0f, 0f, 0f, horizon, intArrayOf(0xFF3A2C6B.toInt(), 0xFFB45A93.toInt(), 0xFFFF9E7A.toInt(), 0xFFFFD79A.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w.toFloat(), horizon, paint)
        paint.shader = RadialGradient(w * 0.62f, horizon - 60f, 420f, 0xCCFFF2C4.toInt(), 0x00FFF2C4, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w.toFloat(), horizon, paint)
        paint.shader = null
        paint.color = 0xFFFFF6DA.toInt()
        canvas.drawCircle(w * 0.62f, horizon - 60f, 58f, paint)
        paint.shader = LinearGradient(0f, horizon, 0f, h.toFloat(), 0xFFE58B86.toInt(), 0xFF2C2355.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, horizon, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        val random = Random(7)
        repeat(70) {
            val y = horizon + 6 + random.nextFloat() * (h - horizon)
            val half = (14 + random.nextFloat() * 70) * (0.5f + (y - horizon) / (h - horizon))
            paint.color = (((1 - (y - horizon) / (h - horizon)) * 150).toInt() shl 24) or 0xFFE9B8
            val x = w * 0.62f + (random.nextFloat() - 0.5f) * 220
            canvas.drawRoundRect(x - half, y, x + half, y + 5, 3f, 3f, paint)
        }
        repeat(5) { layer ->
            val y = 90f + layer * 62
            paint.color = ((40 + layer * 14) shl 24) or 0xFFD9D0
            val cloud = Path().apply {
                moveTo(-20f, y)
                for (x in 0..w + 40 step 20) lineTo(x.toFloat(), y + (sin(x / 130.0 + layer * 2.1) * 16 + sin(x / 47.0 + layer) * 6).toFloat())
                for (x in w + 40 downTo 0 step 20) lineTo(x.toFloat(), y + 20 + (sin(x / 170.0 + layer * PI) * 12).toFloat())
                close()
            }
            canvas.drawPath(cloud, paint)
        }
        return picture
    }

    private fun jpeg(picture: Bitmap): ByteArray = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()

    private companion object {
        const val MARK = "demo_couple"
        const val MIN = 60_000L
        const val HOUR = 60 * MIN
        const val DAY = 24 * HOUR
    }
}
