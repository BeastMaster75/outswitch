package com.outswitch.accessibility

import android.content.Context
import android.provider.Settings
import java.io.File

/** One liveness heartbeat: `SystemClock.uptimeMillis()` and `Settings.Global.BOOT_COUNT` when written. */
data class Heartbeat(val uptimeMs: Long, val bootCount: Int)

internal fun currentBootCount(context: Context): Int =
    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

interface HeartbeatStore {
    fun read(): Heartbeat?
    fun write(heartbeat: Heartbeat)
    fun clear()
}

/** Stores the heartbeat as "<uptimeMs> <bootCount>" in one file, replaced atomically. */
class FileHeartbeatStore(private val file: File) : HeartbeatStore {
    override fun read(): Heartbeat? {
        val parts = runCatching { file.readText().trim().split(' ') }.getOrNull() ?: return null
        if (parts.size != 2) return null
        val uptime = parts[0].toLongOrNull() ?: return null
        val boot = parts[1].toIntOrNull() ?: return null
        return Heartbeat(uptime, boot)
    }

    override fun write(heartbeat: Heartbeat) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText("${heartbeat.uptimeMs} ${heartbeat.bootCount}")
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "heartbeat rename failed" }
        }
    }

    override fun clear() {
        file.delete()
    }

    companion object {
        fun forFilesDir(filesDir: File): FileHeartbeatStore = FileHeartbeatStore(File(filesDir, "accessibility_heartbeat"))
    }
}
