/** FlyBook passenger interface */
export const colors = {
  // Primary — unified with global.css design tokens
  primary: '#007583',
  primaryDark: '#005E69',
  primaryLight: '#D6F0F0',
  primaryBg: '#EDF9F9',

  // Neutrals
  text: '#122D46',
  textSecondary: '#52697C',
  textTertiary: '#52697C',
  textPlaceholder: '#CBD5E1',
  bg: '#F4F7FA', // 与 global.css --color-bg 对齐的傍晚空色冷蓝
  bgCard: '#FFFFFF',
  bgSubtle: '#F8FAFC',
  border: '#E2E8F0',
  borderLight: '#F1F5F9',

  // Accent
  success: '#10B981',
  successBg: '#D1FAE5',
  warning: '#F59E0B',
  warningBg: '#FEF3C7',
  error: '#EF4444',
  errorBg: '#FEE2E2',
  purple: '#8B5CF6',
  purpleBg: '#EDE9FE',
  cyan: '#06B6D4',
  cyanBg: '#CFFAFE',
  orange: '#F97316',
  orangeBg: '#FFEDD5',
  pink: '#EC4899',
  pinkBg: '#FCE7F3',

  // Surfaces
  white: '#FFFFFF',
  overlay: 'rgba(15, 23, 42, 0.5)',
  glass: 'rgba(255, 255, 255, 0.75)',
  glassBorder: 'rgba(255, 255, 255, 0.25)',
  glassDark: 'rgba(15, 23, 42, 0.6)',
};

/** 管理端「飞行驾驶舱」图表色板 — 与全局航空靛蓝 + 琥珀信号一致，
 *  替代 recharts 默认的 #8884d8/#82ca9d 等与站点无关联的零散颜色。
 *  每个序列都对应一套「线/柱 + 浅色填充」的深浅对，深色模式自动配浅一档。 */
export const chartColors = {
  indigo: '#4F46E5',
  indigoFill: '#EEF2FF',
  sky: '#0284C7',
  skyFill: '#E0F2FE',
  cyan: '#0E7490',
  cyanFill: '#CFFAFE',
  amber: '#B45309',
  amberFill: '#FEF3C7',
  emerald: '#15803D',
  emeraldFill: '#DCFCE7',
  purple: '#6D28D9',
  purpleFill: '#F1EFFE',
  rose: '#BE123C',
  roseFill: '#FFE4E6',
  slate: '#334155',
  slateFill: '#E2E8F0',
};

/** 管理端「飞行驾驶舱」页头 — 傍晚天空到夜空的色彩纵深。
 *  从地平线的冷靛蓝一路加深到夜航深空，暗示航班爬升穿越暮色。 */
export const deckGradient =
  'linear-gradient(140deg, #312E81 0%, #4338CA 22%, #4F46E5 48%, #1E1B4B 88%, #0B1121 100%)';

/** 管理端统一的「仪表面板」表面色 — 与站点卡面一致，但更贴向航空雾蓝。 */
export const deckPanel = {
  surface: '#FFFFFF',
  surfaceSubtle: '#F8FAFC',
  border: '#E6EAF2',
  borderLight: '#EEF1F7',
  text: '#0F172A',
  textMuted: '#5B6B84',
  heading: '#16233B',
  shadow: '0 2px 10px rgba(24, 39, 75, 0.06), 0 1px 2px rgba(24, 39, 75, 0.04)',
  shadowHover: '0 16px 36px rgba(24, 39, 75, 0.10), 0 4px 12px rgba(24, 39, 75, 0.05)',
};

export const gradients = {
  primary: 'linear-gradient(135deg, #4F46E5 0%, #6366F1 50%, #818CF8 100%)',
  primaryDark: 'linear-gradient(135deg, #4338CA 0%, #4F46E5 100%)',
  deck: deckGradient,
  hero: 'linear-gradient(135deg, #0B1121 0%, #1E1B4B 30%, #312E81 60%, #4F46E5 100%)',
  card: 'linear-gradient(180deg, #FFFFFF 0%, #F8FAFC 100%)',
  cardHover: 'linear-gradient(180deg, #FAFBFC 0%, #F1F5F9 100%)',
  success: 'linear-gradient(135deg, #10B981 0%, #34D399 100%)',
  warning: 'linear-gradient(135deg, #F59E0B 0%, #FBBF24 100%)',
  error: 'linear-gradient(135deg, #EF4444 0%, #F87171 100%)',
  purple: 'linear-gradient(135deg, #8B5CF6 0%, #A78BFA 100%)',
  glass: 'linear-gradient(135deg, rgba(255,255,255,0.9) 0%, rgba(255,255,255,0.6) 100%)',
  shimmer: 'linear-gradient(90deg, transparent 0%, rgba(255,255,255,0.4) 50%, transparent 100%)',
};

export const shadows = {
  sm: '0 1px 2px rgba(0,0,0,0.04)',
  card: '0 1px 3px rgba(0,0,0,0.06), 0 1px 2px rgba(0,0,0,0.04)',
  cardHover: '0 8px 24px rgba(79, 70, 229, 0.1), 0 2px 8px rgba(0, 0, 0, 0.06)',
  elevated: '0 4px 6px rgba(0,0,0,0.05), 0 10px 15px rgba(0,0,0,0.05)',
  elevatedStrong: '0 8px 24px rgba(0,0,0,0.08), 0 4px 12px rgba(0,0,0,0.04)',
  modal: '0 10px 25px rgba(0,0,0,0.08), 0 20px 40px rgba(0,0,0,0.06)',
  button: '0 1px 2px rgba(0,0,0,0.04)',
  buttonHover: '0 4px 14px rgba(79, 70, 229, 0.35)',
  header: '0 1px 3px rgba(0,0,0,0.06)',
  headerScrolled: '0 4px 20px rgba(0,0,0,0.06), 0 1px 3px rgba(0,0,0,0.04)',
  glow: '0 0 20px rgba(79, 70, 229, 0.15)',
  glowStrong: '0 0 40px rgba(79, 70, 229, 0.2)',
};

