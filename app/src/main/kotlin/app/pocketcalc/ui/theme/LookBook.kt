package app.pocketcalc.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Every look, dark ones first. Each is a place or a thing two people share, not just a set of colours: it has its own
 * doodles (24 units across, drawn as strokes, like [InkIcons]), its own paper and its own weather.
 *
 * To add one: give it an [Look.id] nobody has, put it in [dark] or [light], and it shows up in Settings by itself.
 */
object LookBook {
    /** The first look: exactly the app as it was. */
    val Plum = Look(
        id = 0, name = "Plum Evening", tagline = "The one it all began with", light = false,
        night = Color(0xFF2A1B30), glass = Color(0xFF3A2942), high = Color(0xFF46314D), hero = Color(0xFF4A3450), divider = Color(0xFF4C3754),
        line = Color(0xFFFFF3EA), text = Color(0xFFFFF3EA), dim = Color(0xFFDCC6D6), faint = Color(0xFFA692A3),
        rose = Color(0xFFFF9DB0), mint = Color(0xFF7FD6CE), butter = Color(0xFFFFD27A), violet = Color(0xFFC6A2E8), peach = Color(0xFFF29457),
        sky = Color(0xFF7CC8FF), heart = Color(0xFFF0607F), mintText = Color(0xFF8FE0D8), danger = Color(0xFFFF8A96),
        ink = Color(0xFF3A1428), tealInk = Color(0xFF12383B), cream = Color(0xFFFFF8F1),
        doodle = Color(0xFF402C49), doodles = Doodles.PLUM, wall = Color(0xFFFBDCD2), rug = Color(0xFF4FA9AE),
    ).readable()

    private val LastShow = Look(
        id = 1, name = "Last Show", tagline = "Corner seats, large popcorn", light = false,
        ground = Ground.CURTAIN, air = Air.BEAM,
        night = Color(0xFF250D11), glass = Color(0xFF37161B), high = Color(0xFF4D2127), hero = Color(0xFF5E1C24), divider = Color(0xFF5A2C31),
        line = Color(0xFFFFEFD6), text = Color(0xFFFFF1DC), dim = Color(0xFFE3C2B0), faint = Color(0xFFB08C82),
        rose = Color(0xFFFFBE45), mint = Color(0xFF7FCFD6), butter = Color(0xFFFFE6A6), violet = Color(0xFFEFA0B4), peach = Color(0xFFF2805A),
        sky = Color(0xFF8FCBEA), heart = Color(0xFFF0545F), mintText = Color(0xFF9BDDE2), danger = Color(0xFFFF9288),
        ink = Color(0xFF34100F), cream = Color(0xFFFFF6E4),
        doodle = Color(0xFF451D22), doodleTint = Color(0xFF5E3A22), groundInk = Color(0xFF31121A), doodles = Doodles.CINEMA,
        wall = Color(0xFFF7D9B4), rug = Color(0xFFB2343F),
    ).readable()

    private val Terrace = Look(
        id = 2, name = "Terrace, 2 AM", tagline = "One bedsheet, a whole sky", light = false,
        air = Air.STARS,
        night = Color(0xFF10182E), glass = Color(0xFF1B2643), high = Color(0xFF283658), hero = Color(0xFF22335F), divider = Color(0xFF33426A),
        line = Color(0xFFF1EEDF), text = Color(0xFFF6F2E4), dim = Color(0xFFC3CBE0), faint = Color(0xFF8C98B8),
        rose = Color(0xFFFFAF87), mint = Color(0xFF8ACDEB), butter = Color(0xFFFFE190), violet = Color(0xFFBCB6F5), peach = Color(0xFFF08B62),
        sky = Color(0xFF8AC4FF), heart = Color(0xFFF5687D), mintText = Color(0xFFA1DAF3), danger = Color(0xFFFF9A9A),
        ink = Color(0xFF1C1733), cream = Color(0xFFFFF8E8),
        doodle = Color(0xFF223052), doodleTint = Color(0xFF4A4A4F), doodles = Doodles.TERRACE,
        wall = Color(0xFFDCE4F2), rug = Color(0xFF4A63A8),
    ).readable()

