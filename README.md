# PDFixer

A dummy-proof Android app for cleaning PDFs. PDFixer opens straight to a text editor. Upload a PDF, watch it split into pages and read (text-layer reuse for PDFixer exports, on-device OCR for other PDFs), edit the text with simple tools, fix it with your own AI model in a chat (a provider API or a downloaded local GGUF model), check the text positions on the page preview, and export a new searchable PDF.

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

You need JDK 17, Android SDK platform 35 with build-tools 35.0.0, Android NDK `27.2.12479018`, and CMake `3.22.1`. The local model engine uses llama.cpp `v1.2.0`, which CMake fetches and builds for `arm64-v8a` and `x86_64` during the Gradle build. The debug build uses application ID `com.pdfixer.app.debug`.

## How it works

1. **Upload** — The app opens directly to the text editor with an **Upload PDF** button in the center. Pick any PDF with the system file picker (SAF OpenDocument). PDFixer copies it to private storage and rasterizes each page with `PdfRenderer` at 200, 250, or 300 DPI (default 300). For a PDF that PDFixer exported itself, the embedded text layer is read back with its word boxes, so OCR does not run. For any other PDF, the old text layer is discarded and on-device OCR reads the page images, so broken text can never leak into the new file.
2. **Live import status** — A status bar at the top and a progress panel show each stage in real time: opening the PDF, converting page images, then reading the text page by page (from the text layer or with OCR) with a page counter and line count. Import can be cancelled.
3. **OCR and boxes** — On-device ML Kit text recognition runs page by page on a background thread with a timeout when the PDF has no PDFixer text layer. Blank or low-contrast pages get a contrast-enhanced retry and a 1.5x upscale retry before they are reported as blank. Every line stores its text, a normalized bounding box (0..1 from the top-left), and the page pixel size. Every line and every ML Kit word also keep their 4-vertex `cornerPoints` (clockwise from top-left) and a rotation helper (`rotationRadians` / `rotationDegrees` from the top edge), so skewed scans keep their real tilt. The exporter places each word at its own box, so search hits and highlights land on the real word even when a line number and body text share one OCR line with a wide gap between them. The OCR model is released as soon as the import finishes. When text edits change the line count, `LineLayout` keeps the old box of every line that still matches an old line and places new or rewritten lines between their nearest matched neighbours. Removing a header or footer therefore leaves the text below on its original lines, and pages with all lines removed export with no text overlay and no error.
4. **Edit** — When OCR finishes, the text loads into the editor. The bottom quick-access toolbar holds:
   - **Undo** and **Redo** with text snapshots, including box moves.
   - **Find & Replace** with live match counts, replace first or all, match case, whole word, and an optional regex mode.
   - **Spellcheck**, which shows a suspect-word count.
   - **Spaces**, which removes extra spaces.
   - **Tools**: join line-break hyphens, fix ligatures and encoding, and remove empty lines.
   - **Fix with AI** (optional, bring your own key).
   - **Preview & Export**.
5. **Fix with AI** — A chat-style screen shows your instruction, the model's streaming reply, and any thinking text the provider reports (thinking is never written into the document). Text fixes can use a provider API with your own key or a **local GGUF model** that runs on the phone with no key and no network. Local models download inside AI settings from HuggingFace (public single-file GGUF repositories) or the Ollama registry (single-file models such as `qwen3:1.7b`), stay in app storage, and can be switched or deleted at any time. Local text fixes use a 4,096-token context and at most 2,048 answer tokens per part, so long pages are split into more parts automatically. There is one **Fix OCR text** quick fix. It loads a complete correction prompt into the prompt box; you can edit it or add your own tasks before you send. Corrected text streams straight into the editor and is saved as it arrives. The document is sent in parts that follow whole pages. If a call stops or fails, completed parts stay in the editor and are saved in the draft, and **Retry remaining** sends only the parts that are not done yet. A reply that drops or changes page markers, or wipes page text, is rejected; too-large or cut-off parts are split in half and retried automatically. OCR text edits stay disabled while the AI runs, and manual edits made while paused are used when you retry.
   - **Keeps running in the background** — Import, export, AI fixes, and photo descriptions run in a process-wide session with a foreground data-sync service and a progress notification. Closing the chat, switching screens, or opening another app does not drop the AI connection. The work survives activity recreation, and the notification tap returns to the app.
   - **Reasoning level** — AI settings has a **Reasoning level**: Model default, Off, Low, Medium, or High. OpenRouter calls send the unified `reasoning` object: models with effort levels (for example GLM 5.3) get `reasoning.effort` mapped to the levels they accept, and models that only take a thinking budget (for example Nemotron 3 Nano Omni) get `reasoning.max_tokens` of 512, 2,048, or 8,192 tokens, or `reasoning.enabled: false` for Off. Other providers get top-level `reasoning_effort`, with OpenAI, Gemini, Anthropic, and GLM 5.3 rules kept. Models that always think and accept no level or budget (for example Flint 1.1) are left at their default, and AI settings says so. Every field is removed and retried if a provider answers HTTP 400 for it. If a model spends the whole reply limit on reasoning with no answer, the error now tells you to lower the reasoning level.
   - **Finish choice** — When all AI steps finish, a dialog asks **Return to editor** or **Export PDF**. Export opens the text-position preview so you can check the boxes before creating the new PDF.
