import React, { useState, useEffect } from 'react';
import { Layout as AntLayout, Menu, Drawer, Dropdown, Button, Typography, Badge, Tag, Alert, Spin, Avatar } from 'antd';
import type { MenuProps } from 'antd';
import {
  HomeOutlined,
  SearchOutlined,
  OrderedListOutlined,
  HeartOutlined,
  UserOutlined,
  LogoutOutlined,
  SettingOutlined,
  BellOutlined,
  GlobalOutlined,
  NodeIndexOutlined,
  TeamOutlined,
  AimOutlined,
  RobotOutlined,
  CrownOutlined,
  MenuOutlined,
} from '@ant-design/icons';
import { useNavigate, useLocation, Outlet, Link } from 'react-router-dom';
import { STORAGE_KEYS } from '../constants/storage';
import { motion, AnimatePresence } from 'framer-motion';
import { motionVariants, colors } from '../theme';
import { getUnreadCount, getNotifications } from '../api/notifications';
import type { NotificationItem } from '../types';
import ChatBot from './ChatBot';

import NotificationModal from './NotificationModal';
import PasswordModal from './PasswordModal';
import BottomNav from './BottomNav';
import ScrollProgress from './ScrollProgress';
import BackToTop from './BackToTop';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../contexts/AuthContext';
import { MEMBER_LEVEL_COLORS, MEMBER_LEVEL_I18N, getMemberInfo } from '../api/member';
import { logger } from '../utils/logger';
import { getNavActiveKeys } from '../utils/navActiveKey';
import { hasAdminAccess } from '../utils/roles';
import styles from './Layout.module.css';

const { Header, Content, Footer } = AntLayout;
const { Text } = Typography;

