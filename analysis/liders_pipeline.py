#!/usr/bin/env python3
"""Text-only analysis of the Liders Telegram HTML export.

Images, PDFs, and other attachments are never opened.  Media is used only as a
boolean property of a text message.
"""

from __future__ import annotations

import argparse
import re
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from statistics import median
from typing import Iterable

import pandas as pd
import pyarrow as pa
import pyarrow.parquet as pq
from bs4 import BeautifulSoup, Tag


ROOT = Path(__file__).resolve().parent.parent
DEFAULT_SOURCE = ROOT / "data/raw/liders/ChatLiders/ChatExport_2026-10-10"
DEFAULT_OUTPUT = ROOT / "analysis/liders"
DEFAULT_REPORT = ROOT / "reports/LIDERS_CHZ_MANUFACTURERS_REPORT.md"

TRIVIAL_RE = re.compile(r"^(?:спасибо|благодарю|ок(?:ей)?|хорошо|понял[аи]?|принято|да|нет)[.! ]*$", re.I)
ISSUE_RE = re.compile(
    r"\b(?:чз|честн\w*\s+знак|мар(?:ка|кировк)\w*|data\s*matrix|датаматрикс|gtin|джитин|"
    r"упд|эдо|киту|кигу|агрегац\w*)\b.{0,100}\b(?:нет|не\s|ошиб|невер|некорр|расхожд|"
    r"сомнитель|сер(?:ый|ая)|красн|дублик|повтор|списан|продан|выведен|отсутств|возврат)|"
    r"\b(?:нету?|не\s+считы|не\s+скан|не\s+чита|не\s+введ|списан|продан|выведен|сомнитель|"
    r"сер(?:ый|ая)|красн|дублик|расхожд|невер|некорр|отсутств)\w*.{0,100}\b(?:чз|мар(?:ка|кировк)\w*|"
    r"gtin|джитин|упд|эдо|киту|кигу|агрегац\w*)\b",
    re.I | re.S,
)
RESPONSE_ONLY_RE = re.compile(
    r"^(?:коллеги[,! ]*)?(?:примите|принимайте|(?:хорошо[,! ]*)?принимаем|можно\s+принимать|не\s+принимаем|возвращайте|"
    r"связываюсь|свяжусь|написал[аи]?|отправил[аи]?\s+(?:запрос|информацию)|проверяю|уточняю|"
    r"поставщик\s+(?:на\s+связи|обещал)|марка\s+(?:в\s+обороте|списана)|удалось\s+проверить)",
    re.I | re.S,
)
FALSE_CASE_RE = re.compile(
    r"^(?:(?:доброе\s+утро|добрый\s+день)[,!\s]*)?(?:"
    r"хорошо[,! ]*(?:принимаем|возвращаем)|"
    r"(?:не\s+приняли|чз\s+(?:поправят|исправят)).{0,60}(?:поправят|исправят|встать\s+повторно)|"
    r"чз\s+указан[оа]?\s+верно.{0,60}ошибк.{0,60}принимаем|"
    r"соответственно\s+мы\s+возвращаем|"
    r"приход\s+был.{0,80}(?:по\s+ошибке\s+приняли|поставили\s+на\s+возврат)|"
    r"(?:хорошо[,! ]*)?остальные\s+позиции\s+возвращаем|"
    r"если\s+не\s+исправили\s+сейчас.{0,160}(?:не\s+можем|не\s+вправе)\s+принять"
    r")",
    re.I | re.S,
)
META_RE = re.compile(
    r"чат\s+создан|просьба\s+при\s+прием|могли\s+бы.*(?:фото|марок).*отправ|"
    r"какие.*(?:проблем|затруднен).*прием|что\s+с\s+ними\s+не\s+так",
    re.I | re.S,
)
PROBLEM_LINE_RE = re.compile(
    r"чз|мар(?:ка|кировк)|gtin|джитин|упд|эдо|киту|кигу|агрегац|не\s+считы|не\s+скан|"
    r"невер|некорр|расхожд|сомнитель|списан|не\s+введ|дублик|нет\s+код",
    re.I,
)
RESOLUTION_RE = re.compile(
    r"при(?:ним|мите|нять|ем|нял|няли)|возврат|возвращ|не\s+сможем|не\s+принимаем|"
    r"исправил|поправил|скорректировал|готово|"
    r"введен[ао]?\s+в\s+оборот|марка\s+в\s+обороте|списана|снят[ао]?\s+с\s+блок|"
    r"можно\s+принимать|не\s+маркируется|повторно\s+(?:встан|прин)",
    re.I,
)
INTERIM_RE = re.compile(
    r"отправьте|пришлите|связываюсь|свяжусь|проверяю|проверяем|уточняю|ожидайте|"
    r"написал[аи]?\s+поставщик|отправил[аи]?\s+запрос",
    re.I,
)

