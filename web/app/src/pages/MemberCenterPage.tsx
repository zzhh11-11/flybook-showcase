import React, { useState, useEffect, useMemo } from 'react';
import {
  Card,
  Progress,
  Tag,
  Typography,
  Button,
  Table,
  Modal,
  Form,
  Input,
  InputNumber,
  Alert,
  Select,
  message,
} from 'antd';
import {
  CrownOutlined,
  GiftOutlined,
  DollarOutlined,
  ShoppingOutlined,
  CoffeeOutlined,
  StarOutlined,
  PercentageOutlined,
  CalendarOutlined,
  CheckCircleOutlined,
  LockOutlined,
  TrophyOutlined,
  RocketOutlined,
  FireOutlined,
  WalletOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useAuth } from '../contexts/AuthContext';
import client from '../api/client';
import { getMemberConfig, MemberLevelConfig } from '../api/member';
import { exchangeItemNameEn, exchangeItemDescriptionEn, mileageDescriptionEn } from '../utils/memberLabels';
import dayjs from 'dayjs';
import { logger } from '../utils/logger';
import LoadingSpinner from '../components/LoadingSpinner';
import EmptyState from '../components/EmptyState';
import styles from './MemberCenterPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Title, Text } = Typography;

/**
 * Membership Level Types
 */
type MemberLevel = 'BRONZE' | 'SILVER' | 'GOLD' | 'PLATINUM';

interface MemberInfo {
  memberLevel: MemberLevel;
  miles: number;
  totalMiles: number;
  discountRate: number;
  freeChange: boolean;
  freeRefund: boolean;
  loungeAccess: boolean;
  priorityBoarding: boolean;
  extraBaggage: number;
  milesToNextLevel: number;
  nextLevelName: string | null;
  nextLevelMiles: number;
  yearlyMiles: number;
  yearlyFlights: number;
}

interface MileageRecord {
  id: number;
  type: 'EARN' | 'REDEEM' | 'EXPIRE';
  description: string;
  miles: number;
  createdAt: string;
  orderNo?: string;
}

interface ExchangeItem {
  id: number;
  name: string;
  milesRequired: number;
  stock: number;
  category: string;
  description: string;
}

interface LevelBenefit {
  key: string;
  params?: Record<string, number | string>;
}

interface LevelConfig {
  nameKey: string;
  color: string;
  icon: React.ReactElement;
  minMiles: number;
  benefits: LevelBenefit[];
}

/**
 * Level Configuration
 * 色值同时用于图标与航线节点（非文字），并保持 4 个等级彼此可区分：
 * 铂金与白银原本同为 #64748B，视觉上无法区分。
 */
const LEVEL_CONFIG: Record<MemberLevel, LevelConfig> = {
  BRONZE: {
    nameKey: 'member.level.bronze',
    color: '#A16207',
    icon: <StarOutlined />,
    minMiles: 0,
    benefits: [
      { key: 'member.benefit.discount', params: { rate: 0 } },
      { key: 'member.benefit.priorityService' },
    ],
  },
  SILVER: {
    nameKey: 'member.level.silver',
    color: '#475569',
    icon: <StarOutlined />,
    minMiles: 1000,
    benefits: [
      { key: 'member.benefit.discount', params: { rate: 3 } },
      { key: 'member.benefit.priorityService' },
    ],
  },
  GOLD: {
    nameKey: 'member.level.gold',
    color: '#B45309',
    icon: <CrownOutlined />,
    minMiles: 5000,
    benefits: [
      { key: 'member.benefit.discount', params: { rate: 8 } },
      { key: 'member.benefit.extraBaggage', params: { kg: 10 } },
      { key: 'member.benefit.lounge' },
      { key: 'member.benefit.priorityBoarding' },
    ],
  },
  PLATINUM: {
    nameKey: 'member.level.platinum',
    color: '#1E293B',
    icon: <CrownOutlined />,
    minMiles: 20000,
    benefits: [
      { key: 'member.benefit.discount', params: { rate: 12 } },
      { key: 'member.benefit.freeChangeUnlimited' },
      { key: 'member.benefit.extraBaggage', params: { kg: 20 } },
      { key: 'member.benefit.lounge' },
      { key: 'member.benefit.priorityBoarding' },
      { key: 'member.benefit.oneToOneService' },
      { key: 'member.benefit.birthdayGift' },
    ],
  },
};

