# KaryaVoice AI — Speak Once. Verify. Execute.

**Multilingual, Offline-Resilient Voice Agent & Approval-Gated Spring Boot Action Gateway for Field Service**  
Built for **Build with Google Gemini** by **Satish Singh Thakur**.

---

## Submission Links

- **Live Prototype (Google Cloud Run):** https://karyavoice-ai-541169334894.asia-south1.run.app
- **Prototype Presentation Deck (PDF):** https://storage.googleapis.com/vision-hack2skill-production/innovator/USER00726913/1797182754210-KaryaVoiceAIPrototypeDeck.pdf
- **Demo Video:** https://drive.google.com/drive/folders/1b7hBoKpmScxrmluxutkJ_ccp1H4tguVy?usp=sharing
- **Build Journey:** https://lnkd.in/p/gfhZrVdc

---

## Overview

Field technicians often work in noisy industrial environments and zero-connectivity basements where typing multi-system service updates is slow and error-prone. **KaryaVoice AI** lets technicians speak once in 30+ languages (including Hinglish) and converts speech into **verified, approval-gated, atomic updates** across four operational systems (**Work Orders / Service Visit, Inventory, Billing / Invoices, and Calendar**) without ever allowing an LLM to write directly to databases.

### Core Capabilities

- **Edge Web Audio DSP & VAD Studio:** Browser-side audio conditioning (110 Hz high-pass filter, noise gate, compressor, 16 kHz WAV capture) with synthetic 78 dB pump noise injection and real-time SNR/noise-floor telemetry.
- **Multilingual Gemini Voice Parsing:** Uses Google Gemini (`gemini-3.5-flash-lite` & `gemini-3.5-flash`) via `GeminiVoiceExtractionService` to extract structured service updates from speech across 30+ languages.
- **Mid-Speech Barge-In:** Interrupts TTS readback mid-sentence to apply live corrections (e.g., updating service charges `₹1,450 → ₹1,200`) before commit.
- **Offline-First PWA Queue:** Service Worker (`sw.js`) + IndexedDB store-and-forward queue with client-generated idempotency keys to prevent duplicate commits when reconnecting from 0-bar sites.
- **SOP Grounding & HMAC-SHA256 Approval Gate:** `SopGroundingValidatorService` validates drafts against active work orders, inventory SKUs, and warranty/billing SOPs (`SERVICE_VISIT`, `INVENTORY`, `BILLING`, `EDGE_AUDIO`, `SECURITY`). `ActionGatewayService` issues a single-use HMAC-SHA256 approval token before executing an atomic 4-system commit with an immutable audit trail.
- **Measured Latency & Unit Economics:** Built-in telemetry (`UnitEconomicsAndLatencyService`) tracking per-job parse/commit latency and estimated per-job USD/INR cost, plus a 5-job benchmark runner and Sunlight Mode UI.

---

## Tech Stack

- **Backend:** Java 21, Spring Boot 3.4.1 (`spring-boot-starter-web`, `spring-boot-starter-validation`, `spring-boot-starter-websocket`, `spring-boot-starter-actuator`)
- **AI / Models:** Google Gemini (`gemini-3.5-flash-lite` & `gemini-3.5-flash`)
- **Frontend / Edge PWA:** Vanilla HTML5/CSS3/JS, Web Audio API DSP, Service Worker (`sw.js`), Web App Manifest (`manifest.webmanifest`), IndexedDB
- **Security & Reliability:** Single-use HMAC-SHA256 approval tokens, idempotency keys, `SecurityHeadersFilter`
- **Deployment & Testing:** Docker (multi-stage `maven:3.9.9-eclipse-temurin-21-alpine` → `eclipse-temurin:21-jre-alpine`), Google Cloud Run (`asia-south1`), Cloud Build (`cloudbuild.yaml`), JUnit 5

---

## Repository Structure

