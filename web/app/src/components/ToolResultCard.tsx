import React, { useState } from 'react';
import { Card, Tag, Button, Empty } from 'antd';
import { useNavigate } from 'react-router-dom';
import { motion, AnimatePresence } from 'framer-motion';
import { useTranslation } from 'react-i18next';

interface ToolResultCardProps {
  tool: string;
  output: unknown;
  collapsed?: boolean;
  onToggle?: () => void;
}

interface FlightItem {
  flight_no?: string;
  airline?: string;
  dep_time?: string;
  arr_time?: string;
  economy_price?: number | string;
  [key: string]: unknown;
}

interface FlightListOutput {
  flights?: FlightItem[];
  from?: string;
  to?: string;
  date?: string;
  [key: string]: unknown;
}

interface OrderItem {
  order_no?: string;
  flight_no?: string;
  dep_code?: string;
  arr_code?: string;
  status?: string;
  total_amount?: number | string;
  [key: string]: unknown;
}

interface OrderListOutput {
  orders?: OrderItem[];
  [key: string]: unknown;
}

interface MemberInfoOutput {
  level?: string;
  points?: number | string;
  benefits?: string[];
  [key: string]: unknown;
}

interface FlightStatusOutput {
  flight_no?: string;
  status?: string;
  gate?: string;
  dep_time?: string;
  arr_time?: string;
  [key: string]: unknown;
}

const memberLevelColor: Record<string, string> = {
  gold: 'gold',
  silver: 'default',
  bronze: 'orange',
  金: 'gold',
  银: 'default',
  铜: 'orange',
  金卡: 'gold',
  银卡: 'default',
  铜卡: 'orange',
};

const flightStatusColor: Record<string, string> = {
  on_time: 'green',
  delayed: 'orange',
  cancelled: 'red',
  boarding: 'blue',
  departed: 'green',
  arrived: 'green',
  准点: 'green',
  延误: 'orange',
  取消: 'red',
  登机中: 'blue',
  已起飞: 'green',
  已到达: 'green',
};

const orderStatusColor: Record<string, string> = {
  confirmed: 'green',
  pending: 'orange',
  cancelled: 'red',
  refunded: 'red',
  changed: 'blue',
  已确认: 'green',
  待支付: 'orange',
  已取消: 'red',
  已退票: 'red',
  已改签: 'blue',
};

function getMemberColor(level?: string): string {
  if (!level) return 'default';
  const lower = String(level).toLowerCase();
  return memberLevelColor[lower] || memberLevelColor[level] || 'blue';
}

function getFlightStatusColor(status?: string): string {
  if (!status) return 'default';
  const lower = String(status).toLowerCase();
  return flightStatusColor[lower] || flightStatusColor[status] || 'blue';
}

function getOrderStatusColor(status?: string): string {
  if (!status) return 'default';
  const lower = String(status).toLowerCase();
  return orderStatusColor[lower] || orderStatusColor[status] || 'blue';
}

const cardStyle: React.CSSProperties = {
  marginTop: 8,
  borderRadius: 12,
  background: 'rgba(255, 255, 255, 0.72)',
  border: '1px solid rgba(79, 70, 229, 0.12)',
  boxShadow: '0 2px 8px rgba(0, 0, 0, 0.04)',
  fontSize: 13,
};

const cardBodyStyle: React.CSSProperties = {
  padding: '10px 12px',
};

const rowStyle: React.CSSProperties = {
  display: 'flex',
  alignItems: 'center',
  justifyContent: 'space-between',
  gap: 8,
  padding: '6px 0',
  borderBottom: '1px solid rgba(0, 0, 0, 0.04)',
};

