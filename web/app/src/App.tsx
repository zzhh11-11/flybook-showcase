import React, { Suspense, useState, useEffect } from 'react';
import { BrowserRouter, Routes, Route, Link, useLocation } from 'react-router-dom';
import { ConfigProvider, Button, Result, Spin, theme as antTheme } from 'antd';
import zhCN from 'antd/locale/zh_CN';
import enUS from 'antd/locale/en_US';
import { AnimatePresence, motion } from 'framer-motion';
import { useTranslation } from 'react-i18next';
import { AuthProvider } from './contexts/AuthContext';
import AppLayout from './components/Layout';
import ErrorBoundary from './components/ErrorBoundary';
import ProtectedRoute from './components/ProtectedRoute';
import { motionVariants, colors, radii, shadows } from './theme';
import { STORAGE_KEYS } from './constants/storage';
import { safeStorage } from './utils/safeStorage';
import { installMeasureRowFocusGuard } from './utils/tableA11y';

const HomePage = React.lazy(() => import('./pages/HomePage'));
const FlightSearchPage = React.lazy(() => import('./pages/FlightSearchPage'));
const FlightDetailPage = React.lazy(() => import('./pages/FlightDetailPage'));
const LoginPage = React.lazy(() => import('./pages/LoginPage'));
const RegisterPage = React.lazy(() => import('./pages/RegisterPage'));
const ForgotPasswordPage = React.lazy(() => import('./pages/ForgotPasswordPage'));
const OAuthCallback = React.lazy(() => import('./pages/OAuthCallback'));
const MyOrdersPage = React.lazy(() => import('./pages/MyOrdersPage'));
const OrderDetailPage = React.lazy(() => import('./pages/OrderDetailPage'));
const FavoritesPage = React.lazy(() => import('./pages/FavoritesPage'));
const AdminPage = React.lazy(() => import('./pages/AdminPage'));
const PaymentPage = React.lazy(() => import('./pages/PaymentPage'));
const PaymentResultPage = React.lazy(() => import('./pages/PaymentResultPage'));
const ProfilePage = React.lazy(() => import('./pages/ProfilePage'));
const WaitlistPage = React.lazy(() => import('./pages/WaitlistPage'));
const PassengersPage = React.lazy(() => import('./pages/PassengersPage'));
const PriceAlertsPage = React.lazy(() => import('./pages/PriceAlertsPage'));
const FlightTrackerPage = React.lazy(() => import('./pages/FlightTrackerPage'));
const AIServicePage = React.lazy(() => import('./pages/AIServicePage'));
const MemberCenterPage = React.lazy(() => import('./pages/MemberCenterPage'));
const OperationsDashboard = React.lazy(() => import('./pages/admin/OperationsDashboard'));
const OverviewDashboard = React.lazy(() => import('./pages/admin/OverviewDashboard'));
const MqMonitorPanel = React.lazy(() => import('./pages/admin/MqMonitorPanel'));
const MLModelStatus = React.lazy(() => import('./pages/admin/MLModelStatus'));
const FlightOpsDashboard = React.lazy(() => import('./pages/admin/FlightOpsDashboard'));
const OrderManagement = React.lazy(() => import('./pages/admin/OrderManagement'));
const AfterSalesManagement = React.lazy(() => import('./pages/admin/AfterSalesManagement'));
const UserManagement = React.lazy(() => import('./pages/admin/UserManagement'));
const AuditLogManagement = React.lazy(() => import('./pages/admin/AuditLogManagement'));
const DemandDashboard = React.lazy(() => import('./pages/admin/DemandDashboard'));
const FlightManagement = React.lazy(() => import('./pages/admin/FlightManagement'));
const SeatManagement = React.lazy(() => import('./pages/admin/SeatManagement'));
const AircraftManagement = React.lazy(() => import('./pages/admin/AircraftManagement'));
const RouteManagement = React.lazy(() => import('./pages/admin/RouteManagement'));
const PricingRuleManagement = React.lazy(() => import('./pages/admin/PricingRuleManagement'));
const RouteOccupancyDashboard = React.lazy(() => import('./pages/admin/RouteOccupancyDashboard'));
const AirportManagement = React.lazy(() => import('./pages/admin/AirportManagement'));
const FinanceDashboard = React.lazy(() => import('./pages/admin/FinanceDashboard'));
const FlightMonitorDashboard = React.lazy(() => import('./pages/admin/FlightMonitorDashboard'));

const NotFound: React.FC = () => {
  const { t } = useTranslation();
  return (
    <div className="not-found-page">
      <Result
        status="404"
        title={t('app.notFound')}
        subTitle={t('app.notFoundDesc')}
        extra={
          <Link to="/">
            <Button type="primary">{t('app.backToHome')}</Button>
          </Link>
        }
      />
    </div>
  );
};

const LazyLoad: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <Suspense fallback={<div className="page-loading"><Spin size="large" /></div>}>
    {children}
  </Suspense>
);

