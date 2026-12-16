import client from "./client";
import i18n from "../i18n";

/**
 * Validate that a backend response carries a successful business code (200).
 * Throws an Error with the backend-provided message (or a fallback) so callers
 * in the .then branch can't silently swallow business failures.
 *
 * NOTE: After the client.ts interceptor change, 4xx HTTP responses are rejected
 * and skip this function entirely; ensureOk only runs for 2xx HTTP responses,
 * where the body may still carry a non-200 business code.
 */
function ensureOk(res: unknown, fallbackMsg = '操作失败'): void {
  const r = res as { data?: { code?: number; message?: string; msg?: string } } | null | undefined;
  if (!r?.data || r.data.code !== 200) {
    const msg = r?.data?.message || r?.data?.msg || i18n.t(`apiErrors.${fallbackMsg}`, { defaultValue: fallbackMsg });
    throw new Error(msg);
  }
}

export async function getAdminData(): Promise<unknown> {
  const r = await client.get("/api/admin/dashboard");
  return r.data;
}

export interface RevenueTrendItem {
  date: string;
  revenue: number;
  orders: number;
  flights: number;
}

export interface RevenueTrendVO {
  items: RevenueTrendItem[];
}

export async function getRevenueTrend(days: number): Promise<RevenueTrendVO> {
  const r = await client.get(`/api/admin/dashboard/revenue-trend?days=${days}`);
  const body = r.data as { code?: number; data?: RevenueTrendVO } | undefined;
  if (body?.code !== 200) {
    return { items: [] };
  }
  return body.data || { items: [] };
}

/** Restore (un-archive) a flight by its id. */
export async function restoreFlight(id: number): Promise<void> {
  const res = await client.post(`/api/admin/flights/${id}/restore`);
  ensureOk(res, '恢复航班失败');
}

export type AfterSalesType = "REFUND" | "CHANGE" | "ALL";
export type AfterSalesStatus = "PENDING" | "APPROVED" | "REJECTED" | "CHANNEL_FAILED" | "ALL";

export interface AfterSalesTicket {
  id: number;
  orderId: number;
  orderNo: string;
  applicantUserId?: number;
  applicantUsername?: string;
  applicantEmail?: string;
  applicantPhone?: string;
  type: "REFUND" | "CHANGE";
  status: "PENDING" | "APPROVED" | "REJECTED" | "CHANNEL_FAILED";
  applicationTime?: string;
  remark?: string;
  originalAmount?: number;
  fee?: number;
  refundAmount?: number;
}

export interface AfterSalesPage {
  records: AfterSalesTicket[];
  total: number;
  size: number;
  current: number;
  pages?: number;
}

export interface AfterSalesQuery {
  page?: number;
  size?: number;
  type?: AfterSalesType;
  status?: AfterSalesStatus;
}

export async function getAfterSalesTickets(
  query: AfterSalesQuery = {}
): Promise<AfterSalesPage> {
  const res = await client.get("/api/admin/after-sales", { params: query });
  const data = res.data?.data;
  if (Array.isArray(data)) {
    return { records: data as AfterSalesTicket[], total: data.length, size: query.size ?? 20, current: query.page ?? 1 };
  }
  return {
    records: (data?.records as AfterSalesTicket[]) || [],
    total: (data?.total as number) ?? 0,
    size: (data?.size as number) ?? query.size ?? 20,
    current: (data?.current as number) ?? query.page ?? 1,
    pages: data?.pages as number | undefined,
  };
}

export interface RefundAuditPayload {
  approved: boolean;
  remark?: string;
}

export async function auditRefund(
  orderId: number,
  payload: RefundAuditPayload
): Promise<unknown> {
  const res = await client.post(`/api/admin/orders/${orderId}/refund`, payload);
  ensureOk(res, '退款审核失败');
  return res.data;
}

export async function auditChange(
  orderId: number,
  payload: RefundAuditPayload
): Promise<unknown> {
  const res = await client.post(`/api/admin/orders/${orderId}/change-audit`, payload);
  ensureOk(res, '改签审核失败');
  return res.data;
}

// ---------------------------------------------------------------------------
// Admin order management
// ---------------------------------------------------------------------------

export type AdminOrderStatus =
  | "PENDING"
  | "PROCESSING"
  | "PAID"
  | "CANCELLED"
  | "REFUNDED"
  | "CHANGED"
  | "REFUND_PENDING"
  | "REFUND_REJECTED";

export interface AdminOrderVO {
  id: number;
  orderNo: string;
  userId: number;
  flightId: number;
  seatId?: number;
  flightNo?: string;
  airlineName?: string;
  departureCity?: string;
  arrivalCity?: string;
  departureTime?: string;
  arrivalTime?: string;
  seatNo?: string;
  cabinClassName?: string;
  passengerName?: string;
  passengerIdCard?: string;
  passengerPhone?: string;
  ticketType?: string;
  price: number;
  discount?: number;
  originalPrice?: number;
  status: AdminOrderStatus;
  createdAt: string;
  paidAt?: string;
  refundedAt?: string;
  groupOrderNo?: string;
  groupId?: string;
  passengerCount?: number;
  // Extra buyer info may be populated by admin-specific endpoints.
  username?: string;
  realName?: string;
  phone?: string;
  email?: string;
  // v2 extra fields (Task 5)
  contactName?: string | null;
  contactPhone?: string | null;
  contactEmail?: string | null;
  couponId?: number | null;
  couponAmount?: number;
  adminRemark?: string | null;
}

export interface PaymentRecordVO {
  id?: number;
  orderId?: number;
  userId?: number;
  amount: number;
  channel?: string;
  status?: string;
  transactionNo?: string;
  outTradeNo?: string;
  gatewayTxnId?: string;
  buyerId?: string;
  paidAt?: string;
  refundedAt?: string;
  createdAt?: string;
}

export interface ChangeRefundVO {
  id?: number;
  orderId?: number;
  type?: string;
  originalAmount?: number;
  fee?: number;
  refundAmount?: number;
  newOrderId?: number;
  reason?: string;
  status?: string;
  createdAt?: string;
}

export interface AdminOrderDetailVO extends AdminOrderVO {
  buyerUsername?: string;
  buyerEmail?: string;
  buyerPhone?: string;
  payments: PaymentRecordVO[];
  changeRefunds: ChangeRefundVO[];
}

export interface OrderStatsVO {
  /** status -> count, e.g. PENDING / PAID / CANCELLED / REFUND_PENDING / REFUNDED. */
  statusCounts: Record<string, number>;
  todayNewOrders: number;
  todayPaidAmount: number;
  todayRefundAmount: number;
  pendingRefundCount?: number;
  totalRefundAmount?: number;
  refundApprovalRate?: number;
  // v2 extra KPI metrics (Task 5.2)
  /** 平均客单价 */
  avgOrderAmount?: number;
  /** 支付转化率 (0-100) */
  paymentConversionRate?: number;
  /** 取消率 (0-100) */
  cancellationRate?: number;
  /** 优惠券使用数 */
  couponUsageCount?: number;
  /** 优惠券抵扣总额 */
  couponDeductionAmount?: number;
}

export interface OrderQuery {
  page?: number;
  size?: number;
  orderNo?: string;
  keyword?: string;
  status?: string;
  startDate?: string;
  endDate?: string;
  minAmount?: number;
  maxAmount?: number;
  airline?: string;
  // v2 advanced filters (Task 5.1)
  flightNo?: string;
  depCity?: string;
  arrCity?: string;
  paymentChannel?: string;
  couponUsed?: boolean | null;
  contactKeyword?: string;
}

export interface AdminOrderPage {
  records: AdminOrderVO[];
  total: number;
  size: number;
  current: number;
  pages?: number;
}

export async function getAdminOrders(
  query: OrderQuery = {}
): Promise<AdminOrderPage> {
  const res = await client.get("/api/admin/orders", { params: query });
  const data = res.data?.data;
  if (Array.isArray(data)) {
    return {
      records: data as AdminOrderVO[],
      total: data.length,
      size: query.size ?? 20,
      current: query.page ?? 1,
    };
  }
  return {
    records: (data?.records as AdminOrderVO[]) || [],
    total: (data?.total as number) ?? 0,
    size: (data?.size as number) ?? query.size ?? 20,
    current: (data?.current as number) ?? query.page ?? 1,
    pages: data?.pages as number | undefined,
  };
}

export async function getAdminOrderDetail(
  id: number
): Promise<AdminOrderDetailVO> {
  const res = await client.get(`/api/admin/orders/${id}`);
  return res.data?.data as AdminOrderDetailVO;
}

export async function getAdminOrderStats(): Promise<OrderStatsVO> {
  const res = await client.get("/api/admin/orders/stats");
  return res.data?.data as OrderStatsVO;
}

// ---------------------------------------------------------------------------
// Admin order management v2: force cancel, remark, batch operations (Task 5.4-5.5)
// ---------------------------------------------------------------------------

/** Result of a batch order operation (batch cancel / batch export). */
export interface BatchOperationResultVO {
  successCount: number;
  failCount: number;
  failures: Array<{ orderId: number; reason: string }>;
}

