// Receives an anonymous check-up summary from Reborn Doctor.
// No username, password or IP address is stored — only the area (from Vercel's geo lookup),
// the broadband provider name, and the check results.
import { pipeline, redisReady, dayKey } from './_redis.js';

const str = (v, max = 80) => (typeof v === 'string' ? v.slice(0, max) : '');
const num = (v) => (typeof v === 'number' && isFinite(v) ? Math.round(v * 10) / 10 : null);
const geo = (req, h) => { try { return decodeURIComponent(req.headers[h] || ''); } catch { return ''; } };

export default async function handler(req, res) {
  if (req.method !== 'POST') return res.status(405).json({ error: 'POST only' });
  if (!redisReady()) return res.status(503).json({ error: 'storage not connected yet' });

  let b = req.body;
  if (typeof b === 'string') { try { b = JSON.parse(b); } catch { b = null; } }
  if (!b || typeof b !== 'object' || JSON.stringify(b).length > 6000) return res.status(400).json({ error: 'bad report' });

  const verdict = ['GOOD', 'WARN', 'BAD'].includes(b.verdict) ? b.verdict : null;
  if (!verdict) return res.status(400).json({ error: 'bad verdict' });

  const now = Date.now();
  const rec = {
    t: now,
    v: verdict,
    ourEnd: b.ourEnd === true,
    iss: Array.isArray(b.issues) ? b.issues.slice(0, 15).map((x) => str(x, 60)).filter(Boolean) : [],
    isp: str(b.isp, 60),
    net: str(b.net, 20),
    band: str(b.band, 12),
    vpn: b.vpn === true,
    mbps: num(b.mbps),
    ping: num(b.ping),
    stream: str(b.stream, 12),
    dns: str(b.dns, 12),
    model: str(b.model, 50),
    av: str(b.appVersion, 16),
    id: str(b.installId, 40),
    city: geo(req, 'x-vercel-ip-city').slice(0, 40),
    region: geo(req, 'x-vercel-ip-country-region').slice(0, 10),
    country: geo(req, 'x-vercel-ip-country').slice(0, 4),
  };

  // Light rate limit per device: 30 reports an hour
  const rl = `rl:${rec.id || 'anon'}:${Math.floor(now / 3600000)}`;
  try {
    const [count] = await pipeline([['INCR', rl], ['EXPIRE', rl, '3600']]);
    if (count > 30) return res.status(429).json({ error: 'slow down' });
    const key = dayKey(now);
    await pipeline([['LPUSH', key, JSON.stringify(rec)], ['LTRIM', key, '0', '19999'], ['EXPIRE', key, String(40 * 86400)]]);
  } catch (e) {
    return res.status(502).json({ error: 'storage error' });
  }
  return res.status(204).end();
}
