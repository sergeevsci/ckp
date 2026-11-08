export const catalogTemplate = {
  products: [{
    sku: 'MILK-001', name: 'Молоко 3,2%, 1 л', gtin: '04601234567893', unit: 'PCS',
    productGroup: 'milk', veterinaryRequired: false,
    barcodes: [{ kind: 'UNIT', value: '4601234567893', format: 'EXACT' }, { kind: 'GROUP', value: '14601234567890', format: 'EXACT' }],
  }],
};

export const shipmentTemplate = {
  reference: 'Поставка-001', manufacturer: 'Название производителя', plannedShipDate: '2026-11-10',
  lines: [{
    sku: 'MILK-001', batchNumber: 'Партия-001', productionDate: '2026-11-01', expiryDate: '2026-11-15',
    quantity: 1, unit: 'PCS', unitBarcode: '4601234567893', groupBarcode: '14601234567890',
    codes: [{ raw: 'Вставьте полный код маркировки' }],
  }],
};

export const demoScenarios = [
  ['GOOD', 'Без ошибок в демо'], ['BAD_STATUS', 'Недопустимый статус кода'],
  ['GTIN_MISMATCH', 'Несоответствие GTIN'], ['DUPLICATE', 'Дубликат кода'],
  ['BARCODE_MISMATCH', 'Несоответствие штрихкода'], ['BAD_DATES', 'Некорректные даты'],
  ['BAD_QUANTITY', 'Несоответствие количества'], ['MISSING_VSD', 'Отсутствует ВСД'],
  ['VSD_BATCH_MISMATCH', 'ВСД другой партии'], ['UNAVAILABLE', 'Источник недоступен'],
  ['MULTI_BATCH', 'Несколько партий: 65 кодов, первые 25 в демо-КИТУ'],
  ['INVALID_AGGREGATION', 'Некорректная агрегация · HOLD'],
] as const;
