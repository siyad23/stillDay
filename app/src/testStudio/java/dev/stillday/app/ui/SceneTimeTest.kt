package dev.stillday.app.ui

import dev.stillday.app.StudioSample
import dev.stillday.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class SceneTimeTest {
    private val day = LocalDate.of(2026,11,25) // Wednesday
    private val prefs = StudioSample.preferences
    private val data = StudioSample.create(day,prefs)
    private val noon = day.atTime(12,0)

    @Test fun movedOrCancelledClassChangesStageAndLiveGlanceTogether() {
        val lab = data.occurrences.first { it.courseId=="demo-lab" && it.originalDate==day.toString() }
        val moved = data.copy(occurrences=data.occurrences.map { if(it==lab) it.copy(start=day.atTime(16,0).toString(),
            end=day.atTime(17,0).toString(),location="Annex 3",overridden=true) else it })
        val timeline = SceneTime.live(noon,moved,prefs)
        assertFalse(timeline.active(noon).any { it.kind == DayBlockKind.LAB })
        assertEquals("Annex 3",timeline.active(day.atTime(16,20)).first().detail)
        val cancelled = moved.copy(occurrences=moved.occurrences.map { if(it.id==lab.id) it.copy(cancelled=true) else it })
        assertFalse(SceneTime.live(noon,cancelled,prefs).blocks.any { it.id=="class:${lab.id}" })
        assertNotEquals(lab.id,TodayGlance.build(noon,cancelled,prefs).lesson?.id)
    }

    @Test fun weekdaySkipAndJummahComeFromResolvedSchedule() {
        val skipped = data.copy(meals=data.meals.map { if(it.weekday==3 && it.slot=="Lunch") it.copy(defaultPlan=MealDefault.SKIP) else it })
        assertFalse(SceneTime.live(noon,skipped,prefs).blocks.any { it.title=="Lunch" })
        assertNotEquals("Lunch",TodayGlance.build(noon,skipped,prefs).meal?.value?.slot)
        val friday = day.plusDays(2)
        val prayer = SceneTime.live(friday.atTime(13,35),data,prefs).active(friday.atTime(13,35)).first()
        assertEquals("Jummah",prayer.title)
        assertEquals(friday.atTime(13,30),prayer.start)
        assertEquals(friday.atTime(13,55),prayer.end)
    }

    @Test fun overlappingExamWinsUntilItsExclusiveEnd() {
        val exam = data.assessments.first().copy(at=day.atTime(11,0).toString(),durationMinutes=30)
        val timeline=SceneTime.live(noon,data.copy(assessments=listOf(exam)),prefs)
        assertEquals(listOf(DayBlockKind.ASSESSMENT,DayBlockKind.LAB),timeline.active(day.atTime(11,0)).map { it.kind })
        assertEquals(DayBlockKind.LAB,timeline.active(day.atTime(11,30)).first().kind)
    }

    @Test fun beforeFajrUsesPriorWakeAndNewDayStartsAtWake() {
        val early = day.atTime(2,0)
        val timeline=SceneTime.live(early,data,prefs)
        assertEquals(day.minusDays(1),timeline.schedule.date)
        assertEquals(DayBlockKind.SLEEP,timeline.active(early).first().kind)
        assertEquals(early,timeline.at(timeline.offset(early)))
        assertEquals(day,SceneTime.live(DayPlanner.wake(day,prefs),data,prefs).schedule.date)
    }

    @Test fun emptyClassDayKeepsFreeTimeAndSelectedTopicsArePreviewable() {
        val empty=SceneTime.live(noon,Snapshot(),prefs.copy(autoFillDay=false))
        assertEquals(DayBlockKind.REST,empty.active(noon).first().kind)
        val sample=SceneTime.live(noon,data,prefs)
        val studied=sample.blocks.first { it.manual }
        assertEquals("Kirchhoff's laws",studied.detail)
        assertEquals(studied,sample.active(studied.start).first())
        assertTrue(sample.blocks.any { it.kind==DayBlockKind.PREPARATION && it.minutes==10 })
    }
}
