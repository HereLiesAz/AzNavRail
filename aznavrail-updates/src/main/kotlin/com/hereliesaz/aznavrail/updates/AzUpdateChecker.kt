package com.hereliesaz.aznavrail.updates

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** An update available from the same distribution channel as the installed application. */
data class AzUpdateOffer(val version: String, val notes: String = "")

/** Optional Play-flavor adapter for the library-owned dialog. */
fun interface AzPlayUpdateSource {
    fun check(activity: Activity, callback: (AzUpdateOffer?) -> Unit)
}

/** The install's own distribution channel; another store is never redirected to GitHub. */
enum class AzUpdateChannel { GITHUB, PLAY, OTHER }

/** Exact GitHub asset metadata. A digest is evidence from GitHub, not a verified download. */
data class AzUpdateAsset(
    val name: String,
    val downloadUrl: String,
    val digest: String?,
    val size: Long,
    val createdAt: String?,
)

/** A release and the Android assets belonging to that same release. */
data class AzGitHubRelease(
    val tag: String,
    val notes: String,
    val pageUrl: String,
    val prerelease: Boolean,
    val assets: List<AzUpdateAsset>,
)

/** Result of release discovery for existing application-owned download and verification flows. */
sealed interface AzGitHubFeed {
    data class Loaded(val releases: List<AzGitHubRelease>) : AzGitHubFeed
    data class Failed(val reason: String) : AzGitHubFeed
    data object Skipped : AzGitHubFeed
}

/** A headless check result. A failure or skipped check is not evidence of being up to date. */
sealed interface AzUpdateResult {
    val channel: AzUpdateChannel

    data class Available @JvmOverloads constructor(
        override val channel: AzUpdateChannel,
        val offer: AzUpdateOffer,
        val url: String,
        val asset: AzUpdateAsset? = null,
    ) : AzUpdateResult
    data class UpToDate(override val channel: AzUpdateChannel) : AzUpdateResult
    data class Failed(override val channel: AzUpdateChannel, val reason: String) : AzUpdateResult
    data class Skipped(override val channel: AzUpdateChannel) : AzUpdateResult
}

/** Optional Play-only adapter for callers that already own their update UI. */
fun interface AzPlayUpdateQuery {
    fun query(context: Context, callback: (AzUpdateResult) -> Unit)
}

/**
 * Nonblocking, opt-in Android update checker, usable from native, Compose and CMP activities.
 * GitHub installs use stable Android releases; Play installs use only the supplied Play adapter.
 * Unknown stores are left alone. No APK is downloaded or installed by this library.
 */
object AzUpdateChecker {
    private val executor = Executors.newSingleThreadExecutor()
    private val repositoryPattern = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
    private val sideload = setOf(null, "com.android.shell", "com.android.packageinstaller", "com.google.android.packageinstaller")
    private const val interval = 6 * 60 * 60 * 1000L

    private fun installer(context: Context): String? {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(context.packageName).installingPackageName
        else pm.getInstallerPackageName(context.packageName)
    }

    private fun channelOf(installer: String?): AzUpdateChannel = when (installer) {
        "com.android.vending" -> AzUpdateChannel.PLAY
        in sideload -> AzUpdateChannel.GITHUB
        else -> AzUpdateChannel.OTHER
    }

    /** Resolve the channel without checking for an update. A lookup failure never means sideload. */
    @JvmStatic
    fun channel(context: Context): AzUpdateChannel = try {
        channelOf(installer(context))
    } catch (_: Exception) { AzUpdateChannel.OTHER }

    /**
     * Query without showing a dialog, throttling, or persisting a dismissal. Existing app UI
     * may retain its own scheduling, manual status messages, and dismissal policy.
     * [callback] is delivered on the main thread once; failures are distinct from no update.
     * Debug builds are skipped by default; an existing manual debug workflow may opt in.
     */
    @JvmStatic
    @JvmOverloads
    fun query(
        context: Context,
        repository: String,
        playSource: AzPlayUpdateQuery? = null,
        allowDebug: Boolean = false,
        includePrereleases: Boolean = false,
        callback: (AzUpdateResult) -> Unit,
    ) {
        require(repositoryPattern.matches(repository) && repository.split('/').none { it == "." || it == ".." })
        val app = context.applicationContext
        val delivered = AtomicBoolean(false)
        val main = Handler(Looper.getMainLooper())
        fun finish(result: AzUpdateResult) {
            if (delivered.compareAndSet(false, true)) main.post { callback(result) }
        }
        val source = try { channelOf(installer(app)) } catch (_: Exception) {
            finish(AzUpdateResult.Failed(AzUpdateChannel.OTHER, "Could not identify the install source"))
            return
        }
        if (!allowDebug && app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            finish(AzUpdateResult.Skipped(source))
            return
        }
        when (source) {
            AzUpdateChannel.OTHER -> finish(AzUpdateResult.Skipped(source))
            AzUpdateChannel.PLAY -> {
                if (playSource == null) {
                    finish(AzUpdateResult.Skipped(source))
                    return
                }
                try {
                    playSource.query(app) { result ->
                        if (result.channel == source) finish(result)
                        else finish(AzUpdateResult.Failed(source, "Unexpected update channel"))
                    }
                } catch (_: Exception) {
                    finish(AzUpdateResult.Failed(source, "Could not check Google Play"))
                }
            }
            AzUpdateChannel.GITHUB -> executor.execute { finish(queryGitHub(app, repository, includePrereleases, allowDebug)) }
        }
    }

