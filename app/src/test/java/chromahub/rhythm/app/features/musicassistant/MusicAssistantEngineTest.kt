/*
 * SPDX-FileCopyrightText: 2024-2026 Anjishnu Nandi <https://github.com/cromaguy>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package chromahub.rhythm.app.features.musicassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicAssistantEngineTest {
    @Test
    fun feedbackMapsAcrossTheSpectrumAndDynamics() {
        val profile = MusicAssistantEngine.propose(
            MusicAssistantProfile(),
            "more sub-bass, punchy non-boomy kick, vocal presence, instrument separation, cymbal air, wider imaging, more dynamics, and warm jazz"
        )

        assertTrue(profile.bandGainsDb[0] > 0f)
        assertTrue(profile.bandGainsDb[1] > 0f)
        assertTrue(profile.bandGainsDb[2] < 0f)
        assertTrue(profile.bandGainsDb[5] > 0f)
        assertTrue(profile.bandGainsDb[7] > 0f)
        assertTrue(profile.bandGainsDb[9] > 0f)
        assertTrue(profile.stereoWidth > 0f)
        assertTrue(profile.dynamicsDb > 0f)
        assertEquals("jazz / warm", profile.mood)
    }

    @Test
    fun genericMoreAndLessRefineThePreviousDeltaAndUndoRestoresThePriorDraft() {
        val first = MusicAssistantEngine.refine(MusicAssistantState(optedIn = true), "clearer vocals", "track-1")
        val more = MusicAssistantEngine.refine(first, "more", "track-1")
        val less = MusicAssistantEngine.refine(more, "a bit less", "track-1")
        val undone = MusicAssistantEngine.refine(less, "undo last step", "track-1")

        assertTrue(more.draft.bandGainsDb[5] > first.draft.bandGainsDb[5])
        assertTrue(less.draft.bandGainsDb[5] < more.draft.bandGainsDb[5])
        assertEquals(more.draft.bandGainsDb, undone.draft.bandGainsDb)
        assertTrue(undone.draft.version > less.draft.version)
    }

    @Test
    fun genericMoreContinuesTheLastWidthOrDynamicsAdjustment() {
        val initial = MusicAssistantState(optedIn = true)
        val wider = MusicAssistantEngine.refine(initial, "wider imaging", "track-1")
        val widerAgain = MusicAssistantEngine.refine(wider, "more", "track-1")
        val dynamic = MusicAssistantEngine.refine(initial, "more dynamic range", "track-1")
        val moreDynamic = MusicAssistantEngine.refine(dynamic, "more", "track-1")

        assertTrue(widerAgain.draft.stereoWidth > wider.draft.stereoWidth)
        assertTrue(moreDynamic.draft.dynamicsDb > dynamic.draft.dynamicsDb)
    }

    @Test
    fun proposalClampsGainsAndUnsupportedFeedbackDoesNotChangeDraft() {
        val loudBass = MusicAssistantProfile(bandGainsDb = List(10) { 12f })
        val clamped = MusicAssistantEngine.propose(loudBass, "more bass")

        assertEquals(12f, clamped.bandGainsDb[0], 0f)
        assertEquals(MusicAssistantProfile(), MusicAssistantEngine.propose(MusicAssistantProfile(), "hello"))
    }

    @Test
    fun previewBypassClearsOnlyTheTemporarySnapshotAndStateSurvivesSerialization() {
        val original = MusicAssistantSettingsSnapshot(
            bandGainsDb = List(10) { it.toFloat() },
            preset = "Custom",
            equalizerEnabled = false
        )
        val accepted = MusicAssistantEngine.acceptProfile(
            MusicAssistantState(optedIn = true),
            original,
            "track-1"
        )
        val preview = MusicAssistantEngine.beginPreview(accepted, original)
        val persisted = MusicAssistantStateCodec.decode(MusicAssistantStateCodec.encode(preview))
        val bypassed = MusicAssistantEngine.bypassPreview(persisted)

        assertNotNull(persisted.previewSnapshot)
        assertEquals(original, persisted.previewSnapshot)
        assertEquals(
            original.copy(version = 1, capturedAtMs = persisted.rollbackSnapshot!!.capturedAtMs),
            persisted.rollbackSnapshot
        )
        assertTrue(persisted.rollbackSnapshot!!.capturedAtMs > 0L)
        assertEquals(preview, persisted)
        assertNull(bypassed.previewSnapshot)
        assertEquals(original, persisted.previewSnapshot)

        val rolledBack = MusicAssistantEngine.completeRollback(bypassed, "track-1")
        assertNull(rolledBack.rollbackSnapshot)
        assertTrue(rolledBack.signals.any { it.type == MusicAssistantSignalType.REVERTED })
    }

    @Test
    fun recommendationsAndLibraryGroupsUseExplicitLocalSignals() {
        var state = MusicAssistantState(optedIn = true)
        val jazz = MusicAssistantProfile(name = "Warm jazz", mood = "jazz / warm")
        state = MusicAssistantEngine.record(state, "track-a", MusicAssistantSignalType.ACCEPTED, jazz)
        state = MusicAssistantEngine.record(state, "track-a", MusicAssistantSignalType.LIKE, jazz)
        state = MusicAssistantEngine.record(
            state,
            "track-c",
            MusicAssistantSignalType.ACCEPTED,
            jazz,
            albumId = "album-c"
        )
        state = MusicAssistantEngine.record(
            state,
            "track-b",
            MusicAssistantSignalType.DISLIKE,
            trackTitle = "Quiet track",
            artist = "Artist"
        )
        state = MusicAssistantEngine.record(
            state,
            "track-d",
            MusicAssistantSignalType.COMPLETED,
            MusicAssistantProfile(name = "Classical", mood = "classical")
        )
        state = MusicAssistantEngine.record(state, "track-e", MusicAssistantSignalType.ACCEPTED, jazz)
        state = MusicAssistantEngine.record(state, "track-e", MusicAssistantSignalType.SKIPPED, jazz)

        assertEquals("Warm jazz", MusicAssistantEngine.recommendedProfile(state, "track-a"))
        assertEquals("Warm jazz", MusicAssistantEngine.recommendedProfile(state, "track-new", "album-c"))
        assertEquals("Warm jazz", MusicAssistantEngine.recommendedProfile(state, "track-d", mood = "jazz"))
        assertNull(MusicAssistantEngine.recommendedProfile(state, "track-e"))
        assertNull(MusicAssistantEngine.recommendedProfile(state, "track-b"))
        assertEquals(2, MusicAssistantEngine.favoriteVibes(state)["jazz / warm"])
        assertEquals(1, MusicAssistantEngine.favoriteVibes(state)["classical"])
        assertEquals(
            listOf("Quiet track - Artist", "track-e"),
            MusicAssistantEngine.reviewCandidates(state)
        )
    }

    @Test
    fun rollbackSnapshotsAreVersionedPersistedAndCanBeSteppedBack() {
        val first = MusicAssistantSettingsSnapshot(
            bandGainsDb = List(10) { 1f },
            preset = "First",
            equalizerEnabled = true,
            graphicEq64Json = """{"filters":"original"}""",
            autoEqProfileId = "profile-1",
            autoEqProfile = "profile-data",
            doublePrecisionPeqEnabled = false
        )
        val second = MusicAssistantSettingsSnapshot(
            bandGainsDb = List(10) { 2f },
            preset = "Second",
            equalizerEnabled = false
        )
        var state = MusicAssistantState(optedIn = true)
        state = MusicAssistantEngine.acceptProfile(state, first, "track-1")
        val versionOne = state.rollbackSnapshot!!
        state = MusicAssistantEngine.acceptProfile(state, second, "track-1")
        val versionTwo = state.rollbackSnapshot!!

        assertEquals(1, versionOne.version)
        assertEquals(2, versionTwo.version)
        assertEquals(listOf(versionOne, versionTwo), state.rollbackHistory)

        val restored = MusicAssistantEngine.completeRollback(state, "track-1")
        assertEquals(versionOne, restored.rollbackSnapshot)
        assertEquals(listOf(versionOne), restored.rollbackHistory)

        val persisted = MusicAssistantStateCodec.decode(MusicAssistantStateCodec.encode(restored))
        assertEquals(restored.rollbackHistory, persisted.rollbackHistory)
        assertEquals(versionOne, persisted.rollbackSnapshot)
        assertEquals("""{"filters":"original"}""", persisted.rollbackSnapshot?.graphicEq64Json)
        assertEquals("profile-1", persisted.rollbackSnapshot?.autoEqProfileId)
        assertEquals("profile-data", persisted.rollbackSnapshot?.autoEqProfile)
        assertEquals(false, persisted.rollbackSnapshot?.doublePrecisionPeqEnabled)

        val finalRollback = MusicAssistantEngine.completeRollback(persisted, "track-1")
        assertNull(finalRollback.rollbackSnapshot)
        assertTrue(finalRollback.rollbackHistory.isEmpty())

        val afterRollback = MusicAssistantEngine.acceptProfile(finalRollback, first, "track-1")
        assertEquals(3, afterRollback.rollbackSnapshot?.version)
        assertEquals(3, afterRollback.rollbackVersionCounter)
    }

    @Test
    fun favoriteVibesExcludeNeutralAndNegativeTrackFeedback() {
        var state = MusicAssistantState(optedIn = true)
        val profile = MusicAssistantProfile(name = "Warm", mood = "warm")
        state = MusicAssistantEngine.record(state, "liked", MusicAssistantSignalType.LIKE, profile)
        state = MusicAssistantEngine.record(state, "neutral", MusicAssistantSignalType.ACCEPTED, profile)
        state = MusicAssistantEngine.record(state, "neutral", MusicAssistantSignalType.SKIPPED, profile)
        state = MusicAssistantEngine.record(state, "disliked", MusicAssistantSignalType.DISLIKE, profile)
        assertEquals(1, MusicAssistantEngine.favoriteVibes(state)["warm"])
    }

    @Test
    fun playbackTransitionsDistinguishSkipsFromCompletions() {
        assertEquals(
            MusicAssistantSignalType.COMPLETED,
            MusicAssistantEngine.playbackTransitionSignal(95_000L, 100_000L, false)
        )
        assertEquals(
            MusicAssistantSignalType.SKIPPED,
            MusicAssistantEngine.playbackTransitionSignal(40_000L, 100_000L, true)
        )
        assertNull(MusicAssistantEngine.playbackTransitionSignal(40_000L, 100_000L, false))
        assertNull(MusicAssistantEngine.playbackTransitionSignal(0L, 100_000L, true))
        assertNull(MusicAssistantEngine.playbackTransitionSignal(90_000L, 0L, true))
    }

    @Test
    fun revertedProfilesDoNotRemainTasteRecommendations() {
        val profile = MusicAssistantProfile(name = "Warm", mood = "warm")
        var state = MusicAssistantState(optedIn = true)
        state = MusicAssistantEngine.record(state, "track-r", MusicAssistantSignalType.ACCEPTED, profile)
        state = MusicAssistantEngine.record(state, "track-r", MusicAssistantSignalType.REVERTED, profile)
        assertNull(MusicAssistantEngine.recommendedProfile(state, "track-r"))
        assertNull(MusicAssistantEngine.favoriteVibes(state)["warm"])
    }

    @Test
    fun dynamicRangeFeedbackUsesTheRequestedDirection() {
        val less = MusicAssistantEngine.propose(MusicAssistantProfile(), "less dynamics")
        val more = MusicAssistantEngine.propose(MusicAssistantProfile(), "more dynamics")
        val lessCompressed = MusicAssistantEngine.propose(MusicAssistantProfile(), "less compressed")
        assertTrue(less.dynamicsDb < 0f)
        assertTrue(more.dynamicsDb > 0f)
        assertTrue(lessCompressed.dynamicsDb > 0f)
    }

    @Test
    fun promptsRequireOptInPlaybackAndRespectCooldown() {
        val enabled = MusicAssistantState(optedIn = true, playbackPromptsEnabled = true)
        assertTrue(MusicAssistantEngine.canShowPrompt(enabled, "track-1", true, 2_000_000L))
        assertFalse(MusicAssistantEngine.canShowPrompt(enabled, "track-1", false, 2_000_000L))
        assertFalse(
            MusicAssistantEngine.canShowPrompt(
                MusicAssistantEngine.markPromptShown(enabled, "track-1", 2_000_000L),
                "track-2",
                true,
                2_000_001L
            )
        )
        assertFalse(
            MusicAssistantEngine.canShowPrompt(
                enabled.copy(optedIn = false),
                "track-1",
                true,
                2_000_000L
            )
        )
    }
    @Test
    fun legacyAndPartiallyPopulatedAssistantPayloadsDecodeSafely() {
        val legacy = """{"optedIn":true,"draft":{"name":"Legacy","version":2},"signals":null}"""
        val decoded = MusicAssistantStateCodec.decode(legacy)

        assertTrue(decoded.optedIn)
        assertEquals("Legacy", decoded.draft.name)
        assertTrue(decoded.signals.isEmpty())
        assertTrue(decoded.profileHistory.isEmpty())
        assertEquals(MusicAssistantState(), MusicAssistantStateCodec.decodeOrDefault(null))
        assertEquals(MusicAssistantState(), MusicAssistantStateCodec.decodeOrDefault(42))
    }

    @Test
    fun linkedHashMapAndMalformedAssistantPayloadsFallBackWithoutClassCastException() {
        val signal = linkedMapOf<String, Any?>(
            "trackId" to "track-1",
            "albumId" to null,
            "trackTitle" to "Song",
            "artist" to "Artist",
            "type" to "LIKE",
            "profileName" to "Draft",
            "mood" to "balanced",
            "timestampMs" to 123L
        )
        val payload = linkedMapOf<String, Any?>(
            "optedIn" to true,
            "signals" to listOf(signal),
            "profileHistory" to emptyList<Any>(),
            "rollbackHistory" to emptyList<Any>()
        )

        val decoded = MusicAssistantStateCodec.decode(payload)
        assertTrue(decoded.optedIn)
        assertEquals("track-1", decoded.signals.single().trackId)
        assertEquals(MusicAssistantSignalType.LIKE, decoded.signals.single().type)

        assertEquals(MusicAssistantState(), MusicAssistantStateCodec.decodeOrDefault("{not-json"))
        assertEquals(MusicAssistantState(), MusicAssistantStateCodec.decodeOrDefault(linkedMapOf("signals" to "bad")))
    }

}