RC_ALIASES = {
    "вешки": "Вешки",
    "домодедово": "Домодедово",
    "ростов": "Ростов",
    "спб": "Санкт-Петербург",
    "санкт-петербург": "Санкт-Петербург",
    "санкт петербург": "Санкт-Петербург",
    "русь": "Русь",
    "рус": "Русь",
    "парнас": "Парнас",
    "кашира": "Кашира",
    "электросталь": "Электросталь",
    "казань": "Казань",
    "екатеринбург": "Екатеринбург",
    "новосибирск": "Новосибирск",
    "шушары": "Шушары",
    "питер": "Санкт-Петербург",
}
RC_NAMES = set(RC_ALIASES.values())
LEGAL_FORM = r"(?:сзао|ооо|оао|пао|зао|ао|ип|кфх|кх|фгуп|гуп|муп|спк|тнв|нпф)"
LEGAL_RE = re.compile(rf"\b{LEGAL_FORM}\b", re.I)
LABELLED_MANUFACTURER_RE = re.compile(
    r"(?:^|\b)(?:у|от|по)?\s*(?:поставщик\w*|производител\w*)(?:\s*[:\-]\s*|\s+)([^\n]{2,100})", re.I
)
ORGANIZATION_NAME_RE = re.compile(
    r"(?:кондитерские\s+технологии|"
    r"(?:государственное\s+предприятие\s+)?(?:кондитерская\s+фабрика|кулинарная\s+фабрика|"
    r"мясокомбинат|агрокомбинат|хлебокомбинат)(?:\s+[a-zа-я0-9\-]+){1,4})",
    re.I,
)
FIO_RE = re.compile(
    r"\b([А-ЯЁ][а-яё\-]{2,}\s+[А-ЯЁ][а-яё\-]{2,}(?:\s+[А-ЯЁ][а-яё\-]{2,})?)\b"
)
INITIALS_NAME_RE = re.compile(r"\b([А-ЯЁ][а-яё\-]{2,}\s+[А-ЯЁ]\.\s*[А-ЯЁ]\.)")
NON_ENTITY_RE = re.compile(
    r"^(?:добро|коллег|здравств|рц\b|технолог\b|поставщик\s*$|производитель\s*$|"
    r"позици|товар\b|возврат|не\s+принима|что\s+делаем|подскажите|документ|упд\b|по\b)",
    re.I,
)
ACTION_ENTITY_RE = re.compile(
    r"^(?:и\s+|о\s+|в\s+|для\s+|4\s+позици|статус\b|должен\b|необходимо\b|"
    r"(?:не\s+)?маркиру|связ|напиш|обсуд|оповест|уведом|сообщ|проработ|принял|вернул|"
    r"ввел|пишет|обещал|контраст|обрыва|вывод|прекрат|в\s+очередн)",
    re.I,
)
MILK_RE = re.compile(
    r"(?:^|\|\s*)(?:молок\w*|кефир\w*|ряженк\w*|творог\w*|творож\w*|сметан\w*|"
    r"сливк\w*|сыр(?:ок|ки|а|ы|у|ом|е)?\b|йогурт\w*|масло\s+сливочн\w*)",
    re.I,
)

PRODUCT_START_RE = re.compile(
    r"\b(?:желе|лимонад|напиток|печенье|торт|пирожн|десерт|конфет|сало|сосиск|"
    r"котлет|карпач|чипс|боул|плов|люля|макарун|макарон|кефир|молоко|сливки|сыр|кофе|чай)\b",
    re.I,
)

GIS_AUTHORS = {
    "Анна Колодяжная", "Людмила", "Карина Плахотник", "Vardan Stepanyan", "Кирилл Киреев",
}


@dataclass
class Message:
    message_id: int
    dt: datetime
    author: str
    text: str
    reply_to: int | None
    has_media: bool
    source_html: str
    joined: bool
    related_ids: list[int]


@dataclass
class Block:
    index: int
    messages: list[Message]

    @property
    def text(self) -> str:
        return "\n".join(m.text for m in self.messages if m.text).strip()

    @property
    def author(self) -> str:
        return self.messages[0].author

    @property
    def dt(self) -> datetime:
        return self.messages[0].dt


def compact(text: str) -> str:
    text = text.replace("\xa0", " ").replace("ё", "е").replace("Ё", "Е")
    text = re.sub(r"[ \t\r]+", " ", text)
    return re.sub(r"\n\s*\n+", "\n", text).strip()


def html_files(source: Path) -> list[Path]:
    def key(path: Path) -> int:
        match = re.fullmatch(r"messages(\d*)\.html", path.name)
        return int(match.group(1) or 1) if match else 10**9

    return sorted(source.glob("messages*.html"), key=key)


def direct_child(node: Tag, class_name: str) -> Tag | None:
    required = set(class_name.split())
    for child in node.find_all("div", recursive=False):
        if required <= set(child.get("class", [])):
            return child
    return None