const FlightListCard: React.FC<{ output: unknown; navigate: ReturnType<typeof useNavigate> }> = ({ output, navigate }) => {
  const { t } = useTranslation();
  const data = output as FlightListOutput;
  const flights = Array.isArray(data?.flights) ? data.flights : [];
  if (flights.length === 0) return <Empty description={t('toolResult.noFlightData', { defaultValue: '无航班数据' })} imageStyle={{ height: 40 }} />;

  const visible = flights.slice(0, 5);
  const from = data?.from;
  const to = data?.to;
  const date = data?.date;

  const buildSearchUrl = (): string => {
    const params = new URLSearchParams();
    if (from) params.set('from', from);
    if (to) params.set('to', to);
    if (date) params.set('date', date);
    const qs = params.toString();
    return qs ? `/search?${qs}` : '/search';
  };

  return (
    <Card size="small" style={cardStyle} bodyStyle={cardBodyStyle}>
      <div style={{ marginBottom: 6, color: '#475569', fontWeight: 600 }}>
        {t('toolResult.flightResults', { count: flights.length, defaultValue: '✈️ 航班结果（共 {{count}} 条）' })}
      </div>
      {visible.map((f, idx) => (
        <div key={idx} style={rowStyle}>
          <div style={{ flex: 1, minWidth: 0 }}>
            <div style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap' }}>
              <Tag color="blue">{f.flight_no || '-'}</Tag>
              <span style={{ color: '#475569' }}>{f.airline || ''}</span>
            </div>
            <div style={{ fontSize: 12, color: '#64748b', marginTop: 2 }}>
              {f.dep_time || '--'} → {f.arr_time || '--'}
            </div>
          </div>
          <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 4 }}>
            {f.economy_price !== undefined && (
              <span style={{ color: '#DC2626', fontWeight: 600 }}>¥{f.economy_price}</span>
            )}
            <Button
              type="primary"
              size="small"
              style={{ borderRadius: 9999, fontSize: 12 }}
              onClick={() => navigate(buildSearchUrl())}
            >
              {t('toolResult.book', { defaultValue: '预订' })}
            </Button>
          </div>
        </div>
      ))}
      {flights.length > 5 && (
        <div
          style={{ marginTop: 6, fontSize: 12, color: '#4F46E5', cursor: 'pointer' }}
          onClick={() => navigate(buildSearchUrl())}
          onKeyDown={(e) => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault();
              navigate(buildSearchUrl());
            }
          }}
          role="button"
          tabIndex={0}
        >
          {t('toolResult.viewAll', { count: flights.length, defaultValue: '查看全部 {{count}} 条 →' })}
        </div>
      )}
    </Card>
  );
};

const OrderDetailCard: React.FC<{ output: unknown; navigate: ReturnType<typeof useNavigate> }> = ({ output, navigate }) => {
  const { t } = useTranslation();
  const data = output as OrderListOutput;
  const orders = Array.isArray(data?.orders) ? data.orders : [];
  if (orders.length === 0) return <Empty description={t('toolResult.noOrderData', { defaultValue: '无订单数据' })} imageStyle={{ height: 40 }} />;

  return (
    <Card size="small" style={cardStyle} bodyStyle={cardBodyStyle}>
      <div style={{ marginBottom: 6, color: '#475569', fontWeight: 600 }}>
        {t('toolResult.orderResults', { count: orders.length, defaultValue: '📋 订单结果（共 {{count}} 条）' })}
      </div>
      {orders.map((o, idx) => (
        <div key={idx} style={rowStyle}>
          <div style={{ flex: 1, minWidth: 0 }}>
            <div style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap' }}>
              <Tag color="blue">{o.order_no || '-'}</Tag>
              <span style={{ color: '#475569' }}>{o.flight_no || ''}</span>
            </div>
            <div style={{ fontSize: 12, color: '#64748b', marginTop: 2 }}>
              {(o.dep_code || '--')} → {(o.arr_code || '--')}
              {o.status && <Tag color={getOrderStatusColor(o.status)} style={{ marginLeft: 6 }}>{o.status}</Tag>}
            </div>
          </div>
          <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'flex-end', gap: 4 }}>
            {o.total_amount !== undefined && (
              <span style={{ color: '#DC2626', fontWeight: 600 }}>¥{o.total_amount}</span>
            )}
            <Button
              size="small"
              style={{ borderRadius: 9999, fontSize: 12 }}
              onClick={() => navigate(`/orders?id=${encodeURIComponent(o.order_no || '')}`)}
            >
              {t('toolResult.viewDetail', { defaultValue: '查看详情' })}
            </Button>
          </div>
        </div>
      ))}
    </Card>
  );
};

const MemberInfoCard: React.FC<{ output: unknown }> = ({ output }) => {
  const { t } = useTranslation();
  const data = output as MemberInfoOutput;
  if (!data || (data.level === undefined && data.points === undefined && !Array.isArray(data.benefits))) {
    return <Empty description={t('toolResult.noMemberData', { defaultValue: '无会员数据' })} imageStyle={{ height: 40 }} />;
  }
  return (
    <Card size="small" style={cardStyle} bodyStyle={cardBodyStyle}>
      <div style={{ marginBottom: 6, color: '#475569', fontWeight: 600 }}>{t('toolResult.memberInfo', { defaultValue: '👤 会员信息' })}</div>
      <div style={rowStyle}>
        <span style={{ color: '#64748b' }}>{t('toolResult.level', { defaultValue: '等级' })}</span>
        <Tag color={getMemberColor(data.level)}>{data.level || '-'}</Tag>
      </div>
      <div style={rowStyle}>
        <span style={{ color: '#64748b' }}>{t('toolResult.points', { defaultValue: '积分' })}</span>
        <span style={{ fontWeight: 600, color: '#4F46E5' }}>{data.points ?? '-'}</span>
      </div>
      {Array.isArray(data.benefits) && data.benefits.length > 0 && (
        <div style={{ padding: '6px 0 0' }}>
          <div style={{ color: '#64748b', marginBottom: 4 }}>{t('toolResult.benefits', { defaultValue: '权益' })}</div>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            {data.benefits.map((b, i) => (
              <Tag key={i} color="geekblue">{b}</Tag>
            ))}
          </div>
        </div>
      )}
    </Card>
  );
};

