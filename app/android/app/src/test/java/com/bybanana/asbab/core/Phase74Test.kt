package com.bybanana.asbab.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase74Test {
    @Test
    fun shortcutsDefaultsOldFormatAndLimits() {
        assertEquals(10, Bubble.shortcuts(null).size)
        val old = Bubble.shortcuts(JSONArray("""[{"id":"tutup","on":true},{"id":"chat","on":true},{"id":"kamera","on":false},{"id":"lampu"}]"""))
        assertEquals(listOf("halaman:chat", "telefon:lampu"), old.map { it.key })
        val many = JSONArray((0 until 14).map { """{"jenis":"arahan","id":"a$it","teks":"a$it"}""" }.joinToString(",", "[", "]"))
        assertEquals(10, Bubble.shortcuts(many).size)
        val bad = Bubble.shortcuts(JSONArray("""[{"jenis":"halaman","id":"chat"},{"jenis":"halaman","id":"chat"},{"jenis":"halaman","id":"palsu"},{"jenis":"jahat","id":"x"}]"""))
        assertEquals(listOf("halaman:chat"), bad.map { it.key })
        assertEquals("#/project/p1/subjek/s1", Bubble.route(Bubble.Shortcut("subjek", "p1/s1", "x", projectId = "p1", subjectId = "s1")))
        assertNull(Bubble.route(Bubble.Shortcut("telefon", "kamera", "Kamera")))
    }

    @Test
    fun tangkapMergesReadsWithoutRepeatsOrSecrets() {
        val t = Tangkap.merge(listOf("Kelas English\nJumaat 10:00", "Jumaat 10:00\nKod OTP anda 123456\nBawa buku"))
        assertEquals("Kelas English\nJumaat 10:00\nBawa buku", t)
    }

    @Test
    fun tangkapParsesItemsWithQuotes() {
        val items = Tangkap.parse("""Ini: [{"kind":"jadual","title":"Kelas English","date":"2026-12-01","time":"10:00","petikan":"Kelas English 1/12 10am"},{"kind":"rosak","title":"x"},{"kind":"belanja","title":"Kopi","amount":5}]""", "2026-11-28")
        assertEquals(2, items.size)
        assertEquals("Kelas English 1/12 10am", items[0].petikan)
        assertEquals("2026-11-28", items[1].date)
        assertEquals(5.0, items[1].amount!!, 0.001)
    }

    @Test
    fun tangkapOwnBrainFindsDatesAndTimes() {
        val items = Tangkap.ownBrain("Mesyuarat kelab 2/12 3.30 petang\nHai apa khabar\nJumpa esok 9:00", "2026-11-28")
        assertEquals(2, items.size)
        assertEquals("2026-12-02", items[0].date)
        assertEquals("15:30", items[0].time)
        assertEquals("2026-11-29", items[1].date)
        assertTrue(items[0].petikan.startsWith("Mesyuarat"))
    }
}
