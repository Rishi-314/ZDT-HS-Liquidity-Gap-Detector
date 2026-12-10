/* ==========================================================================
   ZDT-HS Shared UI Shell & Utilities
   ========================================================================== */
(function (global) {
  'use strict';

  const NAV_ITEMS = [
    {
      id: 'monitor',
      label: 'Unified Monitor',
      href: '/',
      icon: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor"><rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><path d="M14 17.5h7M17.5 14v7"/></svg>'
    },
    {
      id: 'operations',
      label: 'Operations & NMT',
      href: '/dashboard.html',
      icon: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor"><path d="M3 12h4l3-7 4 14 3-7h4"/></svg>'
    },
    {
      id: 'assessment',
      label: 'Governance & Assessment',
      href: '/assessment.html',
      icon: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/><path d="m9 12 2 2 4-4"/></svg>'
    },
    {
      id: 'models',
      label: 'Model Management',
      href: '/models.html',
      icon: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor"><path d="M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z"/><path d="M3.27 6.96 12 12.01l8.73-5.05M12 22.08V12"/></svg>'
    },
    {
      id: 'audit',
      label: 'System History & Ledger',
      href: '/audit.html',
      icon: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><path d="M14 2v6h6M8 13h8M8 17h5"/></svg>'
    },
    {
      id: 'hardware',
      label: 'Hardware Monitoring',
      href: '/hardware.html',
      icon: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor"><rect x="6" y="6" width="12" height="12" rx="2"/><rect x="9" y="9" width="6" height="6"/><path d="M9 2v4M15 2v4M9 18v4M15 18v4M2 9h4M2 15h4M18 9h4M18 15h4"/></svg>'
    },
    {
      id: 'benchmark',
      label: 'Before vs After Benchmark',
      href: '/benchmark.html',
      icon: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor"><path d="M3 3v18h18"/><path d="M7 16V9M12 16V5M17 16v-4"/></svg>'
    }
  ];

  function esc(s) {
    if (s == null) return '';
    return String(s).replace(/[&<>"']/g, c => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
    }[c]));
  }

  function fmtTime(val) {
    if (val == null || val === '') return '—';
    const d = typeof val === 'number' ? new Date(val) : new Date(val);
    if (isNaN(d.getTime())) return String(val);
    return d.toLocaleTimeString([], { hour12: false });
  }

  function fmtDateTime(val) {
    if (val == null || val === '') return '—';
    const d = typeof val === 'number' ? new Date(val) : new Date(val);
    if (isNaN(d.getTime())) return String(val);
    return d.toLocaleString([], { hour12: false });
  }

  function initShell(opts) {
    const activePage = opts.activePage || 'monitor';
    const pageTitle = opts.title || 'ZDT-HS';
    const breadcrumb = opts.breadcrumb || pageTitle;

    if (localStorage.getItem('zdt_sidebar_collapsed') === '1') {
      document.body.classList.add('sidebar-collapsed');
    }

    const sidebarEl = document.getElementById('appSidebar');
    if (sidebarEl) {
      const navHtml = NAV_ITEMS.map(item => {
        const activeCls = item.id === activePage ? ' active' : '';
        return `
          <a href="${item.href}" class="nav-item${activeCls}" data-tooltip="${esc(item.label)}">
            ${item.icon}
            <span class="nav-label">${esc(item.label)}</span>
          </a>`;
      }).join('');

      sidebarEl.innerHTML = `
        <div class="sidebar-brand">
          <a href="/" class="brand-link">
            <div class="brand-mark">ZDT</div>
            <div class="brand-text">
              <span class="brand-name">ZDT-HS</span>
              <span class="brand-sub">Hot-Swap Platform</span>
            </div>
          </a>
          <button type="button" class="sidebar-collapse-btn" id="sidebarCollapseBtn" title="Toggle sidebar" aria-label="Toggle sidebar">
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M15 18l-6-6 6-6"/></svg>
          </button>
        </div>
        <nav class="sidebar-nav" aria-label="Primary Navigation">
          <div class="sidebar-section-label">Platform</div>
          ${navHtml}
        </nav>
        <div class="sidebar-footer">
          <span class="status-dot ok" style="flex-shrink:0;"></span>
          <div class="sidebar-footer-meta">ONNX 1.19.2 · Spring Boot 4.0.8</div>
        </div>
      `;

      const collapseBtn = document.getElementById('sidebarCollapseBtn');
      if (collapseBtn) {
        collapseBtn.addEventListener('click', () => {
          document.body.classList.toggle('sidebar-collapsed');
          const collapsed = document.body.classList.contains('sidebar-collapsed');
          localStorage.setItem('zdt_sidebar_collapsed', collapsed ? '1' : '0');
        });
      }
    }

    const topbarEl = document.getElementById('appTopbar');
    if (topbarEl) {
      topbarEl.innerHTML = `
        <div class="topbar-left">
          <button type="button" class="mobile-menu-btn" id="mobileMenuBtn" aria-label="Open menu">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 12h18M3 6h18M3 18h18"/></svg>
          </button>
          <div class="breadcrumb">
            <span class="breadcrumb-root">ZDT-HS</span>
            <span class="breadcrumb-sep">/</span>
            <span class="breadcrumb-current">${esc(breadcrumb)}</span>
          </div>
        </div>
        <div class="topbar-right">
          <span class="topbar-meta hide-mobile" id="topbarExtraMeta"></span>
          <span class="topbar-meta hide-mobile" id="topbarUpdated">updated —</span>
          <div class="status-pill" title="Backend connection status">
            <span id="connDot" class="status-dot"></span>
            <span id="connText">connecting…</span>
          </div>
          ${opts.onRefresh ? `
            <button type="button" class="icon-btn" id="topbarRefreshBtn" title="Refresh data">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M23 4v6h-6"/><path d="M1 20v-6h6"/><path d="M3.51 9a9 9 0 0 1 14.85-3.36L23 10M1 14l4.64 4.36A9 9 0 0 0 20.49 15"/></svg>
              <span>Refresh</span>
            </button>` : ''}
        </div>
      `;

      const mobileBtn = document.getElementById('mobileMenuBtn');
      if (mobileBtn) {
        mobileBtn.addEventListener('click', (e) => {
          e.stopPropagation();
          document.body.classList.toggle('mobile-sidebar-open');
        });
      }
      document.addEventListener('click', (e) => {
        if (document.body.classList.contains('mobile-sidebar-open') &&
            sidebarEl && !sidebarEl.contains(e.target)) {
          document.body.classList.remove('mobile-sidebar-open');
        }
      });

      const refreshBtn = document.getElementById('topbarRefreshBtn');
      if (refreshBtn && typeof opts.onRefresh === 'function') {
        refreshBtn.addEventListener('click', () => opts.onRefresh());
      }
    }

    // Ensure modal & toast containers exist
    if (!document.getElementById('zdtModalBackdrop')) {
      const modal = document.createElement('div');
      modal.id = 'zdtModalBackdrop';
      modal.className = 'modal-backdrop';
      modal.innerHTML = `
        <div class="modal-card" role="dialog" aria-modal="true" aria-labelledby="zdtModalTitle">
          <h3 class="modal-title" id="zdtModalTitle">Confirm Action</h3>
          <div class="modal-body" id="zdtModalBody"></div>
          <div class="modal-actions">
            <button type="button" id="zdtModalCancel">Cancel</button>
            <button type="button" id="zdtModalConfirm" class="btn-primary">Confirm</button>
          </div>
        </div>`;
      document.body.appendChild(modal);
    }

    if (!document.getElementById('zdtToastStack')) {
      const stack = document.createElement('div');
      stack.id = 'zdtToastStack';
      stack.className = 'toast-stack';
      document.body.appendChild(stack);
    }
  }

  function setConnection(status, label, extraMeta) {
    const dot = document.getElementById('connDot');
    const txt = document.getElementById('connText');
    const upd = document.getElementById('topbarUpdated');
    const ext = document.getElementById('topbarExtraMeta');
    if (dot) dot.className = 'status-dot ' + status;
    if (txt) txt.textContent = label;
    if (upd && status !== 'err') {
      upd.textContent = 'updated ' + new Date().toLocaleTimeString([], { hour12: false });
    }
    if (ext && extraMeta !== undefined) {
      ext.textContent = extraMeta;
    }
  }

  function toast(message, type) {
    const stack = document.getElementById('zdtToastStack');
    if (!stack) return;
    const el = document.createElement('div');
    el.className = 'toast ' + (type || 'info');
    el.textContent = message;
    stack.appendChild(el);
    setTimeout(() => {
      el.style.opacity = '0';
      el.style.transition = 'opacity 150ms ease';
      setTimeout(() => el.remove(), 160);
    }, 3400);
  }

  function confirm(opts) {
    return new Promise((resolve) => {
      const backdrop = document.getElementById('zdtModalBackdrop');
      const titleEl = document.getElementById('zdtModalTitle');
      const bodyEl = document.getElementById('zdtModalBody');
      const cancelBtn = document.getElementById('zdtModalCancel');
      const okBtn = document.getElementById('zdtModalConfirm');
      if (!backdrop) return resolve(window.confirm(opts.message || 'Confirm?'));

      titleEl.textContent = opts.title || 'Confirm Action';
      bodyEl.textContent = opts.message || 'Are you sure you want to proceed?';
      okBtn.textContent = opts.confirmText || 'Confirm';
      okBtn.className = opts.danger ? 'btn-danger' : 'btn-primary';
      backdrop.classList.add('open');

      const cleanup = (res) => {
        backdrop.classList.remove('open');
        cancelBtn.removeEventListener('click', onCancel);
        okBtn.removeEventListener('click', onOk);
        backdrop.removeEventListener('click', onBackdrop);
        resolve(res);
      };
      const onCancel = () => cleanup(false);
      const onOk = () => cleanup(true);
      const onBackdrop = (e) => { if (e.target === backdrop) cleanup(false); };

      cancelBtn.addEventListener('click', onCancel);
      okBtn.addEventListener('click', onOk);
      backdrop.addEventListener('click', onBackdrop);
    });
  }

  async function fetchJson(url, options) {
    const res = await fetch(url, options || {});
    const correlationId = res.headers.get('X-Request-Id') || res.headers.get('x-correlation-id') || null;
    if (!res.ok) {
      let errMsg = `HTTP ${res.status} ${res.statusText}`;
      try {
        const j = await res.json();
        if (j.message) errMsg = j.message;
        else if (j.error) errMsg = j.error;
      } catch (_) {}
      throw new Error(correlationId ? `${errMsg} (${correlationId})` : errMsg);
    }
    return res.json();
  }

  function chartOptions(extra) {
    const base = {
      responsive: true,
      maintainAspectRatio: false,
      animation: { duration: 140 },
      interaction: { intersect: false, mode: 'index' },
      plugins: {
        legend: {
          display: true,
          position: 'bottom',
          labels: {
            color: '#9CA3AF',
            font: { family: 'JetBrains Mono, monospace', size: 10 },
            boxWidth: 10,
            boxHeight: 2,
            padding: 10
          }
        },
        tooltip: {
          backgroundColor: '#161B26',
          titleColor: '#F3F4F6',
          bodyColor: '#D1D5DB',
          borderColor: 'rgba(255,255,255,0.14)',
          borderWidth: 1,
          cornerRadius: 6,
          padding: 9,
          titleFont: { family: 'JetBrains Mono, monospace', size: 11 },
          bodyFont: { family: 'JetBrains Mono, monospace', size: 11 }
        }
      },
      scales: {
        x: {
          grid: { color: 'rgba(255,255,255,0.04)', drawBorder: false },
          ticks: { color: '#6B7280', font: { family: 'JetBrains Mono, monospace', size: 10 }, maxRotation: 0, autoSkip: true, maxTicksLimit: 7 }
        },
        y: {
          grid: { color: 'rgba(255,255,255,0.06)', drawBorder: false },
          ticks: { color: '#6B7280', font: { family: 'JetBrains Mono, monospace', size: 10 } },
          beginAtZero: true
        }
      }
    };
    return Object.assign(base, extra || {});
  }

  const memCache = new Map();

  function cacheGet(key) {
    if (memCache.has(key)) return memCache.get(key);
    try {
      const raw = sessionStorage.getItem('zdt_cache_' + key);
      if (!raw) return null;
      const parsed = JSON.parse(raw);
      memCache.set(key, parsed);
      return parsed;
    } catch (_) {
      return null;
    }
  }

  function cacheSet(key, val) {
    memCache.set(key, val);
    try {
      sessionStorage.setItem('zdt_cache_' + key, JSON.stringify(val));
    } catch (_) {}
  }

  async function fetchCached(key, url, onData, options) {
    const cached = cacheGet(key);
    if (cached !== null && typeof onData === 'function') {
      try { onData(cached, true); } catch (_) {}
    }
    const fresh = await fetchJson(url, options);
    cacheSet(key, fresh);
    if (typeof onData === 'function') onData(fresh, false);
    return fresh;
  }

  function skeletonRows(cols, rows = 4) {
    let html = '';
    for (let r = 0; r < rows; r++) {
      html += '<tr>';
      for (let c = 0; c < cols; c++) {
        const w = c === 0 ? '70%' : (c === cols - 1 ? '45%' : '80%');
        html += `<td><span class="skeleton skeleton-line" style="width:${w};"></span></td>`;
      }
      html += '</tr>';
    }
    return html;
  }

  function connectSse(url, opts = {}) {
    let es = null;
    let pollTimer = null;
    let reconnectTimer = null;
    let closed = false;
    let backoff = 1000;

    const startFallbackPoll = () => {
      if (pollTimer || typeof opts.fallbackFn !== 'function') return;
      opts.fallbackFn();
      pollTimer = setInterval(() => {
        if (!document.hidden) opts.fallbackFn();
      }, opts.fallbackMs || 2000);
    };

    const stopFallbackPoll = () => {
      if (pollTimer) {
        clearInterval(pollTimer);
        pollTimer = null;
      }
    };

    const open = () => {
      if (closed || typeof EventSource === 'undefined') {
        startFallbackPoll();
        return;
      }
      try {
        es = new EventSource(url);
      } catch (_) {
        startFallbackPoll();
        return;
      }

      es.onopen = () => {
        backoff = 1000;
        stopFallbackPoll();
      };

      if (opts.events) {
        for (const [name, handler] of Object.entries(opts.events)) {
          es.addEventListener(name, (ev) => {
            try { handler(JSON.parse(ev.data), ev); } catch (_) {}
          });
        }
      }

      es.onmessage = (ev) => {
        if (typeof opts.onMessage === 'function') {
          try { opts.onMessage(JSON.parse(ev.data), ev); } catch (_) {}
        }
      };

      es.onerror = () => {
        if (es) { es.close(); es = null; }
        startFallbackPoll();
        if (!closed && !reconnectTimer) {
          const delay = backoff;
          backoff = Math.min(10000, backoff * 2);
          reconnectTimer = setTimeout(() => {
            reconnectTimer = null;
            open();
          }, delay);
        }
      };
    };

    open();
    return {
      close() {
        closed = true;
        stopFallbackPoll();
        if (reconnectTimer) clearTimeout(reconnectTimer);
        if (es) es.close();
      }
    };
  }

  global.ZDT = {
    esc,
    fmtTime,
    fmtDateTime,
    initShell,
    setConnection,
    toast,
    confirm,
    fetchJson,
    chartOptions,
    cacheGet,
    cacheSet,
    fetchCached,
    skeletonRows,
    connectSse
  };
})(window);
