# ArcheOn Design Studio — Production Deployment Guide

## 1. Vercel (Frontend) + Render (Backend & PostgreSQL) + Hostinger (Domain DNS)

### A. Render — PostgreSQL Database & Spring Boot Backend
The repository includes [render.yaml](./render.yaml) to provision both `archeon-db` (PostgreSQL) and `archeon-backend` (`backend/Dockerfile`).

1. In Render, choose **New -> Blueprint**, connect the GitHub repository (`AmeyaG07/Archeon`), and select [render.yaml](./render.yaml) — or create a PostgreSQL instance + Docker Web Service (`Root Directory: backend`, `Health Check Path: /api/health`) manually.
2. Note how Render env vars are wired:
   - `DATABASE_URL` (`fromDatabase` `connectionString`) is automatically converted to `jdbc:postgresql://...` by `RenderDatabaseUrlPostProcessor`.
   - Spring Boot binds automatically to Render's dynamic `PORT`.
3. Set these Environment Variables on `archeon-backend` in Render:
   - `APP_JWT_SECRET`: Strong random Base64 secret (e.g. `openssl rand -base64 32`)
   - `APP_ENCRYPTION_SECRET`: Strong random 256-bit Base64 AES secret (`openssl rand -base64 32`)
   - `APP_CORS_ALLOWED_ORIGINS`: Comma-separated frontend origins, e.g. `https://archeonds.com,https://www.archeonds.com,https://<your-vercel-app>.vercel.app`
   - `APP_PORTAL_BASE_URL`: Your production frontend URL, e.g. `https://archeonds.com`
   - `APP_SEED_ENABLED`: Keep `"false"` once admin credentials are set in PostgreSQL (or set `"true"` only for initial schema bootstrap, then change passwords and switch back to `"false"`).
   - *(Optional Mail/SMTP)* `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, `SPRING_MAIL_USERNAME`, `SPRING_MAIL_PASSWORD`
   - *(If using `SPRING_PROFILES_ACTIVE=prod`)* Also provision Redis (`APP_SECURITY_REVOCATION_STRATEGY=redis`) and ClamAV (`APP_DMS_MALWARE_SCAN_MODE=CLAMAV`, `APP_DMS_CLAMAV_HOST`), per `SecurityConfigValidator`.

> Note on Render Free Tier: Local container filesystem `/app/uploads` is ephemeral on free instances; attach a Render Persistent Disk mounted at `/app/uploads` (and set `APP_STORAGE_LOCAL_BASE_DIR=/app/uploads`) if storing uploaded documents across restarts.

---

### B. Vercel — Next.js 16 Frontend
1. Import the GitHub repository in Vercel:
   - **Framework Preset**: `Next.js`
   - **Root Directory**: `./` *(repository root — do NOT use `frontend/`)*
   - **Build Command**: `npm run build`
2. Set Environment Variables in Vercel (Production + Preview):
   - `INTERNAL_BACKEND_URL`: Your Render backend URL, e.g. `https://archeon-backend.onrender.com` *(no trailing slash)* — used at runtime by [src/app/api/[...path]/route.ts](./src/app/api/%5B...path%5D/route.ts) for same-origin `/api/*` requests.
   - *(Recommended for large >4.5 MB uploads directly to Render)* `NEXT_PUBLIC_API_BASE_URL`: Your Render backend URL (or custom API subdomain `https://api.archeonds.com`). Ensure that origin is listed in Render's `APP_CORS_ALLOWED_ORIGINS`.

---

### C. Hostinger — Custom Domain DNS
In Hostinger **hPanel -> Domains -> DNS / Nameservers -> DNS Records**:

1. **Connect root & `www` domain to Vercel**:
   - Vercel Project **Settings -> Domains** -> add `yourdomain.com` and `www.yourdomain.com`.
   - In Hostinger DNS Zone Editor:
     - Set `A` record for `@` -> `76.76.21.21` (or the exact IP shown by Vercel Domains).
     - Set `CNAME` record for `www` -> `cname.vercel-dns.com` (remove conflicting `@` / `www` AAAA or CNAME records first).
