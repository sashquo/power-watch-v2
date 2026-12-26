import {boundedText} from './body.js';

export const ECOFLOW_EU_ORIGIN = 'https://api-e.ecoflow.com';

const PATH = Object.freeze({
  quota: '/iot-open/sign/device/quota/all',
  devices: '/iot-open/sign/device/list',
  certification: '/iot-open/sign/certification',
});
const MAX_RESPONSE_BYTES = 1024 * 1024;
const encoder = new TextEncoder();

export class EcoFlowRequestError extends Error {
  constructor(code, {status, vendorCode, retryAfterMs} = {}) {
    super(code);
    this.name = 'EcoFlowRequestError';
    this.code = code;
    this.status = status;
    this.vendorCode = vendorCode;
    this.retryAfterMs = retryAfterMs;
  }
}

export const validEcoFlowSerial = value => typeof value === 'string' && /^[A-Za-z\d_-]{6,64}$/.test(value);

function retryDelay(value, now) {
  if (!value) return undefined;
  const seconds = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - now;
  return Number.isFinite(seconds) ? Math.max(0, Math.min(seconds, 24 * 60 * 60 * 1000)) : undefined;
}

function randomNonce() {
  return 100000 + crypto.getRandomValues(new Uint32Array(1))[0] % 900000;
}

export async function ecoFlowRequestHeaders({accessKey, secretKey, serial, nonce, timestamp}) {
  const headerData = `accessKey=${accessKey}&nonce=${nonce}&timestamp=${timestamp}`;
  const signData = serial === undefined ? headerData : `sn=${serial}&${headerData}`;
  const key = await crypto.subtle.importKey(
    'raw', encoder.encode(secretKey), {name:'HMAC', hash:'SHA-256'}, false, ['sign'],
  );
  const bytes = new Uint8Array(await crypto.subtle.sign('HMAC', key, encoder.encode(signData)));
  const sign = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
  return {accessKey, nonce:String(nonce), timestamp:String(timestamp), sign, accept:'application/json'};
}

export function createEcoFlowClient({accessKey, secretKey, fetchImpl = fetch, now = Date.now, nonce = randomNonce} = {}) {
  if (typeof accessKey !== 'string' || !/^[A-Za-z\d._-]{1,256}$/.test(accessKey)
      || typeof secretKey !== 'string' || !secretKey.length || secretKey.length > 512) {
    throw new EcoFlowRequestError('ecoflow_missing_or_invalid_credentials');
  }

  async function get(path, serial) {
    if (serial !== undefined && !validEcoFlowSerial(serial)) {
      throw new EcoFlowRequestError('ecoflow_invalid_serial');
    }
    const url = new URL(path, ECOFLOW_EU_ORIGIN);
    if (serial !== undefined) url.searchParams.set('sn', serial);
    const timestamp = now();
    const headers = await ecoFlowRequestHeaders({accessKey, secretKey, serial, nonce:nonce(), timestamp});
    let response;
    try {
      response = await fetchImpl(url, {
        method:'GET', headers, redirect:'error', signal:AbortSignal.timeout(12000),
      });
    } catch {
      // A runtime error can contain a URL, credentials, or an untrusted upstream message.
      throw new EcoFlowRequestError('ecoflow_network_error');
    }
    const retryAfterMs = retryDelay(response.headers.get('retry-after'), timestamp);
    if (!response.ok) {
      try { await response.body?.cancel(); } catch { /* Connection already closed. */ }
      const code = response.status === 429 ? 'ecoflow_rate_limited' : 'ecoflow_http_error';
      throw new EcoFlowRequestError(code, {status:response.status, retryAfterMs});
    }
    let result;
    try {
      result = JSON.parse(await boundedText(response, MAX_RESPONSE_BYTES));
    } catch {
      throw new EcoFlowRequestError('ecoflow_invalid_response', {status:response.status});
    }
    if (!result || typeof result !== 'object' || Array.isArray(result)) {
      throw new EcoFlowRequestError('ecoflow_invalid_response', {status:response.status});
    }
    if (result.code !== 0 && result.code !== '0') {
      const vendorCode = /^[0-9]{1,8}$/.test(String(result.code)) ? String(result.code) : undefined;
      throw new EcoFlowRequestError('ecoflow_vendor_error', {status:response.status, vendorCode, retryAfterMs});
    }
    if (result.data === null || typeof result.data !== 'object' ||
        Array.isArray(result.data) !== (path === PATH.devices)) {
      throw new EcoFlowRequestError('ecoflow_invalid_response', {status:response.status});
    }
    return result;
  }

  return Object.freeze({
    getAllQuota(serial) {
      if (!validEcoFlowSerial(serial)) throw new EcoFlowRequestError('ecoflow_invalid_serial');
      return get(PATH.quota, serial);
    },
    listDevices: () => get(PATH.devices),
    getMqttCredentials: () => get(PATH.certification),
  });
}

export function ecoFlowBrokerOptions(data) {
  const hostname = data?.url;
  const port = Number(data?.port);
  const account = data?.certificateAccount;
  const password = data?.certificatePassword;
  if (typeof hostname !== 'string' || !/^mqtt(?:-[a-z0-9]+)?\.ecoflow\.com$/i.test(hostname)
      || port !== 8883 || data.protocol !== 'mqtts'
      || typeof account !== 'string' || !/^[\w.-]{1,256}$/.test(account)
      || typeof password !== 'string' || password.length < 1 || password.length > 1024) {
    throw new EcoFlowRequestError('ecoflow_invalid_mqtt_credentials');
  }
  return {url:`mqtts://${hostname}:${port}`, account, password};
}
