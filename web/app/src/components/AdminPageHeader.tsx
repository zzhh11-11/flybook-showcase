import React from 'react';
import styles from './AdminPageHeader.module.css';

interface AdminPageHeaderProps {
  /** 页头主标题 */
  title: React.ReactNode;
  /** 页头副标题（可选） */
  subtitle?: React.ReactNode;
  /** 右侧操作区（刷新按钮/开关等，可选） */
  extra?: React.ReactNode;
  /** 页头左侧图标（可选，默认无） */
  icon?: React.ReactNode;
  /** 版眉提示行（「机长广播」式的小标，可选） */
  eyebrow?: React.ReactNode;
}

/**
 * 管理端统一页头 —— 「飞行驾驶舱」傍晚航空主题的主导横幅。
 * 全体管理页面复用此组件，保证标题区视觉一致。
 */
const AdminPageHeader: React.FC<AdminPageHeaderProps> = ({ title, subtitle, extra, icon, eyebrow }) => {
  return (
    <div className={styles.header}>
      <div className={styles.headerLeft}>
        {eyebrow && <span className={styles.headerEyebrow}>{eyebrow}</span>}
        <h2 className={styles.headerTitle}>
          {icon}
          {title}
        </h2>
        {subtitle && <p className={styles.headerSubtitle}>{subtitle}</p>}
      </div>
      {extra && <div className={styles.headerRight}>{extra}</div>}
    </div>
  );
};

export default AdminPageHeader;