const AnimatedRoutes: React.FC = () => {
  const location = useLocation();

  return (
    <AnimatePresence mode="wait">
      <motion.div
        key={location.pathname}
        variants={motionVariants.fadeIn}
        initial="initial"
        animate="animate"
        exit="exit"
        transition={{ duration: 0.2 }}
      >
        <Routes location={location}>
          <Route element={<AppLayout />}>
            <Route path="/" element={<LazyLoad><HomePage /></LazyLoad>} />
            <Route path="/search" element={<LazyLoad><FlightSearchPage /></LazyLoad>} />
            <Route path="/flight/:id" element={<LazyLoad><FlightDetailPage /></LazyLoad>} />
            <Route
              path="/profile"
              element={
                <ProtectedRoute>
                  <LazyLoad><ProfilePage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/orders"
              element={
                <ProtectedRoute>
                  <LazyLoad><MyOrdersPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/orders/:id"
              element={
                <ProtectedRoute>
                  <LazyLoad><OrderDetailPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/favorites"
              element={<LazyLoad><FavoritesPage /></LazyLoad>}
            />
            <Route
              path="/waitlist"
              element={
                <ProtectedRoute>
                  <LazyLoad><WaitlistPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/passengers"
              element={
                <ProtectedRoute>
                  <LazyLoad><PassengersPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/price-alerts"
              element={
                <ProtectedRoute>
                  <LazyLoad><PriceAlertsPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/flight-tracker"
              element={<LazyLoad><FlightTrackerPage /></LazyLoad>}
            />
            <Route
              path="/ai-service"
              element={<LazyLoad><AIServicePage /></LazyLoad>}
            />
            <Route
              path="/member"
              element={
                <ProtectedRoute>
                  <LazyLoad><MemberCenterPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><AdminPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/overview"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><OverviewDashboard /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/operations"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><OperationsDashboard /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/mq-monitor"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><MqMonitorPanel /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/ml-models"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><MLModelStatus /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/flight-ops"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><FlightOpsDashboard /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/flights"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><FlightManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/seats"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><SeatManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/aircraft"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><AircraftManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/routes"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><RouteManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/pricing-rules"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><PricingRuleManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/route-occupancy"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><RouteOccupancyDashboard /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/airport"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><AirportManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/orders"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><OrderManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/after-sales"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><AfterSalesManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/finance"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><FinanceDashboard /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/flight-monitor"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><FlightMonitorDashboard /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/users"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><UserManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/audit-logs"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><AuditLogManagement /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/admin/demand"
              element={
                <ProtectedRoute adminOnly>
                  <LazyLoad><DemandDashboard /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/payment/:orderId"
              element={
                <ProtectedRoute>
                  <LazyLoad><PaymentPage /></LazyLoad>
                </ProtectedRoute>
              }
            />
            <Route
              path="/payment/result"
              element={
                <LazyLoad><PaymentResultPage /></LazyLoad>
              }
            />
            <Route path="*" element={<NotFound />} />
          </Route>
          <Route path="/login" element={<LazyLoad><LoginPage /></LazyLoad>} />
          <Route path="/register" element={<LazyLoad><RegisterPage /></LazyLoad>} />
          <Route path="/forgot-password" element={<LazyLoad><ForgotPasswordPage /></LazyLoad>} />
          <Route path="/oauth/callback" element={<LazyLoad><OAuthCallback /></LazyLoad>} />
          {/* Top-level 404 fallback: renders even if AppLayout (which has its own
              nested catch-all) is blocked by authLoading or otherwise unavailable. */}
          <Route path="*" element={<NotFound />} />
        </Routes>
      </motion.div>
    </AnimatePresence>
  );
};

const App: React.FC = () => {
  const [isDark] = useState(() => safeStorage.get(STORAGE_KEYS.THEME) === 'dark');
  const { i18n } = useTranslation();
  const antdLocale = i18n.language.startsWith('en') ? enUS : zhCN;

  useEffect(() => {
    safeStorage.set(STORAGE_KEYS.THEME, isDark ? 'dark' : 'light');
    document.documentElement.setAttribute('data-theme', isDark ? 'dark' : 'light');
  }, [isDark]);

  // AntD 表格测量行里的复选框会落在 aria-hidden 容器中，仍然可 Tab 聚焦
  useEffect(() => installMeasureRowFocusGuard(), []);

  return (
    <ConfigProvider
      locale={antdLocale}
      theme={{
        algorithm: isDark ? antTheme.darkAlgorithm : antTheme.defaultAlgorithm,
        token: {
          colorPrimary: colors.primary,
          colorBgContainer: colors.white,
          colorBgLayout: colors.bg,
          colorBorder: colors.border,
          colorText: colors.text,
          colorTextSecondary: colors.textSecondary,
          colorTextTertiary: colors.textTertiary,
          borderRadius: radii.md,
          borderRadiusLG: radii.lg,
          boxShadow: shadows.card,
          fontFamily: 'system-ui, "Segoe UI Variable Text", "Segoe UI", -apple-system, BlinkMacSystemFont, "PingFang SC", "Microsoft YaHei", "Helvetica Neue", Arial, sans-serif',
          fontSize: 15,
          controlHeight: 40,
          controlHeightLG: 48,
          controlHeightSM: 32,
          paddingContentVertical: 16,
          paddingContentHorizontal: 24,
          marginXXS: 4,
          marginXS: 8,
          marginSM: 12,
          marginMD: 16,
          marginLG: 24,
          marginXL: 32,
        },
      }}
    >
      <BrowserRouter>
        <AuthProvider>
          <ErrorBoundary>
            <AnimatedRoutes />
          </ErrorBoundary>
        </AuthProvider>
      </BrowserRouter>
    </ConfigProvider>
  );
};

export default App;
