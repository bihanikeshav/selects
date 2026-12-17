package app.selects.mobile.cleanup

import java.util.Random
import org.junit.Assert.*
import org.junit.Test
import app.selects.mobile.db.Photo

class CleanupTest {
    @Test
    fun keptLegacyPickerReferencesProtectTheSameGalleryOriginal() {
        val original = photo(1, "same")
        val picked =
            original.copy(
                id = 99,
                uri = "content://media/picker/old",
                source = "picked",
                decision = "keep",
                bytes = 0,
            )
        val copy = photo(2, "same")
        val group = Cleanup.suggestions(listOf(original, picked, copy)).single()
        assertEquals(1L, group.keeper!!.id)
        assertEquals("keep", group.keeper!!.decision)
        assertEquals(
            listOf(2L),
            Cleanup.allowedSelection(listOf(group), setOf(1, 2, 99)).map { it.id },
        )
    }

    private fun photo(
        id: Long,
        sha: String? = null,
        decision: String = "unreviewed",
        color: String = "444444",
        detail: Double = .01,
    ) =
        Photo(
            id,
            "content://media/external/images/media/$id",
            "$id.jpg",
            "ready",
            "preview",
            (100 - id).toInt(),
            "detail",
            decision,
            null,
            bytes = 100,
            source = "gallery",
            sha = sha,
            visualHash = "1",
            visual = color.repeat(64),
            detail = detail,
            clipped = 0.0,
            aspect = 1.5,
        )

    @Test
    fun exactCopiesProtectKeptPhotoEvenWhenAnotherCopyScoresHigher() {
        val groups =
            Cleanup.suggestions(
                listOf(
                    photo(1, "same"),
                    photo(2, "same", "keep"),
                    photo(3, "other", color = "ffffff"),
                )
            )
        val exact = groups.single { it.kind == "Exact duplicates" }
        assertEquals(2L, exact.keeper!!.id)
        assertEquals(listOf(1L), exact.candidates.map { it.id })
        assertEquals(listOf(1L), Cleanup.allowedSelection(groups, setOf(1, 2, 3)).map { it.id })
    }

    @Test
    fun allKeptCopiesRemainProtected() {
        assertTrue(
            Cleanup.suggestions(listOf(photo(1, "same", "keep"), photo(2, "same", "keep")))
                .isEmpty()
        )
    }

    @Test
    fun hashCollisionWithDifferentColorsIsNotASimilarPhoto() {
        assertTrue(
            Cleanup.suggestions(listOf(photo(1, color = "111111"), photo(2, color = "eeeeee")))
                .isEmpty()
        )
    }

    @Test
    fun nearDuplicateClustersDoNotChainThroughAnIntermediateImage() {
        val groups =
            Cleanup.suggestions(
                listOf(
                    photo(1, color = "444444"),
                    photo(2, color = "555555"),
                    photo(3, color = "666666"),
                )
            )
        assertEquals(listOf(2L), groups.single().candidates.map { it.id })
        assertEquals(1L, groups.single().keeper!!.id)
    }

    @Test
    fun lowDetailIsSeparateFromSimilarityAndKeptImagesAreExcluded() {
        val groups =
            Cleanup.suggestions(
                listOf(photo(1, detail = .00001), photo(2, decision = "keep", detail = .00001))
            )
        assertEquals("Very low detail", groups.single().kind)
        assertEquals(listOf(1L), groups.single().candidates.map { it.id })
    }

    @Test
    fun aSetNeverLosesEveryPhotoAcrossAllSelectionPaths() {
        val keeper = photo(1)
        val other = photo(2)
        val groups =
            listOf(
                CleanupGroup("Exact duplicates", keeper, listOf(other)),
                CleanupGroup("Similar photos", other, listOf(keeper)),
            )
        // Ticking both can never clear both: one photo of each set stays.
        assertTrue(Cleanup.allowedSelection(groups, setOf(1, 2)).size <= 1)
        // A keeper nobody ticked stays even when it is a candidate elsewhere.
        assertEquals(listOf(2L), Cleanup.allowedSelection(listOf(CleanupGroup("Exact duplicates", keeper, listOf(other))), setOf(2)).map { it.id })
    }

    @Test
    fun theOwnerCanKeepAnotherPhotoOfASetInstead() {
        val set = CleanupGroup(Cleanup.SIMILAR, photo(1), listOf(photo(2), photo(3)))
        // Photo 2 chosen as keeper: 1 and 3 ticked to go.
        assertEquals(listOf(1L, 3L), Cleanup.allowedSelection(listOf(set), setOf(1, 3)).map { it.id })
    }

