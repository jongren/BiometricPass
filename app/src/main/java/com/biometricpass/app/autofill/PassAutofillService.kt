package com.biometricpass.app.autofill

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.RegexValidator
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.view.autofill.AutofillId
import android.widget.inline.InlinePresentationSpec
import com.biometricpass.app.BiometricPassApp
import com.biometricpass.app.R
import com.biometricpass.app.crypto.InMemorySecretRelay
import com.biometricpass.app.data.repository.CredentialMatchRules
import com.biometricpass.app.service.ActiveAppContextTracker
import com.biometricpass.app.service.QuickActionNotificationHelper
import com.biometricpass.app.ui.autofill.AuthAndPickActivity
import com.biometricpass.app.ui.generate.GenerateAndSaveActivity
import com.biometricpass.app.util.AppLog
import com.biometricpass.app.util.MaskedIdentifierHelper
import com.biometricpass.app.util.PendingIntentBalHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

/**
 * Native AutofillService following official Android `AutofillService` best practices:
 * - Only monitors real login / password forms (`passwordId != null`) or explicit two-step login
 *   username screens that already have saved credentials (plus explicit `FLAG_MANUAL_REQUEST`).
 * - Strictly attaches immediate [SaveInfo] ONLY when a strong password field (`savePasswordId`) exists
 *   and validates that the password field is non-blank, preventing false save prompts in chat apps
 *   (e.g. LINE) or news/content webpages.
 */