const LEVEL_ORDER: MemberLevel[] = ['BRONZE', 'SILVER', 'GOLD', 'PLATINUM'];

/**
 * Member Center Page
 */
const MemberCenterPage: React.FC = () => {
  const { t, i18n } = useTranslation();
  const isEn = (i18n.language || '').toLowerCase().startsWith('en');
  const { user } = useAuth();
  const [loading, setLoading] = useState(true);
  const [memberInfo, setMemberInfo] = useState<MemberInfo | null>(null);
  const [mileageRecords, setMileageRecords] = useState<MileageRecord[]>([]);
  const [mileagePage, setMileagePage] = useState({ current: 1, pageSize: 20, total: 0 });
  const [exchangeItems, setExchangeItems] = useState<ExchangeItem[]>([]);
  const [exchangeModalVisible, setExchangeModalVisible] = useState(false);
  const [selectedItem, setSelectedItem] = useState<ExchangeItem | null>(null);
  const [levelConfigMap, setLevelConfigMap] = useState<Record<string, MemberLevelConfig>>({});
  const [exchangeForm] = Form.useForm();

  useEffect(() => {
    document.title = formatPageTitle(t('member.pageTitle'));
  }, [t]);

  useEffect(() => {
    fetchMemberInfo();
    fetchMileageRecords();
    fetchExchangeItems();
  }, []);

  useEffect(() => {
    getMemberConfig().then((res) => {
      if (res.code === 200 && res.data) {
        const map: Record<string, MemberLevelConfig> = {};
        res.data.forEach((c) => { map[c.level] = c; });
        setLevelConfigMap(map);
      }
    }).catch((err) => logger.error('Failed to fetch member config', err instanceof Error ? err : undefined));
  }, []);

  const fetchMemberInfo = async () => {
    setLoading(true);
    try {
      const response = await client.get('/api/user/member');
      if (response.data.code === 200) {
        setMemberInfo(response.data.data);
      }
    } catch (error) {
      logger.error('Failed to fetch member info', error instanceof Error ? error : undefined);
    } finally {
      setLoading(false);
    }
  };

  const fetchMileageRecords = async (page = 1, size = 20) => {
    try {
      const response = await client.get('/api/user/mileage/records', {
        params: { page, size },
      });
      if (response.data.code === 200) {
        const data = response.data.data;
        setMileageRecords(data.records || []);
        setMileagePage({ current: data.current, pageSize: data.size, total: data.total });
      }
    } catch (error) {
      logger.error('Failed to fetch mileage records', error instanceof Error ? error : undefined);
    }
  };

  const fetchExchangeItems = async () => {
    try {
      const response = await client.get('/api/member/exchange-items');
      if (response.data.code === 200) {
        setExchangeItems(response.data.data || []);
      }
    } catch (error) {
      logger.error('Failed to fetch exchange items', error instanceof Error ? error : undefined);
    }
  };

  const handleExchange = async () => {
    try {
      const values = await exchangeForm.validateFields();
      const response = await client.post('/api/member/exchange', {
        itemId: values.itemId,
        quantity: values.quantity,
        address: values.address,
      });
      if (response.data.code === 200) {
        message.success(t('member.exchange.success'));
        setExchangeModalVisible(false);
        exchangeForm.resetFields();
        fetchMemberInfo();
        fetchMileageRecords();
      } else {
        message.error(response.data.message || t('member.exchange.failed'));
      }
    } catch (error: unknown) {
      logger.error('Exchange failed', error instanceof Error ? error : undefined);
      const err = error as { response?: { data?: { message?: string; data?: { message?: string } } } } | null | undefined;
      const msg = err?.response?.data?.message || err?.response?.data?.data?.message || t('member.exchange.failed');
      message.error(msg);
    }
  };

  const currentLevel = memberInfo?.memberLevel || 'BRONZE';
  const currentLevelConfig = LEVEL_CONFIG[currentLevel] || LEVEL_CONFIG.BRONZE;
  const levelColor = currentLevelConfig.color;

  // 会员号按常旅客卡习惯重新分组：整段 UUID 既难读也不像卡号
  const memberNo = useMemo(() => {
    const raw = (user?.publicId || 'VIP000001').replace(/-/g, '').toUpperCase();
    const body = raw.slice(0, 8);
    return `FB-${body.slice(0, 4)}-${body.slice(4, 8)}`;
  }, [user?.publicId]);

  const getThreshold = (level: MemberLevel) =>
    levelConfigMap[level]?.threshold ?? LEVEL_CONFIG[level].minMiles;

  const progressInfo = useMemo(() => {
    if (!memberInfo) {
      return { percent: 0, nextMiles: 0, isMaxLevel: false };
    }
    const currentIndex = LEVEL_ORDER.indexOf(memberInfo.memberLevel);
    const isMaxLevel = currentIndex === LEVEL_ORDER.length - 1;
    const nextLevelKey = isMaxLevel ? null : LEVEL_ORDER[currentIndex + 1];
    const nextMiles = isMaxLevel ? 0 : Math.max(0, memberInfo.milesToNextLevel);
    let percent = 100;
    if (!isMaxLevel && nextLevelKey) {
      const nextThreshold = getThreshold(nextLevelKey);
      const currentThreshold = getThreshold(memberInfo.memberLevel);
      const range = nextThreshold - currentThreshold;
      const current = memberInfo.totalMiles - currentThreshold;
      percent = range > 0 ? Math.min(100, Math.max(0, (current / range) * 100)) : 100;
    }
    return { percent, nextMiles, isMaxLevel, nextLevelKey };
  }, [memberInfo, levelConfigMap]);

  const roadmapFillPercent = useMemo(() => {
    if (!memberInfo) return 0;
    const currentIndex = LEVEL_ORDER.indexOf(memberInfo.memberLevel);
    if (currentIndex === LEVEL_ORDER.length - 1) return 100;
    return (currentIndex / (LEVEL_ORDER.length - 1)) * 100 + (progressInfo.percent / (LEVEL_ORDER.length - 1));
  }, [memberInfo, progressInfo.percent]);

  const columns = [
    {
      title: t('member.mileageRecords.typeLabel'),
      dataIndex: 'type',
      key: 'type',
      render: (type: string) => {
        const typeMap: Record<string, { color: string; key: string }> = {
          EARN: { color: 'green', key: 'member.mileageRecords.type.earn' },
          REDEEM: { color: 'blue', key: 'member.mileageRecords.type.redeem' },
          EXPIRE: { color: 'red', key: 'member.mileageRecords.type.expire' },
        };
        const config = typeMap[type] || { color: 'default', key: '' };
        return <Tag color={config.color}>{config.key ? t(config.key) : type}</Tag>;
      },
    },
    {
      title: t('member.mileageRecords.description'),
      dataIndex: 'description',
      key: 'description',
      ellipsis: true,
      render: (v: string) => (isEn ? mileageDescriptionEn(v) : v),
    },
    {
      title: t('member.mileageRecords.miles'),
      dataIndex: 'miles',
      key: 'miles',
      render: (miles: number, record: MileageRecord) => (
        <Text strong className={record.type === 'EARN' ? styles.milesIn : record.type === 'EXPIRE' ? styles.milesOut : styles.milesNet}>
          {record.type === 'EARN' ? '+' : '-'}{miles.toLocaleString()}
        </Text>
      ),
    },
    {
      title: t('member.mileageRecords.time'),
      dataIndex: 'createdAt',
      key: 'createdAt',
      render: (date: string) => dayjs(date).format('YYYY-MM-DD HH:mm'),
    },
  ];

  if (loading) {
    return (
      <div className={styles.loadingWrap}>
        <LoadingSpinner tip={t('member.loadingTip')} />
      </div>
    );
  }

  return (
    <div className={styles.page}>
      {/* Level Hero Card */}
      <Card className={styles.heroCard} data-tier={currentLevel}>
        <div className={styles.heroMain}>
          <div className={styles.levelBadge} aria-hidden="true">
            <span className={styles.levelBadgeIcon}>
              {React.cloneElement(currentLevelConfig.icon, { style: { fontSize: 'inherit' } })}
            </span>
            <span className={styles.levelBadgeCode}>{currentLevel}</span>
          </div>
          <div className={styles.heroInfo}>
            <span className={styles.heroKicker}>FLYBOOK · MEMBER</span>
            <Title level={2} className={styles.levelName}>{t(currentLevelConfig.nameKey)}</Title>
            <Text className={styles.memberNo}>
              {t('member.memberNo', { id: memberNo })}
            </Text>
            <div className={styles.levelProgressWrap}>
              <div className={styles.progressHeader}>
                <span className={styles.progressLabel}>
                  {progressInfo.isMaxLevel
                    ? t('member.maxLevelReached')
                    : t('member.milesToNextLabel', { miles: progressInfo.nextMiles.toLocaleString() })}
                </span>
                <span className={styles.progressValue}>{Math.round(progressInfo.percent)}%</span>
              </div>
              <Progress
                percent={Math.round(progressInfo.percent)}
                showInfo={false}
                aria-label={t('member.levelProgressAria', { percent: Math.round(progressInfo.percent) })}
                className={styles.progressBar}
              />
            </div>
          </div>
        </div>

        <div className={styles.statsGrid}>
          <div className={styles.statCard}>
            <span className={styles.statLabel}><GiftOutlined aria-hidden="true" /> {t('member.totalMiles')}</span>
            <span className={styles.statValue}>{(memberInfo?.totalMiles || 0).toLocaleString()}</span>
          </div>
          <div className={styles.statCard}>
            <span className={styles.statLabel}><WalletOutlined aria-hidden="true" /> {t('member.availableMiles')}</span>
            <span className={styles.statValue}>{(memberInfo?.miles || 0).toLocaleString()}</span>
          </div>
          <div className={styles.statCard}>
            <span className={styles.statLabel}><CalendarOutlined aria-hidden="true" /> {t('member.yearlyMiles')}</span>
            <span className={styles.statValue}>{(memberInfo?.yearlyMiles || 0).toLocaleString()}</span>
          </div>
        </div>
      </Card>

      {/* Level Roadmap */}
      <Card
        className={styles.roadmapCard}
        title={<span><RocketOutlined style={{ color: levelColor }} /> {t('member.levelPrivileges')}</span>}
      >
        <div className={styles.roadmap}>
          <div className={styles.roadmapTrack}>
            <div
              className={styles.roadmapFill}
              style={{ width: `${roadmapFillPercent}%`, color: levelColor }}
            />
          </div>
          {LEVEL_ORDER.map((level, index) => {
            const config = LEVEL_CONFIG[level];
            const currentIndex = LEVEL_ORDER.indexOf(currentLevel);
            const isActive = level === currentLevel;
            const isPast = index < currentIndex;
            return (
              <div key={level} className={styles.roadmapStep}>
                <div
                  className={`${styles.stepDot} ${isActive ? styles.stepDotActive : ''} ${isPast ? styles.stepDotPast : ''}`}
                  style={{ color: isActive || isPast ? config.color : undefined }}
                  aria-hidden="true"
                >
                  {isPast ? <CheckCircleOutlined /> : React.cloneElement(config.icon, { style: { fontSize: 'inherit' } })}
                </div>
                <div className={styles.stepName}>{t(config.nameKey)}</div>
                <div className={styles.stepMiles}>{getThreshold(level).toLocaleString()} {t('member.miles')}</div>
              </div>
            );
          })}
        </div>
      </Card>

      {/* Benefits */}
      <Card
        className={styles.benefitsCard}
        title={<span><TrophyOutlined style={{ color: levelColor }} /> {t('member.memberBenefits')}</span>}
      >
        <div className={styles.benefitGrid}>
          <div className={styles.benefitItem}>
            <div className={styles.benefitIcon} data-tone="accent">
              <PercentageOutlined aria-hidden="true" />
            </div>
            <div className={styles.benefitValue}>{((memberInfo?.discountRate || 0) * 100).toFixed(0)}%</div>
            <div className={styles.benefitLabel}>{t('member.discountLabel')}</div>
          </div>
          <div className={styles.benefitItem}>
            <div className={styles.benefitIcon} data-tone={memberInfo?.freeChange ? 'on' : 'off'}>
              {memberInfo?.freeChange ? <CheckCircleOutlined aria-hidden="true" /> : <LockOutlined aria-hidden="true" />}
            </div>
            <div className={styles.benefitValue}>
              {memberInfo?.freeChange ? t('member.freeChangeAvailable') : t('member.freeChangeUnavailable')}
            </div>
            <div className={styles.benefitLabel}>{t('member.freeChangeLabel')}</div>
          </div>
          <div className={styles.benefitItem}>
            <div className={styles.benefitIcon} data-tone={memberInfo?.loungeAccess ? 'on' : 'off'}>
              {memberInfo?.loungeAccess ? <CoffeeOutlined aria-hidden="true" /> : <LockOutlined aria-hidden="true" />}
            </div>
            <div className={styles.benefitValue}>
              {memberInfo?.loungeAccess ? t('member.loungeAvailable') : t('member.loungeUnavailable')}
            </div>
            <div className={styles.benefitLabel}>{t('member.loungeLabel')}</div>
          </div>
          <div className={styles.benefitItem}>
            <div className={styles.benefitIcon} data-tone="accent">
              <GiftOutlined aria-hidden="true" />
            </div>
            <div className={styles.benefitValue}>+{memberInfo?.extraBaggage || 0}kg</div>
            <div className={styles.benefitLabel}>{t('member.baggageLabel')}</div>
          </div>
        </div>

        <div className={styles.privilegeTitle}>
          <FireOutlined aria-hidden="true" />
          {t('member.currentPrivileges')}
        </div>
        <div className={styles.privilegeList}>
          {currentLevelConfig.benefits.map((benefit, index) => (
            <Tag
              key={index}
              icon={<CheckCircleOutlined />}
              className={styles.privilegeTag}
            >
              {t(benefit.key, benefit.params)}
            </Tag>
          ))}
        </div>
      </Card>

      {/* Miles Exchange */}
      <Card
        className={styles.exchangeCard}
        title={<span><ShoppingOutlined style={{ color: '#F59E0B' }} /> {t('member.exchange.title')}</span>}
        extra={
          <Button type="link" onClick={() => setExchangeModalVisible(true)}>
            {t('member.exchange.allProducts')}
          </Button>
        }
      >
        {exchangeItems.length === 0 ? (
          <EmptyState
            icon={<ShoppingOutlined />}
            title={t('member.exchange.emptyTitle')}
            description={t('member.exchange.emptyDesc')}
          />
        ) : (
          <div className={styles.exchangeGrid}>
            {exchangeItems.slice(0, 4).map((item) => (
              <Card
                key={item.id}
                className={styles.exchangeItem}
                styles={{ body: { padding: 0 } }}
              >
                <div className={styles.exchangeCover}>
                  <GiftOutlined aria-hidden="true" />
                </div>
                <div className={styles.exchangeBody}>
                  <div className={styles.exchangeName} title={item.name}>{isEn ? exchangeItemNameEn(item.category, item.name) : item.name}</div>
                  <div className={styles.exchangeDesc}>{isEn ? exchangeItemDescriptionEn(item.category, item.description) : item.description}</div>
                  <div className={styles.exchangeMiles}>
                    <FireOutlined aria-hidden="true" />
                    {t('member.exchange.miles', { miles: item.milesRequired.toLocaleString() })}
                  </div>
                  <Button
                    type="primary"
                    size="small"
                    className={styles.exchangeBtn}
                    disabled={(memberInfo?.miles || 0) < item.milesRequired}
                    onClick={() => {
                      setSelectedItem(item);
                      exchangeForm.setFieldsValue({ itemId: item.id });
                      setExchangeModalVisible(true);
                    }}
                  >
                    {t('member.exchange.exchange')}
                  </Button>
                </div>
              </Card>
            ))}
          </div>
        )}
      </Card>

      {/* Mileage History */}
      <Card
        className={styles.recordsCard}
        title={<span><DollarOutlined style={{ color: levelColor }} /> {t('member.mileageRecords.title')}</span>}
      >
        <Table
          className={styles.recordsTable}
          columns={columns}
          dataSource={mileageRecords}
          rowKey="id"
          pagination={{
            current: mileagePage.current,
            pageSize: mileagePage.pageSize,
            total: mileagePage.total,
            onChange: (page, size) => fetchMileageRecords(page, size),
            // 页码默认渲染为无 href 的 <a>，会被判定为不可抓取链接；改用 button
            itemRender: (page, type, originalElement) =>
              type === 'page'
                ? <button type="button" className={styles.pageBtn}>{page}</button>
                : originalElement,
          }}
          size="small"
          locale={{
            emptyText: (
              <EmptyState
                icon={<DollarOutlined />}
                title={t('member.mileageRecords.emptyTitle')}
                description={t('member.mileageRecords.emptyDesc')}
              />
            ),
          }}
        />
      </Card>

      {/* Exchange Modal */}
      <Modal
        title={t('member.exchange.modalTitle')}
        open={exchangeModalVisible}
        onCancel={() => {
          setExchangeModalVisible(false);
          setSelectedItem(null);
          exchangeForm.resetFields();
        }}
        onOk={handleExchange}
        okText={t('member.exchange.confirm')}
        cancelText={t('common.cancel')}
      >
        {selectedItem && (
          <Alert
            type="info"
            message={t('member.exchange.notice')}
            description={t('member.exchange.needMiles', {
              // The locale key interpolates {{miles}}; passing only `required`
              // left the raw placeholder visible to users ("需要 {{miles}} 里程").
              miles: selectedItem.milesRequired.toLocaleString(),
              current: (memberInfo?.miles || 0).toLocaleString(),
            })}
            style={{ marginBottom: 16 }}
          />
        )}
        <Form form={exchangeForm} layout="vertical">
          <Form.Item label={t('member.exchange.selectProduct')} name="itemId" rules={[{ required: true, message: t('member.exchange.selectProduct') }]}>
            <Select placeholder={t('member.exchange.selectProduct')}>
              {exchangeItems.map((item) => (
                <Select.Option key={item.id} value={item.id}>
                  {t('member.exchange.itemOption', { name: item.name, miles: item.milesRequired })}
                </Select.Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item label={t('member.exchange.quantity')} name="quantity" initialValue={1} rules={[{ required: true }]}>
            <InputNumber min={1} max={5} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item label={t('member.exchange.address')} name="address" rules={[{ required: true, message: t('member.exchange.addressRequired') }]}>
            <Input.TextArea rows={2} placeholder={t('member.exchange.addressPlaceholder')} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
};

export default MemberCenterPage;
