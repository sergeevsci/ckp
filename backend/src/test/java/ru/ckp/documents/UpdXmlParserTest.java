package ru.ckp.documents;

import org.junit.jupiter.api.Test;
import ru.ckp.shared.ApiException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.*;

class UpdXmlParserTest {
    static String xml(String groups) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Файл ВерсФорм="5.03"><Документ Функция="СЧФДОП">
                  <СвСчФакт НомерДок="Тест-1" ДатаДок="08.11.2026"/>
                  <ТаблСчФакт><СведТов НомСтр="1" КолТов="2" ОКЕИ_Тов="796">
                    <ДопСведТов КодТов="MILK" ГТИН="04601234567893">%s</ДопСведТов>
                  </СведТов></ТаблСчФакт>
                </Документ></Файл>
                """.formatted(groups);
    }
    private UpdService.Input parse(String xml) { return UpdXmlParser.parse(xml.getBytes(StandardCharsets.UTF_8)); }
    @Test void extractsGroupsAndTransportParentWithoutDuplicatingCodes() {
        var result=parse(xml("""
                <НомСредИдентТов ИдентТрансУпак="box" ПрПартМарк="B-12">
                  <КИЗ>010460123456789321DEMO0001</КИЗ><КИЗ>010460123456789321DEMO0002</КИЗ>
                </НомСредИдентТов>
                """));
        assertThat(result.number()).isEqualTo("Тест-1");
        assertThat(result.date()).hasToString("2026-11-08");
        var line=result.lines().getFirst();
        assertThat(line.unit()).isEqualTo("PCS");
        assertThat(line.gtin()).isEqualTo("04601234567893");
        assertThat(line.groups()).hasSize(1);
        assertThat(line.groups().getFirst().transportPackage()).isEqualTo("box");
        assertThat(line.groups().getFirst().batchNumber()).isEqualTo("B-12");
        assertThat(line.groups().getFirst().identifiers()).hasSize(2);
    }
    @Test void windows1251AndXmlEscapingPreserveRaw() {
        String xml=xml("<НомСредИдентТов><КИЗ>010460123456789321A&amp;B</КИЗ></НомСредИдентТов>").replace("UTF-8","windows-1251");
        var result=UpdXmlParser.parse(xml.getBytes(Charset.forName("windows-1251")));
        assertThat(result.number()).isEqualTo("Тест-1");
        assertThat(result.lines().getFirst().groups().getFirst().identifiers().getFirst().raw()).isEqualTo("010460123456789321A&B");
    }
    @Test void packagesAndQuantityOnlyAreNotInventedAsIndividualCodes() {
        var result=parse(xml("<НомСредИдентТов><НомУпак>box</НомУпак></НомСредИдентТов><НомСредИдентТов КолВедМарк=\"5\"/>"));
        assertThat(result.lines().getFirst().groups().getFirst().identifiers().getFirst().kind()).isEqualTo("PACKAGE");
        assertThat(result.lines().getFirst().groups().get(1).quantityOnly()).isTrue();
        assertThat(result.lines().getFirst().groups().get(1).identifiers()).isEmpty();
    }
    @Test void noSilentUnitConversionOrInferringItemGtin() {
        var result=parse(xml("").replace("ОКЕИ_Тов=\"796\"","ОКЕИ_Тов=\"166\"").replace("ГТИН=\"04601234567893\"",""));
        assertThat(result.lines().getFirst().unit()).isEqualTo("OKEI:166");
        assertThat(result.lines().getFirst().gtin()).isNull();
    }
    @Test void rejectsDoctypeEntityAndXincludeWithoutReadingExternalResources() {
        for (String bad:new String[]{
                xml("").replace("<Файл", "<!DOCTYPE Файл [<!ENTITY secret SYSTEM 'file:///C:/Windows/win.ini'>]><Файл").replace("Тест-1","&secret;"),
                xml("").replace("<Файл", "<!DOCTYPE Файл SYSTEM 'http://127.0.0.1:9/external.dtd'><Файл"),
                xml("<xi:include xmlns:xi=\"http://www.w3.org/2001/XInclude\" href=\"file:///secret\"/>")})
            assertThatThrownBy(() -> parse(bad)).isInstanceOf(ApiException.class);
    }
    @Test void rejectsUnsupportedVersionFunctionMalformedAndDeepXml() {
        for (String bad:new String[]{xml("").replace("5.03","5.01"),xml("").replace("СЧФДОП","СЧФ"),
                xml("<unclosed>"),xml("<a>".repeat(70)+"</a>".repeat(70)),xml("").replace("08.11.2026","31.02.2026"),
                xml("<НомСредИдентТов><Unknown>code</Unknown></НомСредИдентТов>"),
                xml("").replace("ДатаДок=\"08.11.2026\"/>","ДатаДок=\"08.11.2026\"><ИспрДок НомИспр=\"1\" ДатаИспр=\"09.11.2026\"/></СвСчФакт>")})
            assertThatThrownBy(() -> parse(bad)).isInstanceOf(ApiException.class);
    }
    @Test void rejectsDuplicateHeadersAndMisplacedMarking() {
        assertThatThrownBy(() -> parse(xml("").replace("<ТаблСчФакт>","<СвСчФакт/><ТаблСчФакт>"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> parse(xml("").replace("</Файл>","<НомСредИдентТов/></Файл>"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> parse(xml("").replace("</Файл>","<КИЗ>unaccounted</КИЗ></Файл>"))).isInstanceOf(ApiException.class);
    }
}
