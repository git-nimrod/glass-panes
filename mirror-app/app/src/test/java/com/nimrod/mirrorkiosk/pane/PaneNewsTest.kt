package com.nimrod.mirrorkiosk.pane

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** PaneNews gives the player's own answers for the shared news, rss and countdown cases (the expected answers are made by the player). */
class PaneNewsTest {
    private fun resource(name: String) = Json.parse(File(javaClass.classLoader!!.getResource("pane/$name")!!.toURI()).readText()).obj()
    private val c = resource("news.cases.json")
    private val want = resource("news.expected.json")["results"].obj()

    @Test fun headlinesThatReadInAGlance() {
        c["quick"].list().map { it.obj() }.forEachIndexed { i, q ->
            assertEquals("quick $i ${q["t"]}", want["quick"].list()[i], PaneNews.quick(q.str("t")!!, q.num("max")!!.toInt()))
        }
    }

    @Test fun whichGroupOfStoriesShows() {
        c["pages"].list().map { it.obj() }.forEachIndexed { i, p ->
            assertEquals("page $i", (want["pages"].list()[i] as Double).toInt(),
                PaneNews.newsPage(p.num("count")!!.toInt(), p.num("per")!!.toInt(), p.num("minutes")!!, p.num("now")!!.toLong()))
        }
    }

    @Test fun howOldAStoryIs() {
        c["ages"].list().map { it.obj() }.forEachIndexed { i, a ->
            assertEquals("age $i", want["ages"].list()[i], PaneNews.storyAge(a.num("seconds"), a.num("now")!!.toLong()))
        }
    }

    @Test fun theRssPick() {
        val items = c["titles_for_feeds"].list().map { it.obj() }
        c["feeds"].list().map { it.obj() }.forEachIndexed { i, f ->
            assertEquals("feed $i", want["feeds"].list()[i], PaneNews.feedStories(items, f["o"].obj()).map { it["title"] })
        }
    }

    @Test fun countdownDays() {
        c["targets"].list().map { it.obj() }.forEachIndexed { i, t ->
            val d = t["today"].list().map { (it as Double).toInt() }
            val today = Triple(d[0], d[1], d[2])
            val r = PaneNews.nextTarget(t.str("target"), today)
            val got = r?.let { listOf(it.first.toDouble(), it.second.toDouble(), it.third.toDouble(), PaneNews.daysBetween(today, it).toDouble()) }
            assertEquals("target $i", want["targets"].list()[i], got)
        }
        c["words"].list().map { it.obj() }.forEachIndexed { i, w ->
            val (big, small) = PaneNews.countdownWords(w.num("days")!!.toInt(), w.str("label")!!)
            assertEquals("words $i", want["words"].list()[i], listOf(big, small))
        }
    }
}
