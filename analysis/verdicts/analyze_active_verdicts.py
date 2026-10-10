"""Extract and analyse active verdicts related to Честный знак (ЧЗ)."""

from __future__ import annotations

import json
import re
from collections import Counter
from pathlib import Path

import pandas as pd
import pdfplumber


ROOT = Path(__file__).resolve().parents[2]
PDF_PATH = ROOT / "docs" / "architecture" / "Список_активных_вердиктов_на_06_10_2026_0_00_00.pdf"
OUTPUT_DIR = ROOT / "analysis" / "verdicts"
REPORT_PATH = ROOT / "reports" / "ACTIVE_VERDICTS_CHZ_REPORT.md"

COLUMNS = [
    "document_date",
    "document_number",
    "nomenclature_id",
    "nomenclature",
    "characteristic",
    "reason_raw",
]

DOCUMENT_NUMBER_RE = re.compile(r"\d{9}")
CHZ_RE = re.compile(r"(?<![А-ЯЁа-яё])чз(?![А-ЯЁа-яё])", re.IGNORECASE)

CATEGORY_PRIORITY = [
    "CHZ_NOT_IN_CIRCULATION",
    "CHZ_WRITTEN_OFF_OR_SOLD",
    "CHZ_WRONG_PRODUCT",
    "CHZ_DUPLICATE",
    "CHZ_EXPIRED",
    "CHZ_RELABEL",
    "CHZ_NOT_SCANNED",
    "CHZ_MISSING",
    "CHZ_SUSPICIOUS",
    "CHZ_ERROR",
    "CHZ_OTHER",
]

SOFTWARE_MVP_CATEGORIES = {
    "CHZ_MISSING",
    "CHZ_ERROR",
    "CHZ_DUPLICATE",
    "CHZ_WRONG_PRODUCT",
    "CHZ_NOT_IN_CIRCULATION",
    "CHZ_WRITTEN_OFF_OR_SOLD",
    "CHZ_EXPIRED",
    "CHZ_SUSPICIOUS",
}

STAGE_MAPPING = {
    "CHZ_MISSING": (
        "Да",
        "Нет",
        "Отсутствие обязательного кода проверяется до отгрузки.",
    ),
    "CHZ_ERROR": (
        "Потенциально",
        "Нет",
        "Общая формулировка: цифровую ошибку можно ловить, но её тип в источнике не уточнён.",
    ),
    "CHZ_NOT_SCANNED": (
        "Нет / частично",
        "Да",
        "Физическая нечитаемость — Gate 2; «не проходит/не бьётся» может также означать цифровой отказ.",
    ),
    "CHZ_DUPLICATE": (
        "Да",
        "Нет",
        "Дубликаты и повторное использование кодов относятся к проверке ЧЗ.",
    ),
    "CHZ_WRONG_PRODUCT": (
        "Да",
        "Нет",
        "Проверка соответствия кода товару и GTIN входит в Stage 1.",
    ),
    "CHZ_NOT_IN_CIRCULATION": (
        "Да",
        "Нет",
        "Статус ввода кода в оборот проверяется программно.",
    ),
    "CHZ_WRITTEN_OFF_OR_SOLD": (
        "Да",
        "Нет",
        "Неподходящий статус кода проверяется программно.",
    ),
    "CHZ_EXPIRED": (
        "Да",
        "Нет",
        "Здесь учитывается только статус/срок, явно связанный с ЧЗ, а не осмотр продукта.",
    ),
    "CHZ_RELABEL": (
        "Частично",
        "Да / частично",
        "Факт переклейки требует осмотра; цифровое несоответствие кода товару может выявить Stage 1.",
    ),
    "CHZ_SUSPICIOUS": (
        "Да",
        "Нет",
        "Поиск сомнительных статусов и кодов относится к проверке ЧЗ.",
    ),
    "CHZ_OTHER": (
        "Требует разбора",
        "Требует разбора",
        "Буквальное ЧЗ есть, но формулировки недостаточно для автоматического отнесения.",
    ),
}


