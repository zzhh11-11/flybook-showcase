import React, { useState, useEffect } from 'react';
import {
  Card,
  Form,
  InputNumber,
  Select,
  DatePicker,
  Button,
  Space,
  List,
  Tag,
  Switch,
  message,
  Modal,
  Alert,
  Statistic,
  Typography,
} from 'antd';
import {
  BellOutlined,
  DeleteOutlined,
  PlusOutlined,
  DollarOutlined,
  CalendarOutlined,
  AimOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import { logger } from '../utils/logger';
import LoadingSpinner from '../components/LoadingSpinner';
import EmptyState from '../components/EmptyState';
import { formatPageTitle } from '../hooks/useDocumentTitle';
import styles from './PriceAlertsPage.module.css';

const { RangePicker } = DatePicker;
const { Option } = Select;
const { Text, Paragraph } = Typography;

const PRICE_ALERTS_KEY = 'price_alerts';

/**
 * Price Alert Types
 */
interface PriceAlert {
  id: number;
  userId: number;
  departure: string;
  arrival: string;
  departureAirport: string;
  arrivalAirport: string;
  targetPrice: number;
  dateFrom: string;
  dateTo: string;
  notifyEmail: boolean;
  notifyApp: boolean;
  status: 'ACTIVE' | 'PAUSED' | 'TRIGGERED' | 'EXPIRED';
  createdAt: string;
  lastCheckAt?: string;
  lowestPrice?: number;
  triggeredAt?: string;
}

/**
 * Price Calendar Page with Alert Feature
 */
const PriceAlertsPage: React.FC = () => {
  const { t } = useTranslation();
  const [loading, setLoading] = useState(false);
  const [alerts, setAlerts] = useState<PriceAlert[]>([]);
  const [modalVisible, setModalVisible] = useState(false);
  const [form] = Form.useForm();

  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签一直显示
  // index.html 的默认标题「航班查询与机票预订系统」，与其它页的
  // 「xxx - FlyBook」格式不一致。
  useEffect(() => {
    document.title = formatPageTitle(t('priceAlert.pageTitle', { defaultValue: '价格提醒' }));
  }, [t]);

  useEffect(() => {
    fetchAlerts();
  }, []);

  const fetchAlerts = async () => {
    setLoading(true);
    try {
      const raw = localStorage.getItem(PRICE_ALERTS_KEY);
      const data: PriceAlert[] = raw ? JSON.parse(raw) : [];
      setAlerts(data);
    } catch (error) {
      logger.error('Failed to fetch price alerts', error instanceof Error ? error : undefined);
    } finally {
      setLoading(false);
    }
  };

  const persistAlerts = (list: PriceAlert[]) => {
    localStorage.setItem(PRICE_ALERTS_KEY, JSON.stringify(list));
    setAlerts(list);
  };

  const handleCreateAlert = async () => {
    try {
      const values = await form.validateFields();
      const newAlert: PriceAlert = {
        id: Date.now(),
        userId: 0,
        departure: values.departure,
        arrival: values.arrival,
        departureAirport: values.departure,
        arrivalAirport: values.arrival,
        targetPrice: values.targetPrice,
        dateFrom: values.dateRange[0].format('YYYY-MM-DD'),
        dateTo: values.dateRange[1].format('YYYY-MM-DD'),
        notifyEmail: values.notifyEmail ?? true,
        notifyApp: values.notifyApp ?? true,
        status: 'ACTIVE',
        createdAt: new Date().toISOString(),
      };

      persistAlerts([newAlert, ...alerts]);
      message.success(t('priceAlert.createSuccess'));
      setModalVisible(false);
      form.resetFields();
    } catch (error) {
      logger.error('Failed to create price alert', error instanceof Error ? error : undefined);
    }
  };

  const handleDeleteAlert = async (id: number) => {
    persistAlerts(alerts.filter(a => a.id !== id));
    message.success(t('priceAlert.deleteSuccess'));
  };

  const handleToggleAlert = async (id: number, enabled: boolean) => {
    const updated = alerts.map(a =>
      a.id === id ? { ...a, status: (enabled ? 'ACTIVE' : 'PAUSED') as PriceAlert['status'] } : a
    );
    persistAlerts(updated);
    message.success(enabled ? t('priceAlert.enableSuccess') : t('priceAlert.pauseSuccess'));
  };

  const getStatusColor = (status: PriceAlert['status']) => {
    const colors: Record<string, string> = {
      ACTIVE: 'green',
      PAUSED: 'default',
      TRIGGERED: 'gold',
      EXPIRED: 'red',
    };
    return colors[status] || 'default';
  };

  const getStatusText = (status: PriceAlert['status']) => {
    const texts: Record<string, string> = {
      ACTIVE: t('priceAlert.statusActive'),
      PAUSED: t('priceAlert.statusPaused'),
      TRIGGERED: t('priceAlert.statusTriggered'),
      EXPIRED: t('priceAlert.statusExpired'),
    };
    return texts[status] || status;
  };

  return (
    <div className={`${styles.page} price-alerts-page`}>
      <div className={styles.pageHeader}>
        <div className={styles.pageHeaderText}>
          <span className={styles.kicker}>{t('priceAlert.pageTitle', { defaultValue: '价格提醒' })}</span>
          <h1 className={styles.pageTitle}>{t('priceAlert.pageTitle', { defaultValue: '价格提醒' })}</h1>
          <p className={styles.subtitle}>
            {t('priceAlert.pageSubtitle', { defaultValue: '设定目标价，降价即通知' })}
          </p>
        </div>
      </div>

      <div className={styles.statsGrid}>
        <Card className={styles.statCard}>
          <Statistic
            title={t('priceAlert.activeAlerts')}
            value={alerts.filter((a) => a.status === 'ACTIVE').length}
            prefix={<BellOutlined />}
            valueStyle={{ color: '#047857' }}
            className={styles.statValue}
          />
        </Card>
        <Card className={styles.statCard}>
          <Statistic
            title={t('priceAlert.triggeredAlerts')}
            value={alerts.filter((a) => a.status === 'TRIGGERED').length}
            prefix={<DollarOutlined />}
            valueStyle={{ color: '#B45309' }}
            className={styles.statValue}
          />
        </Card>
        <Card className={styles.statCard}>
          <Statistic
            title={t('priceAlert.totalSavings')}
            value={alerts
              .filter((a) => a.status === 'TRIGGERED')
              .reduce((sum, a) => sum + (a.targetPrice - (a.lowestPrice || a.targetPrice)), 0)}
            prefix="¥"
            suffix="+"
            valueStyle={{ color: '#4F46E5' }}
            className={styles.statValue}
          />
        </Card>
      </div>

      <Card
        className={styles.mainCard}
        title={
          <Space>
            <BellOutlined style={{ color: '#4F46E5' }} />
            <span>{t('priceAlert.title')}</span>
          </Space>
        }
        extra={
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setModalVisible(true)}>
            {t('priceAlert.createAlert')}
          </Button>
        }
      >
        <Alert
          className={styles.featureAlert}
          type="info"
          showIcon
          icon={<AimOutlined />}
          message={t('priceAlert.featureTitle')}
          description={t('priceAlert.featureDesc')}
          style={{ marginBottom: 16 }}
        />

        {loading ? (
          <LoadingSpinner tip={t('common.loading')} />
        ) : alerts.length === 0 ? (
          <EmptyState
            icon={<BellOutlined />}
            title={t('priceAlert.emptyTitle')}
            description={t('priceAlert.emptyDesc')}
            actionText={t('priceAlert.createAlert')}
            onAction={() => setModalVisible(true)}
          />
        ) : (
          <List
            className={styles.list}
            dataSource={alerts}
            renderItem={(alert) => (
              <List.Item
                key={alert.id}
                actions={[
                  <Switch
                    key="toggle"
                    checked={alert.status === 'ACTIVE'}
                    onChange={(checked) => handleToggleAlert(alert.id, checked)}
                    checkedChildren={t('priceAlert.enable')}
                    unCheckedChildren={t('priceAlert.pause')}
                  />,
                  <Button
                    key="delete"
                    type="text"
                    danger
                    icon={<DeleteOutlined />}
                    onClick={() => handleDeleteAlert(alert.id)}
                  />,
                ]}
              >
                <List.Item.Meta
                  avatar={
                    <Tag color={getStatusColor(alert.status)} style={{ marginTop: 4 }}>
                      {getStatusText(alert.status)}
                    </Tag>
                  }
                  title={
                    <Space>
                      <AimOutlined />
                      <Text strong>
                        {alert.departureAirport} → {alert.arrivalAirport}
                      </Text>
                      <Tag color="blue">
                        <DollarOutlined /> {t('priceAlert.targetPrice', { price: alert.targetPrice })}
                      </Tag>
                    </Space>
                  }
                  description={
                    <Space direction="vertical" size="small">
                      <Space>
                        <CalendarOutlined />
                        <Text type="secondary">
                          {dayjs(alert.dateFrom).format('MM/DD')} - {dayjs(alert.dateTo).format('MM/DD')}
                        </Text>
                      </Space>
                      <Space>
                        {alert.notifyEmail && <Tag>{t('priceAlert.notifyEmail')}</Tag>}
                        {alert.notifyApp && <Tag>{t('priceAlert.notifyApp')}</Tag>}
                        {alert.lowestPrice && (
                          <Tag color="green">
                            {t('priceAlert.lowestPrice', { price: alert.lowestPrice })}
                          </Tag>
                        )}
                      </Space>
                      <Text type="secondary" style={{ fontSize: 12 }}>
                        {t('priceAlert.createdAt', { date: dayjs(alert.createdAt).format('YYYY-MM-DD HH:mm') })}
                        {alert.lastCheckAt && t('priceAlert.lastCheck', { time: dayjs(alert.lastCheckAt).format('HH:mm') })}
                      </Text>
                    </Space>
                  }
                />
              </List.Item>
            )}
          />
        )}
      </Card>

      <Modal
        title={t('priceAlert.createAlertTitle')}
        open={modalVisible}
        onOk={handleCreateAlert}
        onCancel={() => {
          setModalVisible(false);
          form.resetFields();
        }}
        okText={t('common.create')}
        cancelText={t('common.cancel')}
        width={500}
      >
        <Form form={form} layout="vertical">
          <Space style={{ width: '100%' }} size="middle">
            <Form.Item
              name="departure"
              label={t('priceAlert.departure')}
              rules={[{ required: true, message: t('priceAlert.departureRequired') }]}
              style={{ flex: 1 }}
            >
              <Select showSearch placeholder={t('priceAlert.departurePlaceholder')} filterOption={(input, option) =>
                (option?.children as unknown as string)?.toLowerCase().includes(input.toLowerCase())
              }>
                <Option value="PEK">{t('priceAlert.airportPEK')}</Option>
                <Option value="PVG">{t('priceAlert.airportPVG')}</Option>
                <Option value="CAN">{t('priceAlert.airportCAN')}</Option>
                <Option value="SZX">{t('priceAlert.airportSZX')}</Option>
                <Option value="CTU">{t('priceAlert.airportCTU')}</Option>
                <Option value="HGH">{t('priceAlert.airportHGH')}</Option>
              </Select>
            </Form.Item>

            <Form.Item
              name="arrival"
              label={t('priceAlert.arrival')}
              rules={[{ required: true, message: t('priceAlert.arrivalRequired') }]}
              style={{ flex: 1 }}
            >
              <Select showSearch placeholder={t('priceAlert.arrivalPlaceholder')} filterOption={(input, option) =>
                (option?.children as unknown as string)?.toLowerCase().includes(input.toLowerCase())
              }>
                <Option value="PEK">{t('priceAlert.airportPEK')}</Option>
                <Option value="PVG">{t('priceAlert.airportPVG')}</Option>
                <Option value="CAN">{t('priceAlert.airportCAN')}</Option>
                <Option value="SZX">{t('priceAlert.airportSZX')}</Option>
                <Option value="CTU">{t('priceAlert.airportCTU')}</Option>
                <Option value="HGH">{t('priceAlert.airportHGH')}</Option>
              </Select>
            </Form.Item>
          </Space>

          <Form.Item
            name="targetPrice"
            label={t('priceAlert.targetPriceLabel')}
            rules={[{ required: true, message: t('priceAlert.targetPriceRequired') }, { type: 'number', min: 100, message: t('priceAlert.minPriceError') }]}
            extra={t('priceAlert.targetPriceHint')}
          >
            <InputNumber prefix="¥" placeholder={t('priceAlert.targetPricePlaceholder')} min={100} max={50000} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item
            name="dateRange"
            label={t('priceAlert.dateRange')}
            rules={[{ required: true, message: t('priceAlert.dateRangeRequired') }]}
          >
            <RangePicker
              style={{ width: '100%' }}
              placeholder={[t('priceAlert.dateStartPlaceholder'), t('priceAlert.dateEndPlaceholder')]}
              disabledDate={(current) => current && current < dayjs().endOf('day')}
            />
          </Form.Item>

          <Paragraph type="secondary" style={{ marginBottom: 8 }}>
            {t('priceAlert.notificationMethod')}
          </Paragraph>

          <Space>
            <Form.Item name="notifyEmail" valuePropName="checked" initialValue={true} noStyle>
              <Switch checkedChildren={t('priceAlert.email')} unCheckedChildren={t('priceAlert.email')} />
            </Form.Item>
            <Form.Item name="notifyApp" valuePropName="checked" initialValue={true} noStyle>
              <Switch checkedChildren={t('priceAlert.app')} unCheckedChildren={t('priceAlert.app')} />
            </Form.Item>
          </Space>
        </Form>
      </Modal>
    </div>
  );
};

export default PriceAlertsPage;