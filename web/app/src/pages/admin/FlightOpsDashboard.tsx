import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Card,
  Row,
  Col,
  Statistic,
  Table,
  Button,
  DatePicker,
  InputNumber,
  Input,
  Segmented,
  Tag,
  Space,
  Progress,
  message,
  Spin,
  Modal,
  Tabs,
  List,
  Empty,
  Typography,
} from 'antd';
import type { TableRowSelection } from 'antd/es/table/interface';
import {
  GlobalOutlined,
  CheckCircleOutlined,
  ThunderboltOutlined,
  RocketOutlined,
  BarChartOutlined,
  CloudServerOutlined,
  PlayCircleOutlined,
  PlusCircleOutlined,
  LineChartOutlined,
  CheckSquareOutlined,
  CloseCircleOutlined,
  HistoryOutlined,
  DeleteOutlined,
  CopyOutlined,
  ArrowUpOutlined,
  ArrowDownOutlined,
  DownloadOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { useDocumentTitle } from '../../hooks/useDocumentTitle';
import type { TFunction } from 'i18next';
import {
  PieChart,
  Pie,
  Cell,
  Tooltip as ReTooltip,
  Legend,
  ResponsiveContainer,
  ComposedChart,
  Line,
  Bar,
  XAxis,
  YAxis,
  CartesianGrid,
} from 'recharts';
import client from '../../api/client';
import {
  submitFillCoverage,
  getFillCoverageTask,
  cancelFillCoverageTask,
  cancelGenerateTask,
  getCoverageTrend,
  getArchiveStats,
  archiveFlights,
  getAircraftStats,
  type FillCoverageTaskVO,
  type FillCoverageTaskStatus,
  type CoverageTrendVO,
  type ArchiveStatsVO,
  type AircraftStatsItem,
} from '../../api/admin';
import LoadingSpinner from '../../components/LoadingSpinner';
import { logger } from '../../utils/logger';
import { pageItemRender } from '../../utils/pagination';
import styles from './FlightOpsDashboard.module.css';

const POLL_INTERVAL_MS = 3_000;

interface CoverageVO {
  targetRoutes: number;
  coveredRoutes: number;
  coveragePct: number;
  missingSample: Array<{ dep: string; arr: string; recordCount: number }>;
  generatedToday: number;
  newlyCoveredToday: number;
  generatedYesterday?: number;
  newlyCoveredYesterday?: number;
  coveragePctYesterday?: number;
}

interface MissingRouteVO {
  dep: string;
  arr: string;
  recordCount: number;
}

type TaskStatus = 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'SUCCESS' | 'CANCELLED';

interface GenerateTaskVO {
  taskId: string;
  status: TaskStatus;
  total: number;
  processed: number;
  succeeded: number;
  failed: number;
  route?: string;
  errors?: string[];
  createdAt?: string;
  completedAt?: string | null;
}

interface RouteMasterDataQualityVO {
  totalRecords: number;
  uniqueRoutes: number;
  coveredAirports: number;
  sourceQuality: Record<string, number>;
  lastTrainedAt?: string;
  aiServer?: {
    training_data?: Record<string, unknown>;
    models?: Record<string, unknown>;
    errors?: string[];
  };
}

const PIE_COLORS = ['#4F46E5', '#10B981', '#F59E0B', '#EF4444', '#8B5CF6', '#EC4899', '#06B6D4'];

const FILL_COVERAGE_TASK_IDS_KEY = 'flightOps_fillCoverage_taskIds';
const GENERATE_TASK_IDS_KEY = 'flightOps_generate_taskIds';
const MAX_PERSISTED_TASKS = 50;

const loadTaskIds = (key: string): string[] => {
  try {
    const raw = localStorage.getItem(key);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed)) {
      return [...new Set(parsed.filter((id) => typeof id === 'string'))].slice(-MAX_PERSISTED_TASKS);
    }
  } catch {
    // ignore
  }
  return [];
};

const saveTaskIds = (key: string, ids: string[]) => {
  try {
    const unique = [...new Set(ids)].slice(-MAX_PERSISTED_TASKS);
    localStorage.setItem(key, JSON.stringify(unique));
  } catch {
    // ignore (e.g., private mode)
  }
};

const addTaskId = (key: string, id: string) => {
  const ids = loadTaskIds(key);
  if (!ids.includes(id)) {
    saveTaskIds(key, [...ids, id]);
  }
};

// ── Task history (ended tasks) ─────────────────────────────────────────────

type HistoryTask = {
  id: string;
  type: 'fill' | 'generate';
  status: 'SUCCESS' | 'FAILED' | 'COMPLETED';
  startDate?: string;
  endDate?: string;
  maxFlights?: number;
  totalRoutes?: number;
  message?: string;
  createdAt: string;
  finishedAt: string;
};

const FILL_COVERAGE_HISTORY_KEY = 'flightOps_fillCoverage_history';
const GENERATE_HISTORY_KEY = 'flightOps_generate_history';
const MAX_HISTORY_ITEMS = 20;

const loadHistory = (type: 'fill' | 'generate'): HistoryTask[] => {
  const key = type === 'fill' ? FILL_COVERAGE_HISTORY_KEY : GENERATE_HISTORY_KEY;
  try {
    const raw = localStorage.getItem(key);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed)) {
      return parsed.filter(
        (item): item is HistoryTask =>
          item && typeof item.id === 'string' && typeof item.createdAt === 'string',
      );
    }
  } catch {
    // ignore
  }
  return [];
};

const saveHistory = (type: 'fill' | 'generate', history: HistoryTask[]) => {
  const key = type === 'fill' ? FILL_COVERAGE_HISTORY_KEY : GENERATE_HISTORY_KEY;
  try {
    localStorage.setItem(key, JSON.stringify(history.slice(-MAX_HISTORY_ITEMS)));
  } catch {
    // ignore
  }
};

// ── Collapsible error list with copy & filter ──────────────────────────────

const TaskErrorList: React.FC<{ errors: string[]; t: TFunction }> = ({ errors, t }) => {
  const [expanded, setExpanded] = useState(false);
  const [filter, setFilter] = useState('');
  const [copiedIdx, setCopiedIdx] = useState<number | null>(null);

  const filteredErrors = useMemo(() => {
    if (!filter.trim()) return errors;
    const f = filter.toLowerCase();
    return errors.filter((e) => e.toLowerCase().includes(f));
  }, [errors, filter]);

  const displayedErrors = expanded ? filteredErrors : filteredErrors.slice(0, 3);

  const handleCopy = async (text: string, idx: number) => {
    try {
      await navigator.clipboard.writeText(text);
      setCopiedIdx(idx);
      setTimeout(() => setCopiedIdx(null), 2000);
    } catch {
      // ignore
    }
  };

  return (
    <div className={styles.taskErrors}>
      {expanded && errors.length > 3 && (
        <Input
          placeholder={t('admin.flightOps.filterErrors', { defaultValue: '筛选错误...' })}
          allowClear
          size="small"
          value={filter}
          onChange={(e) => setFilter(e.target.value)}
          style={{ marginBottom: 8 }}
        />
      )}
      {displayedErrors.map((err, idx) => (
        <div key={idx} className={styles.taskErrorItem} style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 8 }}>
          <span style={{ flex: 1, wordBreak: 'break-word' }}>{err}</span>
          <Button
            type="link"
            size="small"
            icon={copiedIdx === idx ? <CheckCircleOutlined /> : <CopyOutlined />}
            onClick={() => handleCopy(err, idx)}
            style={{ flexShrink: 0, padding: '0 4px' }}
          />
        </div>
      ))}
      {filteredErrors.length > 3 && (
        <Button
          type="link"
          size="small"
          onClick={() => setExpanded(!expanded)}
          style={{ padding: '4px 0' }}
        >
          {expanded
            ? t('admin.flightOps.collapseErrors', { defaultValue: '收起' })
            : t('admin.flightOps.expandAllErrors', { defaultValue: '展开全部 ({{count}})', count: filteredErrors.length })}
        </Button>
      )}
    </div>
  );
};

// ── Trend tag for KPI comparison ────────────────────────────────────────────

