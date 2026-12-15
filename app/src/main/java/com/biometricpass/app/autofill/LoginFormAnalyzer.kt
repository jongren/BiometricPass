package com.biometricpass.app.autofill

import android.text.InputType
import java.util.IdentityHashMap

/**
 * Framework-independent view of one node of an Autofill view hierarchy.
 *
 * [AssistStructureParser] adapts `AssistStructure.ViewNode` to this interface, so all login-form
 * heuristics in [LoginFormAnalyzer] can be covered by plain JVM unit tests with hand-built forms.
 * Implementations must return the SAME child instances on every access (identity is used as a key).
 */
interface FormNode {
    val isVisible: Boolean

    /** `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`. */
    val excludesDescendantsFromAutofill: Boolean
    val idPackage: String
    val webDomain: String
    val hasHtmlInfo: Boolean

    /** HTML tag name, lowercase ("" for native views). */
    val htmlTag: String

    /** HTML attributes as lowercase (name, value) pairs. */
    val htmlAttributes: List<Pair<String, String>>
    val idEntry: String
    val hint: String
    val contentDescription: String
    val autofillHints: List<String>
    val hasAutofillId: Boolean
    val className: String
    val isTextAutofillType: Boolean
    val inputType: Int
    val isFocusable: Boolean
    val isFocused: Boolean
    val text: String

    /** Current text from the node's Autofill value ("" when not a text value). */
    val autofillText: String
    val children: List<FormNode>
}

/**
 * Non-blank value captured from an editable input node on a login / authentication form.
 * Allows multi-field forms (e.g. Bank ID + User ID + Password, or unlabeled fields) to present
 * quick-assign chips during Save without losing the 3rd field.
 */
data class CapturedFormField(
    val labelHint: String,
    val value: String,
    val isPasswordMask: Boolean,
    val isNumericPassword: Boolean
)

/**
 * Pure login-form detection heuristics (Android-framework free):
 * - Runs in strict `O(N)` linear time via a single bottom-up memoization pass followed by a
 *   single top-down metadata propagation pass.
 * - Strictly identifies real login / password forms, 3-field Taiwanese bank login forms
 *   (National ID `身分證字號` + User ID `使用者代號` + Password `使用者密碼`, even when the bank
 *   masks National ID or User ID with `TYPE_TEXT_VARIATION_PASSWORD`), and two-step username screens.
 * - Distinguishes `[Email, Password, Confirm Password]` sign-up forms from 3-field Bank logins.
 * - Excludes browser address/omnibox bars, search boxes, stock/promo code inputs, chat/message inputs,
 *   multiline text areas, and `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS` subtrees.
 */
object LoginFormAnalyzer {

    data class Analysis(
        val packageName: String,
        val webDomain: String,
        val usernameNode: FormNode?,
        /** Optional 2nd identifier field on 3-field Bank logins (e.g. `使用者代號` / `User ID`). */
        val secondaryUsernameNode: FormNode? = null,
        val secondaryUsernameLabel: String = "",
        val passwordNode: FormNode?,
        /** Primary password node first, then every other true password node (no duplicates). */
        val passwordNodes: List<FormNode>,
        /**
         * Password nodes that should receive a GENERATED password: [passwordNodes] minus old/current
         * password boxes on change-password forms (falls back to [passwordNodes] if all are "current").
         */
        val generatorPasswordNodes: List<FormNode> = passwordNodes,
        val focusedNode: FormNode?,
        val editableNodes: List<FormNode>,
        val usernameText: String,
        val secondaryUsernameText: String = "",
        val passwordText: String,
        val capturedFields: List<CapturedFormField> = emptyList(),
        val isNumericPasswordFocus: Boolean = false,
        /** Strong evidence required for SaveInfo; filling may use weaker heuristics. */
        val savePasswordNode: FormNode? = null,
        val saveTriggerNode: FormNode? = null,
        val canDelaySaveUsername: Boolean = false,
        val isRichartLogin: Boolean = false,
        val hasBankIdentifiers: Boolean = false,
        /** Unlabelled visible-password inputs are only offered existing matching credentials. */
        val requiresSavedMatch: Boolean = false
    )

    private const val RICHART_PACKAGE = "tw.com.taishinbank.richart"
    private const val RICHART_ID = "normalsigningovernmentid"
    private const val RICHART_USER = "normalsigninusername"
    private const val RICHART_PASSWORD = "normalsigninmima"