2. *(Optional)* **Connect `api.yourdomain.com` to Render**:
   - Render Service **Settings -> Custom Domains** -> add `api.yourdomain.com`.
   - In Hostinger DNS Zone Editor, add `CNAME` record for `api` -> `<your-render-service>.onrender.com`.
   - Update `INTERNAL_BACKEND_URL` / `NEXT_PUBLIC_API_BASE_URL` in Vercel to `https://api.yourdomain.com`.

### D. Automated CI/CD (GitHub Actions)
- **CI Gate** ([.github/workflows/ci.yml](./.github/workflows/ci.yml)): Runs on pull requests to `main` and as a required gate before deployment — executes `mvn clean test -B` (`229` backend tests + Surefire reports), `mvn package -DskipTests -B`, `npx tsc --noEmit`, `npm run build`, and Docker Buildx validation (`Dockerfile` & `backend/Dockerfile`).
- **CD Deployment** ([.github/workflows/deploy.yml](./.github/workflows/deploy.yml)): Runs on pushes to `main` (and manual `workflow_dispatch` targeting `all`, `backend`, or `frontend`). After `ci-gate` succeeds, triggers Render backend deploy -> polls `/api/health` -> deploys Next.js frontend to Vercel -> verifies frontend `/api/health`.

Configure these **GitHub Repository Secrets** (**Settings -> Secrets and variables -> Actions**) to enable automatic deployment:
- **Render Backend**:
  - `RENDER_DEPLOY_HOOK_URL`: Render Web Service Deploy Hook URL (**Settings -> Deploy Hook**).
  - `RENDER_HEALTH_URL` *(optional)*: e.g. `https://archeon-backend.onrender.com/api/health` (or `https://api.yourdomain.com/api/health`).
- **Vercel Frontend** *(choose CLI OR Deploy Hook)*:
  - Option 1 (Recommended — Vercel CLI prebuilt deploy): `VERCEL_TOKEN`, `VERCEL_ORG_ID`, `VERCEL_PROJECT_ID`
  - Option 2 (Vercel Git Integration Deploy Hook): `VERCEL_DEPLOY_HOOK_URL`
  - `FRONTEND_HEALTH_URL` *(optional)*: e.g. `https://yourdomain.com/api/health`

*(Once `RENDER_DEPLOY_HOOK_URL` is active, disable "Auto-Deploy" on Render so broken commits never deploy before CI finishes.)*

---

## 2. Docker Compose Deployment (Self-Hosted VPS / Local Full Stack)

1. Copy env template and set production secrets:
```bash
cp .env.production.example .env
```
2. Build and start PostgreSQL 16, Spring Boot Backend, and Next.js 16 Standalone Frontend:
```bash
docker compose up --build -d
docker compose ps
```
All three services should report `Up` / `healthy`:
- `archeon-postgres` (PostgreSQL 16 on port `5432`)
- `archeon-backend` (Spring Boot API on port `8080`)
- `archeon-frontend` (Next.js standalone server on port `3000`)

---

## 3. Container Registry & Releases (GitHub Actions)

Tagged releases (`v*.*.*`) automatically trigger [.github/workflows/release.yml](./.github/workflows/release.yml) to build/push GHCR images and publish a GitHub Release:
```bash
git tag v1.0.0
git push origin v1.0.0
```

---

## 4. Manual Host Deployment (Bare Metal / VM)

### Backend (Spring Boot / Java 17+)
```bash
cd backend
mvn clean package -DskipTests -B
java -jar target/backend-0.0.1-SNAPSHOT.jar
```

### Frontend (Next.js 16)
Run from the repository root (not `./frontend`):
```bash
npm ci
npm run build
npm run start
```
Set `INTERNAL_BACKEND_URL` (for example `http://127.0.0.1:8080`) so `/api/*` requests reach the Spring Boot backend at runtime.
