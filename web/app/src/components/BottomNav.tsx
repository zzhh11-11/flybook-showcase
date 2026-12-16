import React, { useMemo } from 'react';
import { useNavigate, useLocation } from 'react-router-dom';
import {
  HomeOutlined,
  SearchOutlined,
  OrderedListOutlined,
  UserOutlined,
  HeartOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../contexts/AuthContext';
import { getNavActiveKeys } from '../utils/navActiveKey';
import styles from './BottomNav.module.css';

interface NavTab {
  key: string;
  path: string;
  icon: React.ReactNode;
  label: string;
  requiresAuth?: boolean;
}

const BottomNav: React.FC = () => {
  const navigate = useNavigate();
  const location = useLocation();
  const { isLoggedIn } = useAuth();
  const { t } = useTranslation();

  const tabs: NavTab[] = useMemo(() => [
    {
      key: 'home',
      path: '/',
      icon: <HomeOutlined />,
      label: t('nav.bottom.home'),
    },
    {
      key: 'search',
      path: '/search',
      icon: <SearchOutlined />,
      label: t('nav.bottom.search'),
    },
    {
      key: 'orders',
      path: '/orders',
      icon: <OrderedListOutlined />,
      label: t('nav.bottom.orders'),
    },
    {
      key: 'favorites',
      path: '/favorites',
      icon: <HeartOutlined />,
      label: t('nav.bottom.favorites'),
    },
    {
      key: 'profile',
      path: isLoggedIn ? '/profile' : '/login',
      icon: <UserOutlined />,
      label: isLoggedIn ? t('nav.bottom.profile') : t('nav.bottom.login'),
    },
  ], [isLoggedIn, t]);

  const { bottomKey: activeKey } = getNavActiveKeys(location.pathname);

  return (
    <nav className={styles.bottomNav} role="navigation" aria-label={t('nav.bottom.ariaLabel')} data-testid="bottom-nav">
      <div className={styles.navInner}>
        {tabs.map((tab) => (
          <button
            key={tab.key}
            className={`${styles.navItem} ${activeKey === tab.key ? styles.navItemActive : ''}`}
            onClick={() => navigate(tab.path)}
            aria-label={tab.label}
            aria-current={activeKey === tab.key ? 'page' : undefined}
          >
            <span className={styles.navIcon}>{tab.icon}</span>
            <span className={styles.navLabel}>{tab.label}</span>
            {activeKey === tab.key && <span className={styles.activeIndicator} />}
          </button>
        ))}
      </div>
    </nav>
  );
};

export default BottomNav;