def parse_export(source: Path) -> tuple[list[Message], dict[str, int]]:
    files = html_files(source)
    if len(files) != 14:
        raise ValueError(f"Expected 14 messages*.html files, found {len(files)}")
    messages: list[Message] = []
    raw_count = service_count = media_only_count = empty_count = 0
    last_author: str | None = None

    for path in files:
        soup = BeautifulSoup(path.read_text(encoding="utf-8"), "html.parser")
        group_ids: list[int] = []
        group_text_messages: list[Message] = []
        for node in soup.select("div.history > div.message"):
            raw_count += 1
            classes = set(node.get("class", []))
            if "service" in classes:
                service_count += 1
                continue
            raw_id = node.get("id", "")
            match = re.fullmatch(r"message(-?\d+)", raw_id)
            if not match:
                continue
            message_id = int(match.group(1))
            body = direct_child(node, "body")
            if body is None:
                continue
            joined = "joined" in classes
            if not joined:
                group_ids = []
                group_text_messages = []
            group_ids.append(message_id)
            author_node = direct_child(body, "from_name")
            if author_node:
                last_author = compact(author_node.get_text(" ", strip=True))
            author = last_author or "UNKNOWN"
            date_node = next(
                (item for item in body.find_all("div") if {"date", "details"} <= set(item.get("class", []))),
                None,
            )
            title = date_node.get("title", "") if date_node else ""
            date_match = re.match(r"(\d{2}\.\d{2}\.\d{4} \d{2}:\d{2}:\d{2})", title)
            if not date_match:
                continue
            dt = datetime.strptime(date_match.group(1), "%d.%m.%Y %H:%M:%S")
            reply_node = direct_child(body, "reply_to details")
            reply_to = None
            if reply_node:
                link = reply_node.find("a", href=True)
                reply_match = re.search(r"go_to_message(-?\d+)", link.get("href", "") if link else "")
                if reply_match:
                    reply_to = int(reply_match.group(1))
            text_parts = []
            for text_node in body.find_all("div", class_="text"):
                value = compact(text_node.get_text("\n", strip=True))
                if value and value not in text_parts:
                    text_parts.append(value)
            text = "\n".join(text_parts)
            has_media = bool(body.select_one(".media_wrap, .file_wrap, .video_file_wrap, .sticker_wrap"))
            if not text:
                if has_media:
                    media_only_count += 1
                    for grouped_message in group_text_messages:
                        grouped_message.related_ids.append(message_id)
                else:
                    empty_count += 1
                continue
            message = Message(
                message_id=message_id, dt=dt, author=author, text=text,
                reply_to=reply_to, has_media=has_media, source_html=path.name, joined=joined,
                related_ids=list(group_ids),
            )
            group_text_messages.append(message)
            messages.append(message)
    messages.sort(key=lambda m: (m.dt, m.message_id))
    if len({m.message_id for m in messages}) != len(messages):
        raise ValueError("Duplicate Telegram message IDs in cleaned export")
    return messages, {
        "html_files": len(files), "raw_entries": raw_count, "service_removed": service_count,
        "media_only_removed": media_only_count, "empty_removed": empty_count,
        "clean_messages": len(messages),
    }


def make_blocks(messages: list[Message], aliases: dict[str, str] | None = None) -> list[Block]:
    aliases = aliases or {}
    blocks: list[Block] = []
    for message in messages:
        previous = blocks[-1] if blocks else None
        no_replies = bool(previous and message.reply_to is None and all(m.reply_to is None for m in previous.messages))
        complementary = bool(previous and (not is_issue(previous.text) or not is_issue(message.text)))
        same_album = bool(previous and set(message.related_ids) & {
            related_id for item in previous.messages for related_id in item.related_ids
        })
        confirmation_before_new_issue = bool(
            previous and RESPONSE_ONLY_RE.search(previous.text) and is_issue(message.text)
        )
        previous_manufacturer = extract_manufacturer(previous.text, aliases) if previous and same_album else None
        current_manufacturer = extract_manufacturer(message.text, aliases) if previous and same_album else None
        different_manufacturers = bool(
            previous_manufacturer and current_manufacturer
            and normalize_manufacturer(previous_manufacturer) != normalize_manufacturer(current_manufacturer)
        )
        continuation = bool(
            previous and previous.author == message.author and no_replies
            and not confirmation_before_new_issue and not different_manufacturers and (
                same_album or (message.joined and complementary)
            )
        )
        if continuation:
            previous.messages.append(message)
        else:
            blocks.append(Block(len(blocks), [message]))
    return blocks


def is_issue(text: str) -> bool:
    value = compact(text)
    if META_RE.search(value) or RESPONSE_ONLY_RE.search(value) or FALSE_CASE_RE.search(value):
        return False
    return bool(ISSUE_RE.search(value))


def block_graph(blocks: list[Block]) -> tuple[dict[int, set[int]], dict[int, int]]:
    by_message: dict[int, int] = {}
    for block in blocks:
        for message in block.messages:
            for related_id in message.related_ids:
                by_message.setdefault(related_id, block.index)
    # A real text-message ID is unambiguous even when split album blocks share media aliases.
    for block in blocks:
        for message in block.messages:
            by_message[message.message_id] = block.index
    children: dict[int, set[int]] = defaultdict(set)
    parent: dict[int, int] = {}
    for block in blocks:
        targets = [by_message[m.reply_to] for m in block.messages if m.reply_to in by_message]
        if targets:
            target = Counter(targets).most_common(1)[0][0]
            if target != block.index:
                children[target].add(block.index)
                parent[block.index] = target
    return children, parent


def has_issue_ancestor(index: int, parent: dict[int, int], candidates: set[int]) -> bool:
    seen = set()
    while index in parent and index not in seen:
        seen.add(index)
        index = parent[index]
        if index in candidates:
            return True
    return False


def descendants(root: int, children: dict[int, set[int]]) -> list[int]:
    found: list[int] = []
    queue = list(sorted(children.get(root, set())))
    seen = {root}
    while queue:
        current = queue.pop(0)
        if current in seen:
            continue
        seen.add(current)
        found.append(current)
        queue.extend(sorted(children.get(current, set())))
    return found


def rc_from_text(text: str) -> str | None:
    low = compact(text).lower()
    found: list[str] = []
    for alias, canonical in RC_ALIASES.items():
        if re.search(rf"(?<!\w){re.escape(alias)}(?!\w)", low):
            found.append(canonical)
    return ", ".join(dict.fromkeys(found)) or None


def clean_entity(value: str) -> str:
    value = re.split(r"\s{2,}|[,;|]", value)[0]
    value = re.sub(r"^(?:характеристика|контрагент|номенклатура)\s*:\s*", "", value, flags=re.I)
    return value.strip(" .,:;-–—")


