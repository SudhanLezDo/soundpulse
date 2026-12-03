(() => {
  const $ = (id) => document.getElementById(id);

  const state = {
    deviceKey: 'speaker',
    deviceName: 'No Headphones Connected',
    isHeadphone: false,
    enabled: true,
    leftDb: 0,
    rightDb: 0,
    boostDb: 0,
    leftClarityDb: 0,
    rightClarityDb: 0,
    limiter: true,
    preset: 'balanced'
  };

  window.setSystemTheme = (isDark) => {
    document.documentElement.setAttribute('data-theme', isDark ? 'dark' : 'light');
    window.SoundBridge?.setTheme?.(Boolean(isDark));
  };

  window.applyDynamicColors = (p) => {
    if (!p) return;
    const isDark = document.documentElement.getAttribute('data-theme') === 'dark';
    const r = document.documentElement.style;
    r.setProperty('--primary', isDark ? p.darkPrimary : p.lightPrimary);
    r.setProperty('--on-primary', isDark ? p.darkOnPrimary : p.lightOnPrimary);
    r.setProperty('--primary-container', isDark ? p.darkPrimaryContainer : p.lightPrimaryContainer);
    r.setProperty('--on-primary-container', isDark ? p.darkOnPrimaryContainer : p.lightOnPrimaryContainer);
  };

  function syncUI(statusObj) {
    $('leftSlider').value = state.leftDb;
    $('rightSlider').value = state.rightDb;
    $('boostSlider').value = state.boostDb;
    $('leftClaritySlider').value = state.leftClarityDb;
    $('rightClaritySlider').value = state.rightClarityDb;
    $('limiterToggle').checked = Boolean(state.limiter);

    const diff = state.rightDb - state.leftDb;
    $('balanceSlider').value = Math.max(-100, Math.min(100, Math.round((diff / 24) * 100)));

    $('leftDbVal').textContent = `${state.leftDb >= 0 ? '+' : ''}${state.leftDb.toFixed(1)} dB`;
    $('rightDbVal').textContent = `${state.rightDb >= 0 ? '+' : ''}${state.rightDb.toFixed(1)} dB`;
    $('leftGainChip').textContent = $('leftDbVal').textContent;
    $('rightGainChip').textContent = $('rightDbVal').textContent;
    $('boostDbVal').textContent = `+${state.boostDb} dB`;
    $('leftClarityDbVal').textContent = `+${state.leftClarityDb.toFixed(1)} dB`;
    $('rightClarityDbVal').textContent = `+${state.rightClarityDb.toFixed(1)} dB`;

    // Sync calibration sheet live readouts
    $('calibLeftVal').textContent = $('leftDbVal').textContent;
    $('calibRightVal').textContent = $('rightDbVal').textContent;
    $('calibClarityVal').textContent = `L+${state.leftClarityDb.toFixed(1)} / R+${state.rightClarityDb.toFixed(1)}`;
    const pctPos = Math.max(8, Math.min(92, 50 + (diff / 24) * 42));
    $('calibCenterDot').style.left = `${pctPos}%`;

    if (Math.abs(diff) < 0.25) {
      $('balanceLabel').textContent = 'Center';
    } else if (diff < 0) {
      $('balanceLabel').textContent = `L +${Math.abs(diff).toFixed(1)} dB`;
    } else {
      $('balanceLabel').textContent = `R +${diff.toFixed(1)} dB`;
    }

    $('powerBtn').classList.toggle('active', state.isHeadphone && state.enabled);

    document.querySelectorAll('#boostChips .chip').forEach((c) => {
      c.classList.toggle('active', Number(c.dataset.boost) === Number(state.boostDb));
    });
    document.querySelectorAll('#presetChips .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.preset === state.preset);
    });

    const banner = $('deviceBanner');
    const wrap = $('headphoneControlsWrap');
    const pill = $('engineStatusPill');

    if (state.isHeadphone) {
      banner.classList.add('connected');
      wrap.classList.remove('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = state.deviceName;
      $('deviceSub').textContent = 'Saved profile for this headphone only';
      pill.classList.remove('hidden');

      if (!state.enabled) {
        pill.textContent = 'Paused';
        pill.classList.remove('live');
      } else if (statusObj && (statusObj.dpAttached || statusObj.leAttached)) {
        pill.textContent = statusObj.dpAttached ? 'Active · Headphone' : 'Active · Boost';
        pill.classList.add('live');
      } else if (statusObj && statusObj.error) {
        pill.textContent = 'Device Restricted';
        pill.classList.remove('live');
        $('deviceNote').textContent = `Audio effect note: ${statusObj.error}`;
      } else {
        pill.textContent = 'Active · Headphone';
        pill.classList.add('live');
      }
    } else {
      banner.classList.remove('connected');
      wrap.classList.add('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = 'No Headphones Connected';
      $('deviceSub').textContent = 'Connect wired, USB, or Bluetooth headphones to adjust';
      pill.classList.add('hidden');
      pill.classList.remove('live');
    }
  }

  window.onAudioDeviceChanged = () => {
    if (!window.SoundBridge?.getActiveDeviceAndProfile) {
      syncUI(null);
      return;
    }
    try {
      const data = JSON.parse(window.SoundBridge.getActiveDeviceAndProfile());
      state.deviceKey = data.deviceKey || 'speaker';
      state.deviceName = data.deviceName || 'No Headphones Connected';
      state.isHeadphone = Boolean(data.isHeadphone);
      const p = data.profile || {};
      state.enabled = p.enabled !== undefined ? Boolean(p.enabled) : true;
      state.leftDb = Number(p.leftDb || 0);
      state.rightDb = Number(p.rightDb || 0);
      state.boostDb = Number(p.boostDb || 0);
      state.leftClarityDb = Number(p.leftClarityDb ?? p.clarityDb ?? 0);
      state.rightClarityDb = Number(p.rightClarityDb || 0);
      state.limiter = p.limiter !== undefined ? Boolean(p.limiter) : true;
      state.preset = p.preset !== undefined ? String(p.preset) : 'balanced';
      syncUI(data);
    } catch {}
  };

  function pushToNative() {
    syncUI(null);
    if (!state.isHeadphone || !window.SoundBridge?.applyDeviceSettings) return;
    window.SoundBridge.applyDeviceSettings(
      state.deviceKey,
      state.deviceName,
      Boolean(state.enabled),
      Number(state.leftDb),
      Number(state.rightDb),
      Number(state.boostDb),
      Number(state.leftClarityDb),
      Number(state.rightClarityDb),
      Boolean(state.limiter),
      String(state.preset || '')
    );
    setTimeout(() => {
      if (window.SoundBridge?.getActiveDeviceAndProfile) {
        try {
          syncUI(JSON.parse(window.SoundBridge.getActiveDeviceAndProfile()));
        } catch {}
      }
    }, 160);
  }

  $('balanceSlider').addEventListener('input', (e) => {
    const v = Number(e.target.value);
    state.preset = '';
    if (v <= 0) {
      state.leftDb = 0;
      state.rightDb = Number(((v / 100) * 24).toFixed(1));
    } else {
      state.rightDb = 0;
      state.leftDb = Number(((-v / 100) * 24).toFixed(1));
    }
    pushToNative();
  });

  $('leftSlider').addEventListener('input', (e) => {
    state.preset = '';
    state.leftDb = Number(e.target.value);
    pushToNative();
  });

  $('rightSlider').addEventListener('input', (e) => {
    state.preset = '';
    state.rightDb = Number(e.target.value);
    pushToNative();
  });

  $('leftClaritySlider').addEventListener('input', (e) => {
    state.preset = '';
    state.leftClarityDb = Number(e.target.value);
    pushToNative();
  });

  $('rightClaritySlider').addEventListener('input', (e) => {
    state.preset = '';
    state.rightClarityDb = Number(e.target.value);
    pushToNative();
  });

  $('boostSlider').addEventListener('input', (e) => {
    state.preset = '';
    state.boostDb = Number(e.target.value);
    pushToNative();
  });

  $('limiterToggle').addEventListener('change', (e) => {
    state.limiter = e.target.checked;
    pushToNative();
  });

  $('autoApplyToggle').addEventListener('change', (e) => {
    window.SoundBridge?.setAutoApply?.(e.target.checked);
  });

  $('centerBtn').addEventListener('click', () => {
    state.leftDb = 0;
    state.rightDb = 0;
    state.preset = 'balanced';
    pushToNative();
  });

  $('resetAllBtn').addEventListener('click', () => {
    if (!state.isHeadphone) return;
    state.enabled = true;
    state.leftDb = 0;
    state.rightDb = 0;
    state.boostDb = 0;
    state.leftClarityDb = 0;
    state.rightClarityDb = 0;
    state.limiter = true;
    state.preset = 'balanced';
    pushToNative();
  });

  $('powerBtn').addEventListener('click', () => {
    if (!state.isHeadphone) return;
    state.enabled = !state.enabled;
    pushToNative();
  });

  document.querySelectorAll('#boostChips .chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      state.preset = '';
      state.boostDb = Number(chip.dataset.boost);
      pushToNative();
    });
  });

  document.querySelectorAll('#presetChips .chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      const p = chip.dataset.preset;
      state.preset = p;
      state.enabled = true;
      if (p === 'balanced') { state.leftDb = 0; state.rightDb = 0; state.boostDb = 0; state.leftClarityDb = 0; state.rightClarityDb = 0; }
      else if (p === 'right-trim') { state.leftDb = 0; state.rightDb = -3; state.boostDb = 0; state.leftClarityDb = 0; state.rightClarityDb = 0; }
      else if (p === 'left-clarity') { state.leftDb = 0; state.rightDb = -2.5; state.boostDb = 0; state.leftClarityDb = 3.5; state.rightClarityDb = 0; }
      else if (p === 'loud') { state.leftDb = 0; state.rightDb = 0; state.boostDb = 10; }
      else if (p === 'max') { state.leftDb = 0; state.rightDb = 0; state.boostDb = 15; }
      pushToNative();
    });
  });

  $('testLeftBtn').addEventListener('click', () => window.SoundBridge?.playTestTone('left'));
  $('testStereoBtn').addEventListener('click', () => window.SoundBridge?.playTestTone('stereo'));
  $('testRightBtn').addEventListener('click', () => window.SoundBridge?.playTestTone('right'));

  $('mediaVolSlider').addEventListener('input', (e) => {
    const pct = Number(e.target.value);
    $('mediaVolVal').textContent = `${pct}%`;
    window.SoundBridge?.setMediaVolumePercent(pct);
  });

  // Guided 2-Step Center-Lock Calibration
  const calibSheet = $('calibSheetBackdrop');
  function closeCalib() {
    calibSheet.classList.add('hidden');
    window.SoundBridge?.stopCalibrationTone?.();
  }

  $('openCalibBtn').addEventListener('click', () => {
    if (!state.isHeadphone) return;
    state.enabled = true;
    $('calibStepLabel').textContent = 'Step 1 of 2 · Voice Center Lock';
    $('calibDesc').textContent =
      'Listen to the warm tone playing in both ears. Tap "Pulls Right" if you hear it more on the right until it sits dead-center.';
    $('calibStep1Actions').classList.remove('hidden');
    $('calibStep2Actions').classList.add('hidden');
    calibSheet.classList.remove('hidden');
    pushToNative();
    window.SoundBridge?.startCalibrationTone?.('voice');
  });

  $('closeCalibBtn').addEventListener('click', closeCalib);
  calibSheet.addEventListener('click', (e) => { if (e.target === calibSheet) closeCalib(); });

  $('calibRightBtn').addEventListener('click', () => {
    state.preset = '';
    if (state.leftDb > 0) {
      state.leftDb = Math.max(0, Number((state.leftDb - 0.5).toFixed(1)));
    } else {
      state.rightDb = Math.max(-24, Number((state.rightDb - 0.5).toFixed(1)));
    }
    pushToNative();
  });

  $('calibLeftBtn').addEventListener('click', () => {
    state.preset = '';
    if (state.rightDb < 0) {
      state.rightDb = Math.min(0, Number((state.rightDb + 0.5).toFixed(1)));
    } else {
      state.leftDb = Math.max(-24, Number((state.leftDb - 0.5).toFixed(1)));
    }
    pushToNative();
  });

  $('calibCenterDoneBtn').addEventListener('click', () => {
    $('calibStepLabel').textContent = 'Step 2 of 2 · Speech Clarity Check';
    $('calibDesc').textContent =
      'Now listen to the high clarity tone. Boost whichever ear feels slightly less sharp until clarity is balanced.';
    $('calibStep1Actions').classList.add('hidden');
    $('calibStep2Actions').classList.remove('hidden');
    window.SoundBridge?.startCalibrationTone?.('clarity');
  });

  $('calibLeftClarityBtn').addEventListener('click', () => {
    state.leftClarityDb = Math.min(6, Number((state.leftClarityDb + 0.5).toFixed(1)));
    pushToNative();
  });

  $('calibRightClarityBtn').addEventListener('click', () => {
    state.rightClarityDb = Math.min(6, Number((state.rightClarityDb + 0.5).toFixed(1)));
    pushToNative();
  });

  $('calibFinishBtn').addEventListener('click', () => {
    pushToNative();
    closeCalib();
  });

  // Saved Headphone Profiles Sheet
  const profilesSheet = $('profilesSheetBackdrop');
  function renderProfilesList() {
    const el = $('profilesList');
    let list = [];
    try {
      list = JSON.parse(window.SoundBridge?.getAllProfiles?.() || '[]');
    } catch {}
    if (!list.length) {
      el.innerHTML = '<p class="calib-desc">No saved headphones yet. Connect wired, USB, or Bluetooth headphones and adjust your balance to save its profile automatically.</p>';
      return;
    }
    el.innerHTML = list.map((p) => {
      const activeTag = p.deviceKey === state.deviceKey ? ' · Connected' : '';
      const l = Number(p.leftDb || 0).toFixed(1);
      const r = Number(p.rightDb || 0).toFixed(1);
      const b = Math.round(Number(p.boostDb || 0));
      const lc = Number(p.leftClarityDb ?? p.clarityDb ?? 0).toFixed(1);
      const rc = Number(p.rightClarityDb || 0).toFixed(1);
      return `
        <div class="profile-item" data-key="${String(p.deviceKey || '').replace(/"/g, '&quot;')}">
          <div class="profile-item-info">
            <div class="profile-item-name">🎧 ${p.deviceName || p.deviceKey}${activeTag}</div>
            <div class="profile-item-meta">L ${l} / R ${r} dB · Clarity L+${lc}/R+${rc} · Boost +${b} dB</div>
          </div>
          <div class="profile-item-actions">
            <button type="button" class="icon-btn-sm" data-rename="${String(p.deviceKey || '').replace(/"/g, '&quot;')}" title="Rename">✎</button>
            <button type="button" class="icon-btn-sm" data-del="${String(p.deviceKey || '').replace(/"/g, '&quot;')}" title="Delete">✕</button>
          </div>
        </div>
      `;
    }).join('');

    el.querySelectorAll('[data-rename]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const key = btn.dataset.rename;
        const next = prompt('Rename headphone profile:');
        if (next && next.trim()) {
          window.SoundBridge?.renameProfile?.(key, next.trim());
          renderProfilesList();
          window.onAudioDeviceChanged();
        }
      });
    });

    el.querySelectorAll('[data-del]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const key = btn.dataset.del;
        window.SoundBridge?.deleteProfile?.(key);
        renderProfilesList();
        window.onAudioDeviceChanged();
      });
    });
  }

  $('openProfilesBtn').addEventListener('click', () => {
    renderProfilesList();
    profilesSheet.classList.remove('hidden');
  });
  $('closeProfilesBtn').addEventListener('click', () => profilesSheet.classList.add('hidden'));
  profilesSheet.addEventListener('click', (e) => { if (e.target === profilesSheet) profilesSheet.classList.add('hidden'); });

  document.addEventListener('pointerdown', (e) => {
    const btn = e.target.closest('.btn, .chip, .power-btn, .calib-hero-btn, .icon-btn-sm');
    if (!btn) return;
    btn.classList.add('is-pressed');
    clearTimeout(btn.__pt);
    btn.__pt = setTimeout(() => btn.classList.remove('is-pressed'), 140);
  }, { passive: true });

  if (window.SoundBridge?.isSystemDark) {
    window.setSystemTheme(window.SoundBridge.isSystemDark());
  }
  if (window.SoundBridge?.getAutoApply) {
    $('autoApplyToggle').checked = Boolean(window.SoundBridge.getAutoApply());
  }
  if (window.SoundBridge?.getMediaVolumePercent) {
    const v = window.SoundBridge.getMediaVolumePercent();
    $('mediaVolSlider').value = v;
    $('mediaVolVal').textContent = `${v}%`;
  }
  window.onAudioDeviceChanged();
})();
