package com.yusuaois.stillalive.core.platform.recording

import android.content.Context
import android.net.Uri
import com.yusuaois.stillalive.core.common.Logger
import com.yusuaois.stillalive.core.sensing.recording.RecordingProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class ProtocolEntry(val protocol: RecordingProtocol, val builtIn: Boolean)

/**
 * Recording protocols: built-in ones from `assets/protocols/` and imported ones in `files/protocols/`. Imports are
 * validated, and an import with a built-in protocol's id is rejected.
 */
class ProtocolStore(private val context: Context, private val logger: Logger) {
    private val dir = File(context.filesDir, "protocols")
    private val state = MutableStateFlow(load())

    val protocols: StateFlow<List<ProtocolEntry>> = state.asStateFlow()

    fun find(id: String): RecordingProtocol? = state.value.firstOrNull { it.protocol.id == id }?.protocol

    /** Reads, validates and stores a protocol file chosen by the user; the error message is shown as is. */
    fun import(uri: Uri): Result<RecordingProtocol> = runCatching {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: error("Cannot read the file")
        val protocol = RecordingProtocol.parse(text)
        require(state.value.none { it.builtIn && it.protocol.id == protocol.id }) { "'${protocol.id}' is a built-in protocol; use another id" }
        dir.mkdirs()
        File(dir, "${protocol.id}.json").writeText(text)
        state.value = load()
        logger.info(TAG, "Protocol imported: ${protocol.id} v${protocol.version}")
        protocol
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
        state.value = load()
    }

    private fun load(): List<ProtocolEntry> {
        val builtIn = context.assets.list("protocols").orEmpty().filter { it.endsWith(".json") }.sorted().mapNotNull { name ->
            parse(name) { context.assets.open("protocols/$name").bufferedReader().use { it.readText() } }?.let { ProtocolEntry(it, true) }
        }
        val imported = dir.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }.mapNotNull { f ->
            parse(f.name) { f.readText() }?.let { ProtocolEntry(it, false) }
        }
        return builtIn.sortedBy { if (it.protocol.id == DEFAULT_ID) 0 else 1 } + imported
    }

    private fun parse(name: String, read: () -> String): RecordingProtocol? = try {
        RecordingProtocol.parse(read())
    } catch (e: Exception) {
        logger.warn(TAG, "Invalid protocol $name: ${e.message}")
        null
    }

    companion object {
        const val DEFAULT_ID = "pocket_default"
        private const val TAG = "recording"
    }
}
