// Only this installation has an ATS whose normal input also feeds the station.
// A missing binding must fail closed, never select an outlet on backup power.
export const GRID_ID = 'ecoflow-usb';
export const GRID_TTL = 150;
export const gridPrimary = env => env.ECOFLOW_GRID_PRIMARY === 'true';

export function gridReading(row) {
  if (!row?.online || !row.hid_ok) return null;
  if (typeof row.ac_present === 'boolean') return row.ac_present;
  if (row.battery_direction === 1) return false;
  if (row.battery_direction === 2) return true;
  return null;
}
