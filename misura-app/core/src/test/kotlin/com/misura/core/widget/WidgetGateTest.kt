package com.misura.core.widget

import com.misura.core.shortcut.Target
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

/** Phase 2: the pick card's Add tap keeps exactly the description it showed, at the size it was on (digest over both). */
class WidgetGateTest {
    private var now = 0L
    private val gate = WidgetGate({ now })
    private val kept = mutableListOf<HabitSpec>()
    private val spec = HabitSpec(title = "Daily practice", target = Target.App("com.example.audio"), window = HabitWindow("04:00", "12:00"), done = DoneRule(media = MediaRule(10)))
    private fun offer(s: HabitSpec = spec, session: String = "s1") = gate.offer(s, session) { kept += it; "Added ${it.title}, ${it.size.name.lowercase()}" }

    @Test fun addKeepsTheShownDescriptionAtTheChosenSize() {
        val id = (offer() as WidgetGate.Result.Ask).id
        id.startsWith("wd:") shouldBe true
        gate.answered(id, Size.LARGE.ordinal, spec)
        kept shouldBe listOf(spec.copy(size = Size.LARGE))
        gate.outcome(id) shouldBe "Added Daily practice, large"
    }

    @Test fun aChangedDescriptionReplacesTheCardAndAnOldTapAddsNothing() {
        val old = (offer() as WidgetGate.Result.Ask).id
        val new = (offer(spec.copy(title = "Morning sit")) as WidgetGate.Result.Ask).id
        new shouldNotBe old
        gate.answered(old, Size.MEDIUM.ordinal, spec)
        kept shouldBe emptyList()
        gate.outcome(old)!! shouldContain "replaced"
        gate.answered(new, Size.SMALL.ordinal, spec.copy(title = "Morning sit"))
        kept.single().title shouldBe "Morning sit"
    }

    @Test fun theSameDescriptionAgainAfterTheTapSaysWhatTheTapDid() {
        val id = (offer() as WidgetGate.Result.Ask).id
        gate.answered(id, Size.MEDIUM.ordinal, spec)
        (offer() as WidgetGate.Result.Done).summary shouldBe "Added Daily practice, medium"
        kept.size shouldBe 1
    }

    @Test fun anotherSessionsCardStays() {
        val a = (offer(session = "a") as WidgetGate.Result.Ask).id
        offer(session = "b")
        gate.answered(a, 1, spec); kept.size shouldBe 1
    }

    @Test fun expiredOrNoAnswerAddsNothing() {
        val id = (offer() as WidgetGate.Result.Ask).id
        gate.answered(id, -1, spec); kept shouldBe emptyList()
        val id2 = (offer() as WidgetGate.Result.Ask).id
        now += 6 * 60_000
        gate.answered(id2, 1, spec); kept shouldBe emptyList()
    }

    @Test fun aCardThatShowedSomethingElseAddsNothing() {
        val id = (offer() as WidgetGate.Result.Ask).id
        gate.answered(id, 1, spec.copy(window = HabitWindow("04:00", "04:00")))
        kept shouldBe emptyList()
        gate.outcome(id)!! shouldContain "did not show"
    }

    @Test fun theDigestCoversDescriptionAndSize() {
        spec.digest(Size.MEDIUM) shouldNotBe spec.digest(Size.LARGE)
        spec.digest(Size.MEDIUM) shouldNotBe spec.copy(window = HabitWindow("04:00", "11:00")).digest(Size.MEDIUM)
        spec.digest(Size.MEDIUM) shouldBe spec.copy(size = Size.SMALL).digest(Size.MEDIUM) // the chosen size, not the suggested one
    }

    @Test fun aPickCardKeepsItsThreeSizesAndItsDescription() {
        val r = kotlinx.serialization.json.buildJsonObject {
            put("askUser", kotlinx.serialization.json.buildJsonObject {
                put("id", kotlinx.serialization.json.JsonPrimitive("wd:1")); put("title", kotlinx.serialization.json.JsonPrimitive("Pick a size"))
                put("widget", kotlinx.serialization.json.JsonPrimitive(spec.encode()))
                put("choices", kotlinx.serialization.json.JsonArray(listOf("Add small", "Add medium", "Add large").map { kotlinx.serialization.json.JsonPrimitive(it) }))
            })
        }
        val q = com.misura.core.agent.toolQuestion(r)!!
        q.choices shouldBe listOf("Add small", "Add medium", "Add large")
        parseHabit(q.widget!!) shouldBe spec
    }
}
