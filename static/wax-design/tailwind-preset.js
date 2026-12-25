// wax-design: Tailwind preset (Tailwind's script in the page, no build step). Every colour, font, text size and radius name reads a token from tokens.css,
// so a theme (a [data-theme] rule that sets the roles) changes every class at once, with no recompile.
// Use: <script src=".../vendor/tailwind-<version>.js"></script> <script src=".../tailwind-preset.js"></script>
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
        // the type scale (tokens.css): the same sizes and line heights as Tailwind's, times the text size; 2xs to 4xs: the small ones
        fontSize: {
          '4xs':  'var(--wx-text-4xs)',
          '3xs':  'var(--wx-text-3xs)',
          '2xs':  'var(--wx-text-2xs)',
          'xs':   ['var(--wx-text-xs)', { lineHeight: 'var(--wx-leading-xs)' }],
          'sm':   ['var(--wx-text-sm)', { lineHeight: 'var(--wx-leading-sm)' }],
          'base': ['var(--wx-text-base)', { lineHeight: 'var(--wx-leading-base)' }],
          'lg':   ['var(--wx-text-lg)', { lineHeight: 'var(--wx-leading-lg)' }],
          'xl':   ['var(--wx-text-xl)', { lineHeight: 'var(--wx-leading-xl)' }],
          '2xl':  ['var(--wx-text-2xl)', { lineHeight: 'var(--wx-leading-2xl)' }],
          '3xl':  ['var(--wx-text-3xl)', { lineHeight: 'var(--wx-leading-3xl)' }],
          '4xl':  ['var(--wx-text-4xl)', { lineHeight: 'var(--wx-leading-4xl)' }],
          '5xl':  ['var(--wx-text-5xl)', { lineHeight: '1' }],
          '6xl':  ['var(--wx-text-6xl)', { lineHeight: '1' }],
        },
        fontFamily: {
          'headline': ['var(--wx-font-headline)'],
          'body':     ['var(--wx-font-body)'],
          'label':    ['var(--wx-font-label)'],
          'mono':     ['var(--wx-font-mono)'],
        },
      },
    },
  };
})();
