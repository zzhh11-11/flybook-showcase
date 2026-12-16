export interface Result<T> {
  code: number;
  message: string;
  /** Original (backend) message preserved by the axios client when `message`
   *  was localized. Use this for any logic that branches on the message text. */
  rawMessage?: string;
  data: T;
}

/**
 * User profile.
 *
 * PII fields (realName, idCard, phone) are masked by the backend:
 *   - idCard: only last 4 digits shown (e.g. "****1234")
 *   - phone:  only last 4 digits shown (e.g. "****5678")
 *   - realName: returned unmasked by backend; treat as sensitive
 *
 * DO NOT display realName/idCard/phone unmasked in UI without explicit user consent.
 */
export interface User {
  /** @internal 内部数据库 ID，后端不再序列化 */
  id?: number;
  /** 公开用户标识（UUID），后端 /api/user/profile 返回 */
  publicId?: string;
  username: string;
  /** PII: returned unmasked by backend -- treat as sensitive */
  realName?: string;
  /** PII: masked by backend to last 4 digits (e.g. "****1234") */
  idCard?: string;
  /** PII: masked by backend to last 4 digits (e.g. "****5678") */
  phone?: string;
  email?: string;
  role: string;
  /** Membership tier: BRONZE | SILVER | GOLD | PLATINUM */
  memberLevel?: string;
  /** Accumulated miles */
  miles?: number;
  /** User avatar URL */
  avatarUrl?: string;
}

export interface LoginResponse {
  token: string;
  refreshToken?: string;
  publicId: string;
  username: string;
  role: string;
  memberLevel?: string;
  miles?: number;
}

/**
 * Public user information returned after successful authentication.
 *
 * Tokens are intentionally omitted; they are transmitted to the browser
 * as HttpOnly cookies instead of the response body.
 */
export interface AuthSuccessResponse {
  publicId: string;
  username: string;
  role: string;
  memberLevel?: string;
  miles?: number;
  avatarUrl?: string;
}

export interface FlightVO {
  id: number;
  flightNo: string;
  airlineCode: string;
  airlineName: string;
  departureAirportCode: string;
  departureAirportName: string;
  departureCity: string;
  arrivalAirportCode: string;
  arrivalAirportName: string;
  arrivalCity: string;
  departureTime: string;
  arrivalTime: string;
  durationMinutes: number;
  status: string;
  punctualityRate: number;
  isDirect: boolean;
  luggageAllowance: number;
  aircraftType?: string;
  economyPrice: number;
  businessPrice: number;
  firstPrice: number;
  economySeats: number;
  businessSeats: number;
  firstSeats: number;
}

export interface SeatVO {
  id: number;
  flightId: number;
  cabinClassId: number;
  cabinClassName: string;
  seatNo: string;
  rowNo: number;
  colNo: number;
  isWindow: boolean;
  isAisle: boolean;
  isEmergencyExit: boolean;
  status: string;
  price: number;
  buyerName?: string;
  orderNo?: string;
}

export interface OrderVO {
  id: number;
  orderNo: string;
  userId: number;
  flightId: number;
  seatId: number;
  flightNo: string;
  airlineName: string;
  departureCity: string;
  arrivalCity: string;
  /** 出发机场三字代码（后端 OrderVO 新增字段，用于改签搜索） */
  departureAirportCode?: string;
  /** 到达机场三字代码（后端 OrderVO 新增字段，用于改签搜索） */
  arrivalAirportCode?: string;
  departureTime: string;
  arrivalTime: string;
  seatNo: string;
  cabinClassName: string;
  passengerName: string;
  passengerIdCard: string;
  passengerPhone?: string;
  ticketType: string;
  price: number;
  /** Signed, successful payments less successful refunds. Present on user order lists. */
  netPaidAmount?: number | null;
  pendingRefundAmount?: number | null;
  discount?: number;
  originalPrice?: number;
  ticketTypeDiscount?: number;
  status: string;
  createdAt: string;
  paidAt?: string;
  refundedAt?: string;
  groupOrderNo?: string;
  groupId?: string;
  passengerCount?: number;
  contactName?: string | null;
  contactPhone?: string | null;
  contactEmail?: string | null;
  couponId?: number | null;
  couponAmount?: number;
  /** Admin-only remark shown in the order management page (Task 5.6). */
  adminRemark?: string | null;
}

