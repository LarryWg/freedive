package dev.freedive

import dev.freedive.ControlStep.*
import dev.freedive.ScrollDirection.*
import java.text.Normalizer

private val unsafe = Regex(
    """(?! )[\p{Cc}\p{Cf}\p{Cs}\p{Co}\p{Z}\u034F\u115F\u1160\u3164\uFFA0\uFFFE\uFFFF]"""
)
internal val controlLiteral = Regex(
    """"[^"]*"|“[^”]*”|«[^»]*»|「[^」]*」|『[^』]*』|„[^“]*“|‘[^’]*’|(?<![\p{L}\p{N}])'[^']*'"""
)
private val strayQuote = Regex("""["“”«»「」『』„]""")
private val slot = Regex("\u0001([0-9]+)\u0001")

private fun form(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

private val separator = form(
    """->|→|(?:, *| )(?:(?:and )?then|(?:y )?(?:luego|después)|(?:et )?puis|(?:und )?dann) +""" +
        """| +and +(?=read its row[?？]?$)|(?:[，、,] *)?(?:然后|接着|次に|それから)"""
)
private val polite = form(
    """^(?:please +|can you +|could you +|请 *(?=点击|点按|轻点|长按|指向|向|输入|在|查看|读取|显示|返回|回到|等))"""
)

private val actions = buildMap<String, ControlStep> {
    fun names(step: ControlStep, aliases: String) {
        for (alias in aliases.split('|')) put(alias, step)
    }

    names(Inspect, "inspect|inspect screen|inspect the screen|read screen|show labels|查看屏幕|读取屏幕|显示标签")
    names(Inspect, "what's on screen|what's on screen?|what's on my screen?|what is on the screen?|屏幕上有什么|屏幕上有什么？")
    names(Inspect, "leer pantalla|lire l’écran|bildschirm lesen|画面を読む")
    names(Back, "back|go back|返回|后退|atrás|retour|zurück|戻る")
    names(Home, "home|go home|回到主屏幕|回到桌面|主屏幕|inicio|accueil|startbildschirm|ホーム")
    names(Recents, "recents|recent apps|show recent apps|最近任务|最近应用|应用切换")
    names(Recents, "aplicaciones recientes|applications récentes|letzte apps|最近のアプリ")
    names(Scroll(UP), "scroll up|向上滚动|向上滑动|desplázate hacia arriba|défile vers le haut|scrolle nach oben|上にスクロール")
    names(Scroll(DOWN), "scroll down|向下滚动|向下滑动|desplázate hacia abajo|défile vers le bas|scrolle nach unten|下にスクロール")
    names(Scroll(LEFT), "scroll left|向左滚动|向左滑动|desplázate hacia la izquierda|défile vers la gauche|scrolle nach links|左にスクロール")
    names(Scroll(RIGHT), "scroll right|向右滚动|向右滑动|desplázate hacia la derecha|défile vers la droite|scrolle nach rechts|右にスクロール")
}

private val coordinates = form("""(?:(?:tap|click)(?: +at)? +|点击 *(?:坐标 *)?)([0-9]{1,5}) *[,，] *([0-9]{1,5})""")
private val tap = form(
    """(?:(?:(?:tap|click)(?: on)?|toca|pulsa|haz clic en|appuie sur|clique sur|tippe auf) +|(?:点击|点按|轻点) *)(.+)"""
)
private val drag = listOf(form("""drag +(.+?) +(?:to|onto) +(.+)"""), Regex("""把 *(.+?) *拖到 *(.+)"""))
private val dragSeparator = form("""\b(?:to|onto)\b|拖到""")
private val pinch = form("""(?:pinch|zoom) +(in|out) +on +(.+)""")
private val doubleTap = form("""double[ -]?tap +(.+)""")
private val typeHere = form("""(?:type +here +|在这里输入 *)(.+)""")
private val typeLiteral = form("""(?:type +|输入 *)(.+)""")
private val hold = form(
    """(?:(?:long[ -]press|press and hold|mantén pulsado|appuie longuement sur|drücke lange auf) +|长按 *)(.+)"""
)
private val point = form("""(?:(?:point to|señala|montre|zeige auf) +|指向 *)(.+)""")
private val selectionQuestions = listOf(
    form("""is +(.+?) +selected *[?？]?"""), Regex("""(.+?) *选中了吗 *[?？]?""")
)
private val rowForms = listOf(
    form("""(?:read (?:the )?row (?:for|with)|lee la fila de|lis la ligne de|lies die zeile für) +(.+)"""),
    Regex("""读取 *(.+?) *所在行"""), Regex("""(.+)の行を読んで""")
)
private val durationForms = listOf(
    form("""(?:how long is|what(?:['’]s| is) the (?:duration|length) of|¿?cuánto dura|""" +
        """combien de temps dure|wie lange dauert|wie lang ist) +(.+?) *[?？]?"""),
    form("""tell me how long +(.+?) +is *[?？]?"""),
    Regex("""(.+?) *(?:有多长|的?时长是多少) *[?？]?"""),
    Regex("""(.+?) *(?:の長さは|は何分(?:何秒)?(?:ですか)?) *[?？]?""")
)
private val searchForms = listOf(
    form("""(?:search this app for|search here for|cherche dans cette appli|suche in dieser app nach) +(.+)"""),
    form("""busca +(.+) +en esta app"""),
    Regex("""在(?:此|这个)应用(?:中)?搜索 *(.+)"""), Regex("""このアプリで *(.+?) *を検索(?:して)?""")
)
// A lookup is scoped to this app, not a web request or an invitation to choose a result.
private val lookup = form("""(?:please +)?look +up +(.+?) +(?:in +this +app|here)(?: +for +me)?[?？]?""")
private val readResult = form(
    """(?:read (?:its|the matching) row|read (?:the )?result|show me (?:its|the matching) row|""" +
        """读取所在行|读出这一行|lee su fila|lis sa ligne|lies die zeile|その行を読んで)[?？]?"""
)
private val waitFor = listOf(
    form("""attends +que +(.+) +apparaisse"""),
    form("""(?:wait +for|espera +a +que +aparezca|espera +a|espera|attends|warte +auf) +(.+)"""),
    Regex("""(?:等待|等到|等) *(.+?) *出现"""),
    Regex("""(?:等待|等到) *(.+)"""),
    Regex("""(.+?)(?:を|が表示されるまで)待(?:つ|って)""")
)
private val visibleTime = Regex("""[0-9]{1,2}:[0-5][0-9]""")
private val englishNumbers = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
private const val CHINESE_NUMBERS = "一二三四五六七八九十"
private const val CHINESE_NUMBER = "([0-9]+|[$CHINESE_NUMBERS])"
private val untilLabel = form("""(.+?)(?: +(?:until|hasta|bis|jusqu['’]à) +| *直到 *)(.+)""")
private val untilJapanese = Regex("""(.+)まで(上にスクロール|下にスクロール)""")
private val countedScroll = form(
    """(.+?)(?: +(?:(twice)|(one|two|three|four|five|six|[1-6])(?: times?)?)| *[×x] *([1-6])|""" +
        """ *([1-6一二两三四五六]) *(?:次|回))"""
)
private val numbered = form(
    """[#＃] *([0-9]+)|number +([0-9]+|${englishNumbers.joinToString("|")})""" +
        """|编号 *$CHINESE_NUMBER|$CHINESE_NUMBER *号|第 *$CHINESE_NUMBER *个"""
)

internal fun mentionsNumberedTarget(text: String) = numbered.containsMatchIn(controlLiteral.replace(text, " "))

private val japanese = Regex("""(.+)を(タップ(?:して)?|長押し(?:して)?|指して)""")
private const val WORDS = """(\S+(?: \S+)*)"""
private val entryFirst = listOf(
    form("""(?:type|enter) +$WORDS +(?:into|in) +$WORDS"""),
    form("""(?:escribe|introduce) +$WORDS +en +$WORDS"""),
    form("""(?:écris|saisis) +$WORDS +dans +$WORDS"""),
    form("""schreibe +$WORDS +in +$WORDS"""),
    Regex("""输入 *([^ 到]+(?: [^ 到]+)*) *到 *([^ 到]+(?: [^ 到]+)*)""")
)
private val fieldFirst = listOf(
    Regex("""在 *(\u0001[0-9]+\u0001)[里中] *输入 *(.+)"""),
    Regex("""在 *$WORDS *输入 *$WORDS"""),
    Regex("""([^に]+)に([^に]+)を入力(?:して)?""")
)

private val translatedStop by lazy {
    // Japanese and Thai can join a stop to neighboring words.
    val continuous = Regex("""[\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsThai}]""")
    val (joined, separate) = translatedStops.partition(continuous::containsMatchIn)
    fun choices(aliases: List<String>) = aliases.joinToString("|") { Regex.escape(it) }
    val word = """[\p{L}\p{M}\p{N}]"""
    Regex("""${choices(joined)}|(?<!$word)(?:${choices(separate)})(?!$word)""")
}

internal fun containsTranslatedStop(text: String): Boolean {
    // Lowercasing Turkish İ can leave a combining dot.
    val key = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase().replace("i\u0307", "i")
    return translatedStop.containsMatchIn(key)
}

// Use quotes for labels or text that could also be instructions.
private val spoken = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N}]*(?:[ ’'_-][\p{L}\p{N}][\p{L}\p{M}\p{N}]*)*""")
private val ambiguous = form(
    """\b(?:and|or|also|then|before|after|while|instead|except|without|but|not|no|don['’]?t|never|""" +
        """nevermind|forget|scratch|ignore|cancel|stop|actually|followed|tap|click|press|type|scroll|""" +
        """abort|wait|espera|attends|warte|plus|rather|well|later|unless|along|together|afterwards|versus|""" +
        """into|in|on|at|y|o|luego|después|nunca|toca|pulsa|escribe|en|et|ou|puis|pas|""" +
        """appuie|clique|écris|dans|und|oder|dann|nicht|kein|tippe|schreibe)\b""" +
        """|然后|接着|并|再|之后|之前|和|与|或|同时|顺便|忽略|不要|别|不|取消|算了|撤销|""" +
        """等待|等到|撤回|改主意|改成|换成|作废|勿|点击|点按|长按|输入|指向|坐标|次に|それから|しない|やめて|タップ|長押し|入力"""
)

internal fun controlSteps(
    text: String, inspection: ControlScreen? = null
): List<ControlStep>? {
    if (text.length !in 1..MAX_GOAL || unsafe.containsMatchIn(text)) return null
    when (val command = parseCommand(text)) {
        Command.Stop -> return listOf(Stop)
        is Command.Launch -> return when (val target = command.destination) {
            is Destination -> listOf(Open(target))
            is WebSearch -> listOf(Open(target)).takeIf { safeSearch(target.query) }
            is MapSearch -> listOf(Open(target)).takeIf { safeSearch(target.place) }
            is CalendarDay -> null
        }
        else -> Unit
    }
    return ControlRequest(inspection).parse(text.trim(' '))
}

private fun safeSearch(query: String) = controlLabel(query) == query && !containsTranslatedStop(query)

private class ControlRequest(
    private val inspection: ControlScreen?
) {
    private val values = mutableListOf<String>()

    fun parse(text: String): List<ControlStep>? {
        // Mask literals before splitting so their contents never become steps.
        val syntax = controlLiteral.replace(text) {
            values += it.value.drop(1).dropLast(1)
            "\u0001${values.lastIndex}\u0001"
        }
        if (syntax.isEmpty() || strayQuote.containsMatchIn(syntax)) return null
        val body = if (syntax.last() in ".!。！") syntax.dropLast(1) else syntax
        val parts = separator.split(body)
        if (parts.size !in 1..MAX_STEPS) return null
        if (parts.size == 1) lookup.matchEntire(body.replaceFirst(polite, ""))?.let {
            val argument = it.groupValues[1]
            if (argument.endsWith(" for me", ignoreCase = true)) return null // quote ambiguous titles
            val query = label(argument) ?: return null
            return listOf(Search(query), ReadRow(query)).takeIf { steps -> steps.validSequence(model = false) }
        }
        val steps = mutableListOf<ControlStep>()
        for (part in parts) {
            val command = part.trim(' ').replaceFirst(polite, "")
            val search = steps.singleOrNull() as? Search
            val step = if (search != null && readResult.matches(command)) ReadRow(search.text) else parseStep(command)
            if (step != null) {
                steps += step
            } else {
                val match = countedScroll.matchEntire(command) ?: return null
                val scroll = parseStep(match.groupValues[1]) as? Scroll ?: return null
                val number = match.groupValues.drop(2).first { it.isNotEmpty() }.lowercase()
                val count = when (number) {
                    "twice", "两" -> 2
                    else -> number.toIntOrNull() ?: maxOf(englishNumbers.indexOf(number),
                        CHINESE_NUMBERS.indexOf(number)) + 1
                }
                if (count !in 1..MAX_STEPS || steps.size + count > MAX_STEPS) return null
                repeat(count) { steps += scroll }
            }
        }
        return steps.takeIf { it.validSequence(model = false) }
    }

    private fun value(argument: String, limit: Int): String? {
        val index = slot.matchEntire(argument)?.groupValues?.get(1)?.toInt()
        val result = if (index != null) values[index] else {
            if (!spoken.matches(argument) || chineseStop.containsMatchIn(argument) ||
                ambiguous.containsMatchIn(argument) || containsTranslatedStop(argument)) return null
            argument
        }
        return result.takeIf { it.length <= limit && it.isNotBlank() }
    }

    private fun label(argument: String) = value(argument, MAX_LABEL)?.takeIf {
        it == it.trim() && !numbered.containsMatchIn(argument)
    }

    private fun select(argument: String, point: Boolean): ControlStep? {
        numbered.matchEntire(argument)?.let { match ->
            val word = match.groupValues.drop(1).first { it.isNotEmpty() }.lowercase()
            if (word.startsWith('0')) return null
            val number = word.toIntOrNull() ?: (maxOf(englishNumbers.indexOf(word), CHINESE_NUMBERS.indexOf(word)) + 1)
            if (number < 1) return null
            return Numbered(number, point, inspection)
        }
        val name = label(argument) ?: return null
        return if (point) Point(name) else Tap(name)
    }

    private fun type(field: String, entry: String): Type? {
        val target = label(field) ?: return null
        return Type(target, value(entry, MAX_ENTRY) ?: return null)
    }

    private fun parseStep(body: String): ControlStep? {
        actions[body.lowercase()]?.let { return it }
        coordinates.matchEntire(body)?.let {
            val (x, y) = it.destructured
            return TapAt(x.toInt(), y.toInt())
        }
        for (pattern in drag) {
            val (from, to) = pattern.matchEntire(body)?.destructured ?: continue
            if (dragSeparator.containsMatchIn(to)) return null
            val source = label(from) ?: return null
            val destination = label(to) ?: return null
            if (source.equals(destination, true)) return null
            return Drag(source, destination)
        }
        pinch.matchEntire(body)?.let {
            return Pinch(label(it.groupValues[2]) ?: return null, it.groupValues[1].equals("in", true))
        }
        doubleTap.matchEntire(body)?.let { return DoubleTap(label(it.groupValues[1]) ?: return null) }
        tap.matchEntire(body)?.let { return select(it.groupValues[1], point = false) }
        hold.matchEntire(body)?.let { return Tap(label(it.groupValues[1]) ?: return null, hold = true) }
        point.matchEntire(body)?.let { return select(it.groupValues[1], point = true) }
        untilLabel.matchEntire(body)?.let { match ->
            val (action, argument) = match.destructured
            val scroll = if (action.equals("scroll", true)) Scroll(DOWN) else actions[action.lowercase()] as? Scroll
            return ScrollUntil(scroll?.direction ?: return null, label(argument) ?: return null)
        }
        untilJapanese.matchEntire(body)?.let { match ->
            val (argument, action) = match.destructured
            val scroll = actions[action] as? Scroll ?: return null
            return ScrollUntil(scroll.direction, label(argument) ?: return null)
        }
        for (pattern in selectionQuestions) {
            val argument = pattern.matchEntire(body)?.groupValues?.get(1) ?: continue
            val item = label(argument)?.takeIf(::selectableLabel) ?: return null
            return ReadSelection(item)
        }
        for (pattern in rowForms) {
            val argument = pattern.matchEntire(body)?.groupValues?.get(1) ?: continue
            return ReadRow(label(argument) ?: return null)
        }
        for (pattern in durationForms) {
            val argument = pattern.matchEntire(body)?.groupValues?.get(1) ?: continue
            val title = label(argument) ?: return null
            if (controlLabel(title) != title || !title.any(Char::isLetter)) return null
            return ReadRow(title, durationOnly = true)
        }
        for (pattern in searchForms) {
            val argument = pattern.matchEntire(body)?.groupValues?.get(1) ?: continue
            return Search(value(argument, MAX_ENTRY) ?: return null)
        }
        for (pattern in waitFor) {
            val argument = pattern.matchEntire(body)?.groupValues?.get(1) ?: continue
            return WaitFor(argument.takeIf { visibleTime.matches(it) } ?: label(argument) ?: return null)
        }
        japanese.matchEntire(body)?.let {
            val target = label(it.groupValues[1]) ?: return null
            return when (it.groupValues[2]) {
                "指して" -> Point(target)
                else -> Tap(target, hold = it.groupValues[2].startsWith("長押し"))
            }
        }
        val entryHere = typeHere.matchEntire(body)?.groupValues?.get(1)
            ?: typeLiteral.matchEntire(body)?.groupValues?.get(1)?.takeIf(slot::matches)
        if (entryHere != null) return Type(null, value(entryHere, MAX_ENTRY) ?: return null)
        for (pattern in entryFirst) {
            val (entry, field) = pattern.matchEntire(body)?.destructured ?: continue
            return type(field, entry)
        }
        for (pattern in fieldFirst) {
            val (field, entry) = pattern.matchEntire(body)?.destructured ?: continue
            return type(field, entry)
        }
        return localizedScreenStep(body, slot, ::label, ::type)
    }
}
