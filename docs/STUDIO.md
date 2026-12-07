# Stillday Studio

Studio is a separately installable Android experiment for Today and Day plan. It starts with a sample semester and uses its own local app data under `dev.stillday.app.studio`. Open **More → Settings → Compare layouts** to switch between **Studio** and **Original** with the same data and theme.

Today follows the activity in progress. Drag over the model to turn it. Tap the model to lift it and reveal upcoming activities and the next meal. Tap beside the model to open the day carousel, then tap beside it again to advance or tap the model for task details. Double-tap to return to the live activity. The carousel also has previous, next and close controls for touch and accessibility.

**More → Day plan** opens the time strip from wake-up to the next wake-up. Tap or drag on the strip or tap a row to preview it, then open its details or choose work for its slot.

## Design references

Not Boring Weather puts a real-time, interactive scene in the foreground and lets the user reveal the data underneath. The studio’s writing on game feel describes immediate press feedback and motion with anticipation and follow-through. Stillday applies those principles to original models built from beveled surfaces, curved meshes, and 3D details. Dragging rotates actual geometry and changes how its surfaces catch the light. [Weather design notes](https://notbor.ing/product/weather) · [The art of game feel](https://notbor.ing/words/the-most-satisfying-checkbox)

Apple’s materials guidance describes a floating navigation layer and recommends regular glass for controls that need predictable contrast. The Android dock blurs the app content behind it on supported devices, with a tinted surface on older devices and under high contrast. Its direct manipulation, typography and material are implemented in Android. [Apple materials guidance](https://developer.apple.com/design/human-interface-guidelines/materials) · [Apple tab bar guidance](https://developer.apple.com/design/human-interface-guidelines/tab-bars)

Barlow Condensed Black and SemiBold give the activity and time the tall proportions of the reference. They ship under the SIL Open Font License. [Barlow source and metadata](https://github.com/google/fonts/tree/main/ofl/barlowcondensed) · [Bundled license](../app/src/studio/assets/Barlow-OFL.txt)

## Build and check

```powershell
.\gradlew.bat :app:assembleStudio
.\gradlew.bat "-PstilldayTestBuildType=studio" :app:testStudioUnitTest :app:lintStudio :app:connectedStudioAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=dev.stillday.app.StudioUiTest
```

The debug-signed APK is at `app/build/outputs/apk/studio/app-studio.apk`. Screenshots and test timings can be captured with the additional Gradle option `-Pandroid.testInstrumentationRunnerArguments.capture=1`. The capture fixture uses the same demo day at 11:45 AM for both layouts.

## Scene artwork

The Today models are authored in [StudioMeshes](../app/src/studio/java/dev/stillday/app/ui/StudioMeshes.kt) and lit at runtime in OpenGL ES. Day plan and the compatibility view use the transparent miniatures generated using the built-in ImageGen tool and packaged as 12 WebP cutouts in [drawable-nodpi](../app/src/studio/res/drawable-nodpi/).

<details>
<summary>ImageGen prompt</summary>

> One original 3 by 4 sprite atlas for a miniature campus day. Transparent background. Exactly 3 equal columns and 4 equal rows, centered isolated groups with wide transparent gutters in each perfectly equal cell. No labels, letters, captions, frames, people or text. Orthographic three-quarter product photography of beautifully designed tactile miniatures, graphite, warm porcelain, satin aluminium, painted enamel details. Soft warm key light from upper left, dark soft occlusion on contact, each grouping tied together by a low rounded slab, same camera angle everywhere, wide compositions. Row 1 left: cobalt-blue analog oscilloscope with green trace, yellow dial and looped test leads; center: vermilion red cafeteria tray, lifted domed metal lid above rice and vegetables, spoon and water glass; right: open sage green spiral notebook with pencil, paper and folded bookmark. Row 2 left: teal lecture blackboard with chalk diagrams and a wooden lecturer desk; center: folded mauve woven prayer mat and an arched window miniature, no religious text or people; right: amber architect workbench with model house and metal ruler. Row 3 left: exam clipboard and coral mechanical pencil with analog desk clock; center: olive travel suitcase and small campus bus; right: sand fabric laundry basket and folded blue towels. Row 4 left: midnight-blue bed with ivory pillow and brass bedside lamp; center: a rust and cream lounge chair with tea cup on side table; right: mustard canvas backpack, closed notebook and keys. Clear recognisable silhouettes. High craft and playful, strong graphic forms. No clip art, no glossy emoji look. All 12 cells exactly aligned and separate. Portrait atlas aspect 3:4.

</details>
