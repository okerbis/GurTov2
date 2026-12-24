package com.jarvis.glasses

import com.jarvis.glasses.assist.ShoppingList
import org.junit.Assert.*
import org.junit.Test

class ShoppingListTest {
    @Test fun shopAcrossSessions() {
        val first = ShoppingList().command("תוסיף חלב לרשימת הקניות")!!.first
        val second = first.command("ג׳רוויס, תוסיף לרשימת הקניות גבינה לבנה")!!.first
        val third = second.command("שמתי בעגלה חלב")!!.first
        val restored = ShoppingList.decode(third.encode())
        assertEquals("נשאר לקנות גבינה לבנה.", restored.command("מה נשאר לקנות?")!!.second)
        assertEquals(listOf("גבינה לבנה"), restored.pending.toList())
        assertEquals(2, restored.command("תוסיף חלב לרשימת הקניות")!!.first.pending.size)
    }

    @Test fun noGuessesOrUnrelatedCommands() {
        val list = ShoppingList().edit("חלב סויה, חלב שקדים")!!
        assertEquals(list, list.command("שמתי בעגלה חלב")!!.first)
        assertEquals(list, list.command("מה חסר בעגלה?")!!.first)
        assertNull(list.command("אל תוסיף חלב לרשימת הקניות"))
        assertNull(list.command("תזכיר לי לקנות חלב"))
        assertNull(list.command("איזה צבע זה"))
    }

    @Test fun editsPreserveChecksAndAllowCorrections() {
        val list = ShoppingList().edit("חלב\nלחם\nלחם")!!.mark("חלב", true)
        assertEquals(listOf("לחם"), list.pending.toList())
        val next = list.edit("גבינה;חלב")!!
        assertEquals(listOf("גבינה"), next.pending.toList())
        assertTrue(next.mark("חלב", false).pending.contains("חלב"))
        assertEquals(0, next.edit("")!!.items.size)
        assertNull(next.edit("x".repeat(65)))
    }
}