/**
 * Force-cancel an order regardless of its current status (admin only).
 * Backend: POST /api/admin/orders/{id}/force-cancel with body { reason }.
 */
export async function forceCancelOrder(orderId: number, reason: string): Promise<unknown> {
  const res = await client.post(`/api/admin/orders/${orderId}/force-cancel`, { reason });
  ensureOk(res, '强制取消订单失败');
  return res.data;
}

/**
 * Update the admin-only remark on an order.
 * Backend: POST /api/admin/orders/{id}/remark with body { remark }.
 */
export async function updateOrderRemark(orderId: number, remark: string): Promise<unknown> {
  const res = await client.post(`/api/admin/orders/${orderId}/remark`, { remark });
  ensureOk(res, '更新备注失败');
  return res.data;
}

/**
 * Batch-cancel multiple orders with a single reason.
 * Backend: POST /api/admin/orders/batch-cancel with body { orderIds, reason }.
 */
export async function batchCancelOrders(
  orderIds: number[],
  reason: string,
): Promise<BatchOperationResultVO> {
  const res = await client.post('/api/admin/orders/batch-cancel', { orderIds, reason });
  ensureOk(res, '批量取消订单失败');
  return (
    (res.data?.data as BatchOperationResultVO) || {
      successCount: 0,
      failCount: 0,
      failures: [],
    }
  );
}

/**
 * Batch-export selected orders to a CSV blob.
 * Backend: POST /api/admin/orders/batch-export with body { orderIds }.
 * Uses the axios client (cookies-based auth + automatic XSRF-TOKEN header)
 * to stay consistent with the rest of this module.
 */
export async function batchExportOrders(orderIds: number[]): Promise<Blob> {
  const res = await client.post('/api/admin/orders/batch-export', { orderIds }, {
    responseType: 'blob',
  });
  return new Blob([res.data as BlobPart], { type: 'text/csv;charset=UTF-8' });
}

// ---------------------------------------------------------------------------
// Order trend & abnormal orders
// ---------------------------------------------------------------------------

export interface OrderTrendItem {
  date: string;
  count: number;
  amount: number;
}

export interface OrderTrendVO {
  items: OrderTrendItem[];
}

export async function getOrderTrend(days?: number): Promise<OrderTrendVO> {
  const params: Record<string, unknown> = {};
  if (days && days > 0) {
    params.days = days;
  }
  const res = await client.get("/api/admin/orders/trend", { params });
  return res.data?.data as OrderTrendVO;
}

export interface AbnormalOrderVO {
  id: number;
  orderNo: string;
  userId: number;
  username?: string;
  flightNo?: string;
  price: number;
  status: string;
  createdAt: string;
  abnormalType: string;
  abnormalDesc: string;
}

export async function getAbnormalOrders(): Promise<AbnormalOrderVO[]> {
  const res = await client.get("/api/admin/orders/abnormal");
  return (res.data?.data as AbnormalOrderVO[]) || [];
}

export interface CoverageTrendVO {
  dates: string[];
  coverageRates: number[];
  newlyCovered: number[];
}

export async function getCoverageTrend(days?: number): Promise<CoverageTrendVO> {
  const params: Record<string, unknown> = {};
  if (days && days > 0) {
    params.days = days;
  }
  const res = await client.get("/api/admin/flight-ops/coverage-trend", { params });
  return res.data?.data as CoverageTrendVO;
}

// ---------------------------------------------------------------------------
// Flight ops: one-click missing-route coverage fill
// ---------------------------------------------------------------------------

export interface FillCoveragePayload {
  startDate: string;
  days: number;
  maxFlights: number;
}

export type FillCoverageTaskStatus = "RUNNING" | "SUCCESS" | "FAILED" | "CANCELLED";

export interface FillCoverageTaskVO {
  taskId: string;
  status: FillCoverageTaskStatus;
  startTime?: string;
  endTime?: string;
  totalRoutesToProcess: number;
  processedRoutes: number;
  generatedFlights: number;
  failedRoutes: number;
  errors?: string[];
}

export async function submitFillCoverage(
  payload: FillCoveragePayload
): Promise<FillCoverageTaskVO> {
  const res = await client.post("/api/admin/flight-ops/fill-coverage", payload);
  ensureOk(res, '提交航线覆盖任务失败');
  return res.data?.data as FillCoverageTaskVO;
}

export async function getFillCoverageTask(
  taskId: string
): Promise<FillCoverageTaskVO> {
  const res = await client.get(`/api/admin/flight-ops/fill-coverage/tasks/${taskId}`);
  return res.data?.data as FillCoverageTaskVO;
}

export async function cancelFillCoverageTask(taskId: string): Promise<void> {
  const res = await client.post(`/api/admin/flight-ops/fill-coverage/tasks/${taskId}/cancel`);
  ensureOk(res, '取消航线覆盖任务失败');
}

// ---------------------------------------------------------------------------
// Flight ops: archive statistics & manual archive
// ---------------------------------------------------------------------------

export interface ArchiveStatsVO {
  pendingCount: number;
  cutoff: string;
  retentionDays: number;
}

export interface ArchiveResultVO {
  archivedCount: number;
  cutoff: string;
}

export async function getArchiveStats(retentionDays?: number): Promise<ArchiveStatsVO> {
  const params: Record<string, unknown> = {};
  if (retentionDays && retentionDays > 0) {
    params.retentionDays = retentionDays;
  }
  const res = await client.get("/api/admin/flight-ops/archive-stats", { params });
  ensureOk(res, '获取待归档统计失败');
  return res.data?.data as ArchiveStatsVO;
}

export async function archiveFlights(retentionDays?: number): Promise<ArchiveResultVO> {
  const body: Record<string, unknown> = {};
  if (retentionDays && retentionDays > 0) {
    body.retentionDays = retentionDays;
  }
  const res = await client.post("/api/admin/flight-ops/archive", body);
  ensureOk(res, '归档航班失败');
  return res.data?.data as ArchiveResultVO;
}

// ---------------------------------------------------------------------------
// Flight ops: aircraft distribution stats
// ---------------------------------------------------------------------------

export interface AircraftStatsItem {
  code: string;
  manufacturer?: string;
  model?: string;
  category?: string;
  economy_seats?: number;
  business_seats?: number;
  first_seats?: number;
  flight_count: number;
}

// ---------------------------------------------------------------------------
// Admin user management
// ---------------------------------------------------------------------------

export type AdminUserRole = "USER" | "ADMIN" | "SUPER_ADMIN";
export type AdminUserRoleFilter = "ALL" | AdminUserRole;
export type AdminUserStatusFilter = "ALL" | "ENABLED" | "DISABLED";

export interface AdminUserVO {
  id: number;
  username: string;
  email?: string;
  phone?: string;
  role: string;
  enabled: boolean;
  memberLevel?: string;
  createdAt: string;
}

export interface AdminUserOrderVO {
  orderId: number;
  orderNo: string;
  status: string;
  totalAmount: number;
  createdAt: string;
}

export interface AdminUserAuditLogVO {
  id: number;
  action: string;
  targetType: string;
  detail?: string;
  createdAt: string;
}

export interface AdminUserDetailVO extends AdminUserVO {
  realName?: string;
  idCard?: string;
  miles?: number;
  recentOrders: AdminUserOrderVO[];
  recentAuditLogs: AdminUserAuditLogVO[];
}

export interface AdminUserQuery {
  keyword?: string;
  role?: AdminUserRoleFilter;
  status?: AdminUserStatusFilter;
  page?: number;
  size?: number;
}

export interface AdminUserPage {
  records: AdminUserVO[];
  total: number;
  size: number;
  current: number;
  pages?: number;
}

export interface AdminUserStatsVO {
  total: number;
  adminCount: number;
  disabledCount: number;
  todayNew: number;
  weeklyNew?: number;
  monthlyNew?: number;
  activeUsers7d?: number;
  activeUsers30d?: number;
  payingUsers?: number;
  vipUsers?: number;
}

export interface UpdateUserRolePayload {
  role: AdminUserRole;
}

export interface UpdateUserStatusPayload {
  enabled: boolean;
}

export async function getAdminUsers(query: AdminUserQuery = {}): Promise<AdminUserPage> {
  const res = await client.get("/api/admin/users", { params: query });
  const data = res.data?.data;
  if (Array.isArray(data)) {
    return { records: data as AdminUserVO[], total: data.length, size: query.size ?? 20, current: query.page ?? 1 };
  }
  return {
    records: (data?.records as AdminUserVO[]) || [],
    total: (data?.total as number) ?? 0,
    size: (data?.size as number) ?? query.size ?? 20,
    current: (data?.current as number) ?? query.page ?? 1,
    pages: data?.pages as number | undefined,
  };
}

export async function getAdminUserDetail(id: number): Promise<AdminUserDetailVO> {
  const res = await client.get(`/api/admin/users/${id}`);
  return res.data?.data as AdminUserDetailVO;
}