const FlightStatusCard: React.FC<{ output: unknown }> = ({ output }) => {
  const { t } = useTranslation();
  const data = output as FlightStatusOutput;
  if (!data || !data.flight_no) return <Empty description={t('toolResult.noFlightStatusData', { defaultValue: '无航班状态数据' })} imageStyle={{ height: 40 }} />;
  return (
    <Card size="small" style={cardStyle} bodyStyle={cardBodyStyle}>
      <div style={{ marginBottom: 6, color: '#475569', fontWeight: 600 }}>{t('toolResult.flightStatus', { defaultValue: '🛫 航班状态' })}</div>
      <div style={rowStyle}>
        <span style={{ color: '#64748b' }}>{t('toolResult.flightNo', { defaultValue: '航班号' })}</span>
        <Tag color="blue">{data.flight_no}</Tag>
      </div>
      <div style={rowStyle}>
        <span style={{ color: '#64748b' }}>{t('toolResult.status', { defaultValue: '状态' })}</span>
        <Tag color={getFlightStatusColor(data.status)}>{data.status || '-'}</Tag>
      </div>
      {data.gate && (
        <div style={rowStyle}>
          <span style={{ color: '#64748b' }}>{t('toolResult.gate', { defaultValue: '登机口' })}</span>
          <span style={{ fontWeight: 600 }}>{data.gate}</span>
        </div>
      )}
      <div style={rowStyle}>
        <span style={{ color: '#64748b' }}>{t('toolResult.departureArrivalTime', { defaultValue: '起降时间' })}</span>
        <span style={{ fontSize: 12 }}>{data.dep_time || '--'} → {data.arr_time || '--'}</span>
      </div>
    </Card>
  );
};

const GenericToolCard: React.FC<{ output: unknown }> = ({ output }) => {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);
  const fullText = (() => {
    try {
      return JSON.stringify(output, null, 2);
    } catch {
      return String(output);
    }
  })();
  const preview = fullText.slice(0, 200);

  return (
    <Card size="small" style={cardStyle} bodyStyle={cardBodyStyle}>
      <div style={{ marginBottom: 6, color: '#475569', fontWeight: 600 }}>{t('toolResult.toolResult', { defaultValue: '🔧 工具结果' })}</div>
      <pre
        style={{
          margin: 0,
          whiteSpace: 'pre-wrap',
          wordBreak: 'break-word',
          fontSize: 12,
          color: '#475569',
          maxHeight: expanded ? 'none' : 80,
          overflow: 'hidden',
        }}
      >
        {expanded ? fullText : preview}
        {!expanded && fullText.length > 200 && '...'}
      </pre>
      {fullText.length > 200 && (
        <Button
          type="link"
          size="small"
          style={{ padding: '4px 0 0', fontSize: 12, height: 'auto' }}
          onClick={() => setExpanded((v) => !v)}
        >
          {expanded ? t('toolResult.collapse', { defaultValue: '收起' }) : t('toolResult.expandAll', { defaultValue: '展开全部' })}
        </Button>
      )}
    </Card>
  );
};

const cardMotionVariants = {
  hidden: { opacity: 0, y: 8, scale: 0.96 },
  visible: {
    opacity: 1,
    y: 0,
    scale: 1,
    transition: { type: 'spring' as const, stiffness: 350, damping: 25 },
  },
  exit: {
    opacity: 0,
    scale: 0.96,
    transition: { duration: 0.15 },
  },
};

const ToolResultCard: React.FC<ToolResultCardProps> = ({ tool, output }) => {
  const navigate = useNavigate();

  if (!output || typeof output !== 'object') return null;

  let inner: React.ReactNode;
  switch (tool) {
    case 'search_flights':
      inner = <FlightListCard output={output} navigate={navigate} />;
      break;
    case 'get_my_orders':
    case 'get_order_detail':
      inner = <OrderDetailCard output={output} navigate={navigate} />;
      break;
    case 'get_member_info':
      inner = <MemberInfoCard output={output} />;
      break;
    case 'get_flight_info':
    case 'get_flight_status':
      inner = <FlightStatusCard output={output} />;
      break;
    default:
      inner = <GenericToolCard output={output} />;
  }

  return (
    <AnimatePresence>
      <motion.div
        variants={cardMotionVariants}
        initial="hidden"
        animate="visible"
        exit="exit"
      >
        {inner}
      </motion.div>
    </AnimatePresence>
  );
};

export default ToolResultCard;
