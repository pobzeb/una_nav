package com.relevantidea.watchnav

/**
 * How the route map is drawn: the watch's 64 colours (2 bits per channel) on
 * black. The route is cyan, the user white, the next turn yellow and the
 * destination red, so the map avoids those. Kept identical to the reference
 * renderer in tools/maptiles/maptiles.py.
 */
object MapStyle {
    /** Tile colour from 2-bit levels (0..3): bits 5-4 blue, 3-2 green, 1-0 red. */
    fun colour(r: Int, g: Int, b: Int): Int = (b shl 4) or (g shl 2) or r

    val BLACK = colour(0, 0, 0)
    val WATER = colour(0, 0, 1)
    val GREEN = colour(0, 1, 0)
    val BUILDING = colour(1, 1, 1)
    val RAIL = colour(1, 1, 1)
    val PATH = colour(2, 1, 1)
    val MINOR = colour(2, 2, 2)
    val MAJOR = colour(3, 2, 0)

    /** A line [widthM] wide (never under [minPx] pixels), hidden at scales coarser than [maxMpp]; higher [order] on top. */
    data class LineStyle(val colour: Int, val widthM: Double, val minPx: Int, val maxMpp: Double, val order: Int)

    data class AreaStyle(val colour: Int, val maxMpp: Double, val order: Int)

    /**
     * The coarsest scale the style is tuned for. The overview of a long route can be coarser
     * still: there, what shows at this scale keeps showing, instead of the map going blank.
     */
    const val COARSEST_MPP = 32.0

    /** Whether something hidden at scales coarser than [maxMpp] is drawn at [mpp]. */
    fun visible(maxMpp: Double, mpp: Double): Boolean = minOf(mpp, COARSEST_MPP) <= maxMpp

    val LINES: Map<Pair<String, String>, LineStyle> = mapOf(
        ("highway" to "motorway") to LineStyle(MAJOR, 16.0, 2, 32.0, 60),
        ("highway" to "trunk") to LineStyle(MAJOR, 14.0, 2, 32.0, 59),
        ("highway" to "primary") to LineStyle(MAJOR, 12.0, 2, 32.0, 58),
        ("highway" to "motorway_link") to LineStyle(MAJOR, 8.0, 1, 8.0, 57),
        ("highway" to "trunk_link") to LineStyle(MAJOR, 8.0, 1, 8.0, 57),
        ("highway" to "primary_link") to LineStyle(MAJOR, 8.0, 1, 8.0, 57),
        ("highway" to "secondary") to LineStyle(MINOR, 11.0, 2, 32.0, 55),
        ("highway" to "secondary_link") to LineStyle(MINOR, 7.0, 1, 8.0, 54),
        ("highway" to "tertiary") to LineStyle(MINOR, 9.0, 1, 32.0, 53),
        ("highway" to "tertiary_link") to LineStyle(MINOR, 6.0, 1, 8.0, 52),
        ("highway" to "residential") to LineStyle(MINOR, 6.0, 1, 16.0, 50),
        ("highway" to "unclassified") to LineStyle(MINOR, 6.0, 1, 16.0, 50),
        ("highway" to "living_street") to LineStyle(MINOR, 5.0, 1, 8.0, 49),
        ("highway" to "pedestrian") to LineStyle(MINOR, 5.0, 1, 8.0, 49),
        ("highway" to "road") to LineStyle(MINOR, 5.0, 1, 8.0, 49),
        ("highway" to "service") to LineStyle(MINOR, 3.0, 1, 4.0, 48),
        ("highway" to "track") to LineStyle(PATH, 3.0, 1, 8.0, 45),
        ("highway" to "cycleway") to LineStyle(PATH, 2.0, 1, 8.0, 45),
        ("highway" to "footway") to LineStyle(PATH, 2.0, 1, 4.0, 44),
        ("highway" to "path") to LineStyle(PATH, 2.0, 1, 8.0, 44),
        ("highway" to "bridleway") to LineStyle(PATH, 2.0, 1, 4.0, 44),
        ("highway" to "steps") to LineStyle(PATH, 2.0, 1, 4.0, 44),
        ("railway" to "rail") to LineStyle(RAIL, 3.0, 1, 32.0, 40),
        ("railway" to "light_rail") to LineStyle(RAIL, 2.0, 1, 8.0, 40),
        ("railway" to "tram") to LineStyle(RAIL, 2.0, 1, 4.0, 40),
        ("waterway" to "river") to LineStyle(WATER, 15.0, 2, 32.0, 20),
        ("waterway" to "canal") to LineStyle(WATER, 8.0, 1, 16.0, 19),
        ("waterway" to "stream") to LineStyle(WATER, 3.0, 1, 8.0, 18),
    )

    /** Area styles; ("building", "*") is any building other than building=no. */
    val AREAS: Map<Pair<String, String>, AreaStyle> = mapOf(
        ("natural" to "water") to AreaStyle(WATER, 32.0, 10),
        ("waterway" to "riverbank") to AreaStyle(WATER, 32.0, 10),
        ("landuse" to "reservoir") to AreaStyle(WATER, 32.0, 10),
        ("landuse" to "basin") to AreaStyle(WATER, 32.0, 10),
        ("natural" to "wood") to AreaStyle(GREEN, 32.0, 5),
        ("landuse" to "forest") to AreaStyle(GREEN, 32.0, 5),
        ("leisure" to "park") to AreaStyle(GREEN, 32.0, 6),
        ("leisure" to "nature_reserve") to AreaStyle(GREEN, 32.0, 4),
        ("leisure" to "golf_course") to AreaStyle(GREEN, 32.0, 6),
        ("landuse" to "grass") to AreaStyle(GREEN, 16.0, 6),
        ("landuse" to "meadow") to AreaStyle(GREEN, 16.0, 6),
        ("landuse" to "recreation_ground") to AreaStyle(GREEN, 16.0, 6),
        ("landuse" to "cemetery") to AreaStyle(GREEN, 16.0, 6),
        ("natural" to "scrub") to AreaStyle(GREEN, 16.0, 5),
        ("natural" to "grassland") to AreaStyle(GREEN, 16.0, 5),
        ("building" to "*") to AreaStyle(BUILDING, 2.0, 30),
    )

    private val LINE_KEYS = listOf("highway", "railway", "waterway")
    private val AREA_KEYS = listOf("natural", "waterway", "landuse", "leisure")

    fun lineStyle(tags: Map<String, String>): LineStyle? {
        for (key in LINE_KEYS) {
            val value = tags[key] ?: continue
            LINES[key to value]?.let { return it }
        }
        return null
    }

    fun areaStyle(tags: Map<String, String>): AreaStyle? {
        val building = tags["building"]
        if (building != null && building != "no") return AREAS["building" to "*"]
        for (key in AREA_KEYS) {
            val value = tags[key] ?: continue
            AREAS[key to value]?.let { return it }
        }
        return null
    }
}
