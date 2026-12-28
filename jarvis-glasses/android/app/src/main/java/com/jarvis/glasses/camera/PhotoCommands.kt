package com.jarvis.glasses.camera

import com.jarvis.glasses.vision.ColourProbe
import com.jarvis.glasses.voice.Hebrew

/** What can be done with one captured picture. */
internal sealed interface PhotoAction {
    data object Save : PhotoAction
    data class Album(val name: String) : PhotoAction
    data object Describe : PhotoAction
    data object Colour : PhotoAction
    data object Show : PhotoAction
    data object Retake : PhotoAction
    data object Discard : PhotoAction
}

internal val PhotoAction.he: String get() = when (this) {
    PhotoAction.Save -> "לשמור בגלריה"
    is PhotoAction.Album -> "לשמור באלבום $name"
    PhotoAction.Describe -> "לתאר את התמונה"
    PhotoAction.Colour -> "לבדוק צבע"
    PhotoAction.Show -> "להציג בטלפון"
    PhotoAction.Retake -> "לצלם שוב"
    PhotoAction.Discard -> "למחוק"
}

/** A narrow local grammar for the camera. Whether a phrase applies depends on the state, see CameraDesk.heard. */
internal sealed interface PhotoCommand {
    /** Take one picture now, optionally with what to do with it. */
    data class Shoot(val action: PhotoAction? = null) : PhotoCommand
    data class Arm(val action: PhotoAction) : PhotoCommand
    data class Act(val action: PhotoAction) : PhotoCommand
    data object Yes : PhotoCommand
    data object No : PhotoCommand
    data class Collect(val name: String?) : PhotoCommand
    data object Pause : PhotoCommand
    data object Resume : PhotoCommand
    data object Finish : PhotoCommand
    data object Count : PhotoCommand
    data object RemoveLast : PhotoCommand
    data class Review(val name: String?) : PhotoCommand
    data class Present(val name: String?) : PhotoCommand
    data class Slide(val op: Op) : PhotoCommand { enum class Op { NEXT, PREVIOUS, PAUSE, RESUME, STOP } }
    data class Frame(val purpose: FramingPurpose) : PhotoCommand

    companion object {
        const val MAX_NAME = 40
        private val wake = Regex("""^(?:ג'?א?רוויס|jarvis) """)
        private val shoot = Regex("""(?:תצלם|צלם)(?: לי)?(?: עוד)? (?:תמונה|סטילס)(?: אחת)?(?: עכשיו)?(?: בבקשה)?|take a (?:photo|picture)""")
        private val shootWith = Regex("""(?:תצלם|צלם)(?: לי)?(?: עוד)? (?:תמונה|סטילס) (?:ו|ואז )(.+)""")
        private val next = "(?:התמונה|הצילום) (?:הבאה|הבא)"
        private val armFirst = Regex("""את $next (.+)""")
        private val armLast = Regex("""((?:תשמור|שמור|תוסיף|הוסף|תאר|תתאר|תציג|הצג|תראה לי)) את $next(?: (.+))?""")
        private val album = Regex("""(?:(?:תשמור|שמור|תוסיף|הוסף|תכניס|הכנס)(?: (?:אותה|אותו|את זה|את התמונה))?|תשמור|שמור) (?:באלבום|לאלבום) (.+)""")
        private val saves = setOf("שמור בגלריה", "תשמור בגלריה", "שמור", "תשמור", "שמור אותה", "תשמור אותה", "שמור אותה בגלריה",
            "תשמור אותה בגלריה", "תשמור את זה בגלריה", "שמור את התמונה", "תשמור את התמונה", "שמור את התמונה בגלריה", "תשמור את התמונה בגלריה", "שמור את זה בגלריה", "לגלריה", "save it")
        private val describes = setOf("תאר", "תתאר", "תאר את התמונה", "תתאר את התמונה", "תאר לי את התמונה", "תתאר לי את התמונה", "תאר אותה",
            "מה רואים בתמונה", "מה יש בתמונה", "מה אתה רואה", "מה רואים")
        private val colours = setOf("זהה צבע", "תזהה צבע", "בדוק צבע", "תבדוק צבע", "תגיד לי מה הצבע", "מה הצבע", "תגיד לי את הצבע", "תגיד את הצבע")
        private val shows = setOf("הצג", "תציג", "הצג אותה", "תציג אותה", "הצג את התמונה", "תציג את התמונה", "תראה לי", "תראה לי את התמונה", "תראה אותה")
        private val retakes = setOf("צלם שוב", "תצלם שוב", "צלם מחדש", "תצלם מחדש", "צילום חוזר", "עוד פעם")
        private val drops = setOf("מחק", "תמחק", "מחק אותה", "תמחק אותה", "מחק את התמונה", "תמחק את התמונה", "אל תשמור", "אל תשמור אותה",
            "בטל", "תבטל", "ביטול", "בטל את התמונה", "בטל את הצילום", "זרוק אותה")
        private val collect = Regex("""(?:התחל|תתחיל|פתח|תפתח|צור|תיצור)(?: לי)? (?:אלבום|איסוף)(?: תמונות)?(?: (?:בשם )?(.+))?""")
        private val collectNow = Regex("""(?:שמור|תשמור|אסוף|תאסוף) (?:את ה)?תמונות (?:כרגע|מעכשיו|עכשיו)(?: (?:כדי|בשביל) (?:לשדר|להציג|להקרין)(?: אותן)?(?: אחר כך)?(?: (?:בטלוויזיה|בטלויזיה|על הטלוויזיה))?)?""")
        private const val TV = "(?:בטלוויזיה|בטלויזיה|על הטלוויזיה|על הטלויזיה|על המסך)"
        private val present = Regex("""(?:תציג|הצג|תשדר|שדר|תקרין|הקרן) את (?:ה)?אלבום(?: (.+?))? $TV""")
        private val laterTv = Regex(""" (?:ו?ת?שמור (?:את ה)?תמונות )?(?:כדי|בשביל) (?:שנציג|להציג|לשדר|להקרין)(?: אותן)?(?: אחר כך)? $TV$""")
        private val review = Regex("""(?:תציג|הצג|תראה|הראה|פתח|תפתח)(?: לי)? את (?:ה)?אלבום(?: (.+))?""")
        private val framing = Regex("""(?:בדיקת כיוון|בדוק כיוון|תבדוק כיוון|עזור לי לכוון|תעזור לי לכוון)(?: (.+))?""")

        private fun name(raw: String?): String? = raw?.trim()?.removePrefix("בשם ")?.trim()?.take(MAX_NAME + 1)?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME }

        /** A picture instruction on its own. */
        fun action(t: String): PhotoAction? = when {
            t in saves -> PhotoAction.Save
            t in describes -> PhotoAction.Describe
            t in colours || ColourProbe.asked(t) -> PhotoAction.Colour
            t in shows -> PhotoAction.Show
            t in retakes -> PhotoAction.Retake
            t in drops -> PhotoAction.Discard
            else -> album.matchEntire(t)?.let { name(it.groupValues[1]) }?.let { PhotoAction.Album(it) }
        }

        fun parse(input: String): PhotoCommand? {
            val t = Hebrew.normalize(input).replaceFirst(wake, "")
            if (shoot.matches(t)) return Shoot()
            shootWith.matchEntire(t)?.let { m -> action(m.groupValues[1])?.takeIf { armable(it) }?.let { return Shoot(it) } }
            armFirst.matchEntire(t)?.let { m -> action(m.groupValues[1])?.takeIf { armable(it) }?.let { return Arm(it) } }
            armLast.matchEntire(t)?.let { m ->
                val tail = m.groupValues[2]
                action(if (tail.isEmpty()) m.groupValues[1].removeSuffix(" לי") else "${m.groupValues[1]} $tail")?.takeIf { armable(it) }?.let { return Arm(it) }
            }
            when (t) {
                "כן", "מאשר", "שלח", "תשלח", "כן שלח", "yes" -> return Yes
                "לא", "לא תודה", "no" -> return No
                "השהה איסוף", "תשהה איסוף", "עצור רגע את האיסוף", "הפסק רגע את האיסוף", "השהה את האיסוף" -> return Pause
                "המשך איסוף", "תמשיך איסוף", "המשך את האיסוף", "תמשיך את האיסוף", "תמשיך לאסוף" -> return Resume
                "סיים אירוע", "סיים איסוף", "תסיים איסוף", "סיים את האיסוף", "תסיים את האיסוף", "עצור איסוף", "סיים אלבום", "סיים את האלבום", "סגור אלבום" -> return Finish
                "כמה תמונות", "כמה תמונות יש", "כמה תמונות יש באלבום", "כמה תמונות באלבום", "כמה תמונות צילמתי", "כמה תמונות צילמנו", "כמה תמונות אספתי" -> return Count
                "מחק את התמונה האחרונה", "תמחק את התמונה האחרונה", "הסר את התמונה האחרונה", "תסיר את התמונה האחרונה", "מחק אחרונה" -> return RemoveLast
                "התמונה הבאה", "תמונה הבאה", "השקופית הבאה", "שקופית הבאה" -> return Slide(Slide.Op.NEXT)
                "התמונה הקודמת", "תמונה קודמת", "השקופית הקודמת", "שקופית קודמת" -> return Slide(Slide.Op.PREVIOUS)
                "השהה מצגת", "תשהה מצגת", "עצור רגע את המצגת", "השהה את המצגת" -> return Slide(Slide.Op.PAUSE)
                "המשך מצגת", "תמשיך מצגת", "המשך את המצגת", "תמשיך את המצגת" -> return Slide(Slide.Op.RESUME)
                "עצור מצגת", "תעצור מצגת", "סיים מצגת", "סגור מצגת", "עצור את המצגת", "תעצור את המצגת", "סיים את המצגת" -> return Slide(Slide.Op.STOP)
                "הצג אלבומים", "תציג אלבומים", "האלבומים שלי" -> return Review(null)
            }
            if (collectNow.matches(t)) return Collect(null)
            // A spoken event instruction can combine the album name and the later TV intent.
            // Starting collection must never start the presentation.
            collect.matchEntire(t.replace(laterTv, ""))?.let { m ->
                val raw = m.groupValues[1]
                return if (raw.isBlank()) Collect(null) else name(raw)?.let { Collect(it) }
            }
            present.matchEntire(t)?.let { return Present(name(it.groupValues[1])) }
            review.matchEntire(t)?.let { return Review(name(it.groupValues[1])) }
            framing.matchEntire(t)?.let { m ->
                val what = m.groupValues[1]
                return Frame(when {
                    what.isBlank() -> FramingPurpose.CHECK
                    "וידאו" in what || "סרטון" in what -> FramingPurpose.VIDEO
                    "צבע" in what -> FramingPurpose.COLOUR
                    "ברקוד" in what -> FramingPurpose.SCAN
                    "תמונה" in what || "צילום" in what || "סטילס" in what -> FramingPurpose.PHOTO
                    else -> return null
                })
            }
            return action(t)?.let { Act(it) }
        }

        fun armable(a: PhotoAction) = a != PhotoAction.Retake && a != PhotoAction.Discard
    }
}
