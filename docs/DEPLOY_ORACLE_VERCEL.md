# Deploying RoutePlanner on Oracle Cloud Always Free (ARM64) + Vercel

This guide walks through deploying RoutePlanner at **$0/month** using:
- **Oracle Cloud Always Free (`VM.Standard.A1.Flex` ARM64 Ampere A1)** running the Kotlin/Javalin/GraphHopper backend and Caddy (automatic HTTPS reverse proxy).
- **Vercel** hosting the static React/MapLibre PWA frontend over HTTPS.

```text
Browser (HTTPS)
  ├── Static PWA ────────────► Vercel (frontend/, VITE_API_BASE_URL=https://<api-domain>)
  └── /api/* requests ───────► Caddy (Oracle VM :443 TLS) ─► Backend container (:8080) ─► data/ (OSM + Graph Cache + DEM)
```

> [!IMPORTANT]
> **Why HTTPS on the API is mandatory:** Vercel serves the frontend over `https://`. Browsers block mixed-content calls from an `https://` page to an `http://` IP address, and browser Geolocation ("My GPS") requires a secure origin. Pairing a free DNS name (e.g., DuckDNS) with Caddy gives automatic Let's Encrypt HTTPS in under a minute.

---

## 1. Provision an Oracle Cloud Always Free ARM64 VM

1. Sign in to the Oracle Cloud Console and navigate to **Compute → Instances → Create Instance**.
2. **Image & Shape:**
   - **Image:** `Canonical Ubuntu 24.04` (or `24.04 Minimal`) — `aarch64` / ARM64.
   - **Shape:** `Ampere` → **`VM.Standard.A1.Flex`** (Always Free tier allows up to **4 OCPUs** and **24 GB RAM** total).
     - Recommended for **Podkarpackie only:** `2 OCPUs`, `12 GB RAM`, `50 GB` boot volume.
     - Recommended for **All of Poland:** `4 OCPUs`, `24 GB RAM`, `80–100 GB` boot volume (allows fast multi-threaded GraphHopper import and plenty of page cache).
3. **Networking:** Ensure **Assign a public IPv4 address** is selected.
4. **SSH Keys:** Upload your public SSH key (`~/.ssh/id_ed25519.pub`) or save the generated private key.
5. Click **Create** and note the instance's **Public IPv4 address**.

> [!NOTE]
> If Oracle reports *"Out of host capacity"* for A1.Flex in your availability domain, try another Availability Domain in the same region, try `2 OCPU / 12 GB` first (you can scale up later), or retry off-peak.

---

## 2. Open Ports 80 & 443 (Both Oracle VCN AND Ubuntu `iptables`!)

Oracle Cloud Ubuntu VMs filter traffic in **two** places. You must open TCP `80` and `443` in **both** or Let's Encrypt validation and HTTPS requests will time out.