class PassAutofillService : AutofillService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requestCodeGenerator = AtomicInteger(1000)

    override fun onConnected() {
        super.onConnected()
        QuickActionNotificationHelper.showIfEnabled(this)
    }

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback
    ) {
        if (cancellationSignal.isCanceled) {
            callback.onSuccess(null)
            return
        }

        val fillContexts = request.fillContexts
        val latestStructure = fillContexts.lastOrNull()?.structure
        if (latestStructure == null) {
            callback.onSuccess(null)
            return
        }

        val isManualRequest = (request.flags and FillRequest.FLAG_MANUAL_REQUEST) != 0
        val parsed = try {
            AssistStructureParser.parse(
                structure = latestStructure,
                ownPackageName = packageName,
                isManualRequest = isManualRequest
            )
        } catch (e: Exception) {
            AppLog.w("PassAutofillService", "AssistStructure parse failed", e)
            callback.onSuccess(null)
            return
        }

        if (parsed.packageName.isNotBlank()) {
            ActiveAppContextTracker.updateActiveApp(
                packageName = parsed.packageName,
                webDomain = parsed.webDomain,
                ownPackageName = packageName
            )
        }

        // Ignore screens that have neither a password field nor an explicit login username field
        // (unless the user explicitly invoked manual autofill via long-press -> Autofill).
        // Note: On manual requests triggered from the floating text-selection menu, the target
        // EditText may transiently report `isFocused == false` in AssistStructure, so accept
        // any detected editable input when `isManualRequest` is true.
        // Checked BEFORE caching any visible text so chat/search/note inputs never enter RAM.
        val hasManualEditable = isManualRequest &&
            (parsed.focusedInputId != null || parsed.allEditableIds.isNotEmpty())
        if (!parsed.hasCredentialFields && !hasManualEditable) {
            callback.onSuccess(null)
            return
        }

        // Cache any unmasked account / User ID text visible on verified credential forms so if
        // the target App masks the field with '*' on submit, onSaveRequest can recover it.
        // (Manual requests on non-credential screens are never cached.)
        val unmaskedVisibleInputs = if (parsed.savePasswordId != null || parsed.canDelaySaveUsername) {
            buildList {
                if (parsed.usernameText.isNotBlank()) add(parsed.usernameText)
                if (parsed.secondaryUsernameText.isNotBlank()) add(parsed.secondaryUsernameText)
                for (cf in parsed.capturedFields) {
                    if (!cf.isPasswordMask && cf.value.isNotBlank()) add(cf.value)
                }
            }
        } else {
            emptyList()
        }
        if (unmaskedVisibleInputs.isNotEmpty()) {
            InMemorySecretRelay.recordRecentUnmaskedInputs(
                packageName = parsed.packageName,
                webDomain = parsed.webDomain,
                values = unmaskedVisibleInputs
            )
        }

        // Bind Autofill datasets ONLY to actual credential fields, never to search/chat inputs.
        // On confirmed password forms (e.g. 3-field Bank logins: ID + User ID + Password), attach
        // up to 6 companion editable inputs so focusing User ID or a dialog field shows chips.
        val targetIds = buildList {
            parsed.usernameId?.let { add(it) }
            parsed.secondaryUsernameId?.let { if (!contains(it)) add(it) }
            parsed.passwordId?.let { if (!contains(it)) add(it) }
            for (pwdId in parsed.allPasswordIds) {
                if (!contains(pwdId)) add(pwdId)
            }
            if (parsed.hasPasswordField || parsed.secondaryUsernameId != null || isManualRequest) {
                for (editId in parsed.allEditableIds.take(6)) {
                    if (!contains(editId)) add(editId)
                }
            }
            if (isManualRequest) {
                parsed.focusedInputId?.let { if (!contains(it)) add(it) }
            }
        }

        if (targetIds.isEmpty()) {
            callback.onSuccess(null)
            return
        }

        val app = application as BiometricPassApp
        // Firstrade's React Native login can lose inline suggestions on focus changes
        // (observed with Samsung Keyboard on Android 16). Use the framework menu for this app.
        val inlineSpecs: List<InlinePresentationSpec>
        val maxInlineSuggestions: Int
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && parsed.packageName != "com.firstrade.android") {
            val inlineRequest = request.inlineSuggestionsRequest
            inlineSpecs = inlineRequest?.inlinePresentationSpecs.orEmpty()
            maxInlineSuggestions = inlineRequest?.maxSuggestionCount ?: 0
        } else {
            inlineSpecs = emptyList()
            maxInlineSuggestions = 0
        }

        val fillJob = serviceScope.launch {
            var responded = false
            fun respond(response: FillResponse?) {
                if (responded) return
                responded = true
                callback.onSuccess(response)
            }

            try {

                val lookup = app.repository.lookupForAutofill(
                    packageName = parsed.packageName,
                    webDomain = parsed.webDomain
                )
                val preferPinRecord = parsed.isNumericPasswordFocus && parsed.usernameId == null
                val matchedCredentials = if (preferPinRecord) {
                    lookup.matchedCredentials.sortedByDescending {
                        CredentialMatchRules.isSecondarySecretTitle(it.title) || it.username.isBlank()
                    }
                } else {
                    lookup.matchedCredentials.sortedByDescending { it.username.isNotBlank() }
                }
                val hasSignatureBlocked = lookup.hasSignatureBlocked
                val totalVaultCount = lookup.totalVaultCount

                if (parsed.requiresSavedMatch && matchedCredentials.isEmpty() && !isManualRequest) {
                    ensureActive()
                    respond(null)
                    return@launch
                }

                // Ambiguous email-only screens require a saved match. Explicit username semantics
                // also allow opening the vault picker before a new app/domain association is saved.
                // Their username is retained below using FLAG_DELAY_SAVE (available since API 29).
                if (!parsed.hasPasswordField &&
                    parsed.secondaryUsernameId == null &&
                    !parsed.canDelaySaveUsername &&
                    !isManualRequest &&
                    matchedCredentials.isEmpty() &&
                    !hasSignatureBlocked
                ) {
                    ensureActive()
                    respond(null)
                    return@launch
                }

                val responseBuilder = FillResponse.Builder()
                var specIndex = 0
                var addedAnyDataset = false

                fun nextInlineSpec(): InlinePresentationSpec? {
                    if (inlineSpecs.isEmpty() || specIndex >= maxInlineSuggestions) return null
                    val spec = if (specIndex < inlineSpecs.size) inlineSpecs[specIndex] else inlineSpecs.last()
                    specIndex++
                    return spec
                }

                val useApi29Slots = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                val sessionToken = if (useApi29Slots) AutofillSlotProvider.newSessionToken() else 0
                val slotCount = if (useApi29Slots) AutofillSlotProvider.MAX_SLOTS_API29 else 1

                /**
                 * Adds one authenticated Dataset per target [AutofillId] (sharing the category's
                 * single [InlinePresentationSpec]).
                 *
                 * Android can reuse one response across focus changes. Separate datasets let
                 * both the menu and the keyboard pass the selected field's ID to the activity.
                 */
                fun addPerFieldSlotDatasets(
                    category: String,
                    title: String,
                    subtitle: String,
                    fieldIds: List<AutofillId>,
                    filterPattern: Pattern?,
                    intentBuilder: (AutofillId) -> Intent
                ) {
                    val inlineSpec = nextInlineSpec()
                    for (fieldId in fieldIds) {
                        for (slotIndex in 0 until slotCount) {
                            val reqCode = requestCodeGenerator.incrementAndGet()
                            val pendingIntent = PendingIntentBalHelper.getActivityAllowingBal(
                                context = this@PassAutofillService,
                                requestCode = reqCode,
                                intent = intentBuilder(fieldId),
                                flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                            )
                            val slotUri = if (useApi29Slots) {
                                AutofillSlotProvider.buildSlotUri(
                                    packageName = packageName,
                                    sessionToken = sessionToken,
                                    category = category,
                                    slotIndex = slotIndex
                                )
                            } else {
                                null
                            }
                            val dataset = AutofillDatasetFactory.buildAuthenticatedTriggerDataset(
                                context = this@PassAutofillService,
                                title = title,
                                subtitle = subtitle,
                                targetIds = listOf(fieldId),
                                filterPattern = filterPattern,
                                pendingIntent = pendingIntent,
                                inlineSpec = if (slotIndex == 0) inlineSpec else null,
                                reqCode = reqCode,
                                slotUri = slotUri
                            )
                            responseBuilder.addDataset(dataset)
                            addedAnyDataset = true
                        }
                    }
                }

                // 1. Most recently updated matched credential (per-field Dataset for full-form fill).
                // When a password field exists, all credential slots are mapped explicitly, so only
                // forward `activeFieldId` when it is itself a known credential slot (never an unrelated companion).
                val knownCredentialIds = buildSet {
                    parsed.usernameId?.let { add(it) }
                    parsed.secondaryUsernameId?.let { add(it) }
                    parsed.passwordId?.let { add(it) }
                    addAll(parsed.allPasswordIds)
                }
                for (cred in matchedCredentials.take(1)) {
                    val chipTitle = if (cred.username.isNotBlank()) {
                        getString(R.string.autofill_chip_fill_user, cred.username)
                    } else {
                        getString(R.string.autofill_chip_fill_pass, cred.title)
                    }
                    addPerFieldSlotDatasets(
                        category = AutofillSlotProvider.CATEGORY_CREDENTIAL,
                        title = chipTitle,
                        subtitle = getString(R.string.autofill_chip_fill_subtitle, cred.title),
                        fieldIds = targetIds,
                        filterPattern = AutofillDatasetFactory.MATCH_ALL_PATTERN
                    ) { activeFieldId ->
                        val credentialFocusId = activeFieldId.takeIf {
                            parsed.passwordId == null || it in knownCredentialIds
                        }
                        AuthAndPickActivity.createIntent(
                            context = this@PassAutofillService,
                            credentialId = cred.id,
                            targetPackage = parsed.packageName,
                            targetWebDomain = parsed.webDomain,
                            usernameAutofillId = parsed.usernameId,
                            secondaryUsernameAutofillId = parsed.secondaryUsernameId,
                            isRichartLogin = parsed.isRichartLogin,
                            passwordAutofillId = parsed.passwordId,
                            allPasswordAutofillIds = ArrayList(parsed.generatorPasswordIds),
                            focusedAutofillId = credentialFocusId,
                            allEditableAutofillIds = ArrayList(targetIds),
                            slotSessionToken = sessionToken,
                            slotCategory = AutofillSlotProvider.CATEGORY_CREDENTIAL
                        )
                    }
                }

                // Some Richart WebView versions keep the Activity and WebView alive after
                // submission. Offer an explicit save action even if Android never commits.
                if (parsed.isRichartLogin && matchedCredentials.isEmpty() && !hasSignatureBlocked) {
                    addPerFieldSlotDatasets(
                        category = AutofillSlotProvider.CATEGORY_RICHART_SAVE,
                        title = getString(R.string.richart_add_login),
                        subtitle = getString(R.string.richart_add_login_hint),
                        fieldIds = targetIds,
                        filterPattern = AutofillDatasetFactory.MATCH_ALL_PATTERN
                    ) { fieldId ->
                        GenerateAndSaveActivity.createIntent(
                            context = this@PassAutofillService,
                            targetPackage = parsed.packageName,
                            targetWebDomain = parsed.webDomain,
                            focusedAutofillId = fieldId,
                            isAutofillSave = true,
                            isRichartEntry = true
                        )
                    }
                }

                // 2. Vault picker chip when multiple accounts match, when a matched account carries
                //    encrypted extra fields (e.g. Bank User ID / Wallet PIN for single-field fill),
                //    when no direct match exists yet in a non-empty vault, or on signature mismatch.
                val hasExtraFieldsMatch = matchedCredentials.any { it.hasExtraFields }
                val showVaultPicker = matchedCredentials.size > 1 ||
                    hasExtraFieldsMatch ||
                    hasSignatureBlocked ||
                    (matchedCredentials.isEmpty() && totalVaultCount > 0)
                if (showVaultPicker) {
                    val pickerSubtitle = when {
                        matchedCredentials.size > 1 ->
                            getString(R.string.autofill_chip_pick_subtitle, matchedCredentials.size)
                        hasExtraFieldsMatch ->
                            getString(R.string.autofill_chip_pick_extra_fields_subtitle)
                        matchedCredentials.isEmpty() && totalVaultCount > 0 && !hasSignatureBlocked ->
                            getString(R.string.autofill_chip_pick_subtitle, totalVaultCount)
                        else -> getString(R.string.picker_sheet_title)
                    }
                    addPerFieldSlotDatasets(
                        category = AutofillSlotProvider.CATEGORY_PICKER,
                        title = getString(R.string.autofill_chip_pick_vault),
                        subtitle = pickerSubtitle,
                        fieldIds = targetIds,
                        filterPattern = AutofillDatasetFactory.MATCH_ALL_PATTERN
                    ) { activeFieldId ->
                        AuthAndPickActivity.createIntent(
                            context = this@PassAutofillService,
                            credentialId = 0L,
                            targetPackage = parsed.packageName,
                            targetWebDomain = parsed.webDomain,
                            usernameAutofillId = parsed.usernameId,
                            secondaryUsernameAutofillId = parsed.secondaryUsernameId,
                            isRichartLogin = parsed.isRichartLogin,
                            passwordAutofillId = parsed.passwordId,
                            allPasswordAutofillIds = ArrayList(parsed.generatorPasswordIds),
                            focusedAutofillId = activeFieldId,
                            allEditableAutofillIds = ArrayList(targetIds),
                            slotSessionToken = sessionToken,
                            slotCategory = AutofillSlotProvider.CATEGORY_PICKER
                        )
                    }
                }

                // 3. Password generator chip when a password field exists (or manual request).
                //    Generated passwords go ONLY to new/confirm password boxes, never to the old/current
                //    password box of a change-password form (even if the chip is tapped from there).
                if ((parsed.hasPasswordField && !parsed.requiresSavedMatch) || isManualRequest) {
                    val oldPasswordIds = parsed.allPasswordIds.toSet() - parsed.generatorPasswordIds.toSet()
                    val genTargetIds = if (matchedCredentials.isEmpty()) {
                        targetIds
                    } else {
                        parsed.generatorPasswordIds.ifEmpty {
                            targetIds.filter { it != parsed.usernameId && it != parsed.secondaryUsernameId }
                                .ifEmpty { targetIds }
                        }
                    }
                    val genFilterPattern = if (matchedCredentials.isEmpty()) {
                        AutofillDatasetFactory.MATCH_ALL_PATTERN
                    } else {
                        null
                    }
                    addPerFieldSlotDatasets(
                        category = AutofillSlotProvider.CATEGORY_GENERATOR,
                        title = getString(R.string.autofill_chip_generate_new),
                        subtitle = getString(R.string.autofill_chip_generate_subtitle),
                        fieldIds = genTargetIds,
                        filterPattern = genFilterPattern
                    ) { activeFieldId ->
                        GenerateAndSaveActivity.createIntent(
                            context = this@PassAutofillService,
                            targetPackage = parsed.packageName,
                            targetWebDomain = parsed.webDomain,
                            initialUsername = parsed.usernameText,
                            usernameAutofillId = parsed.usernameId,
                            passwordAutofillId = parsed.generatorPasswordIds.firstOrNull() ?: activeFieldId,
                            allPasswordAutofillIds = ArrayList(parsed.generatorPasswordIds),
                            focusedAutofillId = activeFieldId.takeUnless { it in oldPasswordIds },
                            slotSessionToken = sessionToken,
                            slotCategory = AutofillSlotProvider.CATEGORY_GENERATOR
                        )
                    }
                }

                // Filling and saving intentionally have different confidence thresholds.
                // A nearby "forgot password" label or visible-password keyboard alone cannot save.
                // A WebView (such as Richart) may expose only one virtual field per request;
                // recover earlier IDs strictly for SaveInfo (never as targets in a fill dataset),
                // including when the user edits an identifier field after focusing the password box.
                var effectiveSavePwdId = parsed.savePasswordId
                var effectiveTriggerId = parsed.saveTriggerId
                var effectiveUsernameId = parsed.usernameId
                var secondaryId = parsed.secondaryUsernameId
                if (fillContexts.size > 1 && (
                        effectiveUsernameId == null ||
                            (parsed.isRichartLogin && (secondaryId == null || effectiveSavePwdId == null))
                        )
                ) {
                    for (ctx in fillContexts.dropLast(1).asReversed()) {
                        val structure = ctx.structure ?: continue
                        val previous = AssistStructureParser.parse(structure, packageName)
                        if (previous.packageName != parsed.packageName ||
                            !previous.webDomain.equals(parsed.webDomain, ignoreCase = true) ||
                            previous.isRichartLogin != parsed.isRichartLogin
                        ) {
                            break
                        }
                        if (parsed.isRichartLogin) {
                            if (effectiveSavePwdId == null && previous.savePasswordId != null) {
                                effectiveSavePwdId = previous.savePasswordId
                            }
                            if (effectiveTriggerId == null && previous.saveTriggerId != null) {
                                effectiveTriggerId = previous.saveTriggerId
                            }
                            if (effectiveUsernameId == null) effectiveUsernameId = previous.usernameId
                            if (secondaryId == null) secondaryId = previous.secondaryUsernameId
                            if (effectiveSavePwdId != null && effectiveUsernameId != null && secondaryId != null) {
                                break
                            }
                        } else {
                            if (previous.hasPasswordField) break
                            if (!previous.canDelaySaveUsername) continue
                            if (effectiveUsernameId == null) effectiveUsernameId = previous.usernameId
                            if (effectiveUsernameId != null) break
                        }
                    }
                }

                val pwdId = effectiveSavePwdId
                if (pwdId != null) {
                    val saveType = if (effectiveUsernameId != null || secondaryId != null) {
                        SaveInfo.SAVE_DATA_TYPE_USERNAME or SaveInfo.SAVE_DATA_TYPE_PASSWORD
                    } else {
                        SaveInfo.SAVE_DATA_TYPE_PASSWORD
                    }

                    val saveBuilder = SaveInfo.Builder(saveType, arrayOf(pwdId))
                        .setValidator(RegexValidator(pwdId, AutofillDatasetFactory.NON_BLANK_PATTERN))
                        .setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)

                    effectiveTriggerId?.let { saveBuilder.setTriggerId(it) }

                    val optionalIds = buildList {
                        val userId = effectiveUsernameId
                        if (userId != null && userId != pwdId) {
                            add(userId)
                        }
                        val secId = secondaryId
                        if (secId != null && secId != pwdId && !contains(secId)) {
                            add(secId)
                        }
                        for (extraPwdId in parsed.allPasswordIds) {
                            if (extraPwdId != pwdId && !contains(extraPwdId)) {
                                add(extraPwdId)
                            }
                        }
                        if (userId == null && !parsed.isRichartLogin) {
                            val pwdIndex = parsed.allEditableIds.indexOf(pwdId)
                            val fallbackCompanion = if (pwdIndex > 0) {
                                parsed.allEditableIds[pwdIndex - 1]
                            } else {
                                parsed.allEditableIds.firstOrNull { it != pwdId }
                            }
                            if (fallbackCompanion != null && !contains(fallbackCompanion)) {
                                add(fallbackCompanion)
                            }
                        }
                    }
                    if (optionalIds.isNotEmpty()) {
                        saveBuilder.setOptionalIds(optionalIds.toTypedArray())
                    }

                    responseBuilder.setSaveInfo(saveBuilder.build())
                } else if (parsed.canDelaySaveUsername && !parsed.hasPasswordField) {
                    // The second Richart step exposes only secondaryUsernameId.
                    val identifiers = listOfNotNull(parsed.usernameId, parsed.secondaryUsernameId).distinct()
                    if (identifiers.isNotEmpty()) {
                        val delaySave = SaveInfo.Builder(
                            SaveInfo.SAVE_DATA_TYPE_USERNAME,
                            identifiers.toTypedArray()
                        )
                            .setFlags(SaveInfo.FLAG_DELAY_SAVE)
                            .build()
                        responseBuilder.setSaveInfo(delaySave)
                    } else if (!addedAnyDataset) {
                        ensureActive()
                        respond(null)
                        return@launch
                    }
                } else if (!addedAnyDataset) {
                    ensureActive()
                    respond(null)
                    return@launch
                }

                ensureActive()
                respond(responseBuilder.build())
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                AppLog.w("PassAutofillService", "onFillRequest failed unexpectedly", e)
                if (!cancellationSignal.isCanceled) {
                    runCatching { respond(null) }
                }
            }
        }
        cancellationSignal.setOnCancelListener { fillJob.cancel() }
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        val contexts = request.fillContexts
        if (contexts.isEmpty()) {
            callback.onSuccess()
            return
        }

        // Parse from latest context backwards so 2-step sign-in flows preserve step 1's username,
        // while preferring unmasked account values if the target App masked the field with '*' on submit.
        var resolvedPackage = ""
        var resolvedDomain = ""
        var resolvedPassword = ""
        var resolvedSecondaryLabel = ""
        var anyNumericPasswordField = false
        val usernameCandidatesNewestFirst = ArrayList<String>()
        val secondaryUsernameCandidatesNewestFirst = ArrayList<String>()
        val rawCapturedFields = ArrayList<CapturedFormField>()

        for (ctx in contexts.asReversed()) {
            val structure = ctx.structure ?: continue
            val parsed = AssistStructureParser.parse(structure, packageName)
            if (resolvedPackage.isBlank() && parsed.packageName.isNotBlank()) {
                resolvedPackage = parsed.packageName
            }
            if (resolvedDomain.isBlank() && parsed.webDomain.isNotBlank()) {
                resolvedDomain = parsed.webDomain
            }
            if (parsed.packageName != resolvedPackage ||
                !parsed.webDomain.equals(resolvedDomain, ignoreCase = true)) continue
            if (parsed.savePasswordId == null && !parsed.canDelaySaveUsername && !parsed.isRichartLogin) continue
            if (resolvedPassword.isBlank() && parsed.savePasswordId != null && parsed.passwordText.isNotBlank()) {
                resolvedPassword = parsed.passwordText
                anyNumericPasswordField = parsed.isNumericPasswordFocus ||
                    parsed.capturedFields.any { it.isPasswordMask && it.isNumericPassword }
            }
            // Bank forms present the document first. Store the login account as the
            // username and the document as the encrypted User ID extra.
            if (parsed.hasBankIdentifiers) {
                if (parsed.secondaryUsernameText.isNotBlank()) {
                    usernameCandidatesNewestFirst.add(parsed.secondaryUsernameText)
                }
                if (parsed.usernameText.isNotBlank()) {
                    secondaryUsernameCandidatesNewestFirst.add(parsed.usernameText)
                    resolvedSecondaryLabel = getString(R.string.tag_user_id)
                }
            } else if (parsed.usernameText.isNotBlank()) {
                usernameCandidatesNewestFirst.add(parsed.usernameText)
            }
            if (!parsed.hasBankIdentifiers && parsed.secondaryUsernameText.isNotBlank()) {
                secondaryUsernameCandidatesNewestFirst.add(parsed.secondaryUsernameText)
                if (resolvedSecondaryLabel.isBlank() && parsed.secondaryUsernameLabel.isNotBlank()) {
                    resolvedSecondaryLabel = parsed.secondaryUsernameLabel
                }
            }
            for (field in parsed.capturedFields) {
                rawCapturedFields.add(field)
            }
        }

        if (resolvedPassword.isBlank()) {
            callback.onSuccess()
            return
        }

        val cachedUnmaskedInputs = InMemorySecretRelay.getRecentUnmaskedInputs(
            packageName = resolvedPackage,
            webDomain = resolvedDomain
        )
        val resolvedUsername = MaskedIdentifierHelper.resolveBestUsername(
            candidatesNewestFirst = usernameCandidatesNewestFirst,
            cachedUnmasked = cachedUnmaskedInputs
        )
        val resolvedSecondaryUsername = MaskedIdentifierHelper.resolveBestUsername(
            candidatesNewestFirst = secondaryUsernameCandidatesNewestFirst,
            cachedUnmasked = cachedUnmaskedInputs.filter { !it.equals(resolvedUsername, ignoreCase = true) }
        )

        // Deduplicate captured non-password fields, upgrading any masked field value when an unmasked
        // match exists in an earlier FillContext or in the recent RAM cache.
        val mergedCapturedFields = ArrayList<CapturedFormField>()
        val unmaskedPool = (rawCapturedFields.filter { !it.isPasswordMask }.map { it.value } + cachedUnmaskedInputs)
            .filter { !MaskedIdentifierHelper.isMaskedIdentifier(it) }
            .distinct()

        for (field in rawCapturedFields) {
            if (field.isPasswordMask) continue
            val upgradedValue = if (MaskedIdentifierHelper.isMaskedIdentifier(field.value)) {
                unmaskedPool.firstOrNull { MaskedIdentifierHelper.matchesUnmasked(field.value, it) }
                    ?: field.value
            } else {
                field.value
            }
            if (mergedCapturedFields.none { it.value.equals(upgradedValue, ignoreCase = true) }) {
                mergedCapturedFields.add(field.copy(value = upgradedValue))
            }
        }

        val isPinLike = resolvedUsername.isBlank() &&
            resolvedSecondaryUsername.isBlank() &&
            MaskedIdentifierHelper.isPinLikeSecret(resolvedPassword, anyNumericPasswordField)

        // Relay captured password and extra form fields strictly in process memory (never in a PendingIntent extra).
        val saveToken = InMemorySecretRelay.putPendingSavePayload(
            InMemorySecretRelay.PendingSavePayload(
                password = resolvedPassword,
                secondaryUsername = resolvedSecondaryUsername,
                secondaryLabel = resolvedSecondaryLabel,
                isPinLike = isPinLike,
                capturedFields = mergedCapturedFields
            )
        )
        val saveIntent = GenerateAndSaveActivity.createIntent(
            context = this,
            targetPackage = resolvedPackage,
            targetWebDomain = resolvedDomain,
            initialUsername = resolvedUsername,
            saveSecretToken = saveToken,
            isAutofillSave = true
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        val pendingIntent = PendingIntentBalHelper.getActivityAllowingBal(
            context = this,
            requestCode = requestCodeGenerator.incrementAndGet(),
            intent = saveIntent,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        callback.onSuccess(pendingIntent.intentSender)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}
