# PDFixer

A dummy-proof Android app for cleaning PDFs. Users never need regex, sed, or scripts. Every cleanup is a button, a plain-English request, or a familiar Find & Replace action.

**Kotlin · Jetpack Compose · MVVM · minSdk 26 · targetSdk 35**

## Download the APK from GitHub Actions

1. Open the [Actions](https://github.com/justfukkinoff-oss/PDFixer/actions) tab on GitHub.
2. Select the latest green **Android APK** run.
3. Download the artifact named `pdfixer-debug-apk-<run number>`.
4. Unzip it and install `app-debug.apk` on an Android 8.0+ phone or tablet. Allow "install unknown apps" for your browser or file manager if Android asks.

The workflow runs on every push, pull request, and manual dispatch. It runs all unit tests, builds the debug APK, and uploads it as an artifact. It uses JDK 17 and the checked-in Gradle wrapper.

## Build locally

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

You need JDK 17 and Android SDK platform 35 with build-tools 35.0.0. The debug build uses application ID `com.pdfixer.app.debug`.

## The four-stage pipeline

1. **Flatten** — Import any PDF with the system file picker (SAF OpenDocument). PDFixer copies it to private storage and rasterizes each page with `PdfRenderer` at 200–300 DPI. The original text layer is discarded, so broken text can never leak into the new file.
2. **Read text** — On-device ML Kit text recognition runs page by page. Each line is stored with its text, a normalized bounding box (0..1 from the top-left), and the page pixel size. To swap OCR engines, implement [`OcrEngine`](app/src/main/java/com/pdfixer/app/ocr/OcrEngine.kt) with Tesseract and return the same `OcrLine` data. The rest of the app does not change.
3. **Clean** — Edit pages with:
   - **AI Cleanup (optional BYOK)**: one-tap presets described below.
   - One-tap fixes for every page: **Fix Extra Spaces**, **Fix Line-Break Hyphens**, **Fix Encoding/Ligatures**, plus **Spellcheck highlights**, **Undo**, and **Redo**.
   - A selection menu: select text in any line, then **Replace on page**, **Replace in document**, or **Save as personal fix rule**.
   - **Find & Replace** with Match case, Whole word, live match counts, and an optional collapsed regex switch.
   - **AI Cleanup (optional BYOK)**: one-tap presets. Page-image presets (clean OCR text, fix OCR misreads, fix names and numbers) send each page image plus its OCR text. Text presets (remove headers/footers/page numbers, join line numbers, fix spelling and punctuation, join hyphenated words, tidy spacing) send only the document text in one request sized to the selected model. A custom instruction box is also available. Every card states what it sends.
   - **Plain-English rule box**: common phrases map offline to fixed, reviewed Kotlin regex recipes. Unknown phrases get examples instead of an invented rule. Optional BYOK AI can turn harder instructions into rules or clean a hard page.
   - **Describe photo pages (optional AI)**: pick pages that are photos or diagrams, including pages with no OCR text. PDFixer sends the selected page images to a vision-capable provider, asks for a detailed description, and shows it in the Before/After preview. On apply, the description becomes editable text and exports as invisible searchable text over the unchanged page image. This helps text-only AI models and search tools understand mixed documents.
   - **Before/After preview**: every offline rule, saved rule, and AI suggestion opens a line-by-line diff. Nothing is applied until the user taps **Apply changes**. AI rules can also be saved to the personal library.
   - **Saved rules drawer**: toggle rules on/off, reorder them, preview one rule or all enabled rules, and import/export simple `s/find/replace/flags` rule-pack text files. Sed syntax stays in this advanced drawer; the main UI never asks for it.
4. **Export** — Always a **new file** through SAF CreateDocument:
   - **Searchable PDF**: flattened page JPEGs plus an invisible text layer (PDF text rendering mode `3 Tr`) positioned from the cleaned line boxes.
   - **Plain text (.txt)** and **Markdown (.md)**.

Drafts are saved automatically after edits and restored on the next launch. Progress is shown per page, and import/export can be cancelled.

## Rasterization trade-offs

Flattening removes the old text layer and gives one predictable visual source of truth. The cost is that the new PDF stores page images plus a new text layer, not vector text.

| DPI | A4-like page pixels | Trade-off |
| --- | --- | --- |
| 200 | ~1700 × 2200 | Smallest files and lowest memory use; small print is softer and OCR is less accurate. |
| 250 (default) | ~2125 × 2750 | Good balance for most documents, receipts, and letters. |
| 300 | ~2550 × 3300 | Sharpest small text and best OCR; largest files and highest memory use. |

Each page is rasterized, OCRed, and exported one at a time so every page bitmap is not held in memory at once. A very large page at high DPI can run out of memory; PDFixer reports this and asks for a lower DPI. Pages with tiny PDF dimensions are enlarged at the same aspect ratio to at least 1280 px on the long side and 64 px on the short side before OCR, so ML Kit's 32 px minimum does not reject compressed PDFs.

The new PDF's text layer uses standard Helvetica with WinAnsi encoding, so Latin text, numbers, and common punctuation stay searchable. Characters outside that set cannot be represented by this lightweight built-in font and may not search correctly.

## Non-destructive export

- PDFixer never writes to the imported document URI. It first copies the PDF into app-private storage.
- Every export uses `ActivityResultContracts.CreateDocument`, so Android asks where to put the new file. No storage permission is needed.
- The draft and personal rules live in app-private storage. "Start a new PDF" discards only the draft.
- The page image is always the visible content. If cleaned text is merged, split, or otherwise no longer matches the original line boxes, `OverlayLayout` falls back to wrapping the text into one clean column inside 5% page margins. The page image does not change, and the page shows a "Text layer: automatic layout" note.

## BYOK AI key safety

AI is optional and off by default. Offline phrases and one-tap fixes never send data anywhere. When the user taps an AI button:

- The endpoint must be `https://`. Redirects are disabled so the `Authorization` header cannot be forwarded to another host.
- The API key is encrypted with AES-256-GCM using a key held in **Android Keystore**. Only the IV and ciphertext are stored in SharedPreferences. The key is never put in Compose UI state, drafts, logs, or rule packs. Encrypted key storage is excluded from Android backup.
- The network client has no logging interceptor and errors never include the key.
- Requests stream directly from the phone to the endpoint chosen by the user (OpenAI-compatible chat completions, with presets for 11 providers and support for any custom endpoint). PDFixer has no server. Streaming shows live progress, and transient HTTP errors (429/5xx) and network failures retry with backoff.
- AI settings can load the provider's live model list and search it. Model limits from the list (context window, output limit, image support) are used to size requests, so a normal document is sent in one request when the model supports it. If a provider reports the input is too long or the reply was cut off, only that part is split and retried.
- Page-image cleanup presets and "Describe photo pages" send the selected page images and, for OCR cleanup, the page text to that provider. Text presets and the custom instruction send only the document text. Each card in the AI Cleanup dialog states what it sends. For rule requests, a text sample of up to three pages is sent. Users should only use a provider they trust with that content.
- All dialogs draw inside the main app window with the window's safe insets, and the review preview scrolls its content and its Cancel / Apply buttons, so no button hides behind the navigation bar.
- AI output is untrusted: rule patterns are length-limited, compiled, and rejected if invalid. Every result needs the user's approval in the Before/After preview.

## Tests

```bash
./gradlew testDebugUnitTest
```

The JVM tests cover:

- **Built-in cleanup buttons** — `CleanupEngineTest`: extra spaces, line-break hyphens (including box union and soft hyphens), encoding/ligatures, rule application, and line remapping.
- **Natural language to rule mapping** — `NaturalLanguageRulesTest`: fixed recipes, polite phrasing, dynamic quoted replacements that keep case, no-match suggestions.
- **Rule pack import/export** — `SedPackTest`: flags, escaping, alternate delimiters, backreferences, malformed lines, and round trips.
- **Bitmap-to-PDF coordinate scaling** — `CoordinateScalingTest`: pixel-to-normalized conversion, top-left to PDF bottom-left mapping, DPI sizes, round trips, and overlay fallback layout.
- **Photo descriptions** — `PhotoDescriptionsTest`: photo-page detection, appending descriptions without changing the image, and overlay fallback text.
- **AI model catalog** — `AiModelCatalogTest`: endpoint and model-list URLs, model list parsing (OpenAI, OpenRouter, Groq, Gemini, plain arrays), context and output estimates, chunk sizing, vision detection, and provider error detection.
- Plus `SearchablePdfWriterTest` (PDF objects, xref offsets, invisible text, encodings, txt/md export, previews), `FindReplaceEngineTest`, `AiRuleParserTest`, and `TextDiffTest`.

## Project layout

```
app/src/main/java/com/pdfixer/app/
  domain/model/      Draft, page, line, rule, preview, coordinate mapper
  engine/            Cleanup, find/replace, natural-language mapper, sed packs,
                     spellchecker, overlay layout, searchable PDF writer, AI parser
  ocr/               Pluggable OcrEngine + ML Kit implementation
  pdf/               PdfRenderer flattener + streaming PdfExporter
  data/              DraftStore (draft autosave and personal rules)
  security/          SecureKeyStore (Android Keystore AES-GCM)
  ui/                Compose screens, theme, MainViewModel
.github/workflows/android.yml   Tests + debug APK build + artifact upload
```

## Known limits

- ML Kit's bundled Latin text recognizer is used. Other scripts need a different `OcrEngine`.
- OCR quality depends on scan quality, skew, and DPI. The editor is designed to catch and fix mistakes, not to hide them.
- The PDF text layer does not change the visible page image. Text edits are for searching, copying, and text exports.
- Only the debug APK is built. Release signing and store packaging are not configured.
