// Tiny Upstash Redis REST client (no packages needed).
// Works with the env vars Vercel's Upstash integration adds.
const URL_ = process.env.KV_REST_API_URL || process.env.UPSTASH_REDIS_REST_URL || '';
const TOKEN = process.env.KV_REST_API_TOKEN || process.env.UPSTASH_REDIS_REST_TOKEN || '';

export const redisReady = () => Boolean(URL_ && TOKEN);

/** Runs several commands in one request. Each command is an array, e.g. ['LPUSH', 'key', 'value']. */
export async function pipeline(commands) {
  const r = await fetch(`${URL_}/pipeline`, {
    method: 'POST',
    headers: { Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(commands),
  });
  if (!r.ok) throw new Error(`Redis HTTP ${r.status}`);
  const out = await r.json();
  return out.map((x) => (x && 'result' in x ? x.result : null));
}

export const dayKey = (ms) => 'r:' + new Date(ms).toISOString().slice(0, 10);