const TrendTag: React.FC<{ today: number; yesterday?: number }> = ({ today, yesterday }) => {
  const { t } = useTranslation();
  if (yesterday === undefined || yesterday === null) return null;
  if (yesterday === 0) {
    if (today === 0) return null;
    return (
      <Tag color="green" style={{ marginLeft: 8, fontSize: 12 }}>
        <ArrowUpOutlined /> {t('admin.flightOps.trendNew', { defaultValue: '新增' })}
      </Tag>
    );
  }
  if (today === yesterday) return null;
  const pct = ((today - yesterday) / yesterday) * 100;
  const isUp = pct > 0;
  const absPct = Math.abs(pct).toFixed(1);
  return (
    <Tag color={isUp ? 'green' : 'red'} style={{ marginLeft: 8, fontSize: 12 }}>
      {isUp ? <ArrowUpOutlined /> : <ArrowDownOutlined />} {absPct}%
    </Tag>
  );
};

const FlightOpsDashboard: React.FC = () => {
  // DEFECT D-12: 本页此前完全没有设置 document.title，浏览器标签停留在默认标题。
  useDocumentTitle('admin.flightOps.pageTitle', '航班运行');
  const { t } = useTranslation();

  // ── Coverage ───────────────────────────────────────────────────────────────
  const [coverage, setCoverage] = useState<CoverageVO | null>(null);
  const [coverageLoading, setCoverageLoading] = useState(false);

  // ── Coverage trend ─────────────────────────────────────────────────────────
  const [coverageTrend, setCoverageTrend] = useState<CoverageTrendVO | null>(null);
  const [coverageTrendLoading, setCoverageTrendLoading] = useState(false);
  const [trendDays, setTrendDays] = useState<number>(7);

  // ── Missing routes ─────────────────────────────────────────────────────────
  const [selectedDate, setSelectedDate] = useState<dayjs.Dayjs>(dayjs());
  const [missingRoutes, setMissingRoutes] = useState<MissingRouteVO[]>([]);
  const [missingTotal, setMissingTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [limit, setLimit] = useState(20);
  const [missingLoading, setMissingLoading] = useState(false);
  const [selectedRowKeys, setSelectedRowKeys] = useState<React.Key[]>([]);
  const [selectedRows, setSelectedRows] = useState<MissingRouteVO[]>([]);
  const [keyword, setKeyword] = useState<string>('');

  // ── Generate tasks ─────────────────────────────────────────────────────────
  const [tasks, setTasks] = useState<GenerateTaskVO[]>([]);
  const [generating, setGenerating] = useState(false);

  // ── Fill coverage ──────────────────────────────────────────────────────────
  const [fillStartDate, setFillStartDate] = useState<dayjs.Dayjs>(dayjs());
  const [fillDays, setFillDays] = useState<number>(7);
  const fillMaxFlightsRef = useRef<number>(10000);
  const [fillSubmitting, setFillSubmitting] = useState(false);
  const [fillTasks, setFillTasks] = useState<FillCoverageTaskVO[]>([]);
  const [cancellingTaskId, setCancellingTaskId] = useState<string | null>(null);
  const [cancellingGenerateTaskId, setCancellingGenerateTaskId] = useState<string | null>(null);

  // ── Data quality ───────────────────────────────────────────────────────────
  const [quality, setQuality] = useState<RouteMasterDataQualityVO | null>(null);
  const [qualityLoading, setQualityLoading] = useState(false);

  // ── Archive ────────────────────────────────────────────────────────────────
  const [archiveStats, setArchiveStats] = useState<ArchiveStatsVO | null>(null);
  const [archiveLoading, setArchiveLoading] = useState(false);
  const [archiving, setArchiving] = useState(false);

  // ── Aircraft stats ─────────────────────────────────────────────────────────
  const [aircraftStatsData, setAircraftStatsData] = useState<AircraftStatsItem[]>([]);
  const [aircraftStatsLoading, setAircraftStatsLoading] = useState(false);

  // ── Task history ───────────────────────────────────────────────────────────
  const [fillHistory, setFillHistory] = useState<HistoryTask[]>([]);
  const [generateHistory, setGenerateHistory] = useState<HistoryTask[]>([]);

  // ── Auto refresh ───────────────────────────────────────────────────────────
  const [autoRefresh, setAutoRefresh] = useState<number>(0); // 0=off, 30/60/300 seconds

  // ── Export missing routes ──────────────────────────────────────────────────
  const [exporting, setExporting] = useState(false);

  const fillTaskParamsRef = useRef<Record<string, { startDate: string; maxFlights: number }>>({});
  const generateTaskParamsRef = useRef<Record<string, { date: string; totalRoutes: number }>>({});

  const appendHistory = useCallback((type: 'fill' | 'generate', task: HistoryTask) => {
    const prev = loadHistory(type);
    if (prev.some((t) => t.id === task.id)) return;
    const next = [...prev, task].slice(-MAX_HISTORY_ITEMS);
    saveHistory(type, next);
    if (type === 'fill') {
      setFillHistory(next);
    } else {
      setGenerateHistory(next);
    }
  }, []);

  const clearHistory = useCallback((type: 'fill' | 'generate') => {
    Modal.confirm({
      title: t('admin.flightOps.confirmClearTitle', { defaultValue: '确认清空历史' }),
      content: t('admin.flightOps.confirmClearContent', {
        defaultValue: '将清空全部{{type}}任务历史记录，是否继续？',
        type:
          type === 'fill'
            ? t('admin.flightOps.fillTaskLabel', { defaultValue: '补齐' })
            : t('admin.flightOps.generateTaskLabel', { defaultValue: '批量生成' }),
      }),
      onOk: () => {
        saveHistory(type, []);
        if (type === 'fill') {
          setFillHistory([]);
        } else {
          setGenerateHistory([]);
        }
      },
    });
  }, [t]);

  useEffect(() => {
    setFillHistory(loadHistory('fill'));
    setGenerateHistory(loadHistory('generate'));
  }, []);

  const fetchCoverage = useCallback(async () => {
    setCoverageLoading(true);
    try {
      const res = await client.get('/api/admin/flight-ops/coverage');
      if (res.data.code === 200) {
        setCoverage((res.data.data as CoverageVO) || null);
      } else {
        message.warning(res.data.message || t('admin.flightOps.fetchCoverageFailed', { defaultValue: '获取覆盖概览失败' }));
      }
    } catch (err) {
      logger.error('Failed to fetch flight ops coverage', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.fetchCoverageFailed', { defaultValue: '获取覆盖概览失败' }));
    } finally {
      setCoverageLoading(false);
    }
  }, [t]);

  const fetchCoverageTrend = useCallback(async () => {
    setCoverageTrendLoading(true);
    try {
      const data = await getCoverageTrend(trendDays);
      setCoverageTrend(data || null);
    } catch (err) {
      logger.error('Failed to fetch coverage trend', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.fetchCoverageTrendFailed', { defaultValue: '获取覆盖趋势失败' }));
    } finally {
      setCoverageTrendLoading(false);
    }
  }, [t, trendDays]);

  const fetchMissingRoutes = useCallback(async () => {
    setMissingLoading(true);
    try {
      const res = await client.get('/api/admin/flight-ops/missing-routes', {
        params: {
          date: selectedDate.format('YYYY-MM-DD'),
          limit,
          page,
          ...(keyword ? { keyword } : {}),
        },
      });
      if (res.data.code === 200) {
        const payload = res.data.data;
        if (Array.isArray(payload)) {
          setMissingRoutes(payload as MissingRouteVO[]);
          setMissingTotal(payload.length);
        } else {
          const list = (payload?.records as MissingRouteVO[]) || (payload?.list as MissingRouteVO[]) || [];
          const total = (payload?.total as number) ?? list.length;
          setMissingRoutes(list);
          setMissingTotal(total);
        }
      } else {
        message.warning(res.data.message || t('admin.flightOps.fetchMissingFailed', { defaultValue: '获取缺失航线失败' }));
      }
    } catch (err) {
      logger.error('Failed to fetch missing routes', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.fetchMissingFailed', { defaultValue: '获取缺失航线失败' }));
    } finally {
      setMissingLoading(false);
    }
  }, [selectedDate, limit, page, keyword, t]);

  const fetchQuality = useCallback(async () => {
    setQualityLoading(true);
    try {
      const res = await client.get('/api/admin/flight-ops/data-quality');
      if (res.data.code === 200) {
        setQuality((res.data.data as RouteMasterDataQualityVO) || null);
      } else {
        message.warning(res.data.message || t('admin.flightOps.fetchQualityFailed', { defaultValue: '获取数据质量失败' }));
      }
    } catch (err) {
      logger.error('Failed to fetch data quality', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.fetchQualityFailed', { defaultValue: '获取数据质量失败' }));
    } finally {
      setQualityLoading(false);
    }
  }, [t]);

  const fetchArchiveStats = useCallback(async () => {
    setArchiveLoading(true);
    try {
      const data = await getArchiveStats();
      setArchiveStats(data);
    } catch (err) {
      logger.error('Failed to fetch archive stats', err instanceof Error ? err : undefined);
    } finally {
      setArchiveLoading(false);
    }
  }, []);

  const handleArchive = useCallback(async () => {
    Modal.confirm({
      title: t('admin.flightOps.confirmArchiveTitle', { defaultValue: '确认归档过期航班' }),
      content: t('admin.flightOps.confirmArchiveContent', {
        defaultValue: '将归档 {{count}} 个已落地超过保留期的航班，是否继续？',
        count: archiveStats?.pendingCount ?? 0,
      }),
      onOk: async () => {
        setArchiving(true);
        try {
          const result = await archiveFlights();
          message.success(
            t('admin.flightOps.archiveSuccess', {
              defaultValue: '归档完成，共归档 {{count}} 个航班',
              count: result.archivedCount,
            }),
          );
          fetchArchiveStats();
          fetchCoverage();
          fetchCoverageTrend();
        } catch (err) {
          logger.error('Failed to archive flights', err instanceof Error ? err : undefined);
          message.error(t('admin.flightOps.archiveFailed', { defaultValue: '归档失败' }));
        } finally {
          setArchiving(false);
        }
      },
    });
  }, [archiveStats, fetchArchiveStats, fetchCoverage, fetchCoverageTrend, t]);

  const fetchAircraftStats = useCallback(async () => {
    setAircraftStatsLoading(true);
    try {
      const data = await getAircraftStats();
      // 按 flight_count 降序排列
      const sorted = [...data].sort((a, b) => (b.flight_count || 0) - (a.flight_count || 0));
      setAircraftStatsData(sorted);
    } catch (err) {
      logger.error('Failed to fetch aircraft stats', err instanceof Error ? err : undefined);
    } finally {
      setAircraftStatsLoading(false);
    }
  }, []);

  useEffect(() => {
    fetchCoverage();
    fetchCoverageTrend();
    fetchQuality();
    fetchArchiveStats();
    fetchAircraftStats();
  }, [fetchCoverage, fetchCoverageTrend, fetchQuality, fetchArchiveStats, fetchAircraftStats]);

  useEffect(() => {
    fetchMissingRoutes();
  }, [fetchMissingRoutes]);

  // Auto-refresh coverage and trend
  useEffect(() => {
    if (autoRefresh <= 0) return;
    const id = setInterval(() => {
      fetchCoverage();
      fetchCoverageTrend();
    }, autoRefresh * 1000);
    return () => clearInterval(id);
  }, [autoRefresh, fetchCoverage, fetchCoverageTrend]);

  const handleExportMissing = useCallback(async () => {
    setExporting(true);
    try {
      const params = new URLSearchParams();
      params.set('date', selectedDate.format('YYYY-MM-DD'));
      if (keyword) {
        params.set('keyword', keyword);
      }
      const res = await fetch(
        `/api/admin/flight-ops/missing-routes/export?${params.toString()}`,
        { credentials: 'include' },
      );
      if (!res.ok) {
        throw new Error(`Export failed: ${res.status}`);
      }
      const blob = await res.blob();
      const url = window.URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `missing-routes-${selectedDate.format('YYYY-MM-DD')}.csv`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      window.URL.revokeObjectURL(url);
      message.success(t('admin.flightOps.exportSuccess', { defaultValue: '导出成功' }));
    } catch (err) {
      logger.error('Failed to export missing routes', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.exportFailed', { defaultValue: '导出失败' }));
    } finally {
      setExporting(false);
    }
  }, [selectedDate, keyword, t]);

  const handleDateChange = useCallback((date: dayjs.Dayjs | null) => {
    if (date) {
      setSelectedDate(date);
      setPage(1);
      setSelectedRowKeys([]);
      setSelectedRows([]);
    }
  }, []);

  const handleGenerate = useCallback(async () => {
    if (selectedRows.length === 0) {
      message.warning(t('admin.flightOps.noRouteSelected', { defaultValue: '请至少选择一条缺失航线' }));
      return;
    }
    const routes = selectedRows.map((r) => `${r.dep}-${r.arr}`);
    const dateStr = selectedDate.format('YYYY-MM-DD');
    Modal.confirm({
      title: t('admin.flightOps.confirmBatchGenerateTitle', { defaultValue: '确认批量生成航班' }),
      content: (
        <Space direction="vertical" size="small">
          <div>
            {t('admin.flightOps.confirmBatchGenerateDate', { defaultValue: '目标日期：{{date}}', date: dateStr })}
          </div>
          <div>
            {t('admin.flightOps.confirmBatchGenerateCount', { defaultValue: '选中航线数：{{count}}', count: routes.length })}
          </div>
          <div>
            {t('admin.flightOps.confirmBatchGenerateContent', {
              defaultValue: '将为选中的 {{count}} 条缺失航线生成航班，是否继续？',
              count: routes.length,
            })}
          </div>
        </Space>
      ),
      onOk: async () => {
        setGenerating(true);
        try {
          const res = await client.post('/api/admin/flight-ops/generate', { routes, date: dateStr });
          if (res.data.code === 200) {
            const result = (res.data.data || {}) as { taskId?: string };
            const taskId = result.taskId;
            if (taskId) {
              generateTaskParamsRef.current[taskId] = {
                date: dateStr,
                totalRoutes: routes.length,
              };
              message.success(
                t('admin.flightOps.generateSubmitted', { defaultValue: '批量生成任务已提交，任务 ID: {{taskId}}', taskId }),
              );
              setTasks((prev) => [
                ...prev,
                {
                  taskId,
                  status: 'PENDING',
                  total: routes.length,
                  processed: 0,
                  succeeded: 0,
                  failed: 0,
                },
              ]);
              addTaskId(GENERATE_TASK_IDS_KEY, taskId);
            } else {
              message.success(t('admin.flightOps.generateSubmittedNoId', { defaultValue: '批量生成任务已提交' }));
            }
            setSelectedRowKeys([]);
            setSelectedRows([]);
          } else {
            message.error(res.data.message || t('admin.flightOps.generateFailed', { defaultValue: '批量生成任务提交失败' }));
          }
        } catch (err) {
          logger.error('Failed to submit generate task', err instanceof Error ? err : undefined);
          message.error(t('admin.flightOps.generateFailed', { defaultValue: '批量生成任务提交失败' }));
        } finally {
          setGenerating(false);
        }
      },
    });
  }, [selectedRows, selectedDate, t]);

  // Poll active tasks every 3 seconds.
  useEffect(() => {
    const activeTaskIds = tasks
      .filter((task) => task.status === 'PENDING' || task.status === 'RUNNING')
      .map((task) => task.taskId);
    if (activeTaskIds.length === 0) return;

    const poll = async () => {
      await Promise.all(
        activeTaskIds.map(async (taskId) => {
          try {
            const res = await client.get(`/api/admin/flight-ops/generate-tasks/${taskId}`);
            if (res.data.code === 200) {
              const updated = res.data.data as GenerateTaskVO;
              setTasks((prev) =>
                prev.map((p) => (p.taskId === updated.taskId ? { ...p, ...updated } : p)),
              );
            }
          } catch (err) {
            logger.error(`Failed to poll task ${taskId}`, err instanceof Error ? err : undefined);
          }
        }),
      );
    };

    const id = setInterval(poll, POLL_INTERVAL_MS);
    return () => clearInterval(id);
  }, [tasks]);

  // Restore persisted generate tasks on mount.
  const hasRestoredGenerateTasks = useRef(false);
  useEffect(() => {
    const restore = async () => {
      const ids = loadTaskIds(GENERATE_TASK_IDS_KEY);
      if (ids.length === 0) {
        hasRestoredGenerateTasks.current = true;
        return;
      }
      const restored = await Promise.all(
        ids.map(async (id) => {
          try {
            const res = await client.get(`/api/admin/flight-ops/generate-tasks/${id}`);
            return res.data.code === 200 ? (res.data.data as GenerateTaskVO) : null;
          } catch {
            return null;
          }
        }),
      );
      setTasks((prev) => {
        const existingIds = new Set(prev.map((t) => t.taskId));
        const newTasks = restored
          .filter((t): t is GenerateTaskVO => t !== null && !existingIds.has(t.taskId))
          .filter((t) => t.status === 'PENDING' || t.status === 'RUNNING');
        return [...prev, ...newTasks];
      });
      hasRestoredGenerateTasks.current = true;
    };
    restore();
  }, []);

  // Persist only active generate task IDs to localStorage.
  useEffect(() => {
    if (!hasRestoredGenerateTasks.current) return;
    const activeIds = tasks
      .filter((t) => t.status === 'PENDING' || t.status === 'RUNNING')
      .map((t) => t.taskId);
    saveTaskIds(GENERATE_TASK_IDS_KEY, activeIds);
  }, [tasks]);

  // Record history once a generate task reaches a terminal state.
  const terminalGenerateStatuses: TaskStatus[] = ['SUCCESS', 'COMPLETED', 'FAILED'];
  const prevGenerateTasksRef = useRef<GenerateTaskVO[]>([]);
  useEffect(() => {
    const prevCompletedIds = new Set(
      prevGenerateTasksRef.current
        .filter((t) => terminalGenerateStatuses.includes(t.status))
        .map((t) => t.taskId),
    );
    const newlyCompleted = tasks.filter(
      (task) =>
        terminalGenerateStatuses.includes(task.status) &&
        !prevCompletedIds.has(task.taskId),
    );
    newlyCompleted.forEach((task) => {
      const params = generateTaskParamsRef.current[task.taskId] || {};
      appendHistory('generate', {
        id: task.taskId,
        type: 'generate',
        status: task.status as HistoryTask['status'],
        startDate: params.date,
        endDate: task.completedAt || undefined,
        totalRoutes: params.totalRoutes,
        message: task.errors && task.errors.length > 0 ? task.errors.join('; ') : undefined,
        createdAt: task.createdAt || new Date().toISOString(),
        finishedAt: new Date().toISOString(),
      });
    });
    prevGenerateTasksRef.current = tasks;
  }, [tasks, appendHistory]);

  const handleSubmitFillCoverage = useCallback(async () => {
    const maxFlights = fillMaxFlightsRef.current;
    if (maxFlights < 1 || maxFlights > 50000) {
      message.error(
        t('admin.flightOps.maxFlightsInvalid', {
          defaultValue: '航班上限必须在 1-50000 之间',
        }),
      );
      return;
    }
    setFillSubmitting(true);
    try {
      const task = await submitFillCoverage({
        startDate: fillStartDate.format('YYYY-MM-DD'),
        days: fillDays,
        maxFlights,
      });
      fillTaskParamsRef.current[task.taskId] = {
        startDate: fillStartDate.format('YYYY-MM-DD'),
        maxFlights,
      };
      message.success(
        t('admin.flightOps.fillSubmitted', { defaultValue: '补齐任务已提交，任务 ID: {{taskId}}', taskId: task.taskId }),
      );
      setFillTasks((prev) => [...prev, task]);
      addTaskId(FILL_COVERAGE_TASK_IDS_KEY, task.taskId);
    } catch (err) {
      logger.error('Failed to submit fill coverage task', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.fillSubmitFailed', { defaultValue: '补齐任务提交失败' }));
    } finally {
      setFillSubmitting(false);
    }
  }, [fillStartDate, fillDays, t]);

  const handleCancelFillCoverage = useCallback(async (taskId: string) => {
    setCancellingTaskId(taskId);
    try {
      await cancelFillCoverageTask(taskId);
      message.success(t('admin.flightOps.cancelSuccess', { defaultValue: '任务已取消' }));
      setFillTasks((prev) =>
        prev.map((p) => (p.taskId === taskId ? { ...p, status: 'CANCELLED' } : p)),
      );
    } catch (err) {
      logger.error('Failed to cancel fill coverage task', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.cancelFailed', { defaultValue: '取消任务失败' }));
    } finally {
      setCancellingTaskId(null);
    }
  }, [t]);

  const handleCancelGenerate = useCallback(async (taskId: string) => {
    setCancellingGenerateTaskId(taskId);
    try {
      await cancelGenerateTask(taskId);
      message.success(t('admin.flightOps.cancelSuccess', { defaultValue: '任务已取消' }));
      setTasks((prev) =>
        prev.map((p) => (p.taskId === taskId ? { ...p, status: 'CANCELLED' as TaskStatus } : p)),
      );
    } catch (err) {
      logger.error('Failed to cancel generate task', err instanceof Error ? err : undefined);
      message.error(t('admin.flightOps.cancelFailed', { defaultValue: '取消任务失败' }));
    } finally {
      setCancellingGenerateTaskId(null);
    }
  }, [t]);

  // Poll active fill coverage tasks every 3 seconds.
  //
  // The dependency is the SET of running task ids (a string), NOT the fillTasks array.
  // poll() calls setFillTasks(prev => prev.map(...)), and .map always returns a NEW array even
  // when nothing changed -- so with [fillTasks] as the dependency the effect retriggered itself
  // after every single poll. While a task was RUNNING the interval never lived long enough to
  // matter: the effect re-ran immediately, poll() fired again, and the browser issued requests
  // as fast as round-trips allowed (times the number of running tasks) instead of once per 3s.
  const runningFillTaskIds = useMemo(
    () =>
      fillTasks
        .filter((task) => task.status === 'RUNNING')
        .map((task) => task.taskId)
        .sort(),
    [fillTasks],
  );
  const runningFillTaskKey = runningFillTaskIds.join(',');

  useEffect(() => {
    if (!runningFillTaskKey) return;
    const taskIds = runningFillTaskKey.split(',');

    const poll = async () => {
      await Promise.all(
        taskIds.map(async (taskId) => {
          try {
            const updated = await getFillCoverageTask(taskId);
            setFillTasks((prev) => {
              const idx = prev.findIndex((p) => p.taskId === updated.taskId);
              if (idx < 0) return prev;
              const merged = { ...prev[idx], ...updated };
              // Preserve the array identity when nothing changed, so a no-op poll cannot
              // cascade into further renders.
              if (JSON.stringify(merged) === JSON.stringify(prev[idx])) return prev;
              const next = prev.slice();
              next[idx] = merged;
              return next;
            });
          } catch (err) {
            logger.error(`Failed to poll fill coverage task ${taskId}`, err instanceof Error ? err : undefined);
          }
        }),
      );
    };

    poll();
    const id = setInterval(poll, POLL_INTERVAL_MS);
    return () => clearInterval(id);
  }, [runningFillTaskKey]);

  // Restore persisted fill coverage tasks on mount.
  const hasRestoredFillTasks = useRef(false);
  useEffect(() => {
    const restore = async () => {
      const ids = loadTaskIds(FILL_COVERAGE_TASK_IDS_KEY);
      if (ids.length === 0) {
        hasRestoredFillTasks.current = true;
        return;
      }
      const restored = await Promise.all(
        ids.map(async (id) => {
          try {
            return await getFillCoverageTask(id);
          } catch {
            return null;
          }
        }),
      );
      setFillTasks((prev) => {
        const existingIds = new Set(prev.map((t) => t.taskId));
        const newTasks = restored
          .filter((t): t is FillCoverageTaskVO => t !== null && !existingIds.has(t.taskId))
          .filter((t) => t.status === 'RUNNING');
        return [...prev, ...newTasks];
      });
      hasRestoredFillTasks.current = true;
    };
    restore();
  }, []);

  // Persist only running fill coverage task IDs to localStorage.
  useEffect(() => {
    if (!hasRestoredFillTasks.current) return;
    const runningIds = fillTasks
      .filter((t) => t.status === 'RUNNING')
      .map((t) => t.taskId);
    saveTaskIds(FILL_COVERAGE_TASK_IDS_KEY, runningIds);
  }, [fillTasks]);

  // Refresh coverage overview and record history once a fill coverage task completes.
  const prevFillTasksRef = useRef<FillCoverageTaskVO[]>([]);
  useEffect(() => {
    const prevCompletedIds = new Set(
      prevFillTasksRef.current
        .filter((t) => t.status === 'SUCCESS' || t.status === 'FAILED')
        .map((t) => t.taskId),
    );
    const newlyCompleted = fillTasks.filter(
      (task) =>
        (task.status === 'SUCCESS' || task.status === 'FAILED') &&
        !prevCompletedIds.has(task.taskId),
    );
    newlyCompleted.forEach((task) => {
      const params = fillTaskParamsRef.current[task.taskId] || {};
      appendHistory('fill', {
        id: task.taskId,
        type: 'fill',
        status: task.status as HistoryTask['status'],
        startDate: params.startDate,
        endDate: task.endTime,
        maxFlights: params.maxFlights,
        message: task.errors && task.errors.length > 0 ? task.errors.join('; ') : undefined,
        createdAt: task.startTime || new Date().toISOString(),
        finishedAt: new Date().toISOString(),
      });
    });
    if (newlyCompleted.length > 0) {
      fetchCoverage();
      fetchCoverageTrend();
    }
    prevFillTasksRef.current = fillTasks;
  }, [fillTasks, fetchCoverage, fetchCoverageTrend, appendHistory]);

  const missingColumns = useMemo(
    () => [
      {
        title: t('admin.flightOps.dep', { defaultValue: '出发机场' }),
        dataIndex: 'dep',
        width: 140,
      },
      {
        title: t('admin.flightOps.arr', { defaultValue: '到达机场' }),
        dataIndex: 'arr',
        width: 140,
      },
      {
        title: t('admin.flightOps.recordCount', { defaultValue: '航线优先级（历史频次）' }),
        dataIndex: 'recordCount',
        width: 180,
      },
    ],
    [t],
  );

  const rowSelection: TableRowSelection<MissingRouteVO> = useMemo(
    () => ({
      selectedRowKeys,
      onChange: (keys: React.Key[], rows: MissingRouteVO[]) => {
        setSelectedRowKeys(keys);
        setSelectedRows(rows);
      },
    }),
    [selectedRowKeys],
  );

  const sourceQualityData = useMemo(() => {
    if (!quality?.sourceQuality) return [];
    return Object.entries(quality.sourceQuality).map(([name, value]) => ({ name, value }));
  }, [quality?.sourceQuality]);

  const aiServerStats = useMemo(() => {
    if (!quality?.aiServer) return null;
    const td = quality.aiServer.training_data || {};
    const models = quality.aiServer.models || {};
    const hmmRoutes = Number(td.hmm_routes ?? models.hmm_routes ?? 0);
    const templateFlights = Number(td.template_flights ?? models.template_flights ?? 0);
    const lastTrained =
      (td.last_trained_at as string) ||
      (models.last_trained_at as string) ||
      quality.lastTrainedAt;
    return { hmmRoutes, templateFlights, lastTrained };
  }, [quality]);

  const getTaskStatusColor = (status: TaskStatus | FillCoverageTaskStatus) => {
    switch (status) {
      case 'COMPLETED':
      case 'SUCCESS':
        return 'success';
      case 'FAILED':
        return 'error';
      case 'RUNNING':
        return 'processing';
      case 'CANCELLED':
        return 'warning';
      default:
        return 'default';
    }
  };

  return (
    <div
      className={styles.container}
      role="region"
      aria-label={t('admin.flightOps.title', { defaultValue: '航班数据运营中心' })}
    >
      <Row justify="end" style={{ marginBottom: 16 }}>
        <Col>
          <Space>
            <span style={{ fontSize: 13, color: '#666' }}>
              {t('admin.flightOps.autoRefresh', { defaultValue: '自动刷新' })}
            </span>
            <Segmented
              value={autoRefresh}
              onChange={(value) => setAutoRefresh(Number(value))}
              options={[
                { label: t('admin.flightOps.off', { defaultValue: '关闭' }), value: 0 },
                { label: '30s', value: 30 },
                { label: '60s', value: 60 },
                { label: '5min', value: 300 },
              ]}
              size="small"
            />
          </Space>
        </Col>
      </Row>
      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={24} sm={12} md={8} lg={4}>
          <Card size="small" className={styles.kpiCard}>
            <Statistic
              title={t('admin.flightOps.targetRoutes', { defaultValue: '目标航线数' })}
              value={coverage?.targetRoutes ?? 0}
              prefix={<GlobalOutlined aria-hidden="true" />}
              loading={coverageLoading && !coverage}
            />
          </Card>
        </Col>
        <Col xs={24} sm={12} md={8} lg={4}>
          <Card size="small" className={styles.kpiCard}>
            <Statistic
              title={t('admin.flightOps.coveredRoutes', { defaultValue: '已覆盖航线数' })}
              value={coverage?.coveredRoutes ?? 0}
              prefix={<CheckCircleOutlined aria-hidden="true" />}
              loading={coverageLoading && !coverage}
            />
          </Card>
        </Col>
        <Col xs={24} sm={12} md={8} lg={4}>
          <Card size="small" className={styles.kpiCard}>
            <Statistic
              title={t('admin.flightOps.coveragePct', { defaultValue: '覆盖率' })}
              value={coverage?.coveragePct ?? 0}
              suffix="%"
              prefix={<BarChartOutlined aria-hidden="true" />}
              loading={coverageLoading && !coverage}
            />
            <TrendTag today={coverage?.coveragePct ?? 0} yesterday={coverage?.coveragePctYesterday} />
          </Card>
        </Col>
        <Col xs={24} sm={12} md={8} lg={4}>
          <Card size="small" className={styles.kpiCard}>
            <Statistic
              title={t('admin.flightOps.generatedToday', { defaultValue: '今日生成航班数' })}
              value={coverage?.generatedToday ?? 0}
              prefix={<RocketOutlined aria-hidden="true" />}
              loading={coverageLoading && !coverage}
            />
            <TrendTag today={coverage?.generatedToday ?? 0} yesterday={coverage?.generatedYesterday} />
          </Card>
        </Col>
        <Col xs={24} sm={12} md={8} lg={4}>
          <Card size="small" className={styles.kpiCard}>
            <Statistic
              title={t('admin.flightOps.newlyCoveredToday', { defaultValue: '今日新增覆盖航线' })}
              value={coverage?.newlyCoveredToday ?? 0}
              prefix={<PlusCircleOutlined aria-hidden="true" />}
              loading={coverageLoading && !coverage}
            />
            <TrendTag today={coverage?.newlyCoveredToday ?? 0} yesterday={coverage?.newlyCoveredYesterday} />
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={24}>
          <Card
            title={
              <Space>
                <PlusCircleOutlined style={{ color: '#f59e0b' }} aria-hidden="true" />
                {t('admin.flightOps.fillCoverage', { defaultValue: '一键补齐缺失航线' })}
              </Space>
            }
            className={styles.sectionCard}
          >
            <Space direction="vertical" size="middle" style={{ width: '100%' }}>
              <Space wrap>
                <DatePicker
                  value={fillStartDate}
                  onChange={(date) => date && setFillStartDate(date)}
                  allowClear={false}
                  aria-label={t('admin.flightOps.startDate', { defaultValue: '开始日期' })}
                />
                <InputNumber
                  min={1}
                  max={30}
                  value={fillDays}
                  onChange={(value) => setFillDays(value ?? 7)}
                  addonBefore={t('admin.flightOps.days', { defaultValue: '天数' })}
                  aria-label={t('admin.flightOps.days', { defaultValue: '天数' })}
                  style={{ width: 140 }}
                />
                <InputNumber
                  min={1}
                  max={50000}
                  precision={0}
                  step={1}
                  defaultValue={10000}
                  aria-label={t('admin.flightOps.maxFlights', { defaultValue: '航班上限' })}
                  onChange={(value) => {
                    if (value == null) {
                      fillMaxFlightsRef.current = 10000;
                      return;
                    }
                    fillMaxFlightsRef.current = Number.isNaN(value) ? 10000 : value;
                  }}
                  addonBefore={t('admin.flightOps.maxFlights', { defaultValue: '航班上限' })}
                  style={{ width: 200 }}
                />
                <Button
                  type="primary"
                  icon={<PlusCircleOutlined />}
                  loading={fillSubmitting}
                  onClick={handleSubmitFillCoverage}
                >
                  {t('admin.flightOps.startFill', { defaultValue: '开始补齐' })}
                </Button>
              </Space>

              {fillTasks.length > 0 && (
                <div className={styles.taskList}>
                  {fillTasks.map((task) => {
                    const percent =
                      task.totalRoutesToProcess > 0
                        ? Math.round((task.processedRoutes / task.totalRoutesToProcess) * 100)
                        : 0;
                    return (
                      <div key={task.taskId} className={styles.taskCard}>
                        <div className={styles.taskHeader}>
                          <span className={styles.taskId}>{task.taskId}</span>
                          <Space>
                            <Tag color={getTaskStatusColor(task.status)}>{task.status}</Tag>
                            {task.status === 'RUNNING' && (
                              <Button
                                size="small"
                                danger
                                loading={cancellingTaskId === task.taskId}
                                onClick={() => handleCancelFillCoverage(task.taskId)}
                              >
                                {t('admin.flightOps.cancelTask', { defaultValue: '取消任务' })}
                              </Button>
                            )}
                          </Space>
                        </div>
                        <Progress
                          percent={percent}
                          status={
                            task.status === 'FAILED'
                              ? 'exception'
                              : task.status === 'SUCCESS'
                              ? 'success'
                              : 'active'
                          }
                          size="small"
                        />
                        <div className={styles.taskStats}>
                          <span>
                            {t('admin.flightOps.processedRoutes', { defaultValue: '已处理航线' })}:{' '}
                            {task.processedRoutes}/{task.totalRoutesToProcess}
                          </span>
                          <span>
                            {t('admin.flightOps.generatedFlights', { defaultValue: '已生成航班' })}:{' '}
                            {task.generatedFlights}
                          </span>
                          <span className={styles.taskFailed}>
                            {t('admin.flightOps.failedRoutes', { defaultValue: '失败航线' })}:{' '}
                            {task.failedRoutes}
                          </span>
                        </div>
                        {task.errors && task.errors.length > 0 && (
                          <TaskErrorList errors={task.errors} t={t} />
                        )}
                      </div>
                    );
                  })}
                </div>
              )}
            </Space>
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={24}>
          <Card
            title={
              <Space>
                <LineChartOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
                {t('admin.flightOps.coverageTrend', { defaultValue: '覆盖趋势（近7天）' })}
              </Space>
            }
            className={styles.sectionCard}
            extra={
              <Segmented
                value={trendDays}
                onChange={(value) => {
                  const days = Number(value);
                  setTrendDays(days);
                }}
                options={[
                  { label: t('admin.flightOps.daysSuffix', { count: 7, defaultValue: '{{count}}天' }), value: 7 },
                  { label: t('admin.flightOps.daysSuffix', { count: 14, defaultValue: '{{count}}天' }), value: 14 },
                  { label: t('admin.flightOps.daysSuffix', { count: 30, defaultValue: '{{count}}天' }), value: 30 },
                  { label: t('admin.flightOps.daysSuffix', { count: 60, defaultValue: '{{count}}天' }), value: 60 },
                  { label: t('admin.flightOps.daysSuffix', { count: 90, defaultValue: '{{count}}天' }), value: 90 },
                ]}
                size="small"
              />
            }
          >
            {coverageTrendLoading && !coverageTrend ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : coverageTrend ? (
              <div className={styles.chartContainer}>
                <ResponsiveContainer width="100%" height={320}>
                  <ComposedChart
                    data={coverageTrend.dates.map((date, idx) => ({
                      date,
                      rate: coverageTrend.coverageRates[idx] ?? 0,
                      newly: coverageTrend.newlyCovered[idx] ?? 0,
                    }))}
                    margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" vertical={false} />
                    <XAxis dataKey="date" tick={{ fontSize: 12 }} />
                    <YAxis
                      yAxisId="left"
                      tick={{ fontSize: 12 }}
                      label={{
                        value: t('admin.flightOps.coverageRate', { defaultValue: '覆盖率（%）' }),
                        angle: -90,
                        position: 'insideLeft',
                        style: { fontSize: 12 },
                      }}
                    />
                    <YAxis
                      yAxisId="right"
                      orientation="right"
                      tick={{ fontSize: 12 }}
                      label={{
                        value: t('admin.flightOps.newlyCovered', { defaultValue: '新增覆盖航线' }),
                        angle: 90,
                        position: 'insideRight',
                        style: { fontSize: 12 },
                      }}
                    />
                    <ReTooltip
                      formatter={(value: unknown, name: unknown) => {
                        const numValue = typeof value === 'number' ? value : Number(value);
                        const key = typeof name === 'string' ? name : '';
                        if (key === 'rate') {
                          return [`${numValue}%`, t('admin.flightOps.coverageRate', { defaultValue: '覆盖率' })];
                        }
                        return [numValue, t('admin.flightOps.newlyCovered', { defaultValue: '新增覆盖航线' })];
                      }}
                    />
                    <Legend
                      formatter={(value: string) =>
                        value === 'rate'
                          ? t('admin.flightOps.coverageRate', { defaultValue: '覆盖率' })
                          : t('admin.flightOps.newlyCovered', { defaultValue: '新增覆盖航线' })
                      }
                    />
                    <Bar
                      yAxisId="right"
                      dataKey="newly"
                      name="newly"
                      fill="#10B981"
                      radius={[4, 4, 0, 0]}
                      barSize={28}
                    />
                    <Line
                      yAxisId="left"
                      type="monotone"
                      dataKey="rate"
                      name="rate"
                      stroke="#4F46E5"
                      strokeWidth={2}
                      dot={{ r: 4, fill: '#4F46E5' }}
                    />
                  </ComposedChart>
                </ResponsiveContainer>
              </div>
            ) : (
              <div className={styles.emptyText}>
                {t('admin.flightOps.noCoverageTrend', { defaultValue: '暂无覆盖趋势数据' })}
              </div>
            )}
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={24}>
          <Card
            title={
              <Space>
                <DeleteOutlined style={{ color: '#ff4d4f' }} aria-hidden="true" />
                {t('admin.flightOps.archiveTitle', { defaultValue: '航班归档管理' })}
              </Space>
            }
            className={styles.sectionCard}
            extra={
              <Button
                type="primary"
                danger
                icon={<DeleteOutlined />}
                loading={archiving}
                disabled={archiveStats?.pendingCount === 0}
                onClick={handleArchive}
              >
                {t('admin.flightOps.archiveNow', { defaultValue: '一键归档' })}
              </Button>
            }
          >
            <Row gutter={[16, 16]}>
              <Col xs={24} sm={8}>
                <Statistic
                  title={t('admin.flightOps.pendingArchive', { defaultValue: '待归档航班数' })}
                  value={archiveStats?.pendingCount ?? 0}
                  loading={archiveLoading}
                  prefix={<DeleteOutlined aria-hidden="true" />}
                />
              </Col>
              <Col xs={24} sm={8}>
                <Statistic
                  title={t('admin.flightOps.archiveCutoff', { defaultValue: '归档截止时间' })}
                  value={
                    archiveStats?.cutoff
                      ? dayjs(archiveStats.cutoff).format('YYYY-MM-DD HH:mm')
                      : '-'
                  }
                  valueStyle={{ fontSize: 16 }}
                />
              </Col>
              <Col xs={24} sm={8}>
                <Statistic
                  title={t('admin.flightOps.retentionDays', { defaultValue: '保留天数' })}
                  value={archiveStats?.retentionDays ?? 7}
                  suffix={t('admin.flightOps.days', { defaultValue: '天' })}
                />
              </Col>
            </Row>
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={24} lg={16}>
          <Card
            title={
              <Space>
                <ThunderboltOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
                {t('admin.flightOps.missingRoutes', { defaultValue: '缺失航线' })}
              </Space>
            }
            className={styles.sectionCard}
            extra={
              <Space>
                <Input.Search
                  placeholder={t('admin.flightOps.searchPlaceholder', { defaultValue: '搜索机场代码' })}
                  allowClear
                  style={{ width: 180 }}
                  onSearch={(value) => {
                    setKeyword(value);
                    setPage(1);
                    setSelectedRowKeys([]);
                    setSelectedRows([]);
                  }}
                />
                <DatePicker
                  value={selectedDate}
                  onChange={handleDateChange}
                  allowClear={false}
                  inputReadOnly
                  aria-label={t('admin.flightOps.date', { defaultValue: '日期' })}
                />
                <Button
                  type="primary"
                  icon={<PlayCircleOutlined />}
                  loading={generating}
                  onClick={handleGenerate}
                >
                  {t('admin.flightOps.batchGenerate', { defaultValue: '批量生成' })}
                </Button>
                <Button
                  icon={<DownloadOutlined />}
                  loading={exporting}
                  onClick={handleExportMissing}
                >
                  {t('admin.flightOps.exportCsv', { defaultValue: '导出 CSV' })}
                </Button>
              </Space>
            }
          >
            {missingLoading && missingRoutes.length === 0 ? (
              <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
            ) : (
              <>
                <Space style={{ marginBottom: 16 }}>
                  <Button
                    icon={<CheckSquareOutlined />}
                    disabled={missingRoutes.length === 0}
                    onClick={() => {
                      setSelectedRowKeys(missingRoutes.map((r) => `${r.dep}-${r.arr}`));
                      setSelectedRows(missingRoutes);
                    }}
                  >
                    {t('admin.flightOps.selectAllCurrentPage', { defaultValue: '全选本页' })}
                  </Button>
                  <Button
                    icon={<CloseCircleOutlined />}
                    disabled={selectedRows.length === 0}
                    onClick={() => {
                      setSelectedRowKeys([]);
                      setSelectedRows([]);
                    }}
                  >
                    {t('admin.flightOps.clearSelection', { defaultValue: '取消选择' })}
                  </Button>
                </Space>
                <Table<MissingRouteVO>
                  dataSource={missingRoutes}
                  rowKey={(r) => `${r.dep}-${r.arr}`}
                  columns={missingColumns}
                  size="small"
                  rowSelection={rowSelection}
                  loading={missingLoading}
                  pagination={{
                    current: page,
                    pageSize: limit,
                    total: missingTotal,
                    showSizeChanger: true,
                    pageSizeOptions: [10, 20, 50],
                    onChange: (p, ps) => {
                      setPage(p);
                      if (ps) setLimit(ps);
                    },
                    itemRender: pageItemRender,
                  }}
                />
              </>
            )}
          </Card>
        </Col>

        <Col xs={24} lg={8}>
          <Card
            title={
              <Space>
                <RocketOutlined style={{ color: '#722ed1' }} aria-hidden="true" />
                {t('admin.flightOps.generateTasks', { defaultValue: '生成任务进度' })}
              </Space>
            }
            className={styles.sectionCard}
          >
            {tasks.length === 0 ? (
              <div className={styles.emptyText}>
                {t('admin.flightOps.noTasks', { defaultValue: '暂无生成任务' })}
              </div>
            ) : (
              <div className={styles.taskList}>
                {tasks.map((task) => {
                  const percent = task.total > 0 ? Math.round((task.processed / task.total) * 100) : 0;
                  return (
                    <div key={task.taskId} className={styles.taskCard}>
                      <div className={styles.taskHeader}>
                        <span className={styles.taskId}>{task.taskId}</span>
                        <Space>
                          <Tag color={getTaskStatusColor(task.status)}>{task.status}</Tag>
                          {(task.status === 'PENDING' || task.status === 'RUNNING') && (
                            <Button
                              size="small"
                              danger
                              loading={cancellingGenerateTaskId === task.taskId}
                              onClick={() => handleCancelGenerate(task.taskId)}
                            >
                              {t('admin.flightOps.cancelTask', { defaultValue: '取消任务' })}
                            </Button>
                          )}
                        </Space>
                      </div>
                      <Progress
                        percent={percent}
                        status={
                          task.status === 'FAILED' || task.status === 'CANCELLED'
                            ? 'exception'
                            : task.status === 'COMPLETED' || task.status === 'SUCCESS'
                            ? 'success'
                            : 'active'
                        }
                        size="small"
                      />
                      <div className={styles.taskStats}>
                        <span>
                          {t('admin.flightOps.processed', { defaultValue: '已处理' })}: {task.processed}/{task.total}
                        </span>
                        <span className={styles.taskSuccess}>
                          {t('admin.flightOps.succeeded', { defaultValue: '成功' })}: {task.succeeded}
                        </span>
                        <span className={styles.taskFailed}>
                          {t('admin.flightOps.failed', { defaultValue: '失败' })}: {task.failed}
                        </span>
                      </div>
                      {task.errors && task.errors.length > 0 && (
                        <div className={styles.taskErrors}>
                          {task.errors.map((err, idx) => (
                            <div key={idx} className={styles.taskErrorItem}>
                              {err}
                            </div>
                          ))}
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        <Col xs={24}>
          <Card
            title={
              <Space>
                <HistoryOutlined style={{ color: '#52c41a' }} aria-hidden="true" />
                {t('admin.flightOps.recentTasks', { defaultValue: '最近任务' })}
              </Space>
            }
            className={styles.sectionCard}
            extra={
              <Button
                size="small"
                danger
                icon={<DeleteOutlined />}
                onClick={() => {
                  Modal.confirm({
                    title: t('admin.flightOps.confirmClearAllTitle', { defaultValue: '确认清空全部历史' }),
                    content: t('admin.flightOps.confirmClearAllContent', {
                      defaultValue: '将清空补齐和批量生成两类全部历史记录，是否继续？',
                    }),
                    onOk: () => {
                      saveHistory('fill', []);
                      saveHistory('generate', []);
                      setFillHistory([]);
                      setGenerateHistory([]);
                    },
                  });
                }}
              >
                {t('admin.flightOps.clearAllHistory', { defaultValue: '清空全部历史' })}
              </Button>
            }
          >
            <Tabs
              items={[
                {
                  key: 'fill',
                  label: t('admin.flightOps.fillHistory', { defaultValue: '补齐任务' }),
                  children: (
                    <>
                      <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 16 }}>
                        <Button size="small" onClick={() => clearHistory('fill')}>
                          {t('admin.flightOps.clearHistory', { defaultValue: '清空历史' })}
                        </Button>
                      </div>
                      <List<HistoryTask>
                        dataSource={fillHistory}
                        locale={{
                          emptyText: (
                            <Empty
                              description={t('admin.flightOps.noHistory', { defaultValue: '暂无历史记录' })}
                            />
                          ),
                        }}
                        renderItem={(item) => (
                          <List.Item>
                            <div style={{ width: '100%' }}>
                              <div
                                style={{
                                  display: 'flex',
                                  justifyContent: 'space-between',
                                  alignItems: 'center',
                                  marginBottom: 8,
                                }}
                              >
                                <Space>
                                  <Tag color="orange">
                                    {t('admin.flightOps.fillTaskLabel', { defaultValue: '补齐' })}
                                  </Tag>
                                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                    {dayjs(item.finishedAt).format('YYYY-MM-DD HH:mm:ss')}
                                  </Typography.Text>
                                </Space>
                                <Tag color={getTaskStatusColor(item.status)}>{item.status}</Tag>
                              </div>
                              <div style={{ marginBottom: 8 }}>
                                <Typography.Text strong>{item.id}</Typography.Text>
                              </div>
                              <Space size="middle" style={{ marginBottom: 8 }}>
                                {item.startDate && (
                                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                    {t('admin.flightOps.dateLabel', { defaultValue: '日期' })}: {item.startDate}
                                  </Typography.Text>
                                )}
                                {item.maxFlights !== undefined && (
                                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                    {t('admin.flightOps.maxFlightsLabel', { defaultValue: '航班上限' })}:{' '}
                                    {item.maxFlights}
                                  </Typography.Text>
                                )}
                              </Space>
                              {item.message && (
                                <div>
                                  <Typography.Text type="danger" style={{ fontSize: 12 }}>
                                    {item.message}
                                  </Typography.Text>
                                </div>
                              )}
                            </div>
                          </List.Item>
                        )}
                      />
                    </>
                  ),
                },
                {
                  key: 'generate',
                  label: t('admin.flightOps.generateHistory', { defaultValue: '批量生成' }),
                  children: (
                    <>
                      <div style={{ display: 'flex', justifyContent: 'flex-end', marginBottom: 16 }}>
                        <Button size="small" onClick={() => clearHistory('generate')}>
                          {t('admin.flightOps.clearHistory', { defaultValue: '清空历史' })}
                        </Button>
                      </div>
                      <List<HistoryTask>
                        dataSource={generateHistory}
                        locale={{
                          emptyText: (
                            <Empty
                              description={t('admin.flightOps.noHistory', { defaultValue: '暂无历史记录' })}
                            />
                          ),
                        }}
                        renderItem={(item) => (
                          <List.Item>
                            <div style={{ width: '100%' }}>
                              <div
                                style={{
                                  display: 'flex',
                                  justifyContent: 'space-between',
                                  alignItems: 'center',
                                  marginBottom: 8,
                                }}
                              >
                                <Space>
                                  <Tag color="purple">
                                    {t('admin.flightOps.generateTaskLabel', { defaultValue: '批量生成' })}
                                  </Tag>
                                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                    {dayjs(item.finishedAt).format('YYYY-MM-DD HH:mm:ss')}
                                  </Typography.Text>
                                </Space>
                                <Tag color={getTaskStatusColor(item.status)}>{item.status}</Tag>
                              </div>
                              <div style={{ marginBottom: 8 }}>
                                <Typography.Text strong>{item.id}</Typography.Text>
                              </div>
                              <Space size="middle" style={{ marginBottom: 8 }}>
                                {item.startDate && (
                                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                    {t('admin.flightOps.dateLabel', { defaultValue: '日期' })}: {item.startDate}
                                  </Typography.Text>
                                )}
                                {item.totalRoutes !== undefined && (
                                  <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                                    {t('admin.flightOps.routeCountLabel', { defaultValue: '航线数' })}:{' '}
                                    {item.totalRoutes}
                                  </Typography.Text>
                                )}
                              </Space>
                              {item.message && (
                                <div>
                                  <Typography.Text type="danger" style={{ fontSize: 12 }}>
                                    {item.message}
                                  </Typography.Text>
                                </div>
                              )}
                            </div>
                          </List.Item>
                        )}
                      />
                    </>
                  ),
                },
              ]}
            />
          </Card>
        </Col>
      </Row>

      <Row gutter={[16, 16]}>
        <Col xs={24} lg={12}>
          <Card
            title={
              <Space>
                <CloudServerOutlined style={{ color: '#13c2c2' }} aria-hidden="true" />
                {t('admin.flightOps.dataQuality', { defaultValue: '数据质量面板' })}
              </Space>
            }
            className={styles.sectionCard}
          >
            {qualityLoading && !quality ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : quality ? (
              <>
                <Row gutter={[16, 16]}>
                  <Col xs={24} sm={8}>
                    <Statistic
                      title={t('admin.flightOps.totalRecords', { defaultValue: '总记录数' })}
                      value={quality.totalRecords}
                    />
                  </Col>
                  <Col xs={24} sm={8}>
                    <Statistic
                      title={t('admin.flightOps.uniqueRoutes', { defaultValue: '航线数' })}
                      value={quality.uniqueRoutes}
                    />
                  </Col>
                  <Col xs={24} sm={8}>
                    <Statistic
                      title={t('admin.flightOps.coveredAirports', { defaultValue: '机场数' })}
                      value={quality.coveredAirports}
                    />
                  </Col>
                </Row>
                <div className={styles.qualityBlock}>
                  <div className={styles.blockTitle}>
                    {t('admin.flightOps.sourceQuality', { defaultValue: 'source_quality 分布' })}
                  </div>
                  {sourceQualityData.length > 0 ? (
                    <>
                      <div className={styles.tagRow}>
                        {sourceQualityData.map((item) => (
                          <Tag key={item.name} color="blue">
                            {item.name}: {item.value}
                          </Tag>
                        ))}
                      </div>
                      <div className={styles.chartContainer}>
                        <ResponsiveContainer width="100%" height={240}>
                          <PieChart>
                            <Pie
                              data={sourceQualityData}
                              dataKey="value"
                              nameKey="name"
                              cx="50%"
                              cy="60%"
                              innerRadius={50}
                              outerRadius={80}
                              paddingAngle={2}
                            >
                              {sourceQualityData.map((entry, index) => (
                                <Cell key={`cell-${entry.name}`} fill={PIE_COLORS[index % PIE_COLORS.length]} />
                              ))}
                            </Pie>
                            <ReTooltip />
                            <Legend verticalAlign="top" height={36} />
                          </PieChart>
                        </ResponsiveContainer>
                      </div>
                    </>
                  ) : (
                    <div className={styles.emptyText}>
                      {t('admin.flightOps.noSourceQuality', { defaultValue: '暂无 source_quality 数据' })}
                    </div>
                  )}
                </div>
                <div className={styles.qualityBlock}>
                  <div className={styles.blockTitle}>
                    {t('admin.flightOps.aircraftDist', { defaultValue: '机型分布统计' })}
                  </div>
                  {aircraftStatsLoading ? (
                    <Spin size="large" className={styles.centerSpin} />
                  ) : aircraftStatsData.length > 0 ? (
                    <div className={styles.chartContainer}>
                      <ResponsiveContainer width="100%" height={280}>
                        <ComposedChart
                          data={aircraftStatsData}
                          margin={{ top: 16, right: 16, bottom: 8, left: 8 }}
                        >
                          <CartesianGrid strokeDasharray="3 3" vertical={false} />
                          <XAxis dataKey="code" tick={{ fontSize: 12 }} />
                          <YAxis tick={{ fontSize: 12 }} />
                          <ReTooltip
                            formatter={(value: unknown) => {
                              const numValue = typeof value === 'number' ? value : Number(value);
                              return [numValue, t('admin.flightOps.flightCount', { defaultValue: '航班数' })];
                            }}
                          />
                          <Bar
                            dataKey="flight_count"
                            name="flight_count"
                            fill="#4F46E5"
                            radius={[4, 4, 0, 0]}
                            barSize={24}
                          />
                        </ComposedChart>
                      </ResponsiveContainer>
                    </div>
                  ) : (
                    <div className={styles.emptyText}>
                      {t('admin.flightOps.noAircraftStats', { defaultValue: '暂无机型分布数据' })}
                    </div>
                  )}
                </div>
              </>
            ) : (
              <div className={styles.emptyText}>
                {t('admin.flightOps.noQualityData', { defaultValue: '暂无数据质量信息' })}
              </div>
            )}
          </Card>
        </Col>

        <Col xs={24} lg={12}>
          <Card
            title={
              <Space>
                <CloudServerOutlined style={{ color: '#fa8c16' }} aria-hidden="true" />
                {t('admin.flightOps.aiServerStats', { defaultValue: 'AI Server 模型统计' })}
              </Space>
            }
            className={styles.sectionCard}
          >
            {qualityLoading && !quality ? (
              <Spin size="large" className={styles.centerSpin} />
            ) : aiServerStats ? (
              <Row gutter={[16, 16]}>
                <Col xs={24} sm={8}>
                  <Statistic
                    title={t('admin.flightOps.hmmRoutes', { defaultValue: 'HMM 航线数' })}
                    value={aiServerStats.hmmRoutes}
                  />
                </Col>
                <Col xs={24} sm={8}>
                  <Statistic
                    title={t('admin.flightOps.templateFlights', { defaultValue: '模板航班数' })}
                    value={aiServerStats.templateFlights}
                  />
                </Col>
                <Col xs={24} sm={8}>
                  <Statistic
                    title={t('admin.flightOps.lastTrainedAt', { defaultValue: '最近训练时间' })}
                    value={
                      aiServerStats.lastTrained
                        ? dayjs(aiServerStats.lastTrained).format('YYYY-MM-DD HH:mm')
                        : '-'
                    }
                    valueStyle={{ fontSize: 16 }}
                  />
                </Col>
              </Row>
            ) : (
              <div className={styles.emptyText}>
                {t('admin.flightOps.noAiServerData', { defaultValue: '暂无 AI Server 数据' })}
              </div>
            )}
          </Card>
        </Col>
      </Row>
    </div>
  );
};

export default FlightOpsDashboard;
