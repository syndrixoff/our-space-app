package app.pocketcalc.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPreviewTest {
    @Test
    fun findsTheLinkWithoutTheSentenceAroundIt() {
        assertEquals("https://films.org/a?b=1", LinkPreview.linkIn("this one (https://films.org/a?b=1)."))
        assertEquals("https://en.wikipedia.org/wiki/Eros_(film)", LinkPreview.linkIn("https://en.wikipedia.org/wiki/Eros_(film)"))
        assertNull(LinkPreview.linkIn("http://films.org and films.org"))
    }

    @Test
    fun neverAsksAnythingButAPublicHttpsSite() {
        for (link in listOf(
            "http://films.org/", "https://127.0.0.1/", "https://192.168.1.1/admin", "https://[::1]/", "https://localhost/", "https://router.lan/",
            "https://printer.local/", "https://abcdef.onion/", "https://films.org:8443/", "https://me:secret@films.org/", "file:///etc/hosts", "https://intranet/",
        )) assertNull(link, LinkPreview.place(link))
        assertNull(LinkPreview.follow("https://films.org/") { LinkPreview.Answer.Elsewhere("http://192.168.1.1/") })
        assertNull("no end to it", LinkPreview.follow("https://films.org/") { LinkPreview.Answer.Elsewhere("/again") })
    }

    @Test
    fun aRequestCannotBeEndedEarly() {
        assertNull(LinkPreview.place("https://films.org/a\r\nHost: other.org"))
        assertNull(LinkPreview.place("https://films.org/a b"))
        assertEquals("/caf%C3%A9", LinkPreview.place("https://films.org/café")?.path)
    }

    @Test
    fun readsWhatThePageCallsItself() {
        val page = LinkPreview.read(
            "https://www.films.org/a",
            """<html><head><title>Old</title><meta content='Tom &amp; "Ann" &#8211; a film' property='og:title'><meta name="description" content="Two people,
 one umbrella."></head>""",
        )!!
        assertEquals("films.org", page.site)
        assertEquals("Tom & \"Ann\" – a film", page.title)
        assertEquals("Two people, one umbrella.", page.about)
        assertNull(LinkPreview.read("https://films.org", "<html></html>"))
    }

    @Test
    fun followsAMoveAndKeepsTheLinkThatWasSent() {
        val seen = LinkPreview.follow("https://films.org/a") { place ->
            if (place.path == "/a") LinkPreview.Answer.Elsewhere("/b") else LinkPreview.Answer.Page("<title>B</title>")
        }
        assertEquals("https://films.org/a", seen?.link)
        assertEquals("B", seen?.title)
    }

    @Test
    fun whatThePartnerSendsIsCheckedAgain() {
        val sent = LinkPreview("https://films.org/a", "films.org", "A film", "About it").json("id")
        assertTrue(sent.toString().length < 4_096)
        assertEquals("films.org", LinkPreview.from(sent)?.site)
        assertNull(LinkPreview.from(JSONObject().put("link", "https://10.0.0.1/").put("title", "x")))
        val turned = LinkPreview.from(JSONObject().put("link", "https://films.org/").put("title", "\u202Eabc\u0000" + "x".repeat(500)))!!
        assertFalse('\u202E' in turned.title)
        assertTrue(turned.title.length <= 121)
    }
}
