package com.muaskar.focus.model

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import java.util.concurrent.ConcurrentHashMap

/**
 * Metadata describing an installed educational platform wrapper (WebAPK / PWA / TWA).
 */
data class WebAppInfo(
    val isWebApp: Boolean,
    val hostBrowserPkg: String? = null,
    val hostBrowserLabel: String? = null
)

data class ExpandedAllowlist(
    val userPackages: List<String>,
    val linkedBrowserPackages: List<String>,
    val effectivePackages: Set<String>
)

/**
 * Single ultra-fast, cached source of truth used by BOTH FocusLockService and FocusAccessibilityService.
 * - Links educational platforms installed as WebAPKs / PWAs / TWAs to their real host browser.
 * - Uses ConcurrentHashMap caches so repeated guard checks execute in <0.1ms (zero PM lag).
 * - Never spares TAMPER_PACKAGES, Recents, Split-Screen, AppInfo, or Uninstallers — even during handoff grace.
 * - Does NOT allow unselected WebAPKs even if a browser is linked for another platform.
 */
object PackageGuardHelper {

    private const val LAUNCH_GRACE_MS = 2800L

    @Volatile
    private var launchGraceUntilElapsedMs: Long = 0L

    @Volatile
    private var launchGraceTargetPkg: String? = null

    @Volatile
    private var launchGraceHostPkg: String? = null

    @Volatile
    private var cachedImePackages: Set<String> = emptySet()

    @Volatile
    private var lastImeRefreshMs: Long = 0L

    @Volatile
    private var cachedDefaultBrowser: String? = null

    @Volatile
    private var lastBrowserRefreshMs: Long = 0L

    private val webAppCache = ConcurrentHashMap<String, WebAppInfo>()
    private val labelCache = ConcurrentHashMap<String, String>()

    private val KNOWN_WEBAPK_META_KEYS = listOf(
        "org.chromium.webapk.shell_apk.runtime_host",
        "org.chromium.webapk.shell_apk.runtime_host_application_name",
        "org.mozilla.firefox.webapk.shell_apk.runtime_host",
        "com.sec.android.app.sbrowser.webapk.runtime_host",
        "com.microsoft.emmx.webapk.runtime_host",
        "com.opera.browser.webapk.runtime_host",
        "org.chromium.chrome.browser.webapps.WebApk"
    )

    private val ALWAYS_ALLOWED_SYSTEM = setOf(
        "com.android.systemui",
        "com.android.server.telecom",
        "com.android.incallui",
        // Safe transient OS / WebView / login / file-picker helpers used inside study apps & WebAPKs
        "android",
        "com.android.intentresolver",
        "com.google.android.webview",
        "com.android.webview",
        "com.google.android.trichromelibrary",
        "com.android.captiveportallogin",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.huawei.hwid"
    )

    private val TRANSIENT_HANDOFF_HELPERS = setOf(
        "android",
        "com.android.intentresolver",
        "com.google.android.webview",
        "com.android.webview",
        "com.google.android.trichromelibrary",
        "com.google.android.gms"
    )

    fun markAllowedLaunchGrace(
        targetPkg: String? = null,
        hostBrowserPkg: String? = null,
        durationMs: Long = LAUNCH_GRACE_MS
    ) {
        launchGraceTargetPkg = targetPkg
        launchGraceHostPkg = hostBrowserPkg
        launchGraceUntilElapsedMs = SystemClock.elapsedRealtime() + durationMs.coerceIn(500L, 4500L)
    }

    /**
     * Scoped launch handoff grace check:
     * NEVER spares TAMPER_PACKAGES or arbitrary distracting apps!
     * Only spares the WebAPK/app just launched, its linked host browser, and safe OS/WebView handoffs.
     */
    fun isPkgSparedByGrace(pkg: String, effectiveAllowed: Set<String>): Boolean {
        if (SystemClock.elapsedRealtime() >= launchGraceUntilElapsedMs) return false
        if (pkg.isBlank()) return false
        if (FocusScoring.TAMPER_PACKAGES.contains(pkg)) return false
        if (effectiveAllowed.contains(pkg)) return true
        if (TRANSIENT_HANDOFF_HELPERS.contains(pkg)) return true
        val target = launchGraceTargetPkg
        val host = launchGraceHostPkg
        return (!target.isNullOrBlank() && pkg == target) || (!host.isNullOrBlank() && pkg == host)
    }

    fun clearCaches() {
        webAppCache.clear()
        labelCache.clear()
        cachedDefaultBrowser = null
        lastBrowserRefreshMs = 0L
    }

