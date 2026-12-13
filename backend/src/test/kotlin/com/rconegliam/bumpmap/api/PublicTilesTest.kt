package com.rconegliam.bumpmap.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PublicTilesTest {
    @Test
    fun acceptsOnlyCanonicalTileKeys() {
        assertEquals(TileKey(0, 0, 0, TileFormat.MVT), TileKey.parse("0", "0", "0.mvt"))
        assertEquals(TileKey(16, 65535, 1, TileFormat.GEOJSON), TileKey.parse("16", "65535", "1.geojson"))
        for ((z, x, file) in listOf(
            Triple("17", "0", "0.mvt"), Triple("01", "0", "0.mvt"), Triple("1", "2", "0.mvt"),
            Triple("1", "0", "2.mvt"), Triple("-1", "0", "0.mvt"), Triple("1", "0", "0.png"),
            Triple("1", "0", "00.mvt"), Triple("1", "+1", "0.mvt"), Triple("1", "0", "0.mvt.gz"),
        )) assertNull(TileKey.parse(z, x, file), "$z/$x/$file")
    }

    @Test
    fun choosesDetailByZoomAndComputesBounds() {
        assertEquals(TileDetail.COVERAGE, TileKey(COVERAGE_MAX_ZOOM, 0, 0, TileFormat.MVT).detail)
        assertEquals(TileDetail.OVERVIEW, TileKey(COVERAGE_MAX_ZOOM + 1, 0, 0, TileFormat.MVT).detail)
        assertEquals(TileDetail.DETAIL, TileKey(DETAIL_MIN_ZOOM, 0, 0, TileFormat.MVT).detail)
        val world = TileKey(0, 0, 0, TileFormat.MVT)
        assertEquals(-180.0, world.west)
        assertEquals(180.0, world.east)
        assertEquals(85.0511, world.north, 0.0001)
        assertEquals(-85.0511, world.south, 0.0001)
        val saoPaulo = TileKey(10, 379, 580, TileFormat.GEOJSON)
        assertTrue(-46.63 in saoPaulo.west..saoPaulo.east)
        assertTrue(-23.55 in saoPaulo.south..saoPaulo.north)
    }

    @Test
    fun cachedTilesExpireAndEvictLeastRecentlyUsed() {
        var now = 0L
        val cache = TileCache(maxEntries = 2) { now }
        val keys = List(3) { TileKey(14, it, 0, TileFormat.MVT) }
        val tiles = List(3) { Tile(byteArrayOf(it.toByte())) }
        cache.put(keys[0], tiles[0])
        cache.put(keys[1], tiles[1])
        assertSame(tiles[0], cache.get(keys[0]))
        cache.put(keys[2], tiles[2])
        assertNull(cache.get(keys[1]))
        assertNotNull(cache.get(keys[0]))
        now = keys[0].maxAgeSeconds * 1000L
        assertNull(cache.get(keys[0]))
        assertTrue(tiles[0].etag.startsWith("W/\""))
    }

    @Test
    fun tileCacheEvictsByBytesAndSkipsOversizedTiles() {
        val cache = TileCache(maxBytes = 4)
        val first = TileKey(14, 0, 0, TileFormat.MVT)
        val second = TileKey(14, 1, 0, TileFormat.GEOJSON)
        cache.put(first, Tile(ByteArray(3)))
        cache.put(second, Tile(ByteArray(2)))
        assertNull(cache.get(first))
        assertNotNull(cache.get(second))
        cache.put(first, Tile(ByteArray(5)))
        assertNull(cache.get(first))
        assertNotNull(cache.get(second))
    }

    @Test
    fun searchesPlacesWithoutAccentsAndByFederativeUnit() {
        fun place(id: String, name: String, level: String, parent: String?, measured: Boolean) =
            Place(id, name, level, parent, id.split('-').getOrNull(1), listOf(0.0, 0.0, 1.0, 1.0), measured)
        val index = PlaceIndex({
            listOf(
                place("BR", "Brasil", "country", null, true),
                place("BR-SP", "São Paulo", "state", "BR", true),
                place("BR-PA", "Pará", "state", "BR", false),
                place("BR-SP-3550308", "São Paulo", "city", "BR-SP", true),
                place("BR-SP-3509502", "Campinas", "city", "BR-SP", false),
                place("BR-GO-5204508", "Campinas", "city", "BR-GO", false),
                place("BR-SP-3505708", "Barueri", "city", "BR-SP", true),
                place("BR-PA-1501402", "Belém", "city", "BR-PA", false),
                place("BR-PB-2501005", "Belém do Brejo do Cruz", "city", "BR-PB", false),
            )
        })
        assertEquals(listOf("BR-SP", "BR-SP-3550308"), index.search("sao paulo", null, 5).map { it.id })
        assertEquals(listOf("BR-SP-3509502"), index.search("Campinas, SP", "city", 5).map { it.id })
        assertEquals(listOf("BR-PA-1501402", "BR-PB-2501005"), index.search("BELEM", null, 5).map { it.id })
        assertEquals(listOf("BR-PB-2501005"), index.search("brejo bel", null, 5).map { it.id })
        assertEquals(listOf("BR-SP"), index.search("sp", "state", 5).map { it.id })
        assertEquals(
            listOf("BR-SP-3505708", "BR-SP-3550308", "BR-SP-3509502"),
            index.search("SP", "city", 5).map { it.id },
        )
        assertEquals(listOf("BR-SP-3505708", "BR-SP-3550308"), index.search("", "city", 5).map { it.id })
        assertEquals(1, index.search("", null, 1).size)
        assertEquals(listOf("BR-SP-3550308", "BR-SP-3505708"), index.measuredCities().map { it.id })
    }
}
