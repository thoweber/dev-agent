# dev-agent Global Writing & Documentation Standards

> **Master Reference:** Applicable globally across all documentation (`/docs`), agent responses, rule files, skills, and pull request descriptions.

## 1. Concise GitHub-Flavored Markdown (GFM)
* **No Fluff or Filler:** Write short, punchy sentences focused strictly on actionable information. Omit introductory fluff ("In this section we will discuss...") and repetitive summaries.
* **Structured Scannability:** Present multi-dimensional or comparative data using GFM tables. Use bullet points for steps and requirements.
* **Fenced Code Blocks:** Always specify language identifiers (````java`, ````bash`, ````json`, ````yaml`) for syntax highlighting.

## 2. Active Voice & Direct Tone
* **Action-Oriented Verbs:** Use active voice and imperative mood ("Run the verification loop", "Validate canonical path", "Inject the SPI interface") rather than passive phrasing.
* **Technical Precision:** Use exact domain terminology (e.g., *Path Jail*, *Two-Axis SPI*, *Lexical BM25 Inverted Index*, *Non-Locking State Socket*).

## 3. Mandatory Relative File Links
* **Portable Relative Paths Required:** Every mention of a file path, script, configuration file, or code symbol MUST be formatted as a clickable relative Markdown link pointing to the target file relative to the containing document:
  * **Same Directory:** `[05-testing-standards.md](05-testing-standards.md)`
  * **Parent / Sibling Directory:** `[01-architecture-invariants.md](../rules/01-architecture-invariants.md)`
  * **From Root:** `[AGENTS.md](AGENTS.md)` or `[pom.xml](pom.xml)`
  * **Line Range:** `[pom.xml:L40-L60](pom.xml#L40-L60)`
* **Prohibited URI Schemes:** The `file://` URI scheme and absolute filesystem paths (such as `/home/...` or `C:\...`) are strictly prohibited in all repository Markdown files to preserve portability across GitHub and developer environments.
* **Readable Link Text:** Use file basenames or descriptive symbol names for link text (never unformatted raw paths).

## 4. Strategic GitHub-Style Alerts
Use GFM alert callouts to emphasize critical operational context:
* `> [!NOTE]` — Helpful background context or design rationale.
* `> [!TIP]` — Efficiency hints, fast feedback loop shortcuts, or performance optimizations.
* `> [!IMPORTANT]` — Essential prerequisites or mandatory execution requirements.
* `> [!WARNING]` — Breaking changes, contract deprecations, or configuration caveats.
* `> [!CAUTION]` — High-risk actions, data loss risks, or security boundary violations.

## 5. Clean Mermaid.js Diagrams
* **Valid Syntax:** Use inline fenced ````mermaid```` code blocks (`graph TD`, `flowchart LR`, `sequenceDiagram`).
* **Quote Node Labels:** Quote labels containing special characters, parentheses, or brackets (`node["Label (Extra)"]`) to prevent rendering parse failures.

## 6. Grounded Evidence, Signature Inspection & Timeless Source Docs
* **Authoritative Inspection:** Never guess file paths, helper method names (`Mother` builders, Maven XML tags), or schemas. Inspect exact signatures before writing call sites, and audit `git diff` whenever modifying numbered directives (`AGENTS.md`, rules) so existing rules are never dropped.
* **No Dummy Placeholders:** Never use placeholder text (`TODO`, `TBD`, `foo/bar`). Write complete, production-ready documentation.
* **Timeless Javadoc & Code Comments:** Javadocs, inline comments, and test `@DisplayName` strings must describe timeless behavior and architectural purpose (`ADR-XXX`) rather than transient project milestones, sprints, or phase labels (never write `"Cycle 5"`, `"Cycle 4"`, etc. inside source code).

## 7. Emoji Usage Restriction
* **No Emojis in Text:** Do NOT use emojis in agent responses, technical documentation (`/docs`), commit messages, PR descriptions, or rule files.
* **Root README Exception:** Emojis are permitted ONLY in the repository root `README.md`, where they may be used sparingly to highlight major section headers.
