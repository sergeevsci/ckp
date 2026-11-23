export type Role = 'ADMIN' | 'OPERATOR' | 'VIEWER';

export interface User {
  id: string;
  username: string;
  displayName: string;
  organizationId: string;
  organizationName: string;
  role: Role;
  passwordChangedAt: string | null;
}

export interface UserView {
  id: string;
  username: string;
  displayName: string;
  role: Role;
  enabled: boolean;
  createdAt: string;
  updatedAt: string;
  passwordChangedAt: string | null;
  passwordConfigured: boolean;
}

export interface UserPage {
  items: UserView[];
  page: number;
  size: number;
  total: number;
}

export interface PasswordSetup {
  user: UserView;
  setupToken: string;
  expiresAt: string;
}

export interface Product {
  id: string;
  currentRevision?: number;
  sku: string;
  name: string;
  gtin: string;
  unit: string;
  productGroup: string;
  veterinaryRequired: boolean;
  barcodes: { kind: string; value: string; format: string }[];
}

export interface ShipmentSummary {
  id: string;
  reference: string;
  manufacturer: string;
  plannedShipDate: string;
  lineCount: number;
  status: string;
}

export interface ShipmentLine {
  id: string;
  sku: string;
  batchNumber: string;
  productionDate: string;
  expiryDate: string;
  quantity: number;
  unit: string;
  unitBarcode: string;
  groupBarcode: string;
  codes: { id: string; raw: string; identity: string; gtin: string }[];
}

export interface Shipment {
  id: string;
  currentRevision?: number;
  inputVersion?: number;
  archivedAt?: string | null;
  reference: string;
  manufacturer: string;
  plannedShipDate: string;
  lines: ShipmentLine[];
}

export interface Verification {
  id: string;
  shipmentId: string;
  mode: string;
  status: string;
  realReadiness: 'PASS' | 'HOLD' | 'INCOMPLETE';
  executionState: string;
  ruleVersion: string;
  checkedAt: string;
  limitations: string[];
  snapshot?: {
    inputs?: { shipmentRevision?: number; inputVersion?: number };
    shipment?: Shipment;
    physicalSamples?: ScanSession[];
    aggregation?: unknown;
    updDocuments?: UpdDocument[];
  };
  results: {
    ruleId: string;
    objectId: string;
    status: string;
    severity: string;
    source: string;
    explanation: string;
    recommendation: string;
    checkedAt: string;
  }[];
}

export type ScanStep = 'GROUP' | 'UNIT' | 'MARKING';
export interface ScanEvent {
  id: string;
  operator: string;
  occurredAt: string;
  lineId: string;
  step: ScanStep;
  raw: string;
  identity: string;
  status: string;
  reason: string;
}
export interface ScanSession {
  id: string;
  shipmentRevision?: number;
  shipmentId: string;
  status: string;
  digitalStatus: string;
  scope: 'SAMPLE_ONLY';
  events?: ScanEvent[];
}

export interface VeterinaryDocument {
  id?: string;
  number: string;
  batchNumber: string;
  sku: string;
  quantity: number;
  unit: string;
  productionDate: string;
  expiryDate: string;
  sender: string;
  recipient: string;
  senderSite: string;
  recipientSite: string;
  status: string;
}

export interface UpdDocument {
  id: string;
  revision?: number;
  shipmentRevision?: number;
  createdBy?: string;
  reason?: string;
  previousId?: string | null;
  source: 'MANUFACTURER_IMPORT';
  format: 'CKP_JSON' | 'FNS_5_03';
  receivedAt: string;
  sha256: string | null;
  document: {
    number: string;
    date: string;
    lines: {
      number: string;
      sku: string | null;
      gtin: string | null;
      quantity: number | null;
      unit: string | null;
      groups: { transportPackage: string | null; batchNumber: string | null; quantityOnly: boolean;
        identifiers: { kind: 'CODE' | 'PACKAGE'; raw: string }[] }[];
    }[];
  };
}

export type Freshness = 'CURRENT' | 'STALE' | 'UNKNOWN' | 'NONE';
export interface ShipmentState {
  lifecycle: 'DRAFT' | 'CHECKED' | 'ARCHIVED';
  currentRevision: number;
  inputVersion: number;
  lastVerificationId: string | null;
  freshness: Freshness;
  issueCount: number;
}
export interface Revision<T> {
  revision: number;
  createdAt: string;
  createdBy: string;
  reason: string;
  data?: T;
}
export interface VerificationState {
  id: string;
  shipmentRevision: number | null;
  freshness: Freshness;
}
export interface Issue {
  ruleId: string;
  objectId: string;
  status: string;
  source: string;
  explanation: string;
  recommendation: string;
  shipmentRevision: number | null;
  lineId?: string | null;
  sku?: string | null;
  batchNumber?: string | null;
  productId?: string | null;
  field?: string | null;
  target: 'SHIPMENT' | 'CATALOG' | 'UPD' | 'EXTERNAL' | 'NONE';
  expected?: unknown;
  actual?: unknown;
}
