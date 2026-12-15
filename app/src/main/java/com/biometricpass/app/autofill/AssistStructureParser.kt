package com.biometricpass.app.autofill

import android.app.assist.AssistStructure
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.autofill.AutofillId

/**
 * Parses an [AssistStructure] from Autofill requests following official Android `AutofillService`
 * best practices. The detection heuristics live in the framework-free [LoginFormAnalyzer]
 * (covered by JVM unit tests); this object only adapts `ViewNode`s and maps results to [AutofillId]s.
 */
object AssistStructureParser {

    data class ParsedStructure(
        val packageName: String,
        val webDomain: String,
        val usernameId: AutofillId?,
        val secondaryUsernameId: AutofillId? = null,
        val secondaryUsernameLabel: String = "",
        val passwordId: AutofillId?,
        val allPasswordIds: List<AutofillId>,
        /** Password fields that should receive a GENERATED password (excludes old/current password boxes). */
        val generatorPasswordIds: List<AutofillId> = allPasswordIds,
        val focusedInputId: AutofillId?,
        val allEditableIds: List<AutofillId>,
        val usernameText: String,
        val secondaryUsernameText: String = "",
        val passwordText: String,
        val capturedFields: List<CapturedFormField> = emptyList(),
        val isNumericPasswordFocus: Boolean = false,
        val savePasswordId: AutofillId? = null,
        val saveTriggerId: AutofillId? = null,
        val canDelaySaveUsername: Boolean = false,
        val isRichartLogin: Boolean = false,
        val hasBankIdentifiers: Boolean = false,
        val requiresSavedMatch: Boolean = false
    ) {
        val hasPasswordField: Boolean
            get() = passwordId != null

        val hasCredentialFields: Boolean
            get() = passwordId != null || usernameId != null || secondaryUsernameId != null
    }

