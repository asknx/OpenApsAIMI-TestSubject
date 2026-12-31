package app.aaps

import androidx.datastore.core.DataStoreFactory
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class GluciferRewardsTest {
    private val today = LocalDate.of(2026, 12, 31)
    private val day = today.toEpochDay()
    private val empty = Journal(today, null, emptyMap(), null, null, null)

    @Test fun onlyCompletedDaysAtOrAbove75Qualify() {
        val history = empty.copy(tir = mapOf(today to 1.0, today.minusDays(1) to .75, today.minusDays(2) to .74999))
        val profile = RewardBook().collect(history)
        assertThat(profile.count(Pathway.BALANCE)).isEqualTo(1)
        assertThat(profile.credited(Pathway.BALANCE, day)).isTrue()
        assertThat(history.quests(6000).first().done).isTrue()
        assertThat(profile.collect(history)).isEqualTo(profile)
    }

    @Test fun monthsAwayAndMissingInputsDoNotRemoveAwards() {
        val history = empty.copy(meals = (0L..27L).map { today.minusDays(it) }.toSet())
        val first = RewardBook().collect(history)
        val later = first.collect(empty.copy(today = today.plusYears(1)))
        assertThat(later.earned(Pathway.JOURNAL, 28)).isTrue()
        assertThat(later.badges).isEqualTo(first.badges)
        assertThat(later.stars).isEqualTo(first.stars)
    }

    @Test fun modifiedStepGoalCannotRewriteEarlierDaysOrTakeAwayBadges() {
        val data = empty.copy(steps = mapOf(today.minusDays(1) to 5000L, today to 5000L))
        val unlocked = RewardBook(trackSteps = true).withGoals(day, PlayGoals(4500)).collect(data)
        assertThat(unlocked.count(Pathway.TRAIL)).isEqualTo(1)
        val later = unlocked.withGoals(day, PlayGoals(9000)).collect(data)
        assertThat(later.count(Pathway.TRAIL)).isEqualTo(1)
        assertThat(later.goal(day + 365).steps).isEqualTo(9000)
        assertThat(later.goal(day - 1).steps).isEqualTo(6000)
    }

    @Test fun noRewardForDoseOrAlertPreviews() {
        val start = RewardBook()
        assertThat(start.watch(day, Clip.FLASK).watch(day, Clip.BELL).watch(day, Clip.CAKE)).isEqualTo(start)
        assertThat(peacefulScenes.size).isEqualTo(Pathway.SCENES.stages.last())
    }

    @Test fun nonMedicalPlayCanUnlockLevelsButNeverTirOnlyPrizes() {
        var book = RewardBook()
        for (d in day..day + 50) {
            book = book.visit(d).watch(d, Clip.STAR).touch(d)
            repeat(5) { book = book.catchStar(d, it) }
        }
        assertThat(book.count(Pathway.PLAY)).isEqualTo(51)
        assertThat(book.count(Pathway.TRIO)).isEqualTo(51)
        assertThat(book.stars).isGreaterThan(100)
        assertThat(book.catchStar(day + 50, 2)).isEqualTo(book)
        val rare = (skies + pets + auras).filter { it.tirDays > 0 }
        assertThat(rare.isNotEmpty()).isTrue()
        assertThat(rare.none { it.available(book) }).isTrue()
        val withTir = book.collect(empty.copy(tir = (1L..28L).associate { today.minusDays(it) to .75 }))
        assertThat(pets.first { it.tirDays == 28 }.available(withTir)).isTrue()
        assertThat(pets.first { it.tirDays == 365 }.available(withTir)).isFalse()
    }

    @Test fun twoPassesThenResetAndLateDataRestoresRun() {
        val first = LocalDate.of(2026, 8, 2).toEpochDay()
        val credits = setOf(first, first+2, first+4, first+6)
        assertThat(tirRun(credits, first+4)).isEqualTo(TirRun(3, 3, 0))
        assertThat(tirRun(credits, first+5)).isEqualTo(TirRun(0, 3, 0))
        assertThat(tirRun(credits, first+6)).isEqualTo(TirRun(1, 3, 0))
        assertThat(tirRun(credits + (first+1), first+6)).isEqualTo(TirRun(5, 5, 0))
    }

    @Test fun passesUseGlucoseMonthEvenAcrossNewYear() {
        val first = LocalDate.of(2026, 12, 30).toEpochDay()
        val credits = setOf(first, first+4)
        assertThat(tirRun(credits, first+2)).isEqualTo(TirRun(1, 1, 0))
        assertThat(tirRun(credits, first+4)).isEqualTo(TirRun(2, 2, 1))
    }

    @Test fun dragonNeedsARealRunAndStaysUnlocked() {
        val broken = (1L..31L).filterNot { it in 10L..12L }.associate { today.minusDays(it) to .8 }
        val dragon = pets.first { it.tirDays == 28 }
        val book = RewardBook().collect(empty.copy(tir = broken))
        assertThat(book.count(Pathway.BALANCE)).isEqualTo(28)
        assertThat(dragon.available(book)).isFalse()
        val repaired = book.collect(empty.copy(tir = mapOf(today.minusDays(10) to .8)))
        assertThat(dragon.available(repaired)).isTrue()
        val later = repaired.collect(empty.copy(today = today.plusMonths(2)))
        assertThat(later.run.current).isEqualTo(0)
        assertThat(dragon.available(later)).isTrue()
        assertThat(later.earned(Pathway.BALANCE, 28)).isTrue()
    }

    @Test fun legacyRewardsSurviveWithoutPretendingTheyWereConsecutive() = runBlocking {
        val dates = (1..28).joinToString(",") { (day - 5 * it).toString() }
        val bytes = "version=1\ndays.balance=$dates\nlastScan=$day\nsky=0\npet=5\nstarDay=-1\nstarMask=0\n".toByteArray()
        val migrated = RewardFormat.readFrom(bytes.inputStream())
        assertThat(migrated.run.best).isLessThan(28)
        assertThat(pets[5].available(migrated)).isTrue()
        assertThat(pets[6].available(migrated)).isFalse()
    }

    @Test fun healthPathsAreIndependentAndOptional() {
        val data = empty.copy(steps = mapOf(today to 7000L), sleep = setOf(today))
        val disabled = RewardBook().collect(data)
        assertThat(disabled.count(Pathway.TRAIL) + disabled.count(Pathway.DREAM)).isEqualTo(0)
        val walk = disabled.copy(trackSteps = true).collect(data)
        assertThat(walk.count(Pathway.TRAIL)).isEqualTo(1)
        assertThat(walk.count(Pathway.DREAM)).isEqualTo(0)
        val sleep = disabled.copy(trackSleep = true).collect(data)
        assertThat(sleep.count(Pathway.TRAIL)).isEqualTo(0)
        assertThat(sleep.count(Pathway.DREAM)).isEqualTo(1)
        assertThat(sleep.copy(trackSleep = false).collect(data).earned(Pathway.DREAM, 1)).isTrue()
        assertThat(skies[RewardBook().sky].available(disabled)).isTrue()
    }

    @Test fun actualDataStoreSurvivesReopening(@TempDir dir: File) = runBlocking {
        val file = File(dir, "glucifer.game")
        val expected = RewardBook().withGoals(day, PlayGoals(8500)).visit(day).watch(day, Clip.STAR)
            .touch(day).catchStar(day, 2).copy(sky = 1, pet = 7, aura = 1, trackSleep = true)
        val first = SupervisorJob()
        try {
            val store = DataStoreFactory.create(RewardFormat, scope = CoroutineScope(first + Dispatchers.IO)) { file }
            store.updateData { expected }
        } finally {
            first.cancelAndJoin()
        }
        val second = SupervisorJob()
        try {
            val reopened = DataStoreFactory.create(RewardFormat, scope = CoroutineScope(second + Dispatchers.IO)) { file }
            assertThat(reopened.data.first()).isEqualTo(expected)
        } finally {
            second.cancelAndJoin()
        }
    }
}
