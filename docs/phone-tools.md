# Phone tools

In Control, open **Settings → Phone tools**. Typed and Assist open the command screen directly. The examples below use the command screen with previews enabled. These tools work without selecting a model.

## Launch shortcuts

In **Control**, long-press the Freedive icon and choose **Ask Pip** or **Settings**. To ask from another app, add **Ask Pip** to Android’s Quick Settings. On Android 13 and later, open **Settings → Open Pip anywhere → Add Ask Pip**. On Android 12, swipe down twice, tap Edit and drag **Ask Pip** into your tiles. Unlock the phone when asked.

**Ask Pip** opens a prompt over your app or takes you to setup if Accessibility is off. Opening it never starts recording or submits a request. If you switch apps while the shade closes and only the Pip button remains, tap it to ask in the new app.

After upgrading Control, replace any disabled timer, catalog or place shortcuts with the widget below.

In **Typed** or **Assist**, long-press the app icon and choose the timer, command catalog or place search. For a blank command, edit Android’s Quick Settings tiles and add **New command**.

For all four shortcuts together, long-press an empty spot on your home screen, open **Widgets** and add **Freedive shortcuts**. Each button opens its tool with no command submitted. The widget shows no command history and needs no periodic updates.

Each phone tool shortcut clears any previous approval, ignores supplied command text and leaves confirmation to you.

## Open an installed app

For common Android destinations, try **Open my alarms**, **Open the Contacts app**, **打开 Wi-Fi 设置** or **启动计算器**. Check the named destination and tap **Allow once** or **Stop**. In Mandarin, ask for **打开蓝牙设置** or **打开 Wi-Fi 设置**. The shorter **打开蓝牙** and **打开 Wi-Fi** could mean turning the radios on, so Freedive declines them. You can also ask for a Settings page by name, such as **Open the sound section in Settings** or **打开系统设置里的应用管理**.

Try **Open Notes** or **打开笔记** using the app name shown on your phone. For an unfamiliar label, tap **Look up** to check for an exact match on this device. The suggestion itself never reads the list of apps. Check the package in the preview before confirming.

Tap **My apps** and search for a name or package. Selecting one opens a preview with its name and package ID. Or type **Launch app Notes** or **启动应用 笔记** with the exact launcher name on this phone and press Preview. Check the package before tapping **Allow once**.

Freedive asks Android for visible launchable apps only when you use this feature. It keeps the results in memory. A duplicate label stays disabled even if a package filter hides the other copy. Ask for one app at a time. For example, **Open Notes timer five minutes** offers no lookup. Some names with special characters or instruction-like text are deliberately unavailable. Use the Android launcher for these.

Editing, opening notifications or pressing Stop revokes approval. Freedive checks the app again before starting it. Android takes over at that point.

## Quick tools