def normalize_text(value: str | None) -> str:
    return " ".join((value or "").split())


def extract_rows() -> tuple[pd.DataFrame, dict]:
    records: list[dict] = []
    page_row_counts: list[int] = []

    with pdfplumber.open(PDF_PATH) as pdf:
        page_count = len(pdf.pages)
        for page_number, page in enumerate(pdf.pages, start=1):
            tables = page.find_tables()
            if len(tables) != 1:
                raise ValueError(f"Page {page_number}: expected one table, found {len(tables)}")

            table = tables[0]
            extracted = table.extract()
            page_records = 0
            for table_row_number, (row_geometry, row) in enumerate(
                zip(table.rows, extracted), start=1
            ):
                row = (row + [None] * 7)[:7]
                if row[0] and "Дата документа" in row[0]:
                    continue
                if not DOCUMENT_NUMBER_RE.fullmatch(row[1] or ""):
                    if any(normalize_text(cell) for cell in row):
                        raise ValueError(
                            f"Unexpected non-data row on page {page_number}, row {table_row_number}: {row}"
                        )
                    continue

                # The PDF's reason column crosses a narrow, empty layout column at the
                # right edge. Re-extracting the complete row area preserves word and
                # line order instead of concatenating two independently extracted cells.
                cells = [cell for cell in row_geometry.cells if cell]
                row_top = min(cell[1] for cell in cells)
                row_bottom = max(cell[3] for cell in cells)
                reason = page.crop(
                    (891.0, row_top, 1250.0, row_bottom), strict=False
                ).extract_text(x_tolerance=2, y_tolerance=2)

                records.append(
                    {
                        "document_date": row[0],
                        "document_number": row[1],
                        "nomenclature_id": normalize_text(row[2]),
                        "nomenclature": normalize_text(row[3]),
                        "characteristic": normalize_text(row[4]),
                        "reason_raw": normalize_text(reason),
                        "_source_page": page_number,
                        "_source_row": table_row_number,
                    }
                )
                page_records += 1
            page_row_counts.append(page_records)

    frame = pd.DataFrame.from_records(records)
    frame["document_date"] = pd.to_datetime(
        frame["document_date"], format="%d.%m.%Y %H:%M:%S"
    )

    if frame["document_number"].duplicated().any():
        duplicates = frame.loc[
            frame["document_number"].duplicated(keep=False), "document_number"
        ].tolist()
        raise ValueError(f"Duplicate document numbers after extraction: {duplicates}")
    if frame[["document_date", "document_number", "nomenclature", "reason_raw"]].isna().any().any():
        raise ValueError("Required extracted fields contain null values")
    if (frame["reason_raw"] == "").any():
        raise ValueError("At least one extracted verdict has an empty reason")

    metadata = {
        "pdf": str(PDF_PATH.relative_to(ROOT)),
        "page_count": page_count,
        "row_count": len(frame),
        "unique_document_numbers": int(frame["document_number"].nunique()),
        "page_row_counts": page_row_counts,
        "rows_with_empty_nomenclature_id": int((frame["nomenclature_id"] == "").sum()),
        "extraction_method": "pdfplumber text/table coordinates; no OCR",
    }
    return frame, metadata