    @Test
    fun hashIndexMatchesBruteForceWithoutMissingNeighbors() {
        val random = Random(7)
        val values = (1L..2000L).associateWith { random.nextLong() }
        val index = HashIndex()
        values.forEach { (id, hash) -> index.add(hash, id) }
        values.entries.take(50).forEach { (_, hash) ->
            val changed = hash xor 7L
            val expected = values.filterValues { java.lang.Long.bitCount(it xor changed) <= 5 }.keys
            assertEquals(expected, index.matches(changed, 5).toSet())
        }
    }

    @Test
    fun onlyScreenshotsOlderThanAMonthAreSuggestedAndKeptOnesStay() {
        val now = 100 * 86_400_000L
        fun shot(id: Long, daysAgo: Long, decision: String = "unreviewed") =
            photo(id, decision = decision).copy(
                status = "catalog",
                album = "Screenshots",
                relativePath = "DCIM/Screenshots/",
                taken = now - daysAgo * 86_400_000L,
                visualHash = null,
            )
        val groups = Cleanup.suggestions(listOf(shot(1, 40), shot(2, 3), shot(3, 90, "keep")), now)
        assertEquals(listOf(1L), groups.single { it.kind == Cleanup.SCREENSHOTS }.candidates.map { it.id })
    }

    @Test
    fun mostlyBlackOrBlownOutPhotosAreTheirOwnCategory() {
        val dark = photo(1, color = "000000").copy(clipped = 0.8)
        val groups = Cleanup.suggestions(listOf(dark, photo(2, color = "eeeeee")))
        assertEquals(listOf(1L), groups.single { it.kind == Cleanup.EXPOSURE }.candidates.map { it.id })
    }

    @Test
    fun lookalikesInAnotherFolderAreResavesNotBursts() {
        val camera = photo(1).copy(album = "Camera", albumId = "camera", taken = 1_000)
        val burst = photo(2).copy(album = "Camera", albumId = "camera", taken = 61_000)
        val whatsapp = photo(3).copy(album = "WhatsApp Images", albumId = "wa", taken = 1_000)
        val groups = Cleanup.suggestions(listOf(camera, burst, whatsapp))
        assertEquals(listOf(2L), groups.single { it.kind == Cleanup.SIMILAR }.candidates.map { it.id })
        assertEquals(listOf(3L), groups.single { it.kind == Cleanup.RESAVED }.candidates.map { it.id })
        assertEquals(1L, groups.single { it.kind == Cleanup.RESAVED }.keeper?.id)
    }

    @Test
    fun screenshotsAndGraphicsAreOnlyMatchedAsExactCopies() {
        val shot = photo(1).copy(album = "Screenshots", relativePath = "DCIM/Screenshots/", aspect = 0.46)
        val forwarded = photo(2).copy(album = "WhatsApp Images", albumId = "wa", aspect = 0.46)
        val png = photo(3).copy(name = "widget.png")
        val png2 = photo(4).copy(name = "widget-2.png")
        val groups = Cleanup.suggestions(listOf(shot, forwarded, png, png2))
        assertTrue(groups.none { it.kind == Cleanup.SIMILAR || it.kind == Cleanup.RESAVED })
        val copies = Cleanup.suggestions(listOf(shot.copy(sha = "x"), forwarded.copy(sha = "x")))
        assertEquals(Cleanup.EXACT, copies.single().kind)
    }

    @Test
    fun whitePagesAreNotBadExposureAndNeedNearExactMatches() {
        val page = photo(1, color = "ffffff").copy(clipped = 0.9, album = "WhatsApp Images", albumId = "wa")
        val otherPage = photo(2, color = "fafafa").copy(clipped = 0.9, album = "WhatsApp Images", albumId = "wa", visualHash = "7")
        val groups = Cleanup.suggestions(listOf(page, otherPage))
        assertTrue(groups.none { it.kind == Cleanup.EXPOSURE })
        assertTrue(groups.none { it.kind == Cleanup.SIMILAR || it.kind == Cleanup.RESAVED })
    }

    @Test
    fun chatImagesFromTheSameTemplateAreNotCopies() {
        val poster = photo(1).copy(album = "WhatsApp Images", albumId = "wa", visualHash = "f")
        val nextWeek = photo(2).copy(album = "WhatsApp Images", albumId = "wa", visualHash = "ff", taken = 9_000_000_000)
        val reforward = photo(3).copy(album = "WhatsApp Images", albumId = "wa", visualHash = "f", taken = 9_000_000_000)
        val groups = Cleanup.suggestions(listOf(poster, nextWeek, reforward))
        assertEquals(listOf(3L), groups.flatMap { it.candidates }.map { it.id })
    }
}
