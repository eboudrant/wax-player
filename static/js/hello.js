// ─────────────────────────────────────────────────────────────────
//  What this server can (GET /api/hello, `can`): asked once, by what shows something that not every server has. No answer: it can nothing of it.
// ─────────────────────────────────────────────────────────────────

const Hello = (() => {
  let asked = null;

  async function can(word) {
    const mine = asked ||= apiGet('/api/hello').then(h => new Set(h.can || []));
    try {
      return (await mine).has(word);
    } catch (e) {
      if (asked === mine) asked = null;  // the next one asks again
      return false;
    }
  }

  return { can, forget: () => { asked = null; } };
})();