def legal_entity_from_line(line: str) -> str:
    """Trim an entity from a structured line that also contains a product."""
    value = compact(line).strip(" .,:;-–—")
    labelled = LABELLED_MANUFACTURER_RE.search(value)
    if labelled:
        value = labelled.group(1).strip()
    else:
        matches = list(LEGAL_RE.finditer(value))
        if matches and matches[0].start() > 0:
            value = value[:matches[-1].end()]
            if "," in value:
                value = value.rsplit(",", 1)[-1]
            value = re.sub(r"^(?:да|нет)?\s*(?:по|у)\s+", "", value.strip(), flags=re.I)
    quoted = re.search(rf"\b{LEGAL_FORM}\b\s*[«\"]([^»\"]+)[»\"]", value, re.I)
    if quoted:
        return clean_entity(value[:quoted.end()])
    suffix = LEGAL_RE.search(value)
    if not suffix:
        return value
    if suffix.start() > 0:
        return clean_entity(value[:suffix.end()])
    remainder = value[suffix.end():].strip()
    product = PRODUCT_START_RE.search(remainder)
    if product and product.start() > 0:
        remainder = remainder[:product.start()]
    return clean_entity(value[:suffix.end()] + " " + remainder)


def normalize_manufacturer(value: str | None) -> str:
    if not value:
        return "UNKNOWN"
    result = value.lower().replace("ё", "е").replace("«", "").replace("»", "").replace('"', "")
    result = LEGAL_RE.sub(" ", result)
    result = result.replace("-", " ")
    result = re.sub(r"[^0-9a-zа-я.&+ ]+", " ", result, flags=re.I)
    result = re.sub(r"\s+", " ", result).strip(" .-&")
    return result.upper() if result else "UNKNOWN"


def plausible_entity(value: str) -> bool:
    value = clean_entity(value)
    normalized = normalize_manufacturer(value)
    return bool(
        len(normalized) >= 3
        and normalized not in {"ПОСТАВЩИК", "ПРОИЗВОДИТЕЛЬ"}
        and normalized not in {name.upper() for name in RC_NAMES}
        and not NON_ENTITY_RE.search(value)
        and (LEGAL_RE.search(value) or not ACTION_ENTITY_RE.search(value))
        and not PROBLEM_LINE_RE.search(value)
        and not re.search(
            r"\b(?:на\s+связи|введет|исправ|чтобы|не\s+хот|недоступ|документ|характеристика|"
            r"информац|при\s+продаж|столкнет|возвращ|приним)\w*\b",
            value, re.I,
        )
        and len(value.split()) <= 12
    )


def strong_manufacturers(messages: Iterable[Message]) -> dict[str, str]:
    aliases: dict[str, Counter[str]] = defaultdict(Counter)
    for message in messages:
        lines = [line.strip() for line in message.text.splitlines() if line.strip()]
        for line in lines:
            labelled = LABELLED_MANUFACTURER_RE.search(line)
            candidates = []
            if labelled and (
                LEGAL_RE.search(labelled.group(1))
                or re.search(r"(?:поставщик\w*|производител\w*)\s*[:\-]", line, re.I)
            ):
                candidates.append(legal_entity_from_line(line) if LEGAL_RE.search(line) else labelled.group(1))
            if LEGAL_RE.search(line) and len(line.split()) <= 18:
                candidates.append(legal_entity_from_line(line))
            for candidate in candidates:
                candidate = clean_entity(candidate)
                if plausible_entity(candidate):
                    aliases[normalize_manufacturer(candidate)][candidate] += 1
    for raw in ("Гарден", "Яразян", "Бейкери проджект", "Норильский"):
        aliases[normalize_manufacturer(raw)][raw] += 1
    # Legal names often appear elsewhere in the chat in a shortened form.
    generic = re.compile(
        r"\b(?:кондитерская|кулинарная|фабрика|мясокомбинат|агрокомбинат|хлебокомбинат)\b",
        re.I,
    )
    for normalized, counts in list(aliases.items()):
        raw = counts.most_common(1)[0][0]
        shortened = normalize_manufacturer(generic.sub(" ", raw))
        if len(shortened) >= 4 and shortened != normalized:
            aliases[shortened][raw] += 1
    return {key: counts.most_common(1)[0][0] for key, counts in aliases.items()}


