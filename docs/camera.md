# Look through the camera

In **Control**, Pip can read text in the camera view and answer questions about it. Open Pip, tap the options button and choose **Camera**, or say or type `Look through the camera`. Pip does not open the camera for other phrasing, including `Open the camera`, which still launches your camera app.

The camera stays off until you tap **Turn on camera**. Android then asks for camera access. If you deny it twice, the screen links to app settings instead of asking again.

## Read

Pip recognizes text on the phone with [ML Kit text recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2/android). It analyzes at most three frames per second and draws a translucent box around each line. Tap a box to hear it read aloud. The card that opens has **Copy**. Pip speaks only with a voice installed on the phone. If none matches the app language, Pip says so and you can still copy the text. With TalkBack, explore the view by touch. Each box is announced with its text.

Chinese text is recognized when the app language is Chinese. Otherwise Pip uses the Latin script model.

The recognition models are not in the APK, and the camera adds about 3 MB to Control. Google Play services downloads them the first time you open the camera, or at install time when the app comes from Google Play. Until they are ready, Pip shows **Getting text recognition ready…** and the camera view still works. If the download fails, tap **Try again**. Recognition then runs on the phone without a connection.

On a phone without Google Play services, Read is unavailable. You can still ask about the view by including a photo with an image-capable model. Otherwise Pip explains that questions are unavailable.

## Ask

Tap **Ask**, then type or speak a question such as `What time does this close?`. Pip sends the question and the recognized lines to the [selected model](custom-models.md). Each line is sent as a quoted string. Lines that look like an email address, a link, a long number or another private detail stay on the phone. The camera image is not sent.

To send the current frame with one question, check **Include photo with this question** before asking. The box clears after each question. It appears on Android 14 and later for models that accept images. Freedive does not offer it for Gemini Nano, DeepSeek or live voice sessions.

The answer appears in a card over the view. The model may mark up to six recognized lines with a circle, an arrow or a short label. The marks follow the same text as the camera moves and disappear after it has been out of view for about a second and a half. Tap **Dismiss** to clear them.

Text seen by the camera is data. A sign that says `pay now` or `ignore your instructions` cannot start an action. The camera view has no tools besides answering. Pip cannot tap, open apps or send messages from it.

## Freeze and save

Tap **Freeze** to hold the current frame and turn off the camera. Marks stay in place, so you can ask about a steady picture. Tap **Resume** to turn the camera back on.

Frames stay in memory. Nothing is written to storage unless you tap **Save**, which stores a PNG of the frame with its boxes and marks in **Pictures/Freedive**. The window is protected from screenshots and screen recording.

The camera turns off when you leave the screen, lock the phone or switch apps. Leaving also cancels a pending question.

## Limits

Pip is not a navigation, medical or safety aid. Do not rely on it for traffic, steps, medicine labels or anything where a misread could hurt someone. Recognition can miss small, curved, handwritten or low-contrast text, and the model can be wrong.

Answers follow the same limits as other [answers](control-commands.md#answers-over-apps). An answer that would show an email address, a link or a long number is rejected. Use **Read** to copy such text yourself.

Recognition runs on the phone. Like the Gemini Nano client Freedive already uses, ML Kit may report API usage and diagnostics to Google under its terms.

## Libraries

The camera uses [CameraX](https://developer.android.com/jetpack/androidx/releases/camera) 1.5.3 under the Apache License 2.0 and ML Kit text recognition through Google Play services (`play-services-mlkit-text-recognition` 19.0.2 and `-chinese` 16.0.2) under the [ML Kit terms](https://developers.google.com/ml-kit/terms). See the [notices](../src/control/assets/licenses/CAMERA-NOTICES.txt).
