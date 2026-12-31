// Only this installation has an ATS whose normal input also feeds the station.
// A missing binding must fail closed, never select an outlet on backup power.
export const GRID_ID = 'ecoflow-usb';
export const GRID_TTL = 150;
export const gridPrimary = env => env.ECOFLOW_GRID_PRIMARY === 'true';

// An explicit device selection avoids guessing the current phone from serial
// order. With no selection the legacy single-device safety check still applies.
export const selectedDevice = env => gridPrimary(env) ? GRID_ID : env.SENSOR_DEVICE_ID || null;

export function gridReading(row) {
  // USB output (including a power bank) and battery direction are
  // independent of AC input. Never manufacture an outage or restoration.
  return row?.online === true && row.hid_ok === true && typeof row.ac_present === 'boolean'
    ? row.ac_present : null;
}
