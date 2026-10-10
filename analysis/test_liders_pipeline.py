import unittest
from datetime import datetime
from pathlib import Path
from tempfile import TemporaryDirectory

from analysis.liders_pipeline import (
    Message, block_graph, classify_problem, csv_safe, extract_manufacturer, is_issue, make_blocks,
    normalize_manufacturer, parse_export, plausible_entity, rc_from_text,
)


class LidersPipelineTest(unittest.TestCase):
    def test_categories(self):
        self.assertEqual("CHZ_MISSING", classify_problem("Ассорти макарун, нет ЧЗ"))
        self.assertEqual("CHZ_NOT_SCANNED", classify_problem("Не считывается ЧЗ ни сканером, ни приложением"))
        self.assertEqual("CHZ_DATE_MISMATCH", classify_problem("Неверно указан ОСГ в ЧЗ"))
        self.assertEqual("CHZ_NOT_IN_CIRCULATION", classify_problem("Марка не введена в оборот"))
        self.assertEqual("CHZ_WRONG_PRODUCT_GTIN", classify_problem("GTIN не найден"))
        self.assertEqual("CHZ_STATUS", classify_problem("ЧЗ: не для продажи"))
        self.assertEqual("CHZ_NOT_SCANNED", classify_problem("ЧЗ сканером не пробивается"))
        self.assertEqual("CHZ_DATE_MISMATCH", classify_problem("В ЧЗ срок годности больше на 4 дня"))
        self.assertEqual("CHZ_MISSING", classify_problem("Отсутствует маркировка"))
        self.assertEqual("CHZ_DATE_MISMATCH", classify_problem("Расхождение СГ в ЧЗ и на этикетке"))
        self.assertEqual("CHZ_DATE_MISMATCH", classify_problem("Расхождение дат изготовления на ИУ и в ЧЗ"))
        self.assertEqual("CHZ_DATE_MISMATCH", classify_problem("Разные ДИ на ИУ и ЧЗ"))
        self.assertEqual("CHZ_DATE_MISMATCH", classify_problem("1 день расхождение, и ЧЗ не сканируется"))
        self.assertEqual("CHZ_DATA_MISMATCH", classify_problem("В ЧЗ есть специи, на этикетке нет"))
        self.assertEqual("CHZ_NOT_SCANNED", classify_problem("Брак печати ЧЗ"))
        self.assertEqual("OTHER", classify_problem("Переклейка ЧЗ, оба кода бьются верно"))

    def test_manufacturer_normalization(self):
        self.assertEqual("ГАРДЕН", normalize_manufacturer('ООО «Гарден»'))
        self.assertEqual("ЯРАЗЯН", normalize_manufacturer("ИП Яразян"))
        self.assertFalse(plausible_entity("поставщик: КХ"))

    def test_rc(self):
        self.assertEqual("Вешки, Домодедово", rc_from_text("РЦ Вешки и Домодедово"))

    def test_same_timestamp_does_not_merge_independent_messages(self):
        dt = datetime(2026, 1, 1, 12, 0)
        messages = [
            Message(1, dt, "Технолог", "Нет ЧЗ", None, False, "messages.html", False, [1]),
            Message(2, dt, "Технолог", "Дополнительная информация", None, False, "messages.html", False, [2]),
        ]
        self.assertEqual(2, len(make_blocks(messages)))

    def test_confirmation_does_not_merge_with_joined_new_issue(self):
        dt = datetime(2026, 1, 1, 12, 0)
        messages = [
            Message(7745, dt, "Технолог", "Хорошо принимаем", None, False, "messages.html", False, [7745, 7747]),
            Message(7746, dt, "Технолог", "РЦ Шушары, ЧЗ не для продажи", None, True, "messages.html", True, [7745, 7746, 7747]),
        ]
        blocks = make_blocks(messages)
        self.assertEqual(2, len(blocks))
        self.assertFalse(is_issue(blocks[0].text))
        self.assertTrue(is_issue(blocks[1].text))

    def test_album_does_not_merge_two_independent_issues(self):
        dt = datetime(2026, 1, 1, 12, 0)
        messages = [
            Message(63, dt, "Технолог", "ООО ГТФ\nРасхождение срока в ЧЗ", None, False, "messages.html", False, [63, 79]),
            Message(79, dt, "Технолог", "Родные продукты\nРасхождение срока в ЧЗ", None, True, "messages.html", True, [63, 79]),
        ]
        aliases = {"ГТФ": "ГТФ ООО", "РОДНЫЕ ПРОДУКТЫ": "Родные продукты ООО"}
        self.assertEqual(2, len(make_blocks(messages, aliases)))

    def test_split_album_replies_use_exact_message_ids(self):
        dt = datetime(2026, 1, 1, 12, 0)
        messages = [
            Message(63, dt, "Технолог", "ООО ГТФ\nРасхождение срока в ЧЗ", None, False, "messages.html", False, [63, 79]),
            Message(79, dt, "Технолог", "Родные продукты\nРасхождение срока в ЧЗ", None, True, "messages.html", True, [63, 79]),
            Message(83, dt, "ГИС", "Примите первый товар", 63, False, "messages.html", False, [83]),
            Message(84, dt, "ГИС", "Примите второй товар", 79, False, "messages.html", False, [84]),
        ]
        aliases = {"ГТФ": "ГТФ ООО", "РОДНЫЕ ПРОДУКТЫ": "Родные продукты ООО"}
        blocks = make_blocks(messages, aliases)
        children, _ = block_graph(blocks)
        self.assertEqual({2}, children[0])
        self.assertEqual({3}, children[1])

    def test_false_case_updates_are_not_issues(self):
        updates = [
            "Хорошо, остальные позиции возвращаем ЧЗ не исправили",
            "не приняли, поправят ЧЗ могут встать повторно",
            "Доброе утро! ЧЗ поправят, могут встать повторно",
            "ЧЗ указано верно. Ошибка в 1с. Принимаем",
            "Соответственно мы возвращаем, так как маркировки нет! Спасибо",
        ]
        self.assertTrue(all(not is_issue(text) for text in updates))

    def test_recall_audit_manufacturer_regressions(self):
        aliases = {
            "КХ МАКАРОВА И.М.": "КХ МАКАРОВА И.М. ООО",
            "ИССО": "ИССО ООО",
            "ИНДЕ ГРУП РУС": "ИНДЕ ГРУП РУС ООО",
            "РЕСТОРАН ДОМА": "Ресторан дома кулинарная фабрика ООО",
            "ИНСТАНТА РУС": "ИНСТАНТА РУС ООО",
            "МЕРЕНГА": "МЕРЕНГА ООО",
            "ПЕКО": "ХЛЕБОКОМБИНАТ ПЕКО ООО",
            "КОЧЕТКОВ ГРИГОРИЙ АНДРЕЕВИЧ": "Кочетков Григорий Андреевич ИП",
        }
        examples = {
            "Ресторан дома.\nВ ЧЗ дата изготовления неверная": "РЕСТОРАН ДОМА КУЛИНАРНАЯ ФАБРИКА",
            "Вешки\nИнстанта рус\nКофе\nНе введен в оборот": "ИНСТАНТА РУС",
            "Спасибо, так же и у поставщика Меренга, везде отсутствуют ЧЗ": "МЕРЕНГА",
            "Мартиросян Николай\nГалета со сливой\nОтсутствует ЧЗ": "МАРТИРОСЯН НИКОЛАЙ",
            "ПЕКО\nПолоска с брусникой\nОтсутствует ЧЗ": "ХЛЕБОКОМБИНАТ ПЕКО",
            "Государственное предприятие Кондитерская фабрика Витьба\nСомнительный в ЧЗ": "ГОСУДАРСТВЕННОЕ ПРЕДПРИЯТИЕ КОНДИТЕРСКАЯ ФАБРИКА ВИТЬБА",
            "Рус, Кочетков Григорий Андреевич, десерт, ЧЗ не для продажи": "КОЧЕТКОВ ГРИГОРИЙ АНДРЕЕВИЧ",
            "Рус, Азия лайф, салфетки, нет ЧЗ": "АЗИЯ ЛАЙФ",
            "Холодец Мясокомбинат Эко. Нет ЧЗ": "МЯСОКОМБИНАТ ЭКО",
            "РЦ Вешки\nАгрокомбинат Колос СЗАО\nЧЗ отклеивается": "АГРОКОМБИНАТ КОЛОС",
            "Кондитерские технологии\nОтсутствует ЧЗ": "КОНДИТЕРСКИЕ ТЕХНОЛОГИИ",
        }
        for text, expected in examples.items():
            with self.subTest(text=text):
                self.assertEqual(expected, normalize_manufacturer(extract_manufacturer(text, aliases)))

        reply_examples = {
            "Да, по КХ МАКАРОВА И.М. ООО у них маркировка с 01.10": "МАКАРОВА И.М",
            "ИССО ООО - если повторно встанут, сможете принять": "ИССО",
            "не принимать от поставщика ИНДЕ ГРУП РУС ООО этот товар": "ИНДЕ ГРУП РУС",
        }
        for text, expected in reply_examples.items():
            with self.subTest(reply=text):
                self.assertEqual(
                    expected,
                    normalize_manufacturer(extract_manufacturer(text, aliases, allow_unlabelled=False)),
                )

    def test_initials_name_before_problem_is_manufacturer(self):
        text = "Мустаева О.Н. Возврат.\nСыворотка для лица. Отсутствует ЧЗ"
        self.assertEqual("МУСТАЕВА О.Н", normalize_manufacturer(extract_manufacturer(text, {})))

    def test_csv_formula_is_escaped(self):
        for prefix in "=+-@":
            with self.subTest(prefix=prefix):
                self.assertEqual("'" + prefix + "payload", csv_safe(prefix + "payload"))

    def test_html_parser_keeps_text_media_and_reply(self):
        page = '''<div class="history">
        <div class="message service" id="message-1"><div class="body details">date</div></div>
        <div class="message default clearfix" id="message1"><div class="body">
        <div class="pull_right date details" title="01.06.2026 12:00:00 UTC+03:00"></div>
        <div class="from_name">Технолог</div><div class="media_wrap"></div>
        <div class="text">РЦ Вешки. ООО Гарден. Нет ЧЗ</div></div></div>
        <div class="message default clearfix" id="message2"><div class="body">
        <div class="pull_right date details" title="01.06.2026 12:01:00 UTC+03:00"></div>
        <div class="from_name">ГИС</div><div class="reply_to details"><a href="#go_to_message1">x</a></div>
        <div class="text">Принимайте</div><span class="reactions"><span>👍</span></span></div></div>
        <div class="message default clearfix joined" id="message3"><div class="body">
        <div class="pull_right date details" title="01.06.2026 12:02:00 UTC+03:00"></div>
        <div class="media_wrap"></div></div></div></div>'''
        with TemporaryDirectory() as folder:
            source = Path(folder)
            for index in range(1, 15):
                name = "messages.html" if index == 1 else f"messages{index}.html"
                (source / name).write_text(page if index == 1 else '<div class="history"></div>', encoding="utf-8")
            messages, stats = parse_export(source)
        self.assertEqual(2, len(messages))
        self.assertTrue(messages[0].has_media)
        self.assertEqual(1, messages[1].reply_to)
        self.assertEqual("ГИС", messages[1].author)
        self.assertEqual(1, stats["media_only_removed"])


if __name__ == "__main__":
    unittest.main()
