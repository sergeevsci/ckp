/** Deliberately limited format: UTF-8, comma delimiter, exact ordered headers. */
export const csvHeaders = {
  catalog: ['sku', 'name', 'gtin', 'unit', 'productGroup', 'veterinaryRequired', 'unitBarcode', 'groupBarcode'],
  shipment: ['reference', 'manufacturer', 'plannedShipDate', 'sku', 'batchNumber', 'productionDate', 'expiryDate', 'quantity', 'unit', 'unitBarcode', 'groupBarcode', 'raw'],
} as const;

export type CsvKind = keyof typeof csvHeaders;
export const MAX_IMPORT_BYTES = 5 * 1024 * 1024;
const MAX_ROWS = 10_000;

export function parseCsv(source: string): string[][] {
  if (source.length > MAX_IMPORT_BYTES) throw new Error('CSV превышает лимит 5 МБ.');
  const text = source.startsWith('\uFEFF') ? source.slice(1) : source;
  const rows: string[][] = [];
  let row: string[] = [];
  let field = '';
  let state: 'bare' | 'quoted' | 'closed' = 'bare';
  function cell() {
    row.push(field); field = ''; state = 'bare';
    if (row.length > 12) throw new Error('CSV: поддерживается не более 12 колонок.');
  }
  function record() {
    cell(); rows.push(row); row = [];
    if (rows.length > MAX_ROWS + 1) throw new Error('CSV содержит больше 10 000 строк данных.');
  }
  for (let index = 0; index < text.length; index++) {
    const char = text[index];
    if (state === 'quoted') {
      if (char === '"') {
        if (text[index + 1] === '"') { field += '"'; index++; }
        else state = 'closed';
      } else field += char;
      continue;
    }
    if (char === ',') { cell(); continue; }
    if (char === '\n' || char === '\r') {
      if (char === '\r') {
        if (text[index + 1] !== '\n') throw new Error('Переводы строк CSV: только LF или CRLF.');
        index++;
      }
      record(); continue;
    }
    if (state === 'closed') throw new Error(`CSV: лишний символ после закрывающей кавычки, запись ${rows.length + 1}.`);
    if (char === '"') {
      if (field.length) throw new Error(`CSV: кавычка внутри неэкранированного поля, запись ${rows.length + 1}.`);
      state = 'quoted';
    } else field += char;
  }
  if (state === 'quoted') throw new Error('CSV: незакрытая кавычка.');
  if (field.length || row.length || state === 'closed') record();
  return rows;
}

function records(source: string, kind: CsvKind): Record<string, string>[] {
  const [header, ...rows] = parseCsv(source);
  const expected = csvHeaders[kind];
  if (!header || header.length !== expected.length || header.some((value, index) => value !== expected[index])) {
    throw new Error(`CSV: ожидается точный заголовок ${expected.join(',')}`);
  }
  if (!rows.length) throw new Error('CSV не содержит строк данных.');
  return rows.map((row, index) => {
    if (row.length !== header.length) throw new Error(`CSV: запись ${index + 2} содержит ${row.length} полей вместо ${header.length}.`);
    return Object.fromEntries(header.map((key, column) => [key, row[column]]));
  });
}

export function importCsv(source: string, kind: CsvKind): unknown {
  const rows = records(source, kind);
  if (kind === 'catalog') {
    const seen = new Set<string>();
    return { products: rows.map((row, index) => {
      if (!['true', 'false'].includes(row.veterinaryRequired)) throw new Error(`CSV: veterinaryRequired в записи ${index + 2} должен быть true или false.`);
      if (seen.has(row.sku)) throw new Error(`CSV: повтор SKU в записи ${index + 2}. Один товар — одна запись.`);
      seen.add(row.sku);
      return {
        sku: row.sku, name: row.name, gtin: row.gtin, unit: row.unit,
        productGroup: row.productGroup, veterinaryRequired: row.veterinaryRequired === 'true',
        barcodes: [
          ...(row.unitBarcode ? [{ kind: 'UNIT', value: row.unitBarcode, format: 'EXACT' }] : []),
          ...(row.groupBarcode ? [{ kind: 'GROUP', value: row.groupBarcode, format: 'EXACT' }] : []),
        ],
      };
    }) };
  }

  const first = rows[0];
  const lines = new Map<string, {
    sku: string; batchNumber: string; productionDate: string; expiryDate: string;
    quantity: number; unit: string; unitBarcode: string; groupBarcode: string; codes: { raw: string }[];
  }>();
  for (const [index, row] of rows.entries()) {
    if (['reference', 'manufacturer', 'plannedShipDate'].some(key => row[key] !== first[key])) {
      throw new Error(`CSV: реквизиты поставки в записи ${index + 2} отличаются. Один файл — одна поставка.`);
    }
    if (!/^\d{1,9}(?:\.\d{1,3})?$/.test(row.quantity) || Number(row.quantity) <= 0) {
      throw new Error(`CSV: quantity в записи ${index + 2} — положительное число, до 9 цифр и 3 знаков после точки.`);
    }
    // Include the original quantity text: no normalization, guessing, summing or deduplication.
    const key = JSON.stringify(csvHeaders.shipment.slice(3, -1).map(column => row[column]));
    const existing = lines.get(key);
    if (existing) existing.codes.push({ raw: row.raw });
    else lines.set(key, {
      sku: row.sku, batchNumber: row.batchNumber, productionDate: row.productionDate, expiryDate: row.expiryDate,
      quantity: Number(row.quantity), unit: row.unit, unitBarcode: row.unitBarcode, groupBarcode: row.groupBarcode,
      codes: [{ raw: row.raw }],
    });
  }
  return { reference: first.reference, manufacturer: first.manufacturer, plannedShipDate: first.plannedShipDate, lines: [...lines.values()] };
}
