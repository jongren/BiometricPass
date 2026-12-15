package com.biometricpass.app.autofill

import android.text.InputType
import com.biometricpass.app.data.model.ExtraField
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginFormAnalyzerTest {

    /** Hand-built form node. A plain class (identity equality), like real ViewNode adapters. */
    private class Node(
        override val className: String = "android.widget.EditText",
        override val idEntry: String = "",
        override val hint: String = "",
        override val contentDescription: String = "",
        override val autofillHints: List<String> = emptyList(),
        override val inputType: Int = InputType.TYPE_CLASS_TEXT,
        override val htmlTag: String = "",
        override val htmlAttributes: List<Pair<String, String>> = emptyList(),
        override val webDomain: String = "",
        override val isFocused: Boolean = false,
        override val text: String = "",
        override val autofillText: String = "",
        override val excludesDescendantsFromAutofill: Boolean = false,
        override val isVisible: Boolean = true,
        override val idPackage: String = "",
        override val hasAutofillId: Boolean = true,
        override val isTextAutofillType: Boolean = true,
        override val children: List<FormNode> = emptyList()
    ) : FormNode {
        override val hasHtmlInfo: Boolean get() = htmlTag.isNotBlank()
        override val isFocusable: Boolean get() = hasAutofillId
    }

    private fun container(
        vararg children: FormNode,
        className: String = "android.widget.LinearLayout",
        webDomain: String = "",
        excludes: Boolean = false
    ) = Node(
        className = className,
        inputType = 0,
        webDomain = webDomain,
        excludesDescendantsFromAutofill = excludes,
        hasAutofillId = false,
        isTextAutofillType = false,
        children = children.toList()
    )

    private fun label(text: String) = Node(
        className = "android.widget.TextView",
        inputType = 0,
        text = text,
        hasAutofillId = false,
        isTextAutofillType = false
    )

    private val textPassword = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    private val textEmail = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS

    @Test
    fun `Richart masked inputs use only the currently exposed WebView IDs in either storage order`() {
        val keys = listOf("governmentid", "username", "mima")
        val expected = keys.zip(listOf("test-id", "test-user", "test-password")).toMap()
        for (shown in listOf(keys.take(1), keys.drop(1).take(1), keys.takeLast(1), keys.drop(1), keys.reversed())) {
            val nodes = shown.associateWith { key ->
                Node(htmlTag = "input", inputType = 0, isFocused = key == shown.first(),
                    htmlAttributes = listOf("id" to "normalsignin$key", "type" to "password"))
            }
            val root = container(*nodes.values.toTypedArray(), className = "android.webkit.WebView")
            val form = analyze(root, pkg = "tw.com.taishinbank.richart")
            assertTrue(form.isRichartLogin)
            assertFalse(analyze(root).isRichartLogin)
            assertSame(nodes["mima"], form.savePasswordNode)
            fun fill(account: String, extra: ExtraField) = AutofillDatasetFactory.mapCredentialFillValues(
                usernameId = form.usernameNode, secondaryUsernameId = form.secondaryUsernameNode,
                passwordId = form.passwordNode, focusedId = form.focusedNode, editableIds = form.editableNodes,
                username = account, password = "test-password", extraFields = listOf(extra),
                isRichartLogin = form.isRichartLogin
            )
            val mapped = nodes.entries.associate { (key, node) -> node to expected.getValue(key) }
            assertEquals(mapped, fill("test-user", ExtraField("User ID", "test-id")))
            assertEquals(mapped, fill("test-id", ExtraField("使用者代號", "test-user")))
            assertEquals(mapped, fill("test-user", ExtraField("身分證字號", "test-id")))
            if (shown == listOf("governmentid")) {
                assertNull(fill("test-user", ExtraField("PIN", "1234"))[form.usernameNode])
            }
            if (shown == listOf("username")) {
                assertEquals(mapped, fill("test-user", ExtraField("PIN", "1234")))
            }
        }
    }

    @Test
    fun `Richart retains each identifier without a vault match and requests save only at password`() {
        fun step(id: String, pkg: String = "tw.com.taishinbank.richart") = analyze(
            container(Node(htmlTag = "input", inputType = 0, isFocused = true,
                htmlAttributes = listOf("id" to id)), className = "android.webkit.WebView"), pkg)
        val document = step("normalsigningovernmentid")
        val account = step("normalsigninusername")
        val password = step("normalsigninmima")
        assertTrue(document.usernameNode != null)
        assertTrue(account.secondaryUsernameNode != null)
        for (field in listOf(document, account)) {
            assertFalse(field.requiresSavedMatch)
            assertTrue(field.canDelaySaveUsername)
            assertNull(field.savePasswordNode)
        }
        assertFalse(password.canDelaySaveUsername)
        assertFalse(password.requiresSavedMatch)
        assertSame(password.editableNodes.single(), password.savePasswordNode)
        assertNull(step("normalsigninmima", "com.example.app").savePasswordNode)
        assertNull(step("normalsigninmimahelper").savePasswordNode)
    }

    @Test
    fun `Richart uses only a unique visible submit control alongside its password`() {
        val button = Node(htmlTag = "button", htmlAttributes = listOf("id" to "loginbutton"))
        val submit = Node(htmlTag = "input", htmlAttributes = listOf("type" to "submit", "id" to "loginbutton"))
        val pass = Node(htmlTag = "input", inputType = 0, htmlAttributes = listOf("id" to "normalsigninmima"))
        val user = Node(htmlTag = "input", inputType = 0, htmlAttributes = listOf("id" to "normalsigninusername"))
        fun trigger(vararg fields: FormNode) =
            analyze(container(*fields), pkg = "tw.com.taishinbank.richart").saveTriggerNode
        assertSame(button, trigger(pass, container(button)))
        assertSame(submit, trigger(pass, submit))
        assertNull(trigger(pass, button, submit))
        assertNull(trigger(user, button))
        assertNull(trigger(pass, container(button, excludes = true)))
        assertNull(analyze(container(pass, button)).saveTriggerNode)
    }

    private fun analyze(root: FormNode, pkg: String = "com.example.app", manual: Boolean = false) =
        LoginFormAnalyzer.analyze(listOf(root), pkg, "com.biometricpass.app", manual)

    @Test
    fun `native login form detects username and password`() {
        val user = Node(idEntry = "login_email", inputType = textEmail, autofillText = "alice@example.com")
        val pass = Node(idEntry = "login_pwd", inputType = textPassword, autofillText = "s3cret!")
        val result = analyze(container(user, pass))

        assertEquals("com.example.app", result.packageName)
        assertSame(user, result.usernameNode)
        assertSame(pass, result.passwordNode)
        assertEquals("alice@example.com", result.usernameText)
        assertEquals("s3cret!", result.passwordText)
    }

    @Test
    fun `browser address bar is ignored while web login fields are detected`() {
        val omnibox = Node(idEntry = "url_bar", hint = "Search or type URL")
        val webUser = Node(htmlTag = "input", htmlAttributes = listOf("type" to "email", "name" to "identifier"))
        val webPass = Node(htmlTag = "input", htmlAttributes = listOf("type" to "password", "name" to "passwd"))
        val webRoot = container(webUser, webPass, className = "android.webkit.WebView", webDomain = "accounts.google.com")
        val result = analyze(container(omnibox, webRoot), pkg = "com.android.chrome")

        assertEquals("accounts.google.com", result.webDomain)
        assertSame(webUser, result.usernameNode)
        assertSame(webPass, result.passwordNode)
        assertTrue(omnibox !in result.editableNodes)
    }

    @Test
    fun `multiline chat input is never treated as a credential field`() {
        val chat = Node(
            idEntry = "chathistory_message_edit",
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        )
        val result = analyze(container(chat), pkg = "jp.naver.line.android")

        assertNull(result.usernameNode)
        assertNull(result.passwordNode)
        assertTrue(result.editableNodes.isEmpty())
    }

    @Test
    fun `search box is excluded`() {
        val search = Node(idEntry = "search_src_text", hint = "Search")
        val result = analyze(container(search))
        assertTrue(result.editableNodes.isEmpty())
    }

    @Test
    fun `chinese label inherited from a single-input container marks the password field`() {
        val accountRow = container(label("帳號"), Node(idEntry = "et_1"))
        val passwordRow = container(label("密碼"), Node(idEntry = "et_2"))
        val result = analyze(container(accountRow, passwordRow))

        assertSame(passwordRow.children[1], result.passwordNode)
        assertSame(accountRow.children[1], result.usernameNode)
    }

    @Test
    fun `unlabeled field right before a masked password becomes the companion username`() {
        val first = Node(idEntry = "et_1")
        val pass = Node(idEntry = "et_2", inputType = textPassword)
        val result = analyze(container(first, pass))

        assertSame(pass, result.passwordNode)
        assertSame(first, result.usernameNode)
    }

    @Test
    fun `standalone visible-password field is not promoted without a preceding username`() {
        val visible = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        val alone = analyze(container(Node(idEntry = "promo_code", inputType = visible)))
        assertNull(alone.passwordNode)

        val user = Node(idEntry = "username")
        val pwd = Node(idEntry = "field2", inputType = visible)
        val withUser = analyze(container(user, pwd))
        assertSame(pwd, withUser.passwordNode)
    }

    @Test
    fun `one-time-code web input is excluded`() {
        val otp = Node(htmlTag = "input", htmlAttributes = listOf("autocomplete" to "one-time-code"))
        val result = analyze(container(otp, className = "android.webkit.WebView", webDomain = "bank.example"))
        assertTrue(result.editableNodes.isEmpty())
    }

    @Test
    fun `excluded subtrees are skipped unless the user requested autofill manually`() {
        val pass = Node(idEntry = "pwd", inputType = textPassword)
        val root = container(container(pass, excludes = true))

        assertNull(analyze(root).passwordNode)
        assertSame(pass, analyze(root, manual = true).passwordNode)
    }

    @Test
    fun `autofill hints take priority over keyword heuristics`() {
        val user = Node(idEntry = "field_password_like", autofillHints = listOf("emailAddress"))
        val pass = Node(idEntry = "field_b", autofillHints = listOf("password"))
        val result = analyze(container(user, pass))

        assertSame(user, result.usernameNode)
        assertSame(pass, result.passwordNode)
    }

    @Test
    fun `taishin bank 3-field form with masked ID and masked User ID maps all 3 fields accurately`() {
        // Flat ConstraintLayout with sibling TextViews and all 3 EditTexts masked with textPassword,
        // even when cursor focus is currently on the middle User ID ("使用者代號") box!
        val natIdInput = Node(idEntry = "et_a", inputType = textPassword, autofillText = "A123456789")
        val userCodeInput = Node(
            idEntry = "et_b",
            inputType = textPassword,
            isFocused = true,
            autofillText = "jongren88"
        )
        val pwdInput = Node(idEntry = "et_c", inputType = textPassword, autofillText = "TaishinPass!9")

        val flatLayout = container(
            label("身分證字號"),
            natIdInput,
            label("使用者代號"),
            userCodeInput,
            label("使用者密碼"),
            pwdInput,
            className = "androidx.constraintlayout.widget.ConstraintLayout"
        )

        val result = analyze(flatLayout, pkg = "tw.com.taishinbank.mobile")
        assertSame(natIdInput, result.usernameNode)
        assertSame(userCodeInput, result.secondaryUsernameNode)
        assertSame(pwdInput, result.passwordNode)
        assertEquals("A123456789", result.usernameText)
        assertEquals("jongren88", result.secondaryUsernameText)
        assertEquals("TaishinPass!9", result.passwordText)
        assertEquals(
            listOf("A123456789", "jongren88"),
            result.capturedFields.filter { !it.isPasswordMask }.map { it.value }
        )
    }

    @Test
    fun `unlabeled 3-field all-masked bank login never confuses middle User ID box with password`() {
        val box1 = Node(idEntry = "f1", inputType = textPassword, autofillText = "A123456789")
        val box2 = Node(idEntry = "f2", inputType = textPassword, isFocused = true, autofillText = "my_code")
        val box3 = Node(idEntry = "f3", inputType = textPassword, autofillText = "real_secret")

        val result = analyze(container(box1, box2, box3), pkg = "com.bank.app")
        assertSame(box1, result.usernameNode)
        assertSame(box2, result.secondaryUsernameNode)
        assertSame(box3, result.passwordNode)
    }

    @Test
    fun `bank form where password uses non-autofillable custom keypad never mistakes masked User ID for password`() {
        val natIdInput = Node(hint = "請輸入身分證字號", inputType = textPassword)
        val userCodeInput = Node(hint = "請輸入使用者代號", inputType = textPassword, isFocused = true)

        val result = analyze(container(natIdInput, userCodeInput), pkg = "tw.com.taishinbank.mobile")
        assertNull("Masked User ID must NEVER be classified as passwordNode", result.passwordNode)
        assertSame(natIdInput, result.usernameNode)
        assertSame(userCodeInput, result.secondaryUsernameNode)
    }

    @Test
    fun `sign-up form with confirm password keeps both password fields and no secondary username`() {
        val user = Node(hint = "帳號")
        val pwd1 = Node(hint = "設定密碼", inputType = textPassword, autofillText = "SamePass!1")
        val pwd2 = Node(hint = "確認密碼", inputType = textPassword, autofillText = "SamePass!1")

        val result = analyze(container(user, pwd1, pwd2))
        assertSame(user, result.usernameNode)
        assertNull(result.secondaryUsernameNode)
        assertSame(pwd1, result.passwordNode)
        assertEquals(listOf(pwd1, pwd2), result.passwordNodes)
    }

    @Test
    fun `unlabeled email sign-up form with two password boxes keeps both password fields`() {
        // Common registration layout: [Email input, Password input, Repeat Password input]
        // without explicit "確認密碼" hint on the second box.
        val email = Node(idEntry = "reg_email", inputType = textEmail, autofillText = "newuser@example.com")
        val pwd1 = Node(idEntry = "box_1", inputType = textPassword)
        val pwd2 = Node(idEntry = "box_2", inputType = textPassword)

        val result = analyze(container(email, pwd1, pwd2))
        assertSame(email, result.usernameNode)
        assertNull("Email sign-up must not treat first password box as Bank User ID", result.secondaryUsernameNode)
        assertSame(pwd1, result.passwordNode)
        assertEquals(listOf(pwd1, pwd2), result.passwordNodes)
    }

    @Test
    fun `stock code and promo code inputs are never mistaken for login User ID`() {
        val stockBox = Node(hint = "請輸入股票代號", idEntry = "input_code")
        val promoBox = Node(hint = "輸入優惠代號 / 折扣碼", idEntry = "promo_field")

        val stockRes = analyze(container(stockBox), pkg = "com.trading.app")
        assertNull(stockRes.usernameNode)
        assertNull(stockRes.passwordNode)
        assertTrue(stockRes.editableNodes.isEmpty())

        val promoRes = analyze(container(promoBox), pkg = "com.shop.app")
        assertNull(promoRes.usernameNode)
        assertNull(promoRes.passwordNode)
        assertTrue(promoRes.editableNodes.isEmpty())
    }

    @Test
    fun `generic English resource id on masked password field stays passwordNode`() {
        val user = Node(idEntry = "login_account_input", autofillText = "alice")
        val pass = Node(idEntry = "login_secret_box", inputType = textPassword, autofillText = "MySecret!1")

        val result = analyze(container(user, pass))
        assertSame(user, result.usernameNode)
        assertSame(pass, result.passwordNode)
    }

    @Test
    fun `change-password form never targets old password box for generated password`() {
        val oldPwd = Node(hint = "目前密碼", inputType = textPassword)
        val newPwd = Node(hint = "新密碼", inputType = textPassword)
        val confirm = Node(hint = "確認新密碼", inputType = textPassword)

        val result = analyze(container(oldPwd, newPwd, confirm))
        assertEquals(listOf(oldPwd, newPwd, confirm), result.passwordNodes)
        assertEquals(listOf(newPwd, confirm), result.generatorPasswordNodes)

        // Plain login whose only password box is autocomplete="current-password" keeps it as generator target
        val webUser = Node(htmlTag = "input", htmlAttributes = listOf("type" to "email", "name" to "email"))
        val webPwd = Node(
            htmlTag = "input",
            htmlAttributes = listOf("type" to "password", "autocomplete" to "current-password")
        )
        val login = analyze(
            container(webUser, webPwd, className = "android.webkit.WebView", webDomain = "shop.example"),
            pkg = "com.android.chrome"
        )
        assertEquals(listOf(webPwd), login.generatorPasswordNodes)
    }

    @Test
    fun `long helper text label group still labels the bank User ID field`() {
        val userCodeCaption = container(
            label("使用者代號"),
            label("6至12位英文字母與數字組合，請勿使用生日"),
            label("忘記使用者代號請洽本行二十四小時客服"),
            label("（必填）")
        )
        val combinedLength = listOf(
            "使用者代號", "6至12位英文字母與數字組合，請勿使用生日", "忘記使用者代號請洽本行二十四小時客服", "（必填）"
        ).joinToString(" ").length
        assertTrue("Precondition: caption group must exceed the old 48-char cap", combinedLength > 48)

        val natId = Node(idEntry = "et_natid", inputType = textPassword)
        val userCode = Node(idEntry = "et_box_b", inputType = textPassword)
        val pwd = Node(idEntry = "et_pwd", inputType = textPassword)
        val flat = container(
            label("身分證字號"), natId,
            userCodeCaption, userCode,
            label("使用者密碼"), pwd,
            className = "androidx.constraintlayout.widget.ConstraintLayout"
        )

        val result = analyze(flat, pkg = "tw.com.taishinbank.mobile")
        assertSame(natId, result.usernameNode)
        assertSame(userCode, result.secondaryUsernameNode)
        assertSame(pwd, result.passwordNode)
        assertEquals("使用者代號", result.secondaryUsernameLabel)
    }

    @Test
    fun `single editable input inside container with more than 6 children is still detected`() {
        // Mirrors flattened React Native roots (e.g. Firstrade `action_bar_root` with 10+ children)
        // when manual autofill exposes only 1 `importantForAutofill=no` EditText among sibling labels.
        val pwd = Node(idEntry = "", inputType = textPassword, autofillHints = listOf("passwordAuto"))
        val flatRoot = container(
            label("登入"),
            label("歡迎回到第一證券"),
            label("帳號"),
            label("密碼"),
            pwd,
            label("記住帳號"),
            label("登入"),
            label("忘記密碼？"),
            label("還沒有帳戶？立即開戶"),
            label("安全提示與版權聲明"),
            className = "android.widget.LinearLayout"
        )

        val result = analyze(flatRoot, pkg = "com.firstrade.android", manual = true)
        assertSame(pwd, result.passwordNode)
        assertEquals(listOf(pwd), result.editableNodes)

        // Same 10-child root when only the username EditText is present (e.g. 2-step login or manual request)
        val user = Node(idEntry = "")
        val userOnlyRoot = container(
            label("登入"),
            label("歡迎回到第一證券"),
            label("使用者名稱"),
            user,
            label("記住帳號"),
            label("下一步"),
            label("忘記帳號？"),
            label("開立帳戶"),
            label("安全提示與版權聲明"),
            className = "android.widget.LinearLayout"
        )
        val userResult = analyze(userOnlyRoot, pkg = "com.firstrade.android", manual = true)
        assertSame(user, userResult.usernameNode)
        assertEquals(listOf(user), userResult.editableNodes)
    }

    @Test
    fun `nearby note or search label never excludes real password or explicit username input`() {
        val user = Node(hint = "請輸入帳號", idEntry = "et_1")
        val pwd = Node(idEntry = "et_2", inputType = textPassword)
        val userRow = container(label("備註：請勿使用空白"), user)
        val pwdRow = container(label("備註：忘記密碼請搜尋客服"), pwd)

        val result = analyze(container(userRow, pwdRow), pkg = "com.broker.app")
        assertSame(user, result.usernameNode)
        assertSame(pwd, result.passwordNode)
    }
    @Test
    fun `explicit native hints survive misleading resource names and multiline keyboard flags`() {
        val user = Node(idEntry = "search_account", autofillHints = listOf("username"),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        val pwd = Node(idEntry = "message_input", autofillHints = listOf("password"),
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        val result = analyze(container(user, pwd))
        assertSame(user, result.usernameNode)
        assertSame(pwd, result.passwordNode)
        assertSame(pwd, result.savePasswordNode)
    }

    @Test
    fun `web autocomplete tokens outrank misleading names and nearby search text`() {
        val user = Node(htmlTag = "input", htmlAttributes = listOf(
            "name" to "search_user", "autocomplete" to "section-signin username"))
        val pwd = Node(htmlTag = "input", htmlAttributes = listOf(
            "name" to "message", "autocomplete" to "section-signin current-password"))
        val result = analyze(container(label("搜尋"), user, pwd, webDomain = "shop.example"),
            pkg = "com.android.chrome")
        assertSame(user, result.usernameNode)
        assertSame(pwd, result.passwordNode)
        assertSame(pwd, result.savePasswordNode)
        assertTrue(result.canDelaySaveUsername)
    }

    @Test
    fun `html password type survives an inherited search caption`() {
        val pwd = Node(htmlTag = "input", htmlAttributes = listOf("type" to "password"))
        val result = analyze(container(label("搜尋"), pwd, webDomain = "shop.example"),
            pkg = "com.android.chrome")
        assertSame(pwd, result.passwordNode)
        assertSame(pwd, result.savePasswordNode)
    }

    @Test
    fun `html placeholder and aria label identify unmasked credentials`() {
        val user = Node(htmlTag = "input", htmlAttributes = listOf("placeholder" to "帳號"))
        val pwd = Node(htmlTag = "input", htmlAttributes = listOf("aria-label" to "密碼"))
        val result = analyze(container(user, pwd, webDomain = "shop.example"))
        assertSame(user, result.usernameNode)
        assertSame(pwd, result.passwordNode)
        assertSame(pwd, result.savePasswordNode)
    }

    @Test
    fun `native and tokenized web OTP fields never become passwords`() {
        val native = Node(inputType = textPassword, autofillHints = listOf("smsOTPCode"))
        val web = Node(htmlTag = "input", htmlAttributes = listOf(
            "type" to "password", "autocomplete" to "section-login one-time-code"))
        for (node in listOf(native, web)) {
            val result = analyze(container(node))
            assertTrue(result.editableNodes.isEmpty())
            assertNull(result.savePasswordNode)
        }
    }

    @Test
    fun `HTML chat search and coupon metadata is excluded even when a login label is nearby`() {
        for (name in listOf("message", "search", "coupon", "comment", "otp")) {
            val input = Node(htmlTag = "input", htmlAttributes = listOf("name" to name))
            val result = analyze(container(label("忘記密碼"), input, webDomain = "shop.example"))
            assertTrue(name, result.editableNodes.isEmpty())
            assertNull(result.savePasswordNode)
        }
    }

    @Test
    fun `a nearby forgot-password label permits filling but never authorizes saving`() {
        val field = Node(isFocused = true, autofillText = "ordinary text")
        val result = analyze(container(field, label("忘記密碼？")))
        assertSame(field, result.passwordNode)
        assertNull(result.savePasswordNode)
    }

    @Test
    fun `unlabelled revealed password supports matched filling without saving`() {
        val field = Node(inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, isFocused = true)
        val result = analyze(container(field))
        assertSame(field, result.passwordNode)
        assertTrue(result.requiresSavedMatch)
        assertNull(result.savePasswordNode)
    }

    @Test
    fun `visible-password keyboard after username alone is insufficient evidence for saving`() {
        val user = Node(autofillHints = listOf("username"))
        val field = Node(inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val result = analyze(container(user, field))
        assertSame(field, result.passwordNode)
        assertNull(result.savePasswordNode)
    }

    @Test
    fun `explicit username step can be retained but newsletter email cannot`() {
        val username = analyze(container(Node(autofillHints = listOf("username"))))
        val email = analyze(container(Node(inputType = textEmail)))
        assertTrue(username.canDelaySaveUsername)
        assertFalse(email.canDelaySaveUsername)
        assertNull(username.savePasswordNode)
        assertNull(email.savePasswordNode)
    }

    @Test
    fun `phone login hint is an identifier and never a masked password`() {
        val phone = Node(inputType = textPassword, autofillHints = listOf("phoneNumber"))
        val pwd = Node(inputType = textPassword)
        val result = analyze(container(phone, pwd))
        assertSame(phone, result.usernameNode)
        assertSame(pwd, result.passwordNode)
        assertSame(pwd, result.savePasswordNode)
    }

    @Test
    fun `browser toolbar is excluded even if annotated as username`() {
        val toolbar = Node(autofillHints = listOf("username"), idEntry = "url_bar")
        assertTrue(analyze(container(toolbar), pkg = "com.android.chrome").editableNodes.isEmpty())
    }

    @Test
    fun `autocomplete off does not suppress a real login`() {
        val user = Node(htmlTag = "input", htmlAttributes = listOf(
            "name" to "username", "autocomplete" to "off"))
        val pwd = Node(htmlTag = "input", htmlAttributes = listOf(
            "type" to "password", "autocomplete" to "off"))
        val result = analyze(container(user, pwd, webDomain = "shop.example"))
        assertSame(user, result.usernameNode)
        assertSame(pwd, result.savePasswordNode)
    }

    @Test
    fun `search textarea and payment semantics stay excluded despite password hints`() {
        val nodes = listOf(
            Node(htmlTag = "textarea", autofillHints = listOf("password")),
            Node(htmlTag = "input", autofillHints = listOf("password"),
                htmlAttributes = listOf("type" to "search")),
            Node(inputType = textPassword, autofillHints = listOf("creditCardSecurityCode"))
        )
        nodes.forEach { assertTrue(analyze(container(it)).editableNodes.isEmpty()) }
    }

}
