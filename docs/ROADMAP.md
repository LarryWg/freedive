# What to verify before a stable release

Review the [device evidence](device-testing.md) and use the [evaluation protocol](RESEARCH.md#evaluation-protocol) for repeatable comparisons.

- Install a production-signed build over its predecessor on physical devices. Cover Android 12, a current Pixel and a mid-range phone from another manufacturer. Check larger text, right-to-left input and rotation.
- Exercise ChatGPT and OpenRouter with dedicated test accounts, including revocation and account switching. Test Gemini Nano on phones that report it ready and unavailable. Compare the same tasks with and without optional screenshots.
- Repeat requests across idle connections, model switches and interrupted streams. Check single-response JSON servers and providers that reject reasoning options. Stop during token refresh and confirm a late reply cannot start an action.
- Change a target during preview and while the model is responding. Check that Pip stops on a verification screen. Try answer cards beside a selected row with a floating keyboard, large text and TalkBack.
- Record speech recognition through a physical microphone in a silent room and with background noise. Check missing language packs, mistaken transcripts and interruption during a slow request.
- Interrupt a drawing mid-stream and test a final reply that disagrees with the preview. Confirm neither can be saved or sent to another app. On an approved canvas, check that a floating keyboard, a moved canvas or Stop prevents the next stroke.
- Measure completion rate, false success, time to first action and cancellation latency across repeated runs. Report battery and thermal behavior during sustained use.
- Review the [distribution path](ANDROID.md#publish-an-update) for each Android build before making it available to a broader audience.