    private val IGNORED_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.google.android.inputmethod.latin",
        "com.samsung.android.honeyboard"
    )

    internal val NATIONAL_ID_KEYWORDS = listOf(
        "身分證", "身份證", "統一編號", "統編", "居留證",
        "id_card", "idno", "id_no", "cust_id", "custid", "roc_id", "national_id"
    )

    // Intentionally excludes bare two-character "代號" so stock codes ("股票代號"), product codes
    // ("商品代號"), or promo codes ("優惠代號") are never mistaken for login User IDs.
    internal val USER_ID_CODE_KEYWORDS = listOf(
        "使用者代號", "用戶代號", "網銀代號", "網路銀行代號", "登入代號", "會員代號",
        "客戶代號", "個人代號", "代號/帳號",
        "使用者代碼", "用戶代碼", "登入代碼", "網銀代碼",
        "userid", "user_id", "usercode", "user_code", "login_code"
    )

    private val EMAIL_KEYWORDS = listOf(
        "email", "e-mail", "電子郵件", "信箱", "電郵"
    )

    // Explicit identifier labels allowed to override `TYPE_TEXT_VARIATION_PASSWORD` shoulder-surfing
    // masks (used by Taiwanese banks on National ID / User ID boxes without breaking overseas apps
    // whose password EditText happens to have a generic id like `user_secret_input`).
    private val MASKED_IDENTIFIER_OVERRIDE_KEYWORDS =
        NATIONAL_ID_KEYWORDS + USER_ID_CODE_KEYWORDS + listOf("登入帳號", "會員帳號", "使用者帳號", "帳號")

    // Keyword lists intentionally contain both English and Chinese terms so login forms in either
    // language are recognized regardless of the device's UI locale.
    private val USERNAME_KEYWORDS = listOf(
        "username", "user_name", "user_account",
        "login_id", "login_name", "login_user", "account", "acct",
        "帳號", "帳戶", "使用者名稱", "用戶名",
        "登入帳號", "會員帳號", "員工編號", "工號"
    ) + EMAIL_KEYWORDS + NATIONAL_ID_KEYWORDS + USER_ID_CODE_KEYWORDS

    private val PASSWORD_KEYWORDS = listOf(
        "password", "passwd", "passcode", "pwd", "user_pin", "pin_code", "pincode",
        "new-password", "current-password",
        "密碼", "通行碼", "暗號"
    )

    private val CONFIRM_OR_CHANGE_PASSWORD_KEYWORDS = listOf(
        "confirm", "repeat", "retype", "verify_pwd", "new-password", "new_password",
        "old_password", "current-password",
        "確認密碼", "再次輸入", "重輸密碼", "新密碼", "舊密碼", "變更密碼"
    )

    // Old / current password boxes on change-password forms must never receive a generated password.
    private val OLD_PASSWORD_KEYWORDS = listOf(
        "old_password", "oldpassword", "old-password", "old_pwd", "oldpwd",
        "current-password", "current_password", "currentpassword", "cur_pwd",
        "舊密碼", "原密碼", "目前密碼", "現有密碼", "原始密碼", "目前的密碼"
    )

    // Upper bound for memoized pure-label text per subtree (keeps Pass 1 strictly O(N)).
    private const val MAX_PURE_LABEL_LENGTH = 96

    private val NON_CREDENTIAL_KEYWORDS = listOf(
        "url_bar", "location_bar", "omnibox", "address_bar", "mozac_browser_toolbar",
        "search", "query", "filter", "find_in_page",
        "chat", "message", "msg_input", "send_msg", "comment", "reply", "post_content",
        "note", "memo", "captcha", "otp", "one-time-code", "sms_code", "verify_code", "verification_code",
        "stock_code", "promo_code", "coupon",
        "搜尋", "查找", "輸入訊息", "傳送訊息", "聊天", "留言", "評論", "備註", "驗證碼",
        "股票代號", "商品代號", "優惠代號", "折扣碼", "推薦碼"
    )

    private val NON_CREDENTIAL_HTML_TYPES = setOf(
        "search", "hidden", "submit", "button", "reset", "checkbox", "radio",
        "file", "image", "range", "color", "date", "datetime-local", "month", "week", "time"
    )

    // android.view.View autofill hint values (kept as literals so this object stays framework free)
    private const val HINT_PASSWORD = "password"
    private const val HINT_USERNAME = "username"
    private const val HINT_EMAIL_ADDRESS = "emailaddress"
    private const val HINT_PHONE = "phone"
    private val HTML_FIELD_LABEL_ATTRIBUTES = setOf("name", "id", "placeholder", "aria-label", "label")
    private val PASSWORD_HINTS = setOf("password", "passwordauto", "passcode", "newpassword", "new-password", "current-password")
    private val USERNAME_HINTS = setOf("username", "username-new", "newusername")
    private val IDENTIFIER_HINTS = setOf("email", "emailaddress", "phone", "phonenumber", "tel", "phonenational")
    private val WHITESPACE = Regex("\\s+")

    fun analyze(
        roots: List<FormNode>,
        activityPackage: String,
        ownPackageName: String,
        isManualRequest: Boolean = false
    ): Analysis {
        var detectedPackage = activityPackage
        var detectedDomain = ""
        val rawPasswordNodes = mutableListOf<FormNode>()
        val explicitUsernameNodes = mutableListOf<FormNode>()
        val visiblePasswordCandidates = mutableListOf<FormNode>()
        var focusedNode: FormNode? = null
        val allEditableNodes = mutableListOf<FormNode>()
        val nodeInheritedMeta = IdentityHashMap<FormNode, String>()

        // Pass 1 (Bottom-Up O(N)): Memoize editable descendant counts (capped at 2: 0, 1, or 2+)
        // and pure non-editable label texts so Pass 2 never re-walks any subtree.
        val loginButtons = mutableListOf<FormNode>()
        val editableCountMap = IdentityHashMap<FormNode, Int>()
        val pureLabelMap = IdentityHashMap<FormNode, String>()

        fun precomputeSubtree(node: FormNode, depth: Int): Int {
            if (!node.isVisible || (!isManualRequest && node.excludesDescendantsFromAutofill)) {
                editableCountMap[node] = 0
                return 0
            }
            // Buttons are not editable, so the later editable-only traversal skips them.
            if (activityPackage == RICHART_PACKAGE && node.hasAutofillId &&
                (node.htmlTag == "button" || (node.htmlTag == "input" &&
                    node.htmlAttributes.any { it.first == "type" && it.second == "submit" })) &&
                node.htmlAttributes.any { it.first == "id" && it.second == "loginbutton" }
            ) {
                loginButtons.add(node)
            }
            val isEdit = isEditableInputNode(node)
            var count = if (isEdit) 1 else 0
            for (child in node.children) {
                val c = precomputeSubtree(child, depth + 1)
                count = (count + c).coerceAtMost(2)
            }
            editableCountMap[node] = count

            if (count == 0 && !isEdit) {
                val ownText = node.text.trim().takeIf { it.length in 1..28 }.orEmpty()
                if (node.children.isEmpty()) {
                    if (ownText.isNotEmpty()) pureLabelMap[node] = ownText
                } else {
                    val combined = buildString {
                        if (ownText.isNotEmpty()) append(ownText)
                        for (child in node.children) {
                            val sub = pureLabelMap[child].orEmpty()
                            if (sub.isNotEmpty()) {
                                if (isNotEmpty()) append(" ")
                                append(sub)
                            }
                        }
                    }.trim()
                    // Truncate (never drop) long label groups so a field caption followed by long
                    // helper text (e.g. "使用者代號" + format rules) still contributes its keyword.
                    if (combined.isNotEmpty()) {
                        pureLabelMap[node] = combined.take(MAX_PURE_LABEL_LENGTH)
                    }
                }
            }
            return count
        }

        roots.forEach { precomputeSubtree(it, 0) }

        // Pass 2 (Top-Down O(N)): Propagate container/sibling labels and classify editable inputs.
        fun traverse(node: FormNode, inheritedMeta: String = "", insideWebTree: Boolean = false) {
            if (!node.isVisible) return
            if (!isManualRequest && node.excludesDescendantsFromAutofill) return

            val nodePkg = node.idPackage
            if (detectedPackage.isBlank() &&
                nodePkg.isNotBlank() &&
                nodePkg != ownPackageName &&
                !IGNORED_PACKAGES.contains(nodePkg)
            ) {
                detectedPackage = nodePkg
            }

            val currentInsideWeb = insideWebTree || isWebNode(node)
            if (detectedDomain.isBlank() && node.webDomain.isNotBlank()) {
                detectedDomain = node.webDomain.trim()
            }

            val ownMeta = buildString {
                append(node.idEntry)
                append(" ")
                append(node.hint)
                append(" ")
                append(node.contentDescription)
                for ((key, value) in node.htmlAttributes) {
                    if (key in HTML_FIELD_LABEL_ATTRIBUTES || key == "autocomplete") {
                        append(" ")
                        append(value)
                    }
                }
                if (node.autofillHints.isNotEmpty()) {
                    append(" ")
                    append(node.autofillHints.joinToString(" "))
                }
            }.trim()

            val effectiveMeta = when {
                inheritedMeta.isNotBlank() && ownMeta.isNotBlank() -> "$ownMeta $inheritedMeta"
                ownMeta.isNotBlank() -> ownMeta
                else -> inheritedMeta
            }

            val isEdit = isEditableInputNode(node)
            if (isEdit &&
                !isExcludedNonCredentialInput(
                    node = node,
                    ownMeta = ownMeta,
                    effectiveMeta = effectiveMeta,
                    hostPackage = detectedPackage,
                    insideWebTree = currentInsideWeb
                )
            ) {
                allEditableNodes.add(node)
                nodeInheritedMeta[node] = effectiveMeta
                if (node.isFocused) {
                    focusedNode = node
                }

                when {
                    isStrictPasswordNode(node, effectiveMeta) -> {
                        rawPasswordNodes.add(node)
                    }
                    isUsernameNode(node, effectiveMeta) -> {
                        explicitUsernameNodes.add(node)
                    }
                    isVisiblePasswordInputType(node) -> {
                        visiblePasswordCandidates.add(node)
                    }
                }
            }

            if (isEdit || node.children.isEmpty()) return

            val editableDescendantCount = editableCountMap[node] ?: 0
            if (editableDescendantCount == 1 && node.children.size in 1..6) {
                val singleInputMeta = buildString {
                    if (effectiveMeta.isNotBlank()) append(effectiveMeta)
                    for (child in node.children) {
                        if ((editableCountMap[child] ?: 0) == 0) {
                            val lbl = pureLabelMap[child].orEmpty()
                            if (lbl.isNotBlank()) {
                                if (isNotEmpty()) append(" ")
                                append(lbl)
                            }
                        }
                    }
                }.trim()
                for (child in node.children) {
                    traverse(child, singleInputMeta, currentInsideWeb)
                }
            } else if (editableDescendantCount > 0) {
                // Covers both multi-input containers AND single-input containers with > 6 children
                // (e.g. flattened React Native roots where manual autofill exposes 1 EditText among 10+ labels):
                // pair each pure label sibling strictly with the immediately following single-input sibling!
                var pendingSiblingLabel = ""
                for (child in node.children) {
                    if (!child.isVisible) continue
                    val childEditCount = editableCountMap[child] ?: 0
                    if (childEditCount == 0) {
                        val lbl = pureLabelMap[child].orEmpty()
                        if (lbl.isNotBlank()) {
                            pendingSiblingLabel = lbl
                        }
                    } else if (childEditCount == 1) {
                        traverse(child, pendingSiblingLabel, currentInsideWeb)
                        pendingSiblingLabel = ""
                    } else {
                        pendingSiblingLabel = ""
                        traverse(child, "", currentInsideWeb)
                    }
                }
            }
        }

        roots.forEach { traverse(it) }

        // Promote standalone `textVisiblePassword` ONLY when an explicit username precedes it
        if (rawPasswordNodes.isEmpty() && visiblePasswordCandidates.isNotEmpty() && explicitUsernameNodes.isNotEmpty()) {
            val firstUserIdx = allEditableNodes.indexOf(explicitUsernameNodes.first())
            val visPwd = visiblePasswordCandidates.firstOrNull { allEditableNodes.indexOf(it) > firstUserIdx }
            if (visPwd != null) {
                rawPasswordNodes.add(visPwd)
            }
        }

        // A revealed password on step 2 may have no username or label in this structure.
        // Keep a fill-only candidate; the service must require an existing app/domain match.
        val requiresSavedMatch = rawPasswordNodes.isEmpty() && explicitUsernameNodes.isEmpty() &&
            visiblePasswordCandidates.isNotEmpty()
        if (requiresSavedMatch) {
            (visiblePasswordCandidates.firstOrNull { it.isFocused }
                ?: visiblePasswordCandidates.singleOrNull())?.let { rawPasswordNodes.add(it) }
        }

        // Richart WebView can expose just the focused input, with a fresh virtual ID each
        // time. All three inputs are masked. Only bind IDs from this structure.
        fun richartField(id: String) = allEditableNodes.singleOrNull { node ->
            node.htmlTag == "input" && node.htmlAttributes.any { it.first == "id" && it.second == id }
        }
        val richartId = if (detectedPackage == RICHART_PACKAGE) richartField(RICHART_ID) else null
        val richartUser = if (detectedPackage == RICHART_PACKAGE) richartField(RICHART_USER) else null
        val richartPassword = if (detectedPackage == RICHART_PACKAGE) richartField(RICHART_PASSWORD) else null
        val richartFields = listOfNotNull(richartId, richartUser, richartPassword)
        val isRichartLogin = richartFields.isNotEmpty() &&
            (focusedNode == null || focusedNode in richartFields)

        val confirmedPasswordNodes = if (isRichartLogin) listOfNotNull(richartPassword)
        else resolveConfirmedPasswordNodes(
            allEditableNodes = allEditableNodes,
            rawPasswordNodes = rawPasswordNodes,
            explicitUsernameNodes = explicitUsernameNodes,
            nodeInheritedMeta = nodeInheritedMeta
        )
        val passwordNode: FormNode? = confirmedPasswordNodes.firstOrNull()
        val generatorPasswordNodes = confirmedPasswordNodes
            .filterNot { isOldPasswordNode(it, nodeInheritedMeta[it].orEmpty()) }
            .ifEmpty { confirmedPasswordNodes }

        var usernameNode: FormNode? = null
        var secondaryUsernameNode: FormNode? = null

        if (isRichartLogin) {
            usernameNode = richartId
            secondaryUsernameNode = richartUser
        } else if (passwordNode != null) {
            val pwdIsWeb = isWebNode(passwordNode)
            val pwdIdx = allEditableNodes.indexOf(passwordNode)
            val precedingIdentifierNodes = allEditableNodes
                .subList(0, pwdIdx.coerceAtLeast(0))
                .filter { isWebNode(it) == pwdIsWeb && it !in confirmedPasswordNodes }

            when {
                precedingIdentifierNodes.size >= 2 -> {
                    val natId = precedingIdentifierNodes.firstOrNull { n ->
                        val meta = nodeInheritedMeta[n].orEmpty().lowercase()
                        NATIONAL_ID_KEYWORDS.any { meta.contains(it) }
                    }
                    val userCode = precedingIdentifierNodes.firstOrNull { n ->
                        n !== natId && USER_ID_CODE_KEYWORDS.any {
                            nodeInheritedMeta[n].orEmpty().lowercase().contains(it)
                        }
                    }
                    if (natId != null && userCode != null) {
                        usernameNode = natId
                        secondaryUsernameNode = userCode
                    } else {
                        usernameNode = precedingIdentifierNodes[precedingIdentifierNodes.size - 2]
                        secondaryUsernameNode = precedingIdentifierNodes[precedingIdentifierNodes.size - 1]
                    }
                }
                precedingIdentifierNodes.size == 1 -> {
                    usernameNode = precedingIdentifierNodes.single()
                }
                else -> {
                    usernameNode = explicitUsernameNodes.firstOrNull {
                        isWebNode(it) == pwdIsWeb && it !in confirmedPasswordNodes
                    }
                }
            }
        } else if (explicitUsernameNodes.size >= 2) {
            val natId = explicitUsernameNodes.firstOrNull { n ->
                val meta = nodeInheritedMeta[n].orEmpty().lowercase()
                NATIONAL_ID_KEYWORDS.any { meta.contains(it) }
            }
            val userCode = explicitUsernameNodes.firstOrNull { n ->
                n !== natId && USER_ID_CODE_KEYWORDS.any {
                    nodeInheritedMeta[n].orEmpty().lowercase().contains(it)
                }
            }
            if (natId != null && userCode != null) {
                usernameNode = natId
                secondaryUsernameNode = userCode
            } else {
                usernameNode = explicitUsernameNodes[0]
                secondaryUsernameNode = explicitUsernameNodes[1]
            }
        } else {
            usernameNode = explicitUsernameNodes.firstOrNull()
        }

        val hasBankIdentifiers = isRichartLogin || (secondaryUsernameNode != null &&
            NATIONAL_ID_KEYWORDS.any { nodeInheritedMeta[usernameNode].orEmpty().contains(it, ignoreCase = true) })
        val secondaryUsernameLabel = if (richartUser != null && isRichartLogin) "使用者代號" else secondaryUsernameNode?.let { node ->
            resolveCleanFieldLabel(node, nodeInheritedMeta[node].orEmpty())
        }.orEmpty()

        val eligibleFields = if (isRichartLogin) richartFields else allEditableNodes
        val capturedFields = buildList<CapturedFormField> {
            for (editable in eligibleFields) {
                val valText = extractNodeText(editable).trim()
                if (valText.isEmpty()) continue
                val meta = nodeInheritedMeta[editable].orEmpty()
                val isPwd = editable in confirmedPasswordNodes
                val isNumPwd = isPwd && isNumericPinNode(editable, meta)
                val label = resolveCleanFieldLabel(editable, meta)
                if (none { it.value == valText && it.isPasswordMask == isPwd }) {
                    add(
                        CapturedFormField(
                            labelHint = label,
                            value = valText,
                            isPasswordMask = isPwd,
                            isNumericPassword = isNumPwd
                        )
                    )
                }
            }
        }

        val focusTarget = focusedNode ?: passwordNode
        val isNumericPasswordFocus = focusTarget != null &&
            isNumericPinNode(focusTarget, nodeInheritedMeta[focusTarget].orEmpty())

        return Analysis(
            packageName = if (detectedPackage == ownPackageName) "" else detectedPackage,
            webDomain = detectedDomain,
            usernameNode = usernameNode,
            secondaryUsernameNode = secondaryUsernameNode,
            secondaryUsernameLabel = secondaryUsernameLabel,
            passwordNode = passwordNode,
            passwordNodes = confirmedPasswordNodes,
            generatorPasswordNodes = generatorPasswordNodes,
            focusedNode = focusedNode,
            editableNodes = eligibleFields,
            usernameText = extractNodeText(usernameNode),
            secondaryUsernameText = extractNodeText(secondaryUsernameNode),
            passwordText = extractNodeText(passwordNode),
            capturedFields = capturedFields,
            isNumericPasswordFocus = isNumericPasswordFocus,
            // Richart exposes its password by a stable HTML ID even when inputType is 0.
            saveTriggerNode = if (isRichartLogin && richartPassword != null) loginButtons.singleOrNull() else null,
            savePasswordNode = passwordNode?.takeIf { isRichartLogin || isStrongPasswordNode(it) },
            canDelaySaveUsername = if (isRichartLogin) {
                richartPassword == null && (richartId != null || richartUser != null)
            } else usernameNode?.let { hasExplicitUsernameHint(it) } == true,
            isRichartLogin = isRichartLogin,
            hasBankIdentifiers = hasBankIdentifiers,
            requiresSavedMatch = !isRichartLogin && requiresSavedMatch
        )
    }

    private fun resolveConfirmedPasswordNodes(
        allEditableNodes: List<FormNode>,
        rawPasswordNodes: List<FormNode>,
        explicitUsernameNodes: List<FormNode>,
        nodeInheritedMeta: Map<FormNode, String>
    ): List<FormNode> {
        if (rawPasswordNodes.size <= 1) return rawPasswordNodes

        val hasConfirmOrChangeKeyword = rawPasswordNodes.any { node ->
            val meta = "${ownMetaLower(node)} ${nodeInheritedMeta[node].orEmpty().lowercase()}"
            CONFIRM_OR_CHANGE_PASSWORD_KEYWORDS.any { meta.contains(it) }
        }
        if (hasConfirmOrChangeKeyword) {
            return rawPasswordNodes
        }

        val lastTwoTexts = rawPasswordNodes.takeLast(2).map { extractNodeText(it).trim() }
        if (lastTwoTexts.size == 2 &&
            lastTwoTexts[0].isNotEmpty() &&
            lastTwoTexts[0] == lastTwoTexts[1]
        ) {
            return rawPasswordNodes
        }

        // Distinguish unlabeled `[Email, Password, Confirm Password]` sign-up forms from 3-field
        // Taiwanese Bank logins (`[National ID, Masked User ID, Password]`): bank 3-field logins
        // never start with an Email input, whereas `[Email, Pwd1, Pwd2]` is a sign-up form that
        // wants both password boxes filled when generating a password.
        if (rawPasswordNodes.size == 2 &&
            explicitUsernameNodes.size == 1 &&
            isExplicitEmailNode(explicitUsernameNodes.single(), nodeInheritedMeta[explicitUsernameNodes.single()].orEmpty())
        ) {
            val firstPwdHasIdHint = run {
                val meta = "${ownMetaLower(rawPasswordNodes[0])} ${nodeInheritedMeta[rawPasswordNodes[0]].orEmpty().lowercase()}"
                NATIONAL_ID_KEYWORDS.any { meta.contains(it) } || USER_ID_CODE_KEYWORDS.any { meta.contains(it) }
            }
            if (!firstPwdHasIdHint) {
                return rawPasswordNodes
            }
        }

        if (explicitUsernameNodes.isEmpty() || allEditableNodes.size >= 3) {
            return listOf(rawPasswordNodes.last())
        }

        return rawPasswordNodes
    }

    private fun isOldPasswordNode(node: FormNode, inheritedMeta: String): Boolean {
        val meta = buildString {
            append(ownMetaLower(node))
            append(" ")
            append(inheritedMeta.lowercase())
            for (h in node.autofillHints) {
                append(" ")
                append(h.lowercase())
            }
            for ((k, v) in node.htmlAttributes) {
                if (k == "name" || k == "id" || k == "autocomplete") {
                    append(" ")
                    append(v)
                }
            }
        }
        return OLD_PASSWORD_KEYWORDS.any { meta.contains(it) }
    }

    private fun isExplicitEmailNode(node: FormNode, inheritedMeta: String): Boolean {
        if (node.autofillHints.any { it.lowercase().contains(HINT_EMAIL_ADDRESS) }) return true
        val inputType = node.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if ((inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        ) {
            return true
        }
        if (node.htmlAttributes.any { (k, v) -> k == "type" && v == "email" }) return true
        val meta = "${ownMetaLower(node)} ${inheritedMeta.lowercase()}"
        return EMAIL_KEYWORDS.any { meta.contains(it) }
    }

    private fun isNumericPinNode(node: FormNode, effectiveMeta: String): Boolean {
        val inputType = node.inputType
        val isNumberPwd = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            (inputType and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        if (isNumberPwd) return true
        val lower = effectiveMeta.lowercase()
        return lower.contains("pin") ||
            lower.contains("passcode") ||
            lower.contains("交易密碼") ||
            lower.contains("提款密碼") ||
            lower.contains("支付密碼") ||
            lower.contains("安全碼")
    }

    private fun resolveCleanFieldLabel(node: FormNode, inheritedMeta: String): String {
        val directHint = node.hint.trim()
        if (directHint.length in 1..24) return directHint
        val desc = node.contentDescription.trim()
        if (desc.length in 1..24) return desc
        val inheritedLower = inheritedMeta.lowercase()
        when {
            USER_ID_CODE_KEYWORDS.any { inheritedLower.contains(it) } -> return "使用者代號"
            NATIONAL_ID_KEYWORDS.any { inheritedLower.contains(it) } -> return "身分證字號"
        }
        val idClean = node.idEntry.trim()
        if (idClean.length in 3..24 && !idClean.matches(Regex("^[a-z]{1,2}\\d+$", RegexOption.IGNORE_CASE))) {
            return idClean
        }
        return inheritedMeta.trim().take(24)
    }

    private fun isWebNode(node: FormNode): Boolean = node.webDomain.isNotBlank() || node.hasHtmlInfo

    private fun isEditableInputNode(node: FormNode): Boolean {
        if (!node.hasAutofillId) return false
        val className = node.className
        if (className.contains("Layout", ignoreCase = true) ||
            className.contains("ViewGroup", ignoreCase = true)
        ) {
            return false
        }
        val htmlTag = node.htmlTag
        if (htmlTag.isNotBlank() && htmlTag != "input" && htmlTag != "textarea") {
            return false
        }
        return node.isTextAutofillType ||
            className.contains("EditText", ignoreCase = true) ||
            className.contains("AutoCompleteTextView", ignoreCase = true) ||
            htmlTag == "input" ||
            (node.inputType != 0 && node.isFocusable)
    }

    private fun isExcludedNonCredentialInput(
        node: FormNode,
        ownMeta: String,
        effectiveMeta: String,
        hostPackage: String,
        insideWebTree: Boolean
    ): Boolean {
        if (AssistStructureParser.isBrowserPackage(hostPackage) && !insideWebTree) {
            return true
        }

        if (node.htmlTag == "textarea") {
            return true
        }

        for ((attrName, attrVal) in node.htmlAttributes) {
            if (attrName == "type" && NON_CREDENTIAL_HTML_TYPES.contains(attrVal)) return true
            if (attrName == "role" && attrVal == "searchbox") return true
        }
        // OTP / payment hints describe a different data type, even when rendered as a password.
        if (semanticHints(node).any {
                it == "one-time-code" || it.endsWith("otpcode") || it.startsWith("creditcard") ||
                    it.startsWith("cc-")
            }) return true

        // Developer-supplied field semantics outrank incidental resource IDs and ancestor labels.
        if (hasExplicitPasswordHint(node) || hasExplicitIdentifierHint(node)) return false

        val ownLower = ownMeta.lowercase()
        val ownPassword = PASSWORD_KEYWORDS.any { ownLower.contains(it) }
        val ownUsername = USERNAME_KEYWORDS.any { ownLower.contains(it) }
        if (!ownPassword && NON_CREDENTIAL_KEYWORDS.any { ownLower.contains(it) }) return true
        if (hasHiddenPasswordInputType(node) ||
            node.htmlAttributes.any { it.first == "type" && it.second == "password" }) return false

        val inputType = node.inputType
        if ((inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT) {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val isMultiLine = (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0 ||
                (inputType and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0
            val isChatMessageVariation = variation == InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE ||
                variation == InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE
            if (isChatMessageVariation || (isMultiLine && !ownPassword && !ownUsername)) return true
        }
        // Ancestor/helper text is too weak to veto a real login input. For ambiguous fields,
        // keep the exclusion unless the same field caption also provides credential evidence.
        val inherited = effectiveMeta.lowercase()
        if (!ownPassword && !ownUsername &&
            PASSWORD_KEYWORDS.none { inherited.contains(it) } &&
            USERNAME_KEYWORDS.none { inherited.contains(it) } &&
            NON_CREDENTIAL_KEYWORDS.any { inherited.contains(it) }) return true

        return false
    }

    private fun hasHiddenPasswordInputType(node: FormNode): Boolean {
        val inputType = node.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val isHiddenTextPassword = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        val isNumberPassword = (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        return isHiddenTextPassword || isNumberPassword
    }

    private fun isVisiblePasswordInputType(node: FormNode): Boolean {
        val inputType = node.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
    }

    private fun ownMetaLower(node: FormNode): String = buildString {
        append(node.idEntry.lowercase())
        append(" ")
        append(node.hint.lowercase())
        append(" ")
        append(node.contentDescription.lowercase())
        for ((key, value) in node.htmlAttributes) {
            if (key in HTML_FIELD_LABEL_ATTRIBUTES) {
                append(" ")
                append(value.lowercase())
            }
        }
    }

    private fun semanticHints(node: FormNode): Set<String> = buildSet {
        addAll(node.autofillHints.map { it.lowercase() })
        node.htmlAttributes.filter { it.first == "autocomplete" }.forEach { (_, value) ->
            addAll(value.lowercase().split(WHITESPACE))
        }
    }

    private fun hasExplicitPasswordHint(node: FormNode): Boolean = semanticHints(node).any {
        it in PASSWORD_HINTS
    }

    private fun hasExplicitUsernameHint(node: FormNode): Boolean = semanticHints(node).any {
        it in USERNAME_HINTS
    }

    private fun hasExplicitIdentifierHint(node: FormNode): Boolean =
        hasExplicitUsernameHint(node) || semanticHints(node).any {
            it in IDENTIFIER_HINTS
        }

    private fun isStrongPasswordNode(node: FormNode): Boolean {
        if (hasExplicitPasswordHint(node)) return true
        if (hasExplicitIdentifierHint(node)) return false
        return hasHiddenPasswordInputType(node) ||
            node.htmlAttributes.any { it.first == "type" && it.second == "password" } ||
            PASSWORD_KEYWORDS.any { ownMetaLower(node).contains(it) }
    }

    private fun isStrictPasswordNode(node: FormNode, inheritedMeta: String = ""): Boolean {
        if (hasExplicitPasswordHint(node)) return true
        if (hasExplicitIdentifierHint(node)) return false
        for (hint in node.autofillHints) {
            val h = hint.lowercase()
            if (h.contains(HINT_PASSWORD) || h.contains("passcode")) {
                return true
            }
            if (h.contains(HINT_USERNAME) || h.contains(HINT_EMAIL_ADDRESS) || h.contains(HINT_PHONE)) {
                return false
            }
        }

        val ownLower = ownMetaLower(node)
        val combinedMeta = if (inheritedMeta.isNotBlank()) {
            "$ownLower ${inheritedMeta.lowercase()}"
        } else {
            ownLower
        }

        // Explicitly labeled Taiwanese Bank ID / User ID / Chinese Account fields often set
        // `inputType = textPassword` solely to mask dots against shoulder surfing. Only override
        // `hasHiddenPasswordInputType` for explicit ID / User ID / Chinese account labels (not
        // generic English `user_...` resource IDs that some overseas apps put on password views).
        if (MASKED_IDENTIFIER_OVERRIDE_KEYWORDS.any { combinedMeta.contains(it) } &&
            PASSWORD_KEYWORDS.none { combinedMeta.contains(it) }
        ) {
            return false
        }

        if (hasHiddenPasswordInputType(node)) {
            return true
        }

        for ((attrName, attrVal) in node.htmlAttributes) {
            if (attrName == "type" && attrVal == "password") return true
            if ((attrName == "name" || attrName == "id" || attrName == "autocomplete") &&
                PASSWORD_KEYWORDS.any { attrVal.contains(it) }
            ) {
                return true
            }
        }

        if (USERNAME_KEYWORDS.any { combinedMeta.contains(it) } &&
            PASSWORD_KEYWORDS.none { combinedMeta.contains(it) }
        ) {
            return false
        }

        return PASSWORD_KEYWORDS.any { combinedMeta.contains(it) }
    }

    private fun isUsernameNode(node: FormNode, inheritedMeta: String = ""): Boolean {
        if (isStrictPasswordNode(node, inheritedMeta)) return false
        if (hasExplicitIdentifierHint(node)) return true

        for (hint in node.autofillHints) {
            val h = hint.lowercase()
            if (h.contains(HINT_USERNAME) ||
                h.contains(HINT_EMAIL_ADDRESS) ||
                USERNAME_KEYWORDS.any { h.contains(it) }
            ) {
                return true
            }
        }

        val inputType = node.inputType
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if ((inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        ) {
            return true
        }

        for ((attrName, attrVal) in node.htmlAttributes) {
            if (attrName == "type" && attrVal == "email") return true
            if ((attrName == "name" || attrName == "id" || attrName == "autocomplete") &&
                USERNAME_KEYWORDS.any { attrVal.contains(it) }
            ) {
                return true
            }
        }

        val combinedMeta = buildString {
            append(ownMetaLower(node))
            if (inheritedMeta.isNotBlank()) {
                append(" ")
                append(inheritedMeta.lowercase())
            }
        }
        return USERNAME_KEYWORDS.any { combinedMeta.contains(it) }
    }

    private fun extractNodeText(node: FormNode?): String {
        if (node == null) return ""
        return node.autofillText.ifBlank { node.text }
    }
}