    val BROWSER_PACKAGES = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "com.sec.android.app.sbrowser",
        "com.sec.android.app.sbrowser.beta",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "org.mozilla.klar",
        "org.mozilla.fennec_fdroid",
        "io.github.forkmaintainers.iceraven",
        "us.spotco.fennec_dos",
        "org.cromite.cromite",
        "com.microsoft.emmx",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.opera.browser",
        "com.opera.gx",
        "com.opera.mini.native",
        "com.duckduckgo.mobile.android",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser",
        "com.naver.whale",
        "com.yandex.browser",
        "com.alohamobile.browser",
        "org.torproject.torbrowser",
        "com.mi.globalbrowser",
        "mark.via.gp"
    )

    private const val DEFAULT_BROWSER_CACHE_MS = 30_000L

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedDefaultBrowser: String = ""

    @Volatile
    private var defaultBrowserCheckedAtMs: Long = 0L

    fun initBrowserDetector(context: Context) {
        appContext = context.applicationContext
        defaultBrowserCheckedAtMs = 0L
    }

    /**
     * Treats a package as a web browser (domain-based credential matching + address-bar exclusion)
     * ONLY when it is either:
     * 1. a well-known browser in [BROWSER_PACKAGES], or
     * 2. the browser the USER explicitly selected as the system default browser.
     *
     * SECURITY: an App is never trusted merely because it declares a host-less `https` `BROWSABLE`
     * intent filter. Any malicious App can add such a filter, and being classified as a "browser"
     * would let its embedded WebView auto-receive website credentials, defeating WebView
     * anti-phishing isolation. Becoming the default browser requires an explicit user choice.
     */
    fun isBrowserPackage(packageName: String): Boolean {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return false
        if (BROWSER_PACKAGES.contains(cleanPkg)) return true
        return cleanPkg == resolveDefaultBrowserPackage()
    }

    private fun resolveDefaultBrowserPackage(): String {
        val ctx = appContext ?: return ""
        val now = SystemClock.elapsedRealtime()
        if (defaultBrowserCheckedAtMs != 0L && now - defaultBrowserCheckedAtMs < DEFAULT_BROWSER_CACHE_MS) {
            return cachedDefaultBrowser
        }
        val resolved = try {
            // RFC 2606 reserved `.invalid` host: only general-purpose browsers (host-less https
            // filters) can handle it, never domain-specific App Links.
            val probeIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE)
            val pm = ctx.packageManager
            val defaultInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(
                    probeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(probeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            val defaultPkg = defaultInfo?.activityInfo?.packageName.orEmpty()
            // When no default is chosen, resolveActivity returns the system chooser (ResolverActivity),
            // which is NOT among the real https handlers below -> rejected.
            val handlers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    probeIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(probeIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
            val isRealHandler = handlers.any { it.activityInfo?.packageName == defaultPkg }
            if (defaultPkg.isNotBlank() && defaultPkg != ctx.packageName && isRealHandler) defaultPkg else ""
        } catch (_: Exception) {
            ""
        }
        cachedDefaultBrowser = resolved
        defaultBrowserCheckedAtMs = now
        return resolved
    }

    fun parse(
        structure: AssistStructure,
        ownPackageName: String,
        isManualRequest: Boolean = false
    ): ParsedStructure {
        val roots = buildList {
            for (i in 0 until structure.windowNodeCount) {
                structure.getWindowNodeAt(i)?.rootViewNode?.let { add(ViewNodeFormNode(it)) }
            }
        }
        val analysis = LoginFormAnalyzer.analyze(
            roots = roots,
            activityPackage = structure.activityComponent?.packageName.orEmpty(),
            ownPackageName = ownPackageName,
            isManualRequest = isManualRequest
        )
        return ParsedStructure(
            packageName = analysis.packageName,
            webDomain = analysis.webDomain,
            usernameId = analysis.usernameNode.autofillId(),
            secondaryUsernameId = analysis.secondaryUsernameNode.autofillId(),
            secondaryUsernameLabel = analysis.secondaryUsernameLabel,
            passwordId = analysis.passwordNode.autofillId(),
            allPasswordIds = analysis.passwordNodes.distinctAutofillIds(),
            generatorPasswordIds = analysis.generatorPasswordNodes.distinctAutofillIds(),
            focusedInputId = analysis.focusedNode.autofillId(),
            allEditableIds = analysis.editableNodes.distinctAutofillIds(),
            usernameText = analysis.usernameText,
            secondaryUsernameText = analysis.secondaryUsernameText,
            passwordText = analysis.passwordText,
            capturedFields = analysis.capturedFields,
            isNumericPasswordFocus = analysis.isNumericPasswordFocus,
            savePasswordId = analysis.savePasswordNode.autofillId(),
            saveTriggerId = analysis.saveTriggerNode.autofillId(),
            canDelaySaveUsername = analysis.canDelaySaveUsername,
            isRichartLogin = analysis.isRichartLogin,
            hasBankIdentifiers = analysis.hasBankIdentifiers,
            requiresSavedMatch = analysis.requiresSavedMatch
        )
    }

    private fun FormNode?.autofillId(): AutofillId? = (this as? ViewNodeFormNode)?.node?.autofillId

    private fun List<FormNode>.distinctAutofillIds(): List<AutofillId> =
        mapNotNull { it.autofillId() }.distinct()

    /** Adapts an `AssistStructure.ViewNode` to [FormNode]; children are created once and cached. */
    private class ViewNodeFormNode(val node: AssistStructure.ViewNode) : FormNode {
        override val isVisible: Boolean get() = node.visibility == View.VISIBLE
        override val excludesDescendantsFromAutofill: Boolean
            get() = node.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        override val idPackage: String get() = node.idPackage.orEmpty()
        override val webDomain: String get() = node.webDomain.orEmpty()
        override val hasHtmlInfo: Boolean get() = node.htmlInfo != null
        override val htmlTag: String get() = node.htmlInfo?.tag.orEmpty().lowercase()
        override val htmlAttributes: List<Pair<String, String>> by lazy {
            node.htmlInfo?.attributes.orEmpty().map { pair ->
                pair.first?.lowercase().orEmpty() to pair.second?.lowercase().orEmpty()
            }
        }
        override val idEntry: String get() = node.idEntry.orEmpty()
        override val hint: String get() = node.hint.orEmpty()
        override val contentDescription: String get() = node.contentDescription?.toString().orEmpty()
        override val autofillHints: List<String> get() = node.autofillHints?.toList().orEmpty()
        override val hasAutofillId: Boolean get() = node.autofillId != null
        override val className: String get() = node.className.orEmpty()
        override val isTextAutofillType: Boolean get() = node.autofillType == View.AUTOFILL_TYPE_TEXT
        override val inputType: Int get() = node.inputType
        override val isFocusable: Boolean get() = node.isFocusable
        override val isFocused: Boolean get() = node.isFocused
        override val text: String get() = node.text?.toString().orEmpty()
        override val autofillText: String
            get() {
                val value = node.autofillValue
                return if (value != null && value.isText) value.textValue?.toString().orEmpty() else ""
            }
        override val children: List<FormNode> by lazy {
            (0 until node.childCount).mapNotNull { i -> node.getChildAt(i)?.let { ViewNodeFormNode(it) } }
        }
    }
}