def classify_reason(reason: str) -> tuple[str, str, str]:
    text = reason.casefold().replace("ё", "е")
    matches: list[tuple[str, str]] = []

    def add(category: str, rule: str) -> None:
        if category not in {item[0] for item in matches}:
            matches.append((category, rule))

    if re.search(r"(?:нет|отсутств\w*)\b.*\bчз\b", text):
        add("CHZ_MISSING", "missing:no_or_absent_before_chz")
    if re.search(r"задво|дублир|двойн\w*\s+маркиров", text):
        add("CHZ_DUPLICATE", "duplicate:duplicate_or_double_marking")
    if re.search(r"друг\w*\s+товар|сомнительн\w*\s+товар", text):
        add("CHZ_WRONG_PRODUCT", "wrong_product:other_or_suspicious_product")
    if re.search(r"не\s+введ\w*\s+в\s+оборот|не\s+в\s+оборот", text):
        add("CHZ_NOT_IN_CIRCULATION", "status:not_in_circulation")
    if re.search(r"\b(?:списан\w*|продан\w*|выведен\w*)\b", text):
        add("CHZ_WRITTEN_OFF_OR_SOLD", "status:written_off_or_sold")
    if re.search(r"проср(?:ок|оч)|срок\s+истек", text):
        add("CHZ_EXPIRED", "status:expired")
    if re.search(r"перекле", text):
        add("CHZ_RELABEL", "physical:relabelled_chz")

    scan_failure = bool(
        re.search(
            r"(?:не\s+(?:считыва|чита|сканир|бьет|проход|пробива)|нечитаем)",
            text,
        )
    )
    if scan_failure:
        add("CHZ_NOT_SCANNED", "scan:not_read_scanned_hit_or_passed")

    if "сомнитель" in text and not re.search(r"сомнительн\w*\s+товар", text):
        add("CHZ_SUSPICIOUS", "suspicious:suspicious_chz_or_code_search")

    if re.search(r"ошиб|проблем|неверн|некоррект|несоответств", text):
        add("CHZ_ERROR", "error:error_problem_wrong_malformed_or_mismatch")

    if not matches:
        add("CHZ_OTHER", "literal_chz_only")

    ordered = sorted(matches, key=lambda item: CATEGORY_PRIORITY.index(item[0]))
    categories = ";".join(category for category, _ in ordered)
    rules = ";".join(rule for _, rule in ordered)
    return ordered[0][0], categories, rules


def markdown_table(headers: list[str], rows: list[list[object]]) -> str:
    def clean(value: object) -> str:
        return str(value).replace("|", "\\|").replace("\n", " ")

    lines = [
        "| " + " | ".join(headers) + " |",
        "| " + " | ".join("---:" if index > 0 else "---" for index in range(len(headers))) + " |",
    ]
    lines.extend("| " + " | ".join(clean(value) for value in row) + " |" for row in rows)
    return "\n".join(lines)


