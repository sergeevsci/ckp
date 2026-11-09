package ru.ckp.documents;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;
import ru.ckp.shared.ApiException;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;

/** Extracts only marking evidence from the seller title 5.03; NOT full XSD, signature or accounting validation. */
public final class UpdXmlParser {
    private UpdXmlParser() {}
    public static UpdService.Input parse(byte[] bytes) {
        if (bytes==null || bytes.length==0 || bytes.length>3*1024*1024) throw ApiException.invalid("XML должен быть не более 3 MiB");
        try {
            var factory=DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd",false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth","64");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/elementAttributeLimit","100");
            var builder=factory.newDocumentBuilder();
            builder.setEntityResolver((publicId,systemId) -> { throw new SAXException("External entities forbidden"); });
            builder.setErrorHandler(new DefaultHandler() {
                @Override public void error(SAXParseException e) throws SAXException { throw e; }
                @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
            });
            var dom=builder.parse(new ByteArrayInputStream(bytes));
            var root=dom.getDocumentElement();
            if (!"Файл".equals(root.getTagName()) || !"5.03".equals(root.getAttribute("ВерсФорм")))
                throw ApiException.invalid("Поддерживается только титул продавца УПД XML версии 5.03");
            var all=root.getElementsByTagName("*");
            if (all.getLength()>40000) throw ApiException.invalid("Слишком много XML-элементов");
            for (int i=0;i<all.getLength();i++) if (all.item(i).getNamespaceURI()!=null)
                throw ApiException.invalid("Пространства имён и XInclude в УПД не поддерживаются");
            if (root.getNamespaceURI()!=null) throw ApiException.invalid("Пространства имён в УПД не поддерживаются");
            Element document=one(root,"Документ",true);
            if (!Set.of("СЧФДОП","ДОП").contains(document.getAttribute("Функция")))
                throw ApiException.invalid("Ожидается УПД с функцией СЧФДОП или ДОП");
            Element header=one(document,"СвСчФакт",true);
            if (one(header,"ИспрДок",false)!=null || one(header,"ИспрСчФ",false)!=null)
                throw ApiException.invalid("Исправительные УПД пока не поддерживаются");
            var table=one(document,"ТаблСчФакт",true);
            var rows=children(table,"СведТов");
            if (rows.isEmpty() || rows.size()>500) throw ApiException.invalid("УПД должен содержать от 1 до 500 строк");
            var lines=new ArrayList<UpdService.Line>();
            int groupCount=0,identifierCount=0,textIdentifierCount=0;
            for (var row:rows) {
                var extra=one(row,"ДопСведТов",false);
                var groups=new ArrayList<UpdService.Group>();
                for (var marking:children(extra,"НомСредИдентТов")) {
                    if (++groupCount>10000) throw ApiException.invalid("Слишком много групп маркировки");
                    var identifiers=new ArrayList<UpdService.Identifier>();
                    for (var child:children(marking,null)) {
                        String kind=switch(child.getTagName()) {
                            case "КИЗ" -> "CODE";
                            case "НомУпак" -> "PACKAGE";
                            default -> throw ApiException.invalid("Неподдерживаемый элемент маркировки: "+child.getTagName());
                        };
                        if (!children(child,null).isEmpty()) throw ApiException.invalid("Идентификатор должен быть текстом");
                        identifiers.add(new UpdService.Identifier(kind,child.getTextContent()));
                        textIdentifierCount++;
                    }
                    String pack=attr(marking,"ИдентТрансУпак");
                    identifierCount+=identifiers.size()+(pack==null?0:1);
                    if (identifierCount>10000) throw ApiException.invalid("Не более 10000 идентификаторов в УПД");
                    groups.add(new UpdService.Group(pack,attr(marking,"ПрПартМарк"),marking.hasAttribute("КолВедМарк"),identifiers));
                }
                String unit=attr(row,"ОКЕИ_Тов");
                if ("796".equals(unit)) unit="PCS";
                else if (unit!=null) unit="OKEI:"+unit;
                String quantity=attr(row,"КолТов");
                // Missing item GTIN/SKU stays missing: never infer the expected product from the code being checked.
                lines.add(new UpdService.Line(required(row,"НомСтр"),attr(extra,"КодТов"),attr(extra,"ГТИН"),
                        quantity==null?null:new BigDecimal(quantity),unit,groups));
            }
            if (root.getElementsByTagName("НомСредИдентТов").getLength()!=groupCount
                    || root.getElementsByTagName("КИЗ").getLength()+root.getElementsByTagName("НомУпак").getLength()!=textIdentifierCount
                    || root.getElementsByTagName("СведТов").getLength()!=rows.size())
                throw ApiException.invalid("Неподдерживаемое расположение строк или маркировки в XML");
            return new UpdService.Input(required(header,"НомерДок"),LocalDate.parse(required(header,"ДатаДок"),
                    DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)),lines);
        } catch (ApiException e) { throw e; }
        catch (Exception e) { throw ApiException.invalid("Некорректный или неподдерживаемый XML УПД; DTD и внешние ссылки запрещены"); }
    }
    private static String attr(Element element,String name) {
        return element==null || !element.hasAttribute(name)?null:element.getAttribute(name);
    }
    private static String required(Element element,String name) {
        String value=attr(element,name);
        if (value==null || value.isBlank()) throw ApiException.invalid("В XML отсутствует обязательный атрибут "+name);
        return value;
    }
    private static Element one(Element parent,String name,boolean required) {
        var matches=children(parent,name);
        if (matches.size()>1 || required && matches.isEmpty()) throw ApiException.invalid("Ожидается один элемент "+name);
        return matches.isEmpty()?null:matches.getFirst();
    }
    private static List<Element> children(Element parent,String name) {
        var result=new ArrayList<Element>();
        if (parent!=null) for (var node=parent.getFirstChild();node!=null;node=node.getNextSibling())
            if (node instanceof Element element && (name==null || name.equals(element.getTagName()))) result.add(element);
        return result;
    }
}