    private val FirstRain = Look(
        id = 3, name = "First Rain", tagline = "Paper boats and one umbrella", light = false,
        air = Air.RAIN,
        night = Color(0xFF15272B), glass = Color(0xFF20373B), high = Color(0xFF2E4A4E), hero = Color(0xFF22494F), divider = Color(0xFF375459),
        line = Color(0xFFEAF4EE), text = Color(0xFFF0F6EE), dim = Color(0xFFBFD3CE), faint = Color(0xFF8AA5A2),
        rose = Color(0xFFFFCB47), mint = Color(0xFF86D9BE), butter = Color(0xFFFFE28A), violet = Color(0xFFB7B9EE), peach = Color(0xFFF29562),
        sky = Color(0xFF8CCBEB), heart = Color(0xFFF26B73), mintText = Color(0xFF9CE3CB), danger = Color(0xFFFF9C93),
        ink = Color(0xFF14292C), cream = Color(0xFFFBF8E9),
        doodle = Color(0xFF254146), doodleTint = Color(0xFF4F5636), doodles = Doodles.RAIN,
        wall = Color(0xFFD9EAE2), rug = Color(0xFF2F8076),
    ).readable()

    private val Kaapi = Look(
        id = 4, name = "Filter Kaapi", tagline = "Two tumblers, extra strong", light = false,
        air = Air.STEAM,
        night = Color(0xFF23160F), glass = Color(0xFF342319), high = Color(0xFF493124), hero = Color(0xFF573A26), divider = Color(0xFF573D2E),
        line = Color(0xFFFBEBD5), text = Color(0xFFFCEFDD), dim = Color(0xFFDDC5AC), faint = Color(0xFFAD917A),
        rose = Color(0xFFEDB075), mint = Color(0xFFA6CC93), butter = Color(0xFFF8DDA0), violet = Color(0xFFD9ADC6), peach = Color(0xFFE98A56),
        sky = Color(0xFF9CC7D8), heart = Color(0xFFE9635B), mintText = Color(0xFFB7D9A6), danger = Color(0xFFFF9A85),
        ink = Color(0xFF2F180B), cream = Color(0xFFFFF5E3),
        doodle = Color(0xFF3B281C), doodleTint = Color(0xFF5A4024), doodles = Doodles.KAAPI,
        wall = Color(0xFFF3DDBF), rug = Color(0xFF6D9258),
    ).readable()

    private val FireflyJar = Look(
        id = 5, name = "Firefly Jar", tagline = "Caught, counted, let go", light = false,
        air = Air.FIREFLIES,
        night = Color(0xFF11201A), glass = Color(0xFF1B3027), high = Color(0xFF284336), hero = Color(0xFF1F4031), divider = Color(0xFF314D3F),
        line = Color(0xFFEFF3DF), text = Color(0xFFF2F6E4), dim = Color(0xFFC0D1BD), faint = Color(0xFF8BA38E),
        rose = Color(0xFFDDE874), mint = Color(0xFF7FD1A8), butter = Color(0xFFFFE58A), violet = Color(0xFFC2B0E6), peach = Color(0xFFEFA05F),
        sky = Color(0xFF8CCBD9), heart = Color(0xFFF07A6C), mintText = Color(0xFF97DDBA), danger = Color(0xFFFF9F8F),
        ink = Color(0xFF17281C), cream = Color(0xFFF9F9E6),
        doodle = Color(0xFF20392D), doodleTint = Color(0xFF4A5A2C), doodles = Doodles.FOREST,
        wall = Color(0xFFE2EBCB), rug = Color(0xFF3F7F5A),
    ).readable()

    private val LastBench = Look(
        id = 6, name = "Last Bench", tagline = "Your initials, still on the board", light = false,
        pen = Pen.CHALK, ground = Ground.SMUDGES, air = Air.TRACE,
        night = Color(0xFF262B2C), glass = Color(0xFF323839), high = Color(0xFF414949), hero = Color(0xFF363E3E), divider = Color(0xFF4C5554),
        line = Color(0xFFF1F2EA), text = Color(0xFFF5F5EE), dim = Color(0xFFCCD0CA), faint = Color(0xFF989F9B),
        rose = Color(0xFFF7B0BE), mint = Color(0xFFA2D5EA), butter = Color(0xFFF7E79A), violet = Color(0xFFCDB9EC), peach = Color(0xFFF5B183),
        sky = Color(0xFFA5CDF2), heart = Color(0xFFF47F92), mintText = Color(0xFFB4DFF0), danger = Color(0xFFFFA3A0),
        ink = Color(0xFF2B2226), cream = Color(0xFFFAF8EE),
        doodle = Color(0xFF3C4445), doodleTint = Color(0xFF57494E), groundInk = Color(0xFFF1F2EA), doodles = Doodles.CLASSROOM,
        wall = Color(0xFFDDE3DA), rug = Color(0xFF5B7C86),
    ).readable()