6. **Describe photos and diagrams (vision model)** — Pages with little or no OCR text show a photo hint banner after import, and **Describe photos with AI** is always in the chat and the top menu. A page picker shows thumbnails, pre-selects likely photo or diagram pages, and lets you edit the description prompt. Only the chosen page images go to the **photo description model** in AI settings. Photo descriptions always use a provider API. They can use the same provider and key as text fixes, or a different provider endpoint with its own key, while text fixes run on a local GGUF model or on another provider. Each finished description is appended under its page as searchable text and saved at once. Retry sends only the pages that are not described yet.
7. **Check text positions** — The preview opens from **Preview & Export** or from the finish dialog. The page image is shown with a shaded box for every text line. A skewed line is drawn as its rotated polygon from the OCR `cornerPoints`, and taps use polygon containment, so a tap selects the box under the finger and not a neighbour from its axis-aligned bounds. Pinch with two fingers or use the **− / + / Fit** zoom controls and two-finger pan to zoom in up to 5x for precise edits. Tap a box to select it. Drag a box to move it, or drag the corner dot to change its height; a tilted box keeps its angle and its word boxes follow it. For straight boxes, side edges stay locked to the page margins. The page can be changed with the arrows. Text edits never move boxes: every word keeps the box of the word it edits or replaces in the scan, on every page, with no switch and no layout fallback. This keeps search hits, highlights, and redaction masks on the real word in a legal transcript.
8. **Export** — Always a **new file** through SAF CreateDocument:
   - **Searchable PDF**: compressed page JPEGs plus a word-level invisible text layer (PDF text rendering mode `3 Tr`). Every word and line piece is placed with a full six-element PDF text matrix (`Tm [a b c d e f]`) built from its four corners, so rotated text keeps the scan's angle and the horizontal scale (`sx`) makes the text fit the original physical width. Page images are recompressed at export to at most 1100 px on the long side with JPEG quality 50, so large case files stay small enough to upload in bulk. The text layer is real PDF text and includes spaces between word pieces, so RAG apps and other text tools can read it without OCR. When a PDFixer export is uploaded back into PDFixer, `PdfTextLayerReader` reads the word corners, rotation, and text back and skips OCR; skewed words are grouped by their own baseline. Text edits keep every word on its own scan box word for word: a corrected word keeps the box of the OCR word it replaces, a split word is divided along its own box, joined words cover the boxes they were made from, and removed words leave no text. A line with no OCR word boxes stays on its line box or line quad and never gets invented word boxes. The line count can change freely; no box is ever moved to a new layout or column. Only text that is not in the scan at all, such as an added photo description or a brand new line, is stacked below the last anchored line.
   - **Plain text (.txt)** and **Markdown (.md)**.

Drafts are saved automatically while you type, while the AI streams, and when box edits end. They are restored on the next launch, including both AI sessions (text fixes and photo descriptions), so a retry after closing the app still sends only the remaining parts.

## Memory and speed