export async function updateAdminUserRole(
  id: number,
  payload: UpdateUserRolePayload
): Promise<unknown> {
  const res = await client.put(`/api/admin/users/${id}/role`, payload);
  ensureOk(res, '修改用户角色失败');
  return res.data;
}

export async function updateAdminUserStatus(
  id: number,
  payload: UpdateUserStatusPayload
): Promise<unknown> {
  const res = await client.put(`/api/admin/users/${id}/status`, payload);
  ensureOk(res, '修改用户状态失败');
  return res.data;
}

export interface ResetPasswordResult {
  message: string;
  tempPassword: string;
}

/**
 * Reset a user's password. The backend generates a random temporary password,
 * hashes and stores it, and sends a notification to the user.
 *
 * @param id target user id
 * @returns object containing a success message and the plaintext temp password
 *          (so the admin can communicate it to the user if needed)
 */
export async function resetUserPassword(
  id: number
): Promise<ResetPasswordResult> {
  const res = await client.post(`/api/admin/users/${id}/reset-password`);
  ensureOk(res, '重置密码失败');
  const data = res.data?.data as ResetPasswordResult | undefined;
  return (
    data || { message: i18n.t('apiErrors.密码已重置', { defaultValue: '密码已重置' }), tempPassword: '' }
  );
}

export async function getAdminUserStats(): Promise<AdminUserStatsVO> {
  const res = await client.get("/api/admin/users/stats");
  return res.data?.data as AdminUserStatsVO;
}

// ---------------------------------------------------------------------------
// Admin user management v2: growth trend, behavior, batch status
// ---------------------------------------------------------------------------

export interface UserGrowthTrendItem {
  date: string;
  newCount: number;
  cumulativeTotal: number;
}

export interface UserGrowthTrendVO {
  items: UserGrowthTrendItem[];
}

export async function getUserGrowthTrend(days?: number): Promise<UserGrowthTrendVO> {
  const params: Record<string, unknown> = {};
  if (days && days > 0) params.days = days;
  const res = await client.get("/api/admin/users/growth-trend", { params });
  return res.data?.data as UserGrowthTrendVO;
}

export interface UserBehaviorVO {
  userId: number;
  username: string;
  memberLevel?: string;
  enabled: boolean;
  orderCount: number;
  paidOrderCount: number;
  totalSpend: number;
  lastOrderTime?: string;
  miles?: number;
}

export interface UserBehaviorQuery {
  page?: number;
  size?: number;
  minOrderCount?: number;
  minSpend?: number;
  sortBy?: 'orderCount' | 'totalSpend' | 'lastOrderTime';
  sortOrder?: 'asc' | 'desc';
}

export interface UserBehaviorPage {
  records: UserBehaviorVO[];
  total: number;
  size: number;
  current: number;
}

export async function getUserBehavior(query: UserBehaviorQuery = {}): Promise<UserBehaviorPage> {
  const res = await client.get("/api/admin/users/behavior", { params: query });
  const data = res.data?.data;
  if (Array.isArray(data)) {
    return { records: data as UserBehaviorVO[], total: data.length, size: query.size ?? 20, current: query.page ?? 1 };
  }
  return {
    records: (data?.records as UserBehaviorVO[]) || [],
    total: (data?.total as number) ?? 0,
    size: (data?.size as number) ?? query.size ?? 20,
    current: (data?.current as number) ?? query.page ?? 1,
  };
}

export interface BatchUpdateUserStatusPayload {
  userIds: number[];
  enabled: boolean;
}

export interface BatchUpdateUserStatusResult {
  successCount: number;
  skippedCount: number;
  skippedIds: number[];
  skippedReasons: Record<number, string>;
}

export async function batchUpdateUserStatus(payload: BatchUpdateUserStatusPayload): Promise<BatchUpdateUserStatusResult> {
  const res = await client.post("/api/admin/users/batch-status", payload);
  ensureOk(res, '批量操作失败');
  return res.data?.data as BatchUpdateUserStatusResult;
}

// ---------------------------------------------------------------------------
// Admin audit log management
// ---------------------------------------------------------------------------

export interface AdminAuditLogVO {
  id: number;
  userId?: number;
  username?: string;
  action: string;
  targetType?: string;
  targetId?: number;
  detail?: string;
  status?: string;
  ipAddress?: string;
  createdAt: string;
  beforeValue?: string;
  afterValue?: string;
}

export interface AdminAuditLogQuery {
  page?: number;
  size?: number;
  userId?: number;
  action?: string;
  startDate?: string;
  endDate?: string;
}

export interface AdminAuditLogPage {
  records: AdminAuditLogVO[];
  total: number;
  size: number;
  current: number;
  pages?: number;
}

export async function getAdminAuditLogs(
  query: AdminAuditLogQuery = {}
): Promise<AdminAuditLogPage> {
  const res = await client.get("/api/admin/audit-logs", { params: query });
  const data = res.data?.data;
  if (Array.isArray(data)) {
    return { records: data as AdminAuditLogVO[], total: data.length, size: query.size ?? 20, current: query.page ?? 1 };
  }
  return {
    records: (data?.records as AdminAuditLogVO[]) || [],
    total: (data?.total as number) ?? 0,
    size: (data?.size as number) ?? query.size ?? 20,
    current: (data?.current as number) ?? query.page ?? 1,
    pages: data?.pages as number | undefined,
  };
}

/**
 * Export audit logs to CSV and trigger a browser download.
 *
 * Sends the current search filters (userId / action / startDate / endDate) to
 * the backend CSV export endpoint. The response is a binary Blob so it bypasses
 * the JSON interceptor pipeline and is saved locally as `audit-logs.csv`.
 *
 * @param query current audit log filters; `page` / `size` are ignored by the export endpoint.
 */
export async function exportAuditLogs(
  query: AdminAuditLogQuery = {}
): Promise<void> {
  const params: AdminAuditLogQuery = {};
  if (query.userId != null) params.userId = query.userId;
  if (query.action) params.action = query.action;
  if (query.startDate) params.startDate = query.startDate;
  if (query.endDate) params.endDate = query.endDate;

  const res = await client.get("/api/admin/audit-logs/export", {
    params,
    responseType: "blob",
  });
  const blob = new Blob([res.data as BlobPart], { type: "text/csv;charset=UTF-8" });
  const url = window.URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.setAttribute("download", "audit-logs.csv");
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  window.URL.revokeObjectURL(url);
}

// ---------------------------------------------------------------------------
// Admin flight CRUD management (Task 8)
// ---------------------------------------------------------------------------

/** Standard Spring Page response shape. */
export interface SpringPage<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  size: number;
  number: number;
}

export type FlightStatus = 'NORMAL' | 'DELAYED' | 'CANCELLED';

export interface AdminFlightVO {
  id: number;
  flightNo: string;
  airlineCode?: string;
  airlineName?: string;
  departureAirportCode?: string;
  departureAirportName?: string;
  departureCity?: string;
  arrivalAirportCode?: string;
  arrivalAirportName?: string;
  arrivalCity?: string;
  departureTime: string;
  arrivalTime: string;
  durationMinutes: number;
  status: string;
  punctualityRate: number;
  isDirect: boolean;
  luggageAllowance: number;
  aircraftType?: string;
  economyPrice: number;
  businessPrice?: number;
  firstPrice?: number;
  economySeats?: number;
  businessSeats?: number;
  firstSeats?: number;
}

export interface FlightCreateRequest {
  flightNo: string;
  airlineCode?: string;
  airlineName: string;
  departureAirportCode: string;
  departureAirportName?: string;
  departureCity?: string;
  arrivalAirportCode: string;
  arrivalAirportName?: string;
  arrivalCity?: string;
  departureTime: string;
  arrivalTime: string;
  durationMinutes: number;
  status?: FlightStatus;
  isDirect?: boolean;
  punctualityRate?: number;
  luggageAllowance?: number;
  aircraftType?: string;
  economyPrice: number;
  businessPrice?: number;
  firstPrice?: number;
  economySeats?: number;
  businessSeats?: number;
  firstSeats?: number;
}

export interface FlightSearchQuery {
  page?: number;
  size?: number;
  flightNo?: string;
  airlineCode?: string;
  departureAirportCode?: string;
  arrivalAirportCode?: string;
  status?: FlightStatus | '';
  departureDateStart?: string;
  departureDateEnd?: string;
}

export interface FlightDeletionConflict {
  conflictType: 'ACTIVE_ORDER' | 'SOLD_SEATS';
  count: number;
}

/** Response wrapper for deleteFlight API call result. */
export interface DeleteFlightResult {
  ok: boolean;
  message?: string;
  /** Populated when backend returns 409 conflict. */
  conflict?: FlightDeletionConflict;
}

