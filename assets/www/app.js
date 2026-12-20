/* ===== Material 3 Expressive motion (same block in PricePulse and SoundPulse, keep them identical) =====
   Springs for anything that moves, short fades for anything that only appears. Nothing loops, and Android's
   "Remove animations" setting turns all of it off. The curves live in styles.css (--spring-*). */
const Motion = (() => {
  const calm = window.matchMedia('(prefers-reduced-motion: reduce)');
  const curve = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim() || 'ease-out';
  const still = () => calm.matches || document.hidden;

  function play(el, frames, name, duration, delay = 0) {
    if (still() || !el.animate) return null;
    return el.animate(frames, { duration, delay, easing: curve(name), fill: 'backwards' });
  }

  /** Sheets, toasts and bars that are hidden with `.hidden` first play their way out (CSS: `.leaving`). */
  function exits(selector, ms = 260) {
    document.querySelectorAll(selector).forEach((el) => {
      let was = el.classList.contains('hidden');
      let timer = 0;
      new MutationObserver(() => {
        const now = el.classList.contains('hidden');
        if (now === was) return;
        was = now;
        clearTimeout(timer);
        if (now && !still()) {
          el.classList.add('leaving');
          timer = setTimeout(() => el.classList.remove('leaving'), ms);
        } else {
          el.classList.remove('leaving');
        }
      }).observe(el, { attributes: true, attributeFilter: ['class'] });
    });
  }

  /** The parts of a page come up into place one after another, once, the first time the page is shown. */
  const arrived = new WeakSet();
  function arrive(box) {
    if (!box || arrived.has(box)) return;
    arrived.add(box);
    [...box.children].filter((el) => el.offsetParent).slice(0, 10).forEach((el, i) => {
      play(el, [{ transform: 'translateY(36px) scale(0.95)' }, { transform: 'none' }], '--spring-slow-spatial', 600, i * 45);
      play(el, [{ opacity: 0 }, {}], '--spring-default-effects', 220, i * 45);
    });
  }

  /** Call before a list is rebuilt, then call the result after: kept rows spring to their new place, new ones pop in,
      removed ones shrink away. */
  function list(box, rows, key) {
    const at = (el, b) => { const r = el.getBoundingClientRect(); return { x: r.left - b.left, y: r.top - b.top, w: r.width, h: r.height, top: r.top, bottom: r.bottom }; };
    const seen = (r) => r.bottom > 0 && r.top < innerHeight;
    const b0 = box.getBoundingClientRect();
    const before = new Map([...box.querySelectorAll(rows)].map((el) => [el.dataset[key], { el, r: at(el, b0) }]));
    return () => {
      if (still() || !box.offsetParent) return;
      const b1 = box.getBoundingClientRect();
      const now = [...box.querySelectorAll(rows)].map((el) => ({ el, r: at(el, b1), old: before.get(el.dataset[key]) }));
      let order = 0;
      now.forEach(({ el, r, old }) => {
        before.delete(el.dataset[key]);
        if (old) {
          const dx = old.r.x - r.x;
          const dy = old.r.y - r.y;
          if ((Math.abs(dx) > 1 || Math.abs(dy) > 1) && (seen(r) || seen(old.r))) {
            play(el, [{ transform: `translate(${dx}px, ${dy}px)` }, { transform: 'none' }], '--spring-default-spatial', 500);
          }
        } else if (seen(r)) {
          const wait = Math.min(order++, 8) * 45;
          play(el, [{ transform: 'translateY(28px) scale(0.92)' }, { transform: 'none' }], '--spring-default-spatial', 500, wait);
          play(el, [{ opacity: 0 }, {}], '--spring-default-effects', 200, wait);
        }
      });
      [...before.values()].filter(({ r }) => seen(r)).slice(0, 6).forEach(({ el, r }) => {
        const ghost = el.cloneNode(true);
        ghost.className += ' motion-ghost';
        Object.assign(ghost.style, { left: `${r.x}px`, top: `${r.y}px`, width: `${r.w}px`, height: `${r.h}px` });
        ghost.setAttribute('aria-hidden', 'true');
        box.appendChild(ghost);
        const a = play(ghost, [{ transform: 'none', opacity: 1 }, { transform: 'scale(0.86)', opacity: 0 }], '--spring-default-effects', 200);
        if (a) a.onfinish = a.oncancel = () => ghost.remove(); else ghost.remove();
      });
    };
  }

  /** Only the characters that changed roll: up for more, down for less. Very fast changes (a dragged slider) just show. */
  const number = (s) => { const m = String(s).replace(/[−–]/g, '-').match(/-?\d[\d,]*\.?\d*/); return m ? Number(m[0].replace(/,/g, '')) : 0; };
  function roll(el, value, about = '') {
    const text = String(value);
    const old = el.__roll;
    const t = performance.now();
    if (old && old.text === text && old.about === about) return;
    el.__roll = { text, about, t };
    clearTimeout(el.__rollEnd);
    if (!old || old.about !== about || t - old.t < 90 || still() || !el.offsetParent) { el.textContent = text; return; }
    const from = number(text) >= number(old.text) ? 1 : -1;
    const shift = old.text.length - text.length;
    el.textContent = '';
    [...text].forEach((c, i) => {
      if (c === old.text[i + shift]) { el.append(c); return; }
      const s = document.createElement('span');
      s.className = 'motion-char';
      s.textContent = c;
      el.append(s);
      play(s, [{ transform: `translateY(${from * 70}%)` }, { transform: 'none' }], '--spring-fast-spatial', 350);
      play(s, [{ opacity: 0 }, {}], '--spring-fast-effects', 150);
    });
    el.__rollEnd = setTimeout(() => { el.textContent = text; }, 380);
  }

  /** A quick bounce when something changes: a badge, the power sign, a tab that was chosen. */
  function bump(el, turn = -14, size = 0.28) {
    if (el) play(el, [{ transform: `scale(${1 + size}) rotate(${turn}deg)` }, { transform: 'none' }], '--spring-bouncy', 600);
  }

  /** A range slider springs to [to] instead of jumping (presets, buttons, volume keys). Only the picture moves. */
  function slide(input, to) {
    slideStop(input);
    let x = Number(input.value);
    const target = Number(to);
    const span = Number(input.max) - Number(input.min) || 1;
    if (still() || input.classList.contains('is-grabbed') || !input.offsetParent || Math.abs(target - x) < span * 0.015) { input.value = target; return; }
    const step = input.step;
    let v = 0;
    let last = 0;
    const run = { frame: 0, end: () => { cancelAnimationFrame(run.frame); input.step = step; input.__slide = null; } };
    input.__slide = run;
    input.step = 'any';
    const tick = (now) => {
      const dt = Math.min(0.032, last ? (now - last) / 1000 : 0.016);
      last = now;
      for (let i = 0; i < 4; i++) { v += (380 * (target - x) - 2 * 0.8 * Math.sqrt(380) * v) * (dt / 4); x += v * (dt / 4); }
      if (Math.abs(target - x) < span * 0.001 && Math.abs(v) < span * 0.01) { run.end(); input.value = target; return; }
      input.value = x;
      run.frame = requestAnimationFrame(tick);
    };
    run.frame = requestAnimationFrame(tick);
  }
  function slideStop(input) { input.__slide?.end(); }

  /** Light and dark melt into each other. */
  function melt(change) {
    if (still() || !document.startViewTransition) { change(); return; }
    document.startViewTransition(change);
  }

  return { exits, arrive, list, roll, bump, slide, slideStop, melt };
})();

