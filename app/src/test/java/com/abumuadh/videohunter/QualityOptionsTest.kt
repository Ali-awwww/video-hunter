package com.abumuadh.videohunter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityOptionsTest {

    private val json = """
        {"title":"T","extractor_key":"Youtube","duration":60,"formats":[
          {"format_id":"140","vcodec":"none","acodec":"mp4a","filesize":3000000,"ext":"m4a"},
          {"format_id":"136","height":720,"width":1280,"fps":30,"vcodec":"avc1","acodec":"none","filesize":20000000,"ext":"mp4"},
          {"format_id":"247","height":720,"width":1280,"fps":30,"vcodec":"vp9","acodec":"none","filesize_approx":15000000,"ext":"webm"},
          {"format_id":"137","height":1080,"width":1920,"fps":60,"vcodec":"avc1","acodec":"none","filesize":50000000,"ext":"mp4"},
          {"format_id":"18","height":360,"width":640,"fps":30,"vcodec":"avc1","acodec":"mp4a","filesize":8000000,"ext":"mp4"}
        ]}
    """.trimIndent()

    @Test
    fun optionsGroupedByHeightDescendingWithSizes() {
        val meta = parseInfoJson(json)
        assertEquals(5, meta?.formats?.size)
        val options = buildQualityOptions(meta)
        assertEquals(
            listOf("أفضل جودة تلقائيًا", "1080p", "720p", "360p", "صوت فقط"),
            options.map { it.label },
        )
        // 1080p size includes the separate audio track (50MB + 3MB).
        assertTrue(options[1].detail.contains("53 ميغابايت"))
        assertTrue(options[1].detail.contains("60 إطار"))
        assertEquals("bv*[width<=1280][height<=720]+ba/b[width<=1280][height<=720]", options[2].selector)
        assertTrue(options.last().audioOnly)
        // Separate audio format exists: shown, with a purely audio selector.
        assertEquals("ba", options.last().selector)
    }

    @Test
    fun everyHeightRowSelectorStaysCappedAtItsHeight() {
        // Regression (Konan): the trailing unbounded /b let a 720p pick
        // download a 1080p merged file when no separate audio and no merged
        // file existed at 720p. Every fallback segment of a height row
        // must carry that row's own height cap.
        val options = buildQualityOptions(parseInfoJson(json))
        val heightRows = options.filter { it.label.endsWith("p") }
        assertEquals(listOf("1080p", "720p", "360p"), heightRows.map { it.label })
        for (row in heightRows) {
            val height = row.label.removeSuffix("p")
            for (segment in row.selector.split("/")) {
                assertTrue(
                    "${row.label} segment '$segment' is not capped at $height",
                    "[height<=$height]" in segment,
                )
            }
        }
    }

    @Test
    fun portraitFormatsLabelledByShortSide() {
        // Regression (Konan): a portrait 1080×1920 reel was labelled
        // «1920p» and 720×1280 «1280p», implying a higher quality than
        // real. The p-label is the short side; full dimensions stay in
        // the detail and the selector keeps its height cap.
        val portrait = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 1920, width = 1080, fps = 30.0, sizeBytes = 40_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 1280, width = 720, fps = 30.0, sizeBytes = 18_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 854, width = 480, fps = 30.0, sizeBytes = 9_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
            ),
        )
        val options = buildQualityOptions(portrait)
        assertEquals(
            listOf("أفضل جودة تلقائيًا", "1080p", "720p", "480p"),
            options.map { it.label },
        )
        assertTrue(options[1].detail.contains("1080×1920"))
        assertTrue(options[2].detail.contains("720×1280"))
        assertEquals("bv*[width<=1080][height<=1920]+ba/b[width<=1080][height<=1920]", options[1].selector)
        assertEquals("bv*[width<=720][height<=1280]+ba/b[width<=720][height<=1280]", options[2].selector)
    }

    @Test
    fun portraitRowSelectorCannotPickWiderLandscape() {
        // Regression (Konan): the portrait 1080×1920 row was labelled
        // 1080p but its selector capped height only (<=1920), so a
        // landscape 2560×1440 format passed the cap and bv* could pick
        // it instead of the chosen portrait format. The selector must
        // cap width too, excluding the landscape format.
        val meta = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 1920, width = 1080, fps = 30.0, sizeBytes = 40_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 1440, width = 2560, fps = 30.0, sizeBytes = 60_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 0, width = 0, sizeBytes = 3_000_000, hasVideo = false, hasAudio = true, ext = "m4a"),
            ),
        )
        val options = buildQualityOptions(meta)
        val portraitRow = options.single { it.detail.contains("1080×1920") }
        assertEquals("1080p", portraitRow.label)
        assertEquals(
            "bv*[width<=1080][height<=1920]+ba/b[width<=1080][height<=1920]",
            portraitRow.selector,
        )
        // Evaluate the row's caps against both formats: portrait passes,
        // the wider landscape format must not.
        val widthCap = Regex("""\[width<=(\d+)]""").find(portraitRow.selector)!!
            .groupValues[1].toInt()
        val heightCap = Regex("""\[height<=(\d+)]""").find(portraitRow.selector)!!
            .groupValues[1].toInt()
        assertTrue(1080 <= widthCap && 1920 <= heightCap)
        assertTrue(!(2560 <= widthCap && 1440 <= heightCap))
    }

    @Test
    fun mixedOrientationsSortedByShortSideWithOrientationLabels() {
        // Regression (Konan): rows were grouped and sorted by height while
        // labelled by short side, so portrait 1080×1920 (1080p) sat above
        // landscape 2560×1440 (1440p) and 720×1280 (720p) above 1920×1080
        // (1080p), with the 1080p label repeated indistinguishably. Rows
        // must run by short side descending, and rows sharing a label must
        // name their orientation.
        val meta = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 1280, width = 720, fps = 30.0, sizeBytes = 18_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 1920, width = 1080, fps = 30.0, sizeBytes = 40_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 1080, width = 1920, fps = 30.0, sizeBytes = 45_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 1440, width = 2560, fps = 30.0, sizeBytes = 60_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
            ),
        )
        val options = buildQualityOptions(meta)
        assertEquals(
            listOf("أفضل جودة تلقائيًا", "1440p", "1080p أفقي", "1080p عمودي", "720p"),
            options.map { it.label },
        )
        // The distinguished rows still cap their own dimensions. This
        // fixture is a silent source (no audio format at all), so the
        // selectors are video-only bv*[caps] since 0.3.59.
        assertEquals(
            "bv*[width<=1920][height<=1080]",
            options[2].selector,
        )
        assertEquals(
            "bv*[width<=1080][height<=1920]",
            options[3].selector,
        )
        assertTrue(options[2].detail.contains("1920×1080"))
        assertTrue(options[3].detail.contains("1080×1920"))
    }

