package com.misura.core.widget

import com.misura.core.shortcut.Target
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class AppWidgetsTest {
    private val fl = appWidgetReader("com.freeletics.lite")!!

    @Test fun theLineIsTheFirstTwoWordedTextsWithoutTheDoneText() {
        fl.line(listOf(" Today's workout ", "·", "Burpees", "20 min")) shouldBe "Today's workout · Burpees"
        fl.line(listOf("Well done", "1 of 3 sessions")) shouldBe "1 of 3 sessions"
        fl.line(listOf("·", "")) shouldBe null
        fl.isDone(listOf("well done ", "1 of 3 sessions")) shouldBe true
        fl.isDone(listOf("Today's workout")) shouldBe false
    }

    @Test fun doneCountsOnlyAsAChangeSeenAfterTheStart() {
        // "Well done" already showing (yesterday's, or a workout before the check-in) is never a change.
        WidgetSeen().saw(true, 10).doneAfter(0) shouldBe null
        val trained = WidgetSeen().saw(false, 10).saw(true, 20)
        trained.doneAfter(5) shouldBe 20
        trained.doneAfter(15) shouldBe null // not done was last seen before the start
        trained.saw(true, 30) shouldBe trained // still done: the first time it was seen done stays
        trained.saw(false, 40) shouldBe WidgetSeen(notDoneAt = 40) // a new day's workout
    }

    @Test fun widgetDoneNeedsAReviewedReader() {
        fun spec(pkg: String) = HabitSpec(title = "Training Day", target = Target.App(pkg), window = HabitWindow("04:00", "04:00"), done = DoneRule(widget = true))
        spec("com.freeletics.lite").refusal { true } shouldBe null
        spec("com.example.workout").refusal { true }!! shouldContain "widget"
        spec("com.freeletics.lite").copy(done = DoneRule(widget = true, tap = true)).refusal { true }!! shouldContain "exactly one"
    }
}
