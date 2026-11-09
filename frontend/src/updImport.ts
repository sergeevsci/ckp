export const MAX_UPD_XML_BYTES = 3 * 1024 * 1024;

/** Preserve original XML bytes, including Windows-1251 declarations; decoding belongs to the server. */
export function xmlEnvelope(buffer: ArrayBuffer): { base64: string } {
  const bytes = new Uint8Array(buffer);
  if (!bytes.length || bytes.length > MAX_UPD_XML_BYTES) throw new Error('XML должен быть от 1 байта до 3 MiB.');
  let binary = '';
  for (let offset = 0; offset < bytes.length; offset += 8192) {
    binary += String.fromCharCode(...bytes.subarray(offset, offset + 8192));
  }
  return { base64: btoa(binary) };
}