    /** Detects whether a package is a WebAPK / PWA / Trusted Web Activity wrapper and resolves its host browser. */
    @Suppress("DEPRECATION")
    fun inspectWebApp(context: Context, pkg: String): WebAppInfo {
        if (pkg.isBlank()) return WebAppInfo(isWebApp = false)
        webAppCache[pkg]?.let { return it }

        val pm = context.packageManager
        val lower = pkg.lowercase()
        val nameLooksLikeWebApk = lower.contains("webapk") ||
            lower.contains("org.chromium.webapk") ||
            lower.contains(".webapp.") ||
            lower.endsWith(".webapp") ||
            lower.contains("sbrowser.webapk")

        var hostPkg: String? = null
        var isWeb = nameLooksLikeWebApk

        try {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
            } else {
                pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
            }
            val meta = appInfo.metaData
            if (meta != null) {
                for (key in KNOWN_WEBAPK_META_KEYS) {
                    val value = meta.getString(key)
                    if (!value.isNullOrBlank()) {
                        isWeb = true
                        if (key.endsWith("runtime_host")) {
                            hostPkg = value.trim()
                            break
                        }
                    }
                }
                if (!isWeb) {
                    for (k in meta.keySet()) {
                        val kl = k.lowercase()
                        if (kl.contains("webapk") ||
                            kl.contains("customtabs.trusted") ||
                            kl.contains("twa_splash") ||
                            kl.contains("android.support.customtabs")
                        ) {
                            isWeb = true
                            val maybeHost = meta.getString(k)
                            if (hostPkg == null && !maybeHost.isNullOrBlank() && maybeHost.contains(".")) {
                                hostPkg = maybeHost.trim()
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        val result = if (!isWeb) {
            WebAppInfo(isWebApp = false)
        } else {
            if (hostPkg.isNullOrBlank()) {
                hostPkg = when {
                    lower.startsWith("com.sec.android.app.sbrowser.webapk") -> "com.sec.android.app.sbrowser"
                    lower.startsWith("com.microsoft.emmx.webapk") -> "com.microsoft.emmx"
                    lower.startsWith("org.mozilla.firefox.webapk") -> "org.mozilla.firefox"
                    lower.startsWith("com.brave.browser.webapk") -> "com.brave.browser"
                    lower.startsWith("com.opera.browser.webapk") -> "com.opera.browser"
                    lower.startsWith("com.opera.mini.native.webapk") -> "com.opera.mini.native"
                    lower.startsWith("com.kiwibrowser.browser.webapk") -> "com.kiwibrowser.browser"
                    lower.startsWith("org.chromium.webapk") -> resolveDefaultBrowserPackage(pm) ?: "com.android.chrome"
                    else -> resolveDefaultBrowserPackage(pm)
                }
            }
            val hostLabel = hostPkg?.let { resolveAppLabel(pm, it) }
            WebAppInfo(
                isWebApp = true,
                hostBrowserPkg = hostPkg,
                hostBrowserLabel = hostLabel
            )
        }

        webAppCache[pkg] = result
        return result
    }

    /** Resolves the device's default browser package (cached for 60s, used only when a WebAPK needs its host). */
    @Suppress("DEPRECATION")
    fun resolveDefaultBrowserPackage(pm: PackageManager): String? {
        val now = System.currentTimeMillis()
        if (now - lastBrowserRefreshMs < 60_000L && cachedDefaultBrowser != null) {
            return cachedDefaultBrowser
        }
        val resolved = try {
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(viewIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                pm.resolveActivity(viewIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            val pkg = info?.activityInfo?.packageName
            if (pkg.isNullOrBlank() || pkg == "android" || pkg == "com.android.intentresolver") {
                findFirstInstalledBrowser(pm)
            } else {
                pkg
            }
        } catch (_: Exception) {
            findFirstInstalledBrowser(pm)
        }
        lastBrowserRefreshMs = now
        cachedDefaultBrowser = resolved
        return resolved
    }

    private fun findFirstInstalledBrowser(pm: PackageManager): String? {
        val candidates = listOf(
            "com.android.chrome",
            "com.sec.android.app.sbrowser",
            "com.microsoft.emmx",
            "com.brave.browser",
            "org.mozilla.firefox",
            "com.opera.browser",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.kiwibrowser.browser"
        )
        for (pkg in candidates) {
            try {
                pm.getPackageInfo(pkg, 0)
                return pkg
            } catch (_: Exception) {
            }
        }
        return null
    }

    /**
     * Builds the full runtime allowlist by linking WebAPK / PWA educational platforms to their
     * actual host browser package(s), so opening the installed platform never triggers a false kick-out.
     */
    fun expandAllowedPackages(
        context: Context,
        selectedPackages: List<String>,
        preLinkedBrowsers: List<String> = emptyList()
    ): ExpandedAllowlist {
        val cleanUser = selectedPackages.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val linked = LinkedHashSet<String>()
        preLinkedBrowsers.map { it.trim() }.filter { it.isNotBlank() }.forEach { linked.add(it) }

        cleanUser.forEach { pkg ->
            val info = inspectWebApp(context, pkg)
            if (info.isWebApp && !info.hostBrowserPkg.isNullOrBlank() && info.hostBrowserPkg != context.packageName) {
                linked.add(info.hostBrowserPkg)
            }
        }

        val effective = LinkedHashSet<String>()
        effective.addAll(cleanUser)
        effective.addAll(linked)
        return ExpandedAllowlist(
            userPackages = cleanUser,
            linkedBrowserPackages = linked.toList(),
            effectivePackages = effective
        )
    }

    /**
     * Strict package allowance check:
     * - Allows exact user-selected packages & auto-linked WebAPK host browsers
     * - Allows essential OS/telephony/WebView/auth/file helpers & dynamic IMEs/keyboards
     * - NEVER wildcard-allows unselected WebAPKs (keeps social-media shortcuts strictly blocked!)
     * - NEVER allows TAMPER_PACKAGES even if accidentally passed in
     */
    fun isPackageAllowedNow(
        context: Context,
        pkg: String,
        effectiveAllowed: Set<String>
    ): Boolean {
        if (pkg.isBlank()) return true
        if (pkg == context.packageName) return true
        if (FocusScoring.TAMPER_PACKAGES.contains(pkg)) return false
        if (effectiveAllowed.contains(pkg)) return true
        if (ALWAYS_ALLOWED_SYSTEM.contains(pkg)) return true
        if (isDefaultDialer(context, pkg)) return true
        if (isEnabledKeyboard(context, pkg)) return true
        if (isPkgSparedByGrace(pkg, effectiveAllowed)) return true
        return false
    }

    /** Strict anti-bypass class check that never falsely blocks WebAPK / CustomTab / splash transitions. */
    fun isBlockedOverlayClass(cls: String): Boolean {
        if (cls.isBlank()) return false
        val lower = cls.lowercase()
        // Never falsely trigger on normal WebAPK / CustomTab / platform activities
        if (lower.contains("webapk") ||
            lower.contains("webapp") ||
            lower.contains("customtab") ||
            lower.contains("chrometabbed") ||
            lower.contains("splash")
        ) {
            return false
        }
        return lower.contains("recents") ||
            lower.contains("overview") ||
            lower.contains("splitscreen") ||
            lower.contains("divider") ||
            lower.contains("freeform") ||
            lower.contains("pipmenu") ||
            lower.contains("appinfo") ||
            lower.contains("uninstaller")
    }

    /** Launches an app or WebAPK cleanly with scoped handoff grace period and smart fallback. */
    fun launchPackageSmart(
        context: Context,
        targetPkg: String,
        fallbackPackages: List<String> = emptyList()
    ): Boolean {
        val pm = context.packageManager
        val candidates = LinkedHashSet<String>()
        if (targetPkg.isNotBlank()) candidates.add(targetPkg)
        fallbackPackages.filter { it.isNotBlank() }.forEach { candidates.add(it) }

        for (pkg in candidates) {
            val webInfo = inspectWebApp(context, pkg)
            val intent = resolveLaunchIntent(pm, pkg)
                ?: webInfo.hostBrowserPkg?.let { resolveLaunchIntent(pm, it) }
            if (intent != null) {
                intent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
                try {
                    markAllowedLaunchGrace(
                        targetPkg = pkg,
                        hostBrowserPkg = webInfo.hostBrowserPkg,
                        durationMs = if (webInfo.isWebApp) 3000L else 1600L
                    )
                    context.startActivity(intent)
                    return true
                } catch (_: Exception) {
                }
            }
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun resolveLaunchIntent(pm: PackageManager, pkg: String): Intent? {
        try {
            pm.getLaunchIntentForPackage(pkg)?.let { return it }
        } catch (_: Exception) {
        }
        return try {
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(pkg)
            }
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                pm.queryIntentActivities(mainIntent, 0)
            }
            val ri = list.firstOrNull() ?: return null
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setClassName(ri.activityInfo.packageName, ri.activityInfo.name)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun resolveAppLabel(pm: PackageManager, pkg: String): String {
        labelCache[pkg]?.let { return it }
        val resolved = try {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }
        labelCache[pkg] = resolved
        return resolved
    }

    private fun isDefaultDialer(context: Context, pkg: String): Boolean {
        return try {
            val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            val dialer = telecom?.defaultDialerPackage
            !dialer.isNullOrBlank() && pkg == dialer
        } catch (_: Exception) {
            false
        }
    }

    private fun isEnabledKeyboard(context: Context, pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (lower.contains("inputmethod") ||
            lower.contains("keyboard") ||
            lower.contains("honeyboard") ||
            lower.contains("swiftkey") ||
            lower.contains("gboard")
        ) return true

        val now = System.currentTimeMillis()
        if (now - lastImeRefreshMs > 30_000L || cachedImePackages.isEmpty()) {
            lastImeRefreshMs = now
            cachedImePackages = try {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.enabledInputMethodList?.mapNotNull { it.packageName }?.toSet() ?: emptySet()
            } catch (_: Exception) {
                emptySet()
            }
        }
        return cachedImePackages.contains(pkg)
    }
}