export const radii = {
  sm: 4,
  md: 8,
  lg: 12,
  xl: 16,
  xxl: 20,
  xxxl: 24,
  full: 9999,
};

export const fontSize = {
  xs: '11px',
  sm: '13px',
  base: '15px',
  lg: '17px',
  xl: '20px',
  '2xl': '24px',
  '3xl': '30px',
  '4xl': '38px',
  h3: '24px',
  h2: '30px',
  h1: '38px',
};

export const spacing = {
  xs: 4,
  sm: 8,
  md: 12,
  lg: 16,
  xl: 20,
  '2xl': 24,
  '3xl': 32,
  '4xl': 40,
  '5xl': 48,
  '6xl': 64,
};

export const transitions = {
  fast: 'all 0.15s cubic-bezier(0.4, 0, 0.2, 1)',
  normal: 'all 0.25s cubic-bezier(0.4, 0, 0.2, 1)',
  slow: 'all 0.35s cubic-bezier(0.4, 0, 0.2, 1)',
  spring: 'all 0.4s cubic-bezier(0.34, 1.56, 0.64, 1)',
  bounce: 'all 0.5s cubic-bezier(0.68, -0.55, 0.265, 1.55)',
};

/** Framer Motion presets */
export const motionVariants = {
  fadeIn: {
    initial: { opacity: 0 },
    animate: { opacity: 1 },
    exit: { opacity: 0 },
  },
  slideUp: {
    initial: { opacity: 0, y: 16 },
    animate: { opacity: 1, y: 0 },
    exit: { opacity: 0, y: -8 },
  },
  slideDown: {
    initial: { opacity: 0, y: -16 },
    animate: { opacity: 1, y: 0 },
    exit: { opacity: 0, y: -8 },
  },
  slideLeft: {
    initial: { opacity: 0, x: 20 },
    animate: { opacity: 1, x: 0 },
    exit: { opacity: 0, x: -10 },
  },
  slideRight: {
    initial: { opacity: 0, x: -20 },
    animate: { opacity: 1, x: 0 },
    exit: { opacity: 0, x: 10 },
  },
  scaleIn: {
    initial: { opacity: 0, scale: 0.94 },
    animate: { opacity: 1, scale: 1 },
    exit: { opacity: 0, scale: 0.96 },
  },
  scaleUp: {
    initial: { opacity: 0, scale: 0.9, y: 10 },
    animate: { opacity: 1, scale: 1, y: 0 },
    exit: { opacity: 0, scale: 0.95, y: -5 },
  },
  stagger: {
    animate: { transition: { staggerChildren: 0.06 } },
  },
  staggerFast: {
    animate: { transition: { staggerChildren: 0.04 } },
  },
  cardHover: {
    whileHover: {
      y: -3,
      boxShadow: shadows.elevatedStrong,
      transition: { duration: 0.2 },
    },
  },
  buttonTap: {
    whileTap: { scale: 0.97 },
  },
  listItem: {
    initial: { opacity: 0, x: -10 },
    animate: { opacity: 1, x: 0 },
    exit: { opacity: 0, x: 10, transition: { duration: 0.15 } },
  },
  popIn: {
    initial: { opacity: 0, scale: 0.8, y: 10 },
    animate: {
      opacity: 1,
      scale: 1,
      y: 0,
      transition: { type: 'spring', stiffness: 400, damping: 20 },
    },
    exit: { opacity: 0, scale: 0.9, transition: { duration: 0.15 } },
  },
  shimmer: {
    animate: {
      backgroundPosition: ['200% 0', '-200% 0'],
      transition: { duration: 2, repeat: Infinity, ease: 'linear' },
    },
  },
};

/** CSS Keyframes for inline styles */
export const keyframes = {
  float: `
    @keyframes float {
      0%, 100% { transform: translateY(0px); }
      50% { transform: translateY(-8px); }
    }
  `,
  pulse: `
    @keyframes pulse {
      0%, 100% { opacity: 1; transform: scale(1); }
      50% { opacity: 0.85; transform: scale(1.02); }
    }
  `,
  shimmer: `
    @keyframes shimmer {
      0% { background-position: -200% 0; }
      100% { background-position: 200% 0; }
    }
  `,
  spin: `
    @keyframes spin {
      from { transform: rotate(0deg); }
      to { transform: rotate(360deg); }
    }
  `,
  bounce: `
    @keyframes bounce {
      0%, 100% { transform: translateY(0); }
      50% { transform: translateY(-6px); }
    }
  `,
  slideInBottom: `
    @keyframes slideInBottom {
      from { opacity: 0; transform: translateY(20px); }
      to { opacity: 1; transform: translateY(0); }
    }
  `,
  fadeInScale: `
    @keyframes fadeInScale {
      from { opacity: 0; transform: scale(0.95); }
      to { opacity: 1; transform: scale(1); }
    }
  `,
  glow: `
    @keyframes glow {
      0%, 100% { box-shadow: 0 0 5px rgba(37, 99, 235, 0.2); }
      50% { box-shadow: 0 0 20px rgba(37, 99, 235, 0.4); }
    }
  `,
  ripple: `
    @keyframes ripple {
      0% { transform: scale(0); opacity: 1; }
      100% { transform: scale(4); opacity: 0; }
    }
  `,
};
