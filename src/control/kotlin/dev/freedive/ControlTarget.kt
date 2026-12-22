package dev.freedive

import android.text.InputType
import android.text.Spanned

internal data class ControlNode(
    val path: String,
    val source: Int,
    val className: String?,
    val viewId: String?,
    val uniqueId: String?
)

internal data class ControlTarget(
    val label: String,
    val node: ControlNode,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val available: Boolean = true,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editor: Boolean = false,
    val editable: Boolean = false,
    val checked: Boolean? = null,
    val selected: Boolean = false,
    val scrollActions: Map<ScrollDirection, Int> = emptyMap(),
    val caption: ControlNode? = null,
    val draggable: Boolean = false,
    val editorFocused: Boolean = false,
    val clickAction: String? = null,
    val holdAction: String? = null
) {
    val scrollable: Boolean get() = scrollActions.isNotEmpty()
    val actionable: Boolean get() = clickable || longClickable || editable || scrollable || draggable
    val visibleName: Boolean get() = available && label.isNotBlank() && (!editor || editable)

    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
}

internal data class ControlScreen(
    val packageName: String,
    val windowId: Int,
    val targets: List<ControlTarget>,
    val visionSafe: Boolean = false,
    val editorSizes: List<Int> = emptyList(),
    val needsUser: Boolean = false,
    val searchField: SearchField? = null,
    val tabRows: List<List<ControlNode>> = emptyList()
) {
    val numberedTargets get() = targets.filter { it.visibleName }

    private fun named(label: String, fieldsOnly: Boolean = false): ControlTarget? {
        if (label.isBlank() || label.length > MAX_LABEL) return null
        val key = label.lowercase()
        return targets.singleOrNull {
            (!fieldsOnly || it.editor) && it.label.lowercase() == key
        }?.takeIf { it.visibleName }
    }

    private fun dragEnd(label: String) = named(label)?.takeIf {
        !it.editor && it.checked == null && it.caption == null && controlLabel(it.label) == it.label
    }

    private fun editor(label: String?) = if (label == null) {
        targets.singleOrNull { it.editor }?.takeIf { it.visibleName && controlLabel(it.label) == it.label }
    } else named(label, fieldsOnly = true)

    fun resolve(step: ControlStep): ControlTarget? = when (step) {
        is ControlStep.Numbered -> if (step.inspection !== this) null else {
            numberedTargets.getOrNull(step.number - 1)?.takeIf {
                (step.point || it.clickable) && controlLabel(it.label) == it.label
            }
        }
        is ControlStep.Point -> named(step.label)
        is ControlStep.Tap -> named(step.label)?.takeIf {
            if (step.hold) it.longClickable else it.clickable
        }
        is ControlStep.TapAt -> targets.singleOrNull {
            it.clickable && it.contains(step.x, step.y)
        }?.takeIf { it.available && it.label.isNotBlank() }
        is ControlStep.Drag -> dragEnd(step.source)?.takeIf { source ->
            source.draggable && dragEnd(step.destination)?.let { it.node != source.node } == true
        }
        is ControlStep.Type -> editor(step.label)?.takeIf {
            it.editable && step.text.length in 1..MAX_ENTRY && step.text.isNotBlank() &&
                !unsafeText.containsMatchIn(step.text)
        }
        is ControlStep.Scroll -> targets.singleOrNull {
            step.direction in it.scrollActions
        }?.takeIf { it.available }
        else -> null
    }
}

// A search box can shrink to make room for its clear button.
internal fun ControlTarget.matchesAfterEntry(fresh: ControlTarget): Boolean {
    if (node != fresh.node || !fresh.available || !fresh.editor || !editor) return false
    if (left == fresh.left && top == fresh.top && right == fresh.right && bottom == fresh.bottom) return true
    return editable && !fresh.editable && fresh.label == label && searchLabels.any(label::mentions) &&
        fresh.top == top && fresh.bottom == bottom && fresh.left >= left && fresh.right <= right &&
        (fresh.left == left || fresh.right == right) && fresh.right - fresh.left >= (right - left) / 2
}

private val protectedPackage = Regex(
    """(?:^|\.)(?:settings|systemui|permissioncontroller|packageinstaller|keyguard|""" +
        """credentialmanager|securitycenter|devicepolicy|setupwizard|installer)(?:\.|$)""",
    RegexOption.IGNORE_CASE
)

internal fun controlApp(pkg: String, own: String) =
    pkg.isNotBlank() && pkg != own && pkg != "android" && !protectedPackage.containsMatchIn(pkg)

// Contact details a person can save in Profile for forms. Everything else stays secret.
private const val PERSONAL_LABEL = """e[ _-]?mail|phone[ _]?number|(?:first|last|full|family|given)[ _-]?name|""" +
    """(?:street|postal|home)[ _-]?address"""
private val personalLabel = Regex(PERSONAL_LABEL, RegexOption.IGNORE_CASE)

