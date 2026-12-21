# PDFixer

A dummy-proof Android app for cleaning PDFs. PDFixer opens straight to a text editor. Upload a PDF, watch it split into pages and read by on-device OCR, edit the text with simple tools, fix it with your own AI model in a chat, check the text positions on the page preview, and export a new searchable PDF.

**Kotlin · Jetpack Compose · MVVM · minSdk 26 · targetSdk 35**

## Download the APK from GitHub Actions

1. Open the [Actions](https://github.com/justfukkinoff-oss/PDFixer/actions) tab on GitHub.
2. Select the latest green **Android APK** run.
3. Download the artifact named `pdfixer-debug-apk-<run number>`.
4. Unzip it and install `app-debug.apk` on an Android 8.0+ phone or tablet. Allow "install unknown apps" for your browser or file manager if Android asks.

The workflow runs on pushes to `main` and `PDFixer-Pro`, pull requests, and manual dispatch. It runs all unit tests, builds the debug APK, and uploads it as an artifact. It uses JDK 17 and the checked-in Gradle wrapper.

## Build locally

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

You need JDK 17 and Android SDK platform 35 with build-tools 35.0.0. The debug build uses application ID `com.pdfixer.app.debug`.

## How it works

1. **Upload** — The app opens directly to the text editor with an **Upload PDF** button in the center. Pick any PDF with the system file picker (SAF OpenDocument). PDFixer copies it to private storage and rasterizes each page with `PdfRenderer` at 200, 250, or 300 DPI (default 300). The original text layer is discarded, so broken text can never leak into the new file.
2. **Live import status** — A status bar at the top and a progress panel show each stage in real time: opening the PDF, converting page images, then OCR page by page with a page counter and line count. Import can be cancelled.
3. **OCR and boxes** — On-device ML Kit text recognition runs page by page on a background thread with a timeout. Blank or low-contrast pages get a contrast-enhanced retry and a 1.5x upscale retry before they are reported as blank. Every line stores its text, a normalized bounding box (0..1 from the top-left), and the page pixel size. Line boxes come from ML Kit word boxes. When text edits change the line count, `LineLayout` places new boxes in reading order with realistic line heights instead of squeezing all text into one box.
4. **Edit** — When OCR finishes, the text loads into the editor. The bottom quick-access toolbar holds:
   - **Undo** and **Redo** with text snapshots, including box moves.
   - **Find & Replace** with live match counts, replace first or all, match case, whole word, and an optional regex mode.
   - **Spellcheck**, which shows a suspect-word count.
   - **Spaces**, which removes extra spaces.
   - **Tools**: join line-break hyphens, fix ligatures and encoding, and remove empty lines.
   - **Fix with AI** (optional, bring your own key).
   - **Preview & Export**.
5. **Fix with AI** — A chat-style screen shows your instruction, the model's streaming reply, and any thinking text the provider reports (thinking is never written into the document). Corrected text streams straight into the editor and is saved as it arrives. The document is sent in parts that follow whole pages. If a call stops or fails, completed parts stay in the editor and are saved in the draft, and **Retry remaining** sends only the parts that are not done yet. A reply that drops or changes page markers, or wipes page text, is rejected; too-large or cut-off parts are split in half and retried automatically. OCR text edits stay disabled while the AI runs, and manual edits made while paused are used when you retry.
6. **Check text positions** — When the AI fix completes, a page preview opens automatically (it is also available from **Preview & Export**). The page image is shown with a shaded box for every text line. Tap a box to select it, drag it to move it, or drag its corner dot to resize it. This matters for searching, highlighting, and redaction on the finished PDF. **Reset page** spreads the boxes again, and the page can be changed with the arrows.
7. **Export** — Always a **new file** through SAF CreateDocument:
   - **Searchable PDF**: page JPEGs plus an invisible text layer (PDF text rendering mode `3 Tr`) placed from the line boxes.
   - **Plain text (.txt)** and **Markdown (.md)**.

Drafts are saved automatically while you type, while the AI streams, and when box edits end. They are restored on the next launch, including the AI session, so a retry after closing the app still sends only the remaining parts.

## Themes

PDFixer follows Material 3 with a modern black, gray, blue, and cyan palette. The theme menu in the top bar has **Dark**, **Light**, and **Follow system**. Dark is the default. The choice is saved on the device.

## Rasterization trade-offs

Flattening removes the old text layer and gives one predictable visual source of truth. The cost is that the new PDF stores page images plus a new text layer, not vector text.

| DPI | A4-like page pixels | Trade-off |
| --- | --- | --- |
| 200 | ~1700 × 2200 | Smallest files and lowest memory use; small print is softer and OCR is less accurate. |
| 250 | ~2125 × 2750 | Good balance for most documents, receipts, and letters. |
| 300 (default) | ~2550 × 3300 | Sharpest small text and best OCR; largest files and highest memory use. |

Each page is rasterized, OCRed, and exported one at a time so every page bitmap is not held in memory at once. A very large page at high DPI can run out of memory; PDFixer reports this and suggests a lower DPI. Pages with tiny PDF dimensions are enlarged at the same aspect ratio to at least 1280 px on the long side and 64 px on the short side before OCR, so ML Kit's 32 px minimum does not reject compressed PDFs.

The new PDF's text layer uses standard Helvetica with WinAnsi encoding, so Latin text, numbers, and common punctuation stay searchable. Characters outside that set cannot be represented by this lightweight built-in font and may not search correctly.

## Non-destructive export

- PDFixer never writes to the imported document URI. It first copies the PDF into app-private storage.
- Every export uses `ActivityResultContracts.CreateDocument`, so Android asks where to put the new file. No storage permission is needed.
- The draft, AI key, and theme choice live in app-private storage. **Upload new PDF** or **Close document** discards only the draft.
- The page image is always the visible content. Text boxes edited in the preview are used directly. If a page's boxes are missing or unusable, `OverlayLayout` falls back to wrapping the text into one clean column inside 5% page margins. The page image does not change.

## BYOK AI key safety

AI is optional and off by default. Manual editing, OCR, spellcheck, and export never send data anywhere. When the user starts an AI fix:

- The endpoint must be `https://`. Redirects are disabled so the `Authorization` header cannot be forwarded to another host.
- The API key is encrypted with AES-256-GCM using a key held in **Android Keystore**. Only the IV and ciphertext are stored in SharedPreferences. The key is never put in Compose UI state, drafts, logs, or rule packs. Encrypted key storage is excluded from Android backup.
- The network client has no logging interceptor and errors never include the key.
- Requests stream directly from the phone to the endpoint chosen by the user (OpenAI-compatible chat completions, with presets for 11 providers and support for any custom endpoint). PDFixer has no server. Streaming uses server-sent events, and transient HTTP errors (429/5xx) and network failures retry with backoff.
- AI settings can load the provider's live model list and search it. Model limits from the list (context window, output limit) are used to size each part, so a document that fits is sent in fewer requests. If a provider reports the input is too long, the reply was cut off, or the reply skips page text, only that part is split and retried.
- Only the document text goes to the provider for **Fix with AI**. Page images stay on the device.
- AI output is untrusted. Replies are checked for missing page markers and missing page text before they are applied. Bad replies are reverted, never kept.

## Tests

```bash
./gradlew testDebugUnitTest
```

The JVM tests cover:

- **Built-in cleanup buttons** — `CleanupEngineTest`: extra spaces, line-break hyphens (including box union and soft hyphens), encoding/ligatures, rule application, and line remapping.
- **Line layout and box editing** — `LineLayoutTest`: auto-placed box order, page bounds, line height, and box move/resize limits.
- **Document text, streaming, and resume** — `DocumentTextCodecTest` and `DocumentTextStreamingTest`: page markers, page-section chunking, partial streaming into the editor, replacing only target pages, rejecting changed or missing markers, and splitting parts.
- **Find & replace** — `FindReplaceEngineTest`: plain, match case, whole word, regex, replace all, and replace first.
- **Bitmap-to-PDF coordinate scaling** — `CoordinateScalingTest`: pixel-to-normalized conversion, top-left to PDF bottom-left mapping, DPI sizes, round trips, and overlay fallback.
- **Photo descriptions** — `PhotoDescriptionsTest`: photo-page detection, appending descriptions without changing the image, and separate boxes.
- **AI model catalog** — `AiModelCatalogTest`: endpoint and model-list URLs, model list parsing, context and output estimates, chunk sizing, and provider error detection.
- Plus `AiRuleParserTest`, `NaturalLanguageRulesTest`, `SedPackTest`, `SearchablePdfWriterTest`, `TextDiffTest`, and `OcrLineMergerTest`.

## Project layout

```
app/src/main/java/com/pdfixer/app/
  domain/model/      Draft, page, line, AI session, theme and tool enums, coordinate mapper
  engine/            Cleanup, line layout and box editing, document text codec,
                     find/replace, spellchecker, overlay layout, searchable PDF writer, AI parser
  ocr/               Pluggable OcrEngine + ML Kit implementation + image ops
  pdf/               PdfRenderer flattener + streaming PdfExporter
  data/              DraftStore (versioned draft autosave)
  security/          SecureKeyStore (Android Keystore AES-GCM)
  ui/                Editor screen, AI chat overlay, box preview, theme, MainViewModel
.github/workflows/android.yml   Tests + debug APK build + artifact upload
```

## Known limits

- ML Kit's bundled Latin text recognizer is used. Other scripts need a different `OcrEngine`.
- OCR quality depends on scan quality, skew, and DPI. The editor is designed to catch and fix mistakes, not to hide them.
- The PDF text layer does not change the visible page image. Text edits are for searching, copying, and text exports.
- The spellchecker uses a bundled word list, so names, addresses, and legal terms are often counted as suspects.
- Only the debug APK is built. Release signing and store packaging are not configured.
