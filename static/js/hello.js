// ─────────────────────────────────────────────────────────────────
//  What this server can (GET /api/hello, `can`): asked once, by what shows something that not every server has.
// ─────────────────────────────────────────────────────────────────

const Hello = (() => {
  let asked = null;

  /** null: there was no answer, so nobody knows. */
  async function can(word) {
    const mine = asked ||= apiGet('/api/hello', 20000).then(h => new Set(h.can || []));
    try {
      return (await mine).has(word);
    } catch (e) {
      if (asked === mine) asked = null;  // the next one asks again
      return null;
    }
  }

  return { can, forget: () => { asked = null; } };
})();
