# Security follow-ups (remaining)

Last updated: 2026-12-20  
Branch context: `development`

This document tracks security-related items that are **not fully resolved yet** after the recent hardening commits.

## Already fixed (for context)

- Frontend production dependency vulnerabilities addressed (`react-router-dom` bump + `websocket-driver` override); `npm audit --omit=dev` is clean.
- Refresh-token reuse now revokes all refresh-token families for the affected user (forces re-authentication).
- CORS no longer uses credentialed requests for header-based Bearer auth; allowed headers narrowed.
- Global API error handling hardened (generic 500 response + server-side logging; error details disabled in config).
- Incident image uploads tightened (JPEG/PNG/WebP only, base64 validation, decoded-size caps).

---

## Remaining items

### 1) Auth rate limiting / abuse protection (High) — **Owner: you (in progress)**
**Status:** Pending (intentionally not changed by assistant)

**Risk:**
- Brute-force/credential-stuffing attempts against login
- Signup/refresh/logout abuse
- Resource exhaustion and noisy auth traffic

**Recommended fix:**
- Add per-IP and per-identifier limits for:
  - `POST /api/v1/auth/login`
  - `POST /api/v1/auth/register`
  - `POST /api/v1/auth/refresh`
  - `POST /api/v1/auth/logout` (lower priority)
- Keep generic login failures (no user enumeration).
- Return `429 Too Many Requests` with retry guidance.
- Add basic metrics/logging for throttled requests.

**Notes:**
- Existing per-account login lockout remains useful but is not enough by itself.

---

### 2) Token storage in `localStorage` (High) — **Needs architecture decision**
**Status:** Pending

**Evidence:**
- Frontend stores access + refresh tokens in `localStorage` (`frontend/src/lib/authStorage.ts`).

**Risk:**
- Any XSS can steal tokens and hijack sessions.

**Recommended fix (preferred):**
- Move refresh token to `HttpOnly; Secure; SameSite` cookie.
- Keep access token in memory (or short-lived non-JS-readable cookie if using cookie auth).
- Add CSRF protection for cookie-authenticated endpoints.
- Update frontend auth flow (bootstrap/refresh/logout) and backend cookie issuance/rotation.

**Interim mitigation (if full redesign is deferred):**
- Add strict CSP and security headers.
- Reduce token lifetimes where acceptable.
- Continue avoiding unsafe HTML rendering (`dangerouslySetInnerHTML`, raw HTML sinks).

---

### 3) Security headers / CSP hardening (Medium) — **Needs hosting + frontend coordination**
**Status:** Pending

**Risk:**
- Increased blast radius for XSS/clickjacking/content sniffing issues.

**Recommended fix:**
- Backend/edge headers:
  - `X-Content-Type-Options: nosniff`
  - `X-Frame-Options: DENY` (or CSP `frame-ancestors`)
  - `Referrer-Policy: strict-origin-when-cross-origin` (or stricter)
  - `Permissions-Policy` (minimal)
  - HSTS in production (HTTPS only)
- Frontend CSP (tight allowlist):
  - `script-src`, `style-src`, `img-src`, `connect-src` (API + WS), `frame-ancestors`, etc.
- Test PWA/service worker + WebSocket behavior after CSP rollout.

---

### 4) Account existence enumeration (Low/Medium) — **Product decision**
**Status:** Pending (tradeoff)

**Evidence:**
- Registration/admin responder creation return conflict messages when an account already exists.
- Login already uses generic invalid-credential responses (good).

**Risk:**
- Allows checking whether a matric/email is registered.

**Recommended fix (choose one):**
- **UX-first (current):** keep explicit conflict messages.
- **Privacy-first:** use neutral responses for self-registration and move confirmation to a controlled flow; keep explicit conflicts for admin-only screens.

---

### 5) WebSocket session invalidation on disable/reset (Low) — **Optional hardening**
**Status:** Pending

**Evidence:**
- STOMP CONNECT validates JWT/enabled/tokenVersion and SUBSCRIBE checks role.
- Existing WS connections are not actively revalidated mid-session.

**Risk:**
- A previously connected responder/admin socket may remain active until disconnect (HTTP API access is still revalidated per request).

**Recommended fix:**
- Add server-side disconnect/invalidation on user disable/password reset/token revocation events.
- Or enforce periodic revalidation / short-lived WS sessions.

---

### 6) Image handling architecture (Medium, longer-term) — **Needs infra decision**
**Status:** Partially mitigated

**Current mitigation:**
- Strict MIME allowlist (jpeg/jpg/png/webp), base64 validation, decoded size caps, request size caps.

**Remaining risk:**
- Base64 images are still stored in DB JSONB (storage/performance growth).

**Recommended fix:**
- Move image storage to object storage (S3/Supabase Storage/etc.).
- Store only object keys/URLs in DB.
- Keep server-side MIME/size validation and signed URL access controls.

---

### 7) Operational security hardening (Low) — **Nice to have**
**Status:** Pending

**Recommended fixes:**
- Add startup warnings for placeholder/weak secrets and unsafe CORS env values in non-dev environments.
- Add CI secret scanning (and keep dependency audit).
- Reduce identifying bootstrap logs where possible.
- Add audit logging for admin actions and auth anomaly events (token reuse, lockouts, repeated failures).

---

## Suggested implementation order (after rate limiting)

1. Token storage redesign (if accepted) + CSRF strategy
2. Security headers/CSP rollout
3. WS session invalidation on disable/reset
4. Image storage migration to object storage
5. Operational hardening (audit logs, secret scanning, startup warnings)
