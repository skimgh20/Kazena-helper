package com.skimgh.kazenahelper

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v1.0.4: CZN 길잡이(loadczn.pages.dev) 데이터 적용 검증.
 * PC tests/test_v045_guide_data.py 와 같은 케이스.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuideDataTest {

    private lateinit var data: GameData

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        data = DataRepository(context).loadBundled()
    }

    @Test
    fun allCombatantsHaveCards() {
        assertEquals(42, data.jobOf.size)
        assertEquals(data.jobOf.keys, data.combatantCards.keys)
    }

    @Test
    fun guideTeamsLoadedAndUsed() {
        assertEquals(256, data.guideTeams.size)
        val rec = Logic.recommend(listOf("레이", "메이린", "베로니카"), data)
        assertTrue(rec.complete.isNotEmpty())
    }

    @Test
    fun tierNotInvented() {
        assertEquals(10, data.tier.size)
    }
}