    private val Kolam = Look(
        id = 7, name = "Margazhi Kolam", tagline = "Red earth, white rice flour, 5 AM", light = false,
        ground = Ground.KOLAM, air = Air.TRACE,
        night = Color(0xFF46190F), glass = Color(0xFF58241A), high = Color(0xFF6D3225), hero = Color(0xFF63200F), divider = Color(0xFF7A4032),
        line = Color(0xFFFFF4E4), text = Color(0xFFFFF5E8), dim = Color(0xFFF2D0BB), faint = Color(0xFFCB9C87),
        rose = Color(0xFFFFB534), mint = Color(0xFFA5D38C), butter = Color(0xFFFFE4A3), violet = Color(0xFFF2A7B8), peach = Color(0xFFFF8A5C),
        sky = Color(0xFF9FD0DA), heart = Color(0xFFFF6B6B), mintText = Color(0xFFB8E0A0), danger = Color(0xFFFFAB9B),
        ink = Color(0xFF3B1209), cream = Color(0xFFFFF7E8),
        doodle = Color(0xFF66301F), doodleTint = Color(0xFF7D4A1E), groundInk = Color(0xFFFFF4E4), doodles = Doodles.KOLAM,
        wall = Color(0xFFF8DDB5), rug = Color(0xFFB8452F),
    ).readable()

    private val StrawberryMilk = Look(
        id = 8, name = "Strawberry Milk", tagline = "One carton, two straws", light = true, afterDark = 0,
        air = Air.PETALS,
        night = Color(0xFFFFEFED), glass = Color(0xFFFFFAF7), high = Color(0xFFFFD9DC), hero = Color(0xFFFFC4CD), divider = Color(0xFFF3C6CB),
        line = Color(0xFF6B2238), text = Color(0xFF4B1527), dim = Color(0xFF80485A), faint = Color(0xFF9E6E7C),
        rose = Color(0xFFFF93A6), roseText = Color(0xFFC7304F), mint = Color(0xFF3FA08C), butter = Color(0xFFFFDC7C), violet = Color(0xFFB07AD0), peach = Color(0xFFEE7B4A),
        sky = Color(0xFF4F9AD0), heart = Color(0xFFE8405F), mintText = Color(0xFF1A6B5C), danger = Color(0xFFC22A44),
        ink = Color(0xFF3A0E1E), tealInk = Color(0xFF07211C), cream = Color(0xFFFFFAF7),
        doodle = Color(0xFFFBD3D5), doodleTint = Color(0xFFF7AFBB), doodles = Doodles.MILKBAR,
        wall = Color(0xFFFFDCDD), rug = Color(0xFF6DBBA9),
    ).readable()

    private val AirMail = Look(
        id = 9, name = "By Air Mail", tagline = "Letters that take eleven days", light = true, afterDark = 2,
        pen = Pen.NIB, ground = Ground.AIRMAIL, air = Air.PLANE,
        night = Color(0xFFF1E8D3), glass = Color(0xFFFCF7EA), high = Color(0xFFE2D6BA), hero = Color(0xFFE6DBC0), divider = Color(0xFFD6C8A8),
        line = Color(0xFF22315A), text = Color(0xFF1D2949), dim = Color(0xFF4F5872), faint = Color(0xFF777C8C),
        rose = Color(0xFFF08E79), roseText = Color(0xFFB23A2C), mint = Color(0xFF4C86C2), butter = Color(0xFFF7D889), violet = Color(0xFF8C7CC4), peach = Color(0xFFD9803F),
        sky = Color(0xFF4C86C2), heart = Color(0xFFCF3C36), mintText = Color(0xFF285D97), danger = Color(0xFFB32C28),
        ink = Color(0xFF1B1630), tealInk = Color(0xFF0B1328), cream = Color(0xFFFCF7EA),
        doodle = Color(0xFFDDD0B2), doodleTint = Color(0xFFE3B7A2), groundInk = Color(0xFFD9604F), doodles = Doodles.POST,
        wall = Color(0xFFEADFC4), rug = Color(0xFF3F6FA8),
    ).readable()

