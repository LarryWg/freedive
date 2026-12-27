# Choose a model

Open **Freedive → Choose a model**. When no model is configured, you can also go there by pressing Send. Pip keeps your unsent draft. Tap the current model name to change it. Remote models start with **My request only**. To let Pip read the screen, choose **Settings → Screen sharing → Screen text and controls** for that session. Gemini Nano uses screen text and controls on the phone by default. For custom connections, check the server host and port shown there before sharing. The summary omits URL paths and credentials.

| What you have | Where to tap |
| --- | --- |
| An eligible ChatGPT account | **Continue with ChatGPT**. Allow plan usage on the provider’s page. |
| OpenRouter credits | **Continue with OpenRouter**. Review key expiry and spending limits. |
| A supported phone with Gemini Nano ready | **Gemini Nano**. The app checks availability through Android. |
| A provider API key | **Use an API key**. Choose OpenAI, Anthropic, Gemini, OpenRouter or DeepSeek. |
| Your own model server | **Connect a server**. Choose Ollama, LM Studio or a custom OpenAI-compatible address. |

## Pick a model for phone tasks

Open **Settings → Model guide** to compare the models tried with Pip. The guide shows the current session’s screen access. The model list and the Model ID field show suggestions and image capabilities. Selecting a different model still resets sharing.