- OCR runs one page at a time, recycles each bitmap, and closes the ML Kit recognizer after the import so the editor does not keep the OCR model in memory. The contrast and upscale retries only run on small, low-DPI pages, so a 300 DPI page never becomes an ~80 MB bitmap.
- A PDFixer export uploaded again reads its embedded text layer directly: no OCR passes run, and the word boxes come back from the PDF itself.
- A memory cleanup runs after OCR, and import, AI fix, and photo description jobs catch out-of-memory errors and show a message instead of closing the app.
- Photo descriptions send a 1536 px RGB_565 JPEG. The page is sampled straight to that size and the full-resolution bitmap is never decoded for AI. The small JPEG goes into the same standard JSON request body as text fixes, so both paths share one tested request format.
- Local GGUF models are loaded once and kept in memory while the app process lives, so a fix with several parts does not reload the model file. Tokens stream back from llama.cpp as complete UTF-8 chunks, and Stop cancels the native loop between tokens. Large local models can still run out of phone memory; PDFixer shows a message and keeps the draft instead of closing. Downloads support resume after Stop and check for free space and the GGUF file header before a model is kept.
- The preview decodes one sampled RGB_565 page image at a time (about half the memory of ARGB_8888) and recycles it when the preview closes or the page changes.
- Draft saves stream JSON directly to the file and load through a buffered reader, so a large document does not build one giant string in memory.
- Finished AI parts drop their duplicate original and corrected text copies. Undo history is capped by total text size as well as step count.
- Spellcheck runs once per text change, not twice, and pauses while AI streams.

## Themes

PDFixer follows Material 3 with a modern black, gray, blue, and cyan palette. The theme menu in the top bar has **Dark**, **Light**, and **Follow system**. Dark is the default. The choice is saved on the device.

## Rasterization trade-offs

Flattening removes the old text layer and gives one predictable visual source of truth. The cost is that the new PDF stores page images plus a new text layer, not vector text. The one exception is a PDFixer export uploaded again: its text layer is read back and reused, so no new OCR runs.

| DPI | A4-like page pixels | Trade-off |
| --- | --- | --- |
| 200 | ~1700 × 2200 | Smallest files and lowest memory use; small print is softer and OCR is less accurate. |
| 250 | ~2125 × 2750 | Good balance for most documents, receipts, and letters. |
| 300 (default) | ~2550 × 3300 | Sharpest small text and best OCR; largest files and highest memory use. |

Each page is rasterized, OCRed, and exported one at a time so every page bitmap is not held in memory at once. A very large page at high DPI can run out of memory; PDFixer reports this and suggests a lower DPI. Pages with tiny PDF dimensions are enlarged at the same aspect ratio to at least 1280 px on the long side and 64 px on the short side before OCR, so ML Kit's 32 px minimum does not reject compressed PDFs.

Export compression is separate from import DPI. The stored page images stay sharp for OCR and preview, while the exported PDF embeds much smaller JPEG copies (long side at most 1100 px, quality 50). Moving or resizing a line box in the preview moves or scales its word boxes too, so search hits stay aligned.

The new PDF's text layer uses standard Helvetica with WinAnsi encoding, so Latin text, numbers, and common punctuation stay searchable. Characters outside that set cannot be represented by this lightweight built-in font and may not search correctly.

Boxes are aligned per page. Blank lines and empty boxes are skipped when the text layer is built, so removing repeated headers and footers never leaves an empty search box or an error. If a page is fully emptied, it is exported as its image only.

## Non-destructive export

- PDFixer never writes to the imported document URI. It first copies the PDF into app-private storage.
- Every export uses `ActivityResultContracts.CreateDocument`, so Android asks where to put the new file. No storage permission is needed.
- The draft, AI keys, local model files, and theme choice live in app-private storage. **Upload new PDF** or **Close document** discards only the draft.
- The page image is always the visible content. Text boxes edited in the preview are used directly. If a page's boxes are missing or unusable, `OverlayLayout` falls back to wrapping the text into one clean column inside 5% page margins. The page image does not change.

## BYOK AI key safety

AI is optional and off by default. Manual editing, OCR, spellcheck, and export never send data anywhere. When the user starts an AI fix:

- The endpoint must be `https://`. Redirects are disabled so the `Authorization` header cannot be forwarded to another host.
- Each API key (text provider and photo provider) is encrypted with AES-256-GCM using its own key held in **Android Keystore**. Only the IV and ciphertext are stored in SharedPreferences. Keys are never put in Compose UI state, drafts, logs, or rule packs. Encrypted key storage is excluded from Android backup.
- The network client has no logging interceptor and errors never include the key.
- Requests stream directly from the phone to the endpoint chosen by the user (OpenAI-compatible chat completions, with presets for 11 providers and support for any custom endpoint). PDFixer has no server. Streaming uses server-sent events, and transient HTTP errors (429/5xx) and network failures retry with backoff.
- AI settings can load the provider's live model list and search it. Model limits from the list (context window, output limit) are used to size each part, so a document that fits is sent in fewer requests. If a provider reports the input is too long, the reply was cut off, or the reply skips page text, only that part is split and retried.
- With a provider API, only the document text goes to that provider for **Fix with AI**. With a local GGUF model, the document text stays on the phone and is never sent to a provider. Page images stay on the device unless you use **Describe photos** and pick those pages. Only the picked page images go to the photo provider, using the same endpoint and key or the separate photo provider endpoint and key you set.
- A running AI fix or photo description uses an Android foreground service with a progress notification, so the system keeps the network connection alive while the app is in the background. The notification permission is requested when the first AI run starts; if it is denied, the service still runs without a visible notification.
- AI output is untrusted. Replies are checked for missing page markers and missing page text before they are applied. Bad replies are reverted, never kept.

## Tests

```bash
./gradlew testDebugUnitTest
```

The JVM tests cover:

- **Built-in cleanup buttons** — `CleanupEngineTest`: extra spaces, line-break hyphens (including box union and soft hyphens), encoding/ligatures, rule application, and line remapping.
- **Line layout and box editing** — `LineLayoutTest`: auto-placed box order for pages with no OCR geometry, page bounds, line height, and locked-column vertical move/resize.
- **Word-for-word anchoring** — `WordAnchorTest`: corrected OCR words keep their own word boxes, garbage lines with fewer or more lines keep every word on an old word box, split words are divided along their own box, joined words cover both boxes, inserted words take the free gap, deleted words leave neighbours exact, repeated typing never moves a box, rotated word quads keep their tilt on edit and split, added lines stack under all anchors, and cleanup rules and find/replace keep word boxes.
- **Rotation and redaction anchoring** — `RotatedGeometryTest`, `RedactionAnchoringTest`, and `PdfTextLayerReaderRotatedTest`: corner rotation and polygon containment, bitmap-to-PDF corner mapping, six-element `Tm` with skew and `sx` fitting the box width, strict anchors when text changes or grows on every page, no column fallback, no line placed above the scan, pile detection and repair, tilted box move/resize, and rotated export/read-back with skewed word grouping.
- **Word-level PDF text layout** — `OverlayWordLayoutTest` covers word anchors and preview drags.
- **Document text, streaming, and resume** — `DocumentTextCodecTest` and `DocumentTextStreamingTest`: page markers, page-section chunking, partial streaming into the editor, replacing only target pages, rejecting changed or missing markers, splitting parts, correct boxes after header removal, blank/empty boxes, empty pages, and appending photo descriptions to a single page.
- **Find & replace** — `FindReplaceEngineTest`: plain, match case, whole word, regex, replace all, and replace first.
- **Bitmap-to-PDF coordinate scaling** — `CoordinateScalingTest`: pixel-to-normalized conversion, top-left to PDF bottom-left mapping, DPI sizes, round trips, and no reflow of broken, flagged, or long lines.
- **Word-level PDF text layout** — `OverlayWordLayoutTest`: line numbers and body words use their own boxes, corrected words keep their boxes, word-count changes fall back to the line box, and preview box drags move or scale word boxes.
- **Export PDF compression** — `PdfImageCompressorTest`: long side cap (1100 px), aspect ratio, landscape pages, small images, and quality constants (quality 50).
- **Text layer reuse without OCR** — `PdfTextLayerReaderTest`: word boxes and text come back from a PDFixer export with no OCR, line-level pieces stay line pieces, blank pages stay empty, older exports without trailing spaces still parse, and other PDFs return null.
- **Photo descriptions** — `PhotoDescriptionsTest`: photo-page detection, appending descriptions without changing the image, and separate boxes.
- **Image request payload** — `ImageChatPayloadTest`: text requests keep a plain string message, photo requests use the standard `image_url` content part with a `data:image/jpeg;base64,` URL, padding cases decode back to the exact JPEG bytes, and a large image round-trips inside the JSON body.
- **Provider 503 hints** — `ProviderErrorHintTest`: tailored advice for OpenRouter routing/privacy 503 replies and provider image safety screening 503 replies, with no special hint for a normal overload.
- **Reasoning level** — `ReasoningLevelTest`: OpenRouter effort mapping from model metadata (GLM 5.3 low/high/max and mandatory reasoning), token budgets for budget-only models (Nemotron Omni), fixed-reasoning models left alone (Flint 1.1), effort words for generic providers, OpenAI/Gemini/Anthropic rules, and reasoning metadata parsing from the model list.
- **Local model downloads and settings** — `LocalModelCatalogTest`: HuggingFace search and tree parsing, split-file filtering, download URLs, Ollama references/manifests/split rejection, safe file names, size labels, and local text settings with a separate photo provider.
- **AI model catalog** — `AiModelCatalogTest`: endpoint and model-list URLs, model list parsing, context and output estimates, chunk sizing, and provider error detection.
- Plus `AiRuleParserTest`, `NaturalLanguageRulesTest`, `SedPackTest`, `SearchablePdfWriterTest`, `TextDiffTest`, and `OcrLineMergerTest`.

