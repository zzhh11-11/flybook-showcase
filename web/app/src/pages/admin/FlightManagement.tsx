import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Card,
  Table,
  Form,
  Input,
  Select,
  DatePicker,
  Button,
  Tag,
  Space,
  Modal,
  message,
  Typography,
  Popconfirm,
  InputNumber,
  Switch,
  Alert,
} from 'antd';
import {
  ReloadOutlined,
  FileSearchOutlined,
  PlusOutlined,
  EditOutlined,
  DeleteOutlined,
  RocketOutlined,
  DownloadOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import {
  AdminFlightVO,
  FlightCreateRequest,
  FlightSearchQuery,
  FlightStatus,
  FlightDeletionConflict,
  AdminAircraftVO,
  getAllAircraft,
  getAdminFlights,
  createAdminFlight,
  updateAdminFlight,
  updateAdminFlightStatus,
  deleteAdminFlight,
} from '../../api/admin';
import { getAirports, AirportInfo } from '../../api/airports';
import client from '../../api/client';
import LoadingSpinner from '../../components/LoadingSpinner';
import { usePersistedFilters } from '../../hooks/usePersistedFilters';
import { logger } from '../../utils/logger';
import { useEntityLocalization } from '../../hooks/useEntityLocalization';
import { pageItemRender } from '../../utils/pagination';
import AdminPageHeader from '../../components/AdminPageHeader';
import styles from './FlightManagement.module.css';
import { formatPageTitle } from '../../hooks/useDocumentTitle';

const { Text } = Typography;
const { RangePicker } = DatePicker;
const { Option } = Select;

interface FilterFormValues {
  flightNo?: string;
  airlineCode?: string;
  departureAirportCode?: string;
  arrivalAirportCode?: string;
  status?: FlightStatus | undefined;
  dateRange?: [dayjs.Dayjs, dayjs.Dayjs];
}

const DEFAULT_FILTERS: FilterFormValues = {};

// dayjs 对象无法直接 JSON 序列化，需在存取 sessionStorage 时做转换
const serializeFlightFilters = (v: FilterFormValues): string =>
  JSON.stringify({
    ...v,
    dateRange: v.dateRange
      ? [v.dateRange[0]?.toISOString(), v.dateRange[1]?.toISOString()]
      : undefined,
  });

const deserializeFlightFilters = (s: string): FilterFormValues => {
  const parsed = JSON.parse(s);
  return {
    ...parsed,
    dateRange:
      Array.isArray(parsed.dateRange) && parsed.dateRange.length === 2
        ? [dayjs(parsed.dateRange[0]), dayjs(parsed.dateRange[1])]
        : undefined,
  } as FilterFormValues;
};

interface FlightFormValues {
  flightNo: string;
  airlineCode?: string;
  airlineName: string;
  departureAirportCode: string;
  arrivalAirportCode: string;
  departureTime: dayjs.Dayjs | null;
  arrivalTime: dayjs.Dayjs | null;
  durationMinutes: number;
  status: FlightStatus;
  isDirect: boolean;
  punctualityRate: number;
  luggageAllowance: number;
  aircraftType?: string;
  economyPrice: number;
  businessPrice?: number;
  firstPrice?: number;
  economySeats?: number;
  businessSeats?: number;
  firstSeats?: number;
}

// Common Chinese airlines (since /api/flights/airlines endpoint is not yet available)
// Airline name translations use t('admin.airlineName.{code}') — kept under a
// dedicated key so it does not collide with the `admin.airline` column label.

const formatDateTime = (v?: string) =>
  v ? dayjs(v).format('YYYY-MM-DD HH:mm') : '-';

const FlightManagement: React.FC = () => {
  const { t } = useTranslation();
  const { cityName, airlineName, airportName } = useEntityLocalization();
  const [form] = Form.useForm<FilterFormValues>();
  const [flightForm] = Form.useForm<FlightFormValues>();

  // ── i18n option lists ──────────────────────────────────────────────────────
  // 航司名称与航班状态标签使用 i18n，翻译键由 Agent-Verify 统一添加
  const AIRLINE_OPTIONS = useMemo(() => [
    { code: 'CA', name: t('admin.airlineName.CA', { defaultValue: '中国国航' }) },
    { code: 'MU', name: t('admin.airlineName.MU', { defaultValue: '东方航空' }) },
    { code: 'CZ', name: t('admin.airlineName.CZ', { defaultValue: '南方航空' }) },
    { code: 'HU', name: t('admin.airlineName.HU', { defaultValue: '海南航空' }) },
    { code: '3U', name: t('admin.airlineName.3U', { defaultValue: '四川航空' }) },
    { code: 'ZH', name: t('admin.airlineName.ZH', { defaultValue: '深圳航空' }) },
    { code: 'MF', name: t('admin.airlineName.MF', { defaultValue: '厦门航空' }) },
    { code: 'FM', name: t('admin.airlineName.FM', { defaultValue: '上海航空' }) },
    { code: 'SC', name: t('admin.airlineName.SC', { defaultValue: '山东航空' }) },
    { code: '9C', name: t('admin.airlineName.9C', { defaultValue: '春秋航空' }) },
    { code: 'HO', name: t('admin.airlineName.HO', { defaultValue: '吉祥航空' }) },
    { code: 'GS', name: t('admin.airlineName.GS', { defaultValue: '天津航空' }) },
  ], [t]);

  const STATUS_OPTIONS = useMemo(() => [
    { value: 'NORMAL' as FlightStatus, label: t('admin.flightStatus.NORMAL', { defaultValue: '正常' }), color: 'success' },
    { value: 'DELAYED' as FlightStatus, label: t('admin.flightStatus.DELAYED', { defaultValue: '延误' }), color: 'warning' },
    { value: 'CANCELLED' as FlightStatus, label: t('admin.flightStatus.CANCELLED', { defaultValue: '取消' }), color: 'error' },
  ], [t]);

  const getStatusColor = (status?: string) =>
    STATUS_OPTIONS.find((s) => s.value === status)?.color || 'default';

  const getStatusLabel = (status?: string) =>
    STATUS_OPTIONS.find((s) => s.value === status)?.label || status || '-';

  // ── List state ─────────────────────────────────────────────────────────────
  const [flights, setFlights] = useState<AdminFlightVO[]>([]);
  const [total, setTotal] = useState(0);
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [listLoading, setListLoading] = useState(false);
  const abortControllerRef = useRef<AbortController | null>(null);
  const [filters, updateFilters, resetFilters] = usePersistedFilters<FilterFormValues>(
    'admin:flights:filters',
    DEFAULT_FILTERS,
    { serialize: serializeFlightFilters, deserialize: deserializeFlightFilters },
  );

  // ── Reference data ─────────────────────────────────────────────────────────
  const [airports, setAirports] = useState<AirportInfo[]>([]);
  const [airportsLoading, setAirportsLoading] = useState(false);
  // Valid aircraft type codes. flights.aircraft_type is a VARCHAR(10) with a foreign key to
  // aircrafts.code (V52), so the admin must pick from this list rather than type free text.
  const [aircraftList, setAircraftList] = useState<AdminAircraftVO[]>([]);
  const [aircraftLoading, setAircraftLoading] = useState(false);

  // ── Create/Edit modal ──────────────────────────────────────────────────────
  const [modalOpen, setModalOpen] = useState(false);
  const [editingFlight, setEditingFlight] = useState<AdminFlightVO | null>(null);
  const [submitting, setSubmitting] = useState(false);

  // ── Status update tracking ─────────────────────────────────────────────────
  const [statusUpdatingId, setStatusUpdatingId] = useState<number | null>(null);

  // ── Delete conflict modal ──────────────────────────────────────────────────
  const [conflict, setConflict] = useState<FlightDeletionConflict | null>(null);
  const [conflictFlightNo, setConflictFlightNo] = useState<string>('');
  const [deletingId, setDeletingId] = useState<number | null>(null);

  const fetchAirports = useCallback(async () => {
    setAirportsLoading(true);
    try {
      const r = await getAirports();
      if (r.code === 200) {
        setAirports(r.data || []);
      }
    } catch (err) {
      logger.error('Failed to fetch airports', err instanceof Error ? err : undefined);
    } finally {
      setAirportsLoading(false);
    }
  }, []);

  const fetchAircraft = useCallback(async () => {
    setAircraftLoading(true);
    try {
      setAircraftList(await getAllAircraft());
    } catch (err) {
      logger.error('Failed to fetch aircraft types', err instanceof Error ? err : undefined);
    } finally {
      setAircraftLoading(false);
    }
  }, []);

  const fetchFlights = useCallback(async () => {
    // Abort any in-flight request to avoid race conditions on rapid filter/page changes
    abortControllerRef.current?.abort();
    const controller = new AbortController();
    abortControllerRef.current = controller;

    setListLoading(true);
    try {
      const params: FlightSearchQuery = { page, size };
      if (filters.flightNo) params.flightNo = filters.flightNo;
      if (filters.airlineCode) params.airlineCode = filters.airlineCode;
      if (filters.departureAirportCode) params.departureAirportCode = filters.departureAirportCode;
      if (filters.arrivalAirportCode) params.arrivalAirportCode = filters.arrivalAirportCode;
      if (filters.status) params.status = filters.status;
      if (filters.dateRange && filters.dateRange.length === 2) {
        params.departureDateStart = filters.dateRange[0].format('YYYY-MM-DD');
        params.departureDateEnd = filters.dateRange[1].format('YYYY-MM-DD');
      }
      const result = await getAdminFlights(params, { signal: controller.signal });
      if (controller.signal.aborted) return;
      setFlights(result.records);
      setTotal(result.total);
    } catch (err) {
      if (controller.signal.aborted) return;
      logger.error('Failed to fetch admin flights', err instanceof Error ? err : undefined);
      message.error(t('admin.flightMgmt.fetchListFailed', { defaultValue: '获取航班列表失败' }));
    } finally {
      if (!controller.signal.aborted) {
        setListLoading(false);
      }
    }
  }, [page, size, filters, t]);

  const [exporting, setExporting] = useState(false);

  const handleExport = useCallback(async () => {
    setExporting(true);
    try {
      const params: FlightSearchQuery = {};
      if (filters.flightNo) params.flightNo = filters.flightNo;
      if (filters.airlineCode) params.airlineCode = filters.airlineCode;
      if (filters.departureAirportCode) params.departureAirportCode = filters.departureAirportCode;
      if (filters.arrivalAirportCode) params.arrivalAirportCode = filters.arrivalAirportCode;
      if (filters.status) params.status = filters.status;
      if (filters.dateRange && filters.dateRange.length === 2) {
        params.departureDateStart = filters.dateRange[0].format('YYYY-MM-DD');
        params.departureDateEnd = filters.dateRange[1].format('YYYY-MM-DD');
      }
      const res = await client.get('/api/admin/flights/export', { params, responseType: 'blob' });
      const blob = res.data as Blob;
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `flights-${dayjs().format('YYYY-MM-DD')}.csv`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      URL.revokeObjectURL(url);
      message.success(t('admin.flightMgmt.exportSuccess', { defaultValue: '导出成功' }));
    } catch (err) {
      logger.error('Failed to export flights', err instanceof Error ? err : undefined);
      message.error(t('admin.flightMgmt.exportFailed', { defaultValue: '导出失败' }));
    } finally {
      setExporting(false);
    }
  }, [filters, t]);

  useEffect(() => {
    document.title = formatPageTitle(t('admin.flightMgmt.pageTitle', { defaultValue: '航班管理' }));
  }, [t]);

  useEffect(() => {
    fetchAirports();
  }, [fetchAirports]);

  useEffect(() => {
    fetchAircraft();
  }, [fetchAircraft]);

  useEffect(() => {
    fetchFlights();
  }, [fetchFlights]);

  // Abort in-flight requests on component unmount
  useEffect(() => {
    return () => {
      abortControllerRef.current?.abort();
    };
  }, []);

  // 切回页面时将持久化的搜索条件回填到表单
  useEffect(() => {
    form.setFieldsValue(filters);
  }, [filters, form]);

  const handleSearch = useCallback((values: FilterFormValues) => {
    setPage(1);
    updateFilters(values);
  }, [updateFilters]);

  const handleReset = useCallback(() => {
    form.resetFields();
    setPage(1);
    resetFilters();
  }, [form, resetFilters]);

  const handleRefresh = useCallback(() => {
    fetchFlights();
  }, [fetchFlights]);

  // ── Create / Edit ──────────────────────────────────────────────────────────
  const openCreateModal = useCallback(() => {
    setEditingFlight(null);
    flightForm.resetFields();
    flightForm.setFieldsValue({
      status: 'NORMAL' as FlightStatus,
      isDirect: true,
      punctualityRate: 90,
      luggageAllowance: 20,
      durationMinutes: 120,
      economyPrice: 1000,
    });
    setModalOpen(true);
  }, [flightForm]);

  const openEditModal = useCallback(
    (flight: AdminFlightVO) => {
      setEditingFlight(flight);
      flightForm.setFieldsValue({
        flightNo: flight.flightNo,
        airlineCode: flight.airlineCode,
        airlineName: flight.airlineName,
        departureAirportCode: flight.departureAirportCode,
        arrivalAirportCode: flight.arrivalAirportCode,
        departureTime: flight.departureTime ? dayjs(flight.departureTime) : null,
        arrivalTime: flight.arrivalTime ? dayjs(flight.arrivalTime) : null,
        durationMinutes: flight.durationMinutes,
        status: (flight.status as FlightStatus) || 'NORMAL',
        isDirect: flight.isDirect,
        punctualityRate: flight.punctualityRate,
        luggageAllowance: flight.luggageAllowance,
        aircraftType: flight.aircraftType,
        economyPrice: flight.economyPrice,
        businessPrice: flight.businessPrice,
        firstPrice: flight.firstPrice,
        economySeats: flight.economySeats,
        businessSeats: flight.businessSeats,
        firstSeats: flight.firstSeats,
      });
      setModalOpen(true);
    },
    [flightForm],
  );

  const closeModal = useCallback(() => {
    setModalOpen(false);
    setEditingFlight(null);
  }, []);

  const handleSubmit = useCallback(async () => {
    try {
      const values = await flightForm.validateFields();
      setSubmitting(true);

      // Find airport/airline info for enrichment
      const depAirport = airports.find((a) => a.code === values.departureAirportCode);
      const arrAirport = airports.find((a) => a.code === values.arrivalAirportCode);
      const airline = AIRLINE_OPTIONS.find((a) => a.code === values.airlineCode);

      const payload: FlightCreateRequest = {
        flightNo: values.flightNo,
        airlineCode: values.airlineCode,
        airlineName: values.airlineName || airline?.name || '',
        departureAirportCode: values.departureAirportCode,
        departureAirportName: depAirport?.name,
        departureCity: depAirport?.city,
        arrivalAirportCode: values.arrivalAirportCode,
        arrivalAirportName: arrAirport?.name,
        arrivalCity: arrAirport?.city,
        departureTime: values.departureTime!.format('YYYY-MM-DDTHH:mm:ss'),
        arrivalTime: values.arrivalTime!.format('YYYY-MM-DDTHH:mm:ss'),
        durationMinutes: values.durationMinutes,
        status: values.status,
        isDirect: values.isDirect,
        punctualityRate: values.punctualityRate,
        luggageAllowance: values.luggageAllowance,
        aircraftType: values.aircraftType,
        economyPrice: values.economyPrice,
        businessPrice: values.businessPrice,
        firstPrice: values.firstPrice,
        economySeats: values.economySeats,
        businessSeats: values.businessSeats,
        firstSeats: values.firstSeats,
      };

      if (editingFlight) {
        await updateAdminFlight(editingFlight.id, payload);
        message.success(t('admin.flightMgmt.updateSuccess', { defaultValue: '航班更新成功' }));
      } else {
        await createAdminFlight(payload);
        message.success(t('admin.flightMgmt.createSuccess', { defaultValue: '航班创建成功' }));
      }
      closeModal();
      fetchFlights();
    } catch (err) {
      if (!(err as { errorFields?: unknown })?.errorFields) {
        logger.error('Failed to submit flight', err instanceof Error ? err : undefined);
        message.error(
          editingFlight
            ? t('admin.flightMgmt.updateFailed', { defaultValue: '航班更新失败' })
            : t('admin.flightMgmt.createFailed', { defaultValue: '航班创建失败' }),
        );
      }
    } finally {
      setSubmitting(false);
    }
  }, [flightForm, editingFlight, airports, fetchFlights, closeModal, t]);

  // ── Status change ──────────────────────────────────────────────────────────
  const handleStatusChange = useCallback(
    async (flight: AdminFlightVO, nextStatus: FlightStatus) => {
      if (flight.status === nextStatus) return;
      setStatusUpdatingId(flight.id);
      try {
        await updateAdminFlightStatus(flight.id, nextStatus);
        message.success(t('admin.flightMgmt.statusUpdateSuccess', { defaultValue: '航班状态已更新' }));
        fetchFlights();
      } catch (err) {
        logger.error('Failed to update flight status', err instanceof Error ? err : undefined);
        message.error(t('admin.flightMgmt.statusUpdateFailed', { defaultValue: '航班状态更新失败' }));
      } finally {
        setStatusUpdatingId(null);
      }
    },
    [fetchFlights, t],
  );

  // ── Delete ─────────────────────────────────────────────────────────────────
  const handleDelete = useCallback(
    async (flight: AdminFlightVO) => {
      setDeletingId(flight.id);
      try {
        const result = await deleteAdminFlight(flight.id);
        if (result.ok) {
          message.success(t('admin.flightMgmt.deleteSuccess', { defaultValue: '航班已删除' }));
          // 删除最后一页最后一条后，页码自动回退到上一页
          if (flights.length === 1 && page > 1) {
            setPage(page - 1);
          } else {
            fetchFlights();
          }
        } else if (result.conflict) {
          // Show conflict detail modal
          setConflict(result.conflict);
          setConflictFlightNo(flight.flightNo);
        } else {
          message.error(result.message || t('admin.flightMgmt.deleteFailed', { defaultValue: '删除失败' }));
        }
      } catch (err) {
        logger.error('Failed to delete flight', err instanceof Error ? err : undefined);
        message.error(t('admin.flightMgmt.deleteFailed', { defaultValue: '删除失败' }));
      } finally {
        setDeletingId(null);
      }
    },
    [fetchFlights, flights, page, t],
  );

  const closeConflictModal = useCallback(() => {
    setConflict(null);
    setConflictFlightNo('');
  }, []);

  const columns = useMemo(
    () => [
      {
        title: t('admin.flightMgmt.flightNo', { defaultValue: '航班号' }),
        dataIndex: 'flightNo',
        width: 110,
        render: (v: string) => <Text strong>{v}</Text>,
      },
      {
        title: t('admin.flightMgmt.airline', { defaultValue: '航空公司' }),
        width: 130,
        render: (_: unknown, r: AdminFlightVO) => (
          <Space direction="vertical" size={0}>
            <Text>{airlineName(r.airlineCode, r.airlineName) || '-'}</Text>
            {r.airlineCode && (
              <Text type="secondary" style={{ fontSize: 12 }}>{r.airlineCode}</Text>
            )}
          </Space>
        ),
      },
      {
        title: t('admin.flightMgmt.route', { defaultValue: '航线' }),
        width: 200,
        render: (_: unknown, r: AdminFlightVO) => (
          <Space direction="vertical" size={0}>
            <Text>{cityName(r.departureCity) || r.departureAirportCode} → {cityName(r.arrivalCity) || r.arrivalAirportCode}</Text>
            <Text type="secondary" style={{ fontSize: 12 }}>
              {r.departureAirportCode} → {r.arrivalAirportCode}
            </Text>
          </Space>
        ),
      },
      {
        title: t('admin.flightMgmt.departureTime', { defaultValue: '出发时间' }),
        dataIndex: 'departureTime',
        width: 140,
        render: (v: string) => formatDateTime(v),
      },
      {
        title: t('admin.flightMgmt.arrivalTime', { defaultValue: '到达时间' }),
        dataIndex: 'arrivalTime',
        width: 140,
        render: (v: string) => formatDateTime(v),
      },
      {
        title: t('admin.flightMgmt.duration', { defaultValue: '时长' }),
        dataIndex: 'durationMinutes',
        width: 80,
        render: (v: number) => (v ? t('admin.flightMgmt.durationMinutesValue', { count: v, defaultValue: '{{count}}分钟' }) : '-'),
      },
      {
        title: t('admin.flightMgmt.status', { defaultValue: '状态' }),
        dataIndex: 'status',
        width: 100,
        render: (v: string) => <Tag color={getStatusColor(v)}>{getStatusLabel(v)}</Tag>,
      },
      {
        title: t('admin.flightMgmt.punctualityRate', { defaultValue: '准点率' }),
        dataIndex: 'punctualityRate',
        width: 90,
        render: (v: number) => (v != null ? `${v}%` : '-'),
      },
      {
        title: t('admin.flightMgmt.operation', { defaultValue: '操作' }),
        key: 'action',
        width: 220,
        fixed: 'right' as const,
        render: (_: unknown, record: AdminFlightVO) => (
          <Space size="small" wrap>
            <Button
              type="text"
              size="small"
              icon={<EditOutlined />}
              onClick={() => openEditModal(record)}
            >
              {t('admin.flightMgmt.edit', { defaultValue: '编辑' })}
            </Button>
            <Select
              size="small"
              value={record.status as FlightStatus}
              style={{ width: 90 }}
              loading={statusUpdatingId === record.id}
              // 行内状态选择器没有可见标签，靠 aria-label 说明改的是哪个航班
              aria-label={t('admin.flightMgmt.statusAria', {
                flightNo: record.flightNo,
                defaultValue: `航班 ${record.flightNo} 的状态`,
              })}
              onChange={(next: FlightStatus) => handleStatusChange(record, next)}
            >
              {STATUS_OPTIONS.map((s) => (
                <Option key={s.value} value={s.value}>
                  {s.label}
                </Option>
              ))}
            </Select>
            <Popconfirm
              title={t('admin.flightMgmt.confirmDelete', { defaultValue: '确定删除该航班？' })}
              description={t('admin.flightMgmt.confirmDeleteDesc', {
                defaultValue: '若存在活跃订单或已售座位将被拒绝删除',
              })}
              okText={t('common.confirm', { defaultValue: '确认' })}
              cancelText={t('common.cancel', { defaultValue: '取消' })}
              okButtonProps={{ danger: true, loading: deletingId === record.id }}
              onConfirm={() => handleDelete(record)}
            >
              <Button
                type="text"
                size="small"
                danger
                icon={<DeleteOutlined />}
                loading={deletingId === record.id}
              >
                {t('admin.flightMgmt.delete', { defaultValue: '删除' })}
              </Button>
            </Popconfirm>
          </Space>
        ),
      },
    ],
    [openEditModal, handleStatusChange, handleDelete, statusUpdatingId, deletingId, t, cityName, airlineName],
  );

  return (
    <div
      className={styles.page}
      role="region"
      aria-label={t('admin.flightMgmt.title', { defaultValue: '航班管理' })}
    >
      <AdminPageHeader
        icon={<RocketOutlined aria-hidden="true" />}
        title={t('admin.flightMgmt.title', { defaultValue: '航班管理' })}
        subtitle={t('admin.flightMgmt.subtitle', { defaultValue: '查询、创建、编辑与删除航班信息' })}
        eyebrow={t('admin.flightMgmt.eyebrow', { defaultValue: 'Flight Operations' })}
        extra={
          <Space>
            <Button icon={<DownloadOutlined />} onClick={handleExport} loading={exporting}>
              {t('admin.flightMgmt.exportCsv', { defaultValue: '导出 CSV' })}
            </Button>
            <Button icon={<ReloadOutlined />} onClick={handleRefresh} loading={listLoading}>
              {t('admin.flightMgmt.refresh', { defaultValue: '刷新' })}
            </Button>
          </Space>
        }
      />

      <Card
        className={styles.flightCard}
        title={
          <Space>
            <FileSearchOutlined style={{ color: '#4F46E5' }} aria-hidden="true" />
            {t('admin.flightMgmt.list', { defaultValue: '航班列表' })}
          </Space>
        }
      >
        <Form
          form={form}
          layout="inline"
          onFinish={handleSearch}
          className={styles.filterForm}
        >
          <Form.Item name="flightNo" label={t('admin.flightMgmt.flightNo', { defaultValue: '航班号' })}>
            <Input
              placeholder={t('admin.flightMgmt.flightNoPlaceholder', { defaultValue: '航班号模糊匹配' })}
              allowClear
            />
          </Form.Item>
          <Form.Item name="airlineCode" label={t('admin.flightMgmt.airline', { defaultValue: '航空公司' })}>
            <Select
              placeholder={t('admin.flightMgmt.airlinePlaceholder', { defaultValue: '全部航司' })}
              allowClear
              style={{ minWidth: 140 }}
              showSearch
              optionFilterProp="children"
            >
              {AIRLINE_OPTIONS.map((a) => (
                <Option key={a.code} value={a.code}>
                  {a.code} - {a.name}
                </Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item name="departureAirportCode" label={t('admin.flightMgmt.departure', { defaultValue: '出发机场' })}>
            <Select
              placeholder={t('admin.flightMgmt.departurePlaceholder', { defaultValue: '全部出发机场' })}
              allowClear
              style={{ minWidth: 160 }}
              showSearch
              optionFilterProp="children"
              loading={airportsLoading}
            >
              {airports.map((a) => (
                <Option key={a.code} value={a.code}>
                  {a.code} - {airportName(a.code, a.name)} ({cityName(a.city)})
                </Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item name="arrivalAirportCode" label={t('admin.flightMgmt.arrival', { defaultValue: '到达机场' })}>
            <Select
              placeholder={t('admin.flightMgmt.arrivalPlaceholder', { defaultValue: '全部到达机场' })}
              allowClear
              style={{ minWidth: 160 }}
              showSearch
              optionFilterProp="children"
              loading={airportsLoading}
            >
              {airports.map((a) => (
                <Option key={a.code} value={a.code}>
                  {a.code} - {a.name} ({a.city})
                </Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item name="status" label={t('admin.flightMgmt.status', { defaultValue: '状态' })}>
            <Select
              placeholder={t('admin.flightMgmt.statusPlaceholder', { defaultValue: '全部状态' })}
              allowClear
              style={{ minWidth: 120 }}
            >
              {STATUS_OPTIONS.map((s) => (
                <Option key={s.value} value={s.value}>
                  <Tag color={s.color}>{s.label}</Tag>
                </Option>
              ))}
            </Select>
          </Form.Item>
          <Form.Item name="dateRange" label={t('admin.flightMgmt.departureDate', { defaultValue: '出发日期' })}>
            <RangePicker allowClear />
          </Form.Item>
          <Form.Item>
            <Space>
              <Button type="primary" htmlType="submit" loading={listLoading}>
                {t('admin.flightMgmt.search', { defaultValue: '查询' })}
              </Button>
              <Button onClick={handleReset}>
                {t('admin.flightMgmt.reset', { defaultValue: '重置' })}
              </Button>
            </Space>
          </Form.Item>
        </Form>

        <div className={styles.toolbar}>
          <Space>
            <Button type="primary" icon={<PlusOutlined />} onClick={openCreateModal}>
              {t('admin.flightMgmt.create', { defaultValue: '新建航班' })}
            </Button>
          </Space>
        </div>

        {listLoading && flights.length === 0 ? (
          <LoadingSpinner tip={t('common.loading', { defaultValue: '加载中...' })} />
        ) : (
          <Table<AdminFlightVO>
            dataSource={flights}
            rowKey="id"
            columns={columns}
            size="small"
            loading={listLoading}
            scroll={{ x: 1300 }}
            pagination={{
              current: page,
              pageSize: size,
              total,
              showSizeChanger: true,
              pageSizeOptions: [10, 20, 50],
              showTotal: (pageTotal) =>
                t('admin.flightMgmt.total', { total: pageTotal, defaultValue: `共 ${pageTotal} 条` }) as string,
              onChange: (p, ps) => {
                setPage(p);
                if (ps) setSize(ps);
              },
              itemRender: pageItemRender,
            }}
          />
        )}
      </Card>

      {/* ── Create/Edit Modal ── */}
      <Modal
        title={
          <Space>
            <RocketOutlined />
            {editingFlight
              ? t('admin.flightMgmt.editTitle', { defaultValue: '编辑航班' })
              : t('admin.flightMgmt.createTitle', { defaultValue: '新建航班' })}
          </Space>
        }
        open={modalOpen}
        onCancel={closeModal}
        onOk={handleSubmit}
        confirmLoading={submitting}
        okText={t('common.confirm', { defaultValue: '确认' })}
        cancelText={t('common.cancel', { defaultValue: '取消' })}
        width={720}
        destroyOnClose
      >
        <Form form={flightForm} layout="vertical">
          <Form.Item
            name="flightNo"
            label={t('admin.flightMgmt.flightNo', { defaultValue: '航班号' })}
            rules={[
              { required: true, message: t('admin.flightMgmt.pleaseEnterFlightNo', { defaultValue: '请输入航班号' }) },
              { pattern: /^[A-Z0-9]{2,6}$/, message: t('admin.flightMgmt.flightNoFormatError', { defaultValue: '航班号格式不正确（2-6位大写字母或数字）' }) },
            ]}
          >
            <Input placeholder="CA1234" />
          </Form.Item>

          <Form.Item name="airlineCode" label={t('admin.flightMgmt.airlineCode', { defaultValue: '航空公司' })}>
            <Select
              placeholder={t('admin.flightMgmt.airlinePlaceholder', { defaultValue: '请选择航空公司' })}
              allowClear
              showSearch
              optionFilterProp="children"
              onChange={(value: string | undefined) => {
                const airline = AIRLINE_OPTIONS.find((a) => a.code === value);
                if (airline) {
                  flightForm.setFieldValue('airlineName', airline.name);
                }
              }}
            >
              {AIRLINE_OPTIONS.map((a) => (
                <Option key={a.code} value={a.code}>
                  {a.code} - {a.name}
                </Option>
              ))}
            </Select>
          </Form.Item>

          <Form.Item
            name="airlineName"
            label={t('admin.flightMgmt.airlineName', { defaultValue: '航空公司名称' })}
            rules={[{ required: true, message: t('admin.flightMgmt.pleaseEnterAirlineName', { defaultValue: '请输入航空公司名称' }) }]}
          >
            <Input placeholder={t('admin.flightMgmt.airlineNamePlaceholder', { defaultValue: '中国国航' })} />
          </Form.Item>

          <Form.Item
            name="departureAirportCode"
            label={t('admin.flightMgmt.departure', { defaultValue: '出发机场' })}
            rules={[{ required: true, message: t('admin.flightMgmt.pleaseSelectDeparture', { defaultValue: '请选择出发机场' }) }]}
          >
            <Select
              placeholder={t('admin.flightMgmt.departurePlaceholder', { defaultValue: '请选择出发机场' })}
              showSearch
              optionFilterProp="children"
              loading={airportsLoading}
            >
              {airports.map((a) => (
                <Option key={a.code} value={a.code}>
                  {a.code} - {a.name} ({a.city})
                </Option>
              ))}
            </Select>
          </Form.Item>

          <Form.Item
            name="arrivalAirportCode"
            label={t('admin.flightMgmt.arrival', { defaultValue: '到达机场' })}
            rules={[
              { required: true, message: t('admin.flightMgmt.pleaseSelectArrival', { defaultValue: '请选择到达机场' }) },
              {
                validator: (_, value) => {
                  const depCode = flightForm.getFieldValue('departureAirportCode');
                  if (value && depCode && value === depCode) {
                    return Promise.reject(new Error(t('admin.flightMgmt.sameAirportError', { defaultValue: '出发机场和到达机场不能相同' })));
                  }
                  return Promise.resolve();
                },
              },
            ]}
          >
            <Select
              placeholder={t('admin.flightMgmt.arrivalPlaceholder', { defaultValue: '请选择到达机场' })}
              showSearch
              optionFilterProp="children"
              loading={airportsLoading}
            >
              {airports.map((a) => (
                <Option key={a.code} value={a.code}>
                  {a.code} - {a.name} ({a.city})
                </Option>
              ))}
            </Select>
          </Form.Item>

          <Form.Item
            name="departureTime"
            label={t('admin.flightMgmt.departureTime', { defaultValue: '出发时间' })}
            rules={[{ required: true, message: t('admin.flightMgmt.pleaseSelectDepartureTime', { defaultValue: '请选择出发时间' }) }]}
          >
            <DatePicker showTime format="YYYY-MM-DD HH:mm" style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item
            name="arrivalTime"
            label={t('admin.flightMgmt.arrivalTime', { defaultValue: '到达时间' })}
            rules={[
              { required: true, message: t('admin.flightMgmt.pleaseSelectArrivalTime', { defaultValue: '请选择到达时间' }) },
              {
                validator: (_, value) => {
                  const depTime = flightForm.getFieldValue('departureTime');
                  if (value && depTime && !value.isAfter(depTime)) {
                    return Promise.reject(new Error(t('admin.flightMgmt.arrivalAfterDepartureError', { defaultValue: '到达时间必须晚于出发时间' })));
                  }
                  return Promise.resolve();
                },
              },
            ]}
          >
            <DatePicker showTime format="YYYY-MM-DD HH:mm" style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item
            name="durationMinutes"
            label={t('admin.flightMgmt.duration', { defaultValue: '飞行时长(分钟)' })}
            rules={[
              { required: true, message: t('admin.flightMgmt.pleaseEnterDuration', { defaultValue: '请输入飞行时长' }) },
              {
                validator: (_, value) => {
                  const depTime = flightForm.getFieldValue('departureTime');
                  const arrTime = flightForm.getFieldValue('arrivalTime');
                  if (value && depTime && arrTime) {
                    const diffMinutes = arrTime.diff(depTime, 'minute');
                    if (diffMinutes > 0 && value !== diffMinutes) {
                      return Promise.reject(new Error(t('admin.flightMgmt.durationMismatchError', { minutes: diffMinutes, defaultValue: '飞行时长与到达-出发时间差不一致（应为 {{minutes}} 分钟）' })));
                    }
                  }
                  return Promise.resolve();
                },
              },
            ]}
          >
            <InputNumber min={1} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item name="status" label={t('admin.flightMgmt.status', { defaultValue: '状态' })}>
            <Select>
              {STATUS_OPTIONS.map((s) => (
                <Option key={s.value} value={s.value}>
                  <Tag color={s.color}>{s.label}</Tag>
                </Option>
              ))}
            </Select>
          </Form.Item>

          <Form.Item name="punctualityRate" label={t('admin.flightMgmt.punctualityRate', { defaultValue: '准点率(%)' })}>
            <InputNumber min={0} max={100} precision={1} style={{ width: '100%' }} />
          </Form.Item>

          {/* Aircraft type must be a code that exists in the aircrafts table: V52 narrowed
              flights.aircraft_type to VARCHAR(10) and added a FK to aircrafts.code. This was a
              free-text Input whose placeholder suggested "B738 / A320" -- precisely the values
              V52 made invalid -- so saving a flight failed with a raw 1406/1452 DB error. */}
          <Form.Item name="aircraftType" label={t('admin.flightMgmt.aircraftType', { defaultValue: '机型' })}>
            <Select
              allowClear
              showSearch
              optionFilterProp="label"
              loading={aircraftLoading}
              placeholder={t('admin.flightMgmt.aircraftTypePlaceholder', { defaultValue: '请选择机型代码（如 738 / 320 / 787）' })}
            >
              {aircraftList.map((a) => (
                <Option key={a.id} value={a.code} label={`${a.code} ${a.model || ''}`}>
                  {a.code}
                  {a.model ? ` - ${a.model}` : ''}
                </Option>
              ))}
            </Select>
          </Form.Item>

          <Form.Item name="isDirect" label={t('admin.flightMgmt.isDirect', { defaultValue: '是否直飞' })} valuePropName="checked">
            <Switch />
          </Form.Item>

          <Form.Item name="luggageAllowance" label={t('admin.flightMgmt.luggageAllowance', { defaultValue: '行李额度(kg)' })}>
            <InputNumber min={0} precision={0} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item
            name="economyPrice"
            label={t('admin.flightMgmt.economyPrice', { defaultValue: '经济舱价格' })}
            rules={[{ required: true, message: t('admin.flightMgmt.pleaseEnterEconomyPrice', { defaultValue: '请输入经济舱价格' }) }]}
          >
            <InputNumber min={0} precision={2} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item name="businessPrice" label={t('admin.flightMgmt.businessPrice', { defaultValue: '商务舱价格' })}>
            <InputNumber min={0} precision={2} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item name="firstPrice" label={t('admin.flightMgmt.firstPrice', { defaultValue: '头等舱价格' })}>
            <InputNumber min={0} precision={2} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item
            name="economySeats"
            label={t('admin.flightMgmt.economySeats', { defaultValue: '经济舱座位数' })}
            rules={[{ required: true, message: t('admin.flightMgmt.pleaseEnterEconomySeats', { defaultValue: '请输入经济舱座位数' }) }]}
          >
            <InputNumber min={0} precision={0} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item name="businessSeats" label={t('admin.flightMgmt.businessSeats', { defaultValue: '商务舱座位数' })}>
            <InputNumber min={0} precision={0} style={{ width: '100%' }} />
          </Form.Item>

          <Form.Item name="firstSeats" label={t('admin.flightMgmt.firstSeats', { defaultValue: '头等舱座位数' })}>
            <InputNumber min={0} precision={0} style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>

      {/* ── Delete Conflict Modal ── */}
      <Modal
        title={t('admin.flightMgmt.conflictTitle', { defaultValue: '删除冲突' })}
        open={conflict !== null}
        onCancel={closeConflictModal}
        footer={[
          <Button key="close" type="primary" onClick={closeConflictModal}>
            {t('common.confirm', { defaultValue: '我知道了' })}
          </Button>,
        ]}
      >
        {conflict && (
          <Space direction="vertical" size="middle" style={{ width: '100%' }}>
            <Alert
              type="error"
              showIcon
              message={t('admin.flightMgmt.conflictMessage', { defaultValue: '无法删除航班' })}
              description={
                <span>
                  {t('admin.flightMgmt.conflictFlightNo', { defaultValue: '航班号' })}: <Text strong>{conflictFlightNo}</Text>
                </span>
              }
            />
            <div>
              <Text strong>
                {t('admin.flightMgmt.conflictType', { defaultValue: '冲突类型' })}:
              </Text>{' '}
              <Tag color={conflict.conflictType === 'ACTIVE_ORDER' ? 'red' : 'orange'}>
                {conflict.conflictType === 'ACTIVE_ORDER'
                  ? t('admin.flightMgmt.conflictActiveOrder', { defaultValue: '存在活跃订单' })
                  : t('admin.flightMgmt.conflictSoldSeats', { defaultValue: '存在已售座位' })}
              </Tag>
            </div>
            <div>
              <Text strong>
                {t('admin.flightMgmt.conflictCount', { defaultValue: '受影响数量' })}:
              </Text>{' '}
              <Text type="danger" strong>
                {conflict.count}
              </Text>{' '}
              {conflict.conflictType === 'ACTIVE_ORDER'
                ? t('admin.flightMgmt.conflictCountOrder', { defaultValue: '个订单' })
                : t('admin.flightMgmt.conflictCountSeat', { defaultValue: '个座位' })}
            </div>
            <Alert
              type="info"
              showIcon
              message={t('admin.flightMgmt.conflictHint', { defaultValue: '请先处理相关订单或释放座位后再删除航班' })}
              className={styles.conflictAlert}
            />
          </Space>
        )}
      </Modal>
    </div>
  );
};

export default FlightManagement;