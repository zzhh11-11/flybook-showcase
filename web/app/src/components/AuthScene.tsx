import React from 'react';
import { useTranslation } from 'react-i18next';
import styles from './AuthScene.module.css';

interface AuthSceneProps {
  /** 场景大标题的 i18n 键（登录/注册各一句） */
  titleKey: string;
}

/**
 * 登录/注册页共享的"夜航·航空图"品牌场景面板（分屏左侧）。
 * 与首页 hero、订单详情登机牌保持同一视觉语言：深夜空底色、
 * 星点、琥珀地平线、dashed 航线弧。所有 SVG 图形均为纯装饰
 * （aria-hidden），文案走 i18n。<900px 时整块隐藏，表单卡
 * 自带品牌标识，避免移动端内容重复。
 */
const AuthScene: React.FC<AuthSceneProps> = ({ titleKey }) => {
  const { t } = useTranslation();

  return (
    <aside className={styles.scene} aria-hidden="true">
      <svg className={styles.sceneChart} viewBox="0 0 560 960" preserveAspectRatio="xMidYMid slice" focusable="false">
        {/* 地平线弧线（纬线感） */}
        <path d="M-30 820 Q 280 760 590 820" fill="none" stroke="#7dd3fc" strokeWidth="1" opacity="0.06" />
        <path d="M-30 860 Q 280 798 590 860" fill="none" stroke="#7dd3fc" strokeWidth="1" opacity="0.04" />
        {/* 航线 1：左中 → 右上 */}
        <path d="M40 560 Q 300 330 520 250" fill="none" stroke="#e2e8f0" strokeWidth="1.5" strokeDasharray="3 7" strokeLinecap="round" opacity="0.26" />
        {/* 航线 2：左下 → 右中 */}
        <path d="M60 700 Q 320 520 500 430" fill="none" stroke="#7ce6dc" strokeWidth="1.5" strokeDasharray="3 7" strokeLinecap="round" opacity="0.2" />
        {/* 机场节点 */}
        <circle cx="40" cy="560" r="3.5" fill="#94a3b8" opacity="0.55" />
        <circle cx="520" cy="250" r="3.5" fill="#94a3b8" opacity="0.55" />
        <circle cx="500" cy="430" r="3.5" fill="#94a3b8" opacity="0.45" />
        {/* 飞机标记 */}
        <g transform="translate(300 430) rotate(-22)" opacity="0.45">
          <path
            d="M21 16v-2l-8-5V3.5A1.5 1.5 0 0 0 11.5 2 1.5 1.5 0 0 0 10 3.5V9l-8 5v2l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-5.5l8 2.5z"
            fill="#f8fafc"
            transform="translate(-11 -11) scale(0.9)"
          />
        </g>
        <g transform="translate(430 500) rotate(-14)" opacity="0.3">
          <path
            d="M21 16v-2l-8-5V3.5A1.5 1.5 0 0 0 11.5 2 1.5 1.5 0 0 0 10 3.5V9l-8 5v2l8-2.5V19l-2 1.5V22l3.5-1 3.5 1v-1.5L13 19v-5.5l8 2.5z"
            fill="#7ce6dc"
            transform="translate(-11 -11) scale(0.7)"
          />
        </g>
      </svg>
      <div className={styles.sceneInner}>
        <div className={styles.brandRow}>
          <img src="/wing.svg" width="44" height="44" alt="" className={styles.brandMark} />
          <span className={styles.brandName}>FlyBook</span>
        </div>
        <div className={styles.sceneBody}>
          <span className={styles.sceneKicker}>{t('auth.sceneKicker')}</span>
          <h2 className={styles.sceneTitle}>{t(titleKey)}</h2>
          <p className={styles.sceneSubtitle}>{t('auth.sceneSubtitle')}</p>
        </div>
        <div className={styles.routeStrip}>
          PEK · SHA · CAN · CTU · SZX · KMG · XIY · HGH
        </div>
      </div>
    </aside>
  );
};

export default AuthScene;
