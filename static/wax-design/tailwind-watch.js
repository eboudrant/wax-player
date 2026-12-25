// ─────────────────────────────────────────────────────────────────
//  Loaded just before Tailwind's script. That one reads every element of the page again each time a class changes anywhere, to find
//  classes it has no CSS for yet: with a wall of a thousand albums, 50 to 200 ms, in the first frames of every animation. Here it is only
//  told when a class it has not seen comes in. Its one observer goes through this; every other keeps the browser's own.
// ─────────────────────────────────────────────────────────────────
(() => {
  const Native = window.MutationObserver;
  const seen = new Set();
  let later = false;

  /** Any class of this element that has not been seen? All of them are noted. */
  function fresh(el) {
    let found = false;
    for (const c of el.classList) if (!seen.has(c)) { seen.add(c); found = found || !c.startsWith('bi-'); }  // bi-: an icon's name
    return found;
  }

  function matters(records) {
    let found = false;
    if (!later && window.waxLaterClasses) { later = true; window.waxLaterClasses.forEach(c => seen.add(c)); }  // the page's list: Tailwind has them (safelist)
    for (const r of records) {
      if (r.type === 'attributes') { found = fresh(r.target) || found; continue; }
      for (const n of r.addedNodes) {
        if (n.nodeType !== 1) continue;
        if (n.tagName === 'STYLE') found = true;  // it may be one of Tailwind's own
        found = fresh(n) || found;
        for (const el of n.querySelectorAll('[class]')) found = fresh(el) || found;
      }
    }
    return found;
  }

  window.MutationObserver = class extends Native {
    constructor(callback) {
      let tailwinds = false;
      super((records, me) => { if (!tailwinds || matters(records)) callback(records, me); });
      this.itIsTailwinds = () => { tailwinds = true; };
    }

    observe(target, options) {
      if (target === document.documentElement && options?.subtree && options.attributeFilter?.includes('class')) {
        this.itIsTailwinds();
        window.MutationObserver = Native;
      }
      super.observe(target, options);
    }
  };
})();
