package com.arzumani.hmdroid

import java.io.File
import java.util.UUID

/**
 * Temporary copies of private content: files handed to another app, and picked files on their way to a stage.
 * Each belongs to one signed-in session. Ending the session deletes them, takes back what other apps were
 * granted, and stops a writer still at work: it may finish its bytes, but nothing it wrote stays.
 */
internal class PrivateFiles(private val root: File, private val legacy: List<File> = emptyList(), private val revoke: (File) -> Unit = {}) {
    private val gate = Any()
    private var current: Lease? = null

    /** A process that died kept its files; none belongs to a session of this one. */
    fun purge() = synchronized(gate) {
        legacy.forEach { it.deleteRecursively() }
        root.listFiles().orEmpty().filter { it != current?.directory }.forEach { it.deleteRecursively() }
    }

    fun bytes(): Long = (legacy + root).sumOf { folder -> folder.walk().filter { it.isFile }.sumOf { it.length() } }

    /** Deletes what is here and lets the session go on. */
    fun clear(): Unit = synchronized(gate) {
        current?.granted?.let { granted -> granted.forEach { runCatching { revoke(it) } }; granted.clear() }
        (legacy + root.listFiles().orEmpty()).forEach { it.deleteRecursively() }
    }

    fun lease(owner: String): Lease = synchronized(gate) {
        current?.takeIf { it.owner == owner } ?: run { retire(); Lease(owner).also { current = it } }
    }

    fun retire(): Unit = synchronized(gate) {
        val ended = current ?: return
        current = null
        ended.granted.forEach { runCatching { revoke(it) } }
        ended.granted.clear()
        ended.directory.deleteRecursively()
        legacy.forEach { it.deleteRecursively() }
    }

    inner class Lease internal constructor(val owner: String) {
        internal val directory = File(root, UUID.randomUUID().toString())
        internal val granted = mutableSetOf<File>()
        val live: Boolean get() = synchronized(gate) { current === this }

        fun write(folder: String, name: String, fill: (File) -> Unit): File {
            require(folder.matches(Regex("[a-z]+")) && '/' !in name && name.isNotBlank())
            val file = synchronized(gate) {
                check(current === this) { "The session has ended" }
                val parent = File(directory, folder).apply { check(mkdirs() || isDirectory) }
                File(parent, UUID.randomUUID().toString() + "-" + name)
            }
            var kept = false
            try {
                fill(file)
                synchronized(gate) { check(current === this && file.isFile) { "The session has ended" }; kept = true }
            } finally { if (!kept) file.delete() }
            return file
        }

        /** Runs [launch] only while the session lasts, and remembers what to take back when it ends. */
        fun handOver(file: File, launch: () -> Unit): Boolean = synchronized(gate) {
            if (current !== this || !file.isFile) return false
            granted += file
            launch()
            true
        }
    }
}

/** The system's share sheet with one picture; the app that takes it may read this file and nothing else. */
internal fun sharePicture(context: android.content.Context, files: PrivateFiles.Lease, file: java.io.File, mime: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime).putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = android.content.ClipData.newUri(context.contentResolver, file.name, uri)
    files.handOver(file) { context.startActivity(android.content.Intent.createChooser(intent, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