    private val Marina = Look(
        id = 10, name = "Marina, 6 PM", tagline = "Sundal, kites, salty hair", light = true, afterDark = 2,
        ground = Ground.WAVES, air = Air.TIDE,
        night = Color(0xFFE2F1EC), glass = Color(0xFFF8FCF6), high = Color(0xFFC5E3DD), hero = Color(0xFFFFD9A6), divider = Color(0xFFB4D6D0),
        line = Color(0xFF17464F), text = Color(0xFF123A43), dim = Color(0xFF3D646A), faint = Color(0xFF66858A),
        rose = Color(0xFFFF9C82), roseText = Color(0xFFBC4128), mint = Color(0xFF2F9A9B), butter = Color(0xFFFFD36E), violet = Color(0xFF8A86CF), peach = Color(0xFFE98638),
        sky = Color(0xFF3E93C4), heart = Color(0xFFE24B53), mintText = Color(0xFF12696D), danger = Color(0xFFB83228),
        ink = Color(0xFF10262E), tealInk = Color(0xFF04191C), cream = Color(0xFFFCF9EE),
        doodle = Color(0xFFBFDDD7), doodleTint = Color(0xFFF3C3A0), groundInk = Color(0xFFCFE6E0), doodles = Doodles.BEACH,
        wall = Color(0xFFFCE3BD), rug = Color(0xFF3B9DA3),
    ).readable()

    private val MangoSeason = Look(
        id = 11, name = "Mango Season", tagline = "Juice down to the elbow", light = true, afterDark = 7,
        pen = Pen.PAPER, air = Air.LEAVES,
        night = Color(0xFFFFE9A6), glass = Color(0xFFFFF7DA), high = Color(0xFFFFD56B), hero = Color(0xFFFFC43A), divider = Color(0xFFEFCB6C),
        line = Color(0xFF4A2A08), text = Color(0xFF3E2407), dim = Color(0xFF6A4A1F), faint = Color(0xFF85683A),
        rose = Color(0xFFFF9B4A), roseText = Color(0xFFAF4710), mint = Color(0xFF5A9A40), butter = Color(0xFFCFE27C), violet = Color(0xFFBC7AA3), peach = Color(0xFFDF6A2A),
        sky = Color(0xFF3F8FA8), heart = Color(0xFFDB3F33), mintText = Color(0xFF2F6420), danger = Color(0xFFAD2A1B),
        ink = Color(0xFF331A05), tealInk = Color(0xFF122405), cream = Color(0xFFFFF7DA),
        doodle = Color(0xFFF7D37C), doodleTint = Color(0xFFCFCB72), doodles = Doodles.MANGO,
        wall = Color(0xFFFFE8A8), rug = Color(0xFF6FA24B),
    ).readable()

    private val RoughNote = Look(
        id = 12, name = "Rough Note", tagline = "Page 46, nothing about physics", light = true, afterDark = 6,
        pen = Pen.BIRO, ground = Ground.RULED, air = Air.TRACE,
        night = Color(0xFFFBFAF2), glass = Color(0xFFFFFFFF), high = Color(0xFFE1E7F8), hero = Color(0xFFEDF1FC), divider = Color(0xFFD3DAEE),
        line = Color(0xFF2B3F9E), text = Color(0xFF1E2D70), dim = Color(0xFF4C5890), faint = Color(0xFF747EA6),
        rose = Color(0xFFFF94B9), roseText = Color(0xFFC42E67), mint = Color(0xFF3B9B76), butter = Color(0xFFFFF07A), violet = Color(0xFF8E7BDB), peach = Color(0xFFE8803C),
        sky = Color(0xFF4A8FD6), heart = Color(0xFFE23B55), mintText = Color(0xFF1E6E50), danger = Color(0xFFC0263B),
        ink = Color(0xFF1A1A45), tealInk = Color(0xFF051C14), cream = Color(0xFFFFFFFF),
        doodle = Color(0xFFD5DBF1), doodleTint = Color(0xFFF6C5D6), groundInk = Color(0xFFD9E3F5), doodles = Doodles.NOTEBOOK,
        wall = Color(0xFFE6ECFB), rug = Color(0xFFE58AAA),
    ).readable()