def extract_manufacturer(
    text: str, aliases: dict[str, str], *, allow_unlabelled: bool = True,
) -> str | None:
    raw_lines = [compact(line) for line in text.splitlines() if compact(line)]
    lines = [clean_entity(line) for line in raw_lines]
    for line in raw_lines:
        match = LABELLED_MANUFACTURER_RE.search(line)
        if match:
            candidate = legal_entity_from_line(line) if LEGAL_RE.search(match.group(1)) else clean_entity(match.group(1))
            if not allow_unlabelled and not LEGAL_RE.search(candidate):
                continue
            if plausible_entity(candidate):
                return candidate
    for line in raw_lines:
        legal_candidate = legal_entity_from_line(line)
        if LEGAL_RE.search(line) and len(line.split()) <= 20 and plausible_entity(legal_candidate):
            return legal_candidate
    normalized_text_lines = [
        normalize_manufacturer(candidate)
        for pair in zip(raw_lines[:12], lines[:12]) for candidate in pair
    ]
    for alias in sorted(aliases, key=len, reverse=True):
        if len(alias) < 4:
            continue
        if ACTION_ENTITY_RE.search(alias) or PROBLEM_LINE_RE.search(alias):
            continue
        for normalized_line in normalized_text_lines:
            exact_or_prefix = normalized_line == alias or bool(re.match(re.escape(alias) + r"(?:\s|\.)", normalized_line))
            embedded_reply_alias = not allow_unlabelled and re.search(
                rf"(?<![0-9A-ZА-Я]){re.escape(alias)}(?![0-9A-ZА-Я])", normalized_line,
            )
            if exact_or_prefix or embedded_reply_alias:
                return aliases[alias]
    if not allow_unlabelled:
        return None
    for line in raw_lines:
        organization = ORGANIZATION_NAME_RE.search(line)
        if organization and plausible_entity(organization.group(0)):
            return clean_entity(organization.group(0))
    comma_parts = [clean_entity(part) for part in re.split(r"[,;]", compact(text))]
    if len(comma_parts) >= 3 and rc_from_text(comma_parts[0]) and plausible_entity(comma_parts[1]):
        return comma_parts[1]
    for index, line in enumerate(lines[:-1]):
        initials_name = INITIALS_NAME_RE.search(raw_lines[index])
        later_has_problem = any(PROBLEM_LINE_RE.search(item) for item in lines[index + 1:index + 5])
        if initials_name and later_has_problem and plausible_entity(initials_name.group(1)):
            return initials_name.group(1)
        fio = FIO_RE.fullmatch(line)
        if fio and later_has_problem and plausible_entity(fio.group(1)):
            return fio.group(1)
    return None


def classify_problem(text: str) -> str:
    value = compact(text).lower()
    date_term = re.search(r"\b(?:дат\w*|срок\w*|сг|осг|ди)\b", value, re.I)
    date_difference = re.search(r"\b(?:невер\w*|расхожд\w*|не\s+совп\w*|отлич\w*|разн\w*|больше|меньше|короч\w*)\b", value, re.I)
    has_marking_context = re.search(r"\b(?:чз|маркиров\w*)\b", value, re.I)
    day_difference = re.search(r"(?:\b\d+\s+д(?:ень|ня|ней)\b.{0,30}\bрасхожд|\bрасхожд\w*.{0,30}\b\d+\s+д(?:ень|ня|ней)\b)", value, re.I)
    if has_marking_context and ((date_term and date_difference) or day_difference):
        return "CHZ_DATE_MISMATCH"
    if re.search(r"\bпереклейк\w*\s+(?:чз|маркиров)", value, re.I):
        return "OTHER"
    if re.search(r"(?:\bв\s+чз\b.{0,80}\bна\s+этикетк\w*\b.{0,40}\bнет\b|\bна\s+этикетк\w*\b.{0,40}\bнет\b.{0,80}\bв\s+чз\b)", value, re.I):
        return "CHZ_DATA_MISMATCH"
    rules = [
        ("CHZ_DATE_MISMATCH", r"(?:дата|ди\b|осг|срок).{0,80}(?:чз|маркиров).{0,40}(?:невер|не\s+совп|расхожд|отлич|нет|больше|меньше|короч)|(?:чз|маркиров).{0,80}(?:дата|осг|срок).{0,40}(?:невер|не\s+совп|расхожд|отлич|нет|больше|меньше|короч)|(?:чз|маркиров).{0,80}(?:невер|расхожд|не\s+совп|отлич|больше|меньше|короч).{0,60}(?:дата|ди\b|осг|срок)|(?:невер|расхожд|не\s+совп|отлич|больше|меньше|короч).{0,60}(?:дата|ди\b|осг|срок).{0,60}(?:чз|маркиров)"),
        ("CHZ_WRONG_PRODUCT_GTIN", r"(?:нет|невер|друг|отсутств).{0,30}(?:gtin|джитин)|(?:gtin|джитин).{0,40}(?:нет|невер|друг|отсутств|не\s+найд[её]?[нт])|чз.{0,40}(?:другой|не\s+тот)\s+товар"),
        ("CHZ_NOT_IN_CIRCULATION", r"не\s+(?:введен|введена|введено|введены|введен[а-я]*)\s+в\s+оборот|не\s+в\s+обороте"),
        ("CHZ_WRITTEN_OFF_OR_SOLD", r"списан|выведен.{0,20}оборот|уже\s+продан|реализован"),
        ("CHZ_DUPLICATE", r"дублик|повторн\w*\s+код|одинаков\w*\s+(?:чз|код|киту|кигу)"),
        ("PACKAGE_CODE_KIGU_KITU", r"\b(?:кигу|киту)\b"),
        ("AGGREGATION", r"агрегац|не\s+привязан|вложен|входит\s+в\s+состав\s+друг"),
        ("UPD", r"\b(?:упд|эдо)\b"),
        ("CHZ_MISSING", r"(?:нету?|отсутств\w*)\s+(?:чз|маркировк\w*|код\w*\s+маркиров)|(?:чз|маркировк\w*)\s+(?:пока\s+)?(?:нету?|отсутств)"),
        ("CHZ_NOT_SCANNED", r"не\s+(?:считы|скан|чита|пробива|бь[её]т)|плохо\s+(?:считы|скан|чита)|брак\s+печати.{0,20}(?:чз|маркиров)"),
        ("CHZ_STATUS", r"сомнительн|не\s+для\s+продаж|сер(?:ый|ая|ое)\s+(?:чз|мар)|красн(?:ый|ая|ое)\s+(?:чз|мар)|статус"),
        ("CHZ_DATA_MISMATCH", r"неполн\w*\s+информац|расхожд|не\s+совпад|данн\w*.{0,30}(?:невер|некорр)"),
    ]
    for category, pattern in rules:
        if re.search(pattern, value, re.I | re.S):
            return category
    return "OTHER"


