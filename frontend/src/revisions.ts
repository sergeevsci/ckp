import type { Issue, Product, Shipment, ShipmentLine } from './types';

export type ShipmentInput = Pick<Shipment, 'reference' | 'manufacturer' | 'plannedShipDate'> & {
  lines: (Omit<ShipmentLine, 'id' | 'codes'> & { codes: { raw: string }[] })[];
};

export function shipmentInput(shipment: Shipment | ShipmentInput): ShipmentInput {
  return {
    reference: shipment.reference, manufacturer: shipment.manufacturer, plannedShipDate: shipment.plannedShipDate,
    lines: shipment.lines.map(line => ({
      sku: line.sku, batchNumber: line.batchNumber, productionDate: line.productionDate, expiryDate: line.expiryDate,
      quantity: line.quantity, unit: line.unit, unitBarcode: line.unitBarcode, groupBarcode: line.groupBarcode,
      codes: line.codes.map(code => ({ raw: code.raw })),
    })),
  };
}

// Only line endings delimit codes. In particular GS (U+001D), spaces and duplicates survive.
export function rawCodes(text: string) {
  return text === '' ? [] : text.split(/\r\n|\n|\r/).map(raw => ({ raw }));
}

export function replacementInput(value: unknown): ShipmentInput {
  if (!value || typeof value !== 'object') throw new Error('Ожидается объект поставки.');
  const data = value as ShipmentInput;
  if (typeof data.reference !== 'string' || typeof data.manufacturer !== 'string' || typeof data.plannedShipDate !== 'string' || !Array.isArray(data.lines)) throw new Error('Нужны reference, manufacturer, plannedShipDate и lines.');
  for (const line of data.lines) {
    if (!line || ['sku', 'batchNumber', 'productionDate', 'expiryDate', 'unit'].some(field => typeof line[field as keyof typeof line] !== 'string')
      || typeof line.quantity !== 'number' || !Number.isFinite(line.quantity) || !Array.isArray(line.codes)
      || line.codes.some(code => !code || typeof code.raw !== 'string')) throw new Error('Проверьте поля строк поставки, количество и codes: [{raw}].');
  }
  return shipmentInput(data);
}

export function issueDestination(issue: Issue, shipment: Shipment) {
  if (issue.shipmentRevision !== (shipment.currentRevision ?? 1)) return 'HISTORY';
  if (issue.target === 'SHIPMENT' && issue.lineId && !shipment.lines.some(line => line.id === issue.lineId)) return 'HISTORY';
  return issue.target;
}

export function productRevisionInput(product: Product, value: unknown, reason: string, gtinCorrection: boolean) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Ожидается JSON-объект товара.');
  const data = value as Omit<Product, 'id' | 'currentRevision'>;
  if (data.sku !== product.sku) throw new Error('SKU нельзя изменить.');
  if (!reason.trim()) throw new Error('Укажите причину исправления.');
  if (data.gtin !== product.gtin && !gtinCorrection) throw new Error('Подтвердите исправление GTIN отдельным флажком.');
  return { expectedRevision: product.currentRevision ?? 1, reason: reason.trim(), gtinCorrection, data };
}