    /**
     * Blocking release discovery for an app's existing downloader. Call on an IO thread.
     * Only GitHub-installed APKs may access this feed. The optional [releaseTag] preserves a
     * custom rolling-series policy. Drafts, incompatible debug/release channels, and URLs
     * outside the exact repository are rejected. This never downloads or installs an APK.
     */
    @JvmStatic
    @JvmOverloads
    fun readGitHubReleases(
        context: Context,
        repository: String,
        includePrereleases: Boolean = false,
        allowDebug: Boolean = false,
        releaseTag: String? = null,
    ): AzGitHubFeed {
        require(repositoryPattern.matches(repository) && repository.split('/').none { it == "." || it == ".." })
        require(releaseTag == null || Regex("[A-Za-z0-9_.-]+").matches(releaseTag) && releaseTag !in setOf(".", ".."))
        if (channel(context) != AzUpdateChannel.GITHUB) return AzGitHubFeed.Skipped
        val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debug && !allowDebug) return AzGitHubFeed.Skipped
        return try {
            val suffix = if (releaseTag == null) "releases?per_page=30" else "releases/tags/$releaseTag"
            val connection = URL("https://api.github.com/repos/$repository/$suffix").openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                if (connection.responseCode != 200) {
                    return AzGitHubFeed.Failed("GitHub answered ${connection.responseCode}")
                }
                val body = connection.inputStream.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        check(out.size() + count <= 8 * 1024 * 1024) { "GitHub release feed is too large" }
                        out.write(buffer, 0, count)
                    }
                    out.toString("UTF-8")
                }
                val releases = if (releaseTag == null) JSONArray(body)
                    else JSONArray().put(org.json.JSONObject(body))
                val result = mutableListOf<AzGitHubRelease>()
                for (i in 0 until releases.length()) {
                    val release = releases.optJSONObject(i) ?: continue
                    val prerelease = release.optBoolean("prerelease")
                    if (release.optBoolean("draft") || (!includePrereleases && prerelease)) continue
                    val tag = release.optString("tag_name")
                    val page = release.optString("html_url")
                    if (!trustedReleaseUrl(page, repository, "tag/")) continue
                    val assets = release.optJSONArray("assets") ?: continue
                    val selected = (0 until assets.length()).mapNotNull { index ->
                        val asset = assets.optJSONObject(index) ?: return@mapNotNull null
                        val name = asset.optString("name")
                        val url = asset.optString("browser_download_url")
                        if (!ReleaseVersion.matchesChannel(tag, name, debug) ||
                            !trustedReleaseUrl(url, repository, "download/")) return@mapNotNull null
                        AzUpdateAsset(
                            name, url, asset.optString("digest").takeIf { it.isNotBlank() && it != "null" },
                            asset.optLong("size", -1L),
                            asset.optString("created_at").takeIf { it.isNotBlank() && it != "null" },
                        )
                    }
                    if (selected.isNotEmpty()) result.add(AzGitHubRelease(
                        tag, release.optString("body"), page, prerelease, selected,
                    ))
                }
                AzGitHubFeed.Loaded(result)
            } finally { connection.disconnect() }
        } catch (_: Exception) {
            AzGitHubFeed.Failed("Could not check GitHub")
        }
    }

    private fun trustedReleaseUrl(url: String, repository: String, kind: String): Boolean =
        try {
            val uri = URI(url)
            uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals("github.com", ignoreCase = true) &&
                uri.rawUserInfo == null && uri.port == -1 &&
                uri.rawPath.startsWith("/$repository/releases/$kind", ignoreCase = true) &&
                uri.normalize().rawPath == uri.rawPath
        } catch (_: Exception) { false }

    private fun queryGitHub(context: Context, repository: String, includePrereleases: Boolean, allowDebug: Boolean): AzUpdateResult {
        val channel = AzUpdateChannel.GITHUB
        return try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            val installedCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            when (val feed = readGitHubReleases(context, repository, includePrereleases, allowDebug)) {
                is AzGitHubFeed.Failed -> AzUpdateResult.Failed(channel, feed.reason)
                AzGitHubFeed.Skipped -> AzUpdateResult.Skipped(channel)
                is AzGitHubFeed.Loaded -> {
                    var best: ReleaseVersion.Candidate? = null
                    var offer: AzUpdateResult.Available? = null
                    for (release in feed.releases) {
                        val candidate = ReleaseVersion.candidate(
                            release.tag, release.notes, release.assets.map { it.name }, includePrereleases,
                        ) ?: continue
                        if (!ReleaseVersion.newer(candidate, info.versionName, installedCode)) continue
                        if (best == null || ReleaseVersion.preferred(candidate, best)) {
                            best = candidate
                            offer = AzUpdateResult.Available(
                                channel, AzUpdateOffer(candidate.name, release.notes), release.pageUrl,
                                ReleaseVersion.exactAsset(candidate, release.assets),
                            )
                        }
                    }
                    offer ?: AzUpdateResult.UpToDate(channel)
                }
            }
        } catch (_: Exception) {
            AzUpdateResult.Failed(channel, "Could not check GitHub")
        }
    }

    /**
     * Call from the main thread, after the activity is created. [manual] bypasses throttling
     * and version dismissal. A Play build may supply [playSource] without adding Play
     * dependencies to the GitHub flavor. Network failures never interrupt startup.
     */
    @JvmStatic
    @JvmOverloads
    fun check(activity: Activity, repository: String, manual: Boolean = false, playSource: AzPlayUpdateSource? = null) {
        presentCheck(activity, repository, manual, playSource, publishedBuild = false)
    }

    /**
     * For explicitly configured GitHub-distributed builds, including release-workflow debug
     * APKs and prereleases. Only call for a published, exact four-part APK version; callers
     * must gate this with their publication build flag, not just BuildConfig.DEBUG.
     * Play and unrelated stores remain untouched.
     */
    @JvmStatic
    @JvmOverloads
    fun checkPublishedGitHubBuild(activity: Activity, repository: String, manual: Boolean = false) {
        @Suppress("DEPRECATION")
        val name = try { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName } catch (_: Exception) { return }
        if (name == null || !Regex("""[0-9]+(?:\.[0-9]+){3}""").matches(name)) return
        presentCheck(activity, repository, manual, null, publishedBuild = true)
    }

    private fun presentCheck(activity: Activity, repository: String, manual: Boolean, playSource: AzPlayUpdateSource?, publishedBuild: Boolean) {
        require(repositoryPattern.matches(repository) && repository.split('/').none { it == "." || it == ".." })
        if (!publishedBuild && activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return
        val installer = try { installer(activity) } catch (_: Exception) { return }
        val source = channelOf(installer)
        if (publishedBuild && source != AzUpdateChannel.GITHUB) return
        if (source == AzUpdateChannel.OTHER || (source == AzUpdateChannel.PLAY && playSource == null)) return
        val prefs = activity.getSharedPreferences("az_update_checks", Context.MODE_PRIVATE)
        val key = "$repository:$installer"
        val now = System.currentTimeMillis()
        val last = prefs.getLong("$key:last", 0L)
        if (!manual && now >= last && now - last < interval) return
        prefs.edit().putLong("$key:last", now).apply()
        val adapter = playSource?.let { legacy ->
            AzPlayUpdateQuery { _, callback ->
                legacy.check(activity) { offer ->
                    callback(if (offer == null) AzUpdateResult.UpToDate(AzUpdateChannel.PLAY)
                    else AzUpdateResult.Available(
                        AzUpdateChannel.PLAY, offer, "https://play.google.com/store/apps/details?id=${activity.packageName}",
                    ))
                }
            }
        }
        query(activity, repository, adapter, allowDebug = publishedBuild, includePrereleases = publishedBuild) { result ->
            if (result !is AzUpdateResult.Available || activity.isFinishing || activity.isDestroyed) return@query
            val offer = result.offer
            if (!manual && prefs.getString("$key:dismissed", null) == offer.version) return@query
            AlertDialog.Builder(activity)
                .setTitle("Update available")
                .setMessage(listOf(offer.version, offer.notes.take(4000)).filter { it.isNotBlank() }.joinToString("\n\n"))
                .setPositiveButton("Update") { _, _ ->
                    try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.url))) }
                    catch (_: android.content.ActivityNotFoundException) { }
                }
                .setNegativeButton("Later", null)
                .setNeutralButton("Skip version") { _, _ ->
                    prefs.edit().putString("$key:dismissed", offer.version).apply()
                }.show()
        }
    }
}
