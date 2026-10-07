## Scope

- Read `docs/architecture/Предметная область.txt` before making a domain or product-boundary decision. It is a roadmap, not a technical specification.
- Stage 1 is Честный знак: validate marking codes against the product, GTIN, batch, and УПД; find pre-shipment errors; validate aggregation; return «поставка готова / есть ошибки».
- Do not add barcode/logistics checks, packaging/OCR checks, or certificate/document checks to stage 1 without an explicit request; they are stages 2–4.

## Development rules

Before changing code:

1. Inspect only the relevant part of the repository.
2. Search for classes, methods, symbols, endpoints, tables, configuration, and tests before opening many files.
3. Identify affected components before implementation.
4. For non-trivial tasks, create a short implementation plan before editing code.

During implementation:

- Keep changes focused on the requested task.
- Do not modify unrelated code.
- Preserve the existing architecture unless there is a clear reason to change it.
- Prefer simple implementations over premature abstractions.
- Do not add dependencies without justification.
- Do not rewrite working code only for stylistic improvements.
- Do not repeatedly read unchanged files unless necessary.

## Verification

After implementation:

1. Run the narrowest relevant checks first.
2. Run targeted unit tests before broader test suites.
3. Run integration tests when changes affect Spring context, database behavior, external integrations, or persistence.
4. Run broader verification only when justified by the scope of the change.
5. Inspect the final `git diff`.
6. Do not declare the task complete if required checks are failing.

Do not return full build logs when a concise error summary is sufficient.

## Context efficiency

- Do not read entire directories unless necessary.
- Search first, then open only relevant files or ranges.
- Avoid rereading unchanged files.
- Do not paste large command outputs into the conversation unless they are required for diagnosis.
- Summarize tool output before passing it to another agent.
- Prefer targeted tests over the full test suite during iteration.
- Keep subagent reports concise and focused on information needed by the primary agent.

## Agent delegation

Use `explore` for repository investigation before implementation when the affected code is unclear.

Use `security` for changes involving authentication, authorization, tenant data, files, external integrations, personal data, secrets, database access, or other security-sensitive behavior.

Use `tester` for:
- build verification;
- targeted tests;
- integration tests;
- diagnosing test and build failures.

Use `reviewer` after successful verification for independent review of the current changes.

Use `architect` only for consequential technical decisions such as:
- a new subsystem;
- a new major integration;
- significant data-model changes;
- difficult migrations;
- concurrency;
- security-sensitive architecture;
- performance architecture;
- decisions that would be expensive to reverse later.

Do not use `architect` for ordinary CRUD, DTOs, simple endpoints, repositories, or small fixes.

## External technical documentation

- When behavior of Spring, Java libraries, Testcontainers, or another external API is unclear, use Context7 instead of guessing.
- Do not use Context7 when the answer can be determined reliably from the current repository.
- Avoid unnecessary external documentation calls.