* **GPT-6.3 Astra** is the first one to try for a longer task. **GPT-6.1 Terra** is another option. Check the result with either. In a [small development run](performance.md#six-tasks-that-change-app-state), Astra finished three of six app changes and Terra finished one.
* **GPT-6.2 Sol** has [examples with a person following along](device-testing.md#continuous-control-development-build).
* **Qwen3.5-4B** is useful for [testing a local connection and simple navigation](local-models.md). Test a harmless task before relying on any unfamiliar model.

These suggestions match known model IDs. A server can use an alias or run a different configuration. **Unrated** means there is too little evidence for a recommendation. It does not disable any tools. Image support alone says little about planning or verification.

## Check what your model can see

Pip needs a text reply for actions. It omits [OpenRouter models](https://openrouter.ai/docs/guides/overview/models) that advertise only non-text outputs. On the Gemini connection, choose a chat model instead of a dedicated [speech](https://aistudio.google.com/docs/speech-generation), [embedding](https://aistudio.google.com/docs/embeddings) or [media generation](https://aistudio.google.com/docs/models) model. The OpenAI action picker for GPT-Live excludes Realtime models. The regular OpenAI picker still offers them.

On Android 14 and later, select **Screen text and screenshots** only for a model you trust with images. Pip checks the selected model’s published inputs when available, including [OpenRouter’s input modalities](https://openrouter.ai/docs/api/api-reference/models/get-model) and [Claude’s image input capability](https://platform.claude.com/docs/en/api/cli/models/list). This uses the existing model list request. Pip never sends a screenshot to test compatibility.

- **Image input** is available for models such as [DeepSeek Flash](https://api-docs.deepseek.com/guides/vision/), [Gemini Flash](https://ai.google.dev/gemini-api/docs/image-understanding) and [GPT-5 mini](https://developers.openai.com/api/docs/models/gpt-5-mini).
- **Text only** keeps screen controls available and disables screenshots. Examples include [DeepSeek V4 Pro](https://api-docs.deepseek.com/quick_start/pricing/) and [o3-mini](https://developers.openai.com/api/docs/models/o3-mini).
- **Unknown support** means Pip could not confirm image input. Check your server’s model documentation before enabling screenshots. Changing the address, key or model ID clears the previous model list’s capability information.

Image support does not grant live microphone or video access. [ChatGPT sign-in](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) can use compatible image inputs. [GPT-Live](https://developers.openai.com/api/docs/models/gpt-live-1.2) sessions require an OpenAI API key and a separate model for actions. A conversation model such as [Realtime 2.1 mini](https://developers.openai.com/api/docs/models/gpt-realtime-2.1-mini) uses Live mode. Dedicated [translation](https://developers.openai.com/api/docs/models/gpt-realtime-translate) and [transcription](https://developers.openai.com/api/docs/models/gpt-realtime-whisper) models cannot plan Android actions.

With an OpenAI API key, Pip uses the Responses API for [GPT-5.2 Pro](https://developers.openai.com/api/docs/models/gpt-5.2-pro), [GPT-5.4 Pro](https://developers.openai.com/api/docs/models/gpt-5.4-pro) and the deprecated [GPT-5.3 Codex](https://developers.openai.com/api/docs/models/gpt-5.3-codex). These models stream replies. [GPT-5.5 Pro](https://developers.openai.com/api/docs/models/gpt-5.5-pro) returns one complete reply through the same endpoint. Pip sets `store` and `background` to `false`. Long reasoning can time out. A custom server using one of these model names keeps its own Chat Completions endpoint.

**Read text in screenshots** is a separate opt-in for Android 14 and later. It requires **Screen text and screenshots** under **Screen sharing**. On screen questions with few Android labels, Pip can run [bundled Latin text recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) on your phone. Your chosen model can receive the screenshot and up to eight extra text boxes. Text recognition can miss sensitive details, so turn sharing off before opening private material. [Google ML Kit](https://developers.google.com/ml-kit/terms) processes images locally and sends usage and performance metrics to Google. See the [data disclosure guide](https://developers.google.com/ml-kit/android-data-disclosure).

## Plan while listening

With ChatGPT sign-in, allow screen text, select **Quick navigation** and choose **Tap to talk**. Then enable **Plan while listening** under **Voice & live sessions**. It starts off. Turning off either prerequisite, choosing a new model or selecting either hands-free option resets it. Hands-free sessions wait for a final transcript. To share partial transcripts again, select **Tap to talk** and explicitly enable planning.

After a partial transcript stays unchanged for 240 ms, Pip can send it to ChatGPT to prepare one response. This can happen for any kind of request. The prediction includes no audio, screen content or app inventory. It can count toward usage even if you change your mind.

Pip waits for the final transcript, checks the destination and rechecks the active screen before acting. A correction discards the prepared action. You can also leave this setting off and speak normally.

For “Open Clock then show me the stopwatch”, the model can propose Clock and Stopwatch together. Pip checks the final words, previews the launch and checks the destination. It then verifies the visible control before using it. A late prediction cannot start a launch by itself.

## Live sessions

In Freedive Control, go to **Settings → Voice & live sessions → Live sessions**. [ChatGPT sign-in](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) supports text and compatible image requests in Pip. Live audio and video use your selected provider’s API key and a fresh Android sharing prompt. Android may include other apps and notifications. Keep private information off screen.

**GPT-Live 1.2 in Pip**

1. Choose a regular OpenAI chat model with your own OpenAI API key. That model plans phone actions. The same key needs access to [GPT-Live 1.2](https://developers.openai.com/api/docs/models/gpt-live-1.2). OpenAI bills the call and the action model separately.
2. Enable Freedive Control in Accessibility and allow screen text in **Screen sharing**. Return to **Live sessions**, tap **Share entire screen and mic**, grant microphone access and review Android’s full-screen sharing request. Keep sensitive apps and notifications out of view.
3. Ask a question about the screen or tell Pip to do something. For example, ask it to point to a visible control. Tap **Stop** on Pip to end the call. You can also end it in Settings or from the notification if visible.

The [WebRTC connection](https://developers.openai.com/api/docs/guides/voice-webrtc/) sends continuous microphone audio and screen video to OpenAI, including while Pip acts. Android protects secure surfaces. Video can contain private details even when **Screen text and controls** is selected. That setting controls still images for the action planner. Pip asks Android for the entire display so you can switch apps during the call.

GPT-Live speaks directly. For [delegated tasks](https://developers.openai.com/api/docs/guides/live-delegation/), Pip matches recent speech to the active window and asks the selected chat model for actions using the normal review and target checks. Speech transcripts can be incomplete or wrong. New speech interrupts an active task. A paper drawing stays available during the call, so you can ask for another stroke. Pip ends sharing after ten minutes, when the screen locks, when access or the model changes, or when you take over a draft. Each new call requires fresh screen consent. If an established connection drops, Pip stops the task and sharing. It never replays a pending action after reconnection.

**Gemini Live 1 in Pip**

1. Choose a regular Gemini chat model with your Google API key. **Live sessions** uses [Gemini Live 1](https://aistudio.google.com/docs/models/gemini-live-1) for calls. Keep the chat model selected for tasks after the call. Review [Google’s eligibility, billing and data terms](https://aistudio.google.com/docs/terms) first. Use an eligible paid developer project and synthetic content for evaluation.
2. Enable Freedive Control in Accessibility and allow screen text in **Screen sharing**. In **Live sessions**, read the Google disclosure and tap **Share screen and mic with Google**. Android asks before sharing your entire display. This includes notifications, even with **Screen text and controls** selected.
3. Ask about what you see. This call supports conversation only. To act on the phone, tap **Stop** and give Pip a new request. Switching providers always requires explicit setup and consent.

Pip requests a new [Live Interaction](https://aistudio.google.com/docs/live-api/live-interactions) with `store: false` and no tools. It opens a WebRTC connection using the same key, without sending earlier conversations. Google’s [retention terms](https://aistudio.google.com/docs/zdr) still apply. The provider’s tool event has no reliable link to the user transcript that authorized it. Pip closes the call if it receives a tool request. Calls end after ten minutes, on locking the phone, or when access, model or connection changes. A new call requires new consent.

For either provider, tap **Stop** if speech recognition misses an interruption. Pip turns off local capture before waiting for a server acknowledgment. A connection failure before HTTP transmission can be retried once. An established call never resumes on its own. [Device checks](device-testing.md) distinguish local WebRTC tests from calls to an actual service.

## Live mode

1. Choose **Use an API key → OpenAI** and select a supported `gpt-realtime` model. For your own [Realtime WebSocket server](https://developers.openai.com/api/docs/guides/realtime-websocket/), choose **Connect a server → Custom** and enter `realtime/<model ID>`. The server must implement [Realtime conversation events](https://developers.openai.com/api/docs/guides/realtime-conversations/). An ordinary Chat Completions endpoint alone cannot accept this connection.
2. With Accessibility connected, enable **Settings → Screen sharing → Live mode**. Choose **Screen text and controls** or **Screen text and screenshots** first. Live mode starts off for every new model selection. ChatGPT sign-in uses a different connection and does not enable this switch.
3. Opening Pip connects to the provider. Sharing begins when you tap the mic or submit typed text. Android recognizes speech on the phone. Pip sends changing transcripts and visible screen text to the same session while you speak. With images enabled, Pip also samples the eligible active window and sends changed thumbnails. Window captures exclude Pip’s own overlay. Pip blocks recognized sensitive fields and stops sharing a window’s labels once Android denies it as secure. Controls-only mode never takes an image to test that flag, so it cannot identify every secure window.
4. Pause or tap Stop to disconnect. Resume starts a new connection and checks the screen again. Closing the panel, replacing the model or finishing the task also ends the stream.

With Quick navigation, Pip can prepare a model response during a pause in speech. The final transcript must match the prepared request exactly. Live screen updates remain separate from this first prediction.

Partial transcripts, screen updates and discarded predictions can incur provider charges. Use a test screen without private information.

When Pip recognizes a request to draft an email, it disconnects Live mode for the rest of that utterance and finishes listening on the phone. The provider may already have received screen text, optional images and earlier partial transcripts. Pip sends the final draft request separately with only your words and drafting instructions. To avoid sharing screen content, type the request or turn off Live mode before speaking.

## Sign in through your browser

1. Choose an account. The system browser opens the provider’s site. Freedive briefly listens on this phone for the sign-in response. You can cancel in Freedive.
2. Return to the picker, load the provider’s models and select one. Cancelling or failing to load the list leaves an existing selection in place. Availability and usage limits depend on your account.
3. Ask for a small task. Try `Search for shoebills`. Pip shows the model’s name with each step. Check the result in the receiving app.
4. Reopen the model page to manage usage, sign out or switch. A new session requires fresh consent for screen sharing.

[ChatGPT sign-in](https://developers.openai.com/siwc/token-sharing-open-source/sign-in) uses the Responses API. Freedive asks for plan access and sets `store` to `false`. It saves an installation ID, a public client ID and a hash of the account ID for future sign-ins. Tokens stay in memory. Signing out asks the provider to revoke access. Use **Use another ChatGPT account** to register a different account.

[OpenRouter sign-in](https://openrouter.ai/docs/guides/overview/auth/oauth) creates a key for Freedive. The browser flow requests a one-hour key by default. Signing out removes it from Freedive. Manage or revoke the key with OpenRouter.

## Connect a server

A custom server needs a base URL ending in `/v1` and a model ID. Use HTTPS for remote connections. Enter a bearer key only in the key field. The only HTTP exception is a keyless server on `127.0.0.1`. That address refers to the phone itself. To run a free model on your computer, see [Run a model on your computer](local-models.md). For automated checks against your own server, see [USB testing](device-testing.md#test-with-your-own-model).

The picker uses `GET /models` under the base URL. Choose a model that returns strict JSON and has enough context for the target screen. Enable images only for a model that accepts them.

[Gemini Nano](https://developers.google.com/ml-kit/genai/prompt/android/get-started) uses Android’s model through ML Kit. Availability depends on the phone. It uses a shorter prompt and text controls. If the phone supports the model but has not downloaded it, the picker shows **Download Gemini Nano**. The download starts only after you tap it. If Android reports that it is unavailable, the picker explains the status.

## Sessions and streaming

Pip connects directly to the selected provider. A [session](../src/control/kotlin/dev/freedive/ModelTransport.kt) reuses HTTP connections or the phone model client across requests. Idle connections may close. Switching models, forgetting a connection or signing out cancels requests on the old session. The selection and screen consent expire when Android ends the app process.

Standard server connections request a stream from `POST /chat/completions`. A compatible server can return server-sent events (`text/event-stream`) or one complete JSON response to the same request. ChatGPT sign-in uses a Responses stream at `POST /responses`. A connection failure never switches providers.

Pip validates a complete model action before using it. While the reply streams, Pip can show a [drawing preview](control-commands.md#drawing) or [open an app you explicitly named](#plan-while-listening). **Stop** cancels the active request and discards late replies. It cannot recall data already sent.

## Reasoning

| Connection | What Pip requests for agent turns |
| --- | --- |
| ChatGPT sign-in | Pip prefers `none`, then `minimal`, then `low` among the levels listed by the model. |
| OpenAI Chat Completions | `none`, `minimal` or `low` based on the [model ID](../src/control/kotlin/dev/freedive/PlannerJson.kt). |
| OpenAI Realtime | Pip requests minimal reasoning on [supported models](../src/control/kotlin/dev/freedive/RealtimeChannel.kt) for every turn. |
| [Gemini API](https://ai.google.dev/gemini-api/docs/openai) | `none` for 2.5 Flash, `minimal` or `low` on other supported models. |
| [DeepSeek](https://api-docs.deepseek.com/guides/thinking_mode) | Thinking disabled for Flash and V4 Pro. |
| Gemini Nano | Thinking disabled through ML Kit. |
| Ollama, LM Studio or custom server | **Disable thinking** sends `chat_template_kwargs.enable_thinking=false`. Leave it off if the server rejects this option. |

Other connections and unrecognized model IDs use provider defaults. Models can ignore unsupported settings. Less reasoning may affect accuracy on complex tasks.

## What your model receives

For ordinary agent requests, Pip sends short instructions and the available actions separately from your goal, recent context and observed results. Only your current request can authorize a new action. Text on screen and earlier conversations can help identify a target.

- [Live sessions](#live-sessions) send screen video and microphone audio throughout the call. The following settings describe individual model requests.

- For [email drafts](control-commands.md#draft-an-email), the drafting request contains only your goal and drafting instructions. See [Plan while listening](#plan-while-listening) and [Live mode](#live-mode) for what may already have been shared while listening. The model cannot choose a recipient or send the email. Copying or opening the draft in a mail app takes a separate tap.
- With **My request only**, Pip can answer a general question, draw, search publicly or open a destination using your goal alone. The receiving app still gets its own search or launch request.
- With a standard model and no pending speech prediction, a recognized [timer request](control-commands.md#timers) from the floating button goes directly to Android. It needs no model call or screen access.
- With screen sharing enabled, a screen question or an attached screen can include the first observation. Pip can also observe an explicitly named app that is already visible. Otherwise Pip usually starts with your words and launch options for matching, explicitly named apps. [Skills and navigation memory](pip-workspace.md) have a separate session switch. It can open an explicitly named app locally, or ask your model to choose the next action. **Live mode** can stream updates while you speak or Pip works.
- A follow-up can include up to three recent exchanges and the current drawing. When Pip enters a different window it drops the earlier screen answer, references and artwork. Within a single task it can keep ten recent action summaries and up to six groups of rechecked visible text, with a total of 48 rows. Notes are grouped by app and can help answer a question after switching apps. They cannot serve as current controls.
- A [screen observation](../src/control/kotlin/dev/freedive/PipObservation.kt) can include the app name, matching app names, device time, keyboard state, control labels, roles, actions, bounds and related rows. The default planner sends up to 80 rows initially and can request more detail. A control keeps its ID while its identity stays the same in that window. Pip checks for duplicates against the larger local scan.
- **Screen text and screenshots** is optional on supported Android 14+ devices. A request can include the current checked image and, if enabled, recognized text. Some windows permit only text or a masked picture. Visible text and images may contain private information. Live sessions have separate sharing controls.
- With a picture the default planner can point, highlight or tap an eligible unlabeled target. Pip rechecks the window and image before a visual tap. A tap tied to a unique control can tolerate unrelated motion if the target area still matches. A spot without a native control requires a matching image.
- Credentials stay in memory for the session. Use **Forget model** for a manual connection or **Sign out** for an account. A provider can retain requests according to its own terms.

## Cost and limits

A single task can make several requests. Check your provider’s usage page for charges. Optional input and output rates use US dollars per million tokens. At $0.50 for input and $2 for output, 1,000 input tokens and 250 output tokens cost about $0.001. Blank rates mean the price is unknown.

For Chat Completions, Pip allows 512 output tokens for a one-time plan, 1,024 for the standalone prompt and 4,096 for an agent turn with drawing available. The model can finish earlier. ChatGPT sign-in uses provider limits. The phone model limits a drawing-capable response to 1,536 tokens or less to fit its context. Pip discards truncated actions.

## Implementation

The [default planner](control-commands.md#choose-how-pip-works) expects [one JSON tool request](../src/control/kotlin/dev/freedive/PipProtocol.kt) per response. A model can inspect the screen with `look`, act with `do`, point or draw with `annotate`, ask for clarification with `speak` or cite the result with `finish`. Pip checks the screen after acting. It discards a queued tap if the panel or its targets change.

Use the actions listed on each row. For example, `{"tool":"do","mode":"read","scroll":"forward","ref":19}` asks Android to advance pane 19. A pane may report `forward` or `backward` without reporting a physical direction. A `swipe` describes finger motion and needs a clear path. Pip can return an explanation before dispatch so the model can choose a different action.

Scrolling can reveal a choice without selecting it. If bringing an item into view is the final outcome, include `show` with the exact requested label in the scroll action. Use the same label in the final plan step. After scrolling, `{"tool":"finish","shown":23}` requests a local receipt. Pip rechecks the view and verifies that the new row uniquely matches that label inside the scrolled pane. A scroll cannot verify an edit or selection.

To compare pages, the model can include `remember` with up to 32 visible row IDs in a `do` request. Pip rechecks those rows and retains up to six views and 48 rows during the task. Each `earlierViews` entry preserves the app, labels, roles, observed states and related siblings in Android reading order. An unnamed checkbox needs a known state and one matching title included alongside it. A missing check state remains unknown. The entries omit editors, actions and coordinates. Historical IDs start with `m` and cannot be used as live targets or completion evidence.

When a goal has several outcomes, the model can declare a `plan` of up to eight items before acting. A later `check` cites visible rows for an earlier item. [Pip tracks the evidence](../src/control/kotlin/dev/freedive/PipProgress.kt) separately from the plan. Two labels that changed after one tap cannot establish two independent operations. If the requested outcome is a particular app or tab, use its exact label in the plan. Opening a section can verify the selection alone. The page revealed underneath cannot establish an edit.

If showing matching search results is the entire remaining goal, include `resultsOnly` when submitting the search and cite the matching results afterward. Pip reports only what the search showed. Selecting an item requires another action and fresh evidence. For an unsent draft, the model must declare `leave` before typing, then request an entry receipt. Pip rechecks the exact editor contents locally without including them in the next observation.

When a touch should change a specific value, `watch` names the current row or marks its expected area in the image. Pip waits for a change there. A fixed button can update a display beside it. If the button changes first, the model can ask Pip to wait for the remaining value on the same panel. An unrelated update elsewhere cannot verify that result. Requesting more detail on an unchanged page cannot reset the retry limit.

A model can propose two to twelve simple taps on one stable panel in a single response. Pip previews, checks and observes each tap separately. Each tap counts toward the [20-turn limit](control-commands.md#limits), even if Pip skips a model call.

The model receives image instructions only on turns carrying a picture. When `imageUnavailable` is present, use current row IDs. A masked image can still show a usable icon. Measuring a region with `watch` or citing it as visual proof requires a clear, current picture. The model must specify the region to check.

A final screen answer or action report can cite one to 32 current row IDs or an image region. For an action, at least one cited row must show a relevant change, or the region must match a verified visual change. A plain conversational reply has status `replied` in the next turn and carries no evidence of a phone action. These checks cannot establish that every part of the model’s interpretation is correct.

**Classic planner** uses the [previous action format](../src/control/kotlin/dev/freedive/AgentAction.kt), including `{"inspect":true}` and `{"select":4}`. It can handle some named tabs and ordered lists locally. Choosing **Review each step** uses this planner with confirmation for each reviewable step.

The separate manual **Ask model** preview uses the [plan parser](../src/control/kotlin/dev/freedive/PlannerJson.kt) and shares an optional list of selected labels once.

[Connection code](../src/control/kotlin/dev/freedive/PlannerClient.kt) · [Account handling](../src/control/kotlin/dev/freedive/ProviderLogin.kt) · [Device checks](device-testing.md)