const AppLayout: React.FC = () => {
  const navigate = useNavigate();
  const location = useLocation();
  const { username, role, isLoggedIn, loading: authLoading, logout, user } = useAuth();
  const { t, i18n } = useTranslation();

  const isAuthPage =
    location.pathname === '/login' || location.pathname === '/register';


  const [pwdModalOpen, setPwdModalOpen] = useState(false);
  const [unreadCount, setUnreadCount] = useState(0);
  const [notifications, setNotifications] = useState<NotificationItem[]>([]);
  const [notifOpen, setNotifOpen] = useState(false);
  const [userMemberLevel, setUserMemberLevel] = useState<string>('');
  const [userMiles, setUserMiles] = useState<number>(0);
  const [isOnline, setIsOnline] = useState(navigator.onLine);
  const [isScrolled, setIsScrolled] = useState(false);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [chatAnchor, setChatAnchor] = useState<HTMLDivElement | null>(null);
  const [isMobile, setIsMobile] = useState(() => window.innerWidth < 1000);

  // ── Scroll-aware header shadow ──
  useEffect(() => {
    const handleScroll = () => setIsScrolled(window.scrollY > 8);
    window.addEventListener('scroll', handleScroll, { passive: true });
    return () => window.removeEventListener('scroll', handleScroll);
  }, []);

  useEffect(() => {
    const handleOnline = () => setIsOnline(true);
    const handleOffline = () => setIsOnline(false);
    window.addEventListener('online', handleOnline);
    window.addEventListener('offline', handleOffline);
    return () => {
      window.removeEventListener('online', handleOnline);
      window.removeEventListener('offline', handleOffline);
    };
  }, []);

  useEffect(() => {
    const handleResize = () => setIsMobile(window.innerWidth < 1000);
    window.addEventListener('resize', handleResize);
    return () => window.removeEventListener('resize', handleResize);
  }, []);

  const handleLogout = async () => {
    await logout();
    navigate('/login');
  };

  const fetchUnreadCount = async () => {
    try {
      const res = await getUnreadCount();
      if (res.code === 200) setUnreadCount(res.data);
    } catch { logger.warn('Failed to fetch notification count'); }
  };

  const fetchNotifications = async () => {
    try {
      const res = await getNotifications();
      if (res.code === 200) setNotifications(res.data);
    } catch { logger.warn('Failed to fetch notification list'); }
  };

  type MenuItem = NonNullable<MenuProps['items']>[number];

  // ── Desktop horizontal menu: flat items only (no SubMenu, no openKeys) ──
  //
  // DEFECT D-11: antd 的 Menu 把每项渲染成 <li role="menuitem" tabindex="-1">
  // 且内部是纯文本+图标，既不能被 Tab 聚焦，读屏也拿不到"这是一个链接"的语义。
  // 把 label 包成 <Link> 后：键盘可聚焦、Enter 可跳转、读屏朗读为链接、
  // 右键"在新标签页打开"恢复可用。antd 仍按 key 处理选中态，行为不变。
  const menuItems: MenuItem[] = [
    { key: '/', icon: <HomeOutlined />, label: <Link to="/">{t('nav.home')}</Link> },
    { key: '/search', icon: <SearchOutlined />, label: <Link to="/search">{t('nav.search')}</Link> },
    { key: '/flight-tracker', icon: <AimOutlined />, label: <Link to="/flight-tracker">{t('nav.flightTracker')}</Link> },
    { key: '/ai-service', icon: <RobotOutlined />, label: <Link to="/ai-service">{t('nav.aiService')}</Link> },
    { key: '/orders', icon: <OrderedListOutlined />, label: <Link to="/orders">{t('nav.myOrders')}</Link> },
    { key: '/favorites', icon: <HeartOutlined />, label: <Link to="/favorites">{t('nav.favorites')}</Link> },
  ];

  // ── Mobile Drawer: flat items including low-frequency ones ──
  // 同样用 <Link> 包裹 label（DEFECT D-11），保证移动端导航项同样可聚焦、可朗读。
  const drawerMenuItems: MenuItem[] = [
    { key: '/', icon: <HomeOutlined />, label: <Link to="/">{t('nav.home')}</Link> },
    { key: '/search', icon: <SearchOutlined />, label: <Link to="/search">{t('nav.search')}</Link> },
    { key: '/flight-tracker', icon: <AimOutlined />, label: <Link to="/flight-tracker">{t('nav.flightTracker')}</Link> },
    { key: '/ai-service', icon: <RobotOutlined />, label: <Link to="/ai-service">{t('nav.aiService')}</Link> },
    { key: '/orders', icon: <OrderedListOutlined />, label: <Link to="/orders">{t('nav.myOrders')}</Link> },
    { key: '/favorites', icon: <HeartOutlined />, label: <Link to="/favorites">{t('nav.favorites')}</Link> },
  ];
  if (isLoggedIn) {
    drawerMenuItems.push(
      { key: '/member', icon: <CrownOutlined />, label: <Link to="/member">{t('nav.member')}</Link> },
      { key: '/passengers', icon: <TeamOutlined />, label: <Link to="/passengers">{t('nav.passengers')}</Link> },
      { key: '/price-alerts', icon: <BellOutlined />, label: <Link to="/price-alerts">{t('nav.priceAlerts')}</Link> },
      { key: '/waitlist', icon: <NodeIndexOutlined />, label: <Link to="/waitlist">{t('waitlist.title')}</Link> },
      { key: '/profile', icon: <UserOutlined />, label: <Link to="/profile">{t('nav.profile')}</Link> },
    );
  }
  if (hasAdminAccess(role)) {
    drawerMenuItems.push({ key: '/admin', icon: <SettingOutlined />, label: <Link to="/admin">{t('nav.admin')}</Link> });
  }

  // ── User Dropdown menu (low-frequency items for logged-in users) ──
  const userMenuItems: MenuItem[] = [
    { key: '/profile', icon: <UserOutlined />, label: t('nav.profile') },
    { key: '/member', icon: <CrownOutlined />, label: t('nav.member') },
    { key: '/passengers', icon: <TeamOutlined />, label: t('nav.passengers') },
    { key: '/price-alerts', icon: <BellOutlined />, label: t('nav.priceAlerts') },
    { key: '/waitlist', icon: <NodeIndexOutlined />, label: t('waitlist.title') },
    { type: 'divider' },
  ];
  if (hasAdminAccess(role)) {
    userMenuItems.push(
      { key: '/admin', icon: <SettingOutlined />, label: t('nav.admin') },
      { type: 'divider' },
    );
  }
  userMenuItems.push({ key: 'logout', icon: <LogoutOutlined />, label: t('nav.logout') });

  const { topKey: currentKey } = getNavActiveKeys(location.pathname);

  useEffect(() => {
    if (isLoggedIn) {
      fetchUnreadCount();
      const timer = setInterval(fetchUnreadCount, 30000);
      return () => clearInterval(timer);
    }
  }, [isLoggedIn]);

  useEffect(() => {
    if (isLoggedIn) {
      const fetchMember = async () => {
        try {
          const res = await getMemberInfo();
          if (res.code === 200) {
            setUserMemberLevel(res.data.memberLevel);
            setUserMiles(res.data.miles);
          }
        } catch { logger.warn('Failed to fetch member info'); }
      };
      fetchMember();
    }
  }, [isLoggedIn]);

  const getMemberColor = (level: string): string => {
    return MEMBER_LEVEL_COLORS[level] || '#CD7F32';
  };

  // ── CLS prevention ──────────────────────────────────────────────────
  // Render AntLayout skeleton during authLoading so antd CSS-in-JS injects
  // Layout styles BEFORE the real content arrives. Without this, switching
  // from a plain div to AntLayout causes a large layout shift (CLS ~0.47)
  // because .ant-layout-content renders at the wrong size until antd's
  // runtime styles are injected.
  const layoutStyle: React.CSSProperties = {
    display: 'flex',
    flexDirection: 'column',
    minHeight: '100vh',
  };

  if (authLoading) {
    return (
      <AntLayout className={styles.layout} style={layoutStyle}>
        <Header className={styles.header} />
        <Content
          className={`${styles.content} ${styles.contentMobile}`}
          style={{ flex: 'auto', display: 'flex', justifyContent: 'center', alignItems: 'center' }}
        >
          <Spin size="large" tip={t('common.loading')} />
        </Content>
      </AntLayout>
    );
  }

  if (isAuthPage) {
    return (
      <div className={styles.authPage}>
        <AnimatePresence mode="wait">
          <motion.div
            key={location.pathname}
            variants={motionVariants.fadeIn}
            initial="initial"
            animate="animate"
            exit="exit"
          >
            <Outlet />
          </motion.div>
        </AnimatePresence>
      </div>
    );
  }

  const isHome = location.pathname === '/';
  return (
    <AntLayout className={`${styles.layout} ${isHome ? styles.homeLayout : ''}`} style={layoutStyle}>
      <a href="#main" className="skip-link">{t('common.skipToMain')}</a>
      {!isHome && <ScrollProgress />}
      <Header className={`nav ${styles.header} ${isScrolled ? styles.headerScrolled : ''}`}>
        <div className={`wrap ${styles.headerInner}`}>
          <div className={styles.headerLeft}>
            <Link className={styles.headerTitle} to="/" aria-label="FlyBook">
              <img src="/wing.svg" width="38" height="36" alt="" />
              <span>FlyBook</span>
            </Link>
            <Menu
              mode="horizontal"
              selectedKeys={[currentKey]}
              items={menuItems}
              onClick={({ key }) => {
                if (key.startsWith('/')) {
                  navigate(key);
                }
              }}
              className={styles.headerMenu}
              data-testid="header-menu"
            />
            {isMobile && (
              <Button
                type="text"
                icon={<MenuOutlined />}
                className={styles.menuButton}
                onClick={() => setDrawerOpen(true)}
                aria-label={t('nav.menu')}
                aria-expanded={drawerOpen}
              />
            )}
          </div>
          <div className={styles.headerRight}>
            {isMobile && isLoggedIn && <div ref={setChatAnchor} className={styles.chatAnchor} />}
            {isLoggedIn ? (
              <>
                <Badge count={unreadCount} size="small" offset={[2, -2]}>
                  <BellOutlined
                    className={styles.notifIcon}
                    onClick={() => {
                      fetchNotifications();
                      setNotifOpen(true);
                    }}
                    role="button"
                    aria-label={t('notification.title')}
                    tabIndex={0}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter') { fetchNotifications(); setNotifOpen(true); }
                    }}
                  />
                </Badge>
                <Dropdown
                  menu={{
                    items: userMenuItems,
                    onClick: ({ key }) => {
                      if (key === 'logout') {
                        handleLogout();
                      } else if (key.startsWith('/')) {
                        navigate(key);
                      }
                    },
                  }}
                  trigger={['click']}
                  placement="bottomRight"
                >
                  <Button
                    type="text"
                    className={styles.userBtn}
                  >
                    {user?.avatarUrl ? (
                      <Avatar src={user.avatarUrl} size="small" icon={<UserOutlined />} />
                    ) : (
                      <UserOutlined />
                    )}
                    <span className={styles.userName}>{username || t('nav.user')}</span>
                    {userMemberLevel && (
                      <>
                        <Tag
                          color={getMemberColor(userMemberLevel)}
                          className={`${styles.memberTag} ${styles.userMemberTag}`}
                        >
                          {t(MEMBER_LEVEL_I18N[userMemberLevel] || 'member.bronze')}
                        </Tag>
                        {userMiles > 0 && (
                          <Text type="secondary" style={{ fontSize: 11 }} className={styles.userMiles}>
                            {(userMiles / 1000).toFixed(1).replace(/\.0$/, '')}K
                          </Text>
                        )}
                      </>
                    )}
                  </Button>
                </Dropdown>
                <Button
                  type="text"
                  onClick={handleLogout}
                  className={styles.authBtn}
                  style={{ color: colors.textSecondary }}
                >
                  <LogoutOutlined /> <span className={styles.logoutLabel}>{t('nav.logout')}</span>
                </Button>
                <Button
                  type="text"
                  size="small"
                  onClick={() => {
                    const nextLang = i18n.language === 'zh-CN' ? 'en-US' : 'zh-CN';
                    i18n.changeLanguage(nextLang);
                    localStorage.setItem(STORAGE_KEYS.LANGUAGE, nextLang);
                  }}
                  className={styles.langBtn}
                  aria-label={`切换语言 / Switch language (${i18n.language === 'zh-CN' ? 'EN' : 'CN'})`}
                >
                  <GlobalOutlined /> <span className={styles.langLabel}>{i18n.language === 'zh-CN' ? 'EN' : 'CN'}</span>
                </Button>
              </>
            ) : (
              <>
                <Button
                  type="text"
                  size="small"
                  onClick={() => {
                    const nextLang = i18n.language === 'zh-CN' ? 'en-US' : 'zh-CN';
                    i18n.changeLanguage(nextLang);
                    localStorage.setItem(STORAGE_KEYS.LANGUAGE, nextLang);
                  }}
                  className={styles.langBtn}
                  aria-label={`切换语言 / Switch language (${i18n.language === 'zh-CN' ? 'EN' : 'CN'})`}
                >
                  <GlobalOutlined /> <span className={styles.langLabel}>{i18n.language === 'zh-CN' ? 'EN' : 'CN'}</span>
                </Button>
                <Button type="text" onClick={() => navigate('/login')} className={styles.authBtn}>
                  {t('nav.login')}
                </Button>
                <Button type="primary" onClick={() => navigate('/register')} className={styles.registerBtn}>
                  {t('nav.register')}
                </Button>
              </>
            )}
          </div>
        </div>
      </Header>
      <Drawer
        title={t('nav.menu')}
        placement="right"
        onClose={() => setDrawerOpen(false)}
        open={drawerOpen}
        width={280}
        className={styles.drawer}
      >
        <Menu
          mode="inline"
          selectedKeys={[currentKey]}
          items={drawerMenuItems}
          onClick={({ key }) => {
            if (key.startsWith('/')) {
              navigate(key);
              setDrawerOpen(false);
            }
          }}
          className={styles.drawerMenu}
        />
      </Drawer>
      {!isOnline && (
        <Alert
          message={t('pwa.offlineTitle')}
          description={t('pwa.offlineDescription')}
          type="warning"
          showIcon
          banner
          style={{ textAlign: 'center' }}
        />
      )}
      {isHome ? (
        <main id="main" tabIndex={-1} className={styles.homeCanvas}><Outlet /></main>
      ) : <>
      <Content id="main" className={`${styles.content} ${styles.contentMobile}`}>
        <AnimatePresence mode="wait">
          <motion.div
            key={location.pathname}
            variants={motionVariants.fadeIn}
            initial="initial"
            animate="animate"
            exit="exit"
            className={styles.contentInner}
          >
            <Outlet />
          </motion.div>
        </AnimatePresence>
      </Content>
      <Footer className={styles.footer}>
        {t('footer.copyright', { year: new Date().getFullYear() })}
      </Footer>
      </>}

      <NotificationModal
        open={notifOpen}
        onClose={() => setNotifOpen(false)}
        notifications={notifications}
        setUnreadCount={setUnreadCount}
        setNotifications={setNotifications}
      />
      <PasswordModal
        open={pwdModalOpen}
        onClose={() => setPwdModalOpen(false)}
      />
      {isLoggedIn && <ChatBot anchor={chatAnchor} />}
      <BottomNav />
      {!isHome && !(isMobile && location.pathname.startsWith('/flight/')) && <BackToTop />}
    </AntLayout>
  );
};

export default AppLayout;
