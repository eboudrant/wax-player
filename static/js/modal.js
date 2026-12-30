// ─────────────────────────────────────────────────────────────────
//  CUSTOM MODAL SYSTEM (copied from More'Wax static/js/modal.js)
// ─────────────────────────────────────────────────────────────────
const AppModal = (() => {
  const _instances = {};   // id -> { el, backdrop, options, visible, closing }
  const _stack = [];       // open modals, last on top (the queue can open over an album)
  let _scrollY = 0;
  let _locked = false;     // the page behind does not scroll

  function _getOrCreate(id) {
    if (_instances[id]) return _instances[id];
    const el = document.getElementById(id);
    if (!el) return null;
    const inst = { el, backdrop: null, visible: false, options: {}, opener: null };
    _instances[id] = inst;
    el.setAttribute('role', 'dialog');
    el.setAttribute('aria-modal', 'true');
    el.tabIndex = -1;  // the focus can be on the dialog itself: no button looks chosen, no keyboard comes up on a phone
    const title = el.querySelector('h2, h3');  // its text may change while it is open: the name follows
    if (title) {
      title.id ||= `${id}-title`;
      el.setAttribute('aria-labelledby', title.id);
    }
    return inst;
  }

  // ── the keyboard: into the dialog, kept there, and back where it was ──

  const FOCUSABLE = 'a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), textarea:not(:disabled), summary, [tabindex]';
  const _shown = el => el.getClientRects().length > 0 && getComputedStyle(el).visibility !== 'hidden';
  const _stops = el => [...el.querySelectorAll(FOCUSABLE)].filter(x => x.tabIndex >= 0 && _shown(x));

  /** Tab goes round in the dialog on top, also when what had the focus was drawn again meanwhile. */
  function _keepTab(e) {
    if (e.key !== 'Tab' || e.defaultPrevented || !_stack.length) return;
    const el = _instances[top()].el;
    const stops = _stops(el);
    const at = document.activeElement;
    const edge = e.shiftKey ? stops[0] : stops[stops.length - 1];
    if (stops.length && el.contains(at) && at !== edge && !(at === el && e.shiftKey)) return;  // the browser finds the next one
    e.preventDefault();
    (stops.length ? stops[e.shiftKey ? stops.length - 1 : 0] : el).focus();
  }
  document.addEventListener('keydown', _keepTab);

  /** Closing: back to what opened it, unless the focus is wanted elsewhere already. */
  function _giveBack(inst) {
    const at = document.activeElement;
    if (at && at !== document.body && !inst.el.contains(at)) return;
    let to = inst.opener;
    if (to && !to.isConnected) to = to.id ? document.getElementById(to.id) : null;  // drawn again meanwhile
    if (!to || !_shown(to)) to = _stack.length ? _instances[top()].el : null;
    if (to) to.focus({ preventScroll: true });
    else at?.blur?.();
  }

  function show(id, options = {}) {
    const inst = _getOrCreate(id);
    if (!inst || inst.visible) return;
    inst.closing?.();  // opened again while it closes: that end comes now, not over the new one
    inst.options = { staticBackdrop: false, answer: false, ...options };  // answer: a question that needs one, Escape does not close it
    inst.visible = true;

    // Create backdrop
    const bd = document.createElement('div');
    bd.className = 'app-modal-backdrop';
    if (!inst.options.staticBackdrop) {
      bd.addEventListener('click', () => hide(id));
    }
    document.body.appendChild(bd);
    inst.backdrop = bd;

    // Lock body scroll (once: a second modal over the first must not lose the page position)
    if (!_locked) {
      _locked = true;
      _scrollY = window.scrollY;
      document.body.style.overflow = 'hidden';
      document.body.style.position = 'fixed';
      document.body.style.top = `-${_scrollY}px`;
      document.body.style.width = '100%';
    }
    _stack.push(id);

    // Show modal
    const at = document.activeElement;
    inst.opener = at === document.body ? null : at;
    inst.el.classList.add('app-modal-visible');
    if (!inst.el.contains(at)) inst.el.focus({ preventScroll: true });  // who opens it may choose a field after this
    requestAnimationFrame(() => {
      bd.classList.add('active');
      inst.el.classList.add('active');
    });

    // Escape key
    inst._escHandler = (e) => {
      if (e.key === 'Escape' && !inst.options.answer && _stack[_stack.length - 1] === id) hide(id);  // only the top modal closes
    };
    document.addEventListener('keydown', inst._escHandler);

    // Click on scrim (modal overlay outside the dialog) to close
    inst._scrimHandler = (e) => {
      if (!inst.options.staticBackdrop && e.target === inst.el) {
        hide(id);
      }
    };
    inst.el.addEventListener('click', inst._scrimHandler);

    // data-dismiss="modal" click delegation
    inst._dismissHandler = (e) => {
      const btn = e.target.closest('[data-dismiss="modal"]');
      if (btn) hide(id);
    };
    inst.el.addEventListener('click', inst._dismissHandler);
  }

  function hide(id) {
    const inst = _instances[id];
    if (!inst || !inst.visible) return;
    inst.visible = false;
    _stack.splice(_stack.lastIndexOf(id), 1);
    _giveBack(inst);
    inst.el.dispatchEvent(new CustomEvent('modal:hide'));  // closed for whoever looks; 'modal:hidden' when it has gone

    // Animate out
    inst.el.classList.remove('active');
    if (inst.backdrop) inst.backdrop.classList.remove('active');

    // Cleanup after transition
    const end = () => {
      clearTimeout(timer);
      inst.closing = null;
      inst.el.classList.remove('app-modal-visible');
      if (inst.backdrop) {
        inst.backdrop.remove();
        inst.backdrop = null;
      }

      // Restore scroll when the last modal closes
      if (!_stack.length) {
        _locked = false;
        document.body.style.overflow = '';
        document.body.style.position = '';
        document.body.style.top = '';
        document.body.style.width = '';
        window.scrollTo(0, _scrollY);
        WaxDesign.lookAgain(['bottom']);  // the top was not under it
      }

      // Remove listeners
      if (inst._escHandler) {
        document.removeEventListener('keydown', inst._escHandler);
        inst._escHandler = null;
      }
      if (inst._scrimHandler) {
        inst.el.removeEventListener('click', inst._scrimHandler);
        inst._scrimHandler = null;
      }
      if (inst._dismissHandler) {
        inst.el.removeEventListener('click', inst._dismissHandler);
        inst._dismissHandler = null;
      }

      // Dispatch hidden event
      inst.el.dispatchEvent(new CustomEvent('modal:hidden'));
    };
    const timer = setTimeout(end, 250);
    inst.closing = end;
  }

  /** Close it and wait until it has gone: the page is at its place again then. At once when it was closed already. */
  function close(id) {
    const inst = _instances[id];
    if (!inst || !(inst.visible || inst.closing)) return Promise.resolve();
    return new Promise(resolve => {
      inst.el.addEventListener('modal:hidden', resolve, { once: true });
      hide(id);
    });
  }

  /** The page behind goes to another place: the dialogs over it go, now, and it is where it was scrolled to again. One that waits for an answer
   *  or must not end by a slip (staticBackdrop) stays, and what is under it. */
  function leave() {
    while (_stack.length && !_instances[top()].options.staticBackdrop) {
      const id = top();
      hide(id);
      _instances[id].closing?.();
    }
    for (const inst of Object.values(_instances)) if (!inst.visible) inst.closing?.();  // on its way out: it would scroll the next page
  }

  function getInstance(id) {
    const inst = _instances[id];
    if (!inst || !inst.visible) return null;
    return { hide: () => hide(id), el: inst.el, visible: inst.visible };
  }

  const top = () => _stack[_stack.length - 1] || null;

  return { show, hide, close, leave, getInstance, top };
})();

Acts.of('AppModal', AppModal, 'hide show');
