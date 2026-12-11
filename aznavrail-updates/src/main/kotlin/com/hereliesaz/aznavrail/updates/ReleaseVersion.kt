package com.hereliesaz.aznavrail.updates

/** Strict numeric release comparison. Unknown formats are not evidence of a newer build. */
internal object ReleaseVersion {
    private val numeric = Regex("""[vV]?[0-9]+(?:\.[0-9]+)*""")
    private val code = Regex("""\bversionCode\s+(\d+)\b""")
    private val build = Regex("""Automated release build\s*[—–-]\s*([0-9]+(?:\.[0-9]+)*)""")

    private val grouped = Regex("""(?m)^- ([0-9]+(?:\.[0-9]+){3})\s*$""")
    private val rolling = Regex("""latest-(?:release-)?v([0-9]+(?:\.[0-9]+)*)""")
    private val rollingDebug = Regex("""(?:latest-debug-v([0-9]+(?:\.[0-9]+)*)|v([0-9]+(?:\.[0-9]+)*)-debug)""")
    private val exactApkVersion = Regex("""(?<![0-9.])([0-9]+(?:\.[0-9]+){3})(?![0-9.])""")

    data class Candidate(val name: String, val code: Long?)

    /** Resolve exact builds on rolling or grouped releases; ignore unrelated dependency versions. */
    fun candidate(tag: String, body: String, apkNames: List<String> = emptyList(), includePrereleases: Boolean = false): Candidate? {
        val tagName = tag.removePrefix("v").removePrefix("V")
        val debug = rollingDebug.matchEntire(tag)
        if (debug != null && !includePrereleases) return null
        val prefix = rolling.matchEntire(tag)?.groupValues?.get(1) ?: debug?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: tagName
        val names = mutableListOf<String>()
        if (numeric.matches(tag)) names.add(tagName)
        build.findAll(body).map { it.groupValues[1] }.filter {
            it == prefix || it.startsWith("$prefix.")
        }.forEach { names.add(it) }
        grouped.findAll(body).map { it.groupValues[1] }.filter {
            it == prefix || it.startsWith("$prefix.")
        }.forEach { names.add(it) }
        // Only APK asset versions on this tag's line count; desktop assets and dependency
        // versions in arbitrary release notes cannot produce an Android offer.
        apkNames.filter { it.endsWith(".apk", ignoreCase = true) }
            .flatMap { name -> exactApkVersion.findAll(name).map { it.groupValues[1] }.toList() }
            .filter { it == prefix || it.startsWith("$prefix.") }
            .forEach { names.add(it) }
        val remoteCode = code.findAll(body).mapNotNull { it.groupValues[1].toLongOrNull() }.maxOrNull()
        val name = names.maxWithOrNull(Comparator { a, b -> compare(a, b) ?: 0 })
            ?: if (remoteCode != null && rolling.matches(tag)) prefix else return null
        return Candidate(name, remoteCode)
    }

    /** Keep debug-only publications separate from signed release APKs. */
    fun matchesChannel(tag: String, name: String, debug: Boolean): Boolean {
        if (!name.endsWith(".apk", ignoreCase = true)) return false
        val debugAsset = Regex("""(?:^|[-_.])debug(?:[-_.]|$)""", RegexOption.IGNORE_CASE).containsMatchIn(name)
        val debugTag = rollingDebug.matches(tag)
        return if (debug) debugAsset && debugTag else !debugAsset && !debugTag
    }

    /** Do not hand a downloader a different build from the one advertised. */
    fun exactAsset(candidate: Candidate, assets: List<AzUpdateAsset>): AzUpdateAsset? {
        val matches = assets.filter { asset ->
            exactApkVersion.findAll(asset.name).any { it.groupValues[1] == candidate.name }
        }
        if (matches.size == 1) return matches.single()
        // A legacy release with exactly one unversioned APK can use its tag/body identity.
        return assets.singleOrNull()?.takeIf { !exactApkVersion.containsMatchIn(it.name) }
    }

    /** Prefer versionCode when published, otherwise use the highest exact numeric build. */
    fun newer(tag: String, body: String, installedName: String?, installedCode: Long): Boolean {
        val remote = candidate(tag, body) ?: return false
        return newer(remote, installedName, installedCode)
    }

    fun newer(remote: Candidate, installedName: String?, installedCode: Long): Boolean =
        remote.code?.let { it > installedCode } ?: (compare(remote.name, installedName ?: "") == 1)

    /** Prefer the highest code when both releases report one, else their exact version identity. */
    fun preferred(a: Candidate, b: Candidate): Boolean =
        if (a.code != null && b.code != null && a.code != b.code) a.code > b.code
        else compare(a.name, b.name) == 1

    /** Returns null if either version is not a strictly numeric dotted version. */
    fun compare(candidate: String, installed: String): Int? {
        fun parse(value: String): List<Long>? {
            if (!numeric.matches(value)) return null
            return value.removePrefix("v").removePrefix("V").split('.').map { it.toLongOrNull() ?: return null }
        }
        val a = parse(candidate) ?: return null
        val b = parse(installed) ?: return null
        for (i in 0 until maxOf(a.size, b.size)) {
            val comparison = a.getOrElse(i) { 0L }.compareTo(b.getOrElse(i) { 0L })
            if (comparison != 0) return comparison
        }
        return 0
    }
}
