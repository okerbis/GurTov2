# Daily 0.6.4 camera work: what was built

Evidence words: **automated** (host tests), **simulated** (emulator with synthetic input), **open** (needs the glasses).

## CAM-01 Video that shows one still
Hypotheses, from reading the code, not proven on hardware: pictures were dropped or mistimed on the way to the file, and the
preview and the file could stop at different stages without saying so. The recorder now writes every arriving picture with its
own arrival time, and ends with a reason: user, limit, lost link, no pictures, vision off. The report button copies counters per
stage. Files: `vision/AvcClip`, `ClipRecorder`, `GlassesClip`, `glasses/LensMooVideo`, `ui/GlassesVideoActivity`.

## CAM-02 Framing
Tools > בדיקת כיוון, or say "בדיקת כיוון". Whole live frame, a cross in the centre, a dashed square where colour is sampled.
Direction cues only for one printed code. For any other object the screen says that it cannot know, and the user confirms by eye.
Approval is for one capture, lasts at most 60 seconds and ends when a PC approval arrives. Calibration is off by default, is stored
as two offsets on the phone and changes only the colour sample, not photos, video or barcodes.

## CAM-03 Stills
Home button תמונה, Tools, or "צלם תמונה".
* Before: "את התמונה הבאה שמור בגלריה" (one picture, 2 minutes).
* During: "שמור באלבום נובי גוד", "מה הצבע של זה?", "בטל".
* After: one question, 30 seconds, then the picture is deleted.

Every action carries the picture id. A late arrival after cancel is deleted. Pictures are only in memory until saved. Describe asks
before sending to the PC. If the camera refuses, a button offers a picture from the live view, marked as lower quality.

## CAM-04 Shutter key
Settings: key test, learn, remove, and a mode that ends after 30 minutes, on disconnect, on Stop or when vision is off. Android does
not say which device sent a media key. If anything but the glasses could have sent it, JARVIS asks before taking the picture.
Media keys are ignored for photos while music plays. The physical photo button may never reach the phone: open.

## CAM-05 Albums and TV
"התחל אלבום נובי גוד", then every picture is saved without questions, with a count. Collecting ends after 10 idle minutes, on
disconnect or on restart. The album stays. Limits: 50 albums, 300 pictures each, 100 MB kept free.

TV: choose pictures, choose a screen, approve the PC's question. The PC checks id, order, size and SHA-256 of every picture and shows
nothing until all arrived. It clears the screen on stop, lost phone, lost monitor, closed viewer or after 30 minutes. Up to 60
pictures. It never falls back to another screen. The TV must be a monitor of the PC. There is no direct casting.

Protocol v1 additions: `features.slideshow` in `welcome`, commands `slideshow.begin`, `slideshow.image`, `slideshow.control`.

## בדיקות קצרות על המכשיר
1. וידאו (C06, C07): צלם שעון או יד זזה 10 שניות. בדוק תנועה במסך ובגלריה. אם קפא, לחץ ״העתקת דוח קצר״.
2. כיוון (C13 עד C16): כוון לברקוד מודפס מקרוב ומרחוק. בדוק שהקול מכוון לצד הנכון.
3. תמונה (C17 עד C19): צלם בלי הוראה, צלם אחרי ״את התמונה הבאה שמור בגלריה״, ודבר בזמן ההעברה.
4. לחיצה (C20): הגדרות, בדיקת לחיצות. רשום מה מופיע לכל סוג לחיצה, גם עם מוזיקה ומסך נעול.
5. אלבום (C21, C22): צלם עשר תמונות ממוספרות במצב טיסה עם Bluetooth דולק. בדוק סדר ומספר.
6. טלוויזיה (C23, C24): דחה פעם אחת, אשר פעם אחת, ואז נתק את הטלוויזיה באמצע.
7. מעברים (C25): וידאו, תמונה, צבע, תמונה, ואז ניתוק באמצע העברה.