/** 改签费用预计算结果（GET /api/orders/{id}/change/preview） */
export interface ChangePreviewVO {
  originalPrice: number;
  newPrice: number;
  priceDiff: number;
  changeFee: number;
  totalPayable: number;
  totalRefundable: number;
}

export interface CabinVO {
  id: number;
  flightId: number;
  name: string;
  priceMultiplier: number;
}

export interface SearchParams {
  date: string;
  from?: string;
  to?: string;
  via?: string;
  flightNo?: string;
  autoTransit?: boolean;
  flexible?: boolean;
  dateRange?: number;
  /** Budget upper bound (from AI natural-language search); forwarded to the search as priceMax. */
  maxPrice?: number;
}

export interface FilterParams {
  airlines?: string[];
  departureStart?: string;
  departureEnd?: string;
  maxDuration?: number;
  priceMin?: number;
  priceMax?: number;
  isDirect?: boolean;
  minLuggage?: number;
  sortBy?: string;
  cabinClass?: 'ECONOMY' | 'BUSINESS' | 'FIRST';
}

export interface PriceCalendarItem {
  date: string;
  minPrice: number | null;
  cabinClass: string | null;
  availableFlights: number;
}

export interface CreateOrderParams {
  flightId: number;
  seatId: number;
  passengerName: string;
  passengerIdCard: string;
  passengerPhone?: string;
  ticketType?: string;
  passengers?: PassengerInfo[];
}

export interface PassengerInfo {
  name: string;
  idCard: string;
  phone?: string;
  ticketType?: string;
  seatId?: number;
}

export interface OrderStats {
  totalOrders: number;
  paidOrders: number;
  totalSpent: number;
  currentYearOrders: number;
  currentYearSpent: number;
  ordersByStatus: Record<string, number>;
  topRoutes: { route: string; count: number }[];
  monthlyStats: { month: string; orderCount: number; spent: number }[];
}

export interface NotificationItem {
  id: number;
  userId: number;
  type: string;
  title: string;
  content?: string;
  relatedOrderId?: number;
  relatedFlightId?: number;
  isRead: boolean;
  createdAt: string;
}

export interface MemberInfo {
  memberLevel: string;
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

export interface ItineraryItem {
  segments: FlightVO[];
  totalDurationMinutes: number;
  connectionMinutes: number;
  totalPrice: number;
  departureCity: string;
  arrivalCity: string;
  departureTime: string;
  arrivalTime: string;
  transitCity?: string;
  transitAirport?: string;
}

export interface AuditLogItem {
  id: number;
  userId: number | null;
  username: string;
  action: string;
  targetType: string;
  targetId: number | null;
  detail: string;
  ipAddress: string;
  createdAt: string;
}

// Payment status enum
export type PaymentStatus = 'CREATED' | 'PROCESSING' | 'SUCCESS' | 'FAILED' | 'TIMEOUT' | 'REFUNDING' | 'REFUNDED' | 'REFUND_FAILED';

/**
 * Status values that only appear on the payment-initiation response
 * (POST /api/pay/{orderId}) — not on persisted PaymentRecord rows.
 *
 * FALLBACK: 后端熔断降级（PaymentService.processPaymentFallback），
 *           表示支付未能发起，前端应回退到选择态并展示 message，
 *           而不是进入轮询等待一个永远不会到达的回调。
 */
export type PaymentInitStatus = PaymentStatus | 'FALLBACK';

export interface PaymentVO {
  transactionNo: string;
  paidAt: string;
  amount: number;
  channel: string;
  success: boolean;
  payForm?: string;       // HTML form for simulated payment
  redirectUrl?: string;   // Redirect URL for real gateways
  status?: PaymentInitStatus; // Payment status
  /** Present for degraded/failed initiations (e.g. FALLBACK) — show to the user. */
  message?: string;
}

/** Single payment channel entry from GET /api/pay/channels (PaymentRouter.ChannelInfo) */
export interface ChannelInfo {
  code: string;
  label: string;
}

/** Response shape from GET /api/payment/status/{orderId} (loose Map from backend) */
export interface PaymentStatusVO {
  status: PaymentStatus;
  orderNo?: string;
  paidAt?: string;
  gatewayTxnId?: string;
  amount?: number;
  channel?: string;
  [key: string]: unknown; // allow additional fields from the loose map
}
