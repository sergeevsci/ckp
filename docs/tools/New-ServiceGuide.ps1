param(
    [string]$Source = (Join-Path $PSScriptRoot '..\ЦКП_Описание_сервиса_доступы_и_настройки.md'),
    [string]$Output = (Join-Path $PSScriptRoot '..\ЦКП_Описание_сервиса_доступы_и_настройки.docx'),
    [switch]$Brief
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
$lines = [IO.File]::ReadAllLines((Resolve-Path $Source), [Text.Encoding]::UTF8)
$body = [Text.StringBuilder]::new()
$ns = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'

function Escape-Xml([string]$Value) { return [Security.SecurityElement]::Escape($Value) }
function Text-Run([string]$Text, [string]$Properties = '') {
    return '<w:r>' + $(if ($Properties) { '<w:rPr>' + $Properties + '</w:rPr>' }) + '<w:t xml:space="preserve">' + (Escape-Xml $Text) + '</w:t></w:r>'
}
function Inline-Runs([string]$Text) {
    $result = [Text.StringBuilder]::new()
    foreach ($part in [regex]::Split($Text, '(\*\*[^*]+\*\*|`[^`]+`)')) {
        if ($part.StartsWith('**') -and $part.EndsWith('**') -and $part.Length -gt 4) {
            [void]$result.Append((Text-Run $part.Substring(2,$part.Length-4) '<w:b/>'))
        } elseif ($part.StartsWith('`') -and $part.EndsWith('`') -and $part.Length -gt 2) {
            [void]$result.Append((Text-Run $part.Substring(1,$part.Length-2) '<w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/><w:sz w:val="19"/>'))
        } else { [void]$result.Append((Text-Run $part)) }
    }
    return $result.ToString()
}
function Paragraph([string]$Text, [string]$Style = 'Normal', [string]$Extra = '') {
    return '<w:p><w:pPr><w:pStyle w:val="' + $Style + '"/>' + $Extra + '</w:pPr>' + (Inline-Runs $Text) + '</w:p>'
}
function Page-Break { return '<w:p><w:r><w:br w:type="page"/></w:r></w:p>' }

[void]$body.Append((Paragraph 'ЦКП' 'CoverTitle'))
[void]$body.Append((Paragraph 'Цифровой Контроль Партии' 'CoverSubtitle'))
$title = if ($Brief) { 'Что мы уже можем • 0.4.0' } else { 'Подробное описание сервиса' }
[void]$body.Append((Paragraph $title 'CoverSubtitle'))
[void]$body.Append((Paragraph 'Проверка • Исправление • Новая версия • История' 'Lead'))
[void]$body.Append((Paragraph $(if ($Brief) { 'Короткая памятка владельцу продукта' } else { 'Руководство для владельца продукта, пользователей и технического администратора' }) 'Normal'))
[void]$body.Append((Paragraph 'Редакция от 23 ноября 2026 года' 'Meta'))
[void]$body.Append((Paragraph 'Кандидат 0.4.0 • DRAFT • Browser E2E и итоговый Compose smoke ожидаются' 'Meta'))
[void]$body.Append((Paragraph 'Backend: 262 теста PASS. Frontend: 27 тестов и production build PASS. Готовность релиза будет подтверждена только после оставшихся проверок.' 'Callout'))
[void]$body.Append((Paragraph 'MOCK обозначает имитацию. Успешный учебный сценарий не подтверждает реальную готовность к отгрузке.' 'Callout'))
[void]$body.Append((Page-Break))
if (-not $Brief) {
[void]$body.Append((Paragraph 'Содержание' 'TOCTitle'))
$sections = @($lines | Where-Object { $_ -match '^# ' } | ForEach-Object { $_.Substring(2) })
for ($i=0; $i -lt $sections.Count; $i++) {
    [void]$body.Append('<w:p><w:pPr><w:pStyle w:val="TOCEntry"/></w:pPr><w:hyperlink w:anchor="section' + ($i+1) + '">' + (Text-Run $sections[$i] '<w:color w:val="155E75"/>') + '</w:hyperlink></w:p>')
}
[void]$body.Append((Paragraph 'Пользователю: разделы 4–8, 15–22. Администратору: разделы 8–14, 18, 22–23. Руководителю: разделы 1–5, 17–23.' 'Callout'))
[void]$body.Append((Page-Break))
}

$section = 0
$inCode = $false
for ($i=0; $i -lt $lines.Count; $i++) {
    $line = $lines[$i]
    if ($line -match '^```') { $inCode = -not $inCode; continue }
    if ($inCode) {
        [void]$body.Append('<w:p><w:pPr><w:pStyle w:val="Code"/></w:pPr>' + (Text-Run $line) + '</w:p>')
        continue
    }
    if ([string]::IsNullOrWhiteSpace($line)) { continue }
    if ($line -match '^# (.+)$') {
        $section++
        [void]$body.Append('<w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:bookmarkStart w:id="' + $section + '" w:name="section' + $section + '"/>' + (Text-Run $Matches[1]) + '<w:bookmarkEnd w:id="' + $section + '"/></w:p>')
        continue
    }
    if ($line -match '^## (.+)$') { [void]$body.Append((Paragraph $Matches[1] 'Heading2')); continue }
    if ($line.StartsWith('|')) {
        $rows = [Collections.Generic.List[object]]::new()
        while ($i -lt $lines.Count -and $lines[$i].StartsWith('|')) {
            if ($lines[$i] -notmatch '^\|[\s:|\-]+\|$') {
                $cells = @($lines[$i].Trim().Trim('|').Split('|') | ForEach-Object { $_.Trim() })
                $rows.Add($cells)
            }
            $i++
        }
        $i--
        $count = $rows[0].Count
        $widths = if ($count -eq 2) { @(3100,6538) } elseif ($count -eq 3) { @(2400,3800,3438) } else { @(for ($c=0;$c -lt $count;$c++) { [int](9638/$count) }) }
        [void]$body.Append('<w:tbl><w:tblPr><w:tblW w:w="9638" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblBorders><w:top w:val="single" w:sz="4" w:color="D6DFE7"/><w:left w:val="single" w:sz="4" w:color="D6DFE7"/><w:bottom w:val="single" w:sz="4" w:color="D6DFE7"/><w:right w:val="single" w:sz="4" w:color="D6DFE7"/><w:insideH w:val="single" w:sz="4" w:color="D6DFE7"/><w:insideV w:val="single" w:sz="4" w:color="D6DFE7"/></w:tblBorders><w:tblCellMar><w:top w:w="95" w:type="dxa"/><w:left w:w="110" w:type="dxa"/><w:bottom w:w="95" w:type="dxa"/><w:right w:w="110" w:type="dxa"/></w:tblCellMar></w:tblPr><w:tblGrid>')
        foreach ($width in $widths) { [void]$body.Append('<w:gridCol w:w="' + $width + '"/>') }
        [void]$body.Append('</w:tblGrid>')
        for ($r=0;$r -lt $rows.Count;$r++) {
            [void]$body.Append('<w:tr><w:trPr><w:cantSplit/>' + $(if ($r -eq 0) { '<w:tblHeader/>' }) + '</w:trPr>')
            for ($c=0;$c -lt $count;$c++) {
                $fill = if ($r -eq 0) { '183B56' } elseif ($r % 2 -eq 0) { 'F1F5F9' } else { 'FFFFFF' }
                $style = if ($r -eq 0) { 'TableHead' } else { 'TableText' }
                [void]$body.Append('<w:tc><w:tcPr><w:tcW w:w="' + $widths[$c] + '" w:type="dxa"/><w:shd w:val="clear" w:fill="' + $fill + '"/><w:vAlign w:val="top"/></w:tcPr>' + (Paragraph $rows[$r][$c] $style) + '</w:tc>')
            }
            [void]$body.Append('</w:tr>')
        }
        [void]$body.Append('</w:tbl>' + (Paragraph '' 'TableAfter'))
        continue
    }
    if ($line.StartsWith('- ')) { [void]$body.Append((Paragraph ('• ' + $line.Substring(2)) 'Bullet')); continue }
    [void]$body.Append((Paragraph $line))
}
if ($inCode) { throw 'Unclosed fenced code block in source' }

$styles = @'
<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/><w:sz w:val="22"/><w:lang w:val="ru-RU"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="276" w:lineRule="auto"/><w:widowControl/></w:pPr></w:pPrDefault></w:docDefaults>
<w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:keepLines/><w:spacing w:before="300" w:after="160"/><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:color w:val="183B56"/><w:sz w:val="32"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:pPr><w:keepNext/><w:keepLines/><w:spacing w:before="200" w:after="100"/><w:outlineLvl w:val="1"/></w:pPr><w:rPr><w:b/><w:color w:val="155E75"/><w:sz w:val="26"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="CoverTitle"><w:name w:val="Cover Title"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="1550" w:after="200"/></w:pPr><w:rPr><w:b/><w:sz w:val="88"/><w:color w:val="183B56"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="CoverSubtitle"><w:name w:val="Cover Subtitle"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="220"/></w:pPr><w:rPr><w:sz w:val="38"/><w:color w:val="183B56"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Lead"><w:name w:val="Lead"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="100" w:after="300"/></w:pPr><w:rPr><w:sz w:val="27"/><w:color w:val="155E75"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Meta"><w:name w:val="Meta"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="160" w:after="100"/></w:pPr><w:rPr><w:color w:val="64748B"/><w:sz w:val="20"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Callout"><w:name w:val="Callout"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="180" w:after="180"/><w:shd w:val="clear" w:fill="E9F2F7"/><w:ind w:left="160" w:right="160"/></w:pPr><w:rPr><w:color w:val="183B56"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="TOCTitle"><w:name w:val="Contents Title"/><w:basedOn w:val="Heading1"/><w:pPr><w:outlineLvl w:val="9"/></w:pPr></w:style>
<w:style w:type="paragraph" w:styleId="TOCEntry"><w:name w:val="Contents Entry"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="110"/></w:pPr></w:style>
<w:style w:type="paragraph" w:styleId="Bullet"><w:name w:val="Bullet"/><w:basedOn w:val="Normal"/><w:pPr><w:ind w:left="220" w:hanging="220"/><w:spacing w:after="80"/></w:pPr></w:style>
<w:style w:type="paragraph" w:styleId="Code"><w:name w:val="Code"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="0" w:after="0" w:line="220" w:lineRule="auto"/><w:shd w:val="clear" w:fill="F1F5F9"/><w:ind w:left="100" w:right="100"/></w:pPr><w:rPr><w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/><w:sz w:val="17"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="TableText"><w:name w:val="Table Text"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="30" w:line="245" w:lineRule="auto"/></w:pPr><w:rPr><w:sz w:val="20"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="TableHead"><w:name w:val="Table Header"/><w:basedOn w:val="TableText"/><w:rPr><w:b/><w:color w:val="FFFFFF"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="TableAfter"><w:name w:val="Table Spacing"/><w:basedOn w:val="Normal"/><w:pPr><w:spacing w:after="40" w:line="80" w:lineRule="exact"/></w:pPr></w:style>
</w:styles>
'@
$document = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document xmlns:w="' + $ns + '" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><w:body>' + $body.ToString() + '<w:sectPr><w:headerReference w:type="default" r:id="rIdHeader"/><w:footerReference w:type="default" r:id="rIdFooter"/><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="567" w:footer="567" w:gutter="0"/><w:titlePg/></w:sectPr></w:body></w:document>'
$header = '<?xml version="1.0" encoding="UTF-8"?><w:hdr xmlns:w="' + $ns + '"><w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="4" w:color="D6DFE7"/></w:pBdr></w:pPr>' + (Text-Run ('ЦКП • ' + $title + ' • DRAFT') '<w:color w:val="64748B"/><w:sz w:val="18"/>') + '</w:p></w:hdr>'
$footer = '<?xml version="1.0" encoding="UTF-8"?><w:ftr xmlns:w="' + $ns + '"><w:p><w:pPr><w:jc w:val="right"/></w:pPr>' + (Text-Run 'ЦКП | 23.11.2026 | Кандидат 0.4.0 | Страница ' '<w:color w:val="64748B"/><w:sz w:val="18"/>') + '<w:fldSimple w:instr="PAGE"><w:r><w:t>1</w:t></w:r></w:fldSimple></w:p></w:ftr>'
$types = '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/><Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/><Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/><Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/><Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/></Types>'
$rootRels = '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rIdDocument" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/><Relationship Id="rIdCore" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/></Relationships>'
$docRels = '<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rIdStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/><Relationship Id="rIdSettings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/><Relationship Id="rIdHeader" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/><Relationship Id="rIdFooter" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/></Relationships>'
$settings = '<?xml version="1.0" encoding="UTF-8"?><w:settings xmlns:w="' + $ns + '"><w:defaultTabStop w:val="720"/><w:updateFields w:val="true"/><w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat></w:settings>'
$core = '<?xml version="1.0" encoding="UTF-8"?><cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:dcterms="http://purl.org/dc/terms/" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><dc:title>' + (Escape-Xml ('ЦКП — ' + $title)) + '</dc:title><dc:subject>Кандидат 0.4.0 — DRAFT; итоговая проверка не завершена</dc:subject><dc:creator>Проект ЦКП</dc:creator><dc:language>ru-RU</dc:language><cp:revision>3</cp:revision><dcterms:created xsi:type="dcterms:W3CDTF">2026-11-23T00:00:00Z</dcterms:created></cp:coreProperties>'
$parts = [ordered]@{
    '[Content_Types].xml'=$types; '_rels/.rels'=$rootRels; 'docProps/core.xml'=$core;
    'word/document.xml'=$document; 'word/styles.xml'=$styles; 'word/settings.xml'=$settings;
    'word/_rels/document.xml.rels'=$docRels; 'word/header1.xml'=$header; 'word/footer1.xml'=$footer
}
# Validate all XML before creating the package; no external Office library is needed.
foreach ($part in $parts.GetEnumerator()) { $null = [xml]$part.Value }
$outputPath = [IO.Path]::GetFullPath($Output)
$stream = [IO.File]::Open($outputPath, [IO.FileMode]::Create)
$zip = [IO.Compression.ZipArchive]::new($stream, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($part in $parts.GetEnumerator()) {
        $entry = $zip.CreateEntry($part.Key, [IO.Compression.CompressionLevel]::Optimal)
        $writer = [IO.StreamWriter]::new($entry.Open(), [Text.UTF8Encoding]::new($false))
        try { $writer.Write($part.Value) } finally { $writer.Dispose() }
    }
} finally { $zip.Dispose(); $stream.Dispose() }
$wordCount = [regex]::Matches(($lines -join ' '), '\S+').Count
Write-Output "Created: $outputPath"
Write-Output "Sections: $section; source words: $wordCount; package parts: $($parts.Count)"
