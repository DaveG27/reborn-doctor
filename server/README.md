# Reborn Doctor — patterns dashboard

- `POST /api/report` — the app sends an anonymous check-up summary (no login details, no IP stored).
- `GET /api/stats?key=…&days=7` — aggregated results for the dashboard.
- `/` — the dashboard page (asks for the key).

Needs Upstash Redis connected to this Vercel project (Storage → Upstash → Redis, free plan)
and the `DASHBOARD_KEY` environment variable.
