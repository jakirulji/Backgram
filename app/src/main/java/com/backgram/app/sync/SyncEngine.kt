package com.backgram.app.sync

import com.backgram.app.manifest.CloudFile
import com.backgram.app.manifest.CloudFolder
import java.io.File
import java.security.MessageDigest

data class LocalSyncFile(val relativePath: String, val absolutePath: String, val sizeBytes: Long, val modifiedAtEpochMillis: Long, val sha256: String)
data class CloudSyncFile(val relativePath: String, val file: CloudFile)
enum class SyncAction { IN_SYNC, UPLOAD_NEW, DOWNLOAD_NEW, UPLOAD_UPDATE, DOWNLOAD_UPDATE, CONFLICT, LOCAL_MISSING, CLOUD_MISSING }
data class SyncPlanItem(val relativePath: String, val action: SyncAction, val local: LocalSyncFile? = null, val cloud: CloudSyncFile? = null, val explanation: String)
data class SyncPlan(val items: List<SyncPlanItem>) {
    val uploadCount get() = items.count { it.action == SyncAction.UPLOAD_NEW || it.action == SyncAction.UPLOAD_UPDATE }
    val downloadCount get() = items.count { it.action == SyncAction.DOWNLOAD_NEW || it.action == SyncAction.DOWNLOAD_UPDATE }
    val conflictCount get() = items.count { it.action == SyncAction.CONFLICT || it.action == SyncAction.LOCAL_MISSING || it.action == SyncAction.CLOUD_MISSING }
    val inSyncCount get() = items.count { it.action == SyncAction.IN_SYNC }
}
data class SyncBaseline(val relativePath: String, val cloudFileId: String, val sha256: String)

object SyncPlanner {
    fun plan(localFiles: List<LocalSyncFile>, cloudFiles: List<CloudSyncFile>, baselines: List<SyncBaseline> = emptyList()): SyncPlan {
        val localByPath = localFiles.associateBy { normalize(it.relativePath) }
        require(localByPath.size == localFiles.size) { "Local scan contains duplicate relative paths." }
        val cloudGroups = cloudFiles.groupBy { normalize(it.relativePath) }
        val baselineByPath = baselines.associateBy { normalize(it.relativePath) }
        val paths = (localByPath.keys + cloudGroups.keys + baselineByPath.keys).toSortedSet()
        val items = paths.map { path ->
            val local = localByPath[path]
            val cloudGroup = cloudGroups[path].orEmpty()
            val baseline = baselineByPath[path]
            if (cloudGroup.size > 1) {
                return@map SyncPlanItem(path, SyncAction.CONFLICT, local, cloudGroup.first(), "Multiple cloud files resolve to this path.")
            }
            val cloud = cloudGroup.singleOrNull()
            when {
                local != null && cloud != null && local.sha256.equals(cloud.file.sha256, true) ->
                    SyncPlanItem(path, SyncAction.IN_SYNC, local, cloud, "Content hashes match.")
                local == null && cloud != null && baseline != null ->
                    SyncPlanItem(path, SyncAction.LOCAL_MISSING, null, cloud, "Previously synced local file is missing; cloud copy is preserved.")
                local != null && cloud == null && baseline != null ->
                    SyncPlanItem(path, SyncAction.CLOUD_MISSING, local, null, "Previously synced cloud file is missing; local copy is preserved.")
                local != null && cloud == null ->
                    SyncPlanItem(path, SyncAction.UPLOAD_NEW, local, null, "Local-only file can be uploaded.")
                local == null && cloud != null ->
                    SyncPlanItem(path, SyncAction.DOWNLOAD_NEW, null, cloud, "Cloud-only file can be downloaded.")
                baseline == null ->
                    SyncPlanItem(path, SyncAction.CONFLICT, local, cloud, "Both copies exist but no common-version record identifies the changed side.")
                baseline.cloudFileId != cloud!!.file.id ->
                    SyncPlanItem(path, SyncAction.CONFLICT, local, cloud, "The cloud file identity changed; this path must be reviewed.")
                else -> {
                    val localChanged = !local!!.sha256.equals(baseline.sha256, true)
                    val cloudChanged = !cloud!!.file.sha256.equals(baseline.sha256, true)
                    when {
                        localChanged && !cloudChanged -> SyncPlanItem(path, SyncAction.UPLOAD_UPDATE, local, cloud, "Only the local copy changed.")
                        !localChanged && cloudChanged -> SyncPlanItem(path, SyncAction.DOWNLOAD_UPDATE, local, cloud, "Only the cloud copy changed.")
                        else -> SyncPlanItem(path, SyncAction.CONFLICT, local, cloud, "Both copies changed; manual conflict resolution is required.")
                    }
                }
            }
        }
        return SyncPlan(items)
    }

    fun cloudRelativePath(file: CloudFile, folders: List<CloudFolder>): String {
        val byId = folders.associateBy { it.id }
        val segments = mutableListOf(file.name)
        var parentId = file.parentFolderId
        val visited = mutableSetOf<String>()
        while (parentId != null) {
            require(visited.add(parentId)) { "Cloud folder hierarchy contains a cycle." }
            val parent = byId[parentId] ?: throw IllegalArgumentException("Cloud file references a missing parent folder.")
            segments += parent.name
            parentId = parent.parentFolderId
        }
        return segments.asReversed().joinToString("/")
    }

    private fun normalize(path: String): String = path.replace('\\', '/').trim('/').also {
        require(it.isNotBlank() && it.split('/').none { part -> part.isBlank() || part == "." || part == ".." }) {
            "Sync paths must be normalized relative paths."
        }
    }
}

/** Bounded-memory inventory scan; skips Android app-data and Backgram's own staging/trash entries. */
object LocalSyncScanner {
    fun scan(root: File, maxDepth: Int = 64): List<LocalSyncFile> {
        require(root.exists() && root.isDirectory) { "Sync root is not an accessible directory." }
        require(maxDepth in 1..256) { "Invalid sync scan depth." }
        val canonicalRoot = root.canonicalFile
        val output = mutableListOf<LocalSyncFile>()
        fun visit(directory: File, depth: Int) {
            require(depth <= maxDepth) { "Sync scan exceeded the maximum folder depth." }
            val children = directory.listFiles() ?: throw SecurityException("Cannot read directory: " + directory.name)
            children.sortedBy { it.name.lowercase() }.forEach { child ->
                if (child.name.startsWith(".backgram-") || child.name.contains(".backgram-version-") || (directory.name == "Android" && child.name in setOf("data", "obb"))) return@forEach
                val canonical = child.canonicalFile
                if (canonical.path != canonicalRoot.path && !canonical.path.startsWith(canonicalRoot.path + File.separator)) return@forEach
                if (java.nio.file.Files.isSymbolicLink(child.toPath())) return@forEach
                if (child.isDirectory) visit(child, depth + 1)
                else if (child.isFile && child.canRead()) {
                    output += LocalSyncFile(
                        relativePath = canonical.relativeTo(canonicalRoot).invariantSeparatorsPath,
                        absolutePath = canonical.absolutePath,
                        sizeBytes = child.length(),
                        modifiedAtEpochMillis = child.lastModified(),
                        sha256 = sha256(child),
                    )
                }
            }
        }
        visit(canonicalRoot, 0)
        return output.sortedBy { it.relativePath.lowercase() }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