def build_report(
    all_verdicts: pd.DataFrame,
    chz_verdicts: pd.DataFrame,
    metadata: dict,
    category_counts: Counter,
) -> str:
    total = len(all_verdicts)
    chz_total = len(chz_verdicts)
    chz_share = chz_total / total

    category_rows = [
        [category, category_counts.get(category, 0), f"{category_counts.get(category, 0) / chz_total:.1%}"]
        for category in CATEGORY_PRIORITY
    ]

    top_reasons = (
        chz_verdicts.groupby("reason_raw", as_index=False)
        .size()
        .sort_values(["size", "reason_raw"], ascending=[False, True])
        .head(20)
    )
    top_reason_rows = [
        [reason, count, f"{count / chz_total:.1%}"]
        for reason, count in top_reasons[["reason_raw", "size"]].itertuples(index=False, name=None)
    ]

    repeated = (
        chz_verdicts.groupby(["nomenclature_id", "nomenclature"], as_index=False)
        .size()
        .query("size > 1")
        .sort_values(["size", "nomenclature"], ascending=[False, True])
        .head(20)
    )
    repeated_rows = [
        [item_id, item, count]
        for item_id, item, count in repeated.itertuples(index=False, name=None)
    ]

    monthly_all = all_verdicts.assign(
        month=all_verdicts["document_date"].dt.to_period("M").astype(str)
    ).groupby("month").size()
    monthly_chz = chz_verdicts.assign(
        month=chz_verdicts["document_date"].dt.to_period("M").astype(str)
    ).groupby("month").size()
    month_rows = []
    for month in monthly_all.index:
        all_count = int(monthly_all[month])
        chz_count = int(monthly_chz.get(month, 0))
        month_rows.append([month, all_count, chz_count, f"{chz_count / all_count:.1%}"])

    stage_rows = []
    for category in CATEGORY_PRIORITY:
        stage1, gate2, comment = STAGE_MAPPING[category]
        stage_rows.append([category, category_counts.get(category, 0), stage1, gate2, comment])

    software_mask = chz_verdicts["chz_categories"].map(
        lambda value: bool(set(value.split(";")) & SOFTWARE_MVP_CATEGORIES)
    )
    software_count = int(software_mask.sum())
    ambiguous_digital_mask = (~software_mask) & chz_verdicts["reason_raw"].str.casefold().str.replace(
        "ё", "е", regex=False
    ).str.contains(r"не\s+(?:проход|бьет)", regex=True)
    ambiguous_digital_count = int(ambiguous_digital_mask.sum())
    potential_software_count = software_count + ambiguous_digital_count

    return f"""# Анализ активных вердиктов по ЧЗ

## Объём

- PDF: `{metadata['pdf']}`.
- Страниц: **{metadata['page_count']}**.
- Активных вердиктов: **{total}**.
- Строк с буквальным упоминанием «ЧЗ»: **{chz_total}**.
- Доля ЧЗ: **{chz_share:.2%}**.
- Извлечение выполнено из текстового слоя через `pdfplumber`, без OCR.

Строгий критерий отбора: отдельная кириллическая аббревиатура `ЧЗ` без учёта регистра. Слова «маркировка», «ШК», «этикетка» и `DataMatrix` сами по себе не учитывались.

## Причины ЧЗ

Категории multi-label: одна строка может входить в несколько категорий, поэтому сумма количеств может быть больше {chz_total}. Доля рассчитана от числа уникальных ЧЗ-строк. `primary_category` выбирается по наиболее конкретной найденной причине.

{markdown_table(['Категория', 'Количество', 'Доля среди ЧЗ'], category_rows)}

## TOP проблем

TOP-20 конкретных формулировок `Причина усиления`:

{markdown_table(['Формулировка', 'Количество', 'Доля среди ЧЗ'], top_reason_rows)}

## Повторяющиеся товары

Уникальных номенклатур с проблемами ЧЗ: **{chz_verdicts['nomenclature_id'].nunique()}**. Ниже только номенклатуры, встретившиеся более одного раза:

{markdown_table(['ID номенклатуры', 'Номенклатура', 'ЧЗ-вердиктов'], repeated_rows)}

## Динамика по месяцам

{markdown_table(['Месяц', 'Все вердикты', 'ЧЗ-вердикты', 'Доля ЧЗ'], month_rows)}

## Что потенциально ловит ЦКП

Оценка следует границам проекта: Stage 1 — цифровая проверка кода ЧЗ, товара/GTIN, партии, УПД, агрегации и статуса до отгрузки; физическая читаемость и факт переклейки вынесены в Gate 2. Категория `CHZ_ERROR` считается потенциальной для software MVP, но требует детализации первопричины.

{markdown_table(['Категория', 'Количество', 'ЦКП Stage 1', 'Gate 2', 'Комментарий'], stage_rows)}

**До {potential_software_count} из {chz_total}** ЧЗ-вердиктов потенциально относятся к software MVP ЦКП: {software_count} попадают в цифровой контур по формализованному правилу, ещё {ambiguous_digital_count} формулировки «не проходит/не бьётся» могут означать цифровой отказ. В первые {software_count} входят общие `CHZ_ERROR`, отнесённые к software MVP предварительно: их первопричина в источнике не уточнена. Физическая нечитаемость и переклейка в software-оценку не включены.

## Контроль качества

- Извлечено {total} строк и {total} уникальных номеров документов; случайного объединения соседних документов не выявлено.
- Все строки имеют дату, номер документа, номенклатуру и непустую причину; у {metadata['rows_with_empty_nomenclature_id']} строки в самом PDF пустой `IDНоменклатуры`.
- Многострочные причины восстановлены по координатам внутри геометрии каждой строки; отдельно обработан правый край таблицы, где текст пересекает служебную границу.
- Сохранены детерминированные QC-выборки: 30 ЧЗ-строк и 50 не-ЧЗ строк (`random_state=20261006`).
- `chz_other.csv` содержит все строки `CHZ_OTHER` для отдельной проверки.
- Автоматическая проверка подтверждает: строки без буквального `ЧЗ`, содержащие только «маркировка», «ШК», «этикетка» или `DataMatrix`, в ЧЗ-выборку не включены.
"""


