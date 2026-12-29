package com.karr.key.data

import java.time.Instant

/**
 * A stored sighting that an import might repeat. [observedUtc] is all that is needed to rule most
 * of them out; [address], [provider] and [position] are read only when an imported sighting might
 * be this one, so a store that encrypts them pays to decrypt no more than that.
 */
class StoredMapSighting(
    val id: String,
    val observedUtc: Instant,
    address: () -> String,
    provider: () -> String,
    position: () -> Pair<Double, Double>,
) {
    internal val address: String by lazy { address().uppercase() }
    internal val provider: String by lazy(provider)
    internal val position: Pair<Double, Double> by lazy(position)

    constructor(observation: LocalMapObservation) : this(
        id = observation.id,
        observedUtc = observation.observedUtc,
        address = { observation.deviceAddress },
        provider = { observation.locationProvider },
        position = { observation.phoneLatitude to observation.phoneLongitude },
    )

    internal val device: MapDevice get() = mapDevice(address, provider)
    internal val place: Pair<MapDevice, Pair<Double, Double>> get() = device to position
}

/**
 * A device's address, and whether the position is the unit's own GPS rather than the phone's.
 * Other provider names don't tell sightings apart: one file format carries them and another
 * doesn't, for the same sighting.
 */
internal typealias MapDevice = Pair<String, Boolean>

private fun mapDevice(address: String, provider: String): MapDevice =
    address to (provider == VEHICLE_GPS_PROVIDER)

/**
 * Finds the stored sighting each imported one repeats, across the whole store.
 *
 * A repeat is the same device in the same second, with a unit's own GPS kept apart from the
 * phone's position. The most certain match wins: the same instant at the same position; then the
 * same position where one side has lost its fraction of a second (the CSV formats keep whole
 * seconds); and last the same instant within a few metres, which is how a slightly corrected or
 * rounded position reaches a row already stored. That last rule never matches a row this import
 * has already written, and places further apart than that stay separate sightings.
 *
 * A sighting whose file gave no time repeats a stored one of the same device at exactly the same
 * position.
 *
 * Call [written] for every row the import writes, so later rows are compared with what is stored.
 */
class MapImportIndex(stored: Iterable<StoredMapSighting>) {
    private val byId = HashMap<String, StoredMapSighting>()
    private val seconds = HashMap<Long, Second>()
    private val writtenIds = HashSet<String>()

    // Built only if a file has an undated sighting, since it needs every row's encrypted fields.
    private var places: HashMap<Pair<MapDevice, Pair<Double, Double>>, String>? = null

    init {
        stored.forEach(::add)
    }

    fun find(incoming: LocalMapObservation): StoredMapSighting? {
        val device = mapDevice(incoming.deviceAddress.uppercase(), incoming.locationProvider)
        val position = incoming.phoneLatitude to incoming.phoneLongitude
        if (incoming.observedUtcUnknown) return findAt(device to position)
        val candidates = seconds[incoming.observedUtc.epochSecond]?.of(device).orEmpty()
        return candidates.firstOrNull {
            it.observedUtc == incoming.observedUtc && it.position == position
        } ?: candidates.firstOrNull {
            (incoming.observedUtc.nano == 0 || it.observedUtc.nano == 0) && it.position == position
        } ?: candidates.firstOrNull {
            it.observedUtc == incoming.observedUtc && it.id !in writtenIds && it.isNear(position)
        }
    }

    /** Records that [row] is now what the store holds under its id. */
    fun written(row: LocalMapObservation) {
        writtenIds.add(row.id)
        add(StoredMapSighting(row))
    }

    private fun add(sighting: StoredMapSighting) {
        byId[sighting.id] = sighting
        seconds.getOrPut(sighting.observedUtc.epochSecond) { Second() }.unindexed.add(sighting)
        places?.put(sighting.place, sighting.id)
    }

    private fun findAt(place: Pair<MapDevice, Pair<Double, Double>>): StoredMapSighting? {
        val index = places
            ?: byId.values.associateTo(HashMap()) { it.place to it.id }.also { places = it }
        // The row may have moved since it was indexed.
        return index[place]?.let(byId::get)?.takeIf { it.place == place }
    }

    private fun StoredMapSighting.isNear(other: Pair<Double, Double>): Boolean =
        approxDistanceMeters(position.first, position.second, other.first, other.second) <
            DEFAULT_DEDUP_METERS

    private class Second {
        val unindexed = mutableListOf<StoredMapSighting>()
        private val byDevice = HashMap<MapDevice, LinkedHashMap<String, StoredMapSighting>>()

        fun of(device: MapDevice): Collection<StoredMapSighting> {
            unindexed.forEach { byDevice.getOrPut(it.device) { LinkedHashMap() }[it.id] = it }
            unindexed.clear()
            return byDevice[device]?.values.orEmpty()
        }
    }
}

/** The row to write when this imported sighting repeats [stored]: the import's values under the
 * stored id, keeping the stored time if the import's is missing or has lost its fraction. */
fun LocalMapObservation.replacing(stored: StoredMapSighting): LocalMapObservation = copy(
    id = stored.id,
    observedUtc = if (observedUtcUnknown || observedUtc.nano == 0) {
        stored.observedUtc
    } else {
        observedUtc
    },
    observedUtcUnknown = false,
)
