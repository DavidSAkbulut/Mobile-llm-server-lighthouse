/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{ts,tsx}'],
  theme: {
    extend: {
      colors: {
        lh: {
          bg: '#050505',
          sidebar: '#0B0B0D',
          header: '#0E0E11',
          card: '#141416',
          elevated: '#1C1C1F',
          input: '#0A0A0C',
          border: '#222226',
          text: '#F8FAFC',
          muted: '#9CA3AF',
          accent: '#00D084',
          purple: '#8B5CF6',
        },
      },
      fontFamily: {
        sans: ['Inter', 'system-ui', '-apple-system', 'Segoe UI', 'Roboto', 'sans-serif'],
        mono: ['JetBrains Mono', 'ui-monospace', 'Consolas', 'monospace'],
      },
    },
  },
  plugins: [],
};