export async function getAdminFlights(
  query: FlightSearchQuery = {},
  config?: { signal?: AbortSignal }
): Promise<{ records: AdminFlightVO[]; total: number }> {
  const res = await client.get('/api/admin/flights', { params: query, signal: config?.signal });
  const data = res.data?.data;
  // MyBatis-Plus Page: { records, total, size, current, pages }
  if (data && typeof data === 'object' && Array.isArray((data as { records?: unknown }).records)) {
    const page = data as { records: AdminFlightVO[]; total?: number };
    return {
      records: page.records || [],
      total: page.total ?? 0,
    };
  }
  // Spring Page: { content, totalElements, ... }
  if (data && typeof data === 'object' && Array.isArray((data as SpringPage<AdminFlightVO>).content)) {
    const page = data as SpringPage<AdminFlightVO>;
    return {
      records: page.content || [],
      total: page.totalElements ?? 0,
    };
  }
  // Backward compatible: list shape
  if (Array.isArray(data)) {
    return { records: data as AdminFlightVO[], total: data.length };
  }
  return { records: [], total: 0 };
}

export async function createAdminFlight(
  payload: FlightCreateRequest
): Promise<AdminFlightVO> {
  const res = await client.post('/api/admin/flights', payload);
  ensureOk(res, '创建航班失败');
  return res.data?.data as AdminFlightVO;
}

export async function updateAdminFlight(
  id: number,
  payload: FlightCreateRequest
): Promise<AdminFlightVO> {
  const res = await client.put(`/api/admin/flights/${id}`, payload);
  ensureOk(res, '更新航班失败');
  return res.data?.data as AdminFlightVO;
}

export async function updateAdminFlightStatus(
  id: number,
  status: FlightStatus
): Promise<void> {
  const res = await client.put(`/api/admin/flights/${id}/status`, { status });
  ensureOk(res, '更新航班状态失败');
}

export async function deleteAdminFlight(id: number): Promise<DeleteFlightResult> {
  try {
    const res = await client.delete(`/api/admin/flights/${id}`);
    const body = res.data as { code?: number; message?: string; data?: unknown };
    if (body?.code === 200) {
      return { ok: true };
    }
    return {
      ok: false,
      message: body?.message || i18n.t('apiErrors.删除失败', { defaultValue: '删除失败' }),
    };
  } catch (error: unknown) {
    // Conflict: backend returns 409 with {conflictType, count} in data
    const err = error as { response?: { status?: number; data?: { code?: number; message?: string; data?: FlightDeletionConflict } }; message?: string } | null | undefined;
    if (err?.response?.status === 409 && err?.response?.data) {
      const body = err.response.data as { code?: number; message?: string; data?: FlightDeletionConflict };
      return {
        ok: false,
        message: body.message,
        conflict: body.data as FlightDeletionConflict,
      };
    }
    const msg = err?.response?.data?.message || err?.message || i18n.t('apiErrors.删除失败', { defaultValue: '删除失败' });
    return { ok: false, message: msg };
  }
}

// ---------------------------------------------------------------------------
// Admin seat management (Task 9)
// ---------------------------------------------------------------------------

export type SeatStatus = 'AVAILABLE' | 'SOLD' | 'LOCKED';

export interface AdminSeatVO {
  id: number;
  flightId: number;
  cabinClassId?: number;
  cabinClassName?: string;
  seatNo: string;
  rowNo: number;
  colNo: number;
  isWindow?: boolean;
  isAisle?: boolean;
  isEmergencyExit?: boolean;
  status: string;
  price: number;
  buyerName?: string;
  orderNo?: string;
}

export interface SoldSeatVO {
  seatId: number;
  seatNo: string;
  cabinClass?: string;
  price: number;
  buyerName?: string;
  orderNo?: string;
}

export interface SoldSeatSummaryVO {
  flightId: number;
  totalSold: number;
  totalSeats: number;
  seats: SoldSeatVO[];
}

export async function getAdminSeats(flightId: number): Promise<AdminSeatVO[]> {
  const res = await client.get(`/api/admin/seats/${flightId}`);
  return (res.data?.data as AdminSeatVO[]) || [];
}

export async function getSoldSeatSummary(
  flightId: number
): Promise<SoldSeatSummaryVO> {
  const res = await client.get(`/api/admin/seats/${flightId}/sold`);
  const data = res.data?.data;
  // Per spec: backend returns Result<SoldSeatSummaryVO> (single object, not List).
  // Some legacy backends may still return List<summary>; normalize defensively.
  if (Array.isArray(data) && data.length > 0) {
    return data[0] as SoldSeatSummaryVO;
  }
  return (data as SoldSeatSummaryVO) || { flightId, totalSold: 0, totalSeats: 0, seats: [] };
}

export async function setSeatStatus(
  seatId: number,
  status: SeatStatus
): Promise<void> {
  const res = await client.put(`/api/admin/seats/${seatId}/status`, { status });
  ensureOk(res, '更新座位状态失败');
}

export async function releaseSeat(seatId: number): Promise<void> {
  const res = await client.put(`/api/admin/seats/${seatId}/release`);
  ensureOk(res, '释放座位失败');
}

export async function resetAllSeats(flightId: number): Promise<string> {
  const res = await client.post(`/api/admin/seats/reset/${flightId}`);
  ensureOk(res, '重置座位失败');
  return (res.data?.data as string) || '';
}

export async function randomizeSeats(
  flightId: number,
  ratio: number
): Promise<string> {
  const res = await client.post(`/api/admin/seats/randomize/${flightId}`, { ratio });
  ensureOk(res, '随机分配座位失败');
  return (res.data?.data as string) || '';
}

export interface BatchSeatResult {
  affected: number;
  skipped: number;
}

export async function batchSetSeatStatus(
  seatIds: number[],
  status: SeatStatus
): Promise<BatchSeatResult> {
  const res = await client.put('/api/admin/seats/batch/status', { seatIds, status });
  ensureOk(res, '批量设置座位状态失败');
  return (res.data?.data as BatchSeatResult) || { affected: 0, skipped: 0 };
}

export async function batchReleaseSeats(seatIds: number[]): Promise<BatchSeatResult> {
  const res = await client.put('/api/admin/seats/batch/release', { seatIds });
  ensureOk(res, '批量释放座位失败');
  return (res.data?.data as BatchSeatResult) || { affected: 0, skipped: 0 };
}

// ---------------------------------------------------------------------------
// Admin airport management
// ---------------------------------------------------------------------------

export interface AdminAirportVO {
  id: number;
  code: string;
  name: string;
  city: string;
  createdAt?: string;
}

export interface AirportQuery {
  keyword?: string;
  page?: number;
  size?: number;
}

export interface AirportPage {
  records: AdminAirportVO[];
  total: number;
  size: number;
  current: number;
  pages?: number;
}

export interface AirportRelatedFlights {
  count: number;
  canDelete: boolean;
}

export async function getAdminAirports(
  query: AirportQuery = {}
): Promise<AirportPage> {
  const res = await client.get('/api/admin/airports', { params: query });
  const data = res.data?.data;
  if (Array.isArray(data)) {
    return { records: data as AdminAirportVO[], total: data.length, size: query.size ?? 20, current: query.page ?? 1 };
  }
  return {
    records: (data?.records as AdminAirportVO[]) || [],
    total: (data?.total as number) ?? 0,
    size: (data?.size as number) ?? query.size ?? 20,
    current: (data?.current as number) ?? query.page ?? 1,
    pages: data?.pages as number | undefined,
  };
}

export async function createAdminAirport(
  payload: { code: string; name: string; city?: string }
): Promise<AdminAirportVO> {
  const res = await client.post('/api/admin/airports', payload);
  ensureOk(res, '创建机场失败');
  return res.data?.data as AdminAirportVO;
}

export async function updateAdminAirport(
  id: number,
  payload: { code?: string; name?: string; city?: string }
): Promise<AdminAirportVO> {
  const res = await client.put(`/api/admin/airports/${id}`, payload);
  ensureOk(res, '更新机场失败');
  return res.data?.data as AdminAirportVO;
}

export async function deleteAdminAirport(id: number): Promise<void> {
  const res = await client.delete(`/api/admin/airports/${id}`);
  ensureOk(res, '删除机场失败');
}

export async function getAirportRelatedFlights(
  id: number,
  signal?: AbortSignal
): Promise<AirportRelatedFlights> {
  const res = await client.get(`/api/admin/airports/${id}/related-flights`, { signal });
  return res.data?.data as AirportRelatedFlights;
}

export async function cancelGenerateTask(taskId: string): Promise<void> {
  const res = await client.post(`/api/admin/flight-ops/generate-tasks/${taskId}/cancel`);
  ensureOk(res, '取消生成任务失败');
}

// ---------------------------------------------------------------------------
// Demand forecast
// ---------------------------------------------------------------------------

export interface DemandRoute {
  routeKey: string;
  departureCity: string;
  arrivalCity: string;
  departureCode: string;
  arrivalCode: string;
  flightCount: number;
}

// ---------------------------------------------------------------------------
// Admin aircraft management
// ---------------------------------------------------------------------------

export interface AdminAircraftVO {
  id: number;
  code: string;
  manufacturer: string;
  model: string;
  category: string;
  economySeats: number;
  businessSeats: number;
  firstSeats: number;
  maxRangeKm?: number;
  cruiseSpeedKmh?: number;
  createdAt?: string;
}