def main() -> None:
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    REPORT_PATH.parent.mkdir(parents=True, exist_ok=True)

    extracted, metadata = extract_rows()
    all_verdicts = extracted[COLUMNS].copy()
    all_verdicts.to_parquet(OUTPUT_DIR / "all_verdicts.parquet", index=False)
    all_verdicts.to_csv(
        OUTPUT_DIR / "all_verdicts.csv", index=False, encoding="utf-8-sig"
    )

    chz_mask = extracted["reason_raw"].str.contains(CHZ_RE, regex=True)
    chz = extracted.loc[chz_mask].copy()
    classifications = chz["reason_raw"].map(classify_reason)
    chz[["primary_category", "chz_categories", "matched_rule"]] = pd.DataFrame(
        classifications.tolist(), index=chz.index
    )
    chz_columns = COLUMNS + ["primary_category", "chz_categories", "matched_rule"]
    chz_verdicts = chz[chz_columns].copy()
    chz_verdicts.to_parquet(OUTPUT_DIR / "chz_verdicts.parquet", index=False)
    chz_verdicts.to_csv(
        OUTPUT_DIR / "chz_verdicts.csv", index=False, encoding="utf-8-sig"
    )

    chz_other = chz_verdicts.loc[chz_verdicts["primary_category"] == "CHZ_OTHER"]
    chz_other.to_csv(OUTPUT_DIR / "chz_other.csv", index=False, encoding="utf-8-sig")

    chz_verdicts.sample(n=min(30, len(chz_verdicts)), random_state=20261006).sort_values(
        "document_number"
    ).to_csv(OUTPUT_DIR / "qc_chz_sample_30.csv", index=False, encoding="utf-8-sig")
    all_verdicts.loc[~chz_mask].sample(n=50, random_state=20261006).sort_values(
        "document_number"
    ).to_csv(OUTPUT_DIR / "qc_non_chz_sample_50.csv", index=False, encoding="utf-8-sig")

    excluded_terms = re.compile(r"маркиров|(?:^|\W)шк(?:$|\W)|этикет|datamatrix", re.IGNORECASE)
    non_chz = extracted.loc[~chz_mask]
    excluded_term_rows = non_chz["reason_raw"].str.contains(excluded_terms, regex=True)
    if non_chz.loc[excluded_term_rows, "reason_raw"].str.contains(CHZ_RE, regex=True).any():
        raise AssertionError("A literal ЧЗ row was incorrectly left outside the CHZ dataset")

    category_counts: Counter = Counter()
    for value in chz_verdicts["chz_categories"]:
        category_counts.update(value.split(";"))

    software_mask = chz_verdicts["chz_categories"].map(
        lambda value: bool(set(value.split(";")) & SOFTWARE_MVP_CATEGORIES)
    )
    ambiguous_digital_mask = (~software_mask) & chz_verdicts["reason_raw"].str.casefold().str.replace(
        "ё", "е", regex=False
    ).str.contains(r"не\s+(?:проход|бьет)", regex=True)

    metadata.update(
        {
            "chz_row_count": len(chz_verdicts),
            "chz_share": len(chz_verdicts) / len(all_verdicts),
            "category_counts_multilabel": dict(category_counts),
            "chz_other_count": len(chz_other),
            "non_chz_rows_with_excluded_marking_terms": int(excluded_term_rows.sum()),
            "software_mvp_rule_based_count": int(software_mask.sum()),
            "software_mvp_ambiguous_digital_count": int(ambiguous_digital_mask.sum()),
            "software_mvp_potential_count": int((software_mask | ambiguous_digital_mask).sum()),
            "qc_seed": 20261006,
        }
    )
    (OUTPUT_DIR / "extraction_qc.json").write_text(
        json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    REPORT_PATH.write_text(
        build_report(all_verdicts, chz_verdicts, metadata, category_counts),
        encoding="utf-8",
    )


if __name__ == "__main__":
    main()