Choose **Browse commands** to search supported destinations in [32 languages](languages.md). To teach a custom destination request, select [My phrases](languages.md#teach-a-phrase). A result fills in an editable example. The list includes 22 Android destinations. Files needs Android 10 or later. Availability varies by phone. The app checks approvals again at confirmation and discards them after 45 seconds.

| Goal | English | 中文 | What happens |
| --- | --- | --- | --- |
| Countdown | Set a timer for 5 minutes | 倒计时5分钟 | Tap **Allow once** to start. The screen stays awake while counting. Pause, resume or stop it here. When a tool is open, **Time’s up** replaces Stop without closing the tool. Leaving Freedive ends the countdown. |
| Map search | Search maps for Tide Park | 在地图上搜索潮汐公园 | Tap **Allow once** to share that query with a map app. The receiving app may use the Internet. |
| Calendar | Open calendar on 2027-05-18 | 打开日历 2027-05-18 | Show the chosen day in the calendar. No event is created. |
| Settings | Open storage settings | 打开存储设置 | Open Android storage settings. No files are modified. |
| Battery saver | Open battery settings | 打开省电模式设置 | Both 打开电池设置 and 打开省电模式设置 preview the Battery Saver page. |

Search for one place at a time. For example, `在地图上搜索北京颐和园东门` keeps the full landmark name. `在地图上搜索颐和园还有雍和宫` and `Search maps for Tide Park as well as Reef Park` ask you to choose one. If you change your mind mid-sentence, endings like `actually forget it` and `算了吧` cancel the map preview. Enter timer requests separately. Matching uses a small set of language rules, so an unfamiliar name may need a street address instead. Check the complete query before sharing it with a map app.

Try **Tide then open camera** in **Find a place** or **0** in **Timer**. The error appears under the field. Edit it to clear the message, then tap **Preview** or **Cancel**. With a timer running, open the keyboard at large text sizes. **Stop** should remain visible below the form. Scroll the form to read a longer message.

In the Timer dialog, enter a whole number and choose a unit. Pasting `1.5`, `-5` or `1:30` leaves the text visible for correction. For a minute and a half, enter `90` and choose **Seconds**.

Timers accept a positive whole number of seconds, minutes or hours, up to 24 hours. You can spell out one through one hundred or ask for half an hour. Try **Start a twenty-five minute timer**, **设一个两分钟的计时器** or **倒计时半小时**. If an active timer ends or is paused while replacing it, preview again.

Calendar dates must exist. Map searches accept one plain place name. To test refusal, try `Search maps for Tide then open camera`.

## Built-in answers

Type `18 × 4` or `5 miles to km` in the main command field. The answer appears as you type. Editing an incomplete expression clears it. **Allow once** stays disabled and a previous approval cannot be reused. For phone status, date or time, press **Preview**.

Ask **How much battery is left?** or **手机在充电吗？** and press Preview. Freedive can also show available internal storage, time since boot, Android version, local time and today’s date. These answers reflect the phone at the time you ask. Uptime includes sleep. Use **Browse commands** to find examples in either language.

For a world clock, ask **What time is it in Tokyo?**, **温哥华现在几点？**, **Time in America/Toronto** or **UTC time**. The answer gives the local date, 24-hour time and UTC offset. Freedive uses the phone’s clock and time zone database. No location access is needed. The [city list](../src/main/kotlin/dev/freedive/WorldClock.kt) includes 56 cities and UTC. Use a city name instead of an ambiguous abbreviation like CST.

To compare meeting times, ask **9 am in Vancouver to Tokyo** or **北京时间 09:00 是温哥华几点？**. The result includes both local dates. The date defaults to today in the first city. For a different day, try **2026-01-02 09:30 London to New York**.

Both the home screen and the text selection menu use Android’s installed time zone rules. A phone with older time zone data can show a different offset after a local rule change. Check that the phone is up to date before planning a meeting.

Freedive declines times skipped during a clock change. If a local hour occurs twice, specify the offset. On **2024-11-03** in New York, **01:30 UTC-04:00** and **01:30 UTC-05:00** are one hour apart. Try `2024-11-03 01:30 UTC-05:00 New York to London`.

Try **What is 15% of 80?**, **十八乘以四** or **(2 + 3) × 4**. Arithmetic supports decimals, parentheses and the four basic operations. Put spaces around subtraction to distinguish it from a date or phone number. For repeated division, try **1000 / 50 / 2** or use **÷** if the numbers resemble a date. Division by zero, unsupported text and combined requests leave **Allow once** disabled.

Type **Convert 5 miles to km**, **72华氏度转摄氏度**, **5 ft 8 in to cm** or **1 GiB in MiB**. The answer appears immediately. An equals sign marks an exact answer and ≈ marks a rounded result. **Allow once** stays disabled.

Length, area, duration, mass, volume, temperature, speed and storage work locally. Try **1000 sq ft to m²**, **1 acre to hectares** or **1.5小时等于多少分钟？**. Full-width numbers also work, as in **１．５小时等于多少分钟？**. Durations use 24 hours per day and seven days per week. Months and years have no fixed length. Use **min** for minutes and **m** for metres.

Specify **US gallon** or **imperial gallon**. Capitalization matters for symbols such as **MB** (megabytes) and **Mb** (megabits). Incompatible units, ambiguous names and multiple instructions get no answer.

## Calculate selected text

Select **18 × 4**, **5 miles** or **72 F** in an Android app. Choose **Freedive Math** or **Freedive Assist Math** from the text selection menu. Some apps put these actions under **More** or replace the menu entirely.

Common distances, weights, speeds and temperatures work without a target unit. Select the full phrase, such as **5 miles to m**, to choose the output unit yourself.

For meeting times, select **9 am in Vancouver to Tokyo** or **北京时间 09:00 是温哥华几点？**. You can include a date, as in **2027-01-02 09:00 London to New York**. The dialog shows both local dates and UTC offsets. For a repeated hour, it lists the possible offsets. Include one in your selection to disambiguate, such as **2024-11-03 01:30 UTC-05:00 New York to London**. A city name alone cannot trigger a lookup.

Freedive skips selections and pasted commands that arrive with superscripts, subscripts, crossed-out text or embedded images. Removing that formatting could change the calculation. Full-width numbers and nonbreaking spaces work. For repeated division, use `÷` or put spaces around each slash. Compact dates like `20/12/1` get no answer.

Android shares the selected text with Freedive when you choose the action. The answer appears locally in a read-only dialog. **Close** leaves the source text unchanged. The dialog accepts short calculations and conversions only. It cannot execute a selected command or read phone status.

## Command suggestions

Try **Take me to the camera** or **带我去相机**. If there is one supported suggestion, tap it to see a new preview. For **Open the sound settings for me** or **打开手机相册**, an exact label in the current list takes priority. If no such label exists, Freedive can suggest the named Android destination before offering an app lookup. Only **Allow once** can hand off to Android. Editing, leaving the app or tapping Stop clears the suggestion. Try **Take me to camera and settings** to see a refusal.

With Assist on a readable screen, type the same request and tap the submit arrow, or speak it. Check “Did you mean…?” before tapping **Preview**. The separate Freedive screen still needs **Allow once**. **Labels** only searches the current screen and never offers commands.

For example, try `Pull up WiFi for me`. Review the suggestion and confirm the preview to open Android’s Internet settings. Opening that page leaves the Wi-Fi switch unchanged.

Suggestions cover all 22 built-in destinations. Try **Go to date and time settings**, **Can I see my contacts?** or **我想看看日历**. “Show me” still searches for a label. “Go to” asks for a destination. Neither phrase can change a setting.

For a more conversational request, try **Get me into my Bluetooth preferences**, **Go to sound options** or **带我进入蓝牙偏好设置**. Ask for **wireless network settings** to get Wi-Fi, or **network settings** for the broader Android page. Adding “and turn it off” leaves you without a suggestion.

You can name the page in a longer question. Try **Would you mind opening up the display menu on here?** or **Could we go over to my calendar for a second?** Include “menu” or “settings” to make the destination clear. Asking to open the display menu and change brightness at the same time gets no suggestion. Freedive only listens after you tap Speak.

中文也可以用口语提问。试试“能帮我把手机里的计算器开一下吗？”或“那个，能帮我进一下蓝牙的设置页吗？”看到建议后，点按查看预览，再决定是否确认。Freedive 不会替你开关蓝牙。

也可以说出设置里的选项名，例如 `带我去设置里那个叫“网络和互联网”的页面`。如果前后提到两个不同的地方，例如“我想看看日历，帮我打开相册”，就不会出现建议。
