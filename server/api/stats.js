// Aggregated check-up results for the dashboard. Needs ?key=DASHBOARD_KEY
import { pipeline, redisReady, dayKey } from './_redis.js';

const PROBLEM = (r) => r.v === 'BAD';

function bump(map, key, r) {
  if (!key) key = 'Unknown';
  const m = map.get(key) || { name: key, n: 0, bad: 0, warn: 0, mbps: [], stalls: 0, dnsBlocked: 0 };
  m.n++;
  if (r.v === 'BAD') m.bad++;
  if (r.v === 'WARN') m.warn++;
  if (r.mbps != null) m.mbps.push(r.mbps);
  if (r.stream === 'stall' || r.stream === 'error') m.stalls++;
  if (r.dns === 'blocked') m.dnsBlocked++;
  map.set(key, m);
}

const median = (a) => { if (!a.length) return null; const s = [...a].sort((x, y) => x - y); return s[Math.floor(s.length / 2)]; };

function finish(map, min = 1, limit = 15) {
  return [...map.values()]
    .filter((m) => m.n >= min)
    .sort((a, b) => b.n - a.n)
    .slice(0, limit)
    .map((m) => ({ name: m.name, n: m.n, bad: m.bad, warn: m.warn, badRate: m.n ? m.bad / m.n : 0,
      medianMbps: median(m.mbps), stalls: m.stalls, dnsBlocked: m.dnsBlocked }));
}

const ukHour = (t) => Number(new Intl.DateTimeFormat('en-GB', { hour: '2-digit', hour12: false, timeZone: 'Europe/London' }).format(new Date(t))) % 24;
const ukDay = (t) => new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'Europe/London' }).format(new Date(t));

export default async function handler(req, res) {
  res.setHeader('Cache-Control', 'no-store');
  const want = process.env.DASHBOARD_KEY || '';
  if (!want || req.query.key !== want) return res.status(401).json({ error: 'wrong key' });
  if (!redisReady()) return res.status(503).json({ error: 'storage not connected yet' });

  const days = Math.min(30, Math.max(1, parseInt(req.query.days, 10) || 7));
  const now = Date.now();
  const keys = Array.from({ length: days }, (_, i) => dayKey(now - i * 86400000));
  let lists;
  try {
    lists = await pipeline(keys.map((k) => ['LRANGE', k, '0', '19999']));
  } catch {
    return res.status(502).json({ error: 'storage error' });
  }
  const since = now - days * 86400000;
  const recs = lists.flat().filter(Boolean).map((s) => { try { return JSON.parse(s); } catch { return null; } })
    .filter((r) => r && r.t >= since);

  const byIsp = new Map(), byArea = new Map(), byDevice = new Map(), byNet = new Map();
  const issues = new Map();
  const hours = Array.from({ length: 24 }, (_, h) => ({ hour: h, n: 0, bad: 0 }));
  const dayMap = new Map();
  const devices = new Set();
  let bad = 0, warn = 0, ourEnd = 0;

  for (const r of recs) {
    if (r.v === 'BAD') bad++;
    if (r.v === 'WARN') warn++;
    if (r.ourEnd) ourEnd++;
    if (r.id) devices.add(r.id);
    bump(byIsp, r.isp, r);
    bump(byArea, [r.city, r.country === 'GB' ? '' : r.country].filter(Boolean).join(', '), r);
    bump(byDevice, r.model, r);
    bump(byNet, r.net === 'Wi-Fi' && r.band ? `Wi-Fi ${r.band}` : r.net, r);
    for (const i of r.iss || []) issues.set(i, (issues.get(i) || 0) + 1);
    const h = hours[ukHour(r.t)]; h.n++; if (PROBLEM(r)) h.bad++;
    const d = ukDay(r.t); const dd = dayMap.get(d) || { day: d, t: r.t, n: 0, bad: 0 }; dd.n++; if (PROBLEM(r)) dd.bad++; dd.t = Math.min(dd.t, r.t); dayMap.set(d, dd);
  }

  // Alerts: providers or areas where problems cluster (at least 5 checks and 40%+ with problems)
  const alerts = [];
  for (const m of finish(byIsp, 5, 50)) {
    if (m.dnsBlocked >= 3 && m.dnsBlocked / m.n >= 0.3) alerts.push({ kind: 'isp', text: `${m.name} looks to be blocking Reborn: ${m.dnsBlocked} of ${m.n} checks hit a DNS block.` });
    else if (m.badRate >= 0.4) alerts.push({ kind: 'isp', text: `${m.name}: ${m.bad} of ${m.n} checks found problems (${Math.round(m.badRate * 100)}%).` });
  }
  for (const m of finish(byArea, 5, 50)) if (m.badRate >= 0.5) alerts.push({ kind: 'area', text: `${m.name}: ${m.bad} of ${m.n} checks found problems.` });

  res.status(200).json({
    days, total: recs.length, devices: devices.size, bad, warn, ourEnd,
    alerts,
    issues: [...issues.entries()].sort((a, b) => b[1] - a[1]).slice(0, 12).map(([name, n]) => ({ name, n })),
    isp: finish(byIsp), area: finish(byArea), device: finish(byDevice, 1, 10), net: finish(byNet, 1, 8),
    hours,
    daily: [...dayMap.values()].sort((a, b) => a.t - b.t).map(({ day, n, bad }) => ({ day, n, bad })),
    recent: recs.filter(PROBLEM).slice(0, 40).map((r) => ({ t: r.t, isp: r.isp, area: r.city, model: r.model, iss: r.iss, net: r.net, mbps: r.mbps })),
  });
}