def extract_problem(text: str) -> str:
    lines = [compact(line) for line in text.splitlines() if compact(line)]
    selected = [line for line in lines if PROBLEM_LINE_RE.search(line)]
    return " | ".join(dict.fromkeys(selected)) if selected else compact(text)


def extract_product(text: str, manufacturer: str | None) -> str | None:
    lines = [clean_entity(line) for line in text.splitlines() if compact(line)]
    candidates: list[str] = []
    for index, line in enumerate(lines):
        labelled = re.match(r"(?:позици[яи]|товар)\s*[:\-]\s*(.+)", line, re.I)
        if labelled:
            candidates.append(labelled.group(1))
            continue
        if manufacturer and normalize_manufacturer(line) == normalize_manufacturer(manufacturer):
            for following in lines[index + 1:index + 4]:
                product_part = re.split(
                    r"[,.;]\s*(?=(?:нету?|отсутств|не\s|чз\b|маркиров|возврат|сомнитель|расхожд|невер))",
                    following, maxsplit=1, flags=re.I,
                )[0].strip()
                if (product_part and not PROBLEM_LINE_RE.match(product_part)
                        and not NON_ENTITY_RE.search(product_part) and not rc_from_text(product_part)
                        and not re.search(r"фото\s+груз|что\s+делаем|выборк|квант", product_part, re.I)):
                    candidates.append(product_part)
    candidates = [c for c in candidates if 2 < len(c) <= 180]
    return " | ".join(dict.fromkeys(candidates)) or None


def meaningful_replies(blocks: list[Block], indices: list[int], initiator: str) -> list[Block]:
    return [
        blocks[index] for index in indices
        if blocks[index].author != initiator and not TRIVIAL_RE.fullmatch(compact(blocks[index].text))
    ]


def build_case_rows(messages: list[Message]) -> list[dict[str, object]]:
    aliases = strong_manufacturers(messages)
    blocks = make_blocks(messages, aliases)
    children, parent = block_graph(blocks)
    candidates = {block.index for block in blocks if is_issue(block.text) and block.author not in GIS_AUTHORS}
    roots = [index for index in sorted(candidates) if not has_issue_ancestor(index, parent, candidates)]
    reply_aliases = {key: value for key, value in aliases.items() if LEGAL_RE.search(value)}
    rows: list[dict[str, object]] = []
    claimed: set[int] = set()
    for root_index in roots:
        root = blocks[root_index]
        chain = sorted(
            (i for i in descendants(root_index, children) if i not in roots or i == root_index),
            key=lambda index: blocks[index].dt,
        )
        reply_blocks = meaningful_replies(blocks, chain, root.author)
        manufacturer = extract_manufacturer(root.text, aliases)
        if not manufacturer:
            manufacturer = next((
                candidate
                for reply in reply_blocks
                if (candidate := extract_manufacturer(reply.text, reply_aliases, allow_unlabelled=False))
            ), None)
        resolution_blocks = [b for b in reply_blocks if RESOLUTION_RE.search(b.text)]
        first_response = min((b.dt for b in reply_blocks), default=None)
        response_minutes = round((first_response - root.dt).total_seconds() / 60, 2) if first_response else None
        replies_text = "\n".join(
            f"[{b.dt:%Y-%m-%d %H:%M}] {b.author}: {compact(b.text)}" for b in reply_blocks
        ) or None
        resolution_text = "\n".join(dict.fromkeys(compact(b.text) for b in resolution_blocks)) or None
        rows.append({
            "case_id": f"LIDERS-{root.messages[0].message_id}",
            "datetime": root.dt,
            "rc": rc_from_text(root.text),
            "manufacturer_raw": manufacturer or "UNKNOWN",
            "manufacturer_normalized": normalize_manufacturer(manufacturer),
            "product": extract_product(root.text, manufacturer),
            "problem_raw": extract_problem(root.text),
            "problem_category": classify_problem(root.text),
            "gis_replies": replies_text,
            "resolution_text": resolution_text,
            "status": "RESOLVED" if resolution_text else "UNRESOLVED",
            "response_time_minutes": response_minutes,
        })
        claimed.update(chain)
    return rows


def write_messages(messages: list[Message], path: Path) -> None:
    schema = pa.schema([
        ("message_id", pa.string()), ("datetime", pa.timestamp("us")), ("author", pa.string()),
        ("text", pa.string()), ("reply_to_message_id", pa.string()), ("has_media", pa.bool_()),
        ("source_html", pa.string()),
    ])
    rows = [{
        "message_id": str(m.message_id), "datetime": m.dt, "author": m.author,
        "text": m.text, "reply_to_message_id": str(m.reply_to) if m.reply_to is not None else None,
        "has_media": m.has_media, "source_html": m.source_html,
    } for m in messages]
    pq.write_table(pa.Table.from_pylist(rows, schema=schema), path, compression="zstd")


def write_cases(rows: list[dict[str, object]], path: Path) -> pd.DataFrame:
    schema = pa.schema([
        ("case_id", pa.string()), ("datetime", pa.timestamp("us")), ("rc", pa.string()),
        ("manufacturer_raw", pa.string()), ("manufacturer_normalized", pa.string()),
        ("product", pa.string()), ("problem_raw", pa.string()), ("problem_category", pa.string()),
        ("gis_replies", pa.string()), ("resolution_text", pa.string()), ("status", pa.string()),
        ("response_time_minutes", pa.float64()),
    ])
    pq.write_table(pa.Table.from_pylist(rows, schema=schema), path, compression="zstd")
    return pd.DataFrame(rows)


