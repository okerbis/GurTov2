package com.jarvis.glasses

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.jarvis.glasses.assist.*
import com.jarvis.glasses.assist.Daily.Op
import com.jarvis.glasses.vision.ColourProbe
import com.jarvis.glasses.vision.ProductReader
import java.nio.ByteBuffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DailyTest {
    @Test fun compareLabelPricesWithMatchingDimensions() {
        assertTrue(UnitPrice.compare("500 גרם ב־12 מול 750 גרם ב־15")!!.startsWith("השני"))
        assertTrue(UnitPrice.compare("1 קילו ב-20 מול 500 גרם ב-10")!!.contains("זהה"))
        assertTrue(UnitPrice.compare("500 מ״ל ב-3 מול 1 ליטר ב-7.50")!!.startsWith("הראשון"))
        assertTrue(UnitPrice.compare("3 יחידות ב 12 מול 1 ליטר ב 7")!!.contains("יחידות שונות"))
        assertTrue(UnitPrice.compare("3 יחידות ב 12 מול 5 יחידות ב 19,50")!!.contains("3.9"))
        assertNull(UnitPrice.compare("0 גרם ב-2 מול 1 גרם ב-2"))
        assertNull(UnitPrice.compare("500 גרם ב-2 מול -1 גרם ב-2"))
        assertNull(UnitPrice.compare("לא ברור"))
    }

    @Test fun spokenParkingAndRetrieval() {
        assertEquals(Daily(Op.PARK, "חניה", "בקומה שתיים ליד המעלית"), Daily.parse("ג׳רוויס, חניתי בקומה שתיים ליד המעלית."))
        assertEquals(Daily(Op.RECALL, "חניה"), Daily.parse("איפה חניתי?"))
        assertEquals(Daily(Op.RECALL, "חניה"), Daily.parse("איפה האוטו"))
        assertEquals("בקומה מינוס 2", Daily.parse("חניתי בקומה -2")!!.detail)
        assertEquals(Daily(Op.PARK, "חניה", "ליד שער 3"), Daily.parse("תזכור שחניתי ליד שער 3"))
    }

    @Test fun objectNotesAndPhotoAreDistinct() {
        assertEquals(Daily(Op.NOTE, "המטען", "במגירה"), Daily.parse("תזכור ששמתי את המטען במגירה"))
        assertEquals(Daily(Op.NOTE, "מפתח הרכב", "על השולחן"), Daily.parse("תזכור שהנחתי את מפתח הרכב על השולחן"))
        assertEquals(Daily(Op.RECALL, "המטען"), Daily.parse("איפה שמתי את המטען?"))
        assertEquals(Daily(Op.PHOTO, "מטען"), Daily.parse("שמור תמונה בשם מטען"))
        assertEquals(Daily(Op.RECALL, "מטען"), Daily.parse("הצג זיכרון מטען"))
    }

    @Test fun noIncidentalCameraStart() {
        for (q in listOf("אל תסרוק ברקוד", "אל תשמור תמונה בשם בית", "מה אם אני אגיד שמור צבע",
            "תזכיר לי לצלם זיכרון", "שמור תמונה בשם", "איפה המטען", "איזה צבע זה", "שמתי בעגלה חלב")) {
            assertNull(q, Daily.parse(q))
        }
        assertEquals(Op.SCAN, Daily.parse("סרוק ברקוד")?.op)
        assertEquals(Op.COMPARE, Daily.parse("זה אותו צבע?")?.op)
        assertEquals(Op.SAMPLE, Daily.parse("שמור צבע")?.op)
        assertEquals(Op.BATTERY, Daily.parse("כמה סוללה נשארה במשקפיים?")?.op)
    }

    @Test fun notesRoundTripAndNoPathInjection() {
        val note = Memory("מפתח","במגירה",42,null)
        val image = note.copy(photo="8178e784-bcf2-4189-a57b-33b935cde340.jpg")
        for (item in listOf(note, image)) assertEquals(item, Memory.decode(JSONObject(item.encode().toString())))
        assertNull(Memory.decode(note.copy(photo="../bad.jpg").encode()).photo)
        assertNull(Memory.decode(note.copy(photo="/sdcard/file.jpg").encode()).photo)
    }

    @Test fun cuesResumeAndStopAtEnds() {
        val sheet = CueSheet.from("  התחלה\n\nאמצע\nסוף ")!!
        assertEquals("התחלה", sheet.move(Op.FIRST).second)
        assertEquals(0, sheet.move(Op.BACK).first.index)
        val second = sheet.move(Op.NEXT).first
        assertEquals("אמצע", CueSheet.decode(second.encode()).move(Op.AGAIN).second)
        val last = second.move(Op.NEXT).first
        assertEquals(2, last.move(Op.NEXT).first.index)
        assertEquals("אמצע",last.move(Op.BACK).second)
        assertEquals("התחלה",last.move(Op.FIRST).second)
        assertNull(CueSheet.from("x".repeat(301)))
        assertNull(CueSheet.from("x\n".repeat(101)))
        assertTrue(CueSheet.decode("{}").lines.isEmpty())
        assertEquals(Op.NEXT, Daily.parse("השורה הבאה")?.op)
    }

    @Test fun recognisePrintedRetailCodes() {
        for ((kind, code) in listOf(BarcodeFormat.EAN_13 to "4006381333931",
            BarcodeFormat.UPC_A to "036000291452", BarcodeFormat.EAN_8 to "96385074")) {
            val matrix = MultiFormatWriter().encode(code, kind, 320, 240)
            val y = ByteArray(320*240) { if (matrix[it%320,it/320]) 16 else 235.toByte() }
            assertEquals(Products.canonical(code), ProductReader.scan(y,320,240))
        }
        assertNull(ProductReader.scan(ByteArray(320*240),320,240))
    }

    @Test fun rejectInvalidOrNonRetailData() {
        assertEquals("0036000291452", Products.canonical("036000291452"))
        for (invalid in listOf("4006381333930","123","https://example.com","0000000A","96385075")) assertFalse(Products.valid(invalid))
    }

    @Test fun onlyExplicitKnownProductCanBeChecked() {
        val list = ShoppingList().edit("חלב\nלחם")!!
        assertNull(Products.confirm(list,"חלב סויה"))
        val checked = Products.confirm(list,"חלב")!!
        assertEquals(2,list.pending.size)
        assertEquals(setOf("לחם"),checked.pending)
        assertNull(Products.confirm(checked,"חלב"))
    }

    @Test fun imageUsesVisibleCropAndChromaStrides() {
        val lum = ByteBuffer.allocate(12*8)
        for (i in 0..7) for (j in 0..7) lum.put(i*12+j, if(j<4) 16 else 235.toByte())
        val y = ColourProbe.Plane(lum,12,1)
        val uv = ColourProbe.Plane(ByteBuffer.wrap(ByteArray(64){128.toByte()}),12,2)
        val frame = ColourProbe.Frame(y,uv,uv,2,2,4,4,false,false)
        assertArrayEquals(byteArrayOf(16,16,235.toByte(),235.toByte()), frame.luminance().copyOf(4))
        assertArrayEquals(intArrayOf(0xff000000.toInt(),0xff000000.toInt(),-1,-1),frame.pixels().copyOf(4))
    }

    @Test fun colourComparisonLabelsBothSamples() {
        val red = ColourProbe.Sample(255,0,0)
        val white = ColourProbe.Sample(255,255,255)
        assertTrue(red.comparisonTo(white,true).contains("darker"))
        assertTrue(white.comparisonTo(red,false).contains("בהיר יותר"))
        assertTrue(red.comparisonTo(red,true).contains("similar brightness"))
    }
}
