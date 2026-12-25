package com.misura.phone.widget

import com.misura.core.agent.RunningFor
import com.misura.core.agent.Tool
import com.misura.core.agent.ToolSpec
import com.misura.core.widget.HabitRecord
import com.misura.core.widget.HabitSpec
import com.misura.core.widget.Size
import com.misura.core.widget.WidgetGate
import com.misura.core.widget.app
import com.misura.core.widget.encode
import com.misura.core.widget.parseHabit
import com.misura.core.widget.refusal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.coroutineContext

private fun obj(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) = buildJsonObject {
    put("type", "OBJECT")
    put("properties", JsonObject(props.toMap()))
    if (required.isNotEmpty()) put("required", JsonArray(required.map { JsonPrimitive(it) }))
}
private fun type(t: String) = buildJsonObject { put("type", t) }

/** The tool's one argument: the habit description (widgets spec §6) as an object, every field typed so the model can't get the shape wrong. */
private val DESCRIPTION_SCHEMA = obj("description" to obj(
    "title" to type("STRING"),
    "target" to obj("type" to type("STRING"), "pkg" to type("STRING"), "id" to type("STRING"), required = listOf("type")),
    "window" to obj("from" to type("STRING"), "until" to type("STRING"), required = listOf("from", "until")),
    "done" to obj("finish" to type("BOOLEAN"), "tap" to type("BOOLEAN")),
    "whenDone" to type("STRING"), "size" to type("STRING"),
    required = listOf("title", "target", "window", "done")), required = listOf("description"))

/** The pick card's three choices, one per size, in [Size] order: a tap's index is the size it keeps. */
val PICK_CHOICES = Size.entries.map { "Add " + it.name.lowercase() }

/**
 * Phase 2 of Home widgets (spec §6): the model turns the owner's words into a habit description, the same one the debug loader takes
 * (one parser, one [refusal]). A refused description goes back to the model with its reason and nothing is shown; a valid one becomes
 * a pick card (the three sizes as real tiles). Only the owner's Add tap keeps it ([WidgetGate]: the description the card drew, at the
 * size it was on). Always a new widget: changing an existing one is Home's own menu (Rename, Change size) or Remove (accepted limit).
 */
class MakeWidgetTool(
    private val store: RoomWidgetStore,
    private val installed: (String) -> Boolean,
    /** Why Misura may not work with an app (App control), or null: the refusal other tools give (Codex P2, 23 Dec). */
    private val refusal: (String) -> String? = { null },
    private val gate: WidgetGate = WidgetGate(),
    private val clock: () -> Long = System::currentTimeMillis,
) : Tool {
    override val spec = ToolSpec("make_widget",
        "Make a Home widget for a daily habit the user asks for (\"a widget for my daily meditation\"). First ask at most two questions, one at a time with ask and short choices, " +
            "only for what you can't infer: \"Tick it when you finish a session, or tick it yourself?\" and \"When should it show?\" (a time window, or all day). " +
            "Then call this with description, a JSON object: {\"title\": short name without the app's name, \"target\": {\"type\":\"app\",\"pkg\": the app's package}, " +
            "or {\"type\":\"action\",\"pkg\",\"id\"} when the habit is one of the app's reviewed actions (shortcut action=targets lists them; " +
            "it plays or opens the thing itself, not just the app), " +
            "\"window\": {\"from\":\"HH:mm\",\"until\":\"HH:mm\"} (the day runs 04:00 to 04:00; all day = 04:00 to 04:00), " +
            "\"done\": {\"finish\":true} or {\"tap\":true}, \"whenDone\": \"tick\" or \"hide\", \"size\": \"small\", \"medium\" or \"large\"}. " +
            "This shows the user the sizes on a card; their tap adds it, and the app tells you what the tap did: say only that, in two or three words. " +
            "Words that come with a note that they change the widget card are a change to it: call again with the whole changed description, and the card is replaced.",
        DESCRIPTION_SCHEMA)

    override fun label(args: JsonObject) = "Making a widget"
    /** The step shows the habit's app mark, as the approved mockup. */
    override fun appFor(args: JsonObject): String? =
        when (val d = args["description"]) { is JsonObject -> d.toString(); is JsonPrimitive -> d.content; else -> null }?.let { runCatching { parseHabit(withActionLink(it)).app }.getOrNull() }
    override fun summary(result: JsonObject) = (result["summary"] as? JsonPrimitive)?.content
    fun answered(id: String, choice: Int, shown: String?) = gate.answered(id, choice, shown?.let { runCatching { parseHabit(it) }.getOrNull() })
    fun outcome(id: String) = gate.outcome(id)
    fun stopped(session: String?) = gate.revoke(session)
    private fun err(m: String) = buildJsonObject { put("error", m) }

    override suspend fun run(args: JsonObject): JsonObject {
        // The object the schema asks for; a JSON string is read the same way. One parser either way: the debug loader's.
        val raw = when (val d = args["description"]) { is JsonObject -> d.toString(); is JsonPrimitive -> d.takeIf { it.isString }?.content; else -> null }
            ?: return err("description required (a JSON object)")
        val text = runCatching { withActionLink(raw) }.getOrElse { return err(it.message ?: "bad target") }
        val spec = runCatching { parseHabit(text) }.getOrElse { return err("not a widget description (${it.message?.lineSequence()?.firstOrNull()?.take(160)})") }
        spec.refusal(installed)?.let { return err(it) }
        spec.app?.let(refusal)?.let { return err("$it.") }
        val r = gate.offer(spec, coroutineContext[RunningFor]?.session) { chosen -> keep(chosen) }
        return when (r) {
            is WidgetGate.Result.Done -> buildJsonObject { put("summary", r.summary) }
            is WidgetGate.Result.Ask -> buildJsonObject {
                put("askUser", buildJsonObject {
                    put("id", r.id); put("title", "Pick a size"); put("widget", spec.encode())
                    put("choices", JsonArray(PICK_CHOICES.map { JsonPrimitive(it) }))
                })
            }
        }
    }

    /**
     * A reviewed action ({type:action, pkg, id}) becomes its fixed link, the lookup Home shortcuts use (decision 15 Dec: the model picks an
     * id, code owns the destination). Only app and action targets come from the model: a link or an app shortcut it writes itself is refused
     * (Codex P2: Play would run it without the card naming it). Stored habits keep the link form, as the debug loader's.
     */
    private fun withActionLink(text: String): String {
        val d = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return text // the parser says why
        val t = d["target"] as? JsonObject ?: return text
        fun f(k: String) = (t[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val link = when (f("type")) {
            "app" -> return text
            "action" -> com.misura.core.shortcut.appActionLink(f("pkg").orEmpty(), f("id").orEmpty())
                ?: throw IllegalArgumentException("no reviewed action ${f("id")} in ${f("pkg")}: use {type:app}")
            else -> throw IllegalArgumentException("target must be {type:app} or {type:action}: pick a reviewed action from shortcut targets, never a link")
        }
        return JsonObject(d + ("target" to buildJsonObject { put("type", "link"); put("template", link.template.name); put("param", link.param) })).toString()
    }

    /** The Add tap, from the card's own thread: a small encrypted row (simplification: blocks that thread for the write). */
    private fun keep(chosen: HabitSpec): String = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        store.put(HabitRecord("w-" + UUID.randomUUID(), chosen, createdAt = clock()))
        "Added to Home: ${chosen.title}, ${chosen.size.name.lowercase()}"
    }
}
