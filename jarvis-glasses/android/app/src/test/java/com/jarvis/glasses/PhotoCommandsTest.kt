package com.jarvis.glasses

import com.jarvis.glasses.assist.Daily
import com.jarvis.glasses.camera.*
import com.jarvis.glasses.camera.PhotoAction.*
import com.jarvis.glasses.camera.PhotoCommand.*
import com.jarvis.glasses.camera.PhotoCommand.Slide.Op
import org.junit.Assert.*
import org.junit.Test

class PhotoCommandsTest {
    private fun check(expected: PhotoCommand?, vararg texts: String) = texts.forEach { assertEquals(it, expected, PhotoCommand.parse(it)) }

    @Test fun eventPhrasesCollectWithoutPresenting() {
        check(Collect("נובי גוד"), "התחל אלבום נובי גוד. תשמור את התמונות כדי שנציג אותן אחר כך בטלוויזיה")
        check(Count, "כמה תמונות צילמנו?")
        check(Finish, "סיים אירוע")
        check(Act(Save), "תשמור את זה בגלריה")
    }

    @Test fun shutter() {
        check(Shoot(), "צלם תמונה", "ג'רוויס צלם סטילס", "תצלם תמונה בבקשה", "צלם עוד תמונה", "צלם תמונה עכשיו.")
        check(Shoot(Save), "צלם תמונה ושמור בגלריה")
        check(Shoot(Colour), "צלם תמונה ותגיד לי מה הצבע")
        check(Shoot(PhotoAction.Album("נובי גוד")), "צלם תמונה ושמור באלבום נובי גוד")
    }
    @Test fun nextPicture() {
        check(Arm(Save), "את התמונה הבאה שמור בגלריה", "שמור את התמונה הבאה בגלריה", "תשמור את התמונה הבאה")
        check(Arm(PhotoAction.Album("נובי גוד")), "את התמונה הבאה שמור באלבום נובי גוד", "שמור את התמונה הבאה באלבום נובי גוד")
        check(Arm(Describe), "תאר את התמונה הבאה")
    }
    @Test fun currentPicture() {
        check(Act(PhotoAction.Album("נובי גוד")), "שמור באלבום נובי גוד", "תשמור אותה באלבום נובי גוד", "תוסיף לאלבום נובי גוד")
        check(Act(Colour), "מה הצבע של זה?", "איזה צבע זה")
        check(Act(Discard), "בטל", "מחק את התמונה", "אל תשמור")
        check(Act(Save), "שמור בגלריה", "שמור"); check(Act(Retake), "צלם שוב"); check(Act(Show), "תראה לי את התמונה")
        check(Yes, "כן"); check(No, "לא")
    }
    @Test fun albums() {
        check(Collect(null), "שמור תמונות כרגע כדי לשדר בטלוויזיה", "שמור תמונות מעכשיו", "התחל אלבום")
        check(Collect("נובי גוד"), "התחל אלבום נובי גוד", "תתחיל אלבום בשם נובי גוד")
        check(Finish, "סיים איסוף"); check(Pause, "השהה איסוף"); check(Resume, "המשך איסוף")
        check(RemoveLast, "מחק את התמונה האחרונה"); check(Count, "כמה תמונות צילמתי?")
        check(Present("נובי גוד"), "תציג את אלבום נובי גוד בטלוויזיה"); check(Present(null), "הצג את האלבום בטלוויזיה")
        check(Review("נובי גוד"), "תציג את אלבום נובי גוד")
        check(Slide(Op.NEXT), "התמונה הבאה"); check(Slide(Op.STOP), "עצור מצגת")
        check(null, "התחל אלבום " + "א".repeat(41))
    }
    @Test fun framing() {
        check(Frame(FramingPurpose.CHECK), "בדיקת כיוון"); check(Frame(FramingPurpose.VIDEO), "עזור לי לכוון לווידאו", "עזור לי לכוון לוידאו")
        check(Frame(FramingPurpose.SCAN), "עזור לי לכוון לברקוד"); check(null, "עזור לי לכוון את השעון")
    }
    @Test fun otherRequestsStayWhereTheyWere() {
        check(null, "שמור תמונה בשם מטען", "צלם מסך", "הצג את זה על מסך 2", "מה השעה", "תזכיר לי לשמור את התמונה בגלריה מחר",
            "שמור צבע", "מה חדש", "כן תמחק את הקובץ", "איפה הרכב", "עצור טיימר", "בטל את הטיימר", "התמונה הבאה של הלקוח חשובה")
        assertEquals(Daily.Op.PHOTO, Daily.parse("שמור תמונה בשם מטען")!!.op)
    }
}