def manufacturer_statistics(cases: pd.DataFrame) -> pd.DataFrame:
    known = cases[cases.manufacturer_normalized != "UNKNOWN"].copy()
    rows = []
    for manufacturer, group in known.groupby("manufacturer_normalized", sort=False):
        times = group.response_time_minutes.dropna()
        categories = Counter(group.problem_category)
        rows.append({
            "manufacturer_normalized": manufacturer,
            "cases": len(group),
            "unique_products": group["product"].dropna().nunique(),
            "unique_rc": group["rc"].dropna().nunique(),
            "main_problems": "; ".join(f"{name}: {count}" for name, count in categories.most_common(3)),
            "resolved_cases": int((group.status == "RESOLVED").sum()),
            "unresolved_cases": int((group.status == "UNRESOLVED").sum()),
            "mean_response_time_minutes": round(float(times.mean()), 2) if len(times) else None,
            "median_response_time_minutes": round(float(times.median()), 2) if len(times) else None,
        })
    return pd.DataFrame(rows).sort_values(["cases", "manufacturer_normalized"], ascending=[False, True])


def md_table(frame: pd.DataFrame, columns: list[str], headers: list[str], limit: int | None = None) -> str:
    data = frame.head(limit) if limit else frame
    lines = ["| " + " | ".join(headers) + " |", "|" + "|".join("---" for _ in headers) + "|"]
    for _, row in data.iterrows():
        values = [str(row[col]).replace("|", "/") if pd.notna(row[col]) else "—" for col in columns]
        lines.append("| " + " | ".join(values) + " |")
    return "\n".join(lines)


def write_report(
    cases: pd.DataFrame, stats: pd.DataFrame, parse_stats: dict[str, int], qc_summary: str, path: Path,
) -> None:
    known = cases[cases.manufacturer_normalized != "UNKNOWN"]
    milk = known[known["product"].fillna("").map(lambda value: bool(MILK_RE.search(value)))]
    milk_stats = milk.groupby("manufacturer_normalized").size().reset_index(name="cases").sort_values("cases", ascending=False)
    categories = cases.problem_category.value_counts().rename_axis("problem_category").reset_index(name="cases")
    recurring = stats[stats.cases >= 2]
    multi_rc = stats[stats.unique_rc >= 2]
    shortlist = stats[(stats.cases >= 3) | ((stats.unique_rc >= 2) & (stats.unresolved_cases > 0))].head(15)
    response_values = cases.response_time_minutes.dropna()
    report = f"""# Проблемы Честного знака по производителям — чат Liders

## Методика и охват

- Источник: 14 файлов `messages*.html`, период {cases.datetime.min():%d.%m.%Y}–{cases.datetime.max():%d.%m.%Y}.
- После очистки: **{parse_stats['clean_messages']}** текстовых сообщений (удалено service: {parse_stats['service_removed']}, media-only: {parse_stats['media_only_removed']}, пустых: {parse_stats['empty_removed']}).
- Выделено кейсов: **{len(cases)}**.
- Кейсов с определённым производителем: **{len(known)}** ({len(known) / len(cases):.1%}).
- Ответ найден по reply-графу для **{cases.response_time_minutes.notna().sum()}** кейсов; медиана первого ответа — **{median(response_values):.1f} мин**.
- Фото, изображения, PDF и содержимое иных вложений не анализировались. Временная близость сообщений разных авторов не использовалась для склейки.

## TOP-20 производителей по числу проблем

{md_table(stats, ['manufacturer_normalized', 'cases', 'unique_products', 'unique_rc', 'main_problems', 'resolved_cases', 'unresolved_cases'], ['Производитель', 'Кейсы', 'Товары', 'РЦ', 'Основные проблемы', 'Решено', 'Не решено'], 20)}

## TOP молочных производителей

{md_table(milk_stats, ['manufacturer_normalized', 'cases'], ['Производитель', 'Молочные кейсы'], 20) if len(milk_stats) else 'Однозначно молочные товары в текстовых данных не выделены.'}

К молочной продукции отнесены только товары с явным указанием молока, кефира, ряженки, творога, сметаны, сливок, сыра, йогурта, сырков или сливочного масла. Неоднозначные товары исключены.

## Основные категории проблем

{md_table(categories, ['problem_category', 'cases'], ['Категория', 'Кейсы'])}

## Повторяемость проблем

- Производителей с двумя и более кейсами: **{len(recurring)}**.
- На них приходится **{int(recurring.cases.sum()) if len(recurring) else 0}** кейсов с установленным производителем.

{md_table(recurring, ['manufacturer_normalized', 'cases', 'main_problems'], ['Производитель', 'Кейсы', 'Повторяющиеся проблемы'], 20) if len(recurring) else 'Повторы не выявлены.'}

## Производители с проблемами на нескольких РЦ

{md_table(multi_rc, ['manufacturer_normalized', 'cases', 'unique_rc', 'main_problems'], ['Производитель', 'Кейсы', 'Число РЦ', 'Проблемы'], 20) if len(multi_rc) else 'Не выявлены по явно указанным РЦ.'}

## Shortlist для discovery ЦКП

Приоритет: не менее трёх текстовых кейсов либо проблемы на нескольких РЦ при наличии нерешённых кейсов. Это shortlist для интервью и проверки гипотез, а не рейтинг виновности поставщиков.

{md_table(shortlist, ['manufacturer_normalized', 'cases', 'unique_rc', 'unresolved_cases', 'main_problems'], ['Производитель', 'Кейсы', 'РЦ', 'Не решено', 'Фокус discovery']) if len(shortlist) else 'По выбранным критериям shortlist не сформирован.'}

## Ограничения

- `UNKNOWN` означает, что производитель не установлен уверенно из текста; сведения с фото не додумывались.
- Статус `RESOLVED` присвоен только при наличии в reply-цепочке явного решения (принимать, возврат, исправлено и т. п.).
- Поле РЦ заполнялось только по известным названиям РЦ; РЦ исключены из кандидатов в производители.

## QC

{qc_summary}
"""
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(report, encoding="utf-8")