export interface AircraftPage {
  records: AdminAircraftVO[];
  total: number;
  size: number;
  current: number;
}

export async function getAdminAircraft(params?: { keyword?: string; page?: number; size?: number }): Promise<AircraftPage> {
  const res = await client.get('/api/admin/aircraft', { params });
  const d = res.data?.data;
  return { records: d?.records || [], total: d?.total || 0, size: d?.size || 20, current: d?.current || 1 };
}

export async function getAllAircraft(): Promise<AdminAircraftVO[]> {
  const res = await client.get('/api/admin/aircraft/all');
  return (res.data?.data as AdminAircraftVO[]) || [];
}

export async function createAdminAircraft(payload: Partial<AdminAircraftVO>): Promise<AdminAircraftVO> {
  const res = await client.post('/api/admin/aircraft', payload);
  ensureOk(res, '创建机型失败');
  return res.data?.data as AdminAircraftVO;
}

export async function updateAdminAircraft(id: number, payload: Partial<AdminAircraftVO>): Promise<AdminAircraftVO> {
  const res = await client.put(`/api/admin/aircraft/${id}`, payload);
  ensureOk(res, '更新机型失败');
  return res.data?.data as AdminAircraftVO;
}

export async function deleteAdminAircraft(id: number): Promise<void> {
  const res = await client.delete(`/api/admin/aircraft/${id}`);
  ensureOk(res, '删除机型失败');
}

export interface AircraftStatVO {
  code: string;
  manufacturer: string;
  model: string;
  category: string;
  economy_seats: number;
  business_seats: number;
  first_seats: number;
  flight_count: number;
}

export async function getAircraftStats(): Promise<AircraftStatVO[]> {
  const res = await client.get('/api/admin/aircraft/stats');
  return (res.data?.data as AircraftStatVO[]) || [];
}

export async function getDemandRoutes(): Promise<DemandRoute[]> {
  const res = await client.get('/api/optimize/routes');
  return (res.data?.data as DemandRoute[]) || [];
}

// ---------------------------------------------------------------------------
// Admin route management
// ---------------------------------------------------------------------------

export interface AdminRouteVO {
  id: number;
  fromCode: string;
  toCode: string;
  enabled: boolean;
  dailyMinFlights: number;
  priority: number;
  source: 'SEED' | 'NO_DIRECT' | 'MANUAL';
  createdAt?: string;
  updatedAt?: string;
}

export interface RoutePage {
  records: AdminRouteVO[];
  total: number;
  size: number;
  current: number;
  pages: number;
}

export interface RouteQuery {
  page?: number;
  size?: number;
  fromCode?: string;
  toCode?: string;
  enabled?: boolean;
  keyword?: string;
}

export interface RouteUpsertPayload {
  fromCode?: string;
  toCode?: string;
  enabled?: boolean;
  dailyMinFlights?: number;
  priority?: number;
}

export async function getAdminRoutes(params?: RouteQuery): Promise<RoutePage> {
  const res = await client.get('/api/admin/routes', { params });
  const d = res.data?.data;
  return { records: d?.records || [], total: d?.total || 0, size: d?.size || 20, current: d?.current || 1, pages: d?.pages || 0 };
}

export async function createAdminRoute(payload: RouteUpsertPayload): Promise<AdminRouteVO> {
  const res = await client.post('/api/admin/routes', payload);
  ensureOk(res, '创建航线失败');
  return res.data?.data as AdminRouteVO;
}

export async function updateAdminRoute(id: number, payload: RouteUpsertPayload): Promise<AdminRouteVO> {
  const res = await client.put(`/api/admin/routes/${id}`, payload);
  ensureOk(res, '更新航线失败');
  return res.data?.data as AdminRouteVO;
}

export async function updateAdminRouteStatus(id: number, enabled: boolean): Promise<void> {
  const res = await client.put(`/api/admin/routes/${id}/status`, null, { params: { enabled } });
  ensureOk(res, '更新航线状态失败');
}

export async function updateAdminRoutePriority(id: number, priority: number): Promise<void> {
  const res = await client.put(`/api/admin/routes/${id}/priority`, null, { params: { priority } });
  ensureOk(res, '更新航线优先级失败');
}

export async function deleteAdminRoute(id: number): Promise<void> {
  const res = await client.delete(`/api/admin/routes/${id}`);
  ensureOk(res, '删除航线失败');
}

// ---------------------------------------------------------------------------
// Admin pricing rule management
// ---------------------------------------------------------------------------

