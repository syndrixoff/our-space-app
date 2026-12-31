package app.pocketcalc.disguise.satella

/** A small real catalogue, so the lookup is a working part of the solar system cover and not a code screen in costume. */
object MinorPlanets {
    data class Entry(val number: Int, val name: String, val about: String)

    /** The longest number that can be typed: as long as the longest secret code. */
    const val MAX_DIGITS = 12

    private val all = listOf(
        Entry(1, "Ceres", "Dwarf planet in the asteroid belt, about 940 km across. Found in 1801."),
        Entry(2, "Pallas", "Third-largest body in the asteroid belt, about 510 km across."),
        Entry(3, "Juno", "Main-belt asteroid, about 250 km across. Found in 1804."),
        Entry(4, "Vesta", "Brightest asteroid seen from Earth, about 525 km across."),
        Entry(5, "Astraea", "Main-belt asteroid found in 1845."),
        Entry(6, "Hebe", "Main-belt asteroid found in 1847."),
        Entry(7, "Iris", "Bright main-belt asteroid found in 1847."),
        Entry(10, "Hygiea", "Fourth-largest asteroid, about 430 km across."),
        Entry(16, "Psyche", "Metal-rich asteroid, the target of NASA's Psyche spacecraft."),
        Entry(21, "Lutetia", "Visited by Rosetta in 2010."),
        Entry(243, "Ida", "Has a small moon, Dactyl. Seen by Galileo in 1993."),
        Entry(253, "Mathilde", "Dark asteroid visited by NEAR Shoemaker in 1997."),
        Entry(433, "Eros", "Near-Earth asteroid. NEAR Shoemaker landed on it in 2001."),
        Entry(588, "Achilles", "First Jupiter trojan found, in 1906."),
        Entry(951, "Gaspra", "First asteroid seen up close, by Galileo in 1991."),
        Entry(2060, "Chiron", "First centaur found, orbiting between Saturn and Uranus."),
        Entry(3200, "Phaethon", "Source of the Geminid meteor shower."),
        Entry(4179, "Toutatis", "Tumbling near-Earth asteroid."),
        Entry(25143, "Itokawa", "Hayabusa brought grains of it to Earth in 2010."),
        Entry(50000, "Quaoar", "Ringed dwarf planet candidate beyond Neptune."),
        Entry(65803, "Didymos", "Its moon Dimorphos was struck by NASA's DART in 2022."),
        Entry(90377, "Sedna", "Distant body on an orbit of more than 10,000 years."),
        Entry(90482, "Orcus", "Trans-Neptunian object with a moon, Vanth."),
        Entry(99942, "Apophis", "Passes close to Earth on 13 April 2029."),
        Entry(101955, "Bennu", "OSIRIS-REx returned a sample of it in 2023."),
        Entry(134340, "Pluto", "Dwarf planet visited by New Horizons in 2015."),
        Entry(136108, "Haumea", "Egg-shaped dwarf planet with a ring."),
        Entry(136199, "Eris", "Dwarf planet a little heavier than Pluto."),
        Entry(136472, "Makemake", "Dwarf planet in the Kuiper belt."),
        Entry(162173, "Ryugu", "Hayabusa2 returned a sample of it in 2020."),
        Entry(486958, "Arrokoth", "Farthest object visited so far, by New Horizons in 2019."),
    ).associateBy { it.number }

    fun find(typed: String): Entry? = typed.toLongOrNull()?.takeIf { it in 1..Int.MAX_VALUE }?.let { all[it.toInt()] }
}