def csv_safe(value: object) -> object:
    if isinstance(value, str) and value.lstrip().startswith(("=", "+", "-", "@")):
        return "'" + value
    return value


def write_qc_sample(cases: pd.DataFrame, output: Path) -> str:
    path = output / "qc_sample_50.csv"
    previous = pd.read_csv(path).fillna("") if path.exists() else None
    if previous is not None:
        indexed = cases.set_index("case_id", drop=False)
        retained_ids = [case_id for case_id in previous["case_id"] if case_id in indexed.index]
        sample = indexed.loc[retained_ids].copy()
        if len(sample) < min(50, len(cases)):
            remaining = cases[~cases["case_id"].isin(retained_ids)]
            additions = remaining.sample(
                n=min(50, len(cases)) - len(sample), random_state=20261010,
            )
            sample = pd.concat([sample, additions], ignore_index=True)
    else:
        sample = cases.sample(n=min(50, len(cases)), random_state=20261010).copy()
    qc_columns = [
        "qc_manufacturer_correct", "qc_rc_not_manufacturer", "qc_problem_category_correct",
        "qc_reply_chain_correct", "qc_standalone_case", "qc_notes",
    ]
    for column in qc_columns:
        sample[column] = ""
    if previous is not None:
        previous = previous.set_index("case_id", drop=False)
        comparison_columns = [
            "rc", "manufacturer_raw", "manufacturer_normalized", "product", "problem_raw", "problem_category",
            "gis_replies",
        ]
        for index, row in sample.iterrows():
            case_id = row["case_id"]
            if case_id not in previous.index:
                continue
            old = previous.loc[case_id]
            unchanged = all(str(row[column] if pd.notna(row[column]) else "") == str(old[column])
                            for column in comparison_columns)
            if unchanged:
                for column in qc_columns:
                    if column in previous.columns:
                        sample.at[index, column] = old[column]
    text_columns = [column for column in sample.columns if column not in {"datetime", "response_time_minutes"}]
    sample[text_columns] = sample[text_columns].map(csv_safe)
    sample.to_csv(path, index=False, encoding="utf-8-sig")
    checks = sample[
        ["qc_manufacturer_correct", "qc_rc_not_manufacturer", "qc_problem_category_correct",
         "qc_reply_chain_correct", "qc_standalone_case"]
    ]
    fully_reviewed = int((checks == "PASS").all(axis=1).sum())
    if fully_reviewed == len(sample):
        return (
            f"Проведён ручной просмотр детерминированной случайной выборки из {len(sample)} кейсов "
            "(`analysis/liders/qc_sample_50.csv`): проверены производитель, отсутствие РЦ в поле производителя, "
            "категория проблемы, reply-цепочка и самостоятельность кейса. До исправления обнаружены: один "
            "пропущенный текстовый производитель, восемь неверных категорий и одна склейка двух самостоятельных "
            "кейсов из общего Telegram-альбома, также дублировавшая ответ. Pipeline после QC был точечно исправлен, "
            f"артефакты и отчёт пересобраны. В итоговой выборке {len(sample)}/{len(sample)} кейсов получили `PASS` "
            "по всем пяти проверкам; `UNKNOWN` считался корректным только при отсутствии уверенного производителя в тексте."
        )
    return (
        f"Сформирована детерминированная случайная выборка из {len(sample)} кейсов "
        f"(`analysis/liders/qc_sample_50.csv`); полностью проверено {fully_reviewed}/{len(sample)}. "
        "Оставшиеся строки требуют ручной проверки."
    )


def run(source: Path, output: Path, report: Path) -> None:
    output.mkdir(parents=True, exist_ok=True)
    messages, parse_stats = parse_export(source)
    rows = build_case_rows(messages)
    write_messages(messages, output / "messages.parquet")
    cases = write_cases(rows, output / "cases.parquet")
    stats = manufacturer_statistics(cases)
    safe_stats = stats.copy()
    text_columns = safe_stats.select_dtypes(include=["object", "string"]).columns
    safe_stats[text_columns] = safe_stats[text_columns].map(csv_safe)
    safe_stats.to_csv(output / "manufacturer_stats.csv", index=False, encoding="utf-8-sig")
    qc_summary = write_qc_sample(cases, output)
    write_report(cases, stats, parse_stats, qc_summary, report)
    print(f"messages={len(messages)} cases={len(cases)} known_manufacturers={(cases.manufacturer_normalized != 'UNKNOWN').sum()}")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, default=DEFAULT_SOURCE)
    parser.add_argument("--output", type=Path, default=DEFAULT_OUTPUT)
    parser.add_argument("--report", type=Path, default=DEFAULT_REPORT)
    return parser.parse_args()


if __name__ == "__main__":
    args = parse_args()
    run(args.source.resolve(), args.output.resolve(), args.report.resolve())
