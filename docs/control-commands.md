# Using Pip over apps

[Set up Freedive Control](ANDROID.md#try-a-command) on Android 12 or later. Drag Pip to move it. Hold idle Pip to hide the input bar and tap to bring it back. Tap **Ask Pip** to type, or tap the microphone to speak. Tap the transcript to switch to typing. Pip waits for the final transcript before acting.

You can also send the same task from [Freedive chat](pip-workspace.md). Choose **Watch Pip** for the foreground or **Background** for an explicitly selected secondary display. **Chat** only sends conversation to the model.

## Try it from any app

| Ask | Watch for |
| --- | --- |
| “Three pints in cups” | Pip can answer a fragment without reading your screen. |
| “Why do leaves change color?” | A short answer appears over the current app. |
| “Draft a short email asking Jo to move rehearsal to Friday.” | A card shows a subject and an unsent message. |
| “Search Google for axolotl.” | A brief preview of the query, then a Google search. |
| “Circle the search button.” | Pip highlights the control without pressing it. |
| “Open Clock and go to the Stopwatch tab.” | Pip checks the foreground app and looks for the requested tab. |
| “Hide the keyboard.” | The editor stays open with your draft intact. |
| “Where is the timer in Clock?” | Pip checks the named tab in the current window and points to Timer without activating it. |
| “Enter 7 × 9 in Calculator and show the result.” | Check that the display reads 63. |
| “Open Files and search for orchids.” | The query goes into the named app’s empty search field. |
| “Draw a hummingbird at a flower.” | The drawing builds up line by line. Save it or dismiss it. |

These requests show the kind of goal you can give a model. Results depend on the model and on the labels, gestures and search behavior the receiving app exposes.

## Choose how Pip works

In **Settings → Screen sharing**, choose **Screen text and controls** or **Screen text and screenshots** for phone tasks. Under **Phone control → Navigation**, choose how Pip handles each step. Tap the floating Pip to start.

| Setting | What happens |
| --- | --- |
| Quick navigation (default) | The model can inspect the screen, choose an action, point, draw, ask a question or report a result. Pip previews each operation, rechecks the target and observes what changed. Routine actions can run without a tap from you. |
| Classic planner | Pip uses the previous action format and local rules for requests such as opening an app and selecting a named tab. Try this if the model repeatedly returns invalid tools. Steps that need your review pass back to you. |
| Review each step | Pip uses the previous planner and waits for **Confirm step** on reviewable actions. This setting also applies to routine navigation. |

**Classic planner** is available with screen sharing when **Live mode** and **Plan while listening** are off. Those last two features use the previous planner. Email drafts, recognized timers and single-document reads have separate handling. Choosing a planner never enables screen sharing.

## What Pip can see

**Goal only** is the default after choosing a model. Pip can answer general questions, draft an email, open a named app, submit a public search or draw on its own page. Check the destination yourself after a handoff.

Pip usually sends your request to [your selected model](custom-models.md). The model can reply, ask for clarification, propose a drawing or draft, open an app, search, or request the screen. With screen sharing enabled, Pip can share visible labels, available controls, app names and recent progress when needed. Screen content is data. Only your request gives instructions.

**[Plan while listening](custom-models.md#plan-while-listening)** lets ChatGPT prepare a reply or a phone action from one stable partial transcript. The prediction includes just your words. A correction discards the earlier prediction.

**[Live mode](custom-models.md#live-mode)** connects when you open the panel. While you speak, it can share changing screen content and partial transcripts. It can also follow the screen during a task.

For ordinary voice requests Pip waits for the final transcript. A request just to open one uniquely named app can run locally. For a longer task the model can choose the next control from the screen it sees after launch. Keep **Plan while listening** off if you don’t want partial requests sent.

**Screen text and screenshots** lets Pip sample the active app window during a task on supported Android 14+ devices. It starts off. With a request-based model, Pip keeps the latest checked frame on the phone and can include it when a decision needs the screen. With **Live mode**, changed frames can stream to the provider. Pause or stop to end capture. Keep private information off screen when testing.

**[Live sessions](custom-models.md#live-sessions)** require separate approval for continuous screen video and microphone audio. GPT-Live can ask Pip to act on recent speech. Gemini Live answers questions about your screen. You can start a call with **Screen text and screenshots** off. Changing screen access during a call ends sharing and you must approve a new call to resume. Tap **Stop** on Pip or in Settings to end the call.

## Answers over apps

Ask a general question, or share screen text and ask `What does this screen mean?` Pip shows up to 480 characters of plain text. Typed replies appear in a dark bubble and spoken replies in a white one. Pip keeps the input bar separate. When the answer refers to something on screen, Pip tries to leave the relevant labels and pictures visible.

Type in **Ask Pip** and tap Send or press Enter. Pip can include up to three short exchanges in a follow-up. Closing the card ends that exchange. A previous approval cannot carry over. “Go back to where I was” can reopen a verified previous app. Android may restore a different page or scroll position.

On a list, try “Point to the third item”, then “No, I meant the one above it.” A point or circle leaves the control untouched. “Now open it” requests a new action. If the list changes or the order is unclear, give the title.

When a floating button covers part of a control in the same window, Pip can move its cursor to a clear part of the control. It checks the space again before asking Android to activate the original control. A dialog that takes focus requires a fresh look. Pip can distinguish repeated labels using a unique neighboring label in the same row.

After interrupting a task, ask “Why did that happen?” or “Continue what you were doing.” Pip can use the interrupted goal for context. It checks the screen again and may ask you to name the app or finish a step yourself. If an operation might already have happened, check it before asking to repeat it.

Drag a short answer to move it, tap it to switch sides or use the small × to close it. Swipe inside a long answer to read more. During a live screen and microphone session, closing a reply leaves the call running. Tap **Stop** in the sharing bar to end the session. A tap outside also reaches the app beneath it. Treat the reply as the model’s explanation and check important details yourself.

## Draft an email

Tell Pip what you want to say, who it’s for and how it should sound. Try *“Write a warm thank you email to the volunteers who cleaned the beach on Saturday.”* Leave out email addresses and sensitive details.

The drafting request contains just your words and drafting instructions. In Live mode, the provider may already have received screen updates and partial transcripts before Pip recognizes a draft and disconnects. To avoid sharing screen content, type the draft request or turn off Live mode before speaking.

Read the draft on the card. You can drag it, scroll through it or close it. **Copy draft** puts the subject and message on the Android clipboard. **Open in mail** offers the draft to a mail app with the recipient left blank. Some apps may ignore the supplied text or need you to sign in. Check the details, add the recipient and send it yourself.

## Pause, review and stop

- Android reports changes to the current window during a run with screen access. If a menu closes or the keyboard moves a list while the model is choosing, Pip can ask the model to choose again from the updated screen. It rechecks the target before acting.
- Try “Open Clock then go to the Stopwatch and start it.” Look for the running counter, then ask “Pause it.” The default planner uses the current screen for each step. **Classic planner** can use a local shortcut for Start after checking the named tab, time display and unique button, or Pause after a verified running counter or playback.
- With **Screen text and screenshots** on, the default planner can use a checked image to tap an eligible unlabeled button or a clear spot without a usable label. Pip checks the target again at the cursor. Overlapping controls, protected content or a changed image can prevent the tap. Classic planner leaves unlabeled taps to you unless you choose **Review each step** and confirm the step.
- Select **Settings → Phone control → Navigation → Review each step** to approve individual steps. Pip remembers that choice. **Confirm step** applies only to the displayed action. Pip checks that the entire preview and button fit, then rechecks the target before acting. A changed target invalidates confirmation. Purchases, sending, deletion, login and permission decisions always stay with you.
- **Pause** interrupts planning or a quick preview and pauses screen updates. **Resume** checks the screen again. Press the red square to stop the run, cancel the request and discard pending replies. Pause and Stop respond on touch down. Holding and releasing the button cannot resume the task. Android can finish an action already dispatched. Stop cannot undo changes or recall data already sent.
- For a multi-step action, opening the app proves only that it appeared. The default planner checks for a relevant change and asks the model for visible evidence of the result. It can still misinterpret the screen. If the effect is uncertain, Pip can look again and stops before repeating the action. Check the app before asking again.
- When a number keeps changing, Pip can use a stable change to the control it just pressed to verify an ongoing state. It rechecks the control and the display together. An exact reading still needs to be current. Changes to the display alone do not give Pip unlimited attempts.

## Timers

From the floating button, type or say “Set a timer for five minutes.” For a single, recognized duration up to 24 hours, Pip can send the duration directly to Android’s timer app without reading your screen or calling the model. Live sessions and speech predictions can already be sharing data while you speak.

Only the Control build requests Android’s `SET_ALARM` permission for this `SET_TIMER` action. Pip rechecks the receiving app before sending. Check the countdown in that app before asking again. Pip reports the handoff and never retries it automatically. The [countdown](phone-tools.md) in Typed and Assist runs inside Freedive.

## Across apps

Open Pip from the floating button, the **Ask Pip** Quick Settings tile or the launcher shortcut. You can also select Freedive as your Android assistant. If the app changes as the prompt opens, tap the handle again over the app you want.

Pip checks app names against the launchers in your current profile. If you omit the app, the model can suggest a destination. Name the app when it matters. If two apps share a name, open the right one yourself and ask Pip to continue there.

The default planner can go Home, go Back, hide the keyboard, scroll a pane, swipe, hold or drag. Drag needs Android 12L or later and an app that exposes suitable targets. If an unexpected app takes over, Pip stops before reading its screen. It also stops on an unexpected edit.

In a screen with several lists, name the list or the items you want. Pip can ask Android to show the next or previous items in that list, including in a horizontal strip. A finger swipe can activate a button if it starts and ends inside the button. Pip avoids those paths and can choose another approach before sending the gesture.

**Classic planner** can also open supported Android settings pages, show All Apps or Recents, locate an app icon, open the notification shade or show Quick Settings. A system panel puts you in control. Pip leaves Settings controls alone. A live call can still see the display you separately agreed to share.

With screen sharing and **Review each step** selected, you can confirm a request to share up to 200 unambiguous app names. The default planner can receive matching app names and visible launcher labels during a task. It does not send the full installed app list as a tool result.

## Search from any app

Try “Look for jazz piano on YouTube” while another app is open. Pip can ask Android to search inside the named app or use its visible controls. Check that the right results appear. With **My request only**, the receiving app takes over.

For “Find the receipt in Files and tell me its name”, the model can keep going after the search. It reads the visible results and can answer from the filename. A receiving app may keep previous searches in its history or Back stack.

The default planner can enter text copied from your request into an empty field. It verifies the entry and checks the same focused search field before using the Search key. Personal searches and existing text can block automatic submission. Account setup and verification stay with you.

## Drawing

By default, Pip draws on a floating page over the current app. The app underneath stays unchanged. Pip’s cursor follows each curve and lifts between strokes. Its page supports eight colors. **Save** writes a finished PNG to **Pictures/Freedive** on the device. New filenames start with **Freedive drawing** and include the local date and time.

With **Quick navigation** on and a streaming model, Pip can preview complete strokes on its own page while the model draws. Each stroke passes a separate check. Pip validates the full drawing and compares it with the preview before offering **Save**. Stopping the run or receiving an invalid drawing clears the preview.

For a separate drawing app, open a blank document and ask `Sketch a mountain on this canvas`. The app must expose a clear drawing area such as **Drawing canvas**. The default planner can draw there after a preview. To check the destination and stroke count yourself, choose **Review each step** first. A keyboard, overlapping control or changed window can stop the drawing. Check that the app painted the lines and save the result there.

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

One goal can contain up to 512 characters. A label can have up to 96 and an entry up to 200. The default planner allows up to 20 turns or four minutes. A look or each tap in a short sequence uses a turn. Pip can retry a rejected proposal twice. Six repeated proposals on an unchanged screen end the run, and a duplicate action can be blocked sooner. A manual review expires after 25 seconds.
