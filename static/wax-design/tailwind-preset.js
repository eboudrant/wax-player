// wax-design: Tailwind preset (Tailwind Play CDN, no build step). Every colour, font and radius name reads a token from tokens.css,
// so a theme (a [data-theme] rule that sets the roles) changes every class at once, with no recompile.
// Use: <script src="https://cdn.tailwindcss.com"></script> <script src=".../tailwind-preset.js"></script>
//      <script>tailwind.config = { darkMode: 'class', presets: [window.waxTailwindPreset] };</script>
(function () {
  const role = (name) => `rgb(var(--wx-${name}) / <alpha-value>)`;
  window.waxTailwindPreset = {
    theme: {
      extend: {
        colors: {
          'bg':           role('bg'),
          'surface':      role('surface'),
          'surface-low':  role('surface-low'),
          'surface-high': role('surface-high'),
          'surface-top':  role('surface-top'),
          'scrim':        role('scrim'),
          'primary':      role('primary'),
          'primary-dim':  role('primary-dim'),
          'primary-ctr':  role('primary-ctr'),
          'on-primary':   role('on-primary'),
          'on-surface':   role('on-surface'),
          'on-surface-v': role('on-surface-v'),
          'outline':      role('outline'),
          'outline-v':    role('outline-v'),
          'danger':       role('danger'),
          'success':      role('success'),
          'warning':      role('warning'),
          // the names both apps already use for success and warning
          'green':        role('success'),
          'amber':        role('warning'),
        },
        borderRadius: {
          'sm':      'var(--wx-radius-sm)',
          'DEFAULT': 'var(--wx-radius)',
          'md':      'var(--wx-radius-md)',
          'lg':      'var(--wx-radius-lg)',
          'xl':      'var(--wx-radius-xl)',
          '2xl':     'var(--wx-radius-2xl)',
          '3xl':     'var(--wx-radius-3xl)',
          'full':    'var(--wx-radius-full)',
        },
        fontFamily: {
          'headline': ['var(--wx-font-headline)'],
          'body':     ['var(--wx-font-body)'],
          'label':    ['var(--wx-font-label)'],
        },
      },
    },
  };
})();
