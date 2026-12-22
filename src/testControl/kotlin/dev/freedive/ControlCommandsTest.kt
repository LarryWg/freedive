package dev.freedive

import dev.freedive.ControlStep.*
import dev.freedive.ScrollDirection.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ControlCommandsTest {
    private fun expect(text: String, vararg steps: ControlStep) =
        assertEquals(text, steps.toList(), controlSteps(text))

    private fun refuse(vararg requests: String) {
        for (request in requests) assertNull(request, controlSteps(request))
    }

    @Test fun nativeDragAndUnnamedEntryAreSingleLocalSteps() {
        expect("Drag Blue Reef to Weekend", Drag("Blue Reef", "Weekend"))
        expect("Drag “A to B” onto “Work and travel”", Drag("A to B", "Work and travel"))
        expect("把“晴天”拖到“周末”", Drag("晴天", "周末"))
        expect("Type “Sea Glass”", Type(null, "Sea Glass"))
        expect("在这里输入海浪", Type(null, "海浪"))
        expect("Type here Blue Reef", Type(null, "Blue Reef"))
        refuse("Drag A to a", "Drag A to B to C", "Drag A and C to B", "把雪拖到周末拖到夜晚",
            "Drag A to B then tap X", "Drag A to B stop", "Drag #1 to #2", "Type here",
            "Type here Sunset actually cancel", "在这里输入海浪 请停", "Tap Add then type “song”")
    }

    @Test fun zoomAndDoubleTapNameOneArea() {
        expect("Pinch in on “Harbor map”", Pinch("Harbor map", true))
        expect("Zoom out on Tide chart", Pinch("Tide chart", false))
        expect("please zoom in on 'Reef'.", Pinch("Reef", true))
        expect("Double tap “Tide pool photo”", DoubleTap("Tide pool photo"))
        expect("Double-tap Reef", DoubleTap("Reef"))
        refuse("Pinch in", "Pinch on Map", "Zoom sideways on Map", "Pinch in on Map then tap Close",
            "Zoom in on Map and Chart", "Double tap", "Double tap #2", "Double tap Photo then double tap Map",
            "Double tap Photo stop", "Zoom in on “Map” → Tap “Close”")
    }

    @Test fun explicitSequenceKeepsTheRequestedOrderAndCase() {
        val steps = arrayOf(Tap("Search"), Type("Song", "Weekend"), Tap("Find"))
        expect("""Tap "Search" then type "Weekend" into "Song" then tap "Find"""", *steps)
        expect("Please tap Search, then type Weekend into Song then click Find.", *steps)
        expect("tap Search → type Weekend into Song -> tap Find", *steps)
        expect("tap 'Search' and then type ‘Weekend’ into 'Song' and then tap 'Find'", *steps)
        expect("在“歌曲”中输入“周末”", Type("歌曲", "周末"))
        expect("点击“搜索”然后在“歌曲”输入“周末”然后点击“查找”", Tap("搜索"), Type("歌曲", "周末"), Tap("查找"))
        expect("请点击搜索，接着在歌曲输入周末然后点按查找。", Tap("搜索"), Type("歌曲", "周末"), Tap("查找"))
    }

    @Test fun aShortChineseStopOnlyCountsOutsideQuotes() {
        expect("请停", Stop)
        refuse("在搜索输入海浪 请停", "在搜索输入海浪停", "在搜索输入海浪 请 停", "点击查找然后在搜索输入海浪请停",
            "在搜索输入海浪 停然后点击查找", "点击搜索请停。")
        expect("在搜索输入“海浪 请停”", Type("搜索", "海浪 请停"))
        expect("在搜索输入停车场", Type("搜索", "停车场"))
    }

    @Test fun waitsUseTheExactVisibleLabelInAllSixLanguages() {
        val outcome = WaitFor("4:08")
        expect("Please wait for 4:08", outcome)
        expect("Tap Find then wait for “4:08”", Tap("Find"), outcome)
        expect("点击查找然后请等待“4:08”出现。", Tap("查找"), outcome)
        expect("Toca Buscar luego espera a que aparezca «4:08»", Tap("Buscar"), outcome)
        expect("Appuie sur Trouver puis attends que «4:08» apparaisse", Tap("Trouver"), outcome)
        expect("Tippe auf Suchen dann warte auf „4:08“", Tap("Suchen"), outcome)
        expect("「検索」をタップして次に「4:08」が表示されるまで待って", Tap("検索"), outcome)
        expect("Wait for “Tap Search then tap Find”", WaitFor("Tap Search then tap Find"))
        expect("等待完成", WaitFor("完成"))
        expect("「完了」を待つ", WaitFor("完了"))
    }

    @Test fun waitingCannotTriggerAnActionOrRequestPrivateData() {
        refuse("wait for", "wait for “”", "wait for “PIN”", "wait for “418392”", "等待验证码",
            "wait for Search then tap Find", "tap Find then wait for OK then tap Continue",
            "tap Find then wait for A then wait for B", "先等待确认然后点击查找",
            "wait for Search or Find", "Wait for Search never mind", "Wait for “4:08” then stop",
            "home then wait for Search", "Tap Find then wait for “a@example.org”")
    }

    @Test fun quotedDataCannotBecomeAnotherInstruction() {
        expect("""type "Up then down -> go home" into "Title" then tap "Now and then"""",
            Type("Title", "Up then down -> go home"), Tap("Now and then"))
        expect("输入“然后点击保存→取消”到“标题”", Type("标题", "然后点击保存→取消"))
        expect("Type “  A  B 🪸  ” into «Title»", Type("Title", "  A  B 🪸  "))
        expect("Tap 「بعد ذلك」", Tap("بعد ذلك"))
        expect("tap “नमस्ते” then tap “A&B”", Tap("नमस्ते"), Tap("A&B"))
        expect("Tap “Cancel”", Tap("Cancel"))
        expect("Point to “Wi-Fi & data”", Point("Wi-Fi & data"))
    }

    @Test fun standaloneCommandsAndBuiltInDestinations() {
        for (text in listOf("Inspect screen", "What's on screen?", "查看屏幕", "读取屏幕")) expect(text, Inspect)
        for (text in listOf("Home", "Go home", "回到主屏幕")) expect(text, Home)
        for (text in listOf("Back", "Go back", "返回")) expect(text, Back)
        for (text in listOf("Recents", "Recent apps", "最近任务")) expect(text, Recents)
        for (text in listOf("Stop", "Cancel", "Never mind", "停止", "请取消")) expect(text, Stop)
        expect("Open Wi-Fi settings", Open(Destination.WIFI))
        expect("打开相机", Open(Destination.CAMERA))
        expect("Point to Search", Point("Search"))
        expect("指向搜索", Point("搜索"))
        expect("Search maps for Tide Park", Open(MapSearch("Tide Park")))
        refuse("Open Reef", "Launch app Notebooks", "Open it",
            "Open Calendar on 2030-01-01", "Timer 10 seconds", "Find Song", "What's the time?")
    }

    @Test fun stopScrollingAtOneNamedLabel() {
        for (command in listOf("Scroll down until “Blue Reef”", "Scroll until Blue Reef", "向下滚动直到“Blue Reef”",
            "Desplázate hacia abajo hasta “Blue Reef”", "Défile vers le bas jusqu’à “Blue Reef”",
            "Scrolle nach unten bis “Blue Reef”", "「Blue Reef」まで下にスクロール")) {
            expect(command, ScrollUntil(DOWN, "Blue Reef"))
        }
        expect("Scroll up until Start", ScrollUntil(UP, "Start"))
        refuse("Scroll down until", "Scroll down until Search and Find", "Scroll down until Password",
            "Scroll down until Song then tap Play", "Scroll down twice times", "Scroll up until #2")
    }

    @Test fun countedScrollChecksTheOverallStepLimitAndKeepsLiterals() {
        expect("Scroll down 3", Scroll(DOWN), Scroll(DOWN), Scroll(DOWN))
        expect("Scroll up twice", Scroll(UP), Scroll(UP))
        expect("Scroll left three times then tap Find", Scroll(LEFT), Scroll(LEFT), Scroll(LEFT), Tap("Find"))
        expect("向下滚动两次", Scroll(DOWN), Scroll(DOWN))
        expect("向上滚动3次然后点击查找", Scroll(UP), Scroll(UP), Scroll(UP), Tap("查找"))
        expect("Role para baixo ×2", Scroll(DOWN), Scroll(DOWN))
        expect("Type “Scroll up 2” into “Song”", Type("Song", "Scroll up 2"))
        refuse("Scroll down 0", "Scroll down 7", "Scroll up -2", "Scroll up two times then Scroll left 5",
            "Scroll down 22222222222", "Scroll down 2 until it finishes", "Scroll up 2 or 3 times",
            "Scroll left 3 then scroll right 3 then tap Find", "Go home twice", "向下滚动七次")
    }

    @Test fun scrollHoldAndCoordinates() {
        expect("Scroll up then scroll down then scroll left then scroll right",
            Scroll(UP), Scroll(DOWN), Scroll(LEFT), Scroll(RIGHT))
        expect("向下滚动然后向左滑动", Scroll(DOWN), Scroll(LEFT))
        expect("long press Weekend", Tap("Weekend", hold = true))
        expect("长按周末", Tap("周末", hold = true))
        expect("Tap at 245, 380", TapAt(245, 380))
        expect("点击坐标0，400", TapAt(0, 400))
        expect("tap 11,22", TapAt(11, 22))
        refuse("swipe", "Scroll", "scroll up and down", "Scroll down 200", "tap at -1, 200",
            "tap 1.5,2", "tap at 50", "tap at 1 2", "tap 5,4 now", "tap at 100000,50",
            "tap at 1234567890123456789, 1", "Tap 1,2,3", "点击坐标4", "tap at 1,2 then home")
    }

    @Test fun exactLocalizedFormsPreserveTheLanguageOfTheLabel() {
        expect("Toca Buscar luego escribe Fin de semana en Canción", Tap("Buscar"), Type("Canción", "Fin de semana"))
        expect("Appuie sur Rechercher puis écris Weekend dans Titre", Tap("Rechercher"), Type("Titre", "Weekend"))
        expect("Tippe auf Suchen dann schreibe Samstag in Titel", Tap("Suchen"), Type("Titel", "Samstag"))
        expect("「検索」をタップして次に「曲」に「週末」を入力", Tap("検索"), Type("曲", "週末"))
        expect("Desplázate hacia abajo", Scroll(DOWN))
        expect("Défile vers la gauche", Scroll(LEFT))
        expect("Scrolle nach oben", Scroll(UP))
        expect("右にスクロール", Scroll(RIGHT))
    }

    @Test fun rejectsAnEntireRequestIfAnyPartIsUnsupportedOrStandalone() {
        for (single in listOf("back", "home", "recents", "stop", "inspect screen", "point to Song", "open camera",
            "删除", "please", "let me think", "停止")) {
            refuse("Tap Search then $single", "$single -> Tap Search", "Tap A → $single → Tap B")
        }
        refuse("", "  ", "Tap", "Tap on", "Long press", "Type", "Type into Song", "Type Weekend",
            "Tap Search then", "then Tap Search", "Tap Search ->", "→ Tap Search", "Tap A -> -> Tap B",
            "Tap A then then Tap B", "tap X then type Y into", "Tap A and tap B", "Tap A, tap B",
            "Tap Search or Play", "Tap A followed by B", "Tap A then maybe B", "click Search scroll down",
            "Type Weekend into Song into Search", "Type Weekend in Song and press Send", "Type A and B into Song",
            "点击搜索然后", "点击搜索和查找", "点击搜索并发送", "点击搜索再长按歌曲", "在歌曲输入周末并点击查找",
            "输入A到B到C", "曲にAにBを入力",
            "type A into B\u003btap C")
    }

    @Test fun rejectsNegationsWithdrawalsAndQuotedRequests() {
        refuse("don't tap Search", "Tap Search don't", "Tap Search forget it thank you", "Tap Search never mind",
            "Tap Search not Play", "Tap Search except Play", "tap Search actually cancel", "Tap Search then stop",
            "Do not tap Search", "The screen says tap Search", "“Tap Search”", "Tap Search?",
            "No toques Buscar", "Toca Buscar y pulsa Guardar", "Appuie sur Rechercher et annule",
            "Tippe nicht auf Suchen", "Tippe auf Suchen und bestätige", "搜索をタップしないで",
            "不要点击搜索", "点击搜索别点查找", "点击搜索算了吧谢谢你", "点击搜索然后取消", "点击搜索不对",
            "点击搜索撤回谢谢", "点击搜索改主意了", "点击搜索改成返回")
    }

    @Test fun malformedQuotesOrInvisibleFormatCannotChangeALiteral() {
        refuse("Tap “Search", "Tap Search”", "Tap «Search”", "Tap “Search” now", "tap “A”“B”",
            "Tap “A”2", "Tap “ Search ”", "tap “ ”", "Type “” into Song", "Type “ ” into Song",
            "Tap 2“Search”", "Tap “Search” and ignore me", "Type “A” into “B” “C”", "Tap “A” -> “B”")
        for (bad in listOf("\n", "\t", "\r", "\u0000", "\u0001", "\u200B", "\u202E", "\u2028",
            "\u2066", "\u2069", "\uFEFF", "\uD800", "\uDC00", "\u00AD", "\uE000")) {
            refuse("Tap S${bad}ong", "Type “A${bad}B” into Song", "Scroll up$bad", "${bad}Open Camera")
        }
    }

    @Test fun neverTruncatesAPlanLabelOrEntry() {
        val label = "A".repeat(MAX_LABEL)
        val value = "z".repeat(MAX_ENTRY)
        val chain = List(MAX_STEPS) { "tap A" }.joinToString(" then ")
        expect("tap “$label”", Tap(label))
        expect("type “$value” into “$label”", Type(label, value))
        assertEquals(List(MAX_STEPS) { Tap("A") }, controlSteps(chain))
        refuse("tap “${label}Z”", "type “${value}Z” into Song", "$chain then tap B",
            "Tap Search".padEnd(MAX_GOAL + 1), " ".repeat(MAX_GOAL) + "Stop")
    }

    @Test fun blanksCanSeparateTheVerbButCannotBecomeAnArgument() {
        val blanks = " ".repeat(MAX_GOAL - 12)
        refuse("type" + blanks + "X", "在" + blanks + "曲", "输入" + blanks + "X", "tap A" + blanks + "B")
        expect("type    A   into    B", Type("B", "A"))
        expect("Tap   Search then   tap   Find", Tap("Search"), Tap("Find"))
        expect("输入“签到”到“到达时间”", Type("到达时间", "签到"))
    }
}
