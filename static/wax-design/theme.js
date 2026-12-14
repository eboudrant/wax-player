// wax-design: tokens for code that draws (canvas), and later the theme switch.
//   WaxDesign.token(el, 'wave-played')  the value of --wx-wave-played on an element, trimmed ("253 220 177")
//   WaxDesign.color('253 220 177', 0.5)  a colour a canvas takes: "rgba(253, 220, 177, 0.5)"
(function () {
  function token(el, name) {
    return getComputedStyle(el || document.documentElement).getPropertyValue(`--wx-${name}`).trim();
  }

  function color(channels, alpha = 1) {
    return `rgba(${String(channels).trim().split(/\s+/).join(', ')}, ${alpha})`;
  }

  window.WaxDesign = { token, color };
})();
