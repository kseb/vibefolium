import { definePreset } from '@primeuix/themes';
import Aura from '@primeuix/themes/aura';

export const portfolioTheme = definePreset(Aura, {
  semantic: {
    primary: { 50: '#edf6f1', 100: '#d7eade', 200: '#b2d5c1', 300: '#83b99b', 400: '#539975', 500: '#347e59', 600: '#276749', 700: '#20543d', 800: '#1d4433', 900: '#19392c', 950: '#0c2118' },
    focusRing: { width: '2px', style: 'solid', color: '{primary.500}', offset: '3px' },
    colorScheme: { light: { primary: { color: '{primary.700}', contrastColor: '#ffffff', hoverColor: '{primary.800}', activeColor: '{primary.900}' }, surface: { 0: '#ffffff', 50: '#f7f8fa', 100: '#f0f2f4', 200: '#e3e7eb', 300: '#ccd3da', 400: '#9aa6b2', 500: '#6b7785', 600: '#4e5c6b', 700: '#354352', 800: '#25313d', 900: '#18242e', 950: '#0d1720' } } },
  },
});
