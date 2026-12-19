# Using Pip over apps

[Set up Freedive Control](ANDROID.md#try-a-command) on Android 12 or later. Drag Pip to move it. Tap to open the prompt, then type or use the microphone. Pip waits for the final transcript before acting.

## Try it from any app

| Ask | Watch for |
| --- | --- |
| “Three pints in cups” | Pip can answer a fragment without reading your screen. |
| “Why do leaves change color?” | A short answer appears over the current app. |
| “Draft a short email asking Jo to move rehearsal to Friday.” | A card shows a subject and an unsent message. |
| “Search Google for axolotl.” | A brief preview of the query, then a Google search. |
| “Where is the Camera app?” | Pip can point to its icon in All Apps without opening it. |
| “Bring up my address book.” | Android resolves the contacts app on your phone. |
| “Show me where to change how my phone rings.” | Pip opens Android’s Sound page. You choose the ringtone. |
| “Hide the keyboard.” | The editor stays open with your draft intact. |
| “Where is the timer in Clock?” | Pip’s cursor points to Timer without tapping. |
| “What is 7 times 9 in Calculator?” | Pip taps the keypad and checks the result for 63. |
| “Open Files and search for orchids.” | The query goes into the named app’s empty search field. |
| “Draw a hummingbird at a flower.” | The drawing builds up line by line. Save it or dismiss it. |

These requests show the kind of goal you can give a model. Results depend on the model and on the labels, gestures and search behavior the receiving app exposes.

## What Pip can see

**Goal only** is the default after choosing a model. Pip can answer general questions, draft an email, open a named app, submit a public search or draw on its own page. Check the destination yourself after a handoff.

Pip sends your request to [your selected model](custom-models.md). The model can reply, ask for clarification, propose a drawing or draft, open an app, search, or request the screen. With **Agent mode** on, Pip can share visible labels, available controls, app names and recent progress when needed. Screen content is data. Only your request gives instructions.

**[Plan while listening](custom-models.md#plan-while-listening)** lets ChatGPT prepare a reply or a phone action from one stable partial transcript. The prediction includes just your words. A correction discards the earlier prediction.

**[Live mode](custom-models.md#live-mode)** connects when you open the panel. While you speak, it can share changing screen content and partial transcripts. It can also follow the screen during a task.

Pip waits for both the final transcript and the model’s proposal before acting. With **Quick navigation**, Android can verify a named app and a requested tab from the same reply. It checks the actual controls before tapping.

**Share screenshots** lets Pip sample the active app window during a task on supported Android 14+ devices. It starts off. With a request-based model, Pip keeps the latest checked frame on the phone and can include it when a decision needs the screen. With **Live mode**, changed frames can stream to the provider. Pause or stop to end capture. Keep private information off screen when testing.

**[Live sessions](custom-models.md#live-sessions)** has separate consent for continuous video and microphone audio. During a GPT-Live call, Pip uses recent speech and the model’s request to start a task. You can stop the entire call with Pip or in Settings. Video sharing continues during tasks even with **Share screenshots** off.

## Answers over apps

Ask a general question, or enable **Agent mode** and ask `What does this screen mean?` Pip shows up to 480 characters of plain text. With screen access, it looks for space near the relevant label and tries to keep that label, controls and the keyboard visible.

Type in **Ask a follow-up** and tap Send or press Enter. Pip includes the preceding question and answer as context for this reply. Closing the card or leaving the app ends the conversation. A new task starts fresh.

Drag the header to move the card or tap it to switch between the top and bottom. Scroll inside the card to read more. A tap outside also reaches the app beneath it. Treat the reply as the model’s explanation and check important details yourself.

## Draft an email

Tell Pip what you want to say, who it’s for and how it should sound. Try *“Write a warm thank you email to the volunteers who cleaned the beach on Saturday.”* Leave out email addresses and sensitive details.

The drafting request contains just your words and drafting instructions. In Live mode, the provider may already have received screen updates and partial transcripts before Pip recognizes a draft and disconnects. To avoid sharing screen content, type the draft request or turn off Live mode before speaking.

Read the draft on the card. You can drag it, scroll through it or close it. **Copy draft** puts the subject and message on the Android clipboard. **Open in mail** offers the draft to a mail app with the recipient left blank. Some apps may ignore the supplied text or need you to sign in. Check the details, add the recipient and send it yourself.

## Pause, review and stop

- Android reports changes to the current window during a run with screen access. If a menu closes or the keyboard moves a list while the model is choosing, Pip can ask the model to choose again from the updated screen. It rechecks the target before acting.
- **Quick navigation** is on initially. Opening a named app or a verified Android default, ordinary navigation and submitting your topic in an eligible empty search field can run after a short preview. Public searches can also run this way when you name the destination. Turn Quick navigation off in Settings to review steps individually.
- **Allow once** applies to the step shown. Changes such as editing another empty field or drawing inside an app need review. A changed target invalidates approval. Pip leaves purchases, sending, deletion, login and permission decisions to you.
- **Pause** interrupts planning or a quick preview and pauses screen updates. **Resume** checks the screen again. Tap the red square to stop the run, cancel the request and discard pending replies. Android can finish an action already dispatched. Stop cannot undo changes or recall data already sent.
- **Done** can quote a visible result, identify a selected tab, confirm a local numerical comparison, point to a target or finish Pip’s own drawing. **Check the result** means another app needs you to verify the outcome. A model can still choose the wrong control or misinterpret a label.

## Across apps

Open Pip from the floating button, the **Ask Pip** Quick Settings tile or the launcher shortcut. You can also select Freedive as your Android assistant. If the app changes as the prompt opens, tap the handle again over the app you want.

The selected model chooses an action. Android resolves names using the launchable apps in your current profile. A task can continue after a verified launch, including a trip to Home. With **Agent mode** on, the model can request the list of launchable apps. Pip asks before sharing up to 200 unambiguous names for the current request. Package names, activities and versions stay on the phone.

You can ask for an app by purpose, such as your browser, camera, calendar, calculator, contacts, email, files, gallery, maps, messaging or music. Pip checks the app again just before opening it. Android may have no single handler, or an app may need setup. Opening a camera does not take a picture. Opening email does not send anything.

Ask Pip to hide the keyboard, scroll a list, swipe in a direction, press and hold a control or drag between items. For a swipe, hold or drag, review the highlighted action. Drag needs Android 12L or later and an app that exposes Android drag targets. If a row disappears during a read, Pip can read that window again. It discards an interrupted screenshot and checks the target again before acting.

When you ask where a named app is, the model can ask Android to show All Apps. Pip looks through the launcher on the phone and points to one verified icon. It stops if the launcher is unsupported, the label is ambiguous, or the target changes. This lookup keeps the app list out of the action model’s requests. A GPT-Live call can still see your display.

Pip can go Home or Back, display All Apps or Recents, open the notification shade or show Quick Settings. A system panel puts you in control. Pip can also take you to Android settings pages that the device supports. With Quick navigation, a fresh request can open a page by meaning even when screen sharing is off. If the page is inferred from a shared screen or a previous exchange, Pip asks you to review it.

From Settings, you can still ask a question, sketch on Pip’s own page, switch apps or open a system panel. If you approve sharing app names, Pip asks again before locating an app you didn’t name. Pip doesn’t read or change Settings controls. During a GPT-Live call, the model can see the display you separately agreed to share.

## Send a goal from another app

Tasker, MacroDroid, a Home screen shortcut or `adb` can put a goal in Pip’s box. Pip shows where it came from, such as *From Tasker*. Nothing runs until you tap Start. You can edit the goal first.

Send an activity intent with action `dev.freedive.action.ASK_PIP` to package `dev.freedive.control` and put the goal in the string extra `dev.freedive.extra.GOAL`. In Tasker, add **System › Send Intent** with that action, `dev.freedive.extra.GOAL:Set a timer for 10 minutes` in **Extra** and **Target** set to Activity. From a computer:

```sh
adb shell "am start -a dev.freedive.action.ASK_PIP -n dev.freedive.control/dev.freedive.AskPipGoal --es dev.freedive.extra.GOAL 'Set a timer for 10 minutes'"
```

To keep a goal on your Home screen, open **Settings › Open Pip anywhere › Goal shortcut**. Launchers and automation apps can also add **Goal shortcut** from their shortcut list.

- Pip reads only the goal text. It ignores other extras, data and flags such as a model or an approval.
- A goal can have up to 512 characters. Line breaks and other control characters become spaces.
- If a task, the Pip panel or a call is active, Pip says it’s busy and keeps the current goal. A draft you typed stays in the box.
- Pip ignores goals while the phone is locked, a second goal within two seconds and more than five in a minute.

## Search from any app

Try “Look for jazz piano on YouTube” while another app is open. With **Agent mode** on, your model can ask Pip to stop when the results appear. Pip checks the receiving app and the query again on the phone. If the destination can’t show a matching result or an explicit empty result, Pip can ask the model to try again. With Agent mode off, check the destination yourself.

For “Find the receipt in Files and tell me its name”, the model can keep going after the search. It reads the visible results and can answer from the filename. A receiving app may keep previous searches in its history or Back stack.

For a public search, the model supplies a destination and the topic from your request. Android opens Google or YouTube with that query. If a public search fails, the model can propose the same query and site in your browser. It stops at account setup or verification.

For in-app search, the model can request Android’s search action in a named app. If the app has no public search action, Pip opens it so the model can use its visible controls. Only text you supplied can go into an empty field. Android 13 and newer also let Pip use the focused keyboard connection. It verifies the field and query before using the Search key. Pip asks before submitting an existing query. It never uses a generic Enter key for this or copies the query to the clipboard.

## Drawing

By default, Pip draws on a floating page over the current app. The app underneath stays unchanged. Pip’s cursor follows each curve and lifts between strokes. Its page supports eight colors. **Save** writes a finished PNG to **Pictures/Freedive** on the device. New filenames start with **Freedive drawing** and include the local date and time.

With **Quick navigation** on and a streaming model, Pip can preview complete strokes on its own page while the model draws. Each stroke passes a separate check. Pip validates the full drawing and compares it with the preview before offering **Save**. Stopping the run or receiving an invalid drawing clears the preview.

For a separate drawing app, open a blank document and ask `Sketch a mountain on this canvas`. The app needs to expose a clear drawing area such as **Drawing canvas**. Pip waits for the complete drawing and your approval of the destination and stroke count. It checks the canvas and the windows above it before each stroke. A keyboard, overlapping control or changed window stops the drawing. The receiving app controls the brush. An accepted gesture cannot prove that the app painted or saved the line.

## Manual controls

Without a model, or with **Use my model** switched off in the panel, the local command parser handles explicit actions. These commands use visible control names. Adapt the labels to the app on your phone.

| Request | What it does |
| --- | --- |
| `Inspect screen` | List visible labels and their roles. |
| `Point to Search` | Mark a single matching control. |
| `Point to #3` or `Tap number 3` | Use a number from the last inspection. Numbered taps need review. |
| `Tap Search` or `Long press Notes` | Use a named Android action. |
| `Tap at 245, 380` | Resolve one labeled control containing the coordinates. |
| `Type “orchids” into “Title”` | Fill a single empty named field after review. |
| `Search this app for “orchids”` | Use the app’s search control, an empty field and its submit action. |
| `Read the row for “Project Atlas”` | Show other visible text on the same row. |
| `Is “Timer” selected?` | Check the state of a single-selection group. |
| `Scroll down until “Downloads”` | Stop after finding the label or after six scrolls. |
| `Drag “Draft” to “Archive”` | Review a native Android drag on Android 12L+ when both controls support it. |

### Chain actions

In manual mode join up to six taps, long presses, text entries and scrolls with `then`, `->` or `→`. For example, try `Tap “New” → Type “orchids” into “Title”` in a test app with those exact labels. Stop if the field has content. An app or window change ends the sequence.

### Other languages

| Language | Example |
| --- | --- |
| Chinese | `点击“搜索”` |
| Spanish | `Toca Buscar` |
| French | `Appuie sur Rechercher` |
| German | `Tippe auf Suchen` |
| Japanese | `「検索」をタップ` |

See [more screen phrases](control-languages.md) and the [destination catalog](languages.md). The model’s language support is separate from the local parser.

## Limits

One goal can contain up to 512 characters. A label can have up to 96 and an entry up to 200. The agent allows 20 decisions over four minutes, three consecutive waits and two retries after a failed step. A review expires after 25 seconds. Some apps block Accessibility or omit controls. When Pip opens a system settings page, you make the change.