private val protectedLabel = Regex(
    """password|passcode|passphrase|credential|(?:^|[^a-z])pin(?:_?(?:entry|input|field|code|view)|\b)|""" +
        """(?:^|[^a-z])otp|security[ _]?code|card[ _]?number|cvv|cvc|secret|token|user[ _]?name|$PERSONAL_LABEL|""" +
        """verifi(?:cation|er)[ _]?code|one[ _-]?time|credit[ _]?card|""" +
        """recovery|security[ _]?answer|seed[ _]?phrase|backup[ _]?code|private[ _]?key|""" +
        """(?:account|routing|passport)[ _-]?number|social[ _-]?security|date[ _-]?of[ _-]?birth|""" +
        """密码|口令|验证码|银行卡|身份证|密钥|暗証番号|パスワード|認証コード|비밀번호|인증 ?(?:번호|코드)|""" +
        """contraseña|mot de passe|passwort|(?<![\p{L}\p{M}\p{N}])(?:código de verificación|""" +
        """code de vérification|bestätigungscode|codice di verifica|senha|palavra-passe|código de verificação|""" +
        """parolă|cod de verificare|heslo|ověřovací kód|hasło|kod weryfikacyjny|salasana|vahvistuskoodi|""" +
        """lösenord|verifieringskod|şifre|parola|doğrulama kodu|пароль|код (?:подтверждения|проверки|підтвердження)|""" +
        """κωδικός (?:πρόσβασης|επαλήθευσης)|كلمة المرور|رمز التحقق|رمز عبور|کد ت[أا]یید|پاس ورڈ|تصدیقی کوڈ|""" +
        """סיסמה|קוד אימות|পাসওয়ার্ড|যাচাই(?:করণ)? কোড|पासवर्ड|सत्यापन कोड|संकेतशब्द|पडताळणी कोड|""" +
        """கடவுச்சொல்|சரிபார்ப்பு(?:க்)? குறியீடு|kontrasenya|code sa pag-verify|kata sandi|kode verifikasi|""" +
        """kata laluan|kod pengesahan|nenosiri|msimbo wa uthibitishaji|mật khẩu|mã xác minh|""" +
        """รหัสผ่าน|รหัสยืนยัน)(?![\p{L}\p{M}\p{N}])""",
    RegexOption.IGNORE_CASE
)

internal fun privateControl(name: String?) = !name.isNullOrEmpty() && protectedLabel.containsMatchIn(name)

internal fun secretControl(name: String?) =
    !name.isNullOrEmpty() && protectedLabel.containsMatchIn(personalLabel.replace(name, " "))

internal fun privateControl(name: String?, personal: Boolean) = if (personal) secretControl(name) else privateControl(name)

// A tab ID can end in the letters "email" inside a longer word.
internal fun ControlNode.canMaskNavigationId(): Boolean {
    val name = viewId?.substringAfterLast('/') ?: return false
    val marker = protectedLabel.find(name) ?: return false
    return marker.value == "email" && marker.range.last == name.lastIndex && marker.range.first > 0 &&
        name[marker.range.first - 1] in 'a'..'z' && navigationRole()
}

internal fun privateInput(type: Int): Boolean = secretInput(type) || personalInput(type)

internal fun privateInput(type: Int, personal: Boolean) = if (personal) secretInput(type) else privateInput(type)

internal fun secretInput(type: Int): Boolean = when (type and InputType.TYPE_MASK_CLASS) {
    InputType.TYPE_CLASS_NUMBER ->
        (type and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_NUMBER_VARIATION_PASSWORD
    InputType.TYPE_CLASS_TEXT -> when (type and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> true
        else -> false
    }
    else -> false
}

internal fun personalInput(type: Int): Boolean = when (type and InputType.TYPE_MASK_CLASS) {
    InputType.TYPE_CLASS_PHONE -> true
    InputType.TYPE_CLASS_TEXT -> when (type and InputType.TYPE_MASK_VARIATION) {
        InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
        InputType.TYPE_TEXT_VARIATION_PHONETIC -> true
        else -> false
    }
    else -> false
}

// TextView exposes its placeholder as text while the editor is empty.
internal fun emptyEditor(text: CharSequence?, hint: CharSequence?, showingHint: Boolean) =
    text.isNullOrEmpty() || showingHint && !hint.isNullOrEmpty() && text.contentEquals(hint)

private val unsafeText = Regex("""[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]""")
private val privateValue = Regex("""\p{N}(?:[ .()\-]*\p{N}){3}|@|://""")

// A personal label such as "Email" can only pass while Profile for forms is in use.
internal fun controlLabel(value: CharSequence?, personal: Boolean = false): String? {
    if (value == null || value.length !in 1..MAX_LABEL || value is Spanned && value.hasAmbiguousFormatting())
        return null
    val text = value.toString()
    if (unsafeText.containsMatchIn(text) || privateValue.containsMatchIn(text) || privateControl(text, personal)) return null
    return text.trim().takeIf { it.isNotEmpty() }
}

internal fun checkEditorLabels(
    hint: CharSequence?, description: CharSequence?, associated: CharSequence?, personal: Boolean = false
) {
    require(!privateControl(hint?.toString(), personal) && !privateControl(description?.toString(), personal) &&
        !privateControl(associated?.toString(), personal))
}

internal fun controlName(
    text: CharSequence?,
    hint: CharSequence?,
    description: CharSequence?,
    associated: CharSequence?,
    editor: Boolean = false,
    empty: Boolean = false,
    personal: Boolean = false
): String? {
    if (editor) checkEditorLabels(hint, description, associated, personal)
    // Keep static names for duplicate detection. An occupied field can echo its value in the description.
    val names = listOfNotNull(if (editor) null else text, hint, if (editor && !empty) null else description, associated)
        .filterNot { it.isBlank() }
    val primary = names.firstOrNull()?.let { controlLabel(it, personal) }
    if (names.size > 1) {
        require(primary != null && names.all { controlLabel(it, personal)?.lowercase() == primary.lowercase() })
    }
    return primary
}

internal fun controlCaption(children: List<ControlTarget>) = children.singleOrNull()?.takeIf {
    it.available && it.label.isNotBlank() && !it.actionable && !it.editor && it.checked == null
}
