package app.vibecheck.data

import app.vibecheck.newmusic.ListedRelease
import kotlin.test.Test
import kotlin.test.assertEquals

/** Reading ListenBrainz's list of recent releases. */
class ListenBrainzTest {
    @Test fun readsTheListAndLeavesOutWhatIsIncomplete() {
        val text = """{"payload":{"releases":[
            {"artist_credit_name":"A & B","artist_mbids":["a","b"],"release_date":"2026-12-20","release_group_mbid":"g1","release_group_primary_type":"Single","release_mbid":"r1","release_name":"One"},
            {"artist_mbids":["a"],"release_date":"2026-12-19","release_group_mbid":null,"release_group_primary_type":"EP","release_mbid":"r2","release_name":"Two"},
            {"artist_mbids":["a"],"release_date":"2026-12-18","release_group_mbid":"g3","release_group_primary_type":"Album","release_mbid":"r3"},
            {"artist_mbids":["a"],"release_date":null,"release_group_mbid":"g4","release_mbid":"r4"},
            {"release_date":"2026-12-18","release_group_mbid":"g5","release_mbid":"r5"}
        ]},"total_count":5}"""
        assertEquals(
            listOf(
                ListedRelease("g1", listOf("a", "b"), "2026-12-20", single = true),
                ListedRelease("r2", listOf("a"), "2026-12-19", single = null),
                ListedRelease("g3", listOf("a"), "2026-12-18", single = false),
            ),
            ListenBrainz.parse(text),
        )
    }
}