### Step 2A — Oracle Cloud VCN Security List
1. On the instance details page, click your **Subnet** → **Default Security List**.
2. Click **Add Ingress Rules** and add:
   - **HTTP (for Let's Encrypt HTTP-01 challenge & HTTPS redirect):**
     - Source CIDR: `0.0.0.0/0` | IP Protocol: `TCP` | Destination Port Range: `80`
   - **HTTPS:**
     - Source CIDR: `0.0.0.0/0` | IP Protocol: `TCP` | Destination Port Range: `443`
   - *(Optional)* **HTTP/3 (QUIC):**
     - Source CIDR: `0.0.0.0/0` | IP Protocol: `UDP` | Destination Port Range: `443`

### Step 2B — Ubuntu Built-In `iptables` (Classic Oracle Cloud Gotcha!)
Oracle's Ubuntu images include a default `REJECT` rule in `INPUT` that blocks ports `80` and `443` inside the guest OS even when the VCN Security List allows them.

SSH into the VM (`ssh ubuntu@<PUBLIC_IP>`) and insert `ACCEPT` rules **above** the `REJECT` rule (preserving SSH on port 22):

```bash
# Inspect current INPUT rules with line numbers
sudo iptables -L INPUT --line-numbers -n

# Insert rules for HTTP (80) and HTTPS (443) before the REJECT rule (typically line 5 or 6)
# Using -I INPUT 6 or inserting directly after ESTABLISHED/SSH rules:
sudo iptables -I INPUT 1 -p tcp --dport 80 -m state --state NEW -j ACCEPT
sudo iptables -I INPUT 1 -p tcp --dport 443 -m state --state NEW -j ACCEPT
sudo iptables -I INPUT 1 -p udp --dport 443 -m state --state NEW -j ACCEPT

# Persist rules across reboots
sudo apt-get update && sudo apt-get install -y iptables-persistent
sudo netfilter-persistent save
```

*(If you also enabled `ufw`, run `sudo ufw allow 80/tcp && sudo ufw allow 443/tcp && sudo ufw allow 443/udp`.)*

---

## 3. Configure DNS for Automatic HTTPS

Caddy automatically obtains and renews a Let's Encrypt certificate as soon as a DNS `A` record points to your VM's public IP.

- **Option A — Custom domain:** Add an `A` record (e.g., `api.yourdomain.com`) pointing to `<PUBLIC_IP>`.
- **Option B — Free DuckDNS subdomain:**
  1. Go to [duckdns.org](https://www.duckdns.org/), sign in, and create a subdomain (e.g., `routeplanner-api` → `routeplanner-api.duckdns.org`).
  2. Set its IPv4 address to `<PUBLIC_IP>`.
  3. Verify DNS propagation from the VM or your machine:
     ```bash
     dig +short routeplanner-api.duckdns.org
     ```

---

## 4. Install Docker & Docker Compose on the Oracle VM

SSH into your Ubuntu 24.04 ARM64 VM and install Docker Engine + Compose plugin:

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker "$USER"
newgrp docker

# Verify installation (architecture should be aarch64)
docker --version
docker compose version
uname -m
```

---

## 5. Clone & Start the Backend Stack (`docker-compose.oracle.yml`)

Both `gradle:9.2.0-jdk21`, `eclipse-temurin:21-jre`, and `caddy:2-alpine` publish official **`linux/arm64`** multi-arch images, so the stack builds and runs natively on Ampere A1.

```bash
git clone <YOUR_REPO_URL> RoutePlanner
cd RoutePlanner

cp infra/.env.oracle.example infra/.env.oracle
nano infra/.env.oracle
```

### Option A — Full Poland (Default, ~1.9–2.1 GB, first-boot import ~10–15 min)
Recommended on a 12–24 GB RAM A1.Flex VM using memory-mapped graph storage (`DATA_ACCESS=MMAP`):
```env
API_DOMAIN=routeplanner-api.duckdns.org
OSM_REGION=poland
AUTO_DOWNLOAD_OSM=true
DATA_ACCESS=MMAP
BACKEND_JAVA_OPTS=-Xms2g -Xmx8g
CORS_ALLOWED_ORIGINS=*
```

### Option B — Quick Regional Test with Podkarpackie (~150 MB, boots in ~1–2 min)
If you want to verify DNS/TLS/Vercel end-to-end before importing all of Poland, set in `infra/.env.oracle`:
```env
API_DOMAIN=routeplanner-api.duckdns.org
OSM_REGION=podkarpackie
AUTO_DOWNLOAD_OSM=true
DATA_ACCESS=MMAP
BACKEND_JAVA_OPTS=-Xms1g -Xmx4g
CORS_ALLOWED_ORIGINS=*
```

Start the stack:
```bash
docker compose --env-file infra/.env.oracle -f infra/docker-compose.oracle.yml up -d --build
```

Follow first-boot progress (auto-downloads the Geofabrik `.osm.pbf` into `data/osm/`, imports the GraphHopper graph into `data/graph-cache/<region>`, and prepares Landmarks):
```bash
docker compose --env-file infra/.env.oracle -f infra/docker-compose.oracle.yml logs -f backend
```

Once the backend logs that Javalin is listening on port `8080`, verify HTTPS + API health from any machine:
```bash
curl -fsS https://routeplanner-api.duckdns.org/api/health
```

Expected response (HTTP 200):
```json
{
  "status": "ok",
  "region": "poland",
  "osmFile": "poland-latest.osm.pbf",
  "bbox": { "minLat": 49.0, "minLng": 14.1, "maxLat": 54.9, "maxLng": 24.2 },
  "profiles": ["bike", "mtb", "foot"],
  "elevationEnabled": true
}
```

> [!TIP]
> On a full `poland` first boot, download + import takes ~10–15 minutes (covered by the 15-minute `start_period: 900s` healthcheck). With `DATA_ACCESS=MMAP`, subsequent restarts map `data/graph-cache/poland` directly from SSD in seconds.

---

## 6. Deploy the Frontend on Vercel

1. Sign in to [vercel.com](https://vercel.com/) and click **Add New → Project**, then import your RoutePlanner Git repository.
2. Configure the project settings:
   - **Root Directory:** `frontend` *(important — `frontend/vercel.json` lives here and configures SPA fallback rewrites and PWA cache headers)*
   - **Framework Preset:** `Vite` (Build Command: `npm run build`, Output Directory: `dist`)
3. Under **Environment Variables**, add:
   - **Name:** `VITE_API_BASE_URL`
   - **Value:** `https://routeplanner-api.duckdns.org` *(your Caddy HTTPS domain, with **no** trailing slash)*
4. Click **Deploy**.
5. Open your deployed Vercel URL (e.g., `https://routeplanner.vercel.app`) and test:
   - Map loads with OpenFreeMap tiles
   - Location autocomplete (`/api/geocode`) returns Polish places
   - Generating both **One-Way** and **Loop** routes renders Top 3 variants, elevation profiles, and GPX download
   - Browser Geolocation ("Mój GPS") works over HTTPS

---

## 7. Lock Down `CORS_ALLOWED_ORIGINS`

Once you confirm your live Vercel domain works, restrict backend CORS so only your frontend origin(s) can call the API.

On the Oracle VM, edit `infra/.env.oracle`:
```env
CORS_ALLOWED_ORIGINS=https://routeplanner.vercel.app
```
*(If you attach a custom domain or want local dev access too, comma-separate multiple origins: `https://routeplanner.vercel.app,https://routes.yourdomain.com`.)*

Apply the change without rebuilding the image:
```bash
docker compose --env-file infra/.env.oracle -f infra/docker-compose.oracle.yml up -d backend
```

---

## 8. Maintenance & Troubleshooting

### Updating the OSM Map Extract
To refresh the OSM data (e.g., monthly) or switch from `podkarpackie` to `poland`:
```bash
docker compose --env-file infra/.env.oracle -f infra/docker-compose.oracle.yml down
rm -rf data/osm/poland-latest.osm.pbf data/graph-cache/poland
# Update OSM_REGION / BACKEND_JAVA_OPTS in infra/.env.oracle if switching regions
docker compose --env-file infra/.env.oracle -f infra/docker-compose.oracle.yml up -d
```

### Checking Logs & Certificates
```bash
# Caddy TLS / Let's Encrypt status
docker compose --env-file infra/.env.oracle -f infra/docker-compose.oracle.yml logs -f caddy

# Backend routing / import status
docker compose --env-file infra/.env.oracle -f infra/docker-compose.oracle.yml logs -f backend
```

### Common Issues
| Symptom | Likely Cause & Fix |
| --- | --- |
| Let's Encrypt challenge fails / port 80 times out | Check **both** Oracle VCN Security List AND Ubuntu `iptables` (`sudo iptables -L INPUT -n`) — port 80/443 must be open in both layers. |
| Browser shows CORS error on Vercel | Verify `CORS_ALLOWED_ORIGINS` in `infra/.env.oracle` matches the exact Vercel origin (`https://...`, no trailing slash) and restart `backend`. |
| Frontend calls `/api/...` on Vercel instead of Oracle | Verify `VITE_API_BASE_URL` is set in Vercel Project Settings → Environment Variables and trigger a **Redeploy** (Vite inlines `VITE_*` vars at build time). |
| `OutOfMemoryError` during Poland import | Increase `BACKEND_JAVA_OPTS` (e.g., `-Xms2g -Xmx12g`) on a 16–24 GB A1.Flex instance. |
