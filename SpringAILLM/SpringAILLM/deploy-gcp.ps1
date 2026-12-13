<#
.SYNOPSIS
  One-click Google Cloud Run deployment for KaryaVoice AI.
.EXAMPLE
  $env:GEMINI_API_KEY = "your-gemini-key"
  .\deploy-gcp.ps1 -ProjectId "my-gcp-project-id" -Region "asia-south1"
#>
param(
    [string]$ProjectId = "",
    [string]$Region = "asia-south1",
    [string]$ServiceName = "karyavoice-ai",
    [string]$GeminiApiKey = $env:GEMINI_API_KEY
)

$ErrorActionPreference = "Stop"

# 1. Locate or install gcloud CLI
$gcloud = Get-Command gcloud -ErrorAction SilentlyContinue
if (-not $gcloud) {
    $candidates = @(
        "$env:LOCALAPPDATA\Google\Cloud SDK\google-cloud-sdk\bin\gcloud.cmd",
        "C:\Program Files (x86)\Google\Cloud SDK\google-cloud-sdk\bin\gcloud.cmd",
        "C:\Program Files\Google\Cloud SDK\google-cloud-sdk\bin\gcloud.cmd"
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { $env:PATH = (Split-Path $c) + ";" + $env:PATH; break }
    }
    $gcloud = Get-Command gcloud -ErrorAction SilentlyContinue
}

if (-not $gcloud) {
    Write-Host "Google Cloud CLI (gcloud) not found. Installing via winget..." -ForegroundColor Yellow
    winget install --id Google.CloudSDK -e --source winget
    Write-Host "Please restart PowerShell and re-run .\deploy-gcp.ps1 after gcloud installation finishes." -ForegroundColor Cyan
    exit 1
}

# 2. Authenticate if needed
$activeAccount = (& gcloud auth list --filter="status:ACTIVE" --format="value(account)") | Select-Object -First 1
if (-not $activeAccount) {
    Write-Host "Opening browser for Google Cloud sign-in..." -ForegroundColor Cyan
    & gcloud auth login
}

# 3. Select GCP project
if ([string]::IsNullOrWhiteSpace($ProjectId)) {
    $ProjectId = (& gcloud config get-value project 2>$null)
}
if ([string]::IsNullOrWhiteSpace($ProjectId) -or $ProjectId -eq "(unset)") {
    $ProjectId = Read-Host "Enter your Google Cloud Project ID (with billing enabled)"
}
& gcloud config set project $ProjectId

# 4. Enable required Cloud Run & Cloud Build APIs
Write-Host "Enabling Cloud Run, Cloud Build, and Artifact Registry APIs..." -ForegroundColor Cyan
& gcloud services enable run.googleapis.com cloudbuild.googleapis.com artifactregistry.googleapis.com

# 5. Collect Gemini API key securely (never hardcoded in repo)
if ([string]::IsNullOrWhiteSpace($GeminiApiKey)) {
    $secKey = Read-Host "Enter your GEMINI_API_KEY (leave blank to configure in UI later)" -AsSecureString
    if ($secKey.Length -gt 0) {
        $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secKey)
        $GeminiApiKey = [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
    }
}

# Generate a fresh HMAC-SHA256 secret for approval tokens
$bytes = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$approvalSecret = [Convert]::ToHexString($bytes).ToLower()

$envVars = "KARYAVOICE_APPROVAL_SECRET=$approvalSecret"
if (-not [string]::IsNullOrWhiteSpace($GeminiApiKey)) {
    $envVars += ",GEMINI_API_KEY=$GeminiApiKey"
}

# 6. Build and deploy directly from source to Cloud Run
Write-Host "Deploying $ServiceName to Google Cloud Run ($Region)..." -ForegroundColor Green
Push-Location $PSScriptRoot
try {
    & gcloud run deploy $ServiceName `
        --source . `
        --region $Region `
        --platform managed `
        --allow-unauthenticated `
        --memory 1Gi `
        --cpu 1 `
        --timeout 60 `
        --set-env-vars $envVars

    $url = (& gcloud run services describe $ServiceName --region $Region --format="value(status.url)")
    Write-Host "`nLIVE IN GOOGLE CLOUD: $url" -ForegroundColor Green
} finally {
    Pop-Location
}
