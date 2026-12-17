package app.selects.mobile.library

import java.time.Instant
import java.time.ZoneId
import app.selects.mobile.util.count
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.AlbumNaming
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup

/** One album card: how [group] reads on screen, with [names] the owner gave. */
internal fun albumCard(group: SmartGroup, names: Map<String, String>, zone: ZoneId): Album {
    val custom = AlbumNaming.customName(group, names)
    val photos = count(group.photos.size, "photo")
    val title =
        custom
            ?: when (group.kind) {
                GroupKind.TRIP,
                GroupKind.JOURNEY,
                GroupKind.RUN -> group.place ?: group.dateLabel
                else -> group.title
            }
    val dates =
        when (group.kind) {
            GroupKind.MONTH -> group.dateLabel
            GroupKind.MORE -> "Months with only a few photos"
            else -> group.dateLabel
        }
    val subtitle =
        when (group.kind) {
            GroupKind.MONTH -> listOfNotNull(group.place, photos).joinToString(" · ")
            GroupKind.MORE,
            GroupKind.UNKNOWN -> photos
            GroupKind.JOURNEY -> listOfNotNull(group.dateLabel, group.stops).joinToString(" · ")
            else -> if (title == group.dateLabel) photos else "${group.dateLabel} · $photos"
        }
    return Album(
        group,
        title,
        subtitle,
        listOfNotNull(dates.takeIf { it.isNotBlank() }, group.place?.takeIf { custom != null || group.kind == GroupKind.MONTH }, group.stops, photos)
            .joinToString(" · "),
        quarterCovers(group.photos),
        Instant.ofEpochMilli(group.end.coerceAtLeast(0)).atZone(zone).year,
        custom != null,
    )
}

/** Four photos that show the whole album: the best one from each quarter of its timeline. */
internal fun quarterCovers(photos: List<Photo>): List<Photo> {
    if (photos.size <= 4) return photos
    val usable = photos.filter { (it.detail ?: 1.0) >= 0.0005 && (it.clipped ?: 0.0) < 0.35 }.ifEmpty { photos }
    return (0 until 4).map { quarter ->
        val slice =
            usable.subList(quarter * usable.size / 4, ((quarter + 1) * usable.size / 4).coerceAtLeast(quarter * usable.size / 4 + 1))
        slice.maxByOrNull { it.score ?: 0 }?.takeIf { it.score != null } ?: slice[slice.size / 2]
    }
}
