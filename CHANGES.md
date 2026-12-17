# Changes

## Look, Arabic, motion and toolchain update

### The look of RimpyDroid

GitDrop is built from Android Views (RimpyDroid is Jetpack Compose), so the design is carried over rather than the code:
the same tokens, drawn with XML styles. Nothing about how the app works changed.

- **Colours:** RimpyDroid's neutral white and black surfaces, one accent for everything that can be tapped, black or white
  text on every container. The accent is GitDrop's blue from the logo, adjusted the way RimpyDroid's `ThemeColors` does it
  (contrast of at least 5.7 on white and 6.5 on black): `#0A60C8` in light, `#5497E8` in dark.
  To get RimpyDroid's black-and-white accent instead, change the six `primary…` / `secondaryContainer…` colours in
  `values/colors.xml` and `values-night/colors.xml`.
- **Light and dark:** new. The app follows the phone (`values-night/`). Every text/background pair passes WCAG AA in both.
- **Shapes:** pill buttons, 18 dp framed panels (a surface with a 1 dp outline, RimpyDroid's `AppPanel`), 6 dp outlined
  fields, 10 dp chips, 26 dp dialogs. Hairlines instead of shadows, a plain top bar with a 21 sp title.
- **First screen:** the droplet and the name on the page, instead of the navy banner. (The full logo has a white "Git" that
  needs a dark background, so it is not used on a light page.)
- **Building blocks:** `values/styles.xml` (text, buttons, fields, spinner, progress) and `drawable/`.

### Arabic and Persian, as in RimpyDroid

- `Bidi.kt` (ported): values inside a sentence are isolates, a translation that starts with a Latin word or a value is
  anchored. Extended to understand Android's `%s` / `%1$d` placeholders, not only `{0}`.
- `Msg.kt` + `Rtl.kt`: every shown text goes through `Context.tr(id, args…)` instead of `getString`. In a right-to-left
  language text values (repository, branch, path, size) become isolates; **digits stay 0–9** whatever the phone's language
  is (Android's own `getString(id, args)` writes Arabic-Indic digits in some Arabic locales and mixes them with the Latin
  ones in sizes). Sizes come from `FileSize.human` ("7.5 MB") instead of the system formatter, for the same reason.
- Text reads from its first letter and sits at the start edge (the right edge in Arabic), so a Latin repository name does
  not jump to the left edge of an Arabic screen. Done in the styles, and by `Rtl.prepare` for dialogs.
- Dialogs follow the app's language direction (a dialog window does not inherit the one picked in the app).
- Animations are mirrored: screens come in from the left in Arabic.
- Translation fix: 40 words in `values-ar` had the fathatan on the wrong letter (`رمزًا` → `رمزاً`), RimpyDroid's rule.
- New tests: `BidiTests`, `ArabicOrthographyTests`, `TranslationsTest` (every language has every text and the same
  `%s`/`%d` values; the `rtl` flag of a language agrees with its name; no Latin comma between Arabic words).

### Motion (`Motion.kt`, framework animations only)

- Screens slide in 28 dp from the side the next step lies on while they fade, and their blocks come up one after the
  other. Material 3's emphasized-decelerate curve, 220–380 ms.
- Buttons give when pressed (97 %) and spring back. The touch is never consumed.
- Status lines and progress bars appear and disappear smoothly (`LayoutTransition`), messages fade in, the upload bar
  glides between values, the review rows come in one after the other, dialogs fade and scale in.
- Everything follows Android's animation scale, so "remove animations" turns it all off.

### Toolchain

| | before | now |
|---|---|---|
| Android Gradle Plugin | 8.5.2 | 8.13.2 |
| Kotlin | 1.9.24 | 2.2.21 (`kotlinOptions` → `kotlin { compilerOptions }`) |
| Gradle (CI default) | 8.9 | 8.14.3 (AGP 8.13 needs 8.13+) |
| compileSdk / targetSdk | 34 / 34 | 36 / 35 |
| minSdk | 24 | 24 |
| JUnit | 4.13.2 | 4.13.2 (already the latest 4.x) |

The app itself still has no runtime dependencies. Lint no longer stops a release build.

Two things the newer toolchain is stricter about, already handled:
- `app/build.gradle.kts`: a bare `java.security.KeyStore` in a build script now resolves `java` to Gradle's `java { }`
  extension ("Unresolved reference: security"), so `File` and `KeyStore` are imported instead.
- `values/styles.xml`: a style named `GitDrop.Text` inherits from a style called `GitDrop` unless told otherwise, so it
  declares `parent=""`.

Downloads on a cold cache: the first build after a version bump has to fetch every new library, and Maven Central sometimes
answers a shared CI runner with `429 Too Many Requests`. `gradle.properties` makes Gradle try a download up to 8 times
(waiting 1, 2, 4 … seconds), and the Build step of `build-apk.yml` runs the build again (up to 4 builds) when, and only when,
its log shows such a network error. A real build error still fails at once.

Because the app now targets Android 15, it is drawn edge to edge there: `SystemBars.kt` keeps the pages clear of the
status bar, the navigation bar and the keyboard.

### Light/dark while the app is open

The manifest handles `uiMode` itself so that a theme switch cannot rebuild the screen and lose an upload. The screens
therefore keep the theme they were built in (`LanguageSettings.pinNightMode`), and rebuild at once only when nothing is in
progress (first screen, nothing typed), the way a language change does; otherwise the new theme comes the next time the
first screen is shown.