    private val LaundryDay = Look(
        id = 13, name = "Laundry Day", tagline = "Whose sock is this", light = true, afterDark = 3,
        pen = Pen.FELT, ground = Ground.GINGHAM, air = Air.BUBBLES,
        night = Color(0xFFDFECFA), glass = Color(0xFFF7FBFF), high = Color(0xFFC0DAF4), hero = Color(0xFFABCDF0), divider = Color(0xFFB4CFEA),
        line = Color(0xFF1D3C63), text = Color(0xFF17304F), dim = Color(0xFF3C5172), faint = Color(0xFF6A7E9B),
        rose = Color(0xFF93B8F8), roseText = Color(0xFF2E5CB8), mint = Color(0xFF2F9C8C), butter = Color(0xFFFFDC6B), violet = Color(0xFFA47CD4), peach = Color(0xFFEA7C4E),
        sky = Color(0xFF3E8FD4), heart = Color(0xFFE4506C), mintText = Color(0xFF11645A), danger = Color(0xFFB92D42),
        ink = Color(0xFF0F1D38), tealInk = Color(0xFF041D19), cream = Color(0xFFF9FCFF),
        doodle = Color(0xFFBDD5EE), doodleTint = Color(0xFFF0C9B4), groundInk = Color(0xFFD0E3F7), doodles = Doodles.LAUNDRY,
        wall = Color(0xFFD5E7F8), rug = Color(0xFFF0B45A),
    ).readable()

    private val Malli = Look(
        id = 14, name = "Malli Poo", tagline = "Jasmine by the arm's length", light = true, afterDark = 5,
        air = Air.PETALS,
        night = Color(0xFFEAF0DE), glass = Color(0xFFFBFDF4), high = Color(0xFFD1DFBC), hero = Color(0xFFBBD09F), divider = Color(0xFFC3D3AC),
        line = Color(0xFF274021), text = Color(0xFF20351B), dim = Color(0xFF425639), faint = Color(0xFF6F8166),
        rose = Color(0xFFC9A8EE), roseText = Color(0xFF7544B0), mint = Color(0xFF5B9A55), butter = Color(0xFFFFD98A), violet = Color(0xFFA57BD8), peach = Color(0xFFEB8042),
        sky = Color(0xFF4795B8), heart = Color(0xFFDD4A6E), mintText = Color(0xFF296126), danger = Color(0xFFB0303A),
        ink = Color(0xFF1C1430), tealInk = Color(0xFF0B2009), cream = Color(0xFFFBFDF4),
        doodle = Color(0xFFCBDAB6), doodleTint = Color(0xFFCDBFE0), doodles = Doodles.JASMINE,
        wall = Color(0xFFE4EDD0), rug = Color(0xFF9A7CC8),
    ).readable()

    private val SundayComics = Look(
        id = 15, name = "Sunday Comics", tagline = "You read the bubbles, I do the voices", light = true, afterDark = 1,
        pen = Pen.COMIC, ground = Ground.HALFTONE, air = Air.POP,
        night = Color(0xFFFFF6E0), glass = Color(0xFFFFFFFF), high = Color(0xFFBFE8F5), hero = Color(0xFFFFD83A), divider = Color(0xFFE6D9B4),
        line = Color(0xFF17151A), text = Color(0xFF17151A), dim = Color(0xFF4B4650), faint = Color(0xFF77717A),
        rose = Color(0xFFFF7467), roseText = Color(0xFFC02A20), mint = Color(0xFF2A97CC), butter = Color(0xFFFFE14D), violet = Color(0xFF9B78DA), peach = Color(0xFFF07F2E),
        sky = Color(0xFF2A97CC), heart = Color(0xFFE9323F), mintText = Color(0xFF0B638F), danger = Color(0xFFBF1E2A),
        ink = Color(0xFF17101A), cream = Color(0xFFFFFFFF),
        doodle = Color(0xFFEFDDB0), doodleTint = Color(0xFFF7B9A6), groundInk = Color(0xFFFFC9B8), doodles = Doodles.COMICS,
        wall = Color(0xFFFFE27A), rug = Color(0xFF2A97CC),
    ).readable()

    val dark: List<Look> = listOf(Plum, LastShow, Terrace, FirstRain, Kaapi, FireflyJar, LastBench, Kolam)
    val light: List<Look> = listOf(StrawberryMilk, AirMail, Marina, MangoSeason, RoughNote, LaundryDay, Malli, SundayComics)
    val all: List<Look> = dark + light

    /** The look with this [id], or the first one for an id from some other version. */
    fun of(id: Int): Look = all.firstOrNull { it.id == id } ?: Plum
}
