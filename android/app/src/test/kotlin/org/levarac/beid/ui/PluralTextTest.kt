package org.levarac.beid.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Instant
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.levarac.beid.R
import org.levarac.beid.persistence.ProofRecord
import org.levarac.beid.persistence.ProofRecordStore
import org.levarac.beid.ui.designsystem.SensingRadarPeer
import org.levarac.beid.ui.designsystem.SensingRadarProjection
import org.levarac.beid.ui.screens.RecordsByEventRoute
import org.levarac.beid.ui.screens.RecordsHomeRoute
import org.levarac.beid.ui.theme.BeidAppTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The texts are in English, so a phone in Japanese has to show the English singular for one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP")
class PluralTextTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun oneIsSingularOnAPhoneInJapanese() {
        assertEquals("1 record saved today", context.pluralText(R.plurals.today_summary_record_count, 1, 1))
        assertEquals("2 records saved today", context.pluralText(R.plurals.today_summary_record_count, 2, 2))
        assertEquals(
            "1 device heard in the last 5 minutes",
            SensingRadarProjection.accessibilitySummary(listOf(SensingRadarPeer("a", null)), 0, 1, context),
        )
    }

    @Test
    @Config(qualifiers = "ar-rEG")
    fun digitsStayThoseOfThePhone() {
        assertEquals("٣ records saved today", context.pluralText(R.plurals.today_summary_record_count, 3, 3))
    }

    @Test
    fun recordsHomeCountsOneRecordAndOneEvent() {
        val store = storeWithOneRecord()
        composeTestRule.setContent {
            BeidAppTheme { RecordsHomeRoute(store, onOpenRecord = {}, onOpenToday = {}, onOpenByEvent = {}) }
        }
        composeTestRule.onNodeWithText("1 record · 1 event", ignoreCase = true).assertIsDisplayed()
    }

    @Test
    fun eventListCountsOneSession() {
        val store = storeWithOneRecord()
        composeTestRule.setContent {
            BeidAppTheme { RecordsByEventRoute(store, onOpenEventRecords = {}) }
        }
        composeTestRule.onNodeWithText("1 session →", ignoreCase = true).assertIsDisplayed()
    }

    private fun storeWithOneRecord(): ProofRecordStore {
        val file = File(context.cacheDir, "plural-text-test.json")
        check(!file.exists() || file.delete())
        return ProofRecordStore(file).apply {
            add(ProofRecord(UUID(0, 1), "expo", Instant.parse("2026-12-25T03:00:00Z"), 1, eventName = "Expo"))
        }
    }
}
