import React, { useState, useEffect, useMemo } from 'react';
import { useParams, useNavigate, Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import {
  Card, Typography, Button, Tag, message, Input, Form, Modal, Alert, Row, Col,
  Select, Checkbox, Collapse,
} from 'antd';
import {
  ArrowLeftOutlined, RightOutlined, NodeIndexOutlined, SendOutlined,
  ClockCircleOutlined, CheckCircleOutlined,
  ThunderboltOutlined, WalletOutlined, UserOutlined, IdcardOutlined,
  PhoneOutlined, CarryOutOutlined, PlusOutlined, CloseOutlined,
} from '@ant-design/icons';
import { getStatus, joinQueue } from '../api/waiting';
import type { WaitingQueue } from '../api/waiting';
import EmptyState from '../components/EmptyState';
import ErrorState from '../components/ErrorState';
import PassengerCard from '../components/PassengerCard';
import FavoriteButton from '../components/FavoriteButton';
import { useEntityLocalization } from '../hooks/useEntityLocalization';
import OrderConfirmModal, { type ConfirmData, type PassengerInfo } from '../components/booking/OrderConfirmModal';
import { motion } from 'framer-motion';
import dayjs from 'dayjs';
import { getFlightById, getSeatsByFlightId } from '../api/flights';
import { createOrder, createOrdersBatch } from '../api/orders';
import { getPassengers, createPassenger, validateIdCard, validatePhone } from '../api/passenger';
import { getMemberInfo, getMemberDiscount } from '../api/member';
import type { Passenger } from '../api/passenger';
import type { FlightVO, SeatVO, MemberInfo } from '../types';
import LoadingSpinner from '../components/LoadingSpinner';
import FlightTracker from '../components/FlightTracker';
import SimilarFlights from '../components/SimilarFlights';
import styles from './FlightDetailPage.module.css';
import { formatPageTitle } from '../hooks/useDocumentTitle';

const { Title, Text } = Typography;
// Cabin-specific column layouts. Economy uses 6 columns (A-F),
// business/first use 4 columns (A-D).
const CABIN_COL_LABELS: Record<string, string[]> = {
  economy: ['A', 'B', 'C', 'D', 'E', 'F'],
  business: ['A', 'B', 'C', 'D'],
  first: ['A', 'B', 'C', 'D'],
};
const CABIN_COLS: Record<string, number> = {
  economy: 6,
  business: 4,
  first: 4,
};

type TicketType = 'ADULT' | 'CHILD' | 'INFANT';

/**
 * A passenger entry in the current booking. Unifies two sources:
 *  - saved frequent passengers (isSaved=true, passengerId set)
 *  - newly entered passengers added inline in the booking modal (isSaved=false)
 * This lets a group booking mix saved and unsaved passengers while still
 * carrying ticket-type and child/infant linkage information.
 */
interface BookingPassenger {
  key: string;
  passengerId?: number;
  name: string;
  idCard: string;
  phone?: string;
  ticketType: TicketType;
  linkedAdultId?: number;
  linkedAdultName?: string;
  isSaved: boolean;
}

function genKey(): string {
  return 'bp-' + Math.random().toString(36).slice(2) + Date.now().toString(36);
}

function shortAirport(name: string) {
  return name ? name.replace(/国际机场|International Airport|机场|Airport/gi, '').trim() : '';
}

function aircraftLabel(code: string): string {
  const map: Record<string, string> = {
    B773: 'Boeing 777-300ER', B77W: 'Boeing 777-300ER', B772: 'Boeing 777-200',
    B788: 'Boeing 787-8', B789: 'Boeing 787-9', B738: 'Boeing 737-800',
    A320: 'Airbus A320', A320N: 'Airbus A320neo', A321: 'Airbus A321', A21N: 'Airbus A321neo',
    A332: 'Airbus A330-200', A333: 'Airbus A330-300', A359: 'Airbus A350-900',
    E190: 'Embraer E190', CR9: 'Canadair CRJ-900', ARJ: 'Comac ARJ21',
  };
  return map[code] || code;
}

function CrownIcon() {
  return (
    <svg viewBox="0 0 24 24" width="1em" height="1em" fill="currentColor">
      <path d="M5 16L3 5l5.5 5L12 4l3.5 6L21 5l-2 11H5zm2.5-2h9l.5-2.5-2.5 1.5-2-3.5-2 3.5-2.5-1.5.5 2.5z" />
    </svg>
  );
}

const FlightDetailPage: React.FC = () => {
  const { t } = useTranslation();
  const { id } = useParams<{ id: string }>();
  const navigate = useNavigate();
  const [flight, setFlight] = useState<FlightVO | null>(null);
  const [seats, setSeats] = useState<SeatVO[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [cabin, setCabin] = useState('economy');
  const [selectedSeats, setSelectedSeats] = useState<SeatVO[]>([]);
  const [booking, setBooking] = useState(false);
  const [passengerName, setPassengerName] = useState('');
  const [passengerIdCard, setPassengerIdCard] = useState('');
  const [passengerPhone, setPassengerPhone] = useState('');
  // Manual (single) booking ticket type + linkage
  const [manualTicketType, setManualTicketType] = useState<TicketType>('ADULT');
  const [manualLinkedAdultId, setManualLinkedAdultId] = useState<number | undefined>(undefined);
  // Saved-passenger id backing the manual single-passenger form (when a frequent
  // passenger is picked via the quick-select panel).
  const [manualPassengerId, setManualPassengerId] = useState<number | undefined>(undefined);
  // Highlights the currently-picked frequent passenger card in the manual form.
  const [selectedPassengerId, setSelectedPassengerId] = useState<number | undefined>(undefined);
  const [passengerModalOpen, setPassengerModalOpen] = useState(false);
  const [savedPassengers, setSavedPassengers] = useState<Passenger[]>([]);
  const [savedLoading, setSavedLoading] = useState(false);
  // Order confirm modal (Task 7.4-7.7)
  const [confirmModalVisible, setConfirmModalVisible] = useState(false);
  // Member info for displaying member discount inside the confirm modal.
  const [memberInfo, setMemberInfo] = useState<MemberInfo | null>(null);
  // Quick-select frequent-passenger panel (manual single-passenger form).
  const [quickSelectOpen, setQuickSelectOpen] = useState<string[]>([]);
  // Unified booking passenger list (saved + newly added)
  const [bookingPassengers, setBookingPassengers] = useState<BookingPassenger[]>([]);
  const [successOrder, setSuccessOrder] = useState<{ orderId: number; orderNo: string; seatNo: string; price: number } | null>(null);
  const [joiningQueue, setJoiningQueue] = useState(false);
  const [alreadyInQueue, setAlreadyInQueue] = useState(false);
  const [waitlistEntry, setWaitlistEntry] = useState<WaitingQueue | null>(null);
  const [soldOut, setSoldOut] = useState(false);

  // "Add new passenger" inline form inside the modal
  const [showAddForm, setShowAddForm] = useState(false);
  const [addingPassenger, setAddingPassenger] = useState(false);
  const [newPName, setNewPName] = useState('');
  const [newPIdCard, setNewPIdCard] = useState('');
  const [newPPhone, setNewPPhone] = useState('');
  const [newPTicketType, setNewPTicketType] = useState<TicketType>('ADULT');
  const [newPLinkedAdultId, setNewPLinkedAdultId] = useState<number | undefined>(undefined);
  const [saveAsFrequent, setSaveAsFrequent] = useState(false);
  const { localize } = useEntityLocalization();

  const flightId = Number(id);

  const loadData = () => {
    if (isNaN(flightId)) { setError(t('flightDetail.invalidFlightId')); setLoading(false); return; }
    document.title = formatPageTitle(`${t('flightDetail.title')} ${flightId}`);
    setLoading(true);
    Promise.allSettled([getFlightById(flightId), getSeatsByFlightId(flightId)])
      .then(([fRes, sRes]) => {
        if (fRes.status === 'fulfilled') {
          const f = fRes.value;
          if (f.code === 200) setFlight(f.data);
          else if (f.code === 404) setError(f.message || t('flightDetail.notFound'));
          else setError(f.message || t('flightDetail.loadFailed'));
        } else {
          const err = fRes.reason;
          const status = err?.response?.status;
          const msg = err?.response?.data?.message;
          if (status === 404) setError(msg || t('flightDetail.notFound'));
          else if (!err?.response || err?.code === 'ECONNABORTED') setError(t('flightDetail.networkError'));
          else setError(msg || t('flightDetail.loadFailed'));
        }
        if (sRes.status === 'fulfilled' && sRes.value.code === 200) {
          const loaded = sRes.value.data;
          setSeats(loaded);
          // 主动检测售罄：所有座位非 AVAILABLE 时立即显示候补入口，无需用户先尝试下单
          const hasAvailable = Array.isArray(loaded) && loaded.some(s => s.status === 'AVAILABLE');
          setSoldOut(loaded.length > 0 && !hasAvailable);
        }
      })
      .finally(() => setLoading(false));
  };

  useEffect(() => { loadData(); }, [flightId]);

  useEffect(() => {
    if (isNaN(flightId)) return;
    getStatus(flightId)
      .then((q) => {
        setWaitlistEntry(q);
        if (q) {
          const status = q.status.toUpperCase();
          if (status === 'WAITING' || status === 'NOTIFIED') setAlreadyInQueue(true);
        }
      })
      .catch(() => { });
  }, [flightId]);

  // Pre-load saved passengers so the manual form's "linked adult" options are
  // available even before the selection modal is opened.
  useEffect(() => {
    if (isNaN(flightId)) return;
    getPassengers()
      .then((res) => { if (res.code === 200 && res.data) setSavedPassengers(res.data); })
      .catch(() => { });
  }, [flightId]);

  // Pre-load member info so the confirm modal can show the member discount line.
  useEffect(() => {
    if (isNaN(flightId)) return;
    getMemberInfo()
      .then((res) => { if (res.code === 200 && res.data) setMemberInfo(res.data); })
      .catch(() => { });
  }, [flightId]);

  const depTime = flight ? dayjs(flight.departureTime) : null;
  const arrTime = flight ? dayjs(flight.arrivalTime) : null;
  const durH = flight ? Math.floor(flight.durationMinutes / 60) : 0;
  const durM = flight ? flight.durationMinutes % 60 : 0;
  const isCancelled = flight?.status === 'CANCELLED';
  const isDelayed = flight?.status === 'DELAYED';

  // 派生全售罄状态：作为 soldOut 的冗余兜底，避免 seats 数据更新但 soldOut 状态未同步
  const isAllSoldOut = seats.length > 0 && !seats.some(s => s.status === 'AVAILABLE');

  // 候补用户有 NOTIFIED + reservedSeatId 时不显示售罄 Alert：
  // 预留座位是 LOCKED 状态不算 AVAILABLE，但用户可下单自己的预留座位
  // （fix-waitlist-cannot-book-reserved-seat 已完成放行）
  const hasReservedNotifiedSeat =
    waitlistEntry?.status?.toUpperCase() === 'NOTIFIED'
    && waitlistEntry.reservedSeatId != null;

  const cabinPrice = flight
    ? (cabin === 'business' ? flight.businessPrice : cabin === 'first' ? flight.firstPrice : flight.economyPrice)
    : 0;

  // How many seats are needed: one per booking passenger, or one for manual entry.
  const seatsNeeded = bookingPassengers.length > 0 ? bookingPassengers.length : 1;
  const selectedSeatIds = useMemo(() => selectedSeats.map(s => s.id), [selectedSeats]);
  const firstSeat = selectedSeats.length > 0 ? selectedSeats[0] : null;
  const totalSeatPrice = selectedSeats.reduce((sum, s) => sum + (s.price || 0), 0);

  // Ticket-type discount for the booking button display: CHILD 50%, INFANT 10%.
  // Matches each selected seat to a booking passenger by index to compute the
  // aggregate discount so the button reflects the actual payable amount.
  const ticketTypeDiscount = useMemo(() => {
    if (!bookingPassengers.length || !selectedSeats.length) return 0;
    return bookingPassengers.reduce((sum, p, idx) => {
      const seat = selectedSeats[idx];
      if (!seat) return sum;
      const base = seat.price || 0;
      if (p.ticketType === 'CHILD') return sum + base * 0.5;
      if (p.ticketType === 'INFANT') return sum + base * 0.1;
      return sum;
    }, 0);
  }, [bookingPassengers, selectedSeats]);

  // 会员折扣（与确认弹窗一致）：按真实会员等级计算，提前到这里以便按钮价格同步展示。
  const memberDiscount = useMemo(() => {
    if (!memberInfo || !flight) return 0;
    return getMemberDiscount(totalSeatPrice, memberInfo.memberLevel);
  }, [memberInfo, flight, totalSeatPrice]);

  // Price shown on the booking button: seat total minus ticket-type discount and
  // member discount, so it matches the payable amount in the confirm modal
  // (coupon is optional and only chosen inside the modal, hence excluded here).
  const displayPrice = selectedSeats.length > 0
    ? Math.max(0, totalSeatPrice - ticketTypeDiscount - memberDiscount)
    : cabinPrice;

  // Clear chosen seats only when the cabin changes (different cabin = different seats).
  // Passenger list changes no longer clear seats — users keep their selected seats
  // when adding/removing passengers. If selected seats exceed the needed count,
  // the extra seats are trimmed to match the new passenger count.
  useEffect(() => { setSelectedSeats([]); }, [cabin]);

  // Trim selected seats when the number of booking passengers decreases so
  // that we never hold more selected seats than needed.
  useEffect(() => {
    setSelectedSeats(prev => prev.length > seatsNeeded ? prev.slice(0, seatsNeeded) : prev);
  }, [seatsNeeded]);

  // Adult passengers available as "linked adult" targets: saved ADULT passengers
  // plus any ADULT already added to this booking that has a saved id.
  const adultOptions = useMemo(() => {
    const map = new Map<number, string>();
    savedPassengers
      .filter((p) => p.ticketType === 'ADULT')
      .forEach((p) => map.set(p.id, p.name));
    bookingPassengers
      .filter((b) => b.ticketType === 'ADULT' && b.passengerId != null)
      .forEach((b) => map.set(b.passengerId as number, b.name));
    return Array.from(map.entries()).map(([value, label]) => ({ value, label }));
  }, [savedPassengers, bookingPassengers]);

  const cabinNameMap: Record<string, string[]> = {
    economy: ['经济', 'economy', 'Y'],
    business: ['商务', 'business', 'C'],
    first: ['头等', 'first', 'F'],
  };

  // 后备匹配：基于 price_multiplier 字段（1.0=经济舱, 2.8=商务舱, 5.5=头等舱）
  const cabinPriceMap: Record<string, number> = {
    economy: 1.0,
    business: 2.8,
    first: 5.5,
  };

  const filteredSeats = seats.filter(s => {
    const cn = s.cabinClassName || '';
    // 先按 cabinClassName 中文名匹配
    if ((cabinNameMap[cabin] || []).some(t => cn.includes(t))) {
      return true;
    }
    // 中文名匹配失败时，按 priceMultiplier 后备匹配（允许 ±0.01 容差）
    const pm = (s as { priceMultiplier?: number }).priceMultiplier;
    if (typeof pm === 'number' && Math.abs(pm - cabinPriceMap[cabin]) <= 0.01) {
      return true;
    }
    return false;
  });

  // Build seat grid using rowNo/colNo from seat data.
  // Seat row numbers are globally continuous across cabins (e.g. economy 1-47,
  // business 48-59, first 60-63), so we must derive the range from the data
  // rather than using a hardcoded row count.
  const seatGrid: { rowNo: number; seats: (SeatVO | null)[] }[] = [];
  if (filteredSeats.length > 0) {
    const cols = CABIN_COLS[cabin] || 6;
    const minRow = Math.min(...filteredSeats.map(s => s.rowNo));
    const maxRow = Math.max(...filteredSeats.map(s => s.rowNo));
    const seatMap = new Map<number, Map<number, SeatVO>>();
    for (const seat of filteredSeats) {
      if (!seatMap.has(seat.rowNo)) seatMap.set(seat.rowNo, new Map());
      seatMap.get(seat.rowNo)!.set(seat.colNo, seat);
    }
    for (let r = minRow; r <= maxRow; r++) {
      const rowSeats = seatMap.get(r);
      if (!rowSeats) continue;
      const row: (SeatVO | null)[] = [];
      for (let c = 0; c < cols; c++) {
        row.push(rowSeats.get(c) || null);
      }
      seatGrid.push({ rowNo: r, seats: row });
    }
  }
  // Aisle gap position: after column C (index 2) in economy (6 cols),
  // after column B (index 1) in business/first (4 cols).
  const cabinColCount = CABIN_COLS[cabin] || 6;
  const aisleBeforeIndex = cabinColCount / 2;

  const availableCabins = useMemo(() => {
    if (!flight) return [];
    return [
      { key: 'economy', price: flight.economyPrice, seats: flight.economySeats, color: '#007583' },
      { key: 'business', price: flight.businessPrice, seats: flight.businessSeats, color: '#0b8492' },
      { key: 'first', price: flight.firstPrice, seats: flight.firstSeats, color: '#F59E0B' },
    ].filter(c => c.price != null && c.price > 0);
  }, [flight]);

  const handleSeatClick = (seat: SeatVO) => {
    // 允许候补用户点击自己预留的 LOCKED 座位
    const isMyReservedSeat = waitlistEntry?.status?.toUpperCase() === 'NOTIFIED'
        && waitlistEntry.reservedSeatId === seat.id;
    if (seat.status !== 'AVAILABLE' && !isMyReservedSeat) return;
    setSelectedSeats((prev) => {
      if (prev.some(s => s.id === seat.id)) {
        return prev.filter(s => s.id !== seat.id);
      }
      if (prev.length >= seatsNeeded) {
        message.warning(t('flightDetail.seatLimitExceeded', { count: seatsNeeded }));
        return prev;
      }
      return [...prev, seat];
    });
  };

  const openPassengerModal = () => {
    setSavedLoading(true);
    setPassengerModalOpen(true);
    getPassengers()
      .then((res) => {
        if (res.code === 200 && res.data) setSavedPassengers(res.data);
        else setSavedPassengers([]);
      })
      .catch(() => setSavedPassengers([]))
      .finally(() => setSavedLoading(false));
  };

  const togglePassenger = (p: Passenger) => {
    setBookingPassengers((prev) => {
      const exists = prev.some(s => s.passengerId === p.id && s.isSaved);
      if (exists) return prev.filter(s => !(s.passengerId === p.id && s.isSaved));
      // Warn (but still allow) if a child/infant is added without its linked adult selected.
      if ((p.ticketType === 'CHILD' || p.ticketType === 'INFANT') && p.linkedAdultId != null) {
        const adultSelected = prev.some(s => s.passengerId === p.linkedAdultId && s.ticketType === 'ADULT');
        if (!adultSelected) {
          message.warning(t('flightDetail.adultNotSelected', { name: p.name }));
        }
      }
      const bp: BookingPassenger = {
        key: `saved-${p.id}`,
        passengerId: p.id,
        name: p.name,
        idCard: p.idCard,
        phone: p.phone,
        ticketType: (p.ticketType || 'ADULT') as TicketType,
        linkedAdultId: p.linkedAdultId,
        linkedAdultName: p.linkedAdultName,
        isSaved: true,
      };
      return [...prev, bp];
    });
  };

  const removeBookingPassenger = (key: string) =>
    setBookingPassengers((prev) => prev.filter(b => b.key !== key));

  const resetAddForm = () => {
    setNewPName('');
    setNewPIdCard('');
    setNewPPhone('');
    setNewPTicketType('ADULT');
    setNewPLinkedAdultId(undefined);
    setSaveAsFrequent(false);
  };

  const addNewPassenger = async () => {
    const name = newPName.trim();
    if (!name) { message.warning(t('flightDetail.enterName')); return; }
    const idCheck = validateIdCard(newPIdCard.trim(), newPTicketType);
    if (!idCheck.valid) {
      message.warning(idCheck.errorKey ? t(idCheck.errorKey, { defaultValue: idCheck.error }) : t('flightDetail.enterIdCard'));
      return;
    }
    if (newPPhone.trim()) {
      const phoneCheck = validatePhone(newPPhone.trim());
      if (!phoneCheck.valid) { message.warning(phoneCheck.errorKey ? t(phoneCheck.errorKey, { defaultValue: phoneCheck.error }) : t('passenger.phone')); return; }
    }
    if (newPTicketType !== 'ADULT' && newPLinkedAdultId == null) {
      message.warning(t('passenger.linkedAdultRequired'));
      return;
    }

    const bp: BookingPassenger = {
      key: genKey(),
      name,
      idCard: newPIdCard.trim(),
      phone: newPPhone.trim() || undefined,
      ticketType: newPTicketType,
      linkedAdultId: newPTicketType === 'ADULT' ? undefined : newPLinkedAdultId,
      isSaved: false,
    };

    if (saveAsFrequent) {
      setAddingPassenger(true);
      try {
        const res = await createPassenger({
          name,
          idCard: newPIdCard.trim(),
          phone: newPPhone.trim() || undefined,
          ticketType: newPTicketType,
          linkedAdultId: newPTicketType === 'ADULT' ? undefined : newPLinkedAdultId,
        });
        if (res.code === 200 && res.data) {
          bp.passengerId = res.data.id;
          bp.isSaved = true;
          setSavedPassengers((prev) => [...prev, res.data as Passenger]);
          message.success(t('passenger.createSuccess'));
        } else {
          message.error(res.message || t('passenger.operationFailed'));
          setAddingPassenger(false);
          return;
        }
      } catch {
        message.error(t('passenger.operationFailed'));
        setAddingPassenger(false);
        return;
      } finally {
        setAddingPassenger(false);
      }
    }

    setBookingPassengers((prev) => [...prev, bp]);
    resetAddForm();
    setShowAddForm(false);
  };

  const clearSelectedPassengers = () => setBookingPassengers([]);

  const validateBookingLinkage = (passengers: BookingPassenger[]): string | null => {
    for (const p of passengers) {
      if (p.ticketType === 'CHILD' || p.ticketType === 'INFANT') {
        if (p.linkedAdultId == null) return t('passenger.linkedAdultRequired');
        const adult = passengers.find(a => a.passengerId === p.linkedAdultId && a.ticketType === 'ADULT');
        if (!adult) return t('flightDetail.adultNotSelected', { name: p.name });
      }
    }
    return null;
  };

  const toPassengerLike = (b: BookingPassenger): Passenger => ({
    id: b.passengerId ?? -1,
    userId: 0,
    name: b.name,
    idCard: b.idCard,
    phone: b.phone,
    ticketType: b.ticketType,
    linkedAdultId: b.linkedAdultId,
    linkedAdultName: b.linkedAdultName,
    isDefault: false,
    createdAt: '',
    updatedAt: '',
  });

  // Quick-select: pick a saved frequent passenger to populate the manual
  // single-passenger form. Carries passengerId so createOrder can attribute
  // the booking to the saved passenger record.
  const pickSavedPassengerForManual = (p: Passenger) => {
    setPassengerName(p.name);
    setPassengerIdCard(p.idCard);
    setPassengerPhone(p.phone || '');
    setManualTicketType((p.ticketType || 'ADULT') as TicketType);
    setManualPassengerId(p.id);
    setManualLinkedAdultId(p.linkedAdultId);
    setSelectedPassengerId(p.id);
  };

  // Unified passenger list handed to the confirm modal: booking passengers for
  // group bookings, or a single entry derived from the manual form otherwise.
  const modalPassengers: PassengerInfo[] = useMemo(() => {
    if (bookingPassengers.length > 0) {
      return bookingPassengers.map((b) => ({
        key: b.key,
        passengerId: b.passengerId,
        name: b.name,
        idCard: b.idCard,
        phone: b.phone,
        ticketType: b.ticketType,
        linkedAdultId: b.linkedAdultId,
        linkedAdultName: b.linkedAdultName,
      }));
    }
    return [{
      key: 'manual',
      passengerId: manualPassengerId,
      name: passengerName,
      idCard: passengerIdCard,
      phone: passengerPhone || undefined,
      ticketType: manualTicketType,
      linkedAdultId: manualLinkedAdultId,
    }];
  }, [bookingPassengers, manualPassengerId, passengerName, passengerIdCard, passengerPhone, manualTicketType, manualLinkedAdultId]);

  // Confirms the order from the OrderConfirmModal. Carries contact + coupon +
  // terms data on top of the existing single/batch booking flow. Returns true
  // on success (modal closes) or false on failure (modal stays open).
  const handleConfirm = async (data: ConfirmData): Promise<boolean> => {
    if (!flight) return false;
    if (selectedSeats.length !== seatsNeeded) {
      message.warning(seatsNeeded === 1
        ? t('flightDetail.selectSeatFirst')
        : t('flightDetail.selectSeatsForAll', { count: seatsNeeded }));
      return false;
    }

    // 前置校验：检查每个乘客的证件号（在进入 loading 状态之前完成）
    for (const p of bookingPassengers) {
      const idCheck = validateIdCard(p.idCard, p.ticketType);
      if (!idCheck.valid) {
        message.error(t('flightDetail.invalidIdCardForPassenger', { name: p.name, defaultValue: '乘客{{name}}的证件号格式不正确，请编辑后重试' }));
        return false;
      }
    }

    setBooking(true);
    try {
      if (bookingPassengers.length > 0) {
        const linkageError = validateBookingLinkage(bookingPassengers);
        if (linkageError) { message.error(linkageError); return false; }

        const passengers = bookingPassengers.map((p, i) => ({
          passengerId: p.passengerId,
          name: p.name,
          idCard: p.idCard,
          phone: p.phone,
          ticketType: p.ticketType,
          linkedAdultId: p.linkedAdultId,
          seatId: selectedSeats[i].id,
        }));
        const res = await createOrdersBatch({
          flightId: flight.id,
          passengers,
          contactName: data.contactName,
          contactPhone: data.contactPhone,
          contactEmail: data.contactEmail,
          couponCode: data.couponCode,
          agreeTerms: data.agreeTerms,
        });
        if (res.code === 200 && res.data) {
          if (res.data.length === 1) {
            const o = res.data[0];
            setSuccessOrder({ orderId: o.id, orderNo: o.orderNo, seatNo: selectedSeats[0].seatNo, price: o.price });
            setSoldOut(false);
            loadData();
          } else {
            message.success(t('flightDetail.groupBookSuccess', { count: res.data.length }));
            navigate('/orders');
          }
          return true;
        } else {
          if (/售罄|sold.?out|no.?available.?seat/i.test(res.rawMessage || res.message || '')) setSoldOut(true);
          message.error(res.message || t('flightDetail.bookFailed'));
          return false;
        }
      } else {
        if (!passengerName.trim()) { message.warning(t('flightDetail.enterName')); return false; }
        const idCheck = validateIdCard(passengerIdCard.trim(), manualTicketType);
        if (!idCheck.valid) {
          message.warning(idCheck.errorKey ? t(idCheck.errorKey, { defaultValue: idCheck.error }) : t('flightDetail.enterIdCard'));
          return false;
        }
        if (manualTicketType !== 'ADULT' && manualLinkedAdultId == null) {
          message.error(t('passenger.linkedAdultRequired'));
          return false;
        }
        const res = await createOrder({
          flightId: flight.id,
          seatId: selectedSeats[0].id,
          passengerName: passengerName.trim(),
          passengerIdCard: passengerIdCard.trim(),
          passengerPhone: passengerPhone.trim() || undefined,
          ticketType: manualTicketType,
          passengerId: manualPassengerId,
          linkedAdultId: manualTicketType === 'ADULT' ? undefined : manualLinkedAdultId,
          contactName: data.contactName,
          contactPhone: data.contactPhone,
          contactEmail: data.contactEmail,
          couponCode: data.couponCode,
          agreeTerms: data.agreeTerms,
        });
        if (res.code === 200) {
          setSuccessOrder({ orderId: res.data.id, orderNo: res.data.orderNo, seatNo: selectedSeats[0].seatNo, price: res.data.price });
          setSoldOut(false);
          loadData();
          return true;
        } else {
          if (/售罄|sold.?out|no.?available.?seat/i.test(res.rawMessage || res.message || '')) setSoldOut(true);
          message.error(res.message || t('flightDetail.bookFailed'));
          return false;
        }
      }
    } catch (err) {
      const axiosError = err as { response?: { data?: { message?: string; rawMessage?: string } } };
      const errMsg = axiosError.response?.data?.rawMessage || axiosError.response?.data?.message || '';
      // 业务错误（含售罄/不可售/已被抢购/预留等关键词）：保留原始信息，用户能理解
      const isBusinessError = /售罄|sold.?out|no.?available.?seat|不可售|已被抢购|预留|已被其他用户|库存不足/i.test(errMsg);
      if (/售罄|sold.?out|no.?available.?seat/i.test(errMsg)) setSoldOut(true);
      if (isBusinessError && errMsg) {
        message.error(axiosError.response?.data?.message || errMsg);
      } else {
        // 技术性错误（乐观锁/flightId/cabinClassId/预聚合表等）：显示友好提示
        message.error(t('flightDetail.bookFailedRetry'));
      }
      return false;
    } finally { setBooking(false); }
  };

  const handleJoinQueue = async () => {
    setJoiningQueue(true);
    try {
      const cabinClassId = filteredSeats[0]?.cabinClassId;
      const q = await joinQueue(flightId, cabinClassId);
      message.success(t('flight.joinQueueSuccess', { position: q.position ?? '-' }));
      setAlreadyInQueue(true);
    } catch (err) {
      const axiosError = err as { response?: { data?: { message?: string } } };
      message.error(axiosError.response?.data?.message || t('flight.joinQueueFailed'));
    } finally { setJoiningQueue(false); }
  };

  const statusTagClass = isCancelled ? styles.statusCancelled : isDelayed ? styles.statusDelayed : styles.statusNormal;
  const statusLabel = isCancelled ? t('flight.cancelled') : isDelayed ? t('flight.delayed') : t('flight.normal');

  if (loading) return <LoadingSpinner tip={t('flightDetail.loading')} fullscreen />;
  if (error || !flight) {
    return (
      <div style={{ maxWidth: 720, margin: '40px auto', padding: '0 16px' }}>
        <ErrorState
          title={t('flightDetail.errorTitle')}
          description={error || t('flightDetail.notFound')}
          onRetry={loadData}
          onBack={() => navigate('/search')}
          retryText={t('common.retry')}
          backText={t('common.backToSearch')}
        />
      </div>
    );
  }

  // 展示层本地化：把后端返回的中文实体名（航司/城市/机场）按 code 映射为英文。
  // 仅在渲染期使用；下单/收藏等写操作仍使用原始的 flight 状态（保存规范数据）。
  const displayFlight = localize(flight);

  return (
    <div className={styles.page}>
      {successOrder && (
        <Modal
          open
          onOk={() => { const id = successOrder.orderId; setSuccessOrder(null); navigate(`/payment/${id}`); }}
          onCancel={() => { setSuccessOrder(null); navigate('/orders'); }}
          okText={t('flightDetail.goToPay')}
          cancelText={t('flightDetail.viewOrder')}
        >
          <div style={{ textAlign: 'center', padding: 20 }}>
            <Title level={4} style={{ color: '#10B981' }}>{t('flightDetail.bookSuccess')}</Title>
            <div style={{ marginTop: 16, textAlign: 'left' }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', padding: '8px 0', borderBottom: '1px solid #F1F5F9' }}>
                <Text type="secondary">{t('flightDetail.orderNo')}</Text><Text>{successOrder.orderNo}</Text>
              </div>
              <div style={{ display: 'flex', justifyContent: 'space-between', padding: '8px 0', borderBottom: '1px solid #F1F5F9' }}>
                <Text type="secondary">{t('flightDetail.seatNo')}</Text><Text>{successOrder.seatNo}</Text>
              </div>
              <div style={{ display: 'flex', justifyContent: 'space-between', padding: '8px 0' }}>
                <Text type="secondary">{t('flightDetail.amount')}</Text><Text strong style={{ color: '#B91C1C' }}>¥{successOrder.price}</Text>
              </div>
            </div>
          </div>
        </Modal>
      )}

      <Modal
        open={passengerModalOpen}
        title={t('flightDetail.selectPassengerTitle')}
        onCancel={() => setPassengerModalOpen(false)}
        footer={null}
        width={760}
      >
        <Button
          type="dashed"
          block
          icon={<PlusOutlined />}
          style={{ marginBottom: 16 }}
          onClick={() => setShowAddForm(v => !v)}
        >
          {t('flightDetail.addNewPassenger')}
        </Button>

        {showAddForm && (
          <div style={{ border: '1px solid #E2E8F0', borderRadius: 12, padding: 16, marginBottom: 16, background: '#FAFBFF' }}>
            <Form layout="vertical" size="middle">
              <Form.Item label={t('passenger.name')} required>
                <Input
                  value={newPName}
                  onChange={e => setNewPName(e.target.value)}
                  placeholder={t('passenger.namePlaceholder')}
                />
              </Form.Item>
              <Form.Item label={t('passenger.idCard')} required>
                <Input
                  value={newPIdCard}
                  onChange={e => setNewPIdCard(e.target.value)}
                  placeholder={t('passenger.idCardPlaceholder')}
                  maxLength={18}
                />
              </Form.Item>
              <Form.Item label={t('passenger.phone')}>
                <Input
                  value={newPPhone}
                  onChange={e => setNewPPhone(e.target.value)}
                  placeholder={t('passenger.phonePlaceholder')}
                  maxLength={11}
                />
              </Form.Item>
              <Form.Item label={t('passenger.ticketType')}>
                <Select<TicketType>
                  value={newPTicketType}
                  onChange={v => { setNewPTicketType(v); if (v === 'ADULT') setNewPLinkedAdultId(undefined); }}
                  options={[
                    { value: 'ADULT', label: t('passenger.adult') },
                    { value: 'CHILD', label: t('passenger.child') },
                    { value: 'INFANT', label: t('passenger.infant') },
                  ]}
                />
              </Form.Item>
              {newPTicketType !== 'ADULT' && (
                <Form.Item label={t('passenger.linkedAdult')} required>
                  <Select
                    value={newPLinkedAdultId}
                    onChange={v => setNewPLinkedAdultId(v)}
                    placeholder={t('passenger.linkedAdultPlaceholder')}
                    options={adultOptions}
                    notFoundContent={t('flightDetail.noAdultToLink')}
                    disabled={adultOptions.length === 0}
                  />
                </Form.Item>
              )}
              <Form.Item style={{ marginBottom: 8 }}>
                <Checkbox checked={saveAsFrequent} onChange={e => setSaveAsFrequent(e.target.checked)}>
                  {t('flightDetail.saveAsFrequent')}
                </Checkbox>
              </Form.Item>
              <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
                <Button onClick={() => { setShowAddForm(false); resetAddForm(); }}>
                  {t('flightDetail.cancelAdd')}
                </Button>
                <Button type="primary" loading={addingPassenger} onClick={addNewPassenger}>
                  {t('flightDetail.addPassengerConfirm')}
                </Button>
              </div>
            </Form>
          </div>
        )}

        {savedLoading ? (
          <LoadingSpinner tip={t('flightDetail.loadingPassengers')} />
        ) : savedPassengers.length === 0 ? (
          <EmptyState title={t('passenger.emptyTitle')} description={t('passenger.emptyDesc')} />
        ) : (
          <Row gutter={[12, 12]}>
            {savedPassengers.map((p) => {
              const isSel = bookingPassengers.some(s => s.passengerId === p.id && s.isSaved);
              return (
                <Col xs={24} sm={12} key={p.id}>
                  <PassengerCard
                    passenger={p}
                    selected={isSel}
                    clickable
                    onSelect={() => togglePassenger(p)}
                  />
                </Col>
              );
            })}
          </Row>
        )}
        <Alert
          type="info"
          showIcon
          style={{ marginTop: 16 }}
          message={t('flightDetail.selectPassengerHint')}
        />
      </Modal>

      <motion.div initial={{ opacity: 0, y: 12 }} animate={{ opacity: 1, y: 0 }}>
        <div className={styles.backNav}>
          <Link to="/search" className={styles.backNavLink}>
            <span className={styles.backNavIcon}><ArrowLeftOutlined /></span>
            {t('common.back')}
          </Link>
        </div>

        <FlightTracker flight={displayFlight} />

        {/* Flight header card */}
        <Card className={styles.flightHeader}>
          <div className={styles.headerTopBar}>
            <div className={styles.airlineBrand}>
              <div className={styles.airlineLogo}>{displayFlight.airlineName?.charAt(0) || 'F'}</div>
              <div className={styles.airlineInfo}>
                <Title level={4} className={styles.airlineName}>{displayFlight.airlineName}</Title>
                <Text className={styles.flightNoText}>{flight.flightNo}</Text>
              </div>
            </div>
            <div className={styles.headerBadges}>
              <FavoriteButton flight={flight} size="small" />
              <Tag className={statusTagClass}>{statusLabel}</Tag>
              <Tag className={flight.isDirect ? styles.directTag : styles.transitTag}>
                {flight.isDirect ? t('flight.direct') : t('flight.transit')}
              </Tag>
            </div>
          </div>

          <div className={styles.routeWrapper}>
            <div className={styles.routeStation}>
              <div className={styles.routeTime}>{depTime?.format('HH:mm')}</div>
              <div className={styles.routeCity}>{displayFlight.departureCity}</div>
              <div className={styles.routeAirport}>{shortAirport(displayFlight.departureAirportName)}</div>
              <div className={styles.routeDate}>{depTime?.format('YYYY-MM-DD')}</div>
            </div>
            <div className={styles.routePath}>
              <div className={styles.routeDuration}>
                <ClockCircleOutlined /> {durH}{t('flight.hourAbbr')}{durM}{t('flight.minAbbr')}
              </div>
              <div className={styles.routeLine}>
                <div className={styles.routePlaneWrapper}>
                  <div className={styles.routePlane}><SendOutlined /></div>
                </div>
              </div>
              <Text type="secondary" style={{ fontSize: 12 }}>{aircraftLabel(flight.aircraftType || '')}</Text>
            </div>
            <div className={styles.routeStation}>
              <div className={styles.routeTime}>{arrTime?.format('HH:mm')}</div>
              <div className={styles.routeCity}>{displayFlight.arrivalCity}</div>
              <div className={styles.routeAirport}>{shortAirport(displayFlight.arrivalAirportName)}</div>
              <div className={styles.routeDate}>{arrTime?.format('YYYY-MM-DD')}</div>
            </div>
          </div>

          <div className={styles.headerFooter}>
            <div className={styles.metaGrid}>
              <div className={styles.metaItem}>
                <span className={styles.metaLabel}>{t('flightDetail.punctuality')}</span>
                <span className={styles.metaValue}>{Math.round(flight.punctualityRate)}%</span>
              </div>
              <div className={styles.metaDivider} />
              <div className={styles.metaItem}>
                <span className={styles.metaLabel}>{t('flightDetail.luggage')}</span>
                <span className={styles.metaValue}>{flight.luggageAllowance}kg</span>
              </div>
              <div className={styles.metaDivider} />
              <div className={styles.metaItem}>
                <span className={styles.metaLabel}>{t('flightDetail.aircraft')}</span>
                <span className={styles.metaValue}>{flight.aircraftType || '-'}</span>
              </div>
              <div className={styles.metaDivider} />
              <div className={styles.metaItem}>
                <span className={styles.metaLabel}>{t('flightDetail.date')}</span>
                <span className={styles.metaValue}>{depTime?.format('MM-DD')}</span>
              </div>
            </div>
          </div>
        </Card>

        <Row gutter={[24, 24]} style={{ marginTop: 24 }}>
          {/* Left: booking panel */}
          <Col xs={24} lg={10}>
            <Card className={styles.bookingPanel} title={<span className={styles.cardTitleRow}><ThunderboltOutlined className={styles.cardTitleIcon} />{t('flightDetail.selectCabin')}</span>}>
              <div className={styles.selectedSeatInfo}>
                {/* Cabin cards */}
                <div style={{ display: 'flex', flexDirection: 'column', gap: 12, marginBottom: 8 }}>
                  {availableCabins.map((c) => {
                    const active = cabin === c.key;
                    return (
                      <div
                        key={c.key}
                        data-testid="cabin-option"
                        onClick={() => { setCabin(c.key); setSelectedSeats([]); }}
                        onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); setCabin(c.key); setSelectedSeats([]); } }}
                        role="radio"
                        aria-checked={active}
                        tabIndex={0}
                        style={{
                          display: 'flex', alignItems: 'center', gap: 14, padding: 16, borderRadius: 14,
                          border: active ? `2px solid ${c.color}` : '1px solid #E2E8F0',
                          background: active ? `${c.color}08` : '#FFFFFF',
                          cursor: 'pointer', transition: 'all 0.2s ease',
                          boxShadow: active ? `0 4px 14px ${c.color}22` : '0 1px 3px rgba(0,0,0,0.04)',
                        }}
                      >
                        <div style={{
                          width: 44, height: 44, borderRadius: 12, display: 'flex', alignItems: 'center', justifyContent: 'center',
                          background: active ? c.color : '#F1F5F9', color: active ? '#fff' : c.color, fontSize: 20,
                        }}>
                          {c.key === 'economy' ? <WalletOutlined /> : c.key === 'business' ? <CarryOutOutlined /> : <CrownIcon />}
                        </div>
                        <div style={{ flex: 1 }}>
                          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                            <Text strong style={{ fontSize: 15 }}>{t(`cabin.${c.key}`)}</Text>
                            <Text strong style={{ fontSize: 20, color: '#B91C1C' }}>¥{c.price}</Text>
                          </div>
                          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 2 }}>
                            <Text type="secondary" style={{ fontSize: 12 }}>{c.seats}{t('flightDetail.seatsSuffix')} {t('flightDetail.legendAvailable')}</Text>
                            {active && <CheckCircleOutlined style={{ color: c.color }} />}
                          </div>
                        </div>
                      </div>
                    );
                  })}
                </div>

                {selectedSeats.length > 0 ? (
                  <>
                    <div className={styles.seatBanner}>
                      <div className={styles.seatBannerLeft}>
                        <span className={styles.seatBannerLabel}>{t('flightDetail.seatNo')}</span>
                        <span className={styles.seatBannerNo}>{firstSeat?.seatNo}</span>
                      </div>
                      <div className={styles.seatBannerRight}>
                        <span className={styles.seatBannerCabin}>{t(`cabin.${cabin}`)}</span>
                        <span className={styles.seatBannerPrice}><span className={styles.seatBannerCurrency}>¥</span>{firstSeat?.price}</span>
                      </div>
                    </div>
                    <div className={styles.seatFeatures}>
                      {firstSeat?.isWindow && <Tag className={styles.featureTag}>{t('flightDetail.windowSeat')}</Tag>}
                      {firstSeat?.isAisle && <Tag className={styles.featureTag}>{t('flightDetail.aisleSeat')}</Tag>}
                      {selectedSeats.length > 1 && (
                        <Tag className={styles.featureTag}>{t('flightDetail.seatsSelected', { count: selectedSeats.length })}</Tag>
                      )}
                      <Tag className={styles.featureTag}>{flight.luggageAllowance}kg {t('flightDetail.luggage')}</Tag>
                    </div>

                    {!isCancelled && (
                      <>
                        <div className={styles.sectionDivider}>
                          <span className={styles.dividerLabel}>{t('flightDetail.passengerInfo')}</span>
                        </div>

                        <Button
                          type="dashed"
                          block
                          icon={<UserOutlined />}
                          style={{ marginBottom: 12 }}
                          onClick={openPassengerModal}
                        >
                          {bookingPassengers.length > 0
                            ? t('flightDetail.editSelectedPassengers', { count: bookingPassengers.length })
                            : t('flightDetail.selectFromSaved')}
                        </Button>

                        {bookingPassengers.length === 0 ? (
                          <>
                          <Collapse
                            ghost
                            activeKey={quickSelectOpen}
                            onChange={setQuickSelectOpen}
                            style={{ marginBottom: 12 }}
                            items={[{
                              key: 'quick',
                              label: (
                                <span>
                                  <UserOutlined style={{ marginRight: 6 }} />
                                  {t('flightDetail.selectFromSaved')}
                                </span>
                              ),
                              children: (
                                <div>
                                  {savedLoading ? (
                                    <LoadingSpinner tip={t('flightDetail.loadingPassengers')} />
                                  ) : savedPassengers.length === 0 ? (
                                    <EmptyState
                                      title={t('passenger.emptyTitle')}
                                      description={t('passenger.emptyDesc')}
                                      actionText={t('flightDetail.addFrequentPassenger', { defaultValue: '新增常用乘客' })}
                                      onAction={() => navigate('/passengers')}
                                    />
                                  ) : (
                                    <Row gutter={[12, 12]}>
                                      {savedPassengers.map((p) => (
                                        <Col xs={24} sm={12} key={p.id}>
                                          <PassengerCard
                                            passenger={p}
                                            selected={selectedPassengerId === p.id}
                                            clickable
                                            hideActions
                                            onSelect={() => pickSavedPassengerForManual(p)}
                                          />
                                        </Col>
                                      ))}
                                    </Row>
                                  )}
                                </div>
                              ),
                            }]}
                          />
                          <Form layout="vertical" size="middle" className={styles.passengerForm}>
                            <Form.Item label={<span><UserOutlined className={styles.inputIcon} /> {t('flightDetail.passengerName')}</span>} required>
                              <Input id="passenger-name" name="passengerName" autoComplete="name" value={passengerName} onChange={e => setPassengerName(e.target.value)} placeholder={t('flightDetail.namePlaceholder')} />
                            </Form.Item>
                            <Form.Item label={<span><IdcardOutlined className={styles.inputIcon} /> {t('flightDetail.passengerIdCard')}</span>} required>
                              <Input id="passenger-id-card" name="passengerIdCard" autoComplete="off" value={passengerIdCard} onChange={e => setPassengerIdCard(e.target.value)} placeholder={t('flightDetail.idCardPlaceholder')} maxLength={18} />
                            </Form.Item>
                            <Form.Item label={<span><PhoneOutlined className={styles.inputIcon} /> {t('flightDetail.passengerPhone')}</span>}>
                              <Input id="passenger-phone" name="passengerPhone" autoComplete="tel" value={passengerPhone} onChange={e => setPassengerPhone(e.target.value)} placeholder={t('flightDetail.phonePlaceholder')} maxLength={11} />
                            </Form.Item>
                            <Form.Item label={t('passenger.ticketType')}>
                              <Select<TicketType>
                                value={manualTicketType}
                                onChange={v => { setManualTicketType(v); if (v === 'ADULT') setManualLinkedAdultId(undefined); }}
                                options={[
                                  { value: 'ADULT', label: t('passenger.adult') },
                                  { value: 'CHILD', label: t('passenger.child') },
                                  { value: 'INFANT', label: t('passenger.infant') },
                                ]}
                              />
                            </Form.Item>
                            {manualTicketType !== 'ADULT' && (
                              <Form.Item label={t('passenger.linkedAdult')} required>
                                <Select
                                  value={manualLinkedAdultId}
                                  onChange={v => setManualLinkedAdultId(v)}
                                  placeholder={t('passenger.linkedAdultPlaceholder')}
                                  options={adultOptions}
                                  notFoundContent={t('flightDetail.noAdultToLink')}
                                  disabled={adultOptions.length === 0}
                                />
                              </Form.Item>
                            )}
                          </Form>
                          </>
                        ) : (
                          <div className={styles.selectedPassengerList}>
                            {bookingPassengers.map((b, i) => (
                              <div key={b.key} className={styles.selectedPassengerRow}>
                                <div className={styles.selectedPassengerCard}>
                                  <PassengerCard passenger={toPassengerLike(b)} selected hideActions />
                                </div>
                                <div className={styles.seatAssign}>
                                  {selectedSeats[i] ? (
                                    <Tag color="blue">{t('flightDetail.seatNo')}: {selectedSeats[i].seatNo}</Tag>
                                  ) : (
                                    <Tag>{t('flightDetail.seatNotAssigned')}</Tag>
                                  )}
                                </div>
                                <Button
                                  type="text"
                                  danger
                                  icon={<CloseOutlined />}
                                  onClick={() => removeBookingPassenger(b.key)}
                                  aria-label={t('flightDetail.removePassenger')}
                                />
                              </div>
                            ))}
                            <Button type="link" danger onClick={clearSelectedPassengers} style={{ paddingLeft: 0 }}>
                              {t('flightDetail.clearSelection')}
                            </Button>
                          </div>
                        )}
                      </>
                    )}
                  </>
                ) : (
                  <div className={styles.noSelection}>
                    <div className={styles.noSelectionIcon}><SendOutlined /></div>
                    <div className={styles.noSelectionTitle}>{t('flightDetail.selectSeatFirst')}</div>
                    {/* 此处仅表示「尚未选座」，座位图上是有座位的，不能再提示
                        noSeatsDesc（"该舱位暂无座位数据，请切换其他舱位"）——
                        两者同时出现会自相矛盾，误导用户去切换舱位。
                        「无座位数据」由下方 seatGrid.length === 0 的分支单独处理。 */}
                    <div className={styles.noSelectionDesc}>{t('flightDetail.selectSeatHint')}</div>
                  </div>
                )}

                {waitlistEntry?.status?.toUpperCase() === 'NOTIFIED' && waitlistEntry.expireAt && (
                  <Alert
                    type="warning"
                    showIcon
                    message={t('flightDetail.waitlistNotifiedTitle', { defaultValue: '您的候补已通知' })}
                    description={t('flightDetail.waitlistNotifiedDesc', {
                      defaultValue: '请在 {{minutes}} 分钟内完成下单，否则候补将自动失效',
                      minutes: Math.max(0, Math.ceil((new Date(waitlistEntry.expireAt).getTime() - Date.now()) / 60000))
                    })}
                    style={{ marginBottom: 16 }}
                  />
                )}

                {waitlistEntry?.status?.toUpperCase() === 'NOTIFIED' && waitlistEntry.reservedSeatNo && (
                  <Alert
                    type="info"
                    showIcon
                    message={t('flightDetail.reservedSeatAlert', {
                      seatNo: waitlistEntry.reservedSeatNo,
                      defaultValue: '该座位 {{seatNo}} 已为您预留，请尽快完成下单'
                    })}
                    style={{ marginBottom: 16 }}
                  />
                )}

                {(soldOut || isAllSoldOut) && !hasReservedNotifiedSeat && (
                  <Alert
                    type="warning"
                    showIcon
                    message={t('flight.soldOut')}
                    description={t('flight.joinQueueHint')}
                    action={
                      <Button type="primary" size="small" icon={<NodeIndexOutlined />} loading={joiningQueue} disabled={alreadyInQueue} onClick={handleJoinQueue}>
                        {alreadyInQueue ? t('flight.inQueue') : t('flight.joinQueue')}
                      </Button>
                    }
                    style={{ marginBottom: 16 }}
                  />
                )}

                <Button type="primary" size="large" icon={<RightOutlined />} disabled={isCancelled || selectedSeats.length !== seatsNeeded} loading={booking} onClick={() => setConfirmModalVisible(true)} className={styles.submitBtn} block>
                  {isCancelled ? t('flightDetail.notAvailable') : `${t('flightDetail.bookNow')} · ¥${displayPrice}`}
                </Button>
              </div>
            </Card>
          </Col>

          {/* Right: seat map */}
          <Col xs={24} lg={14}>
            <Card className={styles.seatMapSection} title={<span className={styles.cardTitleRow}><CarryOutOutlined className={styles.cardTitleIcon} />{t('flightDetail.seatSelection')}</span>}>
              {seatGrid.length === 0 ? (
                <div style={{ textAlign: 'center', padding: '40px 0' }}>
                  <EmptyState
                    title={t('flightDetail.noSeatsTitle')}
                    description={t('flightDetail.noSeatsDesc')}
                  />
                  <Button type="primary" icon={<NodeIndexOutlined />} loading={joiningQueue} disabled={alreadyInQueue} onClick={handleJoinQueue} style={{ marginTop: 16 }}>
                    {alreadyInQueue ? t('flight.inQueue') : t('flight.joinQueue')}
                  </Button>
                </div>
              ) : (
                <>
                  <div className={styles.seatViewport} key={cabin}>
                  <div className={styles.seatLabels} aria-hidden="true">
                    <div style={{ width: 24 }} />
                    {(CABIN_COL_LABELS[cabin] || CABIN_COL_LABELS.economy).map((label, ci) => (
                      <React.Fragment key={label}>
                        {ci === aisleBeforeIndex && <div style={{ width: 16 }} />}
                        <div style={{ width: 36 }}>{label}</div>
                      </React.Fragment>
                    ))}
                  </div>
                  {seatGrid.map(row => (
                    <div key={row.rowNo} className={styles.seatLine}>
                      <div style={{ width: 24, textAlign: 'right', fontSize: 11, color: '#64748B', paddingRight: 4 }}>{row.rowNo}</div>
                      {row.seats.map((seat, ci) => (
                        <React.Fragment key={ci}>
                          {ci === aisleBeforeIndex && <div style={{ width: 16 }} />}
                          {seat ? (
                            (() => {
                              // 计算当前座位是否为候补用户自己预留的座位（NOTIFIED 状态下由后端锁定）
                              const isMyReservedSeat =
                                waitlistEntry?.status?.toUpperCase() === 'NOTIFIED'
                                && waitlistEntry.reservedSeatId === seat.id;
                              const isSelected = selectedSeatIds.includes(seat.id);
                              const isClickable = seat.status === 'AVAILABLE' || isMyReservedSeat;
                              // 我的预留座位：未选中时使用浅蓝底 + 蓝色边框；选中时复用主色高亮
                              const bgColor = isSelected
                                ? '#007583'
                                : isMyReservedSeat
                                  ? '#DBEAFE'
                                  : seat.status === 'AVAILABLE'
                                    ? (seat.isWindow ? '#DCF5E5' : '#eaf7f7')
                                    : '#F1F5F9';
                              const borderColor = isSelected
                                ? '#007583'
                                : isMyReservedSeat
                                  ? '#2563EB'
                                  : '#E2E8F0';
                              const txtColor = isSelected
                                ? '#fff'
                                : isMyReservedSeat
                                  ? '#1D4ED8'
                                  : seat.status === 'AVAILABLE'
                                    ? '#334155'
                                    : '#CBD5E1';
                              const seatTitle = `${seat.seatNo} ${seat.isWindow ? t('flightDetail.windowSeat') : ''} ${seat.isAisle ? t('flightDetail.aisleSeat') : ''} ¥${seat.price}${isMyReservedSeat ? ' | ' + t('flightDetail.myReservedSeatHint') : ''}${seat.buyerName ? ' | ' + t('flightDetail.buyer') + ': ' + seat.buyerName : ''}${seat.orderNo ? ' | ' + t('flightDetail.order') + ': ' + seat.orderNo : ''}`;
                              return (
                                <div
                                  role="button"
                                  tabIndex={isClickable ? 0 : -1}
                                  aria-pressed={isSelected}
                                  onClick={() => handleSeatClick(seat)}
                                  onKeyDown={(e) => {
                                    if ((e.key === 'Enter' || e.key === ' ') && isClickable) {
                                      e.preventDefault();
                                      handleSeatClick(seat);
                                    }
                                  }}
                                  style={{
                                    width: 36, height: 36, borderRadius: 6, cursor: isClickable ? 'pointer' : 'not-allowed',
                                    background: bgColor,
                                    color: txtColor,
                                    display: 'flex', alignItems: 'center', justifyContent: 'center', fontSize: 11, fontWeight: 600,
                                    border: `2px solid ${borderColor}`,
                                    transition: 'all .15s ease',
                                    position: 'relative',
                                  }}
                                  title={seatTitle}
                                >
                                  {seat.seatNo}
                                  {isMyReservedSeat && !isSelected && (
                                    <span style={{
                                      position: 'absolute', top: -6, right: -6,
                                      background: '#2563EB', color: '#fff',
                                      fontSize: 9, lineHeight: '12px', padding: '1px 4px',
                                      borderRadius: 6, whiteSpace: 'nowrap', pointerEvents: 'none',
                                      boxShadow: '0 1px 2px rgba(37,99,235,0.3)',
                                    }}>{t('flightDetail.myReservedSeat')}</span>
                                  )}
                                </div>
                              );
                            })()
                          ) : <div style={{ width: 36, height: 36 }} />}
                        </React.Fragment>
                      ))}
                    </div>
                  ))}
                  </div>
                  <div className={styles.seatLegend}>
                    <span><span style={{ display: 'inline-block', width: 16, height: 16, borderRadius: 4, background: '#eaf7f7', border: '1px solid #E2E8F0', verticalAlign: 'middle', marginRight: 4 }} />{t('flightDetail.legendAvailable')}</span>
                    <span><span style={{ display: 'inline-block', width: 16, height: 16, borderRadius: 4, background: '#007583', verticalAlign: 'middle', marginRight: 4 }} />{t('flightDetail.legendSelected')}</span>
                    <span><span style={{ display: 'inline-block', width: 16, height: 16, borderRadius: 4, background: '#F1F5F9', border: '1px solid #E2E8F0', verticalAlign: 'middle', marginRight: 4 }} />{t('flightDetail.legendSold')}</span>
                    <span><span style={{ display: 'inline-block', width: 16, height: 16, borderRadius: 4, background: '#DCF5E5', border: '1px solid #E2E8F0', verticalAlign: 'middle', marginRight: 4 }} />{t('flightDetail.legendWindow')}</span>
                  </div>
                </>
              )}
            </Card>
          </Col>
        </Row>
      </motion.div>

      {flight.departureAirportCode && flight.arrivalAirportCode && (
        <SimilarFlights
          currentFlightId={flight.id}
          from={flight.departureAirportCode}
          to={flight.arrivalAirportCode}
          departureTime={flight.departureTime}
        />
      )}

      <OrderConfirmModal
        visible={confirmModalVisible}
        flight={flight}
        seats={selectedSeats}
        passengers={modalPassengers}
        memberDiscount={memberDiscount}
        onClose={() => setConfirmModalVisible(false)}
        onConfirm={handleConfirm}
      />
    </div>
  );
};

export default FlightDetailPage;