@Test
    fun sameHeightDifferentWidthsGetSeparateRows() {
        // Regression (Konan): rows were grouped by height alone, so
        // 1920×1080 and 1080×1080 collapsed into one row represented by
        // the higher-fps/larger format and the narrower, smaller option
        // vanished from the list. Grouping is by width×height, so both
        // rows appear, each with its own detail and selector caps.
        val meta = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 1080, width = 1920, fps = 60.0, sizeBytes = 50_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 1080, width = 1080, fps = 30.0, sizeBytes = 20_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 0, width = 0, sizeBytes = 3_000_000, hasVideo = false, hasAudio = true, ext = "m4a"),
            ),
        )
        val options = buildQualityOptions(meta)
        val wide = options.single { it.detail.contains("1920×1080") }
        val square = options.single { it.detail.contains("1080×1080") }
        assertEquals("1080p أفقي", wide.label)
        assertEquals("1080p مربع", square.label)
        assertEquals(
            "bv*[width<=1920][height<=1080]+ba/b[width<=1920][height<=1080]",
            wide.selector,
        )
        assertEquals(
            "bv*[width<=1080][height<=1080]+ba/b[width<=1080][height<=1080]",
            square.selector,
        )
        assertTrue(wide.detail.contains("53 ميغابايت"))
        assertTrue(square.detail.contains("23 ميغابايت"))
    }

    @Test
    fun sameShortSideAndOrientationGetDistinctLabels() {
        // Regression (كونان المراجع، task_f15e642a177875833061586b847d47e6):
        // 1920×1080 and 2048×1080 both read «1080p أفقي» — same visible
        // label and same «جودة ${'$'}{label}» accessibility description —
        // despite different selectors/caps/sizes. Rows sharing short side
        // AND orientation must carry their full dimensions in the label,
        // while a non-colliding row keeps its current label.
        val meta = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 1080, width = 1920, fps = 30.0, sizeBytes = 45_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 1080, width = 2048, fps = 30.0, sizeBytes = 55_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 720, width = 1280, fps = 30.0, sizeBytes = 20_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 0, width = 0, sizeBytes = 3_000_000, hasVideo = false, hasAudio = true, ext = "m4a"),
            ),
        )
        val options = buildQualityOptions(meta)
        val fullHd = options.single { it.detail.contains("1920×1080") }
        val wider = options.single { it.detail.contains("2048×1080") }
        assertEquals("1080p أفقي 1920×1080", fullHd.label)
        assertEquals("1080p أفقي 2048×1080", wider.label)
        assertTrue(fullHd.label != wider.label)
        // Accessibility descriptions are «جودة ${'$'}{label}», so they differ too.
        assertTrue("جودة ${fullHd.label}" != "جودة ${wider.label}")
        assertEquals(
            "bv*[width<=1920][height<=1080]+ba/b[width<=1920][height<=1080]",
            fullHd.selector,
        )
        assertEquals(
            "bv*[width<=2048][height<=1080]+ba/b[width<=2048][height<=1080]",
            wider.selector,
        )
        // No collision at 720: current label unchanged.
        assertEquals("720p", options.single { it.detail.contains("1280×720") }.label)
    }

    @Test
    fun mergedOnlyFormatsHideAudioOnly() {
        // Only combined audio+video formats: no separate audio track, so
        // «صوت فقط» must not appear (ba/b would silently pick full video).
        val merged = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 720, width = 1280, sizeBytes = 20_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                FormatInfo(height = 360, width = 640, sizeBytes = 8_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
            ),
        )
        val options = buildQualityOptions(merged)
        assertEquals(listOf("أفضل جودة تلقائيًا", "720p", "360p"), options.map { it.label })
        assertTrue(options.none { it.audioOnly })
        assertTrue(options.none { it.selector == "ba" || it.selector == "ba/b" })
    }

    @Test
    fun noFormatsStillOffersBestAndAudio() {
        val options = buildQualityOptions(null)
        assertEquals(listOf("أفضل جودة تلقائيًا", "صوت فقط"), options.map { it.label })
        // Unknown formats: audio-only stays, but selects ba alone so it
        // fails honestly instead of downloading a full video.
        assertEquals("ba", options.last().selector)
        val empty = buildQualityOptions(VideoMeta("t", "p", 1, emptyList()))
        assertEquals(2, empty.size)
        assertEquals("ba", empty.last().selector)
    }

    @Test
    fun downloadsSortedNewestFirstAndFiltered() {
        val items = listOf(
            DownloadedVideo("old.mp4", 100, 10, "u1"),
            DownloadedVideo("new.mp4", 200, 30, "u2"),
            DownloadedVideo("", 200, 40, "u3"),
            DownloadedVideo("zero.mp4", 0, 50, "u4"),
            DownloadedVideo("mid.mp4", 150, 20, "u5"),
        )
        assertEquals(listOf("new.mp4", "mid.mp4", "old.mp4"), sortDownloads(items).map { it.name })
    }

    @Test
    fun fractionalFpsRoundedNotTruncated() {
        // Regression (كونان المراجع، task_61dd57f42f4166b7da048120e25a4a12):
        // the detail line used fps.toInt(), so yt-dlp's common 59.94 read
        // «59 إطار/ثانية» and 119.88 read 119 instead of rounding to 60/120.
        val meta = parseInfoJson(
            """
            {"title":"T","extractor_key":"Youtube","duration":60,"formats":[
              {"format_id":"299","height":1080,"width":1920,"fps":59.94,"vcodec":"avc1","acodec":"none","filesize":50000000,"ext":"mp4"},
              {"format_id":"315","height":2160,"width":3840,"fps":119.88,"vcodec":"vp9","acodec":"none","filesize":90000000,"ext":"webm"}
            ]}
            """.trimIndent(),
        )
        val options = buildQualityOptions(meta)
        val row1080 = options.single { it.label == "1080p" }
        val row2160 = options.single { it.label == "2160p" }
        assertTrue(row1080.detail, row1080.detail.contains("60 إطار/ثانية"))
        assertTrue(row2160.detail, row2160.detail.contains("120 إطار/ثانية"))
    }

    @Test
    fun unknownVideoSizeHidesTotalInsteadOfShowingAudioAlone() {
        // Regression (كونان المراجع، task_ab79ba077a2b082d9ed325d03791908c):
        // with filesize/filesize_approx absent the video sizeBytes is 0,
        // and adding bestAudioSize showed «نحو» the audio track alone as
        // if it were the whole download — a 1080p row of a few megabytes.
        val meta = VideoMeta(
            "t", "p", 60,
            listOf(
                FormatInfo(height = 1080, width = 1920, fps = 30.0, sizeBytes = 0, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 720, width = 1280, fps = 30.0, sizeBytes = 20_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                FormatInfo(height = 0, width = 0, sizeBytes = 3_000_000, hasVideo = false, hasAudio = true, ext = "m4a"),
            ),
        )
        val options = buildQualityOptions(meta)
        val row1080 = options.single { it.label == "1080p" }
        assertTrue(row1080.detail, "نحو" !in row1080.detail)
        assertTrue(row1080.detail, "ميغابايت" !in row1080.detail)
        assertTrue(row1080.detail, row1080.detail.contains("1920×1080"))
        // Known video + known audio still shows the summed estimate.
        val row720 = options.single { it.label == "720p" }
        assertTrue(row720.detail, row720.detail.contains("نحو 23 ميغابايت"))

        // Known video needing a separate audio track of unknown size:
        // the video alone would understate the total, so hide it too.
        val unknownAudio = buildQualityOptions(
            VideoMeta(
                "t", "p", 60,
                listOf(
                    FormatInfo(height = 1080, width = 1920, fps = 30.0, sizeBytes = 50_000_000, hasVideo = true, hasAudio = false, ext = "mp4"),
                    FormatInfo(height = 0, width = 0, sizeBytes = 0, hasVideo = false, hasAudio = true, ext = "m4a"),
                ),
            ),
        )
        val row = unknownAudio.single { it.label == "1080p" }
        assertTrue(row.detail, "نحو" !in row.detail)

        // A merged format with known size needs no audio part: shown.
        val merged = buildQualityOptions(
            VideoMeta(
                "t", "p", 60,
                listOf(
                    FormatInfo(height = 360, width = 640, fps = 30.0, sizeBytes = 8_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                ),
            ),
        )
        assertTrue(merged.single { it.label == "360p" }.detail.contains("نحو 8 ميغابايت"))
    }

    @Test
    fun audioOnlySourceOffersSingleAudioRow() {
        // Regression (كونان المراجع، task_b3989a5c891be304fb0848cee06ba4ce):
        // when every format is audio, «أفضل جودة تلقائيًا» (bv*+ba/b,
        // secondFilePossible=true) and «صوت فقط» (ba) both downloaded
        // the same best audio — two identical rows.
        val options = buildQualityOptions(
            VideoMeta(
                "t", "p", 60,
                listOf(
                    FormatInfo(height = 0, width = 0, sizeBytes = 3_000_000, hasVideo = false, hasAudio = true, ext = "m4a"),
                    FormatInfo(height = 0, width = 0, sizeBytes = 1_500_000, hasVideo = false, hasAudio = true, ext = "webm"),
                ),
            ),
        )
        assertEquals(1, options.size)
        val only = options.single()
        assertEquals("صوت فقط", only.label)
        assertEquals("ba", only.selector)
        assertTrue(only.audioOnly)
        assertEquals(1, only.expectedFiles)
        assertTrue("no second file possible", !only.secondFilePossible)
        assertTrue(only.detail, only.detail.contains("نحو 3 ميغابايت"))

        // Unknown formats still offer best+audio: the source may yet
        // turn out to have video.
        val unknown = buildQualityOptions(VideoMeta("t", "p", 1, emptyList()))
        assertEquals(listOf("أفضل جودة تلقائيًا", "صوت فقط"), unknown.map { it.label })
    }

    @Test
    fun mergedRowWithSeparateAudioIncludesAudioSize() {
        // Regression (كونان المراجع، task_6656f9d0f91c8d7d0041d0dc17072d12):
        // a merged 360p representative (8MB, carries audio) beside a
        // separate audio track (3MB) showed «نحو 8 ميغابايت», while its
        // own selector bv*[caps]+ba and expectedFiles=2 download two
        // files. The displayed size must be the sum, 11MB.
        val options = buildQualityOptions(
            VideoMeta(
                "t", "p", 60,
                listOf(
                    FormatInfo(height = 360, width = 640, fps = 30.0, sizeBytes = 8_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                    FormatInfo(height = 0, width = 0, sizeBytes = 3_000_000, hasVideo = false, hasAudio = true, ext = "m4a"),
                ),
            ),
        )
        val row = options.single { it.label == "360p" }
        assertEquals("bv*[width<=640][height<=360]+ba/b[width<=640][height<=360]", row.selector)
        assertEquals(2, row.expectedFiles)
        assertTrue(row.detail, row.detail.contains("نحو 11 ميغابايت"))

        // Separate audio of unknown size: the merged file alone would
        // understate the two-file total, so hide the size.
        val unknownAudio = buildQualityOptions(
            VideoMeta(
                "t", "p", 60,
                listOf(
                    FormatInfo(height = 360, width = 640, fps = 30.0, sizeBytes = 8_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                    FormatInfo(height = 0, width = 0, sizeBytes = 0, hasVideo = false, hasAudio = true, ext = "m4a"),
                ),
            ),
        )
        val hidden = unknownAudio.single { it.label == "360p" }
        assertEquals(2, hidden.expectedFiles)
        assertTrue(hidden.detail, "نحو" !in hidden.detail)
        assertTrue(hidden.detail, "ميغابايت" !in hidden.detail)

        // Merged only, no separate track: its own size is the whole file.
        val mergedOnly = buildQualityOptions(
            VideoMeta(
                "t", "p", 60,
                listOf(
                    FormatInfo(height = 360, width = 640, fps = 30.0, sizeBytes = 8_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                ),
            ),
        )
        val alone = mergedOnly.single { it.label == "360p" }
        assertEquals(1, alone.expectedFiles)
        assertTrue(alone.detail, alone.detail.contains("نحو 8 ميغابايت"))
    }

    @Test
    fun hugeOrNonFiniteFpsDoesNotCrashQualityOptions() {
        // Regression (Konan 2915): fps=1e999 in platform JSON parses to
        // Infinity; roundToInt() threw before the quality chooser and
        // outside runDownload's try, crashing the app. Sanitized to 0 at
        // parse time, and buildQualityOptions itself must not throw for
        // a hand-built huge/Infinity fps either.
        val meta = parseInfoJson(
            """{"title":"T","formats":[
              {"height":720,"width":1280,"fps":1e999,"vcodec":"avc1","acodec":"mp4a","filesize":20000000,"ext":"mp4"},
              {"height":360,"width":640,"fps":1e20,"vcodec":"avc1","acodec":"mp4a","filesize":8000000,"ext":"mp4"}
            ]}""",
        )
        assertEquals(listOf(0.0, 0.0), meta?.formats?.map { it.fps })
        val options = buildQualityOptions(meta)
        assertTrue(options.map { it.label }.containsAll(listOf("720p", "360p")))
        assertTrue(options.none { "إطار/ثانية" in it.detail })

        val direct = buildQualityOptions(
            VideoMeta(
                "t", "p", 60,
                listOf(
                    FormatInfo(height = 720, width = 1280, fps = Double.POSITIVE_INFINITY, sizeBytes = 20_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                    FormatInfo(height = 360, width = 640, fps = 1e20, sizeBytes = 8_000_000, hasVideo = true, hasAudio = true, ext = "mp4"),
                ),
            ),
        )
        assertTrue(direct.map { it.label }.containsAll(listOf("720p", "360p")))
        assertTrue(direct.none { "إطار/ثانية" in it.detail })
    }
}
