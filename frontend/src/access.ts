export type Permission = 'read' | 'export' | 'shipment' | 'catalog' | 'demo' | 'users';

export function can(role: string, permission: Permission): boolean {
  if (role === 'ADMIN') return true;
  if (role === 'OPERATOR') return permission === 'read' || permission === 'export' || permission === 'shipment';
  return role === 'VIEWER' && (permission === 'read' || permission === 'export');
}
