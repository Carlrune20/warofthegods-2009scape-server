package rts.map

/**
 * A procedurally generated 64x64 map region, already encoded in the 530 cache map format.
 *
 * The same [terrain] ("m" file) and [locs] ("l" file) bytes are parsed by the server for
 * clipping and streamed to the client for rendering, so both sides always agree.
 *
 * @param regionId The region id ((regionX shl 8) or regionY) the map is installed at.
 * @param seed The seed the map was generated from.
 * @param terrain The encoded terrain file (heights, underlays, overlays, tile settings).
 * @param locs The encoded location file (unencrypted).
 * @param spawnLocalX Local x of a walkable spawn tile.
 * @param spawnLocalY Local y of a walkable spawn tile.
 */
class GeneratedRegion(
    val regionId: Int,
    val seed: Long,
    val terrain: ByteArray,
    val locs: ByteArray,
    val spawnLocalX: Int,
    val spawnLocalY: Int,
) {
    val regionX: Int get() = regionId shr 8 and 0xFF
    val regionY: Int get() = regionId and 0xFF
    val baseX: Int get() = regionX shl 6
    val baseY: Int get() = regionY shl 6
}
