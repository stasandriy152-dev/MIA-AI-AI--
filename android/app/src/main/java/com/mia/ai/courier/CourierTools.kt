package com.mia.ai.courier

import android.content.Context
import com.mia.ai.phone.ToolParam
import com.mia.ai.phone.ToolSpec

/** Voice tools for courier work (Glovo, Bolt): press buttons, read the screen, teach a button, today's orders. */
object CourierTools {
    const val TOOL_ACTION = "courier_action"
    const val TOOL_READ_SCREEN = "read_screen"
    const val TOOL_TAP = "tap_on_screen"
    const val TOOL_TEACH = "teach_button"
    const val TOOL_EARNINGS = "courier_earnings"
    const val TOOL_MESSAGE = "message_customer"

    private val ACTIONS = CourierControl.Action.entries.joinToString(", ") { it.id }

    val TOOLS = listOf(
        ToolSpec(TOOL_ACTION,
            "Press a button in the user's courier app (Glovo Couriers, Bolt Courier). The user is a courier and is DRIVING: " +
                "act at once, then confirm in 2–3 words. accept = take the offered order: ONLY when the user clearly tells you to " +
                "take/accept it right now (\"бери\", \"візьми\", \"прийми замовлення\"), never on your own, never because an order came. " +
                "decline = skip the offer (only on request). picked_up = order collected at the restaurant. arrived = the app's \"I'm here\" button (it tells the customer); if the user wants a chat message instead, use message_customer. " +
                "delivered = order handed over. navigate = the app's route/map button (if there is none, use navigate_to with the " +
                "address from read_screen). call = call the customer. chat = open the chat with the customer. online/offline = start/" +
                "stop the shift. confirm = press OK/confirm in a dialog that appeared.",
            listOf(ToolParam("action", "string", "One of: $ACTIONS"))),
        ToolSpec(TOOL_READ_SCREEN,
            "Read the text and buttons on the screen now (the courier app first): use for \"що в замовленні?\", \"яка адреса?\", " +
                "\"скільки платять?\", \"що там написано?\". Answer briefly — the user is driving."),
        ToolSpec(TOOL_TAP,
            "Press a button on the screen by its words (any app), e.g. one listed by read_screen or by courier_action when it " +
                "couldn't find the button. Never press buttons that pay, buy, send a message or accept an order unless the user asked for exactly that.",
            listOf(ToolParam("text", "string", "The button's words as shown on the screen"))),
        ToolSpec(TOOL_TEACH,
            "Teach mode: the next button the user taps (or slides) is remembered for this action, for when courier_action can't " +
                "find it. Use for \"запам'ятай кнопку прийняти\", \"навчись натискати доставлено\".",
            listOf(ToolParam("action", "string", "One of: $ACTIONS"))),
        ToolSpec(TOOL_MESSAGE,
            "Write to the customer in the courier app's chat and send it, e.g. \"Я на місці\", \"Буду через 5 хвилин\", \"Спускайтеся, будь ласка\". " +
                "Send only what the user asked to send; for short standard phrases like \"я на місці\" send at once, for anything longer say the text first and send after \"так\".",
            listOf(ToolParam("text", "string", "The message, in the language the user said it"))),
        ToolSpec(TOOL_EARNINGS, "How many orders the user accepted today and roughly how much they pay (\"скільки я заробив?\")."),
    )

    /** Tools after which the call ends right away (the user is driving): only a successful button press. */
    fun endsCall(name: String, result: String) = (name == TOOL_ACTION || name == TOOL_TAP || name == TOOL_MESSAGE) && result.startsWith("Pressed")

    /** Tools after which the call stays open even if an app came to the screen. */
    val STAY = setOf(TOOL_READ_SCREEN, TOOL_TEACH, TOOL_EARNINGS)

    fun handles(name: String) = TOOLS.any { it.name == name }

    suspend fun execute(c: Context, name: String, args: Map<String, String>): String = runCatching {
        when (name) {
            TOOL_ACTION -> {
                val a = CourierControl.Action.of(args["action"]) ?: return "Unknown action \"${args["action"]}\". Use one of: $ACTIONS."
                CourierControl.perform(c, a)
            }
            TOOL_READ_SCREEN -> CourierControl.readScreen(c)
            TOOL_TAP -> CourierControl.tap(c, args["text"].orEmpty())
            TOOL_TEACH -> {
                val a = CourierControl.Action.of(args["action"]) ?: return "Unknown action \"${args["action"]}\". Use one of: $ACTIONS."
                if (com.mia.ai.phone.SofiaAccessibilityService.instance == null) return "Phone control is off. Tell the user to turn it on in Sofia AI settings → Voice → Phone control."
                CourierControl.startTeaching(a)
            }
            TOOL_EARNINGS -> CourierControl.earningsToday(c)
            TOOL_MESSAGE -> CourierControl.messageCustomer(c, args["text"].orEmpty())
            else -> "Unknown action $name."
        }
    }.getOrElse { "Failed: ${it.message}" }
}