export interface AdminPricingRuleVO {
  id: number;
  name: string;
  fromCode: string | null;
  toCode: string | null;
  cabinClass: 'ALL';
  adjustPercent: number;
  startDate: string | null;
  endDate: string | null;
  priority: number;
  enabled: boolean;
  remark: string | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface PricingRulePage {
  records: AdminPricingRuleVO[];
  total: number;
  size: number;
  current: number;
  pages: number;
}

export interface PricingRuleQuery {
  page?: number;
  size?: number;
  keyword?: string;
  fromCode?: string;
  toCode?: string;
  enabled?: boolean;
}

export interface PricingRuleUpsertPayload {
  name: string;
  fromCode?: string | null;
  toCode?: string | null;
  adjustPercent: number;
  startDate?: string | null;
  endDate?: string | null;
  priority?: number;
  enabled?: boolean;
  remark?: string | null;
}

export interface AdminPricePreviewVO {
  priceBefore: number;
  priceAfter: number;
  ruleFactor: number;
  matchedRules: {
    id: number;
    name: string;
    adjustPercent: number;
    priority: number;
  }[];
}

export interface PricingRulePreviewParams {
  fromCode: string;
  toCode: string;
  date: string;
  depTime?: string;
  airlineCode?: string;
  aircraftType?: string;
}

export async function getAdminPricingRules(params?: PricingRuleQuery): Promise<PricingRulePage> {
  const res = await client.get('/api/admin/pricing-rules', { params });
  const d = res.data?.data;
  return { records: d?.records || [], total: d?.total || 0, size: d?.size || 20, current: d?.current || 1, pages: d?.pages || 0 };
}

export async function createAdminPricingRule(payload: PricingRuleUpsertPayload): Promise<AdminPricingRuleVO> {
  const res = await client.post('/api/admin/pricing-rules', payload);
  ensureOk(res, '创建定价规则失败');
  return res.data?.data as AdminPricingRuleVO;
}

export async function updateAdminPricingRule(id: number, payload: PricingRuleUpsertPayload): Promise<AdminPricingRuleVO> {
  const res = await client.put(`/api/admin/pricing-rules/${id}`, payload);
  ensureOk(res, '更新定价规则失败');
  return res.data?.data as AdminPricingRuleVO;
}

export async function updateAdminPricingRuleStatus(id: number, enabled: boolean): Promise<void> {
  const res = await client.put(`/api/admin/pricing-rules/${id}/status`, null, { params: { enabled } });
  ensureOk(res, '更新定价规则状态失败');
}

export async function updateAdminPricingRulePriority(id: number, priority: number): Promise<void> {
  const res = await client.put(`/api/admin/pricing-rules/${id}/priority`, null, { params: { priority } });
  ensureOk(res, '更新定价规则优先级失败');
}

export async function deleteAdminPricingRule(id: number): Promise<void> {
  const res = await client.delete(`/api/admin/pricing-rules/${id}`);
  ensureOk(res, '删除定价规则失败');
}

export async function previewAdminPricingRule(params: PricingRulePreviewParams): Promise<AdminPricePreviewVO> {
  const res = await client.post('/api/admin/pricing-rules/preview', null, { params });
  ensureOk(res, '价格试算失败');
  return res.data?.data as AdminPricePreviewVO;
}

// ---------------------------------------------------------------------------
// Admin overview dashboard: cross-module KPIs, trend, ranking
// ---------------------------------------------------------------------------

export interface OverviewRevenueStats {
  todayRevenue: number;
  yesterdayRevenue: number;
  revenueChangePct: number;
  totalRevenue: number;
  weeklyRevenue: number;
  monthlyRevenue: number;
}

export interface OverviewOrderStats {
  todayOrders: number;
  yesterdayOrders: number;
  ordersChangePct: number;
  totalOrders: number;
  paidOrderRate: number;
  abnormalOrderCount: number;
}

export interface OverviewFlightStats {
  todayFlights: number;
  totalActiveFlights: number;
  coveragePct: number;
  pendingArchiveCount: number;
}

export interface OverviewUserStats {
  totalUsers: number;
  todayNewUsers: number;
  weeklyNewUsers: number;
  activeUsers7d: number;
  payingUsers: number;
}

export interface OverviewAfterSalesStats {
  pendingRefundCount: number;
  todayRefundAmount: number;
  refundApprovalRate: number;
  pendingChangeCount: number;
}

export interface OverviewStatsVO {
  revenue: OverviewRevenueStats;
  order: OverviewOrderStats;
  flight: OverviewFlightStats;
  user: OverviewUserStats;
  afterSales: OverviewAfterSalesStats;
}

export interface OverviewTrendItem {
  date: string;
  revenue: number;
  orders: number;
  newUsers: number;
  flights: number;
}

export interface OverviewTrendVO {
  items: OverviewTrendItem[];
}

export async function getOverviewTrend(days?: number): Promise<OverviewTrendVO> {
  const params: Record<string, unknown> = {};
  if (days && days > 0) params.days = days;
  const res = await client.get("/api/admin/overview/trend", { params });
  return res.data?.data as OverviewTrendVO;
}

export interface OverviewRankingItem {
  name: string;
  orderCount: number;
  revenue: number;
  percentage: number;
}

export interface OverviewRankingVO {
  items: OverviewRankingItem[];
}

export type OverviewRankingType = 'route' | 'airline';
export type OverviewRankingMetric = 'orderCount' | 'revenue';

export async function getOverviewRanking(
  type: OverviewRankingType = 'route',
  metric: OverviewRankingMetric = 'orderCount',
  limit: number = 10,
): Promise<OverviewRankingVO> {
  const res = await client.get("/api/admin/overview/ranking", { params: { type, metric, limit } });
  return res.data?.data as OverviewRankingVO;
}

export async function getOverview(): Promise<OverviewStatsVO> {
  const res = await client.get("/api/admin/overview");
  return res.data?.data as OverviewStatsVO;
}

// ---------------------------------------------------------------------------
// Admin order detail v2: timeline, logs, group orders, detail export
// ---------------------------------------------------------------------------

export interface OrderTimelineItem {
  eventType: string;
  eventTime: string;
  eventDesc: string;
  operator?: string;
}

export interface OrderTimelineVO {
  items: OrderTimelineItem[];
}

export async function getOrderTimeline(orderId: number): Promise<OrderTimelineVO> {
  const res = await client.get(`/api/admin/orders/${orderId}/timeline`);
  return res.data?.data as OrderTimelineVO;
}

export interface OrderLogVO {
  id: number;
  action: string;
  username?: string;
  detail?: string;
  beforeValue?: string;
  afterValue?: string;
  ipAddress?: string;
  createdAt?: string;
}

export async function getOrderLogs(orderId: number): Promise<OrderLogVO[]> {
  const res = await client.get(`/api/admin/orders/${orderId}/logs`);
  return (res.data?.data as OrderLogVO[]) || [];
}

export interface GroupOrderVO {
  id: number;
  orderNo: string;
  passengerName?: string;
  status: string;
  price: number;
  createdAt?: string;
}

export async function getGroupOrders(orderId: number): Promise<GroupOrderVO[]> {
  const res = await client.get(`/api/admin/orders/${orderId}/group`);
  return (res.data?.data as GroupOrderVO[]) || [];
}

export async function exportOrderDetail(orderId: number, orderNo: string): Promise<void> {
  const res = await fetch(`/api/admin/orders/${orderId}/export`, { credentials: 'include' });
  if (!res.ok) throw new Error(`Export failed: ${res.status}`);
  const blob = await res.blob();
  const url = window.URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `order-detail-${orderNo}.csv`;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  window.URL.revokeObjectURL(url);
}

// ---------------------------------------------------------------------------
// Admin after-sales v2: stats, batch audit, SLA, reason distribution, trend,
// ticket detail aggregation.
// ---------------------------------------------------------------------------

/** After-sales workbench KPI (8 metrics). */
export interface AfterSalesStatsVO {
  pendingCount: number;
  todayApprovedCount: number;
  todayRejectedCount: number;
  todayRefundAmount: number;
  /** Average audit duration in minutes (last 30d APPROVED/REJECTED). */
  avgAuditDurationMinutes: number;
  /** Approval rate (0-100) over the last 30 days. */
  approvalRate: number;
  /** Rejection rate (0-100) over the last 30 days. */
  rejectionRate: number;
  slaTimeoutCount: number;
}

export async function getAfterSalesStats(): Promise<AfterSalesStatsVO> {
  const res = await client.get('/api/admin/after-sales/stats');
  return res.data?.data as AfterSalesStatsVO;
}

/** A single timeout ticket shown in the SLA warning card. */
export interface TimeoutTicket {
  id: number;
  orderNo: string;
  passengerName?: string;
  /** Application time (change_refunds.created_at). */
  createdAt?: string;
  /** Minutes elapsed since application. */
  waitMinutes?: number;
  /** REFUND or CHANGE. */
  type?: string;
}

/** SLA bucket distribution + top timeout tickets. */
export interface AfterSalesSlaVO {
  within2h: number;
  between2to24h: number;
  over24h: number;
  timeoutTickets: TimeoutTicket[];
}

export async function getAfterSalesSla(): Promise<AfterSalesSlaVO> {
  const res = await client.get('/api/admin/after-sales/sla');
  return (
    (res.data?.data as AfterSalesSlaVO) || {
      within2h: 0,
      between2to24h: 0,
      over24h: 0,
      timeoutTickets: [],
    }
  );
}

/** One row in the refund reason distribution. */
export interface ReasonDistributionItem {
  reason: string;
  count: number;
  totalRefundAmount: number;
}

export interface AfterSalesReasonDistributionVO {
  items: ReasonDistributionItem[];
}

export async function getAfterSalesReasonDistribution(): Promise<AfterSalesReasonDistributionVO> {
  const res = await client.get('/api/admin/after-sales/reason-distribution');
  const body = res.data as { code?: number; data?: AfterSalesReasonDistributionVO } | undefined;
  if (body?.code !== 200) {
    return { items: [] };
  }
  return body.data || { items: [] };
}

/** One row in the refund trend. */
export interface AfterSalesTrendItem {
  date: string;
  refundCount: number;
  refundAmount: number;
}

export interface AfterSalesTrendVO {
  items: AfterSalesTrendItem[];
}

export async function getAfterSalesTrend(days: number): Promise<AfterSalesTrendVO> {
  const res = await client.get('/api/admin/after-sales/trend', {
    params: { days },
  });
  const body = res.data as { code?: number; data?: AfterSalesTrendVO } | undefined;
  if (body?.code !== 200) {
    return { items: [] };
  }
  return body.data || { items: [] };
}

/** Ticket basic info returned inside AfterSalesDetailVO. */
export interface AfterSalesDetailTicket {
  id: number;
  orderId: number;
  orderNo?: string;
  type?: string;
  status?: string;
  reason?: string;
  originalAmount?: number;
  fee?: number;
  refundAmount?: number;
  createdAt?: string;
  updatedAt?: string;
}

/** Order brief inside AfterSalesDetailVO. */
export interface AfterSalesDetailOrderBrief {
  id: number;
  orderNo: string;
  passengerName?: string;
  flightNo?: string;
  /** "departureCity → arrivalCity" pre-formatted by the backend. */
  route?: string;
  status?: string;
  price?: number;
  createdAt?: string;
}

/** Applicant brief inside AfterSalesDetailVO. */
export interface AfterSalesDetailUserBrief {
  id: number;
  username?: string;
  email?: string;
  /** Masked phone number (e.g. 138****1234). */
  phoneMasked?: string;
}

/** Aggregated after-sales ticket detail. */
export interface AfterSalesDetailVO {
  ticket: AfterSalesDetailTicket;
  order?: AfterSalesDetailOrderBrief;
  user?: AfterSalesDetailUserBrief;
  timeline: OrderTimelineItem[];
  logs: OrderLogVO[];
}

export async function getAfterSalesDetail(id: number): Promise<AfterSalesDetailVO> {
  const res = await client.get(`/api/admin/after-sales/${id}/detail`);
  return res.data?.data as AfterSalesDetailVO;
}

/** Request body for POST /api/admin/after-sales/batch-audit. */
export interface BatchAuditRequest {
  ids: number[];
  approved: boolean;
  remark?: string;
}

/** One failure entry inside BatchAuditResultVO.failures. */
export interface BatchAuditFailureItem {
  id: number;
  reason: string;
}

/** Result of a batch audit operation. */
export interface BatchAuditResultVO {
  totalCount: number;
  successCount: number;
  failedCount: number;
  failures: BatchAuditFailureItem[];
}

export async function batchAudit(req: BatchAuditRequest): Promise<BatchAuditResultVO> {
  const res = await client.post('/api/admin/after-sales/batch-audit', req);
  ensureOk(res, '批量审核失败');
  return (
    (res.data?.data as BatchAuditResultVO) || {
      totalCount: 0,
      successCount: 0,
      failedCount: 0,
      failures: [],
    }
  );
}

// ---------------------------------------------------------------------------
// Admin finance dashboard: KPI overview, revenue multi-dimension analysis,
// refund analysis, payment channels, receivables aging, monthly report.
// ---------------------------------------------------------------------------

/** 财务总览 KPI (10 metrics). */
export interface FinanceOverviewVO {
  /** 今日收入 */
  todayRevenue: number;
  /** 今日订单数 */
  todayOrders: number;
  /** 今日退款金额 */
  todayRefundAmount: number;
  /** 本月收入 */
  monthRevenue: number;
  /** 本月订单数 */
  monthOrders: number;
  /** 本月退款金额 */
  monthRefundAmount: number;
  /** 本年收入 */
  yearRevenue: number;
  /** 退款率 (0-100) */
  refundRate: number;
  /** 净收入 = 总收入 - 总退款 */
  netRevenue: number;
  /** ARPU 客单价 */
  arpu: number;
}

export async function getFinanceOverview(): Promise<FinanceOverviewVO> {
  const res = await client.get('/api/admin/finance/overview');
  return (
    (res.data?.data as FinanceOverviewVO) || {
      todayRevenue: 0,
      todayOrders: 0,
      todayRefundAmount: 0,
      monthRevenue: 0,
      monthOrders: 0,
      monthRefundAmount: 0,
      yearRevenue: 0,
      refundRate: 0,
      netRevenue: 0,
      arpu: 0,
    }
  );
}

/** 收入多维分析维度类型。 */
export type RevenueDimension = 'route' | 'airline' | 'cabin' | 'memberLevel';

/** 单个维度的收入统计项。 */
export interface RevenueDimensionItem {
  /** 维度名称 (航线/航空公司/舱位/会员等级) */
  name: string;
  /** 订单数 */
  orderCount: number;
  /** 收入 */
  revenue: number;
  /** 均价 */
  avgPrice: number;
  /** 退款数 */
  refundCount: number;
  /** 退款金额 */
  refundAmount: number;
  /** 净收入 */
  netRevenue: number;
}

export interface RevenueByDimensionVO {
  dimension: RevenueDimension;
  items: RevenueDimensionItem[];
}

export async function getRevenueByDimension(
  dimension: RevenueDimension,
  days: 7 | 30,
): Promise<RevenueByDimensionVO> {
  const res = await client.get('/api/admin/finance/revenue-by-dimension', {
    params: { dimension, days },
  });
  const body = res.data as
    | { code?: number; data?: RevenueByDimensionVO }
    | undefined;
  if (body?.code !== 200 || !body.data) {
    return { dimension, items: [] };
  }
  return { ...body.data, dimension };
}

/** 退款率趋势单日数据。 */
export interface RefundRateTrendItem {
  date: string;
  paidCount: number;
  refundCount: number;
  /** 退款率 (0-100) */
  refundRate: number;
}

/** 退款原因 Top N 单项。 */
export interface TopReasonItem {
  reason: string;
  count: number;
  totalRefundAmount: number;
}

/** 纠纷订单单项。 */
export interface DisputeOrderItem {
  orderId: number;
  orderNo: string;
  passengerName?: string;
  refundAmount: number;
  reason?: string;
  status?: string;
  createdAt?: string;
}

/** 退款分析聚合 VO。 */
export interface RefundAnalysisVO {
  refundRateTrend: RefundRateTrendItem[];
  topReasons: TopReasonItem[];
  disputeOrders: DisputeOrderItem[];
}

export async function getRefundAnalysis(days: 7 | 30): Promise<RefundAnalysisVO> {
  const res = await client.get('/api/admin/finance/refund-analysis', {
    params: { days },
  });
  const body = res.data as
    | { code?: number; data?: RefundAnalysisVO }
    | undefined;
  if (body?.code !== 200 || !body.data) {
    return { refundRateTrend: [], topReasons: [], disputeOrders: [] };
  }
  return body.data;
}

/** 单个支付渠道统计。 */
export interface PaymentChannelStat {
  /** 渠道名称 */
  channel: string;
  /** 总交易数 */
  totalAttempts: number;
  /** 成功数 */
  successCount: number;
  /** 失败数 */
  failedCount: number;
  /** 成功率 (0-100) */
  successRate: number;
  /** 总金额 */
  totalAmount: number;
  /** 平均处理时长 (ms) */
  avgDurationMs: number;
}

/** 失败原因单项。 */
export interface PaymentFailureReason {
  reason: string;
  count: number;
}

export interface PaymentChannelStatsVO {
  channels: PaymentChannelStat[];
  failureReasons: PaymentFailureReason[];
}

export async function getPaymentChannelStats(
  days: 7 | 30,
): Promise<PaymentChannelStatsVO> {
  const res = await client.get('/api/admin/finance/payment-channels', {
    params: { days },
  });
  const body = res.data as
    | { code?: number; data?: PaymentChannelStatsVO }
    | undefined;
  if (body?.code !== 200 || !body.data) {
    return { channels: [], failureReasons: [] };
  }
  return body.data;
}

/** 账龄分桶单项。 */
export interface ReceivablesAgingBucket {
  /** 桶名称: 0-1h / 1-24h / 1-3d / 3-7d / >7d */
  bucket: string;
  orderCount: number;
  totalAmount?: number;
}

/** 高风险订单明细单项。 */
export interface ReceivablesAgingDetail {
  orderId: number;
  orderNo: string;
  userEmail?: string;
  amount: number;
  createdAt?: string;
  /** 账龄天数 */
  ageDays: number;
}

export interface ReceivablesAgingVO {
  agingBuckets: ReceivablesAgingBucket[];
  details: ReceivablesAgingDetail[];
}

export async function getReceivablesAging(): Promise<ReceivablesAgingVO> {
  const res = await client.get('/api/admin/finance/receivables-aging');
  const body = res.data as
    | { code?: number; data?: ReceivablesAgingVO }
    | undefined;
  if (body?.code !== 200 || !body.data) {
    return { agingBuckets: [], details: [] };
  }
  return body.data;
}

/** 月报汇总摘要。 */
export interface MonthlyReportSummary {
  year: number;
  month: number;
  totalRevenue: number;
  totalOrders: number;
  totalRefundAmount: number;
  netRevenue: number;
  refundRate: number;
  arpu: number;
}

/** 月度每日趋势单项。 */
export interface MonthlyDailyTrendItem {
  date: string;
  revenue: number;
  orders: number;
  refundAmount: number;
}

/** 月度 Top 航线单项。 */
export interface MonthlyTopRouteItem {
  route: string;
  orderCount: number;
  revenue: number;
}

/** 月度 Top 航空公司单项。 */
export interface MonthlyTopAirlineItem {
  airline: string;
  orderCount: number;
  revenue: number;
}

/** 月度退款汇总。 */
export interface MonthlyRefundSummary {
  totalRefundCount: number;
  totalRefundAmount: number;
  topReasons: TopReasonItem[];
}

/** 月度支付汇总。 */
export interface MonthlyPaymentSummary {
  totalAmount: number;
  channelBreakdown: Array<{ channel: string; amount: number; count: number }>;
}

/** 月报聚合 VO。 */
export interface MonthlyReportVO {
  summary: MonthlyReportSummary;
  dailyTrend: MonthlyDailyTrendItem[];
  topRoutes: MonthlyTopRouteItem[];
  topAirlines: MonthlyTopAirlineItem[];
  refund: MonthlyRefundSummary;
  payment: MonthlyPaymentSummary;
}

export async function getMonthlyReport(
  year: number,
  month: number,
): Promise<MonthlyReportVO | null> {
  const res = await client.get('/api/admin/finance/monthly-report', {
    params: { year, month },
  });
  return (res.data?.data as MonthlyReportVO) || null;
}

/**
 * Export the monthly finance report (PDF or CSV) and trigger a browser download.
 * Mirrors the `exportOrderDetail` blob-download pattern.
 */
export async function exportMonthlyReport(
  year: number,
  month: number,
): Promise<void> {
  const res = await fetch(
    `/api/admin/finance/monthly-report/export?year=${year}&month=${month}`,
    { credentials: 'include' },
  );
  if (!res.ok) throw new Error(`Export failed: ${res.status}`);
  const blob = await res.blob();
  const url = window.URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `finance-monthly-report-${year}-${String(month).padStart(2, '0')}.csv`;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  window.URL.revokeObjectURL(url);
}

// ---------------------------------------------------------------------------
// Admin flight monitor dashboard: overview KPI, status distribution, load
// factor heatmap, route execution, aircraft utilization, alerts, hourly
// timeline. Powers the "航班运营监控大屏" page.
// ---------------------------------------------------------------------------

/** 航班运营监控总览 KPI (10 metrics). */
export interface FlightMonitorOverviewVO {
  /** 计划航班总数 */
  totalScheduled: number;
  /** 已起飞 */
  departed: number;
  /** 已到达 */
  arrived: number;
  /** 延误 */
  delayed: number;
  /** 取消 */
  cancelled: number;
  /** 正常 */
  normal: number;
  /** 平均上座率 (0-100) */
  avgLoadFactor: number;
  /** 执行率 (0-100) */
  executionRate: number;
  /** 预计旅客数 */
  totalPassengers: number;
  /** 预计收入 */
  totalRevenue: number;
}

export async function getFlightMonitorOverview(): Promise<FlightMonitorOverviewVO> {
  const res = await client.get('/api/admin/flight-monitor/overview');
  return (
    (res.data?.data as FlightMonitorOverviewVO) || {
      totalScheduled: 0,
      departed: 0,
      arrived: 0,
      delayed: 0,
      cancelled: 0,
      normal: 0,
      avgLoadFactor: 0,
      executionRate: 0,
      totalPassengers: 0,
      totalRevenue: 0,
    }
  );
}

/** 单个航班状态分布项。 */
export interface FlightStatusItem {
  /** 状态: SCHEDULED / DEPARTED / ARRIVED / DELAYED / CANCELLED */
  status: string;
  /** 数量 */
  count: number;
  /** 占比 (0-100) */
  percentage: number;
}

export interface FlightStatusDistributionVO {
  items: FlightStatusItem[];
}

export async function getFlightStatusDistribution(): Promise<FlightStatusDistributionVO> {
  const res = await client.get('/api/admin/flight-monitor/status-distribution');
  return (
    (res.data?.data as FlightStatusDistributionVO) || { items: [] }
  );
}

/** 航线上座率热力图单项。 */
export interface LoadFactorRouteItem {
  /** 出发机场代码 */
  depCode: string;
  /** 到达机场代码 */
  arrCode: string;
  /** 航线 (DEP-ARR) */
  route: string;
  /** 总座位数 */
  totalSeats: number;
  /** 已售座位数 */
  soldSeats: number;
  /** 上座率 (0-100) */
  loadFactor: number;
  /** 航班数 */
  flightCount: number;
}

export interface LoadFactorHeatmapVO {
  routes: LoadFactorRouteItem[];
}

export async function getLoadFactorHeatmap(date?: string): Promise<LoadFactorHeatmapVO> {
  const params: Record<string, string> = {};
  if (date) params.date = date;
  const res = await client.get('/api/admin/flight-monitor/load-factor-heatmap', { params });
  return (
    (res.data?.data as LoadFactorHeatmapVO) || { routes: [] }
  );
}

/** 航线执行率单项。 */
export interface RouteExecutionItem {
  /** 航线 (DEP-ARR) */
  route: string;
  /** 计划架次 */
  scheduledCount: number;
  /** 执行架次 */
  executedCount: number;
  /** 取消架次 */
  cancelledCount: number;
  /** 执行率 (0-100) */
  executionRate: number;
}

export interface RouteExecutionVO {
  routes: RouteExecutionItem[];
}

export async function getRouteExecution(days: number): Promise<RouteExecutionVO> {
  const res = await client.get(`/api/admin/flight-monitor/route-execution`, { params: { days } });
  return (
    (res.data?.data as RouteExecutionVO) || { routes: [] }
  );
}

/** 机型利用率单项。 */
export interface AircraftUtilizationItem {
  /** 机型 */
  aircraftType: string;
  /** 架次 */
  flightCount: number;
  /** 总时长 (分钟) */
  totalDurationMinutes: number;
  /** 平均利用率 (0-100) */
  avgUtilizationRate: number;
  /** 日均架次 */
  dailyAvgFlights: number;
}

export interface AircraftUtilizationVO {
  aircrafts: AircraftUtilizationItem[];
}

export async function getAircraftUtilization(days: number): Promise<AircraftUtilizationVO> {
  const res = await client.get(`/api/admin/flight-monitor/aircraft-utilization`, { params: { days } });
  return (
    (res.data?.data as AircraftUtilizationVO) || { aircrafts: [] }
  );
}

/** 异常航班告警单项。 */
export interface FlightAlertItem {
  /** 航班 ID */
  flightId: number;
  /** 航班号 */
  flightNo: string;
  /** 航线 */
  route: string;
  /** 计划时间 */
  scheduledTime: string;
  /** 航班状态 */
  status: string;
  /** 告警类型 */
  alertType: string;
  /** 告警等级 */
  alertLevel: 'CRITICAL' | 'WARNING' | 'INFO';
  /** 详情 */
  detail: string;
}

export interface FlightAlertVO {
  alerts: FlightAlertItem[];
}

export async function getFlightAlerts(): Promise<FlightAlertVO> {
  const res = await client.get('/api/admin/flight-monitor/alerts');
  return (
    (res.data?.data as FlightAlertVO) || { alerts: [] }
  );
}

/** 今日航班小时分布单项。 */
export interface FlightHourlyItem {
  /** 小时 (0-23) */
  hour: number;
  /** 起飞数 */
  departures: number;
  /** 到达数 */
  arrivals: number;
  /** 在飞数 */
  totalActive: number;
}

export interface FlightTimelineVO {
  hourly: FlightHourlyItem[];
}

export async function getFlightTimeline(): Promise<FlightTimelineVO> {
  const res = await client.get('/api/admin/flight-monitor/timeline');
  return (
    (res.data?.data as FlightTimelineVO) || { hourly: [] }
  );
}

// ---------------------------------------------------------------------------
// Admin route occupancy dashboard (T6-T8)
// ---------------------------------------------------------------------------

/** 航线客座率看板单日趋势点。 */
export interface AdminRouteOccupancyTrendItem {
  date: string;
  flightCount: number;
  totalSeats: number;
  soldSeats: number;
  /** 客座率（百分比 2 位） */
  occupancy: number;
}

export type AdminOccupancySuggestionType = 'NONE' | 'UPSELL' | 'REDUCE' | 'NEAR_FULL';

/** 航线客座率看板单航线明细。 */
export interface AdminRouteOccupancyItem {
  /** routes 表主键；null=窗口内有航班但 routes 表无记录（表外航线） */
  routeId: number | null;
  fromCode: string;
  toCode: string;
  routeManaged: boolean;
  enabled: boolean | null;
  currentDailyMinFlights: number | null;
  effectiveDailyMinFlights: number | null;
  flightCount: number;
  totalSeats: number;
  soldSeats: number;
  /** 客座率（百分比 2 位） */
  occupancy: number;
  suggestionType: AdminOccupancySuggestionType;
  trend: AdminRouteOccupancyTrendItem[];
}

/** 航线客座率看板聚合 VO。 */
export interface AdminRouteOccupancyDashboard {
  /** 统计窗口天数（7/14/30） */
  windowDays: number;
  /** 窗口起始时间（yyyy-MM-dd HH:mm） */
  windowStart: string;
  totalRoutes: number;
  totalFlights: number;
  totalSeats: number;
  totalSold: number;
  /** 总体客座率（百分比，2 位小数） */
  overallOccupancy: number;
  /** 待处理建议数（type != NONE 的航线数） */
  suggestionCount: number;
  /** 航线明细，按客座率降序 */
  routes: AdminRouteOccupancyItem[];
}

/** 客座率建议可执行动作项。 */
export interface AdminOccupancyAction {
  action: 'SET_DAILY_MIN' | 'DISABLE';
  /** SET_DAILY_MIN 时的目标值；DISABLE 为 null */
  value: number | null;
  label: string;
}

/** 航线客座率调整建议（建议器实时计算不持久化）。 */
export interface AdminOccupancySuggestion {
  routeId: number;
  fromCode: string;
  toCode: string;
  type: Exclude<AdminOccupancySuggestionType, 'NONE'>;
  /** 窗口客座率（百分比 2 位） */
  occupancy: number;
  /** 窗口内日均航班数（2 位） */
  avgDailyFlights: number;
  /** 当前生效的每日最少航班数 */
  currentEffectiveMin: number;
  /** 建议值（仅 UPSELL 的 SET_DAILY_MIN 动作） */
  suggestedValue: number | null;
  reason: string;
  actions: AdminOccupancyAction[];
}

/** POST /api/admin/route-occupancy/apply 请求体。 */
export interface ApplyOccupancyPayload {
  routeId: number;
  action: 'SET_DAILY_MIN' | 'DISABLE';
  value?: number;
}

/**
 * 客座率看板要聚合窗口内所有航线的每日售卖数据，响应体接近 1MB，
 * 单次调用在本地实测就到 5s 上下，紧贴全局 8s 超时（超时会被浏览器
 * 记为 ERR_ABORTED，页面直接空白）。这两个接口单独放宽到 20s。
 */
const OCCUPANCY_TIMEOUT_MS = 20000;

export async function getRouteOccupancy(
  days: number = 7,
): Promise<AdminRouteOccupancyDashboard> {
  const res = await client.get('/api/admin/route-occupancy', {
    params: { days },
    timeout: OCCUPANCY_TIMEOUT_MS,
  });
  return res.data?.data as AdminRouteOccupancyDashboard;
}

export async function getRouteOccupancySuggestions(
  days: number = 7,
): Promise<AdminOccupancySuggestion[]> {
  const res = await client.get('/api/admin/route-occupancy/suggestions', {
    params: { days },
    timeout: OCCUPANCY_TIMEOUT_MS,
  });
  return (res.data?.data as AdminOccupancySuggestion[]) || [];
}

export async function applyRouteOccupancySuggestion(
  p: ApplyOccupancyPayload,
): Promise<AdminRouteVO> {
  const res = await client.post('/api/admin/route-occupancy/apply', p);
  ensureOk(res, '应用客座率建议失败');
  return res.data?.data as AdminRouteVO;
}
