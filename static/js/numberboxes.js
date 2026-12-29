// ─────────────────────────────────────────────────────────────────
//  NUMBER BOXES: a box for each digit of something secret and short, the admin PIN. One field lies over them: the keyboard, the browser and a
//  screen reader know only that one. What it holds is dots; the digits are here, in no attribute and in no field a browser could keep.
//  The last digit typed is told once (`full`); two or more at once (a program that fills fields) only fill the boxes, and a button sends them.
// ─────────────────────────────────────────────────────────────────
const NumberBoxes = (() => {
  const SEEN = 1000;  // ms: how long the digit just typed can be read
  const DOT = '•';

  /** What the field shows now, against the digits there were: [the digits now, whether the last one was typed by itself]. Dots are digits known already. */
  function read(value, before, count) {
    const known = [...value].filter(c => c === DOT).length;
    const more = value.replace(/[^0-9]/g, '');
    const now = (before.slice(0, known) + more).slice(0, count);
    return [now, more.length === 1 && now.length === before.length + 1];
  }

  /**
   * Draws the boxes in `at`. `name` for a screen reader; `full(byItself)` when the last box is filled; `changed()` with every change.
   * Returns { value, clear, wrong, take, focus }.
   */
  function make(at, { count = 4, name, full, changed = () => {} }) {
    let digits = '', shown = false, taking = true, timer = 0;
    let base = null;  // some keyboards write a text of their own first (composition) and send all of it with each key: the digits before it
    at.innerHTML = `<div class="number-boxes">
      <input id="pin-field" class="number-boxes-field" type="text" inputmode="numeric" autocomplete="off" autocorrect="off" spellcheck="false" aria-label="${esc(name)}"
             aria-describedby="number-boxes-typed" data-1p-ignore data-lpignore="true" data-bwignore>
      ${'<span class="number-box" aria-hidden="true"></span>'.repeat(count)}
    </div><p id="number-boxes-typed" class="sr-only" aria-live="polite"></p>`;
    const field = at.querySelector('input'), boxes = [...at.querySelectorAll('.number-box')], says = at.querySelector('p'), all = at.firstElementChild;

    function draw() {
      if (base === null) field.value = DOT.repeat(digits.length);
      boxes.forEach((b, i) => {
        b.textContent = i >= digits.length ? '' : shown && i === digits.length - 1 ? digits[i] : DOT;
        b.classList.toggle('is-dot', b.textContent === DOT);
        b.classList.toggle('is-next', i === digits.length);
      });
      all.classList.toggle('is-full', digits.length === count);
      says.textContent = `${digits.length} of ${count} typed`;
    }

    function put(now, byItself = false) {
      digits = now;
      clearTimeout(timer);
      shown = byItself && now.length < count;  // the last one is not shown: it goes at once
      if (shown) timer = setTimeout(() => { shown = false; draw(); }, SEEN);
      draw();
    }

    /** The field is ours again: the text that a keyboard was still writing goes, and it begins a new one. */
    function own() {
      base = null;
      draw();
    }

    field.addEventListener('input', () => {
      if (!taking) return own();
      let [now, byItself] = read(field.value, base ?? digits, count);
      if (base !== null) byItself = now.length === digits.length + 1 && now.startsWith(digits);
      if (now === digits) return draw();
      all.classList.remove('is-wrong');
      put(now, byItself);
      changed();
      if (digits.length === count) full(byItself);
    });
    field.addEventListener('compositionstart', () => { base = digits; });
    field.addEventListener('compositionend', own);
    field.addEventListener('keydown', e => { if (e.repeat && /^[0-9]$/.test(e.key)) e.preventDefault(); });  // a key held down would send one PIN after the other
    for (const e of ['paste', 'drop']) field.addEventListener(e, x => x.preventDefault());
    draw();
    return {
      value: () => digits,
      clear: () => { base = null; put(''); },
      wrong: is => all.classList.toggle('is-wrong', is),
      /** Active, but nothing goes in: something is on its way, or there is a wait. */
      take: is => { taking = is; own(); },
      focus: () => field.focus(),
    };
  }

  return { make, read };
})();

if (typeof module !== 'undefined') module.exports = NumberBoxes;
