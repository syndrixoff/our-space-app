package app.pocketcalc.pet

/** When the pet's room is in daylight: 6:00 to 18:59 by the phone's clock. The rest of the app stays dark. */
object Daylight {
    const val FROM = 6
    const val UNTIL = 19

    fun isDay(hour: Int): Boolean = hour in FROM until UNTIL
}
