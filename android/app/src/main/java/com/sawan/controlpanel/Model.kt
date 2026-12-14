package com.sawan.controlpanel

import org.json.JSONObject

data class Tile(
    val id: String,
    val type: String,           // "app" | "action"
    val app: String? = null,    // bundle id
    val action: String? = null,
    val arg: String? = null,
    val label: String? = null,
    val name: String? = null,   // app display name (from Mac)
) {
    val title: String get() = label ?: name ?: ACTIONS[action]?.label ?: app ?: "?"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type)
        app?.let { put("app", it) }
        action?.let { put("action", it) }
        arg?.let { put("arg", it) }
        label?.let { put("label", it) }
    }

    companion object {
        fun from(o: JSONObject) = Tile(
            id = o.getString("id"),
            type = o.getString("type"),
            app = o.str("app"),
            action = o.str("action"),
            arg = o.str("arg"),
            label = o.str("label"),
            name = o.str("name"),
        )

        fun newId() = "t" + java.lang.Long.toHexString(System.nanoTime() xor (Math.random() * Long.MAX_VALUE).toLong())
    }
}

data class AppEntry(val id: String, val name: String)

data class MacWindow(val id: Long, val title: String, val minimized: Boolean)

/** [windows] is null while loading. */
data class WindowSheet(val appId: String, val windows: List<MacWindow>?)

data class TaskList(val id: String, val name: String, val color: String)

/** [due] is epoch millis; [priority] is TickTick's 0 none, 1 low, 3 medium, 5 high. */
data class TaskItem(
    val id: String, val projectId: String, val title: String,
    val priority: Int, val allDay: Boolean, val due: Long?,
)

/** argHint != null means the action needs an argument entered by the user. */
data class ActionMeta(val glyph: String, val label: String, val argHint: String? = null)

val ACTIONS = linkedMapOf(
    "play_pause" to ActionMeta("⏯", "Play/Pause"),
    "prev_track" to ActionMeta("⏮", "Previous"),
    "next_track" to ActionMeta("⏭", "Next"),
    "volume_down" to ActionMeta("🔉", "Volume −"),
    "volume_up" to ActionMeta("🔊", "Volume +"),
    "mute" to ActionMeta("🔇", "Mute"),
    "mission_control" to ActionMeta("▦", "Mission Ctrl"),
    "lock_screen" to ActionMeta("🔒", "Lock"),
    "display_sleep" to ActionMeta("🌙", "Display off"),
    "open_url" to ActionMeta("🌐", "Open URL", "https://github.com"),
    "open_path" to ActionMeta("📁", "Open folder", "~/Downloads"),
    "shortcut" to ActionMeta("⚡", "Shortcut", "Shortcut name"),
    "keys" to ActionMeta("⌘", "Keys", "cmd+shift+a"),
    "tasks_today" to ActionMeta("☑", "Today"),
)

fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) getString(k) else null