## Project layout

```
app/src/main/java/com/pdfixer/app/
  domain/model/      Draft, page, line, AI session, theme and tool enums, coordinate mapper
  engine/            Cleanup, line layout and box editing, document text codec,
                     find/replace, spellchecker, overlay layout, searchable PDF writer, AI parser
  ocr/               Pluggable OcrEngine + ML Kit implementation + image ops
  pdf/               PdfRenderer flattener, streaming PdfExporter, image compressor, text-layer reader
  localai/           Local GGUF model catalog, download manager, llama.cpp JNI bridge, local text service
  data/              DraftStore (versioned draft autosave)
  security/          SecureKeyStore (Android Keystore AES-GCM, separate text and photo keys)
  ui/                Editor screen, AI chat overlay, AI settings, local model dialog, photo picker,
                     box preview, theme, MainViewModel, EditorSession (process-wide state), AiRunService
app/src/main/cpp/    CMake build and llama.cpp JNI bridge (fetches llama.cpp v1.2.0 at build time)
.github/workflows/android.yml   NDK/CMake setup, tests, debug APK build, artifact upload
```

## Known limits

- ML Kit's bundled Latin text recognizer is used. Other scripts need a different `OcrEngine`.
- OCR quality depends on scan quality, skew, and DPI. The editor is designed to catch and fix mistakes, not to hide them.
- Skipping OCR on upload works for PDFs written by PDFixer. Other PDFs use on-device OCR.
- The PDF text layer does not change the visible page image. Text edits are for searching, copying, and text exports.
- Every page keeps text anchors word for word on the scan, on every edit and export. PDFixer does not draw black redaction masks itself and does not remove pixels from the page image or its content stream; the hidden text layer is placed on the scan words so an outside redaction tool that masks the text boxes masks the right spot. PDFixer has no mask-drawing screen; the visible page image stays unchanged as in every PDFixer export.
- Rotation coordinates are handled in normalized page space, and the full `Tm` follows the four mapped corners, so the PDF text angle matches the scan even when the bitmap aspect differs from the page aspect.
- The spellchecker uses a bundled word list, so names, addresses, and legal terms are often counted as suspects.
- Only the debug APK is built. Release signing and store packaging are not configured.
- Local GGUF text models run with llama.cpp on `arm64-v8a` phones and `x86_64` emulators only. They need a chat template inside the GGUF file (a ChatML fallback is used when none is found), and split GGUF files or Ollama models split into several blobs are not supported.
- Local text models are text only; photo descriptions always need a provider vision model.
- The reasoning level only works where the model accepts a level or a thinking budget. Some models always think and reject both; AI settings shows a note for those. Native llama.cpp inference, model downloads, and phone memory use have not been device-tested.