```text
KaryaVoiceAI/
├── README.md
└── SpringAILLM/
    └── SpringAILLM/
        ├── pom.xml
        ├── Dockerfile
        ├── cloudbuild.yaml
        ├── deploy-gcp.ps1
        ├── mvnw / mvnw.cmd
        └── src/
            ├── main/
            │   ├── java/com/SpringAI/SpringAILLM/
            │   │   ├── SpringAillmApplication.java
            │   │   ├── Controller/
            │   │   │   └── GatewayController.java
            │   │   ├── config/
            │   │   │   ├── GatewayApiException.java
            │   │   │   ├── KaryaVoiceProperties.java
            │   │   │   └── SecurityHeadersFilter.java
            │   │   ├── domain/
            │   │   │   ├── ErpModels.java
            │   │   │   └── GatewayDtos.java
            │   │   └── service/
            │   │       ├── ActionGatewayService.java
            │   │       ├── FieldErpSandboxService.java
            │   │       ├── GeminiVoiceExtractionService.java
            │   │       ├── SopGroundingValidatorService.java
            │   │       └── UnitEconomicsAndLatencyService.java
            │   └── resources/
            │       ├── application.properties
            │       └── static/
            │           ├── index.html
            │           ├── app.js
            │           ├── styles.css
            │           ├── sw.js
            │           └── manifest.webmanifest
            └── test/
                └── java/com/SpringAI/SpringAILLM/
                    ├── ActionGatewayIntegrationTests.java
                    └── SpringAillmApplicationTests.java
```

---

## Running Locally

### Prerequisites
- **Java 21** (JDK 21)
- **Google Gemini API Key** (`GEMINI_API_KEY`) — optional if supplying/testing via supported UI or sandbox modes, required for live Gemini calls

### 1. Run with Maven Wrapper

From `SpringAILLM/SpringAILLM`:

**Linux / macOS:**
```bash
cd SpringAILLM/SpringAILLM
export GEMINI_API_KEY="your-gemini-api-key"
export KARYAVOICE_APPROVAL_SECRET="your-hmac-secret"
./mvnw spring-boot:run
```

**Windows (PowerShell):**
```powershell
cd SpringAILLM\SpringAILLM
$env:GEMINI_API_KEY = "your-gemini-api-key"
$env:KARYAVOICE_APPROVAL_SECRET = "your-hmac-secret"
.\mvnw.cmd spring-boot:run
```

Then open **http://localhost:8080** in your browser.

### 2. Run Automated Tests

```bash
cd SpringAILLM/SpringAILLM
./mvnw test
```
*(Windows: `.\mvnw.cmd test`)*

### 3. Run with Docker

```bash
cd SpringAILLM/SpringAILLM
docker build -t karyavoice-ai .
docker run -p 8080:8080 \
  -e PORT=8080 \
  -e GEMINI_API_KEY="your-gemini-api-key" \
  -e KARYAVOICE_APPROVAL_SECRET="your-hmac-secret" \
  karyavoice-ai
```

---

## Deploying to Google Cloud Run

The repository includes both a PowerShell deployment helper (`deploy-gcp.ps1`) and a Cloud Build pipeline (`cloudbuild.yaml`) targeting `asia-south1`:

```powershell
cd SpringAILLM\SpringAILLM
$env:GEMINI_API_KEY = "your-gemini-api-key"
.\deploy-gcp.ps1 -ProjectId "your-gcp-project-id" -Region "asia-south1" -ServiceName "karyavoice-ai"
```

`deploy-gcp.ps1` automatically enables `run.googleapis.com`, `cloudbuild.googleapis.com`, and `artifactregistry.googleapis.com`, generates a 32-byte random `KARYAVOICE_APPROVAL_SECRET`, and deploys the service to Cloud Run.

---

## Quick Demo Walkthrough (on Live App)

1. Open `https://karyavoice-ai-541169334894.asia-south1.run.app`.
2. Select a **90-Second Demo Scenario** (e.g., `2. Standard Motor Repair`) or record live speech in **Field Audio & Barge-In Studio**.
3. Click **`✦ Parse & Ground via Gateway`** to inspect Gemini extraction, 5 SOP guardrail checks, and the generated HMAC approval token.
4. Test **`🔊 Read Aloud (Test Barge-In)`** or click **`✓ Approve & Commit 4 Systems`** to verify atomic updates across **Work Orders**, **Inventory**, **Invoices**, **Calendar**, and **Audit Trail**.
5. Toggle **`Simulate Rural Basement (Offline)`** to queue reports in IndexedDB and verify idempotent replay on reconnect.
