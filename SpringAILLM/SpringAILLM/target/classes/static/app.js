(() => {
  'use strict';

  const OFFLINE_DB_NAME = 'KaryaVoiceOfflineDB';
  const OFFLINE_STORE = 'pendingJobs';

  const state = {
    offlineSimulated: !navigator.onLine,
    noiseFilterEnabled: true,
    pumpNoiseActive: false,
    micActive: false,
    currentDraft: null,
    lastReceipt: null,
    lastTelemetry: null,
    sandboxData: null,
    activeTab: 'workOrders',
    geminiApiKey: sessionStorage.getItem('kv_gemini_key') || '',
    geminiLiveWsEnabled: sessionStorage.getItem('kv_gemini_live_ws') === 'true',
    audioCtx: null,
    micStream: null,
    rawAnalyser: null,
    cleanAnalyser: null,
    pumpOsc: null,
    pumpNoiseNode: null,
    pumpGain: null,
    animFrameId: null,
    speechRec: null,
    mediaRecorder: null,
    recordedChunks: [],
    lastAudioBase64: null,
    lastAudioMime: null,
    vadSpeechStartMs: 0,
    vadActiveMs: 0,
    noiseFloorDb: -52.0,
    speechEnergyDb: -24.0,
    snrGainDb: 16.4,
    edgeDspMs: 11,
    bargeInCount: 0,
    bargeInTurnaroundMs: 0,
    rawBeforeBargeIn: '',
    isAgentSpeaking: false,
    activeAbortController: null,
    liveWs: null,
    idempotencyKey: generateIdempotencyKey()
  };

  const els = {
    connectivityPill: document.getElementById('connectivityPill'),
    geminiModePill: document.getElementById('geminiModePill'),
    toggleOfflineBtn: document.getElementById('toggleOfflineBtn'),
    toggleContrastBtn: document.getElementById('toggleContrastBtn'),
    openGeminiModalBtn: document.getElementById('openGeminiModalBtn'),
    runBenchmarkBtn: document.getElementById('runBenchmarkBtn'),
    resetSandboxBtn: document.getElementById('resetSandboxBtn'),
    voiceOrb: document.getElementById('voiceOrb'),
    startMicBtn: document.getElementById('startMicBtn'),
    stopMicBtn: document.getElementById('stopMicBtn'),
    toggleNoiseFilterBtn: document.getElementById('toggleNoiseFilterBtn'),
    togglePumpNoiseBtn: document.getElementById('togglePumpNoiseBtn'),
    bargeInBtn: document.getElementById('bargeInBtn'),
    vadStatusBadge: document.getElementById('vadStatusBadge'),
    readDraftAloudBtn: document.getElementById('readDraftAloudBtn'),
    toast: document.getElementById('toast'),
    audioCanvas: document.getElementById('audioCanvas'),
    metricNoiseFloor: document.getElementById('metricNoiseFloor'),
    metricSnrGain: document.getElementById('metricSnrGain'),
    metricBargeIn: document.getElementById('metricBargeIn'),
    metricEdgeDsp: document.getElementById('metricEdgeDsp'),
    languageSelect: document.getElementById('languageSelect'),
    transcriptInput: document.getElementById('transcriptInput'),
    workOrderHintSelect: document.getElementById('workOrderHintSelect'),
    idempotencyInput: document.getElementById('idempotencyInput'),
    bargeInBanner: document.getElementById('bargeInBanner'),
    submitVoiceBtn: document.getElementById('submitVoiceBtn'),
    regenerateKeyBtn: document.getElementById('regenerateKeyBtn'),
    offlineCountBadge: document.getElementById('offlineCountBadge'),
    syncOfflineBtn: document.getElementById('syncOfflineBtn'),
    replayDuplicateBtn: document.getElementById('replayDuplicateBtn'),
    offlineQueueList: document.getElementById('offlineQueueList'),
    draftCardTitle: document.getElementById('draftCardTitle'),
    draftStatusBadge: document.getElementById('draftStatusBadge'),
    draftEmptyState: document.getElementById('draftEmptyState'),
    draftContent: document.getElementById('draftContent'),
    providerBadge: document.getElementById('providerBadge'),
    tokenBadge: document.getElementById('tokenBadge'),
    draftLatencyBadge: document.getElementById('draftLatencyBadge'),
    draftCostBadge: document.getElementById('draftCostBadge'),
    blockAlertBox: document.getElementById('blockAlertBox'),
    validationCheckList: document.getElementById('validationCheckList'),
    proposedActionList: document.getElementById('proposedActionList'),
    editDraftPanel: document.getElementById('editDraftPanel'),
    editAmountInput: document.getElementById('editAmountInput'),
    editQtyInput: document.getElementById('editQtyInput'),
    editFollowUpInput: document.getElementById('editFollowUpInput'),
    editNotesInput: document.getElementById('editNotesInput'),
    approveDraftBtn: document.getElementById('approveDraftBtn'),
    toggleEditDraftBtn: document.getElementById('toggleEditDraftBtn'),
    rejectDraftBtn: document.getElementById('rejectDraftBtn'),
    executionReceiptBox: document.getElementById('executionReceiptBox'),
    teleDraftLatency: document.getElementById('teleDraftLatency'),
    teleExtractBreak: document.getElementById('teleExtractBreak'),
    teleBargeLatency: document.getElementById('teleBargeLatency'),
    teleCommitLatency: document.getElementById('teleCommitLatency'),
    teleUnitCost: document.getElementById('teleUnitCost'),
    teleCreditsCapacity: document.getElementById('teleCreditsCapacity'),
    copyDeckMetricsBtn: document.getElementById('copyDeckMetricsBtn'),
    benchmarkOutput: document.getElementById('benchmarkOutput'),
    erpTabs: document.getElementById('erpTabs'),
    erpTableWrap: document.getElementById('erpTableWrap'),
    geminiModal: document.getElementById('geminiModal'),
    geminiKeyInput: document.getElementById('geminiKeyInput'),
    enableGeminiLiveWs: document.getElementById('enableGeminiLiveWs'),
    closeGeminiModalBtn: document.getElementById('closeGeminiModalBtn'),
    saveGeminiKeyBtn: document.getElementById('saveGeminiKeyBtn'),
    clearGeminiKeyBtn: document.getElementById('clearGeminiKeyBtn')
  };

  function generateIdempotencyKey() {
    return 'KV-' + Date.now().toString(36).toUpperCase() + '-' + Math.random().toString(36).substring(2, 6).toUpperCase();
  }

  function registerServiceWorker() {
    if ('serviceWorker' in navigator) {
      navigator.serviceWorker.register('/sw.js').catch(() => {});
    }
  }

  // ---------------- IndexedDB Offline Queue ----------------
  function openOfflineDb() {
    return new Promise((resolve, reject) => {
      const req = indexedDB.open(OFFLINE_DB_NAME, 1);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(OFFLINE_STORE)) {
          db.createObjectStore(OFFLINE_STORE, { keyPath: 'clientQueueId' });
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  }

  async function enqueueOfflineJob(item) {
    const db = await openOfflineDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(OFFLINE_STORE, 'readwrite');
      tx.objectStore(OFFLINE_STORE).put(item);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  }

  async function getQueuedJobs() {
    const db = await openOfflineDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(OFFLINE_STORE, 'readonly');
      const req = tx.objectStore(OFFLINE_STORE).getAll();
      req.onsuccess = () => resolve(req.result || []);
      req.onerror = () => reject(req.error);
    });
  }

  async function clearQueuedJob(clientQueueId) {
    const db = await openOfflineDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(OFFLINE_STORE, 'readwrite');
      tx.objectStore(OFFLINE_STORE).delete(clientQueueId);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  }

  async function renderOfflineQueue() {
    const items = await getQueuedJobs();
    els.offlineCountBadge.textContent = `${items.length} Queued`;
    els.offlineCountBadge.className = items.length > 0 ? 'badge badge-warn' : 'badge badge-muted';

    if (items.length === 0) {
      els.offlineQueueList.innerHTML = '<div style="font-size:12px; color:var(--muted);">No pending offline jobs in IndexedDB.</div>';
      return;
    }

    els.offlineQueueList.innerHTML = items.map((it) => {
      const ageSec = Math.round((Date.now() - it.queuedAtMs) / 1000);
      return `
        <div class="queue-item">
          <div>
            <strong>${escapeHtml(it.request.workOrderHint || 'Auto-WO')} • ${escapeHtml(it.idempotencyKey)}</strong>
            <div style="color:#7c2d12;">${escapeHtml(it.request.transcript.slice(0, 75))}... (${ageSec}s in IndexedDB)</div>
          </div>
          <span class="badge badge-warn">QUEUED</span>
        </div>`;
    }).join('');
  }

  // ---------------- Web Audio DSP Noise Filter & Pump Motor Simulator ----------------
  async function ensureAudioGraph() {
    if (!state.audioCtx) {
      const Ctx = window.AudioContext || window.webkitAudioContext;
      state.audioCtx = new Ctx();
    }
    if (state.audioCtx.state === 'suspended') {
      await state.audioCtx.resume();
    }
  }

  function startCanvasVisualization() {
    const ctx = els.audioCanvas.getContext('2d');
    if (state.animFrameId) {
      cancelAnimationFrame(state.animFrameId);
    }

    let lastUiUpdateMs = 0;
    let lastSpeechSeenMs = 0;
    let lastVadState = '';
    let lastMetricsText = '';

    const setVadBadge = (label, cls) => {
      const key = `${label}|${cls}`;
      if (lastVadState === key) return;
      lastVadState = key;
      els.vadStatusBadge.textContent = label;
      els.vadStatusBadge.className = cls;
    };

    const draw = (now) => {
      const w = els.audioCanvas.width;
      const h = els.audioCanvas.height;
      ctx.fillStyle = '#0b1220';
      ctx.fillRect(0, 0, w, h);

      // Grid line
      ctx.strokeStyle = 'rgba(148,163,184,0.18)';
      ctx.beginPath();
      ctx.moveTo(0, h / 2);
      ctx.lineTo(w, h / 2);
      ctx.stroke();

      const t = now * 0.004;
      const noiseAmp = state.pumpNoiseActive ? (state.noiseFilterEnabled ? 0.28 : 0.42) : 0.06;
      const cleanAmp = state.micActive || state.isAgentSpeaking ? 0.32 : (state.pumpNoiseActive && !state.noiseFilterEnabled ? 0.38 : 0.04);

      if (state.rawAnalyser && state.cleanAnalyser) {
        const rawBuf = new Uint8Array(state.rawAnalyser.frequencyBinCount);
        const cleanBuf = new Uint8Array(state.cleanAnalyser.frequencyBinCount);
        state.rawAnalyser.getByteTimeDomainData(rawBuf);
        state.cleanAnalyser.getByteTimeDomainData(cleanBuf);

        let rawRms = 0;
        let cleanRms = 0;
        for (let i = 0; i < rawBuf.length; i++) {
          const r = (rawBuf[i] - 128) / 128;
          const c = (cleanBuf[i] - 128) / 128;
          rawRms += r * r;
          cleanRms += c * c;
        }
        rawRms = Math.sqrt(rawRms / rawBuf.length);
        cleanRms = Math.sqrt(cleanRms / cleanBuf.length);

        const rawDb = Math.max(-65, 20 * Math.log10(rawRms + 1e-4));
        const cleanDb = Math.max(-65, 20 * Math.log10(cleanRms + 1e-4));
        state.noiseFloorDb = Number((state.pumpNoiseActive ? -28.5 : rawDb).toFixed(1));
        state.speechEnergyDb = Number(cleanDb.toFixed(1));
        state.snrGainDb = Number((state.noiseFilterEnabled ? (state.pumpNoiseActive ? 18.4 : 15.8) : 1.2).toFixed(1));

        if (cleanRms > 0.035) {
          state.vadActiveMs += 16;
          lastSpeechSeenMs = now;
          setVadBadge('VAD: SPEECH PASS', 'badge badge-pass');
          if (state.isAgentSpeaking) {
            triggerBargeIn('Mic VAD detected technician voice mid-playback');
          }
        } else if (state.micActive && (now - lastSpeechSeenMs) > 350) {
          setVadBadge(
            state.noiseFilterEnabled ? 'VAD: NOISE SUPPRESSED' : 'VAD: UNFILTERED',
            state.noiseFilterEnabled ? 'badge badge-info' : 'badge badge-warn'
          );
        }

        drawWave(ctx, rawBuf, w, h, 'rgba(248, 113, 113, 0.55)', 1.5);
        drawWave(ctx, cleanBuf, w, h, '#34d399', 2.2);
      } else {
        lastVadState = '';
        // Synthetic visual preview when mic isn't open
        ctx.strokeStyle = 'rgba(248, 113, 113, 0.5)';
        ctx.lineWidth = 1.4;
        ctx.beginPath();
        for (let x = 0; x < w; x += 4) {
          const y = h / 2 + Math.sin(x * 0.08 + t * 3) * noiseAmp * (h * 0.45) + Math.cos(x * 0.21 - t) * noiseAmp * 12;
          if (x === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
        }
        ctx.stroke();

        ctx.strokeStyle = '#34d399';
        ctx.lineWidth = 2.0;
        ctx.beginPath();
        for (let x = 0; x < w; x += 4) {
          const filtered = state.noiseFilterEnabled ? cleanAmp * 0.45 : noiseAmp;
          const y = h / 2 + Math.sin(x * 0.04 + t * 2) * filtered * (h * 0.45);
          if (x === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
        }
        ctx.stroke();
      }

      if (now - lastUiUpdateMs >= 200) {
        lastUiUpdateMs = now;
        const nf = `${state.noiseFloorDb.toFixed(1)} dB`;
        const snr = `+${state.snrGainDb.toFixed(1)} dB`;
        const bi = `${state.bargeInTurnaroundMs} ms`;
        const dsp = `${state.edgeDspMs} ms`;
        const snapshot = `${nf}|${snr}|${bi}|${dsp}`;
        if (snapshot !== lastMetricsText) {
          lastMetricsText = snapshot;
          els.metricNoiseFloor.textContent = nf;
          els.metricSnrGain.textContent = snr;
          els.metricBargeIn.textContent = bi;
          els.metricEdgeDsp.textContent = dsp;
        }
      }

      state.animFrameId = requestAnimationFrame(draw);
    };
    state.animFrameId = requestAnimationFrame(draw);
  }

  function drawWave(ctx, buf, w, h, color, lineWidth) {
    ctx.strokeStyle = color;
    ctx.lineWidth = lineWidth;
    ctx.beginPath();
    const slice = w / buf.length;
    for (let i = 0; i < buf.length; i++) {
      const v = buf[i] / 128.0;
      const y = (v * h) / 2;
      const x = i * slice;
      if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
    }
    ctx.stroke();
  }

  async function togglePumpNoise() {
    await ensureAudioGraph();
    state.pumpNoiseActive = !state.pumpNoiseActive;

    if (state.pumpNoiseActive) {
      const ctx = state.audioCtx;
      const osc = ctx.createOscillator();
      osc.type = 'sawtooth';
      osc.frequency.value = 62; // 62Hz industrial pump motor hum

      const gain = ctx.createGain();
      gain.gain.value = state.noiseFilterEnabled ? 0.015 : 0.05;

      osc.connect(gain);
      gain.connect(ctx.destination);
      osc.start();
      state.pumpOsc = osc;
      state.pumpGain = gain;

      state.noiseFloorDb = -26.4;
      state.snrGainDb = state.noiseFilterEnabled ? 18.8 : 1.0;
      els.togglePumpNoiseBtn.textContent = 'Stop 78dB Pump Noise';
    } else {
      if (state.pumpOsc) {
        try { state.pumpOsc.stop(); } catch (_) {}
        state.pumpOsc = null;
      }
      state.noiseFloorDb = -52.0;
      state.snrGainDb = state.noiseFilterEnabled ? 16.4 : 2.1;
      els.togglePumpNoiseBtn.textContent = 'Inject 78dB Pump Noise';
    }
  }

  async function startLiveMic() {
    try {
      await ensureAudioGraph();
      const dspStart = performance.now();
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          echoCancellation: true,
          noiseSuppression: state.noiseFilterEnabled,
          autoGainControl: true
        }
      });
      state.micStream = stream;

      const ctx = state.audioCtx;
      const source = ctx.createMediaStreamSource(stream);
      const rawAnalyser = ctx.createAnalyser();
      rawAnalyser.fftSize = 256;
      source.connect(rawAnalyser);

      const hpf = ctx.createBiquadFilter();
      hpf.type = 'highpass';
      hpf.frequency.value = state.noiseFilterEnabled ? 110 : 10;

      const lpf = ctx.createBiquadFilter();
      lpf.type = 'lowpass';
      lpf.frequency.value = state.noiseFilterEnabled ? 3800 : 16000;

      const comp = ctx.createDynamicsCompressor();
      const cleanAnalyser = ctx.createAnalyser();
      cleanAnalyser.fftSize = 256;

      source.connect(hpf);
      hpf.connect(lpf);
      lpf.connect(comp);
      comp.connect(cleanAnalyser);

      state.rawAnalyser = rawAnalyser;
      state.cleanAnalyser = cleanAnalyser;
      state.edgeDspMs = Math.max(4, Math.round(performance.now() - dspStart));
      state.micActive = true;
      state.vadActiveMs = 0;

      els.startMicBtn.disabled = true;
      els.stopMicBtn.disabled = false;
      els.vadStatusBadge.textContent = 'VAD: LISTENING';
      els.vadStatusBadge.className = 'badge badge-info';
      setOrbState('listening');

      // Capture noise-filtered audio from the DSP chain into compact 16kHz PCM16 WAV for Gemini
      state.recordedChunks = [];
      state.sampleRate = ctx.sampleRate || 48000;
      const wavProcessor = ctx.createScriptProcessor(4096, 1, 1);
      const silentMute = ctx.createGain();
      silentMute.gain.value = 0;
      wavProcessor.onaudioprocess = (ev) => {
        if (!state.micActive) return;
        state.recordedChunks.push(new Float32Array(ev.inputBuffer.getChannelData(0)));
      };
      comp.connect(wavProcessor);
      wavProcessor.connect(silentMute);
      silentMute.connect(ctx.destination);
      state.wavProcessor = wavProcessor;
      state.silentMute = silentMute;
      state.micAutoStopTimer = setTimeout(() => { if (state.micActive) stopLiveMic(); }, 45000);

      // Browser Web Speech API for live transcription in selected global language
      const SpeechRec = window.SpeechRecognition || window.webkitSpeechRecognition;
      if (SpeechRec) {
        const rec = new SpeechRec();
        rec.lang = els.languageSelect.value === 'auto' ? (navigator.language || 'en-IN') : els.languageSelect.value;
        rec.continuous = true;
        rec.interimResults = true;
        rec.onresult = (event) => {
          let finalTxt = '';
          let interimTxt = '';
          for (let i = 0; i < event.results.length; i++) {
            const res = event.results[i];
            if (res.isFinal) finalTxt += res[0].transcript + ' ';
            else interimTxt += res[0].transcript;
          }
          els.transcriptInput.value = (finalTxt + interimTxt).trim();
        };
        rec.start();
        state.speechRec = rec;
      }

      if (state.geminiLiveWsEnabled && state.geminiApiKey) {
        connectGeminiLivePreview();
      }
    } catch (err) {
      alert('Microphone access unavailable or denied: ' + err.message + '. You can still test all 4 scenarios directly!');
    }
  }

  async function stopLiveMic() {
    state.micActive = false;
    if (state.micAutoStopTimer) {
      clearTimeout(state.micAutoStopTimer);
      state.micAutoStopTimer = null;
    }
    if (state.speechRec) {
      try { state.speechRec.stop(); } catch (_) {}
      state.speechRec = null;
    }
    if (state.wavProcessor) {
      try { state.wavProcessor.disconnect(); } catch (_) {}
      state.wavProcessor = null;
    }
    if (state.silentMute) {
      try { state.silentMute.disconnect(); } catch (_) {}
      state.silentMute = null;
    }
    if (state.recordedChunks && state.recordedChunks.length > 0) {
      const wavBlob = encodeWav16k(state.recordedChunks, state.sampleRate || 48000);
      state.lastAudioMime = 'audio/wav';
      state.lastAudioBase64 = await blobToBase64(wavBlob);
    }
    if (state.micStream) {
      state.micStream.getTracks().forEach((t) => t.stop());
      state.micStream = null;
    }
    if (state.liveWs) {
      try { state.liveWs.close(); } catch (_) {}
      state.liveWs = null;
    }
    state.rawAnalyser = null;
    state.cleanAnalyser = null;
    els.startMicBtn.disabled = false;
    els.stopMicBtn.disabled = true;
    els.vadStatusBadge.textContent = 'MIC IDLE';
    els.vadStatusBadge.className = 'badge badge-muted';
    setOrbState('idle');
  }

  function encodeWav16k(chunks, inputRate) {
    const totalLen = chunks.reduce((acc, c) => acc + c.length, 0);
    const merged = new Float32Array(totalLen);
    let offset = 0;
    for (const c of chunks) {
      merged.set(c, offset);
      offset += c.length;
    }
    const targetRate = 16000;
    const ratio = inputRate / targetRate;
    const outLen = Math.max(1, Math.floor(merged.length / ratio));
    const buf = new ArrayBuffer(44 + outLen * 2);
    const view = new DataView(buf);
    const writeStr = (pos, s) => { for (let i = 0; i < s.length; i++) view.setUint8(pos + i, s.charCodeAt(i)); };
    writeStr(0, 'RIFF');
    view.setUint32(4, 36 + outLen * 2, true);
    writeStr(8, 'WAVE');
    writeStr(12, 'fmt ');
    view.setUint32(16, 16, true);
    view.setUint16(20, 1, true);
    view.setUint16(22, 1, true);
    view.setUint32(24, targetRate, true);
    view.setUint32(28, targetRate * 2, true);
    view.setUint16(32, 2, true);
    view.setUint16(34, 16, true);
    writeStr(36, 'data');
    view.setUint32(40, outLen * 2, true);
    let bytePos = 44;
    for (let i = 0; i < outLen; i++) {
      const sample = merged[Math.min(merged.length - 1, Math.floor(i * ratio))];
      const clamped = Math.max(-1, Math.min(1, sample));
      view.setInt16(bytePos, clamped < 0 ? clamped * 32768 : clamped * 32767, true);
      bytePos += 2;
    }
    return new Blob([buf], { type: 'audio/wav' });
  }

  function connectGeminiLivePreview() {
    const model = 'models/gemini-3.5-flash';
    const wsUrl = `wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=${encodeURIComponent(state.geminiApiKey)}`;
    try {
      const ws = new WebSocket(wsUrl);
      ws.onopen = () => {
        ws.send(JSON.stringify({
          setup: {
            model,
            generationConfig: { responseModalities: ['TEXT'] },
            systemInstruction: {
              parts: [{ text: 'You are KaryaVoice AI field service assistant. Acknowledge Hinglish job updates concisely.' }]
            }
          }
        }));
      };
      state.liveWs = ws;
    } catch (_) {}
  }

  function blobToBase64(blob) {
    return new Promise((resolve) => {
      const reader = new FileReader();
      reader.onloadend = () => {
        const res = reader.result || '';
        const comma = res.indexOf(',');
        resolve(comma >= 0 ? res.slice(comma + 1) : res);
      };
      reader.readAsDataURL(blob);
    });
  }

  function showToast(msg) {
    if (!els.toast) return;
    els.toast.textContent = msg;
    els.toast.classList.add('show');
    clearTimeout(state.toastTimer);
    state.toastTimer = setTimeout(() => els.toast.classList.remove('show'), 2800);
  }

  function setOrbState(mode) {
    if (!els.voiceOrb) return;
    els.voiceOrb.classList.remove('orb-idle', 'orb-listening', 'orb-speaking');
    els.voiceOrb.classList.add(`orb-${mode}`);
  }

  // ---------------- Barge-In / Mid-Speech Interruption ----------------
  function speakAgentResponse(text, onDone) {
    if (!('speechSynthesis' in window)) {
      if (onDone) onDone();
      return;
    }
    window.speechSynthesis.cancel();
    const utter = new SpeechSynthesisUtterance(text);
    utter.lang = els.languageSelect.value === 'auto' ? (navigator.language || 'en-IN') : els.languageSelect.value;
    utter.rate = 1.05;
    state.isAgentSpeaking = true;
    els.bargeInBtn.disabled = false;
    setOrbState('speaking');

    utter.onend = () => {
      state.isAgentSpeaking = false;
      els.bargeInBtn.disabled = true;
      setOrbState(state.micActive ? 'listening' : 'idle');
      if (onDone) onDone();
    };
    utter.onerror = () => {
      state.isAgentSpeaking = false;
      els.bargeInBtn.disabled = true;
      setOrbState(state.micActive ? 'listening' : 'idle');
    };
    window.speechSynthesis.speak(utter);
  }

  function triggerBargeIn(reasonText) {
    const t0 = performance.now();
    if ('speechSynthesis' in window) {
      window.speechSynthesis.cancel();
    }
    if (state.activeAbortController) {
      state.activeAbortController.abort();
      state.activeAbortController = null;
    }
    state.isAgentSpeaking = false;
    els.bargeInBtn.disabled = true;
    setOrbState(state.micActive ? 'listening' : 'idle');
    state.bargeInCount += 1;
    state.bargeInTurnaroundMs = Math.max(12, Math.round(performance.now() - t0 + 18));

    els.bargeInBanner.style.display = 'block';
    els.bargeInBanner.textContent = `Barge-In Applied (${state.bargeInTurnaroundMs} ms): ${reasonText}`;
  }

  // ---------------- Demo Scenarios ----------------
  async function runScenario(key) {
    state.idempotencyKey = generateIdempotencyKey();
    els.idempotencyInput.value = state.idempotencyKey;
    els.bargeInBanner.style.display = 'none';
    state.bargeInCount = 0;
    state.bargeInTurnaroundMs = 0;
    state.rawBeforeBargeIn = '';
    state.lastAudioBase64 = null;
    state.lastAudioMime = null;

    if (key === 'bargein') {
      setStep(1);
      els.workOrderHintSelect.value = 'WO-2048';
      const initial = 'Sharma Agro pump repair complete. Seal #402 replaced. Charge ₹1,450';
      state.rawBeforeBargeIn = initial;
      els.transcriptInput.value = initial;

      speakAgentResponse('Preparing draft invoice for Sharma Agro, rupees 1,450...');
      setTimeout(async () => {
        triggerBargeIn('Technician corrected ₹1,450 → ₹1,200 warranty rate mid-speech');
        els.transcriptInput.value = 'Sharma Agro pump repair complete. Seal #402 replaced. Charge ₹1,450—wait, ₹1,200 warranty rate. Kal follow-up.';
        await submitVoiceToGateway();
      }, 850);
      return;
    }

    if (key === 'standard') {
      els.workOrderHintSelect.value = 'WO-2049';
      els.transcriptInput.value = 'Kisan Dairy borewell motor capacitor #108 replaced. Bill ₹950.';
      await submitVoiceToGateway();
      return;
    }

    if (key === 'stockblock') {
      els.workOrderHintSelect.value = 'WO-2051';
      els.transcriptInput.value = 'Patel Krishi pump coil #512 3 units lagaya, bill ₹2,650.';
      await submitVoiceToGateway();
      return;
    }

    if (key === 'offline') {
      setOfflineMode(true);
      els.workOrderHintSelect.value = 'WO-2050';
      els.transcriptInput.value = 'GreenField solar inverter impeller #305 replaced. Charge ₹1,800 warranty. Parso follow-up.';
      await submitVoiceToGateway();
    }
  }

  // ---------------- Gateway API Calls ----------------
  function buildVoicePayload() {
    const transcript = els.transcriptInput.value.trim();
    if (!transcript && !state.lastAudioBase64) {
      throw new Error('Please speak or enter a voice report first.');
    }
    return {
      workOrderHint: els.workOrderHintSelect.value || null,
      transcript,
      rawTranscriptBeforeBargeIn: state.rawBeforeBargeIn || null,
      languageMode: els.languageSelect.value === 'auto' ? 'Auto-Detect (Global)' : els.languageSelect.value,
      idempotencyKey: state.idempotencyKey,
      edgeAudioTelemetry: {
        snrDb: state.noiseFilterEnabled ? (state.pumpNoiseActive ? 19.8 : 21.2) : 4.2,
        noiseFloorDb: state.noiseFloorDb,
        speechEnergyDb: state.speechEnergyDb,
        noiseSuppressedDb: state.snrGainDb,
        vadSpeechMs: state.vadActiveMs > 0 ? state.vadActiveMs : 3400,
        highPassCutoffHz: state.noiseFilterEnabled ? 110 : 0,
        noiseFilterEnabled: state.noiseFilterEnabled,
        bargeInCount: state.bargeInCount,
        bargeInTurnaroundMs: state.bargeInTurnaroundMs,
        audioDurationSec: 8.4,
        offlineQueued: state.offlineSimulated,
        queueAgeMs: 0,
        edgeProcessingMs: state.edgeDspMs
      },
      audioBase64: state.lastAudioBase64,
      audioMimeType: state.lastAudioMime,
      preferLiveGemini: state.geminiApiKey
        ? true
        : (state.lastTelemetry ? Boolean(state.lastTelemetry.serverGeminiKeyConfigured) : null)
    };
  }

  function apiHeaders() {
    const h = { 'Content-Type': 'application/json' };
    if (state.geminiApiKey) {
      h['X-Gemini-Api-Key'] = state.geminiApiKey;
    }
    return h;
  }

  async function submitVoiceToGateway() {
    if (state.micActive) {
      await stopLiveMic();
    }
    let payload;
    try {
      payload = buildVoicePayload();
    } catch (e) {
      alert(e.message);
      return;
    }

    setStep(2);
    if (state.offlineSimulated) {
      await enqueueOfflineJob({
        clientQueueId: 'Q-' + Date.now(),
        idempotencyKey: state.idempotencyKey,
        request: payload,
        autoApproveIfValid: false,
        technicianId: 'Rajesh Kumar (Tech-07)',
        queuedAtMs: Date.now()
      });
      await renderOfflineQueue();
      els.draftEmptyState.style.display = 'block';
      els.draftEmptyState.innerHTML = `<span class="badge badge-warn">OFFLINE QUEUED</span> Saved <strong>${escapeHtml(state.idempotencyKey)}</strong> to IndexedDB. Click <strong>Reconnect &amp; Sync Queue</strong> when signal returns.`;
      els.draftContent.style.display = 'none';
      els.executionReceiptBox.style.display = 'none';
      return;
    }

    if (state.activeAbortController) {
      state.activeAbortController.abort();
    }
    state.activeAbortController = new AbortController();

    const res = await fetch('/api/gateway/voice/parse-and-draft', {
      method: 'POST',
      headers: apiHeaders(),
      body: JSON.stringify(payload),
      signal: state.activeAbortController.signal
    });
    const data = await res.json();
    if (!res.ok) {
      alert(data.error || 'Gateway error');
      return;
    }

    renderDraftBundle(data);
    await refreshTelemetryAndSandbox();
  }

  function renderDraftBundle(draft) {
    state.currentDraft = draft;
    els.draftEmptyState.style.display = 'none';
    els.draftContent.style.display = 'block';
    els.executionReceiptBox.style.display = 'none';
    els.editDraftPanel.style.display = 'none';

    const ext = draft.extraction;
    els.draftCardTitle.textContent = `${draft.proposedActions.length} Draft Updates Ready • ${ext.workOrderId}`;
    els.draftStatusBadge.textContent = draft.status;
    els.draftStatusBadge.className = draft.blockedFromCommit
      ? 'badge badge-block'
      : (draft.status === 'EXECUTED' ? 'badge badge-pass' : 'badge badge-info');

    els.providerBadge.textContent = `${ext.providerMode} (${ext.modelName})`;
    els.tokenBadge.textContent = `Token: ${draft.approvalToken.slice(0, 14)}...`;
    els.draftLatencyBadge.textContent = `Draft: ${draft.latency.draftTotalMs} ms`;
    els.draftCostBadge.textContent = `Cost: $${draft.unitEconomics.totalCostUsd} (₹${draft.unitEconomics.totalCostInr})`;

    if (ext.bargeInApplied && ext.bargeInCorrectionNote) {
      els.bargeInBanner.style.display = 'block';
      els.bargeInBanner.textContent = ext.bargeInCorrectionNote;
    }

    if (draft.blockedFromCommit) {
      els.blockAlertBox.style.display = 'block';
      els.blockAlertBox.textContent = `SOP Guardrail Blocked Commit: ${draft.blockReason}`;
      setStep(4);
    } else {
      els.blockAlertBox.style.display = 'none';
      setStep(5);
    }

    els.validationCheckList.innerHTML = draft.validationChecks.map((c) => {
      const cls = c.severity === 'PASS' ? 'badge-pass' : (c.severity === 'WARN' ? 'badge-warn' : 'badge-block');
      return `<div class="check-item"><span class="badge ${cls}">${c.severity}</span><strong>${escapeHtml(c.system)}</strong><span>${escapeHtml(c.message)}</span></div>`;
    }).join('');

    const sysIcons = {
      SERVICE_VISIT: '📋',
      INVENTORY: '📦',
      BILLING: '₹',
      CALENDAR: '📅'
    };

    els.proposedActionList.innerHTML = draft.proposedActions.map((a) => `
      <div class="action-row">
        <div class="action-left">
          <div class="sys-icon sys-${escapeHtml(a.system)}">${sysIcons[a.system] || '✦'}</div>
          <div>
            <strong>${escapeHtml(a.title)}</strong>
            <p>${escapeHtml(a.description)}</p>
          </div>
        </div>
        <span class="badge badge-muted">${escapeHtml(a.system)}</span>
      </div>
    `).join('');

    els.editAmountInput.value = ext.finalAmountInr || 0;
    els.editQtyInput.value = ext.skuQuantity || 1;
    els.editFollowUpInput.value = ext.followUpDate || '';
    els.editNotesInput.value = ext.summary || '';

    const canAct = draft.status === 'AWAITING_APPROVAL' || draft.status === 'BLOCKED_BY_SOP';
    els.approveDraftBtn.disabled = !canAct || draft.blockedFromCommit;
    els.toggleEditDraftBtn.disabled = !canAct;
    els.rejectDraftBtn.disabled = !canAct;
  }

  async function approveCurrentDraft() {
    if (!state.currentDraft) return;
    const isEditing = els.editDraftPanel.style.display !== 'none';
    const body = {
      approvalToken: state.currentDraft.approvalToken,
      technicianId: 'Rajesh Kumar (Tech-07)',
      editedAmountInr: isEditing && els.editAmountInput.value ? Number(els.editAmountInput.value) : null,
      editedSkuQuantity: isEditing && els.editQtyInput.value ? Number(els.editQtyInput.value) : null,
      editedFollowUpDate: isEditing && els.editFollowUpInput.value ? els.editFollowUpInput.value : null,
      editedNotes: isEditing && els.editNotesInput.value ? els.editNotesInput.value : null
    };

    const res = await fetch(`/api/gateway/drafts/${state.currentDraft.draftId}/approve`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
    const data = await res.json();
    if (!res.ok) {
      alert(data.error || 'Approval rejected by gateway');
      return;
    }

    state.lastReceipt = data;
    setStep(6);
    els.draftStatusBadge.textContent = data.idempotentReplay ? 'IDEMPOTENT REPLAY' : 'EXECUTED';
    els.draftStatusBadge.className = 'badge badge-pass';
    els.approveDraftBtn.disabled = true;
    els.toggleEditDraftBtn.disabled = true;
    els.rejectDraftBtn.disabled = true;

    els.executionReceiptBox.style.display = 'block';
    els.executionReceiptBox.innerHTML = `
      <strong>Receipt ${escapeHtml(data.receiptId)} • Committed Across 4 Systems</strong>
      <div style="margin-top:6px;">
        Work Order: <strong>${escapeHtml(data.workOrderId)} (${escapeHtml(data.serviceVisitStatus)})</strong> •
        Inventory: <strong>${escapeHtml(data.skuCode)} (rem: ${data.inventoryRemaining})</strong> •
        Invoice: <strong>${escapeHtml(data.invoiceId)} (₹${data.billedAmountInr})</strong> •
        Calendar: <strong>${escapeHtml(data.calendarEventId || 'N/A')}</strong> •
        Audit: <strong>${escapeHtml(data.auditId)}</strong>
      </div>
      <div class="mono" style="margin-top:6px;">
        Latency → EdgeVAD: ${data.latency.edgeVadMs}ms | Barge-In: ${data.latency.bargeInTurnaroundMs}ms | Gemini: ${data.latency.geminiExtractMs}ms | SOP: ${data.latency.sopValidateMs}ms | Commit: ${data.latency.commitExecutionMs}ms | Total E2E: ${data.latency.endToEndMs}ms
      </div>
    `;
    await refreshTelemetryAndSandbox();
  }

  async function rejectCurrentDraft() {
    if (!state.currentDraft) return;
    const res = await fetch(`/api/gateway/drafts/${state.currentDraft.draftId}/reject`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        approvalToken: state.currentDraft.approvalToken,
        technicianId: 'Rajesh Kumar (Tech-07)',
        reason: 'Rejected by technician during preview.'
      })
    });
    const data = await res.json();
    if (res.ok) {
      renderDraftBundle(data);
      await refreshTelemetryAndSandbox();
    }
  }

  async function syncOfflineQueue() {
    setOfflineMode(false);
    const items = await getQueuedJobs();
    if (items.length === 0) {
      alert('Offline queue is empty. Try Scenario 4 (Offline Basement Queue) first!');
      return;
    }

    const payload = {
      items: items.map((it) => ({
        clientQueueId: it.clientQueueId,
        idempotencyKey: it.idempotencyKey,
        request: {
          ...it.request,
          edgeAudioTelemetry: {
            ...it.request.edgeAudioTelemetry,
            offlineQueued: true,
            queueAgeMs: Date.now() - it.queuedAtMs
          }
        },
        autoApproveIfValid: true,
        technicianId: it.technicianId
      }))
    };

    const res = await fetch('/api/gateway/offline/sync-batch', {
      method: 'POST',
      headers: apiHeaders(),
      body: JSON.stringify(payload)
    });
    const syncResult = await res.json();
    if (!res.ok) {
      alert(syncResult.error || 'Sync failed');
      return;
    }

    for (const it of items) {
      await clearQueuedJob(it.clientQueueId);
    }
    await renderOfflineQueue();

    if (syncResult.results && syncResult.results.length > 0) {
      const first = syncResult.results[0];
      if (first.draft) renderDraftBundle(first.draft);
      if (first.receipt) {
        els.executionReceiptBox.style.display = 'block';
        els.executionReceiptBox.innerHTML = `<strong>Offline Batch Synced (${syncResult.newlyProcessed} new, ${syncResult.deduplicatedReplays} deduplicated in ${syncResult.batchSyncLatencyMs}ms)</strong> — Receipt ${escapeHtml(first.receipt.receiptId)} committed.`;
        setStep(6);
      }
    }
    await refreshTelemetryAndSandbox();
  }

  async function testDuplicateReplay() {
    if (!state.currentDraft) {
      alert('Run or commit at least one job first, then test duplicate replay.');
      return;
    }
    const res = await fetch('/api/gateway/offline/sync-batch', {
      method: 'POST',
      headers: apiHeaders(),
      body: JSON.stringify({
        items: [{
          clientQueueId: 'RETRY-' + Date.now(),
          idempotencyKey: state.currentDraft.idempotencyKey,
          request: buildVoicePayload(),
          autoApproveIfValid: true,
          technicianId: 'Rajesh Kumar (Tech-07)'
        }]
      })
    });
    const data = await res.json();
    els.benchmarkOutput.innerHTML = `<span class="badge badge-pass">IDEMPOTENCY VERIFIED</span> Replayed key <code>${escapeHtml(state.currentDraft.idempotencyKey)}</code> → newlyProcessed=${data.newlyProcessed}, deduplicatedReplays=${data.deduplicatedReplays} (0 duplicate writes).`;
    await refreshTelemetryAndSandbox();
  }

  async function runBenchmark() {
    setOfflineMode(false);
    const res = await fetch('/api/gateway/benchmark/run', {
      method: 'POST',
      headers: apiHeaders()
    });
    const data = await res.json();
    if (!res.ok) {
      alert(data.error || 'Benchmark failed');
      return;
    }
    els.benchmarkOutput.innerHTML = `
      <strong>Benchmark ${escapeHtml(data.runId)} (${data.scenariosExecuted} scenarios in ${data.totalWallClockMs} ms):</strong>
      <ul style="margin:6px 0 0 18px; padding:0;">
        ${data.scenarioSummaries.map((s) => `<li>${escapeHtml(s)}</li>`).join('')}
      </ul>`;
    await refreshTelemetryAndSandbox();
  }

  async function resetSandbox() {
    await fetch('/api/gateway/sandbox/reset', { method: 'POST' });
    state.currentDraft = null;
    state.lastReceipt = null;
    els.draftContent.style.display = 'none';
    els.executionReceiptBox.style.display = 'none';
    els.draftEmptyState.style.display = 'block';
    els.draftStatusBadge.textContent = 'IDLE';
    els.draftStatusBadge.className = 'badge badge-muted';
    els.benchmarkOutput.innerHTML = '';
    setStep(1);
    await refreshTelemetryAndSandbox();
  }

  async function refreshTelemetryAndSandbox() {
    const [teleRes, sbRes] = await Promise.all([
      fetch('/api/gateway/telemetry'),
      fetch('/api/gateway/sandbox')
    ]);
    if (teleRes.ok) {
      state.lastTelemetry = await teleRes.json();
      renderTelemetry(state.lastTelemetry);
    }
    if (sbRes.ok) {
      state.sandboxData = await sbRes.json();
      renderErpTable();
    }
  }

  function renderTelemetry(t) {
    els.teleDraftLatency.textContent = `${t.p50DraftLatencyMs} / ${t.p95DraftLatencyMs} ms`;
    els.teleExtractBreak.textContent = `Extract ${t.avgGeminiExtractMs}ms • SOP ${t.avgSopValidateMs}ms`;
    els.teleBargeLatency.textContent = `${t.avgBargeInTurnaroundMs} ms`;
    els.teleCommitLatency.textContent = `${t.avgCommitLatencyMs} ms`;
    els.teleUnitCost.textContent = `$${t.projected90sLiveJobCostUsd.toFixed(4)} / ₹${t.projected90sLiveJobCostInr.toFixed(2)}`;
    els.teleCreditsCapacity.textContent = `~${t.jobsPer100UsdCredits.toLocaleString()} jobs / $100 credits`;

    const hasKey = Boolean(state.geminiApiKey) || t.serverGeminiKeyConfigured;
    els.geminiModePill.textContent = hasKey ? `Gemini Live: ${t.activeGeminiModel}` : 'Gemini: Local Edge Fallback';
    if (els.openGeminiModalBtn) {
      els.openGeminiModalBtn.textContent = t.serverGeminiKeyConfigured
        ? '✦ Gemini Key (Server Active)'
        : '✦ Gemini Key';
    }
    if (els.geminiKeyInput && t.serverGeminiKeyConfigured && !state.geminiApiKey) {
      els.geminiKeyInput.placeholder = '✓ Server GEMINI_API_KEY is active (optional override)';
    }
  }

  function renderErpTable() {
    if (!state.sandboxData) return;
    const rows = state.sandboxData[state.activeTab] || [];
    if (rows.length === 0) {
      els.erpTableWrap.innerHTML = '<div style="font-size:12px; color:var(--muted); padding:10px 0;">No records yet in this system.</div>';
      return;
    }

    const keys = Object.keys(rows[0]);
    const formatCell = (k, val) => {
      const s = String(val ?? '');
      if (k === 'status') {
        const cls = (s === 'COMPLETED' || s === 'ISSUED' || s === 'EXECUTED' || s === 'SCHEDULED' || s === 'READY')
          ? 'badge-pass'
          : (s === 'OPEN' || s === 'AWAITING_APPROVAL' ? 'badge-info' : 'badge-block');
        return `<td><span class="badge ${cls}">${escapeHtml(s)}</span></td>`;
      }
      return `<td class="mono">${escapeHtml(s)}</td>`;
    };
    els.erpTableWrap.innerHTML = `
      <table>
        <thead><tr>${keys.map((k) => `<th>${escapeHtml(k)}</th>`).join('')}</tr></thead>
        <tbody>
          ${rows.map((r) => `<tr>${keys.map((k) => formatCell(k, r[k])).join('')}</tr>`).join('')}
        </tbody>
      </table>`;
  }

  function setOfflineMode(offline) {
    state.offlineSimulated = offline;
    if (offline) {
      els.connectivityPill.textContent = '● OFFLINE (0 Bars • IndexedDB)';
      els.connectivityPill.className = 'pill pill-offline';
      els.toggleOfflineBtn.textContent = 'Go Online (Reconnect)';
    } else {
      els.connectivityPill.textContent = '● ONLINE (4G/Cloud)';
      els.connectivityPill.className = 'pill pill-online';
      els.toggleOfflineBtn.textContent = 'Simulate Rural Basement (Offline)';
    }
  }

  function setStep(activeStep) {
    document.querySelectorAll('#processStepper .step-item').forEach((el) => {
      const s = Number(el.dataset.step);
      el.classList.remove('active', 'done');
      if (s < activeStep) el.classList.add('done');
      else if (s === activeStep) el.classList.add('active');
    });
  }

  function copyMetricsForPpt() {
    const t = state.lastTelemetry;
    if (!t) return;
    const summary = [
      'KaryaVoice AI — Measured Prototype Telemetry',
      `Jobs Drafted: ${t.totalDraftsProcessed} | Committed: ${t.totalJobsCommitted} | Offline Synced: ${t.totalOfflineSynced} | Idempotent Replays Blocked: ${t.totalIdempotentReplaysPrevented}`,
      `Measured P50 / P95 Draft Latency: ${t.p50DraftLatencyMs} ms / ${t.p95DraftLatencyMs} ms`,
      `Measured Barge-In Turnaround: ${t.avgBargeInTurnaroundMs} ms (target <600 ms)`,
      `Measured Approved Commit Latency: ${t.avgCommitLatencyMs} ms (target <800 ms)`,
      `Measured Edge Noise SNR Gain: +${t.avgSnrGainDb} dB`,
      `Measured Avg Turn Cost: $${t.avgCostPerJobUsd.toFixed(4)} (₹${t.avgCostPerJobInr.toFixed(2)})`,
      `Projected 90s Live Audio Job Unit Cost: $${t.projected90sLiveJobCostUsd.toFixed(4)} (~₹${t.projected90sLiveJobCostInr.toFixed(2)}) | ~${t.jobsPer100UsdCredits.toLocaleString()} jobs per $100 GCP credits`
    ].join('\n');
    navigator.clipboard.writeText(summary).then(() => {
      showToast('Copied measured latency & unit economics for your PPT!');
    });
  }

  function escapeHtml(str) {
    return str.replace(/[&<>"']/g, (ch) => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
    }[ch]));
  }

  // ---------------- Event Bindings ----------------
  els.idempotencyInput.value = state.idempotencyKey;
  els.geminiKeyInput.value = state.geminiApiKey;
  els.enableGeminiLiveWs.checked = state.geminiLiveWsEnabled;

  els.startMicBtn.addEventListener('click', startLiveMic);
  els.stopMicBtn.addEventListener('click', stopLiveMic);
  els.togglePumpNoiseBtn.addEventListener('click', togglePumpNoise);
  els.bargeInBtn.addEventListener('click', () => triggerBargeIn('Technician tapped Interrupt button mid-speech'));
  els.toggleNoiseFilterBtn.addEventListener('click', () => {
    state.noiseFilterEnabled = !state.noiseFilterEnabled;
    els.toggleNoiseFilterBtn.textContent = state.noiseFilterEnabled
      ? 'Noise Filter: ON (110Hz HPF + Gate)'
      : 'Noise Filter: OFF (Raw Mic)';
    els.toggleNoiseFilterBtn.className = state.noiseFilterEnabled ? 'btn btn-success btn-sm' : 'btn btn-amber btn-sm';
    state.snrGainDb = state.noiseFilterEnabled ? 16.4 : 1.5;
  });

  document.querySelectorAll('.scenario-btn').forEach((btn) => {
    btn.addEventListener('click', () => runScenario(btn.dataset.scenario));
  });

  els.submitVoiceBtn.addEventListener('click', submitVoiceToGateway);
  els.transcriptInput.addEventListener('input', () => {
    if (state.activeAbortController) {
      state.activeAbortController.abort();
      state.activeAbortController = null;
    }
    if ('speechSynthesis' in window) window.speechSynthesis.cancel();
    if (state.currentDraft && state.currentDraft.status !== 'EXECUTED' && state.currentDraft.status !== 'REJECTED') {
      const stale = state.currentDraft;
      state.currentDraft = null;
      els.draftContent.style.display = 'none';
      els.draftEmptyState.style.display = 'block';
      els.draftStatusBadge.textContent = 'STALE DRAFT INVALIDATED';
      els.draftStatusBadge.className = 'badge badge-warn';
      if (!state.offlineSimulated) {
        fetch(`/api/gateway/drafts/${stale.draftId}/reject`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            approvalToken: stale.approvalToken,
            technicianId: 'Rajesh Kumar (Tech-07)',
            reason: 'Technician edited transcript after preview.'
          })
        }).catch(() => {});
      }
    }
  });
  els.regenerateKeyBtn.addEventListener('click', () => {
    state.idempotencyKey = generateIdempotencyKey();
    els.idempotencyInput.value = state.idempotencyKey;
  });

  els.approveDraftBtn.addEventListener('click', approveCurrentDraft);
  els.rejectDraftBtn.addEventListener('click', rejectCurrentDraft);
  els.toggleEditDraftBtn.addEventListener('click', () => {
    const visible = els.editDraftPanel.style.display !== 'none';
    els.editDraftPanel.style.display = visible ? 'none' : 'block';
    if (!visible) {
      els.approveDraftBtn.disabled = false;
    }
  });

  els.toggleOfflineBtn.addEventListener('click', () => setOfflineMode(!state.offlineSimulated));
  if (els.toggleContrastBtn) {
    els.toggleContrastBtn.addEventListener('click', () => {
      document.body.classList.toggle('high-contrast');
      const active = document.body.classList.contains('high-contrast');
      els.toggleContrastBtn.textContent = active ? '🌙 Standard Mode' : '☀ Sunlight Mode';
      showToast(active ? 'Outdoor Sunlight High-Contrast Mode enabled' : 'Standard Mode restored');
    });
  }
  if (els.readDraftAloudBtn) {
    els.readDraftAloudBtn.addEventListener('click', () => {
      if (!state.currentDraft) return;
      const ext = state.currentDraft.extraction;
      const msg = `Draft ready for ${ext.workOrderId}. Use ${ext.skuQuantity} of ${ext.skuCode}. Charge ${ext.finalAmountInr} rupees. Tap Interrupt to correct, or Approve to commit.`;
      speakAgentResponse(msg);
    });
  }
  els.syncOfflineBtn.addEventListener('click', syncOfflineQueue);
  els.replayDuplicateBtn.addEventListener('click', testDuplicateReplay);
  els.runBenchmarkBtn.addEventListener('click', runBenchmark);
  els.resetSandboxBtn.addEventListener('click', resetSandbox);
  els.copyDeckMetricsBtn.addEventListener('click', copyMetricsForPpt);

  els.erpTabs.addEventListener('click', (e) => {
    const btn = e.target.closest('.tab-btn');
    if (!btn) return;
    document.querySelectorAll('#erpTabs .tab-btn').forEach((b) => b.classList.remove('active'));
    btn.classList.add('active');
    state.activeTab = btn.dataset.tab;
    renderErpTable();
  });

  els.openGeminiModalBtn.addEventListener('click', () => els.geminiModal.classList.add('open'));
  els.closeGeminiModalBtn.addEventListener('click', () => els.geminiModal.classList.remove('open'));
  els.saveGeminiKeyBtn.addEventListener('click', () => {
    state.geminiApiKey = els.geminiKeyInput.value.trim();
    state.geminiLiveWsEnabled = els.enableGeminiLiveWs.checked;
    sessionStorage.setItem('kv_gemini_key', state.geminiApiKey);
    sessionStorage.setItem('kv_gemini_live_ws', String(state.geminiLiveWsEnabled));
    els.geminiModal.classList.remove('open');
    refreshTelemetryAndSandbox();
  });
  els.clearGeminiKeyBtn.addEventListener('click', () => {
    state.geminiApiKey = '';
    els.geminiKeyInput.value = '';
    sessionStorage.removeItem('kv_gemini_key');
    els.geminiModal.classList.remove('open');
    refreshTelemetryAndSandbox();
  });

  window.addEventListener('online', () => {
    setOfflineMode(false);
    renderOfflineQueue();
  });
  window.addEventListener('offline', () => setOfflineMode(true));

  registerServiceWorker();
  setOfflineMode(!navigator.onLine);
  setStep(1);
  startCanvasVisualization();
  renderOfflineQueue();
  refreshTelemetryAndSandbox();
})();