(() => {
  const $ = (id) => document.getElementById(id);
  const THEME_KEY = 'soundpulse_theme_v1';
  const AMOLED_KEY = 'soundpulse_amoled_v1';
  const SLIDER_HAPTICS_KEY = 'soundpulse_slider_haptics_v1';
  const NAV_HAPTICS_KEY = 'soundpulse_nav_haptics_v1';
  const UPDATE_URL = 'https://soundpulse-updates.vercel.app/version.json';

  let sliderHapticsEnabled = localStorage.getItem(SLIDER_HAPTICS_KEY) !== 'false';
  let navHapticsEnabled = localStorage.getItem(NAV_HAPTICS_KEY) === 'true';
  let lastTickHapticTs = 0;
  function haptic(type = 'tap', group = 'nav') {
    if (group === 'slider' && !sliderHapticsEnabled) return;
    if (group === 'nav' && !navHapticsEnabled) return;
    if (type === 'tick') {
      const now = Date.now();
      if (now - lastTickHapticTs < 28) return;
      lastTickHapticTs = now;
    }
    if (window.SoundBridge?.haptic) {
      window.SoundBridge.haptic(type);
    } else if (navigator.vibrate) {
      navigator.vibrate(type === 'tick' ? 3 : 6);
    }
  }
  const APP_VERSION_CODE = 45;
  const APP_VERSION_NAME = '1.2.42';

  const state = {
    deviceKey: 'speaker',
    deviceName: 'No Headphones Connected',
    isHeadphone: false,
    enabled: true,
    balanceDb: 0,      // -10.0 to +10.0 dB in 0.1 dB steps
    boostDb: 0,
    limiter: true,
    preset: 'balanced',
    theme: (() => {
      const saved = localStorage.getItem(THEME_KEY) || 'system';
      if (saved === 'amoled') {
        localStorage.setItem(AMOLED_KEY, 'true');
        localStorage.setItem(THEME_KEY, 'dark');
        return 'dark';
      }
      return saved;
    })(),
    amoled: localStorage.getItem(AMOLED_KEY) === 'true'
  };

  let systemDark = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
  let dynamicPalette = null;

  function applyTheme(mode) {
    state.theme = (mode === 'amoled' ? 'dark' : mode) || 'system';
    localStorage.setItem(THEME_KEY, state.theme);
    const base = state.theme === 'system' ? (systemDark ? 'dark' : 'light') : state.theme;
    const resolved = (base === 'dark' && state.amoled) ? 'amoled' : base;
    document.documentElement.setAttribute('data-theme', resolved);

    if (dynamicPalette) {
      const isDarkLike = resolved === 'dark' || resolved === 'amoled';
      const r = document.documentElement.style;
      r.setProperty('--primary', isDarkLike ? dynamicPalette.darkPrimary : dynamicPalette.lightPrimary);
      r.setProperty('--on-primary', isDarkLike ? dynamicPalette.darkOnPrimary : dynamicPalette.lightOnPrimary);
      r.setProperty('--primary-container', isDarkLike ? dynamicPalette.darkPrimaryContainer : dynamicPalette.lightPrimaryContainer);
      r.setProperty('--on-primary-container', isDarkLike ? dynamicPalette.darkOnPrimaryContainer : dynamicPalette.lightOnPrimaryContainer);
    }

    const isDarkLike = resolved === 'dark' || resolved === 'amoled';
    window.SoundBridge?.setTheme?.(isDarkLike, resolved === 'amoled');
    syncThemeDropdown();

    const amoledRow = $('amoledRow');
    const amoledToggle = $('amoledToggle');
    const amoledDesc = $('amoledDesc');
    if (amoledToggle) {
      amoledToggle.checked = state.amoled;
      amoledToggle.disabled = base !== 'dark';
    }
    if (amoledRow) amoledRow.classList.toggle('is-disabled', base !== 'dark');
    if (amoledDesc) {
      amoledDesc.textContent = base === 'dark'
        ? 'True #000000 black background in Dark mode'
        : 'Switch to Dark mode to enable Pure AMOLED';
    }
  }

  window.setSystemTheme = (isDark) => {
    systemDark = Boolean(isDark);
    if (state.theme === 'system') applyTheme('system');
  };

  window.applyDynamicColors = (p) => {
    dynamicPalette = p;
    applyTheme(state.theme);
  requestAnimationFrame(() => updateEdgeBlur($(`view-${activeTab}`)));
  window.addEventListener('resize', () => updateEdgeBlur($(`view-${activeTab}`)));
  };

  function syncThemeDropdown() {
    const wrap = $('themeDropdown');
    if (!wrap) return;
    const labels = { system: 'System', light: 'Light', dark: 'Dark' };
    wrap.querySelector('.m3-select-label').textContent = labels[state.theme] || 'System';
    wrap.querySelectorAll('.m3-menu-item').forEach((item) => {
      item.classList.toggle('active', item.dataset.value === state.theme);
    });
  }

  // 2-Tab Navigation (Menu, Settings)
  const TABS = ['menu', 'settings'];
  let activeTab = 'menu';

  function updateEdgeBlur(viewEl) {
    const topEl = $('edgeBlurTop');
    const botEl = $('edgeBlurBottom');
    if (!viewEl || !topEl || !botEl) return;
    topEl.classList.toggle('visible', viewEl.scrollTop > 4);
    const canScrollMore = viewEl.scrollTop + viewEl.clientHeight < viewEl.scrollHeight - 6;
    botEl.classList.toggle('visible', canScrollMore);
  }

  function switchTab(tabName) {
    const idx = TABS.indexOf(tabName);
    if (idx === -1) return;
    if (activeTab !== tabName) haptic('tick', 'nav');
    activeTab = tabName;
    Motion.arrive($(`view-${tabName}`).firstElementChild);
    $('pagesTrack').style.transform = `translate3d(${-idx * 50}%, 0, 0)`;
    document.querySelectorAll('.nav-item').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.tab === tabName);
    });
    if (tabName === 'settings') renderProfilesList();
    updateEdgeBlur($(`view-${tabName}`));
  }

  document.querySelectorAll('.nav-item').forEach((btn) => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });

  // Whole-App Vertical Overscroll Spring Bounce + Progressive Edge Blur (horizontal swipe disabled)
  document.querySelectorAll('.view').forEach((viewEl) => {
    viewEl.addEventListener('scroll', () => {
      if (viewEl.id === `view-${activeTab}`) updateEdgeBlur(viewEl);
    }, { passive: true });
    const wrapper = document.createElement('div');
    wrapper.className = 'view-inner-bounce';
    while (viewEl.firstChild) wrapper.appendChild(viewEl.firstChild);
    viewEl.appendChild(wrapper);

    let osStartY = 0;
    let osActive = false;

    viewEl.addEventListener('touchstart', (e) => {
      if (e.touches.length !== 1) return;
      if (e.target && e.target.closest && e.target.closest('input[type="range"]')) return;
      osStartY = e.touches[0].clientY;
      osActive = false;
      wrapper.classList.add('os-bouncing');
    }, { passive: true });

    viewEl.addEventListener('touchmove', (e) => {
      if (!e.touches.length) return;
      if (e.target && e.target.closest && e.target.closest('input[type="range"]')) return;
      const dy = e.touches[0].clientY - osStartY;
      const st = viewEl.scrollTop;
      const atTop = st <= 0 && dy > 0;
      const atBottom = st + viewEl.clientHeight >= viewEl.scrollHeight - 1 && dy < 0;

      if (atTop || atBottom) {
        osActive = true;
        const dir = atTop ? 1 : -1;
        const damped = Math.round(Math.pow(Math.abs(dy), 0.65) * 0.5) * dir;
        const clamped = Math.max(-42, Math.min(42, damped));
        wrapper.style.transform = `translate3d(0, ${clamped}px, 0)`;
      } else if (osActive) {
        osActive = false;
        wrapper.classList.remove('os-bouncing');
        wrapper.style.transform = '';
      }
    }, { passive: true });

    const springBack = () => {
      osActive = false;
      wrapper.classList.remove('os-bouncing');
      wrapper.style.transform = '';
    };
    viewEl.addEventListener('touchend', springBack, { passive: true });
    viewEl.addEventListener('touchcancel', springBack, { passive: true });
  });

  // Theme Dropdown Open/Exit Animation
  function closeAllMenus() {
    document.querySelectorAll('.m3-select').forEach((el) => {
      el.classList.remove('open');
      const menu = el.querySelector('.m3-menu');
      const btn = el.querySelector('.m3-select-btn');
      btn?.setAttribute('aria-expanded', 'false');
      if (menu && !menu.classList.contains('hidden') && !menu.classList.contains('closing')) {
        menu.classList.add('closing');
        clearTimeout(menu.__ct);
        menu.__ct = setTimeout(() => {
          menu.classList.remove('closing');
          menu.classList.add('hidden');
        }, 155);
      }
    });
  }

  const themeWrap = $('themeDropdown');
  if (themeWrap) {
    const btn = themeWrap.querySelector('.m3-select-btn');
    const menu = themeWrap.querySelector('.m3-menu');
    btn.addEventListener('click', (e) => {
      e.stopPropagation();
      const wasOpen = themeWrap.classList.contains('open');
      closeAllMenus();
      if (!wasOpen) {
        clearTimeout(menu.__ct);
        menu.classList.remove('closing', 'hidden');
        themeWrap.classList.add('open');
        btn.setAttribute('aria-expanded', 'true');
      }
    });
    themeWrap.querySelectorAll('.m3-menu-item').forEach((item) => {
      item.addEventListener('click', (e) => {
        e.stopPropagation();
        closeAllMenus();
        Motion.melt(() => applyTheme(item.dataset.value));
      });
    });
    document.addEventListener('click', closeAllMenus);
  }

  function clampBalance(v) {
    return Math.max(-10, Math.min(10, Math.round(Number(v) * 10) / 10));
  }

  function syncUI() {
    Motion.slide($('balanceSlider'), state.balanceDb);
    Motion.slide($('boostSlider'), state.boostDb);
    $('limiterToggle').checked = Boolean(state.limiter);

    if (Math.abs(state.balanceDb) < 0.05) {
      Motion.roll($('balanceLabel'), '0.0 dB · Center');
    } else if (state.balanceDb < 0) {
      Motion.roll($('balanceLabel'), `${state.balanceDb.toFixed(1)} dB · Left`);
    } else {
      Motion.roll($('balanceLabel'), `+${state.balanceDb.toFixed(1)} dB · Right`);
    }

    Motion.roll($('boostDbVal'), `+${state.boostDb} dB`);

    const power = $('headerPowerBtn');
    if (power.classList.contains('active') !== state.enabled) Motion.bump(power.querySelector('svg'), state.enabled ? -40 : 40, 0.2);
    power.classList.toggle('active', state.enabled);
    $('pagesTrack').classList.toggle('power-blurred', !state.enabled);
    $('powerOverlay').classList.toggle('hidden', state.enabled);

    document.querySelectorAll('#presetChips .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.preset === state.preset);
    });

    const banner = $('deviceBanner');
    const balWrap = $('balanceControlsWrap');
    const gainWrap = $('gainControlsWrap');

    if (state.isHeadphone) {
      banner.classList.add('connected');
      balWrap.classList.remove('bypassed');
      gainWrap.classList.remove('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = state.deviceName;
      $('deviceSub').textContent = 'Saved profile for this headphone only';
    } else {
      banner.classList.remove('connected');
      balWrap.classList.add('bypassed');
      gainWrap.classList.add('bypassed');
      $('deviceIcon').textContent = '🎧';
      $('deviceName').textContent = 'No Headphones Connected';
      $('deviceSub').textContent = 'Connect wired, USB, or Bluetooth headphones to adjust';
    }

    if (activeTab === 'settings') renderProfilesList();
  }

  window.onAudioDeviceChanged = () => {
    if (!window.SoundBridge?.getActiveDeviceAndProfile) {
      syncUI();
      return;
    }
    try {
      const data = JSON.parse(window.SoundBridge.getActiveDeviceAndProfile());
      state.deviceKey = data.deviceKey || 'speaker';
      state.deviceName = data.deviceName || 'No Headphones Connected';
      state.isHeadphone = Boolean(data.isHeadphone);
      const p = data.profile || {};
      // Power shows ON only when the engine is actually running (matches the Quick Settings tile).
      state.enabled = (p.enabled !== undefined ? Boolean(p.enabled) : true) && data.engineOn !== false;
      state.balanceDb = clampBalance(p.balanceDb || 0);
      state.boostDb = Number(p.boostDb || 0);
      state.limiter = p.limiter !== undefined ? Boolean(p.limiter) : true;
      state.preset = p.preset !== undefined ? String(p.preset) : 'balanced';
      syncUI();
    } catch {}
  };

  function pushToNative() {
    syncUI();
    if (!state.isHeadphone || !window.SoundBridge?.applyDeviceSettings) return;
    window.SoundBridge.applyDeviceSettings(
      state.deviceKey,
      state.deviceName,
      Boolean(state.enabled),
      Number(state.balanceDb),
      Number(state.boostDb),
      Boolean(state.limiter),
      String(state.preset || '')
    );
  }

  // Thumb-Grab-Only guard for ALL sliders (prevents accidental track taps while scrolling)
  function bindThumbOnlySlider(slider) {
    const host = slider.closest('.slider-group') || slider.parentElement;
    if (!host) return;
    let grabbed = false;

    const getThumbX = () => {
      const rect = slider.getBoundingClientRect();
      const min = Number(slider.min || 0);
      const max = Number(slider.max || 100);
      const val = Number(slider.value || 0);
      const ratio = Math.max(0, Math.min(1, (val - min) / (max - min || 1)));
      return { rect, min, max, thumbX: rect.left + 12 + ratio * Math.max(1, rect.width - 24) };
    };

    const isOnThumb = (clientX, clientY) => {
      const { rect, thumbX } = getThumbX();
      return Math.abs(clientX - thumbX) <= 26 && clientY >= rect.top - 14 && clientY <= rect.bottom + 14;
    };

    const setFromX = (clientX) => {
      const { rect, min, max } = getThumbX();
      const step = Number(slider.step || 1);
      const ratio = Math.max(0, Math.min(1, (clientX - (rect.left + 12)) / Math.max(1, rect.width - 24)));
      const raw = min + ratio * (max - min);
      const snapped = Math.round((raw - min) / step) * step + min;
      const decimals = (String(step).split('.')[1] || '').length;
      const next = Math.max(min, Math.min(max, Number(snapped.toFixed(decimals))));
      if (String(next) !== String(slider.value)) {
        slider.value = next;
        slider.dispatchEvent(new Event('input', { bubbles: true }));
      }
    };

    host.addEventListener('touchstart', (e) => {
      if (e.touches.length !== 1) return;
      const t = e.touches[0];
      if (!isOnThumb(t.clientX, t.clientY)) return;
      Motion.slideStop(slider);
      grabbed = true;
      slider.classList.add('is-grabbed');
      if (e.cancelable) e.preventDefault();
    }, { passive: false });

    host.addEventListener('touchmove', (e) => {
      if (!grabbed || !e.touches.length) return;
      if (e.cancelable) e.preventDefault();
      setFromX(e.touches[0].clientX);
    }, { passive: false });

    const releaseTouch = () => {
      if (!grabbed) return;
      grabbed = false;
      slider.classList.remove('is-grabbed');
    };
    host.addEventListener('touchend', releaseTouch, { passive: true });
    host.addEventListener('touchcancel', releaseTouch, { passive: true });

    host.addEventListener('pointerdown', (e) => {
      if (e.pointerType === 'touch') return;
      if (!isOnThumb(e.clientX, e.clientY)) return;
      Motion.slideStop(slider);
      grabbed = true;
      slider.classList.add('is-grabbed');
      host.setPointerCapture?.(e.pointerId);
      e.preventDefault();
    });
    host.addEventListener('pointermove', (e) => {
      if (!grabbed || e.pointerType === 'touch') return;
      setFromX(e.clientX);
    });
    host.addEventListener('pointerup', releaseTouch);
    host.addEventListener('pointercancel', releaseTouch);
  }
  document.querySelectorAll('.m3-slider').forEach(bindThumbOnlySlider);

  let lastBalHaptic = 0;
  $('balanceSlider').addEventListener('input', (e) => {
    state.preset = '';
    const next = clampBalance(e.target.value);
    if (next !== state.balanceDb) {
      if (next === 0 && lastBalHaptic !== 0) haptic('confirm', 'slider');
      else haptic('tick', 'slider');
      lastBalHaptic = next;
    }
    state.balanceDb = next;
    pushToNative();
  });

  $('balMinusBtn').addEventListener('click', () => {
    state.preset = '';
    state.balanceDb = clampBalance(state.balanceDb - 0.1);
    haptic(state.balanceDb === 0 ? 'confirm' : 'tick', 'slider');
    pushToNative();
  });

  $('balPlusBtn').addEventListener('click', () => {
    state.preset = '';
    state.balanceDb = clampBalance(state.balanceDb + 0.1);
    haptic(state.balanceDb === 0 ? 'confirm' : 'tick', 'slider');
    pushToNative();
  });

  $('centerBtn').addEventListener('click', () => {
    state.balanceDb = 0;
    state.preset = 'balanced';
    haptic('confirm', 'slider');
    pushToNative();
  });

  $('boostSlider').addEventListener('input', (e) => {
    state.preset = '';
    const next = Number(e.target.value);
    if (next !== state.boostDb) haptic('tick', 'slider');
    state.boostDb = next;
    pushToNative();
  });

  $('limiterToggle').addEventListener('change', (e) => {
    state.limiter = e.target.checked;
    haptic(e.target.checked ? 'toggle_on' : 'toggle_off', 'nav');
    pushToNative();
  });
  $('autoApplyToggle').addEventListener('change', (e) => {
    haptic(e.target.checked ? 'toggle_on' : 'toggle_off', 'nav');
    window.SoundBridge?.setAutoApply?.(e.target.checked);
  });
  $('amoledToggle')?.addEventListener('change', (e) => {
    state.amoled = e.target.checked;
    localStorage.setItem(AMOLED_KEY, String(state.amoled));
    haptic(state.amoled ? 'toggle_on' : 'toggle_off', 'nav');
    Motion.melt(() => applyTheme(state.theme));
  });

  $('sliderHapticsToggle')?.addEventListener('change', (e) => {
    sliderHapticsEnabled = e.target.checked;
    localStorage.setItem(SLIDER_HAPTICS_KEY, String(sliderHapticsEnabled));
    if (sliderHapticsEnabled) haptic('toggle_on', 'slider');
  });
  $('navHapticsToggle')?.addEventListener('change', (e) => {
    navHapticsEnabled = e.target.checked;
    localStorage.setItem(NAV_HAPTICS_KEY, String(navHapticsEnabled));
    if (navHapticsEnabled) haptic('toggle_on', 'nav');
  });

  $('headerPowerBtn').addEventListener('click', () => {
    state.enabled = !state.enabled;
    haptic(state.enabled ? 'toggle_on' : 'toggle_off', 'nav');
    pushToNative();
  });
  $('centerPowerBtn').addEventListener('click', () => {
    state.enabled = true;
    haptic('confirm', 'nav');
    pushToNative();
  });

  document.querySelectorAll('#presetChips .chip').forEach((chip) => {
    chip.addEventListener('click', () => {
      const p = chip.dataset.preset;
      state.preset = p;
      state.enabled = true;
      if (p === 'balanced') { state.balanceDb = 0; state.boostDb = 0; }
      else if (p === 'right-2') { state.balanceDb = 2.0; state.boostDb = 0; }
      else if (p === 'right-4') { state.balanceDb = 4.0; state.boostDb = 0; }
      else if (p === 'loud') { state.boostDb = 10; }
      pushToNative();
    });
  });

  let lastVolStep = -1;
  let lastSliderVolTs = 0;
  $('mediaVolSlider').addEventListener('input', (e) => {
    const pct = Number(e.target.value);
    lastSliderVolTs = Date.now();
    const step = Math.round(pct / 5);
    if (step !== lastVolStep) { haptic('tick', 'slider'); lastVolStep = step; }
    Motion.roll($('mediaVolVal'), `${pct}%`);
    window.SoundBridge?.setMediaVolumePercent(pct);
  });
  window.onMediaVolumeChanged = (pct) => {
    if (Date.now() - lastSliderVolTs < 250) return;
    const clamped = Math.max(0, Math.min(100, Math.round(Number(pct))));
    Motion.slide($('mediaVolSlider'), clamped);
    Motion.roll($('mediaVolVal'), `${clamped}%`);
  };

  let shownProfiles = '';
  function renderProfilesList() {
    const el = $('profilesList');
    if (!el) return;
    let list = [];
    try { list = JSON.parse(window.SoundBridge?.getAllProfiles?.() || '[]'); } catch {}
    const settle = Motion.list(el, '.profile-item:not(.motion-ghost)', 'key');
    if (!list.length) {
      el.innerHTML = '<p class="calib-desc">No saved headphones yet. Connect wired, USB, or Bluetooth headphones and adjust your balance to save its profile automatically.</p>';
      shownProfiles = '';
      settle();
      return;
    }
    const rows = list.map((p) => {
      const activeTag = p.deviceKey === state.deviceKey ? ' · Connected' : '';
      const rawBal = Number(p.balanceDb || 0);
      const bal = Math.abs(rawBal) < 0.05
        ? '0.0'
        : `${rawBal > 0 ? '+' : '−'}${Math.abs(rawBal).toFixed(1)}`;
      const b = Math.round(Number(p.boostDb || 0));
      return `
        <div class="profile-item" data-key="${String(p.deviceKey || '').replace(/"/g, '&quot;')}">
          <div class="profile-item-info">
            <div class="profile-item-name">🎧 ${p.deviceName || p.deviceKey}${activeTag}</div>
            <div class="profile-item-meta">Bal ${bal} dB · Boost +${b} dB</div>
          </div>
          <div class="profile-item-actions">
            <button type="button" class="icon-btn-sm" data-del="${String(p.deviceKey || '').replace(/"/g, '&quot;')}" data-name="${String(p.deviceName || p.deviceKey || 'this headphone').replace(/"/g, '&quot;')}" title="Delete">✕</button>
          </div>
        </div>
      `;
    }).join('');
    if (rows === shownProfiles) return;
    shownProfiles = rows;
    el.innerHTML = rows;
    settle();

    el.querySelectorAll('[data-del]').forEach((btn) => {
      btn.addEventListener('click', () => {
        pendingDeleteKey = btn.dataset.del;
        const name = btn.dataset.name || 'this headphone';
        if ($('deleteProfileMsg')) {
          $('deleteProfileMsg').textContent = `Deleting "${name}" will reset its channel balance and volume boost back to default next time you connect.`;
        }
        $('deleteProfileBackdrop')?.classList.remove('hidden');
      });
    });
  }

  let pendingDeleteKey = null;
  const closeDeleteModal = () => {
    pendingDeleteKey = null;
    $('deleteProfileBackdrop')?.classList.add('hidden');
  };
  $('closeDeleteProfileBtn')?.addEventListener('click', closeDeleteModal);
  $('cancelDeleteProfileBtn')?.addEventListener('click', closeDeleteModal);
  $('deleteProfileBackdrop')?.addEventListener('click', (e) => {
    if (e.target === $('deleteProfileBackdrop')) closeDeleteModal();
  });
  $('confirmDeleteProfileBtn')?.addEventListener('click', () => {
    if (pendingDeleteKey) {
      window.SoundBridge?.deleteProfile?.(pendingDeleteKey);
      renderProfilesList();
      window.onAudioDeviceChanged();
    }
    closeDeleteModal();
  });

  document.addEventListener('pointerdown', (e) => {
    const btn = e.target.closest('.btn, .chip, .nav-item, .header-power-btn, .center-power-btn, .icon-btn-sm, .m3-select-btn, .m3-menu-item');
    if (!btn) return;
    if (btn.classList.contains('chip') || btn.classList.contains('m3-select-btn') || btn.classList.contains('m3-menu-item') || btn.classList.contains('icon-btn-sm')) {
      haptic('tap', 'nav');
    }
    btn.classList.add('is-pressed');
    clearTimeout(btn.__pt);
    btn.__pt = setTimeout(() => btn.classList.remove('is-pressed'), 140);
  }, { passive: true });

  if ($('sliderHapticsToggle')) $('sliderHapticsToggle').checked = sliderHapticsEnabled;
  if ($('navHapticsToggle')) $('navHapticsToggle').checked = navHapticsEnabled;

  if (window.SoundBridge?.isSystemDark) {
    systemDark = Boolean(window.SoundBridge.isSystemDark());
  }
  applyTheme(state.theme);
  requestAnimationFrame(() => updateEdgeBlur($(`view-${activeTab}`)));
  window.addEventListener('resize', () => updateEdgeBlur($(`view-${activeTab}`)));
  if (window.SoundBridge?.getAutoApply) {
    $('autoApplyToggle').checked = Boolean(window.SoundBridge.getAutoApply());
  }
  if (window.SoundBridge?.getMediaVolumePercent) {
    const v = window.SoundBridge.getMediaVolumePercent();
    $('mediaVolSlider').value = v;
    Motion.roll($('mediaVolVal'), `${v}%`);
  }
  window.onAudioDeviceChanged();
  renderProfilesList();
  Motion.exits('.sheet-backdrop, .power-overlay', 240);
  Motion.arrive($('view-menu').firstElementChild);

  // OTA In-App Updater
  let pendingUpdateUrl = null;
  const updateSheet = $('updateSheetBackdrop');

  window.__onUpdateProgress = (pct) => {
    $('updateProgressWrap')?.classList.remove('hidden');
    if ($('updateProgressBar')) $('updateProgressBar').style.width = `${pct}%`;
    if ($('installUpdateBtn')) $('installUpdateBtn').textContent = `Downloading ${pct}%`;
  };
  window.__onUpdateReady = () => {
    if ($('installUpdateBtn')) { $('installUpdateBtn').disabled = false; $('installUpdateBtn').textContent = 'Install'; }
  };
  window.__onUpdateError = () => {
    if ($('installUpdateBtn')) { $('installUpdateBtn').disabled = false; $('installUpdateBtn').textContent = 'Retry'; }
    if ($('updateStatusText')) {
      $('updateStatusText').textContent = 'Download failed. Check internet.';
      $('updateStatusText').classList.remove('hidden');
    }
  };

  async function checkForUpdate(manual = false) {
    const statusEl = $('updateStatusText');
    if (manual && statusEl) {
      statusEl.textContent = 'Checking for updates…';
      statusEl.classList.remove('hidden');
    }
    try {
      const res = await fetch(`${UPDATE_URL}?t=${Date.now()}`, { cache: 'no-store' });
      if (!res.ok) throw new Error('HTTP ' + res.status);
      const data = await res.json();
      const currentCode = window.SoundBridge?.getAppVersionCode
        ? Number(window.SoundBridge.getAppVersionCode())
        : APP_VERSION_CODE;
      if (Number(data.versionCode) > currentCode) {
        pendingUpdateUrl = data.apkUrl?.startsWith('http')
          ? data.apkUrl
          : `https://soundpulse-updates.vercel.app${data.apkUrl || '/SoundPulse.apk'}`;
        if ($('updateVersionPill')) $('updateVersionPill').textContent = `v${data.versionName || 'New'}`;
        if ($('updateNotesText')) $('updateNotesText').textContent = data.notes || 'New update available.';
        $('updateProgressWrap')?.classList.add('hidden');
        if ($('installUpdateBtn')) { $('installUpdateBtn').disabled = false; $('installUpdateBtn').textContent = 'Update Now'; }
        updateSheet?.classList.remove('hidden');
        if (statusEl) {
          statusEl.textContent = `Update available: v${data.versionName}`;
          statusEl.classList.remove('hidden');
        }
      } else if (statusEl) {
        if (manual) {
          statusEl.textContent = 'You are on the latest version';
          statusEl.classList.remove('hidden');
        } else {
          statusEl.textContent = '';
          statusEl.classList.add('hidden');
        }
      }
    } catch {
      if (statusEl) {
        if (manual) {
          statusEl.textContent = 'Could not reach update server';
          statusEl.classList.remove('hidden');
        } else {
          statusEl.textContent = '';
          statusEl.classList.add('hidden');
        }
      }
    }
  }

  $('checkUpdateBtn')?.addEventListener('click', () => {
    $('checkUpdateBtn').classList.add('is-busy');
    checkForUpdate(true).finally(() => $('checkUpdateBtn').classList.remove('is-busy'));
  });
  $('closeUpdateSheetBtn')?.addEventListener('click', () => updateSheet?.classList.add('hidden'));
  $('laterUpdateBtn')?.addEventListener('click', () => updateSheet?.classList.add('hidden'));
  updateSheet?.addEventListener('click', (e) => { if (e.target === updateSheet) updateSheet.classList.add('hidden'); });
  $('installUpdateBtn')?.addEventListener('click', () => {
    if (!pendingUpdateUrl) return;
    if (window.SoundBridge?.downloadAndInstallUpdate) {
      $('installUpdateBtn').disabled = true;
      $('installUpdateBtn').textContent = 'Starting…';
      window.SoundBridge.downloadAndInstallUpdate(pendingUpdateUrl);
    } else {
      window.open(pendingUpdateUrl, '_blank');
    }
  });

  if ($('appVersionLabel')) $('appVersionLabel').textContent = `SoundPulse v${APP_VERSION_NAME}`;
  setTimeout(() => checkForUpdate(false), 2500);
})